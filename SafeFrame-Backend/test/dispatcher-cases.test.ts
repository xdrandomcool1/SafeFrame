import { randomBytes, randomUUID } from 'node:crypto';
import { readFileSync } from 'node:fs';
import type { FastifyInstance } from 'fastify';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { buildApp } from '../src/api/http-routes.js';
import { b64u, open, seal, x25519Shared, type Envelope } from '../src/api/signature-crypto.js';
import { MemoryStore } from '../src/database/in-memory-store.js';
import { DispatcherAccounts, totpCode, totpStepAt } from '../src/dispatcher/accounts.js';
import { AtRestSealer, generateIdentity } from '../src/dispatcher/bridge/identity.js';
import { decodePlaintext, encodePlaintext } from '../src/dispatcher/bridge/wire.js';
import { caseWrapKey, parseCaseChat, parseCaseEnd, parseCaseLocation, parseCaseOpen, unwrapCaseKey, wrapCaseKey } from '../src/dispatcher/case-wire.js';
import { DispatcherCases, MAX_OPEN_CASES } from '../src/dispatcher/cases.js';
import { RecordingPushSender } from '../src/notifications/push-notifications.js';
import { dispatcherCaseStoreSuite } from './shared-dispatcher-case-store-tests.js';
import { client, keyedDevice, newDevice, pair, register, unbase32, type KeyedDevice } from './test-helpers.js';

/** Dispatcher cases (relay 1.23.0, docs/PAIRING_PROTOCOL.md §12). DEMO ONLY. */

dispatcherCaseStoreSuite('dispatcher case store (MemoryStore)', async () => new MemoryStore());

const v = JSON.parse(readFileSync(new URL('../../docs/test-vectors/dispatcher-cases.json', import.meta.url), 'utf8'));
const d = (s: string) => b64u.decode(s);

describe('dispatcher case vectors (§12)', () => {
  it('wraps the case key byte for byte and unwraps it on the other side', () => {
    const shared = x25519Shared(d(v.child.x25519Private), d(v.child.x25519Public), d(v.dispatcher.x25519Public));
    expect(b64u.encode(shared)).toBe(v.sharedSecret);
    expect(b64u.encode(caseWrapKey(shared, v.caseId))).toBe(v.wrapKey);
    expect(wrapCaseKey({
      childX25519Private: d(v.child.x25519Private), childX25519Public: d(v.child.x25519Public), childDeviceId: v.child.deviceId,
      dispatcherX25519Public: d(v.dispatcher.x25519Public), caseId: v.caseId, caseKey: d(v.caseKey), ts: v.wrappedKey.ts, nonce: d(v.wrapNonce),
    })).toEqual(v.wrappedKey);
    const unwrap = (over: object = {}) => unwrapCaseKey({
      dispatcherX25519Private: d(v.dispatcher.x25519Private), dispatcherX25519Public: d(v.dispatcher.x25519Public),
      childX25519Public: d(v.child.x25519Public), childDeviceId: v.child.deviceId, caseId: v.caseId, wrapped: v.wrappedKey, ...over,
    });
    expect(b64u.encode(unwrap())).toBe(v.caseKey);
    expect(() => unwrap({ caseId: randomUUID() })).toThrow();
    expect(() => unwrap({ childDeviceId: v.parent.deviceId })).toThrow();
  });

  it('every message opens with the case key and parses', () => {
    for (const m of Object.values(v.messages) as { type: string; body: object; plaintext: string; envelope: Envelope }[]) {
      expect(open(d(v.caseKey), m.envelope).toString('utf8')).toBe(m.plaintext);
      expect(decodePlaintext(Buffer.from(m.plaintext))).toMatchObject({ type: m.type, body: m.body });
    }
    expect(parseCaseOpen(v.messages.open.body)).toEqual({ incidentId: v.caseId, createdAt: 1761900000000, childName: 'Anna', fix: { lat: 47.4979, lon: 19.0402, accuracy: 12.5, at: 1761899995000 } });
    expect(parseCaseOpen(v.messages.openWithoutPosition.body)).toMatchObject({ childName: null, fix: null });
    expect(parseCaseLocation(v.messages.location.body)?.fix.lat).toBe(47.4985);
    expect(parseCaseChat(v.messages.familyChat.body)?.message).toBe('Úton vagyok.');
    expect(parseCaseEnd(v.messages.end.body)).toEqual({ incidentId: v.caseId, at: 1761900090000 });
    expect(parseCaseLocation({ incidentId: v.caseId, lat: 91, lon: 0, at: 1 })).toBeNull();
  });
});

describe('dispatcher cases through the relay', () => {
  let app: FastifyInstance;
  let store: MemoryStore;
  let accounts: DispatcherAccounts;
  let clock: number;
  let child: KeyedDevice;
  let parent: KeyedDevice;
  let familyId: string;
  const identity = generateIdentity();
  const now = () => clock;

  beforeEach(async () => {
    clock = Date.now();
    store = new MemoryStore();
    const sealer = new AtRestSealer('x'.repeat(32));
    accounts = new DispatcherAccounts({ store, sealer, now });
    app = await buildApp({
      store, now, push: new RecordingPushSender(), rateLimitPerMinute: 10_000, dispatcherAccounts: accounts,
      dispatcherCases: new DispatcherCases({ store, identity, sealer, now }),
      approvedDispatcherDeviceId: () => identity.deviceId,
    });
    [child, parent] = [keyedDevice(), keyedDevice()];
    await register(app, child, 'android');
    await register(app, parent, 'ios');
    familyId = await pair(app, child, parent, true);
  });
  afterEach(() => app.close());

  const call = (who: KeyedDevice, method: 'GET' | 'POST' | 'PUT', url: string, body?: unknown) => client(app, now)(who, method, `/families/${familyId}${url}`, body);
  const share = (enabled = true) => call(parent, 'PUT', '/dispatcher/sharing', { enabled });

  function sealed(key: Buffer, from: KeyedDevice, type: string, body: object, over: Partial<Envelope> = {}) {
    return seal(key, randomBytes(12), { familyId, sender: from.id, id: randomUUID(), ts: clock, ...over }, encodePlaintext(type, body as Record<string, unknown>, clock));
  }
  function opening(position: object = { lat: 47.5, lon: 19, accuracy: 9, locAt: clock }) {
    const caseId = randomUUID();
    const key = randomBytes(32);
    const wrappedKey = wrapCaseKey({
      childX25519Private: child.xPrivate, childX25519Public: d(child.xPublic), childDeviceId: child.id,
      dispatcherX25519Public: d(identity.x25519Public), caseId, caseKey: key, ts: clock,
    });
    const body = { caseId, dispatcher: identity.deviceId, wrappedKey, opening: sealed(key, child, 'case_open', { incidentId: caseId, createdAt: clock, childName: 'Anna', ...position }) };
    return { caseId, key, body };
  }
  async function opened(position?: object) {
    const o = opening(position);
    expect((await call(child, 'POST', '/dispatcher/cases', o.body)).status).toBe(201);
    return o;
  }
  const say = (o: { caseId: string; key: Buffer }, from: KeyedDevice, type: string, body: object) =>
    call(from, 'POST', `/dispatcher/cases/${o.caseId}/messages`, sealed(o.key, from, type, { incidentId: o.caseId, ...body }));

  /** What a member finds in the mailbox that opens with the case key. */
  async function inbox(who: KeyedDevice, key: Buffer) {
    const { json } = await call(who, 'GET', '/messages');
    return (json.messages as { envelope: Envelope }[]).flatMap(({ envelope }) => {
      try {
        return [{ sender: envelope.sender, ...decodePlaintext(open(key, envelope))! }];
      } catch {
        return [];
      }
    });
  }

  /** A signed-in dispatcher of the organization. */
  async function dispatcher(organization: string) {
    const created = (await accounts.create({ organization, name: 'Teszt', email: `${randomUUID()}@example.test` }))!;
    const info = (await accounts.setupInfo(created.setupToken))!;
    const done = await accounts.finishSetup(created.setupToken, 'egy hosszu teszt jelszo', totpCode(unbase32(info.secret), totpStepAt(clock)));
    if (typeof done === 'string') throw new Error(done);
    const cookie = `sf_disp=${done.session}`;
    return async (method: 'GET' | 'POST', url = '', payload?: object) => {
      const res = await app.inject({ method, url: `/api/dispatcher/incidents${url}`, headers: { cookie }, ...(payload ? { payload } : {}) });
      return { status: res.statusCode, json: res.json() };
    };
  }

  it('the switch is the parent\'s, off by default, and the child sees it', async () => {
    const seen = async () => (await call(child, 'GET', '')).json.dispatcher;
    expect(await seen()).toEqual({ available: true, sharing: false, deviceId: identity.deviceId, x25519Public: identity.x25519Public });
    expect((await call(child, 'POST', '/dispatcher/cases', opening().body)).json.error).toBe('sharing_off');
    expect((await call(child, 'PUT', '/dispatcher/sharing', { enabled: true })).json.error).toBe('not_parent');
    expect((await share()).json).toEqual({ sharing: true });
    expect((await seen()).sharing).toBe(true);
    expect((await call(parent, 'POST', '/dispatcher/cases', opening().body)).json.error).toBe('not_child');
  });

  it('SOS → taken → chat both ways → closed with a reason, and the key is gone', async () => {
    await share();
    const o = await opened();
    const a = await dispatcher('Egyik Ügyelet');
    expect((await a('GET')).json.incidents).toEqual([expect.objectContaining({ id: o.caseId, childName: 'Anna', lat: 47.5, organization: null, severity: 'HIGH' })]);
    expect((await a('POST', `/${o.caseId}/chat`, { message: 'x' })).json.error).toBe('case_not_taken');
    expect((await a('POST', `/${o.caseId}/take`)).status).toBe(200);
    expect((await a('POST', `/${o.caseId}/chat`, { message: 'Látjuk, hol vagy.' })).status).toBe(201);
    expect((await say(o, parent, 'case_chat', { id: randomUUID(), senderName: 'Szülő', message: 'Úton vagyok.', atMillis: clock })).status).toBe(201);
    expect((await a('GET', `/${o.caseId}/chat`)).json.messages.map((m: { message: string }) => m.message)).toEqual(['Látjuk, hol vagy.', 'Úton vagyok.']);
    expect((await a('POST', `/${o.caseId}/resolve`, {})).status).toBe(400);
    expect((await a('POST', `/${o.caseId}/resolve`, { reason: 'SAFE', note: ' A szülő\nmegérkezett. ' })).status).toBe(200);

    const forChild = await inbox(child, o.key);
    expect(forChild.map((m) => [m.type, m.body.status ?? m.body.message])).toEqual([
      ['case_status', 'received'], ['case_status', 'taken'], ['case_chat', 'Látjuk, hol vagy.'], ['case_chat', 'Úton vagyok.'], ['case_status', 'closed'],
    ]);
    expect(forChild.filter((m) => m.type === 'case_status').every((m) => m.sender === identity.deviceId)).toBe(true);
    expect(forChild[1]!.body.organization).toBe('Egyik Ügyelet');
    expect(forChild.at(-1)!.body).toMatchObject({ reason: 'SAFE', note: 'A szülő megérkezett.' });
    expect((await inbox(parent, o.key)).some((m) => m.body.message === 'Úton vagyok.')).toBe(false); // not echoed to its sender

    expect((await store.getDispatcherIncident(o.caseId))!.sealedCaseKey).toBeNull();
    expect((await say(o, child, 'case_location', { lat: 1, lon: 1, at: clock + 1 })).json.error).toBe('case_closed');
    expect((await a('POST', `/${o.caseId}/chat`, { message: 'x' })).json.error).toBe('case_closed');
  });

  it('an SOS without a position opens at once; the position follows and never goes back in time', async () => {
    await share();
    const o = await opened({});
    expect(await store.getDispatcherIncident(o.caseId)).toMatchObject({ lat: null, lon: null, status: 'active' });
    const t = clock;
    for (const [lat, at] of [[47.1, t + 10], [47.2, t + 5], [47.3, t + 20]] as const) await say(o, child, 'case_location', { lat, lon: 19, at });
    expect(await store.getDispatcherIncident(o.caseId)).toMatchObject({ lat: 47.3, locatedAt: t + 20 });
  });

  it('the child\'s end stops the position but the case stays open', async () => {
    await share();
    const o = await opened();
    expect((await say(o, child, 'case_end', { at: clock })).status).toBe(201);
    expect((await say(o, child, 'case_location', { lat: 1, lon: 1, at: clock + 1 })).json.error).toBe('case_ended');
    expect(await store.getDispatcherIncident(o.caseId)).toMatchObject({ status: 'active', familyEndedAt: clock, lat: 47.5 });
    expect((await say(o, parent, 'case_chat', { id: randomUUID(), senderName: 'Szülő', message: 'Jól van?', atMillis: clock })).status).toBe(201);
  });

  it('one organization handles a case; the others learn only who', async () => {
    await share();
    const o = await opened();
    const [a, b] = [await dispatcher('Egyik'), await dispatcher('Másik')];
    expect((await b('GET', `/${o.caseId}`)).status).toBe(200); // new: everyone may look
    await a('POST', `/${o.caseId}/take`);
    expect((await b('GET')).json.incidents).toEqual([{ id: o.caseId, status: 'active', timestamp: clock, organization: 'Egyik', restricted: true }]);
    for (const [m, u] of [['GET', ''], ['GET', '/chat'], ['POST', '/take'], ['POST', '/chat'], ['POST', '/release'], ['POST', '/resolve']] as const) {
      const res = await b(m, `/${o.caseId}${u}`, m === 'POST' ? { message: 'x', reason: 'SAFE' } : undefined);
      expect([u, res.status, res.json.error]).toEqual([u, 403, 'case_taken']);
    }
    expect((await a('POST', `/${o.caseId}/release`)).status).toBe(200);
    expect((await b('POST', `/${o.caseId}/take`)).status).toBe(200);
    expect((await inbox(child, o.key)).map((m) => [m.body.status, m.body.organization])).toEqual([
      ['received', undefined], ['taken', 'Egyik'], ['received', undefined], ['taken', 'Másik'],
    ]);
    await b('POST', `/${o.caseId}/resolve`, { reason: 'FALSE_ALARM' });
    expect((await a('GET')).json.incidents).toEqual([]);
  });

  it('switching off deletes the keys to open cases; the dispatcher cannot write any more', async () => {
    await share();
    const o = await opened();
    const a = await dispatcher('Egyik');
    await a('POST', `/${o.caseId}/take`);
    expect((await share(false)).json).toEqual({ sharing: false });
    expect((await say(o, child, 'case_location', { lat: 1, lon: 1, at: clock + 1 })).json.error).toBe('case_closed');
    expect((await a('GET', `/${o.caseId}`)).json.incident).toMatchObject({ familyReachable: false, status: 'active' });
    expect((await a('POST', `/${o.caseId}/chat`, { message: 'x' })).json.error).toBe('family_unreachable');
    expect((await a('POST', `/${o.caseId}/resolve`, { reason: 'UNREACHABLE' })).status).toBe(200);
  });

  it('a retry is no second case; foreign ids, keys and senders are refused', async () => {
    await share();
    const o = await opened();
    expect((await call(child, 'POST', '/dispatcher/cases', o.body)).json).toEqual({ ok: true, duplicate: true });
    expect(await store.listDispatcherIncidents()).toHaveLength(1);

    const bad = async (over: object) => (await call(child, 'POST', '/dispatcher/cases', { ...opening().body, ...over })).json.error;
    expect(await bad({ dispatcher: parent.id })).toBe('dispatcher_changed');
    expect(await bad({ wrappedKey: opening().body.wrappedKey })).toBe('bad_case_key'); // another case's key
    expect(await bad({ opening: opening().body.opening })).toBe('bad_case_message');
    expect(await bad({ opening: { ...opening().body.opening, sender: parent.id } })).toBe('envelope_mismatch');

    const position = { lat: 1, lon: 1, at: clock + 1 };
    expect((await say(o, parent, 'case_location', position)).json.error).toBe('not_case_creator');
    expect((await say(o, parent, 'case_end', { at: clock })).json.error).toBe('not_case_creator');
    expect((await say({ ...o, key: randomBytes(32) }, child, 'case_location', position)).json.error).toBe('bad_case_message');
    expect((await say(o, child, 'case_status', { status: 'closed', atMillis: 1 })).json.error).toBe('bad_case_message');
    expect((await say({ ...o, caseId: randomUUID() }, child, 'case_end', { at: 1 })).json.error).toBe('unknown_case');
  });

  it('another family can neither read nor touch the case', async () => {
    await share();
    const o = await opened();
    const [c2, p2] = [keyedDevice(), newDevice()];
    await register(app, c2, 'android');
    await register(app, p2, 'ios');
    const other = await pair(app, c2, p2, true);
    const env = seal(o.key, randomBytes(12), { familyId: other, sender: c2.id, id: randomUUID(), ts: clock }, encodePlaintext('case_end', { incidentId: o.caseId, at: clock }, clock));
    const res = await client(app, now)(c2, 'POST', `/families/${other}/dispatcher/cases/${o.caseId}/messages`, env);
    expect([res.status, res.json.error]).toEqual([404, 'unknown_case']);
    expect((await client(app, now)(c2, 'POST', `/families/${familyId}/dispatcher/cases/${o.caseId}/messages`, env)).json.error).toBe('not_member');
  });

  it('a family has at most ten open cases', async () => {
    await share();
    for (let i = 0; i < MAX_OPEN_CASES; i++) await opened();
    expect((await call(child, 'POST', '/dispatcher/cases', opening().body)).json.error).toBe('too_many_cases');
  });

  it('the switch replaces an invited dispatcher, and no new invite is accepted while it is on', async () => {
    await store.insertDevice({ id: identity.deviceId, ed25519Public: identity.ed25519Public, x25519Public: identity.x25519Public, platform: 'android', pushToken: null, createdAt: clock });
    expect((await call(parent, 'POST', '/dispatcher', { deviceId: identity.deviceId })).status).toBe(201);
    await share();
    expect((await store.members(familyId)).map((m) => m.role).sort()).toEqual(['CHILD', 'PARENT']);
    expect((await call(parent, 'POST', '/dispatcher', { deviceId: identity.deviceId })).json.error).toBe('dispatcher_exists');
  });
});

import { generateKeyPairSync, randomBytes, randomUUID } from 'node:crypto';
import type { FastifyInstance, FastifyRequest } from 'fastify';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { buildApp } from '../src/api/http-routes.js';
import { registerDispatcherBridgeRoutes } from '../src/api/dispatcher-bridge-routes.js';
import { b64u, deviceIdFor, open, seal, type Envelope } from '../src/api/signature-crypto.js';
import { MemoryStore } from '../src/database/in-memory-store.js';
import type { DispatcherEvent, DispatcherSimulationPort, FamilyChatInput, FamilySosInput } from '../src/dispatcher/dispatcher-port.js';
import type { DispatcherBridge } from '../src/dispatcher/bridge/bridge.js';
import { createDispatcherBridge } from '../src/dispatcher/bridge/start-bridge.js';
import type { RelayTransport } from '../src/dispatcher/bridge/relay-client.js';
import { parseInviteLink, wrapFamilyKey } from '../src/dispatcher/bridge/wire.js';
import { RecordingPushSender } from '../src/notifications/push-notifications.js';
import { client, pair, register, type TestDevice } from './test-helpers.js';

/**
 * End to end with the real relay in-process: child + parent own a family, the parent invites the
 * bridge (§11a), the child's SOS reaches the simulation port, the dispatcher's status reaches the
 * parent as a valid `dispatcher_status`, removal stops the bridge. DEMO ONLY.
 */

const SECRET = 'bridge-secret-for-tests-0123456789abcdef';
const SESSION = { 'x-test-dispatcher': 'ok' };

interface KeyedDevice extends TestDevice {
  xPrivate: Buffer;
}

function keyedDevice(): KeyedDevice {
  const ed = generateKeyPairSync('ed25519');
  const x = generateKeyPairSync('x25519').privateKey.export({ format: 'jwk' });
  const edRaw = Buffer.from(ed.publicKey.export({ format: 'jwk' }).x!, 'base64url');
  return { id: deviceIdFor(edRaw), edPublic: b64u.encode(edRaw), xPublic: x.x!, xPrivate: b64u.decode(x.d!), privateKey: ed.privateKey };
}

class FakePort implements DispatcherSimulationPort {
  sos: FamilySosInput[] = [];
  locations: { familyId: string; incidentId: string; lat: number; lon: number }[] = [];
  chats: FamilyChatInput[] = [];
  resolved: { familyId: string; incidentId: string }[] = [];
  private listeners = new Set<(e: DispatcherEvent) => void>();
  async ingestFamilySos(input: FamilySosInput) {
    this.sos.push(input);
    return { incidentId: input.incidentId, created: true };
  }
  async updateFamilyLocation(familyId: string, incidentId: string, lat: number, lon: number) {
    this.locations.push({ familyId, incidentId, lat, lon });
  }
  async ingestFamilyChat(input: FamilyChatInput) {
    this.chats.push(input);
  }
  async resolveFromFamily(familyId: string, incidentId: string) {
    this.resolved.push({ familyId, incidentId });
  }
  onEvent(listener: (e: DispatcherEvent) => void) {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  }
  emit(e: DispatcherEvent) {
    for (const l of this.listeners) l(e);
  }
}

describe('dispatcher bridge (demo, §11a)', () => {
  let app: FastifyInstance;
  let store: MemoryStore;
  let port: FakePort;
  let bridge: DispatcherBridge;
  let child: KeyedDevice;
  let parent: KeyedDevice;
  let familyId: string;
  let familyKey: Buffer;
  let clock: number;
  const call = () => client(app);

  beforeEach(async () => {
    clock = Date.now();
    store = new MemoryStore();
    port = new FakePort();
    app = await buildApp({ store, push: new RecordingPushSender(), rateLimitPerMinute: 10_000, approvedDispatcherDeviceId: () => bridge.identity.deviceId });
    const transport: RelayTransport = async ({ method, url, headers, body }) => {
      const u = new URL(url);
      const res = await app.inject({ method: method as 'GET', url: u.pathname + u.search, headers, payload: body });
      return { status: res.statusCode, body: res.body };
    };
    const b = await createDispatcherBridge({
      store,
      port,
      transport,
      now: () => clock,
      config: { enabled: true, secret: SECRET, relayUrl: 'http://relay.test', publicBaseUrl: 'https://dispatch.example.test' },
    });
    bridge = b!;
    const requireDispatcher = async (req: FastifyRequest) => {
      if (req.headers['x-test-dispatcher'] !== 'ok') throw Object.assign(new Error('unauthorized'), { statusCode: 401 });
      return { accountId: null, name: 'Teszt', organization: 'Teszt' };
    };
    registerDispatcherBridgeRoutes(app, { store, requireDispatcher, audit: async () => {}, bridge });
    child = keyedDevice();
    parent = keyedDevice();
    await register(app, child, 'android');
    await register(app, parent, 'ios');
    familyId = await pair(app, child, parent, true);
    familyKey = randomBytes(32);
    bridge.subscribe();
    await bridge.ensureRegistered();
  });

  afterEach(async () => {
    await bridge.stop();
    await app.close();
  });

  /** The child (or parent) posts one family message sealed with the family key. */
  async function post(from: KeyedDevice, type: string, body: Record<string, unknown>, ts = Date.now()) {
    const env = seal(familyKey, randomBytes(12), { familyId, sender: from.id, id: randomUUID(), ts }, Buffer.from(JSON.stringify({ type, body, sentAt: ts })));
    const res = await call()(from, 'POST', `/families/${familyId}/messages`, env);
    expect(res.status).toBe(201);
  }

  it('1.22.0: a parent can add only the approved dispatcher device', async () => {
    const stranger = keyedDevice();
    await register(app, stranger, 'android');
    const res = await call()(parent, 'POST', `/families/${familyId}/dispatcher`, { deviceId: stranger.id });
    expect(res.status).toBe(403);
    expect(res.json).toEqual({ error: 'dispatcher_not_approved' });
    expect((await store.members(familyId)).some((m) => m.role === 'DISPATCHER')).toBe(false);
  });

  async function invite() {
    const res = await app.inject({ method: 'POST', url: '/api/dispatcher/bridge/invite', headers: SESSION });
    expect(res.statusCode).toBe(201);
    return res.json() as { inviteId: string; link: string; expiresAt: number };
  }

  /** The parent app's §11a steps 1–6. */
  async function joinBody(link: string, overrides: Record<string, unknown> = {}) {
    const p = parseInviteLink(link)!;
    const wrapped = wrapFamilyKey({
      parentX25519Private: parent.xPrivate,
      parentX25519Public: b64u.decode(parent.xPublic),
      parentDeviceId: parent.id,
      dispatcherX25519Public: b64u.decode(p.x25519Public),
      inviteId: p.inviteId,
      familyKey,
      ts: Date.now(),
    });
    return { inviteId: p.inviteId, inviteSecret: p.inviteSecret, familyId, parentDeviceId: parent.id, parentX25519: parent.xPublic, childName: '  Anna  ', wrappedFamilyKey: wrapped, ...overrides };
  }

  async function join(body: unknown) {
    return app.inject({ method: 'POST', url: '/api/dispatcher/bridge/join', headers: { 'content-type': 'application/json' }, payload: JSON.stringify(body) });
  }

  async function inviteAndJoin() {
    const inv = await invite();
    const d = parseInviteLink(inv.link)!.deviceId;
    expect((await call()(parent, 'POST', `/families/${familyId}/dispatcher`, { deviceId: d })).status).toBe(201);
    const res = await join(await joinBody(inv.link));
    expect(res.statusCode).toBe(201);
    expect(res.json()).toEqual({ ok: true, dispatcherName: 'SafeFrame Diszpécser (DEMÓ)' });
    return inv;
  }

  it('invite link carries the public URL, the bridge identity and a 15-minute expiry', async () => {
    const inv = await invite();
    const p = parseInviteLink(inv.link)!;
    expect(p.baseUrl).toBe('https://dispatch.example.test');
    expect(p.deviceId).toBe(bridge.identity.deviceId);
    expect(p.x25519Public).toBe(bridge.identity.x25519Public);
    expect(b64u.decode(p.inviteId)).toHaveLength(16);
    expect(b64u.decode(p.inviteSecret)).toHaveLength(16);
    expect(inv.expiresAt).toBe(clock + 15 * 60_000);
    // Only a hash of the secret is stored.
    const row = await store.getDispatcherBridgeInvite(inv.inviteId);
    expect(row!.secretHash).not.toContain(p.inviteSecret);
    expect((await app.inject({ method: 'POST', url: '/api/dispatcher/bridge/invite' })).statusCode).toBe(401);
  });

  it('SOS in, status out, chat both ways, resolve, then removal stops the bridge', async () => {
    await inviteAndJoin();
    const fams = await app.inject({ method: 'GET', url: '/api/dispatcher/bridge/families', headers: SESSION });
    expect(fams.json().families).toEqual([expect.objectContaining({ familyId, childName: 'Anna', state: 'active' })]);

    // The child's dual-send: location, legacy SOS signal (with its fix), sos_incident.
    const incidentId = randomUUID();
    const now = Date.now();
    await post(child, 'location', { lat: 47.49, lon: 19.04, accuracy: 12, speed: 0, at: now - 1000 });
    await post(child, 'signal', { category: 'SOS', severity: 'HIGH', atMillis: now, lat: 47.5, lon: 19.05, accuracy: 8, speed: 0, locAt: now - 500 });
    await post(child, 'sos_incident', { id: incidentId, createdAt: now });
    // Ignored: other types, and SOS from a parent.
    await post(child, 'heartbeat', { usedMinutes: 10 });
    await post(parent, 'sos_incident', { id: randomUUID(), createdAt: now });
    await bridge.tick();

    expect(port.sos).toEqual([{ familyId, incidentId, childName: 'Anna', lat: 47.5, lon: 19.05, accuracy: 8, atMillis: now, kind: 'sos' }]);

    // dispatcher → family
    port.emit({ kind: 'status', familyId, incidentId, status: 'units_dispatched', message: '2 egység úton', estimatedArrivalMin: 8.4, atMillis: now });
    port.emit({ kind: 'status', familyId: null, incidentId, status: 'received', atMillis: now }); // not bridged
    port.emit({ kind: 'status', familyId: 'f_somebodyelse', incidentId, status: 'received', atMillis: now });
    await bridge.flushOutbox();
    const got = await call()(parent, 'GET', `/families/${familyId}/messages?since=0`);
    const fromBridge = (got.json.messages as { envelope: Envelope }[]).map((m) => m.envelope).filter((e) => e.sender === bridge.identity.deviceId);
    expect(fromBridge).toHaveLength(1);
    const pt = JSON.parse(open(familyKey, fromBridge[0]!).toString('utf8'));
    expect(pt.type).toBe('dispatcher_status');
    expect(pt.body).toEqual({ incidentId, status: 'units_dispatched', atMillis: now, message: '2 egység úton', estimatedArrivalMin: 8 });
    // The relay lists the sender as DISPATCHER (what the apps check).
    const members = await call()(parent, 'GET', `/families/${familyId}`);
    expect(members.json.members).toContainEqual(expect.objectContaining({ deviceId: bridge.identity.deviceId, role: 'DISPATCHER' }));

    // Same status within 30 s and a sub-minute ETA move → not re-sent.
    port.emit({ kind: 'status', familyId, incidentId, status: 'units_dispatched', estimatedArrivalMin: 8, atMillis: now + 1 });
    expect(bridge.outboxSize()).toBe(0);

    // A parent's reply and a newer child location reach the port; body senderRole is ignored.
    await post(parent, 'dispatcher_chat', { id: 'm2', incidentId, senderName: 'Anyuka', senderRole: 'DISPATCHER', message: ' Úton  vagyunk ', atMillis: now + 2000 });
    await post(child, 'location', { lat: 47.51, lon: 19.06, accuracy: 5, speed: 1, at: now + 3000 });
    await bridge.tick();
    expect(port.chats).toEqual([{ familyId, incidentId, id: 'm2', senderName: 'Anyuka', senderRole: 'PARENT', message: 'Úton vagyunk', atMillis: now + 2000 }]);
    expect(port.locations).toContainEqual({ familyId, incidentId, lat: 47.51, lon: 19.06 });

    // The child closes the SOS.
    await post(child, 'sos_resolve', { incidentId, resolvedAt: now + 4000 });
    await bridge.tick();
    expect(port.resolved).toEqual([{ familyId, incidentId }]);

    // Cursor acked and persisted.
    const row = await store.getDispatcherBridgeFamily(familyId);
    expect(row!.cursor).toBeGreaterThan(0);
    expect(row!.sealedFamilyKey).toMatch(/^v1\./);

    // The parent removes the dispatcher → next poll: removed, key gone, no more sending.
    expect((await call()(parent, 'DELETE', `/families/${familyId}/dispatcher`)).status).toBe(204);
    await bridge.tick();
    const after = await store.getDispatcherBridgeFamily(familyId);
    expect(after).toEqual(expect.objectContaining({ state: 'removed', sealedFamilyKey: null }));
    expect(bridge.activeFamilyIds()).toEqual([]);
    port.emit({ kind: 'chat', familyId, incidentId, id: 'x', senderName: 'D', message: 'hello', atMillis: now });
    expect(bridge.outboxSize()).toBe(0);
  });

  it('a legacy-only SOS is held 10 s, then becomes its own incident', async () => {
    await inviteAndJoin();
    const now = Date.now();
    await post(child, 'signal', { category: 'SOS', severity: 'HIGH', atMillis: now, lat: 47.1, lon: 19.1, accuracy: 20, speed: 0, locAt: now });
    await post(child, 'signal', { category: 'BULLYING', severity: 'MEDIUM', atMillis: now });
    await bridge.tick();
    expect(port.sos).toHaveLength(0);
    clock += 10_001;
    await bridge.tick();
    expect(port.sos).toHaveLength(1);
    expect(port.sos[0]).toEqual(expect.objectContaining({ familyId, lat: 47.1, lon: 19.1, atMillis: now }));
    expect(port.sos[0]!.incidentId).toMatch(/^[0-9a-f-]{36}$/);
  });

  it('§11b: a quiet dispatcher_request from the child opens, follows the location and closes', async () => {
    await inviteAndJoin();
    const id = randomUUID();
    const now = Date.now();
    await post(child, 'dispatcher_request', { id, active: true, at: now, lat: 47.3, lon: 19.3, accuracy: 9, locAt: now - 100 });
    // A parent cannot open one, and a repeat of the same id is not a second incident.
    await post(parent, 'dispatcher_request', { id: randomUUID(), active: true, at: now, lat: 1, lon: 1 });
    await post(child, 'dispatcher_request', { id, active: true, at: now, lat: 47.3, lon: 19.3 });
    // A legacy SOS right after it is never linked to the request.
    await post(child, 'signal', { category: 'SOS', severity: 'HIGH', atMillis: now + 1000, lat: 47.31, lon: 19.31, accuracy: 5, speed: 0, locAt: now + 1000 });
    await bridge.tick();
    expect(port.sos).toEqual([{ familyId, incidentId: id, childName: 'Anna', lat: 47.3, lon: 19.3, accuracy: 9, atMillis: now, kind: 'request' }]);

    await post(child, 'location', { lat: 47.35, lon: 19.35, accuracy: 4, speed: 0, at: now + 2000 });
    await bridge.tick();
    expect(port.locations).toContainEqual({ familyId, incidentId: id, lat: 47.35, lon: 19.35 });

    // Only the creator closes it; the parent's close is ignored.
    await post(parent, 'dispatcher_request', { id, active: false, at: now + 3000 });
    await bridge.tick();
    expect(port.resolved).toEqual([]);
    await post(child, 'dispatcher_request', { id, active: false, at: now + 4000 });
    await bridge.tick();
    expect(port.resolved).toEqual([{ familyId, incidentId: id }]);
  });

  it('an sos_incident without any fix waits for the next location', async () => {
    await inviteAndJoin();
    const id = randomUUID();
    const now = Date.now();
    await post(child, 'signal', { category: 'SOS', severity: 'HIGH', atMillis: now });
    await post(child, 'sos_incident', { id, createdAt: now });
    await bridge.tick();
    expect(port.sos).toHaveLength(0);
    await post(child, 'location', { lat: 46.9, lon: 18.9, accuracy: 30, speed: 0, at: now + 5000 });
    await bridge.tick();
    expect(port.sos).toEqual([expect.objectContaining({ incidentId: id, lat: 46.9, lon: 18.9 })]);
  });

  it('skips the mailbox history from before the invite', async () => {
    const now = Date.now();
    await post(child, 'location', { lat: 47, lon: 19, accuracy: 5, speed: 0, at: now });
    await post(child, 'sos_incident', { id: randomUUID(), createdAt: now });
    await inviteAndJoin();
    await bridge.tick();
    expect(port.sos).toHaveLength(0);
  });

  it('refuses wrong secrets, reuse, expiry, a non-member dispatcher and a wrong parent key', async () => {
    const inv = await invite();
    const d = parseInviteLink(inv.link)!.deviceId;
    // Dispatcher not yet added on the relay.
    expect((await join(await joinBody(inv.link))).json()).toEqual({ error: 'dispatcher_not_member' });
    await call()(parent, 'POST', `/families/${familyId}/dispatcher`, { deviceId: d });
    expect((await join(await joinBody(inv.link, { inviteSecret: b64u.encode(randomBytes(16)) }))).statusCode).toBe(403);
    expect((await join(await joinBody(inv.link, { parentX25519: child.xPublic }))).json()).toEqual({ error: 'parent_key_mismatch' });
    expect((await join(await joinBody(inv.link, { parentDeviceId: child.id }))).json()).toEqual({ error: 'parent_not_member' });
    const bad = await joinBody(inv.link);
    expect((await join({ ...bad, wrappedFamilyKey: { ...bad.wrappedFamilyKey, ts: bad.wrappedFamilyKey.ts + 1 } })).json()).toEqual({ error: 'bad_wrapped_key' });
    expect((await join({ ...bad, familyId: 'bad id!' })).json()).toEqual({ error: 'invalid_request' });
    expect((await join(await joinBody(inv.link))).statusCode).toBe(201);
    const again = await join(await joinBody(inv.link));
    expect([again.statusCode, again.json()]).toEqual([409, { error: 'invite_used' }]);
    const late = await invite();
    clock += 15 * 60_000 + 1;
    const res = await join(await joinBody(late.link));
    expect([res.statusCode, res.json()]).toEqual([410, { error: 'invite_expired' }]);
  });

  it('relay 1.20.0: the dispatcher member starts at the family cursor, not at 0', async () => {
    await post(child, 'location', { lat: 47.5, lon: 19.04, accuracy: 10, at: Date.now() });
    const before = await store.maxCursor(familyId);
    expect(before).toBeGreaterThan(0);
    await inviteAndJoin();
    const row = (await store.members(familyId)).find((m) => m.role === 'DISPATCHER');
    expect(row!.ackCursor).toBe(before);
  });

  it('the dashboard can remove the dispatcher from a family', async () => {
    await inviteAndJoin();
    const res = await app.inject({ method: 'DELETE', url: `/api/dispatcher/bridge/families/${familyId}`, headers: SESSION });
    expect(res.json()).toEqual({ ok: true, state: 'removed', relayLeft: true });
    const members = await call()(parent, 'GET', `/families/${familyId}`);
    expect(members.json.members.some((m: { role: string }) => m.role === 'DISPATCHER')).toBe(false);
    expect(bridge.activeFamilyIds()).toEqual([]);
    expect((await app.inject({ method: 'DELETE', url: '/api/dispatcher/bridge/families/f_nope', headers: SESSION })).statusCode).toBe(404);
  });

  it('a restarted bridge reloads its identity and families from the store', async () => {
    await inviteAndJoin();
    const again = await createDispatcherBridge({
      store,
      port,
      transport: async () => ({ status: 500, body: '' }),
      config: { enabled: true, secret: SECRET, relayUrl: 'http://relay.test' },
    });
    expect(again!.identity.deviceId).toBe(bridge.identity.deviceId);
    await expect(createDispatcherBridge({ store, port, config: { enabled: true, secret: 'z'.repeat(40), relayUrl: 'http://x' } })).rejects.toThrow();
    await expect(createDispatcherBridge({ store, port, config: { enabled: true, secret: 'short', relayUrl: 'http://x' } })).rejects.toThrow();
    expect(await createDispatcherBridge({ store, port, config: { enabled: false } })).toBeNull();
  });
});

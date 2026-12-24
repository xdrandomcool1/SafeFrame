import { createSign, generateKeyPairSync, randomBytes, randomUUID } from 'node:crypto';
import { EventEmitter } from 'node:events';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { GoogleTokenError, googleVerifier } from '../src/api/google-signin-verify.js';
import { HttpError } from '../src/api/http-error.js';
import { b64u, seal } from '../src/api/signature-crypto.js';
import { MemoryStore } from '../src/database/in-memory-store.js';
import type { DispatcherIncidentRow } from '../src/database/store-interface.js';
import { DispatcherBridge } from '../src/dispatcher/bridge/bridge.js';
import { AtRestSealer, generateIdentity } from '../src/dispatcher/bridge/identity.js';
import { RelayClient, type RelayTransport } from '../src/dispatcher/bridge/relay-client.js';
import {
  decodePlaintext,
  encodePlaintext,
  parseDispatcherRequest,
  parseEnvelope,
  parseFamilyChat,
  parseLegacySos,
  parseLocation,
  parseSosIncident,
  parseSosResolve,
} from '../src/dispatcher/bridge/wire.js';
import {
  parseCaseChat,
  parseCaseEnd,
  parseCaseLocation,
  parseCaseOpen,
  wrapCaseKey,
} from '../src/dispatcher/case-wire.js';
import { DispatcherCases } from '../src/dispatcher/cases.js';
import type { DispatcherSimulationPort } from '../src/dispatcher/dispatcher-port.js';
import { Apns, Fcm } from '../src/notifications/push-notifications.js';
import { detectionLogIn, type DetectionBatch } from '../src/telemetry/detection-log-storage.js';
import { keyedDevice } from './test-helpers.js';

const DAY_MS = 24 * 3600_000;

function makeBatch(framesCount: number, t: number): DetectionBatch {
  return {
    appVersion: '4.3.3',
    model: 'safeframe_vision_320.onnx',
    frames: { 'com.example.app': framesCount },
    events: [{ t, app: 'com.example.app', cls: 3, s: 0.85, a: 0.05, m: true }],
  };
}

// --------------------------------------------------------------------------- Fixes #1 & #2: DetectionLog

describe('fix #1 & #2: DetectionLog UTC day window and dailyBytes pruning', () => {
  let dir: string;

  beforeEach(() => {
    dir = mkdtempSync(join(tmpdir(), 'sf-det-fixes-'));
  });
  afterEach(() => {
    rmSync(dir, { recursive: true, force: true });
  });

  it('summary(days) includes the oldest partial UTC day covered by since = now - days * DAY_MS', async () => {
    const log = detectionLogIn(dir);
    const now = Date.parse('2026-05-10T10:00:00Z'); // since for days=1 is 2026-05-09T10:00:00Z
    const tooOld = Date.parse('2026-05-09T09:00:00Z');
    const prevUtcDayInWindow = Date.parse('2026-05-09T18:00:00Z');
    const todayInWindow = Date.parse('2026-05-10T06:00:00Z');

    await log.append('dev-1', makeBatch(10, tooOld), tooOld);
    await log.append('dev-1', makeBatch(20, prevUtcDayInWindow), prevUtcDayInWindow);
    await log.append('dev-1', makeBatch(30, todayInWindow), todayInWindow);

    const s = await log.summary(1, undefined, now);
    expect(s.frames).toBe(50);
    expect(s.detections).toBe(2);
    expect(s.byDay.map((d) => d.day)).toEqual(['2026-05-09', '2026-05-10']);
  });

  it('prunes stale UTC day entries from dailyBytes during maintain() and on day rollover', async () => {
    const log = detectionLogIn(dir);
    const day1 = Date.parse('2026-05-10T12:00:00Z');
    const day2 = day1 + DAY_MS;
    const day3 = day2 + DAY_MS;

    await log.append('dev-1', makeBatch(5, day1), day1);
    await log.append('dev-2', makeBatch(5, day1), day1);
    await log.append('dev-3', makeBatch(5, day1), day1);
    expect(log.dailyBytesCount?.()).toBe(3);

    // maintain() on the next UTC day removes all prior-day entries.
    await log.maintain(day2);
    expect(log.dailyBytesCount?.()).toBe(0);

    // Appending on a new UTC day also prunes prior-day entries even before maintain() runs.
    await log.append('dev-a', makeBatch(5, day2), day2);
    await log.append('dev-b', makeBatch(5, day2), day2);
    expect(log.dailyBytesCount?.()).toBe(2);

    await log.append('dev-c', makeBatch(5, day3), day3);
    expect(log.dailyBytesCount?.()).toBe(1);
  });
});

// --------------------------------------------------------------------------- Fix #3: APNs & FCM push hardening

describe('fix #3: APNs timeout/close/resume/goaway and FCM timeout/body cancellation', () => {
  const { privateKey: apnsKey } = generateKeyPairSync('ec', { namedCurve: 'prime256v1' });
  const apnsCfg = {
    teamId: 'TEAM123456',
    keyId: 'KEY1234567',
    privateKeyP8: apnsKey.export({ type: 'pkcs8', format: 'pem' }).toString(),
    topic: 'com.example.safeframe',
    production: false,
  };

  class FakeH2Stream extends EventEmitter {
    closed = false;
    resumed = false;
    timeoutMs: number | null = null;
    private timeoutCb: (() => void) | null = null;

    setTimeout(ms: number, cb: () => void) {
      this.timeoutMs = ms;
      this.timeoutCb = cb;
      return this;
    }
    triggerTimeout() {
      this.timeoutCb?.();
    }
    close() {
      this.closed = true;
      this.emit('close');
    }
    resume() {
      this.resumed = true;
      return this;
    }
    end() {
      return this;
    }
  }

  class FakeH2Session extends EventEmitter {
    closed = false;
    destroyed = false;
    streams: FakeH2Stream[] = [];
    request() {
      const s = new FakeH2Stream();
      this.streams.push(s);
      return s;
    }
    close() {
      this.closed = true;
      this.emit('close');
    }
  }

  it('Apns.send rejects on timeout and closes the stream (no hanging Promise)', async () => {
    const session = new FakeH2Session();
    const apns = new Apns(apnsCfg, (() => session) as unknown as typeof import('node:http2').connect);

    const p = apns.send('tok1', { familyId: 'f1', cursor: 1 });
    const stream = session.streams[0]!;
    expect(stream.timeoutMs).toBe(10_000);
    stream.triggerTimeout();

    await expect(p).rejects.toThrow('apns timeout');
    expect(stream.closed).toBe(true);
  });

  it('Apns.send rejects if stream closes before a response header arrives', async () => {
    const session = new FakeH2Session();
    const apns = new Apns(apnsCfg, (() => session) as unknown as typeof import('node:http2').connect);

    const p = apns.send('tok1', { familyId: 'f1', cursor: 1 });
    session.streams[0]!.emit('close');

    await expect(p).rejects.toThrow('apns stream closed');
  });

  it('Apns.send resumes the stream on response and reconnects after goaway or close', async () => {
    const sessions: FakeH2Session[] = [];
    const connectFn = vi.fn(() => {
      const s = new FakeH2Session();
      sessions.push(s);
      return s;
    });
    const apns = new Apns(apnsCfg, connectFn as unknown as typeof import('node:http2').connect);

    const p1 = apns.send('tok1', { familyId: 'f1', cursor: 1 });
    const s1 = sessions[0]!.streams[0]!;
    s1.emit('response', { ':status': 200 });
    s1.emit('close');
    expect(await p1).toBe(200);
    expect(s1.resumed).toBe(true);
    expect(connectFn).toHaveBeenCalledTimes(1);

    // GOAWAY clears the cached session so the next send opens a fresh one.
    sessions[0]!.emit('goaway');
    const p2 = apns.send('tok2', { familyId: 'f1', cursor: 2 });
    sessions[1]!.streams[0]!.emit('response', { ':status': 200 });
    expect(await p2).toBe(200);
    expect(connectFn).toHaveBeenCalledTimes(2);

    // Session close also clears the cached session.
    sessions[1]!.emit('close');
    const p3 = apns.send('tok3', { familyId: 'f1', cursor: 3 });
    sessions[2]!.streams[0]!.emit('response', { ':status': 410 });
    expect(await p3).toBe(410);
    expect(connectFn).toHaveBeenCalledTimes(3);
  });

  it('Fcm passes AbortSignal.timeout on oauth + send and cancels the send response body', async () => {
    const { privateKey } = generateKeyPairSync('rsa', { modulusLength: 2048 });
    const serviceAccountJson = JSON.stringify({
      project_id: 'proj-test',
      client_email: 'fcm@proj-test.iam.gserviceaccount.com',
      private_key: privateKey.export({ type: 'pkcs8', format: 'pem' }).toString(),
    });

    const signals: (AbortSignal | null | undefined)[] = [];
    const cancelSpy = vi.fn(async () => undefined);

    const fetchFn = vi.fn(async (url: string | URL | Request, init?: RequestInit) => {
      signals.push(init?.signal);
      if (String(url).includes('oauth2.googleapis.com')) {
        return new Response(JSON.stringify({ access_token: 'tok-abc', expires_in: 3600 }), { status: 200 });
      }
      return {
        status: 200,
        ok: true,
        body: { cancel: cancelSpy },
      } as unknown as Response;
    });

    const fcm = new Fcm({ serviceAccountJson }, fetchFn as unknown as typeof fetch, 5_000);
    const status = await fcm.send('dev-token', { familyId: 'f1', cursor: 7 });

    expect(status).toBe(200);
    expect(fetchFn).toHaveBeenCalledTimes(2);
    expect(signals[0]).toBeInstanceOf(AbortSignal);
    expect(signals[1]).toBeInstanceOf(AbortSignal);
    expect(cancelSpy).toHaveBeenCalledTimes(1);
  });
});

// --------------------------------------------------------------------------- Fix #4: Google JWKS refresh on unknown_kid

describe('fix #4: googleVerifier refreshes JWKS on unknown_kid with 60 s cooldown', () => {
  const k1 = generateKeyPairSync('rsa', { modulusLength: 2048 });
  const k2 = generateKeyPairSync('rsa', { modulusLength: 2048 });
  const k3 = generateKeyPairSync('rsa', { modulusLength: 2048 });
  const jwk1 = { ...k1.publicKey.export({ format: 'jwk' }), kid: 'k1', alg: 'RS256', use: 'sig' };
  const jwk2 = { ...k2.publicKey.export({ format: 'jwk' }), kid: 'k2', alg: 'RS256', use: 'sig' };
  const jwk3 = { ...k3.publicKey.export({ format: 'jwk' }), kid: 'k3', alg: 'RS256', use: 'sig' };

  function signJwt(privateKey: typeof k1.privateKey, kid: string, clockMs: number) {
    const enc = (o: unknown) => Buffer.from(JSON.stringify(o)).toString('base64url');
    const payload = {
      iss: 'https://accounts.google.com',
      aud: 'web-client',
      sub: `user-${kid}`,
      exp: Math.floor(clockMs / 1000) + 300,
      iat: Math.floor(clockMs / 1000),
    };
    const head = `${enc({ alg: 'RS256', kid, typ: 'JWT' })}.${enc(payload)}`;
    const sig = createSign('RSA-SHA256').update(head).sign(privateKey).toString('base64url');
    return `${head}.${sig}`;
  }

  it('force-refreshes once on rotated kid and rate-limits subsequent unknown_kid refreshes to 60 s', async () => {
    let clock = 1_800_000_000_000;
    let published = [jwk1];
    let fetches = 0;
    const fetchFn = (async () => {
      fetches += 1;
      return new Response(JSON.stringify({ keys: published }), {
        headers: { 'cache-control': 'public, max-age=3600' },
      });
    }) as typeof fetch;

    const verify = googleVerifier(['web-client'], fetchFn, () => clock);

    // Initial verification caches [k1].
    expect(await verify(signJwt(k1.privateKey, 'k1', clock))).toEqual({ sub: 'user-k1' });
    expect(fetches).toBe(1);

    // Key rotates to include k2 while cache is still fresh (max-age=3600).
    clock += 5_000;
    published = [jwk1, jwk2];
    expect(await verify(signJwt(k2.privateKey, 'k2', clock))).toEqual({ sub: 'user-k2' });
    expect(fetches).toBe(2);

    // Another unknown kid within the 60 s cooldown must NOT trigger another fetch.
    clock += 10_000;
    published = [jwk1, jwk2, jwk3];
    await expect(verify(signJwt(k3.privateKey, 'k3', clock))).rejects.toThrow(GoogleTokenError);
    await expect(verify(signJwt(k3.privateKey, 'k3', clock))).rejects.toThrow('unknown_kid');
    expect(fetches).toBe(2);

    // Once 60 s have elapsed since the last forced refresh, k3 triggers a refresh and succeeds.
    clock += 50_000; // 60 s after the forced refresh at +5s
    expect(await verify(signJwt(k3.privateKey, 'k3', clock))).toEqual({ sub: 'user-k3' });
    expect(fetches).toBe(3);
  });
});

// --------------------------------------------------------------------------- Fix #5: Fractional / out-of-int64 timestamps

describe('fix #5: dispatcher wire parsers and cases reject fractional and out-of-int64 timestamps', () => {
  const incId = randomUUID();
  const badTimestamps = [1_700_000_000_000.5, -1, -1e25, 1e25, Number.MAX_SAFE_INTEGER + 1, Number.NaN, Infinity];

  it('case-wire parsers reject fractional, negative and out-of-int64 timestamps', () => {
    for (const bad of badTimestamps) {
      expect(parseCaseOpen({ incidentId: incId, createdAt: bad })).toBeNull();
      expect(parseCaseLocation({ incidentId: incId, lat: 47.5, lon: 19, at: bad })).toBeNull();
      expect(parseCaseEnd({ incidentId: incId, at: bad })).toBeNull();
      expect(parseCaseChat({ id: 'c1', incidentId: incId, senderName: 'A', message: 'hi', atMillis: bad })).toBeNull();
    }
    // Fractional locAt in case_open falls back to the validated integer createdAt instead of leaking a float.
    const opened = parseCaseOpen({ incidentId: incId, createdAt: 1_700_000_000_000, lat: 47.5, lon: 19, locAt: 1_700_000_000_000.5 });
    expect(opened?.fix?.at).toBe(1_700_000_000_000);
  });

  it('bridge wire parsers reject fractional, negative and out-of-int64 timestamps', () => {
    for (const bad of badTimestamps) {
      expect(parseSosIncident({ id: incId, createdAt: bad })).toBeNull();
      expect(parseSosResolve({ incidentId: incId, resolvedAt: bad })).toBeNull();
      expect(parseDispatcherRequest({ id: incId, active: true, at: bad })).toBeNull();
      expect(parseFamilyChat({ id: 'm1', incidentId: incId, senderName: 'A', message: 'hi', atMillis: bad })).toBeNull();
      expect(parseEnvelope({ v: 1, id: '1', familyId: 'f1', sender: 'd1', ts: bad, nonce: 'n', ct: 'c' })).toBeNull();
      expect(parseLocation({ lat: 47.5, lon: 19, at: bad }, bad)).toBeNull();
      expect(parseLegacySos({ category: 'SOS', atMillis: bad }, bad)).toBeNull();
    }
    // decodePlaintext sanitizes fractional/negative sentAt to 0.
    const pt = decodePlaintext(Buffer.from(JSON.stringify({ type: 'location', body: {}, sentAt: 1_700_000_000_000.5 })));
    expect(pt?.sentAt).toBe(0);
    // parseLocation with bad body.at falls back to a valid safe-int sentAt.
    expect(parseLocation({ lat: 47.5, lon: 19, at: 1_700_000_000_000.5 }, 1_700_000_000_000)?.at).toBe(1_700_000_000_000);
  });

  it('DispatcherCases.open and receive reject fractional/out-of-int64 timestamps with 400', async () => {
    const store = new MemoryStore();
    const identity = generateIdentity();
    const sealer = new AtRestSealer('k'.repeat(32));
    const clock = 1_700_000_000_000;
    const cases = new DispatcherCases({ store, identity, sealer, now: () => clock });
    cases.bindDelivery(async () => undefined);

    const child = keyedDevice();
    const caseKey = randomBytes(32);
    const makeOpen = (caseId: string, createdAt: number) => {
      const wrappedKey = wrapCaseKey({
        childX25519Private: child.xPrivate,
        childX25519Public: b64u.decode(child.xPublic),
        childDeviceId: child.id,
        dispatcherX25519Public: b64u.decode(identity.x25519Public),
        caseId,
        caseKey,
        ts: clock,
      });
      const opening = seal(
        caseKey,
        randomBytes(12),
        { familyId: 'f1', sender: child.id, id: randomUUID(), ts: clock },
        encodePlaintext('case_open', { incidentId: caseId, createdAt }, clock),
      );
      return { caseId, dispatcher: identity.deviceId, wrappedKey, opening };
    };

    await expect(cases.open('f1', { id: child.id, x25519Public: child.xPublic }, makeOpen(randomUUID(), 1_700_000_000_000.5))).rejects.toMatchObject({
      status: 400,
      code: 'bad_case_message',
    });

    const validCaseId = randomUUID();
    expect(await cases.open('f1', { id: child.id, x25519Public: child.xPublic }, makeOpen(validCaseId, clock))).toBe(true);

    const badChat = seal(
      caseKey,
      randomBytes(12),
      { familyId: 'f1', sender: child.id, id: randomUUID(), ts: clock },
      encodePlaintext('case_chat', { id: 'c1', incidentId: validCaseId, senderName: 'Anna', message: 'hi', atMillis: -1e25 }, clock),
    );
    await expect(cases.receive('f1', validCaseId, { deviceId: child.id, role: 'CHILD' }, badChat)).rejects.toMatchObject({
      status: 400,
      code: 'bad_case_message',
    });
  });
});

// --------------------------------------------------------------------------- Fix #6: DispatcherBridge unknown_device self-healing

describe('fix #6: DispatcherBridge resets registered=false on 401 unknown_device', () => {
  const noopPort: DispatcherSimulationPort = {
    ingestFamilySos: async (i) => ({ incidentId: i.incidentId, created: true }),
    updateFamilyLocation: async () => undefined,
    ingestFamilyChat: async () => undefined,
    resolveFromFamily: async () => undefined,
    onEvent: () => () => undefined,
  };

  it('re-registers on the next tick after a relay call returns 401 unknown_device', async () => {
    const store = new MemoryStore();
    const identity = generateIdentity();
    const sealer = new AtRestSealer('s'.repeat(32));
    const clock = 1_700_000_000_000;

    let registerCalls = 0;
    let returnUnknownDevice = false;

    const transport: RelayTransport = async ({ method, url }) => {
      const path = new URL(url).pathname;
      if (method === 'POST' && path === '/devices') {
        registerCalls += 1;
        return { status: 200, body: '{}' };
      }
      if (returnUnknownDevice) {
        return { status: 401, body: JSON.stringify({ error: 'unknown_device' }) };
      }
      return { status: 200, body: JSON.stringify({ members: [{ deviceId: identity.deviceId, role: 'DISPATCHER' }], messages: [], next: 0, more: false }) };
    };

    const familyKey = randomBytes(32);
    await store.upsertDispatcherBridgeFamily({
      familyId: 'f_heal',
      childName: 'Anna',
      parentDeviceId: 'p1',
      sealedFamilyKey: sealer.seal('family-key|f_heal', familyKey),
      cursor: 0,
      joinedAt: clock,
      lastSeenAt: clock,
      state: 'active',
    });

    const relay = new RelayClient({ baseUrl: 'http://relay.test', identity, transport, now: () => clock });
    const bridge = new DispatcherBridge({ store, port: noopPort, relay, identity, sealer, now: () => clock });

    // First tick registers once.
    await bridge.tick();
    expect(registerCalls).toBe(1);

    // Second tick skips registration while still known.
    await bridge.tick();
    expect(registerCalls).toBe(1);

    // Relay forgets the device and returns 401 unknown_device on poll.
    returnUnknownDevice = true;
    await bridge.tick();
    expect(registerCalls).toBe(1);

    // Next tick must self-heal by calling POST /devices again.
    returnUnknownDevice = false;
    await bridge.tick();
    expect(registerCalls).toBe(2);
  });
});

// --------------------------------------------------------------------------- Fix #7: DispatcherCases race & stale sealedCaseKey

describe('fix #7: DispatcherCases.open race conflict and stale sealedCaseKey snapshot', () => {
  it('open() throws 409 case_conflict and does not send received to another family on concurrent insert race', async () => {
    const store = new MemoryStore();
    const identity = generateIdentity();
    const sealer = new AtRestSealer('r'.repeat(32));
    const clock = 1_700_000_000_000;
    const delivered: { familyId: string }[] = [];

    const caseId = randomUUID();
    const childA = keyedDevice();
    const childB = keyedDevice();

    // Simulate another family winning the DB insert between getDispatcherIncident and insertDispatcherIncident.
    const origInsert = store.insertDispatcherIncident.bind(store);
    store.insertDispatcherIncident = async (row) => {
      if (row.familyId === 'family-B') {
        await origInsert({ ...row, familyId: 'family-A', createdBy: childA.id, sealedCaseKey: sealer.seal(`case-key|${caseId}`, randomBytes(32)) });
      }
      await origInsert(row); // ON CONFLICT DO NOTHING keeps family-A's row
    };

    const cases = new DispatcherCases({ store, identity, sealer, now: () => clock });
    cases.bindDelivery(async (familyId) => {
      delivered.push({ familyId });
    });

    const keyB = randomBytes(32);
    const wrappedKey = wrapCaseKey({
      childX25519Private: childB.xPrivate,
      childX25519Public: b64u.decode(childB.xPublic),
      childDeviceId: childB.id,
      dispatcherX25519Public: b64u.decode(identity.x25519Public),
      caseId,
      caseKey: keyB,
      ts: clock,
    });
    const opening = seal(
      keyB,
      randomBytes(12),
      { familyId: 'family-B', sender: childB.id, id: randomUUID(), ts: clock },
      encodePlaintext('case_open', { incidentId: caseId, createdAt: clock }, clock),
    );

    await expect(
      cases.open('family-B', { id: childB.id, x25519Public: childB.xPublic }, { caseId, dispatcher: identity.deviceId, wrappedKey, opening }),
    ).rejects.toSatisfy((err: unknown) => err instanceof HttpError && err.status === 409 && err.code === 'case_conflict');

    // Family A must NOT have received a spurious 'received' status from Family B's failed open.
    expect(delivered).toEqual([]);
  });

  it('sendStatus and sendEvent re-read the store and send nothing after concurrent withdraw()', async () => {
    const store = new MemoryStore();
    const identity = generateIdentity();
    const sealer = new AtRestSealer('w'.repeat(32));
    const clock = 1_700_000_000_000;
    const delivered: string[] = [];

    const cases = new DispatcherCases({ store, identity, sealer, now: () => clock });
    cases.bindDelivery(async (familyId) => {
      delivered.push(familyId);
    });

    const child = keyedDevice();
    const caseId = randomUUID();
    const caseKey = randomBytes(32);
    const wrappedKey = wrapCaseKey({
      childX25519Private: child.xPrivate,
      childX25519Public: b64u.decode(child.xPublic),
      childDeviceId: child.id,
      dispatcherX25519Public: b64u.decode(identity.x25519Public),
      caseId,
      caseKey,
      ts: clock,
    });
    const opening = seal(
      caseKey,
      randomBytes(12),
      { familyId: 'f1', sender: child.id, id: randomUUID(), ts: clock },
      encodePlaintext('case_open', { incidentId: caseId, createdAt: clock }, clock),
    );

    await cases.open('f1', { id: child.id, x25519Public: child.xPublic }, { caseId, dispatcher: identity.deviceId, wrappedKey, opening });
    expect(delivered).toEqual(['f1']); // initial 'received'

    // Capture a stale snapshot that still carries sealedCaseKey.
    const staleSnapshot: DispatcherIncidentRow = { ...(await store.getDispatcherIncident(caseId))! };
    expect(staleSnapshot.sealedCaseKey).not.toBeNull();

    // Parent withdraws consent concurrently, wiping sealedCaseKey in the store.
    await cases.withdraw('f1');
    expect((await store.getDispatcherIncident(caseId))!.sealedCaseKey).toBeNull();

    // Calling sendStatus and sendEvent with the stale snapshot must NOT deliver anything.
    await cases.sendStatus(staleSnapshot, 'taken');
    await cases.sendEvent(staleSnapshot, {
      kind: 'chat',
      familyId: 'f1',
      incidentId: caseId,
      id: 'chat-1',
      senderName: 'Diszpécser',
      message: 'Helló',
      atMillis: clock,
    });
    await cases.sendEvent(staleSnapshot, {
      kind: 'witness',
      familyId: 'f1',
      incidentId: caseId,
      reportId: 'rep-1',
      hasPhoto: false,
      description: 'Láttam',
      atMillis: clock,
    });

    expect(delivered).toEqual(['f1']);
  });
});

import { createHash, randomBytes, randomUUID } from 'node:crypto';
import { readFileSync } from 'node:fs';
import type { FastifyInstance } from 'fastify';
import postgres from 'postgres';
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it } from 'vitest';
import { buildApp, isTunnelPeer, LIMITS, pinLockoutMs, type AppDeps } from '../src/api/http-routes.js';
import { b64u, pinConfirm, pinHash, pinVerifier, sha256 } from '../src/api/signature-crypto.js';
import { MemoryStore } from '../src/database/in-memory-store.js';
import { PgStore } from '../src/database/postgres-store.js';
import { runMigrations } from '../src/database/run-db-migrations.js';
import { anonymizedSenderFor, type PairingRow, type Store } from '../src/database/store-interface.js';
import { RecordingPushSender } from '../src/notifications/push-notifications.js';
import { client, envelopeFor, newDevice, pair, register, type TestDevice } from './test-helpers.js';

/**
 * Regression tests for the relay route and store fixes of 2026-12-24. The store-backed ones run on
 * MemoryStore and, with DATABASE_URL set, on PgStore in a database of their own
 * (postgres-integration.test.ts drops the shared one's schema while it runs).
 */

const DAY = 24 * 3600_000;
const ITER = 10_000;
const DISPATCHER_TOKEN = 'd'.repeat(24);
const newFamilyId = () => `f_${b64u.encode(randomBytes(12))}`;

const makeApp = (store: Store, over: Partial<AppDeps> = {}) =>
  buildApp({ store, push: new RecordingPushSender(), rateLimitPerMinute: 10_000, deviceRegistrationsPerMinute: 10_000, ...over });

const deviceRow = (id: string, createdAt: number) => ({
  id, ed25519Public: `ed-${id}`, x25519Public: `x-${id}`, platform: 'android' as const, pushToken: null, createdAt,
});
const pairingRow = (childDeviceId: string, over: Partial<PairingRow> = {}): PairingRow => ({
  sid: randomUUID(), codeHash: 'ab', childDeviceId, childFamilyId: null, parentDeviceId: null, familyId: null,
  wrappedKeyFromParent: null, wrappedKeyFromChild: null, attempts: 0, status: 'open', expiresAt: Date.now() + 60_000,
  pinSalt: null, pinIter: null, pinVerifier: null, pinAttempts: 0, pinConfirm: null, ...over,
});

/** Holds the first `n` reads of a pairing until all of them have the same row: true parallel requests. */
function readTogether(store: Store, n: number) {
  const read = store.getPairing.bind(store);
  let waiting = 0;
  let release!: () => void;
  const all = new Promise<void>((r) => { release = r; });
  store.getPairing = async (sid) => {
    const row = await read(sid);
    if (waiting < n) {
      if (++waiting === n) release();
      await all;
    }
    return row;
  };
  return () => { store.getPairing = read; };
}

function suite(name: string, open: () => Promise<Store>) {
  describe(name, () => {
    let store: Store;
    let app: FastifyInstance;
    let call: ReturnType<typeof client>;

    beforeAll(async () => { store = await open(); });
    afterAll(() => store.close());
    beforeEach(async () => {
      app = await makeApp(store, { google: async (idToken) => ({ sub: idToken }), dispatcherToken: DISPATCHER_TOKEN });
      call = client(app);
    });
    afterEach(() => app.close());

    async function dev(platform: 'ios' | 'android' = 'android') {
      const d = newDevice();
      await register(app, d, platform);
      return d;
    }

    describe('1. restoring onto a new phone', () => {
      async function backedUp() {
        const [child, oldPhone, newPhone] = [await dev(), await dev(), await dev('ios')];
        const familyId = await pair(app, child, oldPhone, true);
        const idToken = `google-subject-${randomUUID()}`;
        const proof = randomBytes(32);
        for (const d of [oldPhone, newPhone]) expect((await call(d, 'POST', '/accounts/google', { idToken })).status).toBe(200);
        const put = await call(oldPhone, 'PUT', `/accounts/backups/${familyId}`, { blob: 'c2VhbGVk', verifier: b64u.encode(sha256(proof)) });
        expect(put.status).toBe(204);
        return { child, oldPhone, newPhone, familyId, proof: b64u.encode(proof) };
      }

      it('keeps the family and its backup when the old phone was the only member left', async () => {
        const s = await backedUp();
        expect((await call(s.child, 'DELETE', `/devices/${s.child.id}`)).status).toBe(204);
        const restored = await call(s.newPhone, 'POST', '/accounts/restore', { familyId: s.familyId, proof: s.proof });
        expect(restored).toEqual({ status: 200, json: { familyId: s.familyId } });
        expect((await store.members(s.familyId)).map((m) => m.deviceId)).toEqual([s.newPhone.id]);
        const { family, backups } = (await store.exportFamilyData(s.familyId))!;
        expect(family).toMatchObject({ id: s.familyId });
        expect(backups).toHaveLength(1);
      });

      it('still takes the old phone out, and leaves the child in', async () => {
        const s = await backedUp();
        expect((await call(s.newPhone, 'POST', '/accounts/restore', { familyId: s.familyId, proof: s.proof })).status).toBe(200);
        expect((await store.members(s.familyId)).map((m) => m.deviceId).sort()).toEqual([s.child.id, s.newPhone.id].sort());
        expect((await call(s.oldPhone, 'GET', `/families/${s.familyId}`)).status).toBe(403);
      });

      it('a family that is gone gets no orphan member', async () => {
        const d = await dev();
        const familyId = newFamilyId();
        await expect(store.addMember({ familyId, deviceId: d.id, role: 'PARENT', ackCursor: 0, joinedAt: 1 })).rejects.toThrow();
        expect(await store.members(familyId)).toEqual([]);
      });
    });

    describe('2. pairing tries are counted atomically', () => {
      it('gives every parallel try its own number, only while the session is open', async () => {
        const child = await dev();
        const row = pairingRow(child.id);
        await store.insertPairing(row);
        for (const counter of ['attempts', 'pinAttempts'] as const) {
          const counts = await Promise.all(Array.from({ length: 8 }, () => store.countPairingTry(row.sid, counter)));
          expect(counts.sort((a, b) => a! - b!)).toEqual([1, 2, 3, 4, 5, 6, 7, 8]);
          expect((await store.getPairing(row.sid))![counter]).toBe(8);
        }
        await store.updatePairing(row.sid, { status: 'claimed' });
        expect(await store.countPairingTry(row.sid, 'attempts')).toBeNull();
        expect(await store.countPairingTry('missing', 'pinAttempts')).toBeNull();
      });

      it('adds parallel lockouts up, and the longest one stands', async () => {
        const child = await dev();
        const rows = await Promise.all(Array.from({ length: 5 }, () => store.addPinLockout(child.id, (n) => 1000 * n)));
        expect(rows.map((r) => r.lockouts).sort()).toEqual([1, 2, 3, 4, 5]);
        for (const r of rows) expect(r.lockedUntil).toBe(1000 * r.lockouts);
        expect(await store.getPinLock(child.id)).toEqual({ deviceId: child.id, lockouts: 5, lockedUntil: 5000 });
      });

      it('twelve wrong codes at once end the session like five in a row', async () => {
        const [child, parent] = [await dev(), await dev()];
        const s = (await call(child, 'POST', '/pairing')).json;
        const wrong = s.code === '000000' ? '111111' : '000000';
        const restore = readTogether(store, 12);
        const answers = await Promise.all(
          Array.from({ length: 12 }, () => call(parent, 'POST', `/pairing/${s.sid}/claim`, { code: wrong, wrappedFamilyKey: 'a2V5' })),
        );
        restore();
        expect(answers.filter((a) => a.json.error === 'wrong_code')).toHaveLength(LIMITS.pairingMaxAttempts);
        expect(answers.filter((a) => a.json.error === 'pairing_not_found')).toHaveLength(12 - LIMITS.pairingMaxAttempts);
        expect(await store.getPairing(s.sid)).toBeNull();
      });

      describe('the family PIN', () => {
        async function session() {
          const [child, parent] = [await dev(), await dev()];
          const [salt, pinKey] = [randomBytes(32), randomBytes(16)];
          const proofOf = (pin: string, sid: string) => {
            const hash = pinHash(pin, salt, ITER);
            return { pinProof: b64u.encode(pinVerifier(pinKey, hash)), pinConfirm: b64u.encode(pinConfirm(pinKey, sid, parent.xPublic, hash)) };
          };
          const verifier = b64u.encode(pinVerifier(pinKey, pinHash('2580', salt, ITER)));
          const { json } = await call(child, 'POST', '/pairing', { pin: { salt: b64u.encode(salt), iter: ITER, verifier } });
          const claim = (pin: string, over: object = {}) =>
            call(parent, 'POST', `/pairing/${json.sid}/claim`, { code: json.code, wrappedFamilyKey: 'a2V5', newFamily: true, ...proofOf(pin, json.sid), ...over });
          return { child, parent, sid: json.sid as string, claim };
        }

        it('ten wrong PINs at once cost five tries and lock the child out once', async () => {
          const s = await session();
          const restore = readTogether(store, 10);
          const answers = await Promise.all(Array.from({ length: 10 }, (_, i) => s.claim(String(1000 + i))));
          restore();
          const wrong = answers.filter((a) => a.json.error === 'wrong_pin');
          expect(wrong.map((a) => a.json.attemptsLeft).sort()).toEqual([1, 2, 3, 4]);
          expect(answers.every((a) => [403, 404, 429].includes(a.status))).toBe(true);
          expect(await store.getPairing(s.sid)).toBeNull();
          const lock = (await store.getPinLock(s.child.id))!;
          expect(lock.lockouts).toBe(1);
          expect(lock.lockedUntil).toBeLessThanOrEqual(Date.now() + pinLockoutMs(1));
        });

        it('a right PIN after the last try gets the same answer as a wrong one', async () => {
          const s = await session();
          // Out of tries, but the session is still there (the moment before it is deleted).
          for (let i = 0; i < LIMITS.pinMaxAttempts; i++) await store.countPairingTry(s.sid, 'pinAttempts');
          const [right, wrong] = [await s.claim('2580'), await s.claim('1111')];
          expect(right).toEqual({ status: 404, json: { error: 'pairing_not_found' } });
          expect(wrong).toEqual(right);
          expect((await store.getPairing(s.sid))!.status).toBe('open');
        });

        it('a claim refused for another reason costs no PIN try', async () => {
          const s = await session();
          for (let i = 0; i < LIMITS.pinMaxAttempts + 1; i++) {
            expect((await s.claim('2580', { wrappedFamilyKey: undefined })).json.error).toBe('wrapped_key_required');
          }
          expect((await s.claim('2580')).status).toBe(200);
        });
      });
    });

    describe('3. erasing a device', () => {
      it('takes its messages out of the mailbox, and the others still read theirs', async () => {
        const [child, mum, dad] = [await dev(), await dev(), await dev()];
        const familyId = await pair(app, child, mum, true);
        expect(await pair(app, child, dad, true)).toBe(familyId);
        const send = async (d: TestDevice) => {
          const env = envelopeFor(familyId, d.id);
          expect((await call(d, 'POST', `/families/${familyId}/messages`, env)).status).toBe(201);
          return env;
        };
        for (let i = 0; i < 4; i++) await send(child);
        const kept = await send(mum);

        expect((await call(child, 'DELETE', `/devices/${child.id}`)).status).toBe(204);
        const stored = (await store.exportFamilyData(familyId))!.messages;
        expect(stored.filter((m) => m.sender === child.id)).toEqual([]);
        expect(stored.filter((m) => m.sender === anonymizedSenderFor(child.id) && m.envelope === '')).toHaveLength(4);

        const inbox = await call(dad, 'GET', `/families/${familyId}/messages?since=0`);
        expect(inbox.status).toBe(200);
        expect(inbox.json.messages.map((m: { envelope: unknown }) => m.envelope)).toEqual([kept]);
        // Two full pages of erased messages come first: the apps never get past an empty page.
        const paged = await call(dad, 'GET', `/families/${familyId}/messages?since=0&limit=2`);
        expect(paged.json.messages.map((m: { envelope: unknown }) => m.envelope)).toEqual([kept]);
        // Nothing but erased messages: empty, and the cursor still moves past them.
        const none = await call(mum, 'GET', `/families/${familyId}/messages?since=0&limit=2`);
        expect(none.json).toEqual({ messages: [], next: stored.at(-2)!.cursor, more: false });
      });
    });

    describe('4. the 90-day device purge', () => {
      it('keeps the protected devices and those in a live pairing', async () => {
        const now = Date.now();
        const id = (what: string) => `${what}-${randomUUID()}`;
        const [bridge, idle, child, parent, late] = ['bridge', 'idle', 'child', 'parent', 'late'].map(id) as [string, string, string, string, string];
        for (const d of [bridge, idle, child, parent, late]) await store.insertDevice(deviceRow(d, now - 91 * DAY));
        await store.insertPairing(pairingRow(child, { status: 'claimed', parentDeviceId: parent }));
        await store.insertPairing(pairingRow(late, { expiresAt: now - 1 }));

        await store.purge(now, [bridge]);
        for (const d of [bridge, child, parent]) expect(await store.getDevice(d)).not.toBeNull();
        for (const d of [idle, late]) expect(await store.getDevice(d)).toBeNull();
        await store.purge(now, new Set([bridge]));
        expect(await store.getDevice(bridge)).not.toBeNull();
        await store.purge(now);
        expect(await store.getDevice(bridge)).toBeNull();
      });
    });

    describe('6. the family is created when the child confirms', () => {
      const claimed = async (parent: TestDevice) => {
        const child = await dev();
        const s = (await call(child, 'POST', '/pairing')).json;
        const claim = await call(parent, 'POST', `/pairing/${s.sid}/claim`, { code: s.code, wrappedFamilyKey: 'a2V5', newFamily: true });
        expect(claim.status).toBe(200);
        return { child, familyId: claim.json.familyId as string, confirm: () => call(child, 'POST', `/pairing/${s.sid}/confirm`, {}) };
      };

      it('an abandoned pairing leaves no family and takes no place', async () => {
        const parent = await dev('ios');
        for (let i = 0; i < LIMITS.familiesPerParent; i++) {
          const { familyId } = await claimed(parent);
          expect(await store.exportFamilyData(familyId)).toBeNull();
        }
        expect(await store.familiesOf(parent.id)).toEqual([]);
        const last = await claimed(parent);
        expect(await last.confirm()).toEqual({ status: 200, json: { familyId: last.familyId } });
        expect((await store.exportFamilyData(last.familyId))!.family).not.toBeNull();
        expect((await store.members(last.familyId)).map((m) => [m.deviceId, m.role]).sort()).toEqual([[last.child.id, 'CHILD'], [parent.id, 'PARENT']].sort());
      });

      it('sessions claimed side by side cannot pass the limit of children', async () => {
        const parent = await dev('ios');
        const sessions = [];
        for (let i = 0; i <= LIMITS.familiesPerParent; i++) sessions.push(await claimed(parent));
        const last = sessions.pop()!;
        for (const s of sessions) expect((await s.confirm()).status).toBe(200);
        expect(await last.confirm()).toEqual({ status: 409, json: { error: 'too_many_children', max: LIMITS.familiesPerParent } });
        expect(await store.exportFamilyData(last.familyId)).toBeNull();
      });
    });

    describe('8. handing back and closing a case', () => {
      const OURS = 'Diszpécser'; // the demo login's organization
      let cookie: string;
      let id: string;
      const act = (what: string, payload: object = {}) =>
        app.inject({ method: 'POST', url: `/api/dispatcher/incidents/${id}/${what}`, headers: { cookie }, payload });
      /** Changes the case right after the route read it, as another organization's request would. */
      function meanwhile(change: () => Promise<unknown>) {
        const read = store.getDispatcherIncident.bind(store);
        store.getDispatcherIncident = async (incidentId) => {
          const row = await read(incidentId);
          store.getDispatcherIncident = read;
          await change();
          return row;
        };
      }

      beforeEach(async () => {
        const login = await app.inject({ method: 'POST', url: '/api/dispatcher/login', payload: { token: DISPATCHER_TOKEN } });
        cookie = String(login.headers['set-cookie']).split(';')[0]!;
        id = randomUUID();
        await store.insertDispatcherIncident({
          id, familyId: 'f_1', childName: 'Anna', lat: null, lon: null, accuracy: null, severity: 'HIGH', status: 'active', createdAt: 1, updatedAt: 1,
        });
        expect((await act('take')).statusCode).toBe(200);
      });

      it('changes only an open case of the same organization', async () => {
        const close = { status: 'resolved' as const, closeReason: 'SAFE' as const, updatedAt: 5 };
        expect(await store.updateTakenDispatcherIncident(id, 'Másik', close)).toBeNull();
        expect(await store.updateTakenDispatcherIncident(randomUUID(), OURS, close)).toBeNull();
        expect(await store.updateTakenDispatcherIncident(id, OURS, close)).toMatchObject({ id, organization: OURS, ...close });
        expect(await store.updateTakenDispatcherIncident(id, OURS, { organization: null })).toBeNull();
        expect(await store.getDispatcherIncident(id)).toMatchObject({ organization: OURS, ...close });
      });

      it.each([
        ['release', {}],
        ['resolve', { reason: 'SAFE' }],
      ])('%s leaves a case alone that another organization has by now', async (what, payload) => {
        meanwhile(() => store.updateDispatcherIncident(id, { organization: 'Másik', takenAt: 7 }));
        const res = await act(what, payload);
        expect(res.statusCode).toBe(403);
        expect(res.json()).toEqual({ error: 'case_taken', organization: 'Másik' });
        expect(await store.getDispatcherIncident(id)).toMatchObject({ status: 'active', organization: 'Másik', takenAt: 7, closeReason: null });
        expect((await store.listDispatcherAudit(100)).filter((a) => a.target === id).map((a) => a.action)).toEqual(['incident_taken']);
      });

      it('a second close does not overwrite the first', async () => {
        meanwhile(() => store.updateDispatcherIncident(id, { status: 'resolved', closeReason: 'HANDED_OVER' }));
        const res = await act('resolve', { reason: 'FALSE_ALARM' });
        expect(res.statusCode).toBe(409);
        expect(res.json()).toEqual({ error: 'case_closed' });
        expect((await store.getDispatcherIncident(id))!.closeReason).toBe('HANDED_OVER');
      });

      it('still hands back and closes in the ordinary order', async () => {
        expect((await act('release')).statusCode).toBe(200);
        expect(await store.getDispatcherIncident(id)).toMatchObject({ status: 'active', organization: null, takenAt: null });
        expect((await act('take')).statusCode).toBe(200);
        expect((await act('resolve', { reason: 'SAFE', note: 'Rendben.' })).statusCode).toBe(200);
        expect(await store.getDispatcherIncident(id)).toMatchObject({ status: 'resolved', closeReason: 'SAFE', closeNote: 'Rendben.' });
      });
    });
  });
}

suite('route and store fixes (MemoryStore)', async () => new MemoryStore());

if (process.env.DATABASE_URL) {
  const name = `safeframe_routes_${randomBytes(4).toString('hex')}`;
  const admin = postgres(process.env.DATABASE_URL, { max: 1, onnotice: () => {} });
  suite('route and store fixes (PgStore)', async () => {
    await admin.unsafe(`CREATE DATABASE ${name}`);
    const url = new URL(process.env.DATABASE_URL!);
    url.pathname = `/${name}`;
    await runMigrations(url.toString());
    return new PgStore(url.toString());
  });
  afterAll(async () => {
    await admin.unsafe(`DROP DATABASE IF EXISTS ${name} WITH (FORCE)`);
    await admin.end();
  });
}

describe('5. pages with their own policy have no static side door', () => {
  const page = async (deps: Partial<AppDeps>, urls: string[]) => {
    const app = await makeApp(new MemoryStore(), deps);
    try {
      return await Promise.all(urls.map((url) => app.inject({ method: 'GET', url })));
    } finally {
      await app.close();
    }
  };

  it('/admin.html is not served, /admin is, with its policy', async () => {
    const [admin, ...direct] = await page({ adminToken: 'a'.repeat(40) }, ['/admin', '/admin.html', '/%61dmin.html', '//admin.html', '/./admin.html']);
    expect(admin!.statusCode).toBe(200);
    expect(admin!.headers['content-security-policy']).toContain("default-src 'none'");
    for (const res of direct) {
      expect(res.statusCode).toBeGreaterThanOrEqual(400);
      expect(res.body).not.toContain('<html');
    }
  });

  it('/witness.html exists only with a dispatcher, and always with its policy', async () => {
    const [off] = await page({}, ['/witness.html']);
    expect(off!.statusCode).toBe(404);
    const [on] = await page({ dispatcherToken: DISPATCHER_TOKEN }, ['/witness.html']);
    expect(on!.statusCode).toBe(200);
    const csp = String(on!.headers['content-security-policy']);
    expect(csp).toContain("default-src 'none'");
    expect(/script-src ([^;]*)/.exec(csp)![1]).not.toContain('unsafe-inline');
    // After editing an inline script of web/witness.html, put its new hash into WITNESS_CSP.
    const html = readFileSync(new URL('../web/witness.html', import.meta.url), 'utf8');
    const inline = [...html.matchAll(/<script>([\s\S]*?)<\/script>/g)].map((m) => createHash('sha256').update(m[1]!).digest('base64'));
    expect(inline).toHaveLength(2);
    for (const hash of inline) expect(csp).toContain(`'sha256-${hash}'`);
  });
});

describe('7. Cloudflare headers count only from a tunnel', () => {
  const HOST = 'telemetria.csg.technology';
  const viaCf = (ip = '198.51.100.7') => ({ host: HOST, 'cf-connecting-ip': ip, 'cf-visitor': '{"scheme":"https"}' });
  let app: FastifyInstance;
  beforeEach(async () => {
    app = await makeApp(new MemoryStore(), { adminToken: 'a'.repeat(40), telemetryPassword: 'correct horse battery', telemetryHosts: [HOST] });
  });
  afterEach(() => app.close());

  it('knows loopback and private networks from public addresses', () => {
    for (const a of ['127.0.0.1', '::1', '::ffff:127.0.0.1', '10.1.2.3', '172.18.0.2', '192.168.1.219', '::ffff:172.17.0.1', 'fd00::5']) expect(isTunnelPeer(a), a).toBe(true);
    for (const a of ['203.0.113.9', '::ffff:203.0.113.9', '172.32.0.1', '2001:db8::1', '', 'nonsense', undefined]) expect(isTunnelPeer(a), a).toBe(false);
  });

  it('a public address cannot open the telemetry page with forged headers; the tunnel can', async () => {
    const get = (remoteAddress: string) => app.inject({ method: 'GET', url: '/telemetria', headers: viaCf(), remoteAddress });
    expect((await get('203.0.113.9')).statusCode).toBe(404);
    expect((await get('172.18.0.2')).statusCode).toBe(200);
  });

  it('a public address cannot escape the failed-login lock by changing the header', async () => {
    const guess = (i: number, remoteAddress: string) =>
      app.inject({ method: 'GET', url: '/admin/releases', headers: { ...viaCf(`198.51.100.${i}`), authorization: 'Bearer wrong' }, remoteAddress });
    for (let i = 0; i < 10; i++) expect((await guess(i, '203.0.113.9')).statusCode).toBe(401);
    expect((await guess(10, '203.0.113.9')).statusCode).toBe(429);
    // Behind the tunnel they are eleven different visitors.
    for (let i = 0; i < 11; i++) expect((await guess(i, '172.18.0.2')).statusCode).toBe(401);
  });
});

describe('9. asking for the telemetry data without logging in is not a failed login', () => {
  const PASSWORD = 'correct horse battery';
  let app: FastifyInstance;
  beforeEach(async () => { app = await makeApp(new MemoryStore(), { adminToken: 'a'.repeat(40), telemetryPassword: PASSWORD }); });
  afterEach(() => app.close());
  const summary = (headers: Record<string, string> = {}) => app.inject({ method: 'GET', url: '/telemetria/api/summary', headers });
  const login = () => app.inject({ method: 'POST', url: '/telemetria/api/login', payload: { password: PASSWORD } });

  it('the operator can still log in after twelve of them', async () => {
    for (let i = 0; i < 12; i++) expect((await summary()).statusCode).toBe(401);
    expect((await login()).statusCode).toBe(200);
  });

  it.each([
    ['a wrong token', { authorization: 'Bearer wrong' }],
    ['another scheme', { authorization: 'Basic b2s=' }],
    ['a forged session cookie', { cookie: 'sf_tel=9999999999999.forged' }],
  ])('%s still counts', async (_name, headers) => {
    for (let i = 0; i < 10; i++) expect((await summary(headers)).statusCode).toBe(401);
    expect((await login()).statusCode).toBe(429);
  });
});

import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import type { FastifyInstance } from 'fastify';
import { afterEach, describe, expect, it } from 'vitest';
import { buildApp, LIMITS, type AppDeps } from '../src/api/http-routes.js';
import { loadConfig } from '../src/server-config.js';
import { MemoryStore } from '../src/database/in-memory-store.js';
import { RecordingPushSender } from '../src/notifications/push-notifications.js';
import { client, envelopeFor, newDevice, pair, register, signedHeaders } from './test-helpers.js';

/**
 * Relay 1.19.2: the security-audit fixes. Rate limiting keyed by the authenticated device only
 * after auth (never the x-sf-device header), X-Forwarded-For never followed, a strict per-client
 * limit on POST /devices, the envelope cap measured on the raw body, the ack cursor clamped to the
 * family's newest cursor, joining members starting at that cursor, the atomic pairing claim, and
 * the admin pages' Content-Security-Policy.
 */

describe('relay 1.19.2 security fixes', () => {
  let store: MemoryStore;
  let app: FastifyInstance;
  let call: ReturnType<typeof client>;

  afterEach(async () => {
    await app.close();
  });

  async function makeApp(extra: Partial<AppDeps> = {}) {
    store = new MemoryStore();
    app = await buildApp({ store, push: new RecordingPushSender(), ...extra });
    call = client(app);
    return app;
  }

  describe('rate limiting keyed after auth, never by the device header', () => {
    it('counts the per-device quota only after the signature verifies', async () => {
      await makeApp({ rateLimitPerMinute: 3 });
      const d = newDevice();
      await register(app, d, 'android'); // registration itself is one authenticated request
      const stranger = newDevice();
      // Five forged requests (wrong key, claiming d's id): 401, and no quota spent — a stranger
      // cannot burn a device's budget.
      for (let i = 0; i < 5; i++) {
        const headers = { ...signedHeaders(stranger, 'PUT', `/devices/${d.id}/push-token`, '{"pushToken":"x"}'), 'x-sf-device': d.id };
        expect((await app.inject({ method: 'PUT', url: `/devices/${d.id}/push-token`, headers, payload: '{"pushToken":"x"}' })).statusCode).toBe(401);
      }
      expect((await call(d, 'PUT', `/devices/${d.id}/push-token`, { pushToken: 'a' })).status).toBe(204);
      expect((await call(d, 'POST', '/pairing')).status).toBe(201);
      const over = await call(d, 'PUT', `/devices/${d.id}/push-token`, { pushToken: 'b' });
      expect(over.status).toBe(429);
      expect(over.json).toEqual({ error: 'rate_limited' });
    });

    it('gives each authenticated device its own quota, not one per address', async () => {
      await makeApp({ rateLimitPerMinute: 2 });
      const a = newDevice();
      const b = newDevice();
      await register(app, a, 'android'); // a: 1 of 2
      await register(app, b, 'android'); // b: 1 of 2 (same socket address)
      expect((await call(a, 'POST', '/pairing')).status).toBe(201); // a: 2 of 2
      expect((await call(a, 'POST', '/pairing')).status).toBe(429);
      expect((await call(b, 'POST', '/pairing')).status).toBe(201); // b still has its own budget
    });

    it('rotating device ids no longer opens fresh buckets on POST /devices', async () => {
      // The 1.19.1 bypass: the global keyGenerator trusted the x-sf-device header, so every new
      // keypair (a new 22-character id) got a fresh quota. Registration now has its own strict
      // per-client limit, keyed by the address, not the header.
      await makeApp({ deviceRegistrationsPerMinute: 3 });
      for (let i = 0; i < 3; i++) await register(app, newDevice(), 'android');
      const fourth = newDevice();
      const res = await call(fourth, 'POST', '/devices', {
        ed25519Public: fourth.edPublic,
        x25519Public: fourth.xPublic,
        platform: 'android',
      });
      expect(res.status).toBe(429);
      // A different client address (what Cloudflare saw) has its own bucket.
      const headers = { ...signedHeaders(fourth, 'POST', '/devices', JSON.stringify({
        ed25519Public: fourth.edPublic, x25519Public: fourth.xPublic, platform: 'android',
      })), 'cf-connecting-ip': '203.0.113.50' };
      const body = JSON.stringify({ ed25519Public: fourth.edPublic, x25519Public: fourth.xPublic, platform: 'android' });
      const viaCf = await app.inject({ method: 'POST', url: '/devices', headers, payload: body });
      expect(viaCf.statusCode).toBe(201);
    });

    it('ignores a forged X-Forwarded-For: all of them share the socket bucket', async () => {
      // trustProxy defaults to false, so req.ip is the socket address and the pre-auth limiters
      // key by it (clientKey). With trustProxy: true the leftmost, client-forged XFF entry would
      // be the key and every forged value below would open a fresh bucket.
      await makeApp({ deviceRegistrationsPerMinute: 3 });
      const bodyOf = (d: ReturnType<typeof newDevice>) =>
        JSON.stringify({ ed25519Public: d.edPublic, x25519Public: d.xPublic, platform: 'android' });
      for (const xff of ['1.1.1.1', '2.2.2.2', '3.3.3.3']) {
        const d = newDevice();
        const body = bodyOf(d);
        const headers = { ...signedHeaders(d, 'POST', '/devices', body), 'x-forwarded-for': xff };
        expect((await app.inject({ method: 'POST', url: '/devices', headers, payload: body })).statusCode).toBe(201);
      }
      const d = newDevice();
      const body = bodyOf(d);
      const headers = { ...signedHeaders(d, 'POST', '/devices', body), 'x-forwarded-for': '9.9.9.9' };
      expect((await app.inject({ method: 'POST', url: '/devices', headers, payload: body })).statusCode).toBe(429);
    });

    it('answers 429 past ten device registrations per minute per client by default', async () => {
      await makeApp();
      for (let i = 0; i < LIMITS.deviceRegistrationsPerMinute; i++) await register(app, newDevice(), 'android');
      const extra = newDevice();
      const res = await call(extra, 'POST', '/devices', {
        ed25519Public: extra.edPublic,
        x25519Public: extra.xPublic,
        platform: 'android',
      });
      expect(res.status).toBe(429);
    });
  });

  describe('trustProxy configuration', () => {
    it('defaults to false and refuses TRUST_PROXY=true at boot', () => {
      expect(loadConfig({} as NodeJS.ProcessEnv).trustProxy).toBe(false);
      expect(loadConfig({ TRUST_PROXY: 'false' } as NodeJS.ProcessEnv).trustProxy).toBe(false);
      expect(() => loadConfig({ TRUST_PROXY: 'true' } as NodeJS.ProcessEnv)).toThrow(/TRUST_PROXY=true is refused/);
    });
  });

  describe('envelope cap measured on the raw body', () => {
    it('refuses a body over the cap even when its normalized JSON is under it', async () => {
      await makeApp({ rateLimitPerMinute: 10_000 });
      const child = newDevice();
      const parent = newDevice();
      await register(app, child, 'android');
      await register(app, parent, 'ios');
      const familyId = await pair(app, child, parent);
      const url = `/families/${familyId}/messages`;
      const env = envelopeFor(familyId, child.id);
      const normalized = JSON.stringify(env);
      expect(normalized.length).toBeLessThan(LIMITS.envelopeBytes);
      // Trailing whitespace is invisible to JSON.parse and to a re-serialized measurement, but
      // it is real bytes on the wire — and the signature covers them.
      const pad = LIMITS.envelopeBytes + 1000 - normalized.length;
      const body = normalized + ' '.repeat(pad);
      expect(body.length).toBeGreaterThan(LIMITS.envelopeBytes);
      expect(body.length).toBeLessThan(LIMITS.bodyBytes); // under Fastify's cap, so our check answers
      const res = await app.inject({
        method: 'POST',
        url,
        headers: signedHeaders(child, 'POST', url, body),
        payload: body,
      });
      expect(res.statusCode).toBe(413);
      expect(res.json()).toEqual({ error: 'too_large', limit: LIMITS.envelopeBytes });
      // The same envelope without the padding is accepted.
      expect((await call(child, 'POST', url, env)).status).toBe(201);
    });
  });

  describe('ack cursor clamped to the family mailbox', () => {
    it('clamps a huge ack to the newest cursor and still delivers later messages', async () => {
      await makeApp({ rateLimitPerMinute: 10_000 });
      const child = newDevice();
      const parent = newDevice();
      await register(app, child, 'android');
      await register(app, parent, 'ios');
      const familyId = await pair(app, child, parent);
      await call(child, 'POST', `/families/${familyId}/messages`, envelopeFor(familyId, child.id));
      const second = await call(child, 'POST', `/families/${familyId}/messages`, envelopeFor(familyId, child.id));
      const max = second.json.cursor as number;
      // A malicious client acks far beyond anything that exists.
      expect((await call(parent, 'POST', `/families/${familyId}/messages/ack`, { cursor: max + 1_000_000 })).status).toBe(204);
      const member = (await store.members(familyId)).find((m) => m.deviceId === parent.id)!;
      expect(member.ackCursor).toBe(max);
      // The clamp must not hide messages that arrive later.
      await call(child, 'POST', `/families/${familyId}/messages`, envelopeFor(familyId, child.id));
      const fetched = await call(parent, 'GET', `/families/${familyId}/messages?since=0`);
      expect(fetched.json.messages).toHaveLength(1);
      expect(fetched.json.messages[0].cursor).toBeGreaterThan(max);
    });
  });

  describe('joining members start at the family newest cursor', () => {
    it('a second parent joining later cannot download the mailbox history', async () => {
      await makeApp({ rateLimitPerMinute: 10_000 });
      const child = newDevice();
      const mum = newDevice();
      const dad = newDevice();
      for (const [d, p] of [[child, 'android'], [mum, 'ios'], [dad, 'android']] as const) await register(app, d, p);
      const familyId = await pair(app, child, mum);
      await call(child, 'POST', `/families/${familyId}/messages`, envelopeFor(familyId, child.id));
      const second = await call(child, 'POST', `/families/${familyId}/messages`, envelopeFor(familyId, child.id));
      const max = second.json.cursor as number;

      // Dad joins the existing family (the child supplies the key).
      const s = await call(child, 'POST', '/pairing');
      expect(s.json.childFamilyId).toBe(familyId);
      const claim = await call(dad, 'POST', `/pairing/${s.json.sid}/claim`, { code: s.json.code });
      expect(claim.status).toBe(200);
      expect((await call(child, 'POST', `/pairing/${s.json.sid}/confirm`, { wrappedFamilyKey: 'd3JhcHBlZA' })).status).toBe(200);

      const dadRow = (await store.members(familyId)).find((m) => m.deviceId === dad.id)!;
      expect(dadRow.ackCursor).toBe(max);
      // Even asking since=0, the history before he joined stays out of reach…
      expect((await call(dad, 'GET', `/families/${familyId}/messages?since=0`)).json.messages).toHaveLength(0);
      // …and new messages still arrive.
      await call(child, 'POST', `/families/${familyId}/messages`, envelopeFor(familyId, child.id));
      const fetched = await call(dad, 'GET', `/families/${familyId}/messages?since=0`);
      expect(fetched.json.messages).toHaveLength(1);
      expect(fetched.json.messages[0].cursor).toBeGreaterThan(max);
    });

    it('a restored phone starts at the family newest cursor, not 0', async () => {
      const google = async (t: string) => {
        if (!t.startsWith('google-token:')) throw new Error('bad');
        return { sub: t.slice('google-token:'.length) };
      };
      await makeApp({ rateLimitPerMinute: 10_000, google });
      const proof = 'cHJvb2YtcHJvb2YtcHJvb2YtcHJvb2YtcHJvb2YtMDE'; // 32 bytes, base64url
      const verifier = createHash('sha256').update(Buffer.from(proof, 'base64url')).digest('base64url');
      const child = newDevice();
      const parent = newDevice();
      await register(app, child, 'ios');
      await register(app, parent, 'android');
      const familyId = await pair(app, child, parent);
      expect((await call(parent, 'POST', '/accounts/google', { idToken: 'google-token:alice-1234567890' })).status).toBe(200);
      expect((await call(parent, 'PUT', `/accounts/backups/${familyId}`, { blob: 'c2VhbGVk', verifier })).status).toBe(204);
      await call(child, 'POST', `/families/${familyId}/messages`, envelopeFor(familyId, child.id));
      const second = await call(child, 'POST', `/families/${familyId}/messages`, envelopeFor(familyId, child.id));
      const max = second.json.cursor as number;

      const fresh = newDevice();
      await register(app, fresh, 'ios');
      await call(fresh, 'POST', '/accounts/google', { idToken: 'google-token:alice-1234567890' });
      expect((await call(fresh, 'POST', '/accounts/restore', { familyId, proof })).status).toBe(200);
      const freshRow = (await store.members(familyId)).find((m) => m.deviceId === fresh.id)!;
      expect(freshRow.ackCursor).toBe(max);
      expect((await call(fresh, 'GET', `/families/${familyId}/messages?since=0`)).json.messages).toHaveLength(0);
    });
  });

  describe('atomic pairing claim', () => {
    it('two parallel claims cannot both succeed, and the loser leaves no family behind', async () => {
      await makeApp({ rateLimitPerMinute: 10_000 });
      const child = newDevice();
      const parentA = newDevice();
      const parentB = newDevice();
      for (const [d, p] of [[child, 'android'], [parentA, 'ios'], [parentB, 'ios']] as const) await register(app, d, p);
      const s = await call(child, 'POST', '/pairing');

      // Widen the check-then-act window deterministically: both claims read the session while it
      // is still 'open', so only the atomic UPDATE can decide the winner.
      const origGet = store.getPairing.bind(store);
      let reads = 0;
      store.getPairing = async (sid: string) => {
        const p = await origGet(sid);
        if (++reads <= 2) await new Promise((r) => setTimeout(r, 25));
        return p;
      };

      const claimBody = { code: s.json.code, wrappedFamilyKey: 'a2V5' };
      const [ra, rb] = await Promise.all([
        call(parentA, 'POST', `/pairing/${s.json.sid}/claim`, claimBody),
        call(parentB, 'POST', `/pairing/${s.json.sid}/claim`, claimBody),
      ]);
      expect([ra.status, rb.status].sort()).toEqual([200, 409]);
      const loser = ra.status === 409 ? parentA : parentB;
      const winner = ra.status === 200 ? parentA : parentB;
      expect((ra.status === 409 ? ra : rb).json).toEqual({ error: 'already_claimed' });
      const row = await store.getPairing(s.json.sid);
      expect(row?.status).toBe('claimed');
      expect(row?.parentDeviceId).toBe(winner.id);
      // The family is created only when the child confirms: until then neither parent is in one.
      expect(await store.familiesOf(loser.id)).toEqual([]);
      expect(await store.familiesOf(winner.id)).toEqual([]);
      // The winner's pairing still confirms end to end.
      expect((await call(child, 'POST', `/pairing/${s.json.sid}/confirm`, {})).status).toBe(200);
      expect((await store.familiesOf(winner.id)).length).toBe(1);
      expect(await store.familiesOf(loser.id)).toEqual([]);
    });

    it('claimPairing refuses a session that is no longer open (store level)', async () => {
      const s = new MemoryStore();
      const row = {
        sid: 'sid-1',
        codeHash: 'ab',
        childDeviceId: 'child',
        childFamilyId: null,
        parentDeviceId: null,
        familyId: null,
        wrappedKeyFromParent: null,
        wrappedKeyFromChild: null,
        attempts: 0,
        status: 'open' as const,
        expiresAt: Date.now() + 60_000,
        pinSalt: null,
        pinIter: null,
        pinVerifier: null,
        pinAttempts: 0,
        pinConfirm: null,
      };
      await s.insertPairing(row);
      expect(await s.claimPairing('sid-1', { status: 'claimed', parentDeviceId: 'p1' })).toBe(true);
      // A second claim — the race loser — matches nothing and changes nothing.
      expect(await s.claimPairing('sid-1', { status: 'claimed', parentDeviceId: 'p2' })).toBe(false);
      expect((await s.getPairing('sid-1'))?.parentDeviceId).toBe('p1');
      expect(await s.claimPairing('missing', { status: 'claimed' })).toBe(false);
    });
  });

  describe('admin pages carry a Content-Security-Policy', () => {
    const TOKEN = 't'.repeat(40);
    const webDir = join(dirname(fileURLToPath(import.meta.url)), '..', 'web');

    it('answers /admin and /admin/releases with the CSP, and the disabled page too', async () => {
      await makeApp({ adminToken: TOKEN });
      const page = await app.inject({ method: 'GET', url: '/admin' });
      expect(page.statusCode).toBe(200);
      const csp = String(page.headers['content-security-policy']);
      expect(csp).toContain("default-src 'none'");
      expect(csp).toContain("frame-ancestors 'none'");
      expect(csp).toContain("connect-src 'self'");
      const api = await app.inject({ method: 'GET', url: '/admin/releases', headers: { authorization: `Bearer ${TOKEN}` } });
      expect(api.statusCode).toBe(200);
      expect(String(api.headers['content-security-policy'])).toContain("default-src 'none'");
      await app.close();
      // A relay without a token still answers its 404 page under the same policy.
      await makeApp();
      const disabled = await app.inject({ method: 'GET', url: '/admin' });
      expect(disabled.statusCode).toBe(404);
      expect(String(disabled.headers['content-security-policy'])).toContain("default-src 'none'");
    });

    it('pins the admin page inline script by its SHA-256, recomputed from web/admin.html', async () => {
      // If the script is edited, this test fails until the hash in http-routes.ts (ADMIN_CSP) is
      // updated — the page would otherwise silently stop working under its own CSP.
      const html = readFileSync(join(webDir, 'admin.html'), 'utf8');
      const m = /<script>([\s\S]*?)<\/script>/.exec(html);
      const script = m?.[1] ?? '';
      expect(script.length, 'admin.html must keep exactly one inline script').toBeGreaterThan(0);
      expect(/<script[^>]*src=/.test(html)).toBe(false);
      const hash = createHash('sha256').update(script, 'utf8').digest('base64');
      await makeApp({ adminToken: TOKEN });
      const page = await app.inject({ method: 'GET', url: '/admin' });
      expect(String(page.headers['content-security-policy'])).toContain(`'sha256-${hash}'`);
      // No blanket inline-script allowance: the hash is the only script source.
      expect(String(page.headers['content-security-policy'])).not.toContain('unsafe-inline; ');
      const scriptSrc = /script-src ([^;]+)/.exec(String(page.headers['content-security-policy']))?.[1] ?? '';
      expect(scriptSrc).not.toContain('unsafe-inline');
    });
  });
});

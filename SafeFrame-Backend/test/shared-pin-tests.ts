// Relay 1.11.0: one family PIN, set on the child's phone and proven by the parent at pairing
// (docs/PAIRING_PROTOCOL.md §3a). Shared by the MemoryStore run and the PostgreSQL run.
import { randomBytes } from 'node:crypto';
import type { FastifyInstance } from 'fastify';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { buildApp, LIMITS, pinLockoutMs } from '../src/api/http-routes.js';
import { b64u, pinConfirm, pinHash, pinVerifier } from '../src/api/signature-crypto.js';
import { RecordingPushSender } from '../src/notifications/push-notifications.js';
import type { Store } from '../src/database/store-interface.js';
import { client, newDevice, register, type TestDevice } from './test-helpers.js';

const ITER = 10_000;

/** What the child's phone keeps (PBKDF2 record) and puts in the QR (pinKey). */
function childPin(pin: string) {
  const salt = randomBytes(32);
  const hash = pinHash(pin, salt, ITER);
  const pinKey = randomBytes(16);
  return { salt, hash, pinKey, body: { pin: { salt: b64u.encode(salt), iter: ITER, verifier: b64u.encode(pinVerifier(pinKey, hash)) } } };
}

/** What the parent's phone sends after typing [pin]. */
function parentProof(pin: string, params: { salt: string; iter: number }, pinKey: Buffer, sid: string, parent: TestDevice) {
  const hash = pinHash(pin, b64u.decode(params.salt), params.iter);
  return { pinProof: b64u.encode(pinVerifier(pinKey, hash)), pinConfirm: b64u.encode(pinConfirm(pinKey, sid, parent.xPublic, hash)) };
}

export function pinSuite(name: string, makeStore: () => Promise<Store>) {
  describe(name, () => {
    let store: Store;
    let app: FastifyInstance;
    let clock: number;
    let call: ReturnType<typeof client>;
    let child: TestDevice;
    let parent: TestDevice;

    async function build(requirePinPairing = false) {
      app = await buildApp({ store, push: new RecordingPushSender(), now: () => clock, rateLimitPerMinute: 10_000, requirePinPairing });
      call = client(app, () => clock);
    }

    beforeEach(async () => {
      store = await makeStore();
      clock = Date.now();
      await build();
      child = newDevice();
      parent = newDevice();
      await register(app, child, 'android');
      await register(app, parent, 'ios');
    });
    afterEach(async () => {
      await app.close();
      await store.close();
    });

    async function session(pin = '2580') {
      const c = childPin(pin);
      const s = await call(child, 'POST', '/pairing', c.body);
      expect(s.status).toBe(201);
      expect(s.json.pinCheck).toBe(true);
      return { ...c, sid: s.json.sid as string, code: s.json.code as string };
    }

    it('pairs only with the PIN set on the child, and the child can check the proof itself', async () => {
      const s = await session('2580');
      const params = await call(parent, 'POST', `/pairing/${s.sid}/pin-params`, { code: s.code });
      expect(params.status).toBe(200);
      expect(params.json).toMatchObject({ iter: ITER, attemptsLeft: LIMITS.pinMaxAttempts, childHasFamily: false, separateFamilies: true });
      // The relay hands out the salt, never the verifier.
      expect(JSON.stringify(params.json)).not.toContain(b64u.encode(pinVerifier(s.pinKey, s.hash)));

      const claim = await call(parent, 'POST', `/pairing/${s.sid}/claim`, {
        code: s.code, wrappedFamilyKey: 'a2V5', ...parentProof('2580', params.json, s.pinKey, s.sid, parent),
      });
      expect(claim.status).toBe(200);
      expect(claim.json.pinVerified).toBe(true);

      const state = await call(child, 'GET', `/pairing/${s.sid}`);
      expect(state.json.pinCheck).toBe(true);
      expect(state.json.pinConfirm).toBe(b64u.encode(pinConfirm(s.pinKey, s.sid, parent.xPublic, s.hash)));
      // The parent does not get the confirmation back (it is the child's check).
      expect((await call(parent, 'GET', `/pairing/${s.sid}`)).json.pinConfirm).toBeNull();
      expect((await call(child, 'POST', `/pairing/${s.sid}/confirm`, {})).status).toBe(200);
    });

    it('counts wrong PINs, says how many are left, and never claims on a wrong one', async () => {
      const s = await session('2580');
      const params = (await call(parent, 'POST', `/pairing/${s.sid}/pin-params`, { code: s.code })).json;
      for (let i = 1; i < LIMITS.pinMaxAttempts; i++) {
        const r = await call(parent, 'POST', `/pairing/${s.sid}/claim`, {
          code: s.code, wrappedFamilyKey: 'a2V5', ...parentProof('1111', params, s.pinKey, s.sid, parent),
        });
        expect(r.status).toBe(403);
        expect(r.json).toEqual({ error: 'wrong_pin', attemptsLeft: LIMITS.pinMaxAttempts - i });
        expect((await call(child, 'GET', `/pairing/${s.sid}`)).json.status).toBe('open');
      }
      expect((await call(parent, 'POST', `/pairing/${s.sid}/pin-params`, { code: s.code })).json.attemptsLeft).toBe(1);
      // The right PIN still works on the last attempt.
      const ok = await call(parent, 'POST', `/pairing/${s.sid}/claim`, {
        code: s.code, wrappedFamilyKey: 'a2V5', ...parentProof('2580', params, s.pinKey, s.sid, parent),
      });
      expect(ok.status).toBe(200);
    });

    it('locks the session and the child phone out after the last wrong PIN, across new sessions', async () => {
      const s = await session('2580');
      const params = (await call(parent, 'POST', `/pairing/${s.sid}/pin-params`, { code: s.code })).json;
      let last;
      for (let i = 0; i < LIMITS.pinMaxAttempts; i++) {
        last = await call(parent, 'POST', `/pairing/${s.sid}/claim`, {
          code: s.code, wrappedFamilyKey: 'a2V5', ...parentProof(String(1000 + i), params, s.pinKey, s.sid, parent),
        });
      }
      expect(last!.status).toBe(429);
      expect(last!.json.error).toBe('pin_locked');
      expect(last!.json.retryAfter).toBe(LIMITS.pinLockoutBaseMs / 1000);
      // The session is gone, even for the right PIN.
      expect((await call(parent, 'POST', `/pairing/${s.sid}/claim`, { code: s.code, ...parentProof('2580', params, s.pinKey, s.sid, parent) })).status).toBe(404);
      // A fresh QR code does not reset the count: the child phone cannot open a session.
      const again = await call(child, 'POST', '/pairing', childPin('2580').body);
      expect(again.status).toBe(429);
      expect(again.json.error).toBe('pin_locked');

      // After the lockout one more exhausted session doubles it.
      clock += pinLockoutMs(1) + 1;
      const s2 = await session('2580');
      const p2 = (await call(parent, 'POST', `/pairing/${s2.sid}/pin-params`, { code: s2.code })).json;
      for (let i = 0; i < LIMITS.pinMaxAttempts; i++) {
        last = await call(parent, 'POST', `/pairing/${s2.sid}/claim`, { code: s2.code, wrappedFamilyKey: 'a2V5', ...parentProof('0000', p2, s2.pinKey, s2.sid, parent) });
      }
      expect(last!.json.retryAfter).toBe(pinLockoutMs(2) / 1000);
      expect(pinLockoutMs(2)).toBe(2 * LIMITS.pinLockoutBaseMs);
      expect(pinLockoutMs(50)).toBe(LIMITS.pinLockoutMaxMs);

      // A correct PIN after the lockout clears it.
      clock += pinLockoutMs(2) + 1;
      const s3 = await session('2580');
      const p3 = (await call(parent, 'POST', `/pairing/${s3.sid}/pin-params`, { code: s3.code })).json;
      expect((await call(parent, 'POST', `/pairing/${s3.sid}/claim`, { code: s3.code, wrappedFamilyKey: 'a2V5', ...parentProof('2580', p3, s3.pinKey, s3.sid, parent) })).status).toBe(200);
      expect(await store.getPinLock(child.id)).toBeNull();
    });

    it('refuses a parent app that sends no proof (2.14.x) instead of skipping the check', async () => {
      const s = await session();
      const old = await call(parent, 'POST', `/pairing/${s.sid}/claim`, { code: s.code, wrappedFamilyKey: 'a2V5' });
      expect(old.status).toBe(426);
      expect(old.json.error).toBe('pin_required');
      expect((await call(child, 'GET', `/pairing/${s.sid}`)).json.status).toBe('open');
      // Only the proof without its confirmation is refused the same way.
      const half = await call(parent, 'POST', `/pairing/${s.sid}/claim`, { code: s.code, wrappedFamilyKey: 'a2V5', pinProof: b64u.encode(randomBytes(32)) });
      expect(half.status).toBe(426);
    });

    it('a wrong code still costs a code attempt before any PIN is looked at', async () => {
      const s = await session();
      const wrong = s.code === '000000' ? '000001' : '000000';
      const r = await call(parent, 'POST', `/pairing/${s.sid}/pin-params`, { code: wrong });
      expect(r.status).toBe(403);
      expect(r.json.error).toBe('wrong_code');
    });

    it('keeps 2.14.x sessions working (no verifier, PIN typed on the child) unless the switch is on', async () => {
      const legacy = await call(child, 'POST', '/pairing');
      expect(legacy.status).toBe(201);
      expect(legacy.json.pinCheck).toBe(false);
      expect((await call(parent, 'POST', `/pairing/${legacy.json.sid}/pin-params`, { code: legacy.json.code })).json.error).toBe('child_app_too_old');
      // A proof for a session without a verifier is refused, so nobody believes it was checked.
      const proof = await call(parent, 'POST', `/pairing/${legacy.json.sid}/claim`, { code: legacy.json.code, pinProof: b64u.encode(randomBytes(32)), pinConfirm: b64u.encode(randomBytes(32)) });
      expect(proof.json.error).toBe('child_app_too_old');
      const claim = await call(parent, 'POST', `/pairing/${legacy.json.sid}/claim`, { code: legacy.json.code, wrappedFamilyKey: 'a2V5' });
      expect(claim.status).toBe(200);
      expect(claim.json.pinVerified).toBe(false);

      await app.close();
      await build(true);
      const refused = await call(child, 'POST', '/pairing');
      expect(refused.status).toBe(426);
      expect(refused.json.error).toBe('app_update_required');
      expect((await call(child, 'POST', '/pairing', childPin('1234').body)).status).toBe(201);
    });

    it('a second parent joining the family must prove the same PIN', async () => {
      const s = await session('4711');
      const p = (await call(parent, 'POST', `/pairing/${s.sid}/pin-params`, { code: s.code })).json;
      await call(parent, 'POST', `/pairing/${s.sid}/claim`, { code: s.code, wrappedFamilyKey: 'a2V5', ...parentProof('4711', p, s.pinKey, s.sid, parent) });
      expect((await call(child, 'POST', `/pairing/${s.sid}/confirm`, {})).status).toBe(200);

      // The child's phone (now in the family) shows a new code with the same family PIN.
      const second = newDevice();
      await register(app, second, 'android');
      const s2 = await session('4711');
      const p2 = await call(second, 'POST', `/pairing/${s2.sid}/pin-params`, { code: s2.code });
      expect(p2.json.childHasFamily).toBe(true);
      const wrong = await call(second, 'POST', `/pairing/${s2.sid}/claim`, { code: s2.code, ...parentProof('1234', p2.json, s2.pinKey, s2.sid, second) });
      expect(wrong.json.error).toBe('wrong_pin');
      const ok = await call(second, 'POST', `/pairing/${s2.sid}/claim`, { code: s2.code, ...parentProof('4711', p2.json, s2.pinKey, s2.sid, second) });
      expect(ok.status).toBe(200);
      expect(ok.json.childSuppliesKey).toBe(true);
    });

    it('validates the PIN check it is given', async () => {
      expect((await call(child, 'POST', '/pairing', { pin: { salt: 'short', iter: ITER, verifier: b64u.encode(randomBytes(32)) } })).status).toBe(400);
      expect((await call(child, 'POST', '/pairing', { pin: { salt: b64u.encode(randomBytes(16)), iter: 100, verifier: b64u.encode(randomBytes(32)) } })).status).toBe(400);
      expect((await call(child, 'POST', '/pairing', { pin: { salt: b64u.encode(randomBytes(16)), iter: ITER, verifier: 'x' } })).status).toBe(400);
    });
  });
}

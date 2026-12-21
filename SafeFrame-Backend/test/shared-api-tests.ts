// Behaviour suite shared by the unit run (MemoryStore) and the integration run (PgStore).
import { createHash } from 'node:crypto';
import type { FastifyInstance } from 'fastify';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { buildApp, LIMITS, VERSION } from '../src/api/http-routes.js';
import { RecordingPushSender } from '../src/notifications/push-notifications.js';
import type { Store } from '../src/database/store-interface.js';
import { client, envelopeFor, newDevice, pair, register, signedHeaders, type TestDevice } from './test-helpers.js';

/** 1.19.2: the host-only ops endpoints need this Bearer token (SF_OPERATOR_TOKEN on a relay). */
const OPERATOR_TOKEN = 'o'.repeat(48);
const operator = { authorization: `Bearer ${OPERATOR_TOKEN}` };

export function apiSuite(name: string, makeStore: () => Promise<Store>) {
  describe(name, () => {
    let store: Store;
    let push: RecordingPushSender;
    let app: FastifyInstance;
    let clock: number;
    let call: ReturnType<typeof client>;

    beforeEach(async () => {
      store = await makeStore();
      push = new RecordingPushSender();
      clock = Date.now();
      // Fake Google: "google-token:<sub>" verifies as <sub>; anything else is rejected.
      const google = async (t: string) => {
        if (!t.startsWith('google-token:')) throw new Error('bad');
        return { sub: t.slice('google-token:'.length) };
      };
      // One test registers ten devices from the same address; the per-client registration limit
      // (10/min by default) would sit exactly at the edge, so the suite raises it.
      app = await buildApp({ store, push, google, now: () => clock, rateLimitPerMinute: 10_000, deviceRegistrationsPerMinute: 10_000, operatorToken: OPERATOR_TOKEN });
      call = client(app);
    });
    afterEach(async () => {
      await app.close();
      await store.close();
    });

    it('serves health without auth', async () => {
      const res = await app.inject({ method: 'GET', url: '/health' });
      // The deploy script and the app read this string, so its shape is part of the contract.
      expect(res.json()).toMatchObject({ ok: true, version: VERSION });
      expect(typeof res.json().uptimeSeconds).toBe('number');
    });

    it('serves metrics on the host only, with the operator token, not through Cloudflare', async () => {
      // 1.19.2: the missing cf-connecting-ip header was never authentication.
      expect((await app.inject({ method: 'GET', url: '/metrics' })).statusCode).toBe(401);
      const local = await app.inject({ method: 'GET', url: '/metrics', headers: operator });
      expect(local.statusCode).toBe(200);
      const viaTunnel = await app.inject({ method: 'GET', url: '/metrics', headers: { ...operator, 'cf-connecting-ip': '203.0.113.7' } });
      expect(viaTunnel.statusCode).toBe(404);
    });

    it('registers a device only with proof of possession', async () => {
      const d = newDevice();
      const other = newDevice();
      const body = JSON.stringify({ ed25519Public: d.edPublic, x25519Public: d.xPublic, platform: 'ios' });
      // Signed by a different key but claiming d's id.
      const forged = await app.inject({
        method: 'POST', url: '/devices', payload: body,
        headers: { ...signedHeaders(other, 'POST', '/devices', body), 'x-sf-device': d.id },
      });
      expect(forged.statusCode).toBe(401);
      await register(app, d, 'ios');
      expect((await store.getDevice(d.id))?.platform).toBe('ios');
    });

    it('rejects replayed, stale and tampered requests', async () => {
      const d = newDevice();
      await register(app, d, 'android');
      const headers = signedHeaders(d, 'POST', '/pairing', '', clock);
      delete (headers as Partial<typeof headers>)['content-type'];
      expect((await app.inject({ method: 'POST', url: '/pairing', headers })).statusCode).toBe(201);
      const replay = await app.inject({ method: 'POST', url: '/pairing', headers });
      expect(replay.statusCode).toBe(401);
      expect(replay.json().error).toBe('replay');

      const stale = signedHeaders(d, 'POST', '/pairing', '', clock - LIMITS.clockSkewMs - 1000);
      delete (stale as Partial<typeof stale>)['content-type'];
      const staleRes = (await app.inject({ method: 'POST', url: '/pairing', headers: stale })).json();
      expect(staleRes.error).toBe('stale');
      expect(staleRes.serverTime).toBe(clock); // the client re-signs with this offset

      const body = JSON.stringify({ pushToken: 'a' });
      const tampered = signedHeaders(d, 'PUT', `/devices/${d.id}/push-token`, body);
      const res = await app.inject({ method: 'PUT', url: `/devices/${d.id}/push-token`, headers: tampered, payload: JSON.stringify({ pushToken: 'b' }) });
      expect(res.json().error).toBe('bad_signature');
    });

    it('pairs a child and a parent; the code is single use', async () => {
      const child = newDevice();
      const parent = newDevice();
      await register(app, child, 'android');
      await register(app, parent, 'ios');

      const session = await call(child, 'POST', '/pairing');
      expect(session.json.code).toMatch(/^\d{6}$/);
      const claim = await call(parent, 'POST', `/pairing/${session.json.sid}/claim`, { code: session.json.code, wrappedFamilyKey: 'a2V5' });
      expect(claim.status).toBe(200);
      expect(claim.json.child.x25519Public).toBe(child.xPublic);

      const state = await call(child, 'GET', `/pairing/${session.json.sid}`);
      expect(state.json.parent.x25519Public).toBe(parent.xPublic);
      expect(state.json.wrappedKeyFromParent).toBe('a2V5');

      const confirm = await call(child, 'POST', `/pairing/${session.json.sid}/confirm`, {});
      expect(confirm.json.familyId).toBe(claim.json.familyId);
      const family = await call(parent, 'GET', `/families/${claim.json.familyId}`);
      expect(family.json.members.map((m: { role: string }) => m.role).sort()).toEqual(['CHILD', 'PARENT']);

      const again = await call(newDevice(), 'POST', `/pairing/${session.json.sid}/claim`, { code: session.json.code });
      expect(again.status).toBe(401); // unregistered device
      const intruder = newDevice();
      await register(app, intruder, 'ios');
      expect((await call(intruder, 'POST', `/pairing/${session.json.sid}/claim`, { code: session.json.code, wrappedFamilyKey: 'a2V5' })).status).toBe(409);
      expect((await call(child, 'POST', `/pairing/${session.json.sid}/confirm`, {})).status).toBe(409);
    });

    it('kills a session after five wrong codes and after ten minutes', async () => {
      const child = newDevice();
      const parent = newDevice();
      await register(app, child, 'android');
      await register(app, parent, 'ios');
      const s = await call(child, 'POST', '/pairing');
      const wrong = s.json.code === '000000' ? '111111' : '000000';
      for (let i = 0; i < LIMITS.pairingMaxAttempts; i++) {
        expect((await call(parent, 'POST', `/pairing/${s.json.sid}/claim`, { code: wrong, wrappedFamilyKey: 'a2V5' })).status).toBe(403);
      }
      expect((await call(parent, 'POST', `/pairing/${s.json.sid}/claim`, { code: s.json.code, wrappedFamilyKey: 'a2V5' })).status).toBe(404);

      const s2 = await call(child, 'POST', '/pairing');
      // Expire it in the store (moving the server clock would also stale the request signature).
      await store.updatePairing(s2.json.sid, { expiresAt: clock - 1 });
      expect((await call(parent, 'POST', `/pairing/${s2.json.sid}/claim`, { code: s2.json.code, wrappedFamilyKey: 'a2V5' })).status).toBe(404);
    });

    it('supports a second parent joining via the child (child supplies the key)', async () => {
      const child = newDevice();
      const mum = newDevice();
      const dad = newDevice();
      for (const [d, p] of [[child, 'android'], [mum, 'ios'], [dad, 'android']] as const) await register(app, d, p);
      const familyId = await pair(app, child, mum);
      const s = await call(child, 'POST', '/pairing');
      expect(s.json.childFamilyId).toBe(familyId);
      const claim = await call(dad, 'POST', `/pairing/${s.json.sid}/claim`, { code: s.json.code });
      expect(claim.json.childSuppliesKey).toBe(true);
      expect((await call(child, 'POST', `/pairing/${s.json.sid}/confirm`, {})).status).toBe(400);
      expect((await call(child, 'POST', `/pairing/${s.json.sid}/confirm`, { wrappedFamilyKey: 'a2V5' })).status).toBe(200);
      expect((await call(dad, 'GET', `/pairing/${s.json.sid}`)).json.wrappedKeyFromChild).toBe('a2V5');
      expect((await store.members(familyId)).length).toBe(3);
    });

    it('relays envelopes with push, dedup, cursor fetch, ack and purge', async () => {
      const child = newDevice();
      const parent = newDevice();
      await register(app, child, 'android');
      await register(app, parent, 'ios');
      const familyId = await pair(app, child, parent);

      const env = envelopeFor(familyId, child.id);
      const first = await call(child, 'POST', `/families/${familyId}/messages`, env);
      expect(first.status).toBe(201);
      const dup = await call(child, 'POST', `/families/${familyId}/messages`, env);
      expect(dup.json).toEqual({ duplicate: true });

      await vi.waitFor(() => expect(push.sent).toHaveLength(1)); // pushed after the reply
      expect(push.sent[0]!.deviceId).toBe(parent.id);
      expect(JSON.parse(push.sent[0]!.payload.env!)).toEqual(env); // ciphertext only, never plaintext

      const fetched = await call(parent, 'GET', `/families/${familyId}/messages?since=0`);
      expect(fetched.json.messages).toHaveLength(1);
      expect(fetched.json.messages[0].envelope).toEqual(env);
      expect((await call(child, 'GET', `/families/${familyId}/messages?since=0`)).json.messages).toHaveLength(0);

      await call(parent, 'POST', `/families/${familyId}/messages/ack`, { cursor: fetched.json.next });
      expect((await store.purge(clock)).messages).toBe(1);
      expect((await call(parent, 'GET', `/families/${familyId}/messages?since=0`)).json.messages).toHaveLength(0);
    });

    it('drops unacked envelopes after the 7-day TTL', async () => {
      const child = newDevice();
      const parent = newDevice();
      await register(app, child, 'android');
      await register(app, parent, 'ios');
      const familyId = await pair(app, child, parent);
      await call(child, 'POST', `/families/${familyId}/messages`, envelopeFor(familyId, child.id));
      expect((await store.purge(clock + LIMITS.messageTtlMs - 1)).messages).toBe(0);
      expect((await store.purge(clock + LIMITS.messageTtlMs)).messages).toBe(1);
    });

    it('rejects envelopes from non-members or with a spoofed sender', async () => {
      const child = newDevice();
      const parent = newDevice();
      const stranger = newDevice();
      for (const [d, p] of [[child, 'android'], [parent, 'ios'], [stranger, 'ios']] as const) await register(app, d, p);
      const familyId = await pair(app, child, parent);
      expect((await call(stranger, 'POST', `/families/${familyId}/messages`, envelopeFor(familyId, stranger.id))).status).toBe(403);
      expect((await call(parent, 'POST', `/families/${familyId}/messages`, envelopeFor(familyId, child.id))).status).toBe(400);
      expect((await call(child, 'POST', `/families/${familyId}/messages`, { ...envelopeFor(familyId, child.id), extra: 'x' })).status).toBe(400);
    });

    it('unpairs a member and erases a device (GDPR)', async () => {
      const child = newDevice();
      const parent = newDevice();
      await register(app, child, 'android');
      await register(app, parent, 'ios');
      const familyId = await pair(app, child, parent);
      await call(child, 'POST', `/families/${familyId}/messages`, envelopeFor(familyId, child.id));

      expect((await call(child, 'DELETE', `/families/${familyId}/members/${parent.id}`)).status).toBe(403);
      expect((await call(parent, 'DELETE', `/families/${familyId}/members/${child.id}`)).status).toBe(204);
      expect(await store.familyOf(child.id)).toBeNull();

      expect((await call(parent, 'DELETE', `/devices/${parent.id}`)).status).toBe(204);
      expect(await store.getDevice(parent.id)).toBeNull();
      expect(await store.familyOf(parent.id)).toBeNull();
      expect(await store.messagesSince(familyId, 'none', 0, 10)).toHaveLength(0);
    });

    describe('several children, one family each (1.14.0)', () => {
      async function dev(platform: 'ios' | 'android' = 'android') {
        const d = newDevice();
        await register(app, d, platform);
        return d;
      }
      async function devices(n: number) {
        const out: TestDevice[] = [];
        for (let i = 0; i < n; i++) out.push(await dev());
        return out;
      }

      it('gives every child its own family; siblings cannot reach each other', async () => {
        const parent = await dev('ios');
        const anna = await dev();
        const bence = await dev();
        const fa = await pair(app, anna, parent, true);
        const fb = await pair(app, bence, parent, true);
        expect(fa).not.toBe(fb);
        expect((await store.familiesOf(parent.id)).map((f) => f.familyId)).toEqual([fa, fb]);
        expect((await store.members(fb)).map((m) => m.deviceId).sort()).toEqual([bence.id, parent.id].sort());
        // Anna's phone is not in Bence's family: no mailbox, no member list.
        expect((await call(anna, 'GET', `/families/${fb}/messages`)).status).toBe(403);
        expect((await call(anna, 'GET', `/families/${fb}`)).status).toBe(403);
        const env = envelopeFor(fb, bence.id);
        expect((await call(bence, 'POST', `/families/${fb}/messages`, env)).status).toBe(201);
        expect((await call(parent, 'GET', `/families/${fb}/messages`)).json.messages).toHaveLength(1);
        expect((await call(parent, 'GET', `/families/${fa}/messages`)).json.messages).toHaveLength(0);
      });

      it('keeps the old behaviour for an older parent app, and refuses it once there are two families', async () => {
        const parent = await dev('ios');
        const anna = await dev();
        const bence = await dev();
        const cili = await dev();
        const fa = await pair(app, anna, parent);
        // One family: an older app still adds the second child into it, exactly as before.
        expect(await pair(app, bence, parent)).toBe(fa);
        // Once a newer app has split a child off, an older app cannot pick a family.
        await pair(app, cili, await dev()); // unrelated family, must not matter
        const dora = await dev();
        await pair(app, dora, parent, true);
        const emil = await dev();
        const s = await call(emil, 'POST', '/pairing');
        const old = await call(parent, 'POST', `/pairing/${s.json.sid}/claim`, { code: s.json.code, wrappedFamilyKey: 'a2V5' });
        expect(old.status).toBe(409);
        expect(old.json.error).toBe('family_required');
      });

      it('joins the family a child already has (second parent) with the child-supplied key', async () => {
        const mum = await dev('ios');
        const dad = await dev('ios');
        const anna = await dev();
        const bence = await dev();
        const fa = await pair(app, anna, mum, true);
        await pair(app, bence, dad, true);
        const s = await call(anna, 'POST', '/pairing');
        expect(s.json.childFamilyId).toBe(fa);
        const bad = await call(dad, 'POST', `/pairing/${s.json.sid}/claim`, { code: s.json.code, wrappedFamilyKey: 'a2V5', newFamily: true });
        expect(bad.status).toBe(400);
        const claim = await call(dad, 'POST', `/pairing/${s.json.sid}/claim`, { code: s.json.code, newFamily: true });
        expect(claim.status).toBe(200);
        expect(claim.json).toMatchObject({ familyId: fa, childSuppliesKey: true });
        expect((await call(anna, 'POST', `/pairing/${s.json.sid}/confirm`, { wrappedFamilyKey: 'a2V5' })).status).toBe(200);
        expect((await store.familiesOf(dad.id)).length).toBe(2);
      });

      it(`caps a parent at ${LIMITS.familiesPerParent} children`, async () => {
        const parent = await dev('ios');
        const kids = await devices(LIMITS.familiesPerParent + 1);
        for (const kid of kids.slice(0, -1)) await pair(app, kid, parent, true);
        const s = await call(kids.at(-1)!, 'POST', '/pairing');
        const over = await call(parent, 'POST', `/pairing/${s.json.sid}/claim`, { code: s.json.code, wrappedFamilyKey: 'a2V5', newFamily: true });
        expect(over.status).toBe(409);
        expect(over.json).toMatchObject({ error: 'too_many_children', max: LIMITS.familiesPerParent });
        expect((await store.familiesOf(parent.id)).length).toBe(LIMITS.familiesPerParent);
      });

      it('a child phone is never a parent, whatever the flag says', async () => {
        const parent = await dev('ios');
        const anna = await dev();
        const bence = await dev();
        await pair(app, anna, parent, true);
        const s = await call(bence, 'POST', '/pairing');
        const res = await call(anna, 'POST', `/pairing/${s.json.sid}/claim`, { code: s.json.code, wrappedFamilyKey: 'a2V5', newFamily: true });
        expect(res.status).toBe(403);
      });

      it('removing one child deletes only that family', async () => {
        const parent = await dev('ios');
        const anna = await dev();
        const bence = await dev();
        const fa = await pair(app, anna, parent, true);
        const fb = await pair(app, bence, parent, true);
        expect((await call(parent, 'DELETE', `/families/${fb}/members/${bence.id}`)).status).toBe(204);
        expect((await call(parent, 'DELETE', `/families/${fb}/members/${parent.id}`)).status).toBe(204);
        expect(await store.members(fb)).toEqual([]);
        expect((await store.familiesOf(parent.id)).map((f) => f.familyId)).toEqual([fa]);
        expect((await store.members(fa)).length).toBe(2);
      });
    });

    describe('parent account (Google) and code-locked backup', () => {
      const proof = 'cHJvb2YtcHJvb2YtcHJvb2YtcHJvb2YtcHJvb2YtMDE'; // 32 bytes, base64url
      const verifier = createHash('sha256').update(Buffer.from(proof, 'base64url')).digest('base64url');
      const signIn = (d: TestDevice, sub = 'alice-1234567890') => call(d, 'POST', '/accounts/google', { idToken: `google-token:${sub}` });

      async function backedUpFamily() {
        const child = newDevice();
        const parent = newDevice();
        await register(app, child, 'ios');
        await register(app, parent, 'android');
        const familyId = await pair(app, child, parent);
        expect((await signIn(parent)).status).toBe(200);
        const put = await call(parent, 'PUT', `/accounts/backups/${familyId}`, { blob: 'c2VhbGVk', verifier });
        expect(put.status).toBe(204);
        return { child, parent, familyId };
      }

      it('rejects a bad ID token and stores no e-mail, only a hashed account id', async () => {
        const d = newDevice();
        await register(app, d, 'android');
        expect((await call(d, 'POST', '/accounts/google', { idToken: 'not-a-google-token-at-all' })).status).toBe(401);
        const ok = await signIn(d);
        expect(ok.json.accountId).toMatch(/^a_[A-Za-z0-9_-]{22}$/);
        expect(ok.json.accountId).not.toContain('alice');
      });

      it('restores the family on a new phone only with the proof, and drops the old phone', async () => {
        const { child, parent, familyId } = await backedUpFamily();
        const fresh = newDevice();
        await register(app, fresh, 'ios');
        const login = await signIn(fresh);
        expect(login.json.backups).toEqual([{ familyId, updatedAt: clock }]);
        const list = await call(fresh, 'GET', '/accounts/backups');
        expect(list.json.backups[0]).toMatchObject({ familyId, blob: 'c2VhbGVk' });

        const wrong = await call(fresh, 'POST', '/accounts/restore', { familyId, proof: 'd3JvbmctcHJvb2Ytd3JvbmctcHJvb2Ytd3JvbmctMDE' });
        expect(wrong.status).toBe(403);
        expect(await store.familyOf(fresh.id)).toBeNull();

        const ok = await call(fresh, 'POST', '/accounts/restore', { familyId, proof });
        expect(ok.status).toBe(200);
        const members = await store.members(familyId);
        expect(members.map((m) => m.deviceId).sort()).toEqual([child.id, fresh.id].sort());
        expect(members.find((m) => m.deviceId === fresh.id)?.role).toBe('PARENT');
        expect(members.some((m) => m.deviceId === parent.id)).toBe(false);
      });

      it('restores several children onto one new phone only when the app asks for it (1.14.0)', async () => {
        const parent = newDevice();
        const [anna, bence] = [newDevice(), newDevice()];
        for (const d of [parent, anna, bence]) await register(app, d, 'android');
        const fa = await pair(app, anna, parent, true);
        const fb = await pair(app, bence, parent, true);
        await signIn(parent);
        for (const f of [fa, fb]) expect((await call(parent, 'PUT', `/accounts/backups/${f}`, { blob: 'c2VhbGVk', verifier })).status).toBe(204);

        const fresh = newDevice();
        await register(app, fresh, 'ios');
        expect((await signIn(fresh)).json.backups.map((b: { familyId: string }) => b.familyId).sort()).toEqual([fa, fb].sort());
        expect((await call(fresh, 'POST', '/accounts/restore', { familyId: fa, proof })).status).toBe(200);
        // An older app keeps the one-family rule.
        const old = await call(fresh, 'POST', '/accounts/restore', { familyId: fb, proof });
        expect(old.status).toBe(409);
        expect((await call(fresh, 'POST', '/accounts/restore', { familyId: fb, proof, addFamily: true })).status).toBe(200);
        expect((await store.familiesOf(fresh.id)).map((f) => f.familyId).sort()).toEqual([fa, fb].sort());
        expect(await store.familiesOf(parent.id)).toEqual([]);
        // Restoring the same family again is harmless.
        expect((await call(fresh, 'POST', '/accounts/restore', { familyId: fa, proof, addFamily: true })).status).toBe(200);
      });

      it('drops one family\'s backup and keeps the others (1.14.0)', async () => {
        const { parent, familyId } = await backedUpFamily();
        const kid = newDevice();
        await register(app, kid, 'android');
        const other = await pair(app, kid, parent, true);
        expect((await call(parent, 'PUT', `/accounts/backups/${other}`, { blob: 'c2VhbGVk', verifier })).status).toBe(204);
        expect((await call(parent, 'DELETE', `/accounts/backups/${other}`)).status).toBe(204);
        expect((await call(parent, 'GET', '/accounts/backups')).json.backups.map((b: { familyId: string }) => b.familyId)).toEqual([familyId]);
        // Another account cannot touch it; a device without an account is refused.
        const stranger = newDevice();
        await register(app, stranger, 'ios');
        expect((await call(stranger, 'DELETE', `/accounts/backups/${familyId}`)).status).toBe(403);
        await signIn(stranger, 'mallory-0987654321');
        expect((await call(stranger, 'DELETE', `/accounts/backups/${familyId}`)).status).toBe(204);
        expect((await call(parent, 'GET', '/accounts/backups')).json.backups).toHaveLength(1);
      });

      it('a child phone cannot restore a family next to its own, even with the flag', async () => {
        const { familyId } = await backedUpFamily();
        const kid = newDevice();
        const other = newDevice();
        await register(app, kid, 'android');
        await register(app, other, 'android');
        await pair(app, kid, other, true);
        await signIn(kid);
        expect((await call(kid, 'POST', '/accounts/restore', { familyId, proof, addFamily: true })).status).toBe(409);
      });

      it('another Google account sees no backup and cannot restore', async () => {
        const { familyId } = await backedUpFamily();
        const stranger = newDevice();
        await register(app, stranger, 'ios');
        expect((await signIn(stranger, 'mallory-0987654321')).json.backups).toEqual([]);
        expect((await call(stranger, 'POST', '/accounts/restore', { familyId, proof })).status).toBe(404);
      });

      it('only a parent member with an account can back up', async () => {
        const { child, familyId } = await backedUpFamily();
        expect((await call(child, 'PUT', `/accounts/backups/${familyId}`, { blob: 'eA', verifier })).status).toBe(403);
        await signIn(child, 'kid-1111111111111');
        expect((await call(child, 'PUT', `/accounts/backups/${familyId}`, { blob: 'eA', verifier })).status).toBe(403);
      });

      it('deleting the account removes its backups', async () => {
        const { parent } = await backedUpFamily();
        expect((await call(parent, 'DELETE', '/accounts/me')).status).toBe(204);
        const again = newDevice();
        await register(app, again, 'android');
        expect((await signIn(again)).json.backups).toEqual([]);
      });
    });
  });
}

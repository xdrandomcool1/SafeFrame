import { randomUUID } from 'node:crypto';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import type { FastifyInstance } from 'fastify';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { buildApp, LIMITS } from '../src/api/http-routes.js';
import { RecordingPushSender } from '../src/notifications/push-notifications.js';
import { MemoryStore } from '../src/database/in-memory-store.js';
import { detectionLogIn } from '../src/telemetry/detection-log-storage.js';
import { client, envelopeFor, newDevice, pair, register } from './test-helpers.js';

/**
 * Relay 1.19.2 security fixes:
 * 1. the host-only ops endpoints (/health/deep, /metrics, /debug/detections/summary) need the
 *    operator token — the absent cf-connecting-ip header was never authentication;
 * 2. the telemetry gate fails closed: no cf-connecting-ip header is honoured only from the host
 *    itself (localhost socket), so a direct hit on the origin cannot skip the host allowlist and
 *    the HTTPS rule;
 * 3. envelope validation: familyId charset, a lower bound on ts, and the size cap in bytes.
 */

const OPERATOR = 'o'.repeat(48);
const PASSWORD = 'correct horse battery staple';
const HOST = 'telemetria.csg.technology';
const OPS_URLS = ['/health/deep', '/metrics', '/debug/detections/summary'];
const bearer = (token = OPERATOR) => ({ authorization: `Bearer ${token}` });
/** A request as cloudflared delivers it: the visitor's address, the hostname and the scheme. */
const viaCf = (host = HOST, scheme = 'https', ip = '198.51.100.7') => ({
  'cf-connecting-ip': ip,
  host,
  'cf-visitor': JSON.stringify({ scheme }),
  'x-forwarded-proto': scheme,
});

describe('host-only ops endpoints need the operator token (relay 1.19.2)', () => {
  let dir: string;
  let app: FastifyInstance;

  beforeEach(async () => {
    dir = mkdtempSync(join(tmpdir(), 'sf-host-only-'));
    app = await buildApp({
      store: new MemoryStore(),
      push: new RecordingPushSender(),
      detections: detectionLogIn(dir),
      rateLimitPerMinute: 10_000,
      operatorToken: OPERATOR,
      telemetryPassword: PASSWORD,
      telemetryHosts: [HOST],
    });
  });
  afterEach(async () => {
    await app.close();
    rmSync(dir, { recursive: true, force: true });
  });

  it('refuses every ops endpoint without a token and with a wrong one, and answers with the right one', async () => {
    for (const url of OPS_URLS) {
      const none = await app.inject({ method: 'GET', url });
      expect(none.statusCode).toBe(401);
      expect(none.json()).toEqual({ error: 'unauthorized' });
      const wrong = await app.inject({ method: 'GET', url, headers: bearer('x'.repeat(48)) });
      expect(wrong.statusCode).toBe(401);
      const ok = await app.inject({ method: 'GET', url, headers: bearer() });
      expect(ok.statusCode).toBe(200);
    }
    // A malformed Authorization header is not a credential either.
    expect((await app.inject({ method: 'GET', url: '/metrics', headers: { authorization: OPERATOR } })).statusCode).toBe(401);
    expect((await app.inject({ method: 'GET', url: '/metrics', headers: { authorization: 'Basic b2s=' } })).statusCode).toBe(401);
  });

  it('still answers 404 through Cloudflare, even with a valid token', async () => {
    for (const url of OPS_URLS) {
      const res = await app.inject({ method: 'GET', url, headers: { ...viaCf(), ...bearer() } });
      expect(res.statusCode).toBe(404);
    }
  });

  it('fails closed when no operator token is configured', async () => {
    const bare = await buildApp({
      store: new MemoryStore(),
      push: new RecordingPushSender(),
      detections: detectionLogIn(dir),
      rateLimitPerMinute: 10_000,
    });
    for (const url of OPS_URLS) {
      // With or without a credential offered: there is nothing to check it against.
      expect((await bare.inject({ method: 'GET', url })).statusCode).toBe(404);
      const res = await bare.inject({ method: 'GET', url, headers: bearer() });
      expect(res.statusCode).toBe(404);
      expect(res.json()).toEqual({ error: 'operator_disabled' });
    }
    await bare.close();
  });

  it('counts wrong tokens per client and locks the client out after ten', async () => {
    for (let i = 0; i < 10; i++) {
      const res = await app.inject({ method: 'GET', url: '/metrics', headers: bearer(`wrong-${i}`.padEnd(48, 'x')) });
      expect(res.statusCode).toBe(401);
    }
    // Even the right token is refused while the client is locked out…
    const locked = await app.inject({ method: 'GET', url: '/metrics', headers: bearer() });
    expect(locked.statusCode).toBe(429);
    expect(locked.json().error).toBe('too_many_attempts');
    // …but only that client: another address still gets in.
    const other = await app.inject({ method: 'GET', url: '/metrics', headers: bearer(), remoteAddress: '10.9.8.7' });
    expect(other.statusCode).toBe(200);
  });
});

describe('telemetry gate fails closed (relay 1.19.2)', () => {
  let dir: string;
  let app: FastifyInstance;

  beforeEach(async () => {
    dir = mkdtempSync(join(tmpdir(), 'sf-gate-'));
    app = await buildApp({
      store: new MemoryStore(),
      push: new RecordingPushSender(),
      detections: detectionLogIn(dir),
      rateLimitPerMinute: 10_000,
      operatorToken: OPERATOR,
      telemetryPassword: PASSWORD,
      telemetryHosts: [HOST],
    });
  });
  afterEach(async () => {
    await app.close();
    rmSync(dir, { recursive: true, force: true });
  });

  it('refuses a request with no Cloudflare header that does not come from the host itself', async () => {
    // A direct hit on the origin: no cf-connecting-ip, a remote socket. Even a spoofed Host
    // header must not open the page, the login or the data endpoint.
    const spoofed = { host: HOST, remoteAddress: '203.0.113.9' };
    expect((await app.inject({ method: 'GET', url: '/telemetria', ...spoofed })).statusCode).toBe(404);
    const login = await app.inject({
      method: 'POST', url: '/telemetria/api/login', ...spoofed,
      headers: { host: HOST, 'content-type': 'application/json' },
      payload: { password: PASSWORD },
    });
    expect(login.statusCode).toBe(404);
    expect(login.headers['set-cookie']).toBeUndefined();
    expect((await app.inject({ method: 'GET', url: '/telemetria/api/summary', ...spoofed })).statusCode).toBe(404);
  });

  it('still answers on the host itself: localhost sockets without a Cloudflare header', async () => {
    for (const remoteAddress of [undefined, '127.0.0.1', '::1', '::ffff:127.0.0.1']) {
      const res = await app.inject({ method: 'GET', url: '/telemetria', remoteAddress });
      expect(res.statusCode).toBe(200);
    }
    // The login works on the host over plain HTTP (curl, an SSH tunnel): the password never
    // leaves the machine. Through Cloudflare HTTPS is still enforced (below).
    const login = await app.inject({
      method: 'POST', url: '/telemetria/api/login',
      headers: { 'content-type': 'application/json' },
      payload: { password: PASSWORD },
    });
    expect(login.statusCode).toBe(200);
  });

  it('keeps the Cloudflare path exactly as it was', async () => {
    expect((await app.inject({ method: 'GET', url: '/telemetria', headers: viaCf(HOST, 'https') })).statusCode).toBe(200);
    const plain = await app.inject({ method: 'GET', url: '/telemetria', headers: viaCf(HOST, 'http') });
    expect(plain.statusCode).toBe(403);
    expect((await app.inject({ method: 'GET', url: '/telemetria', headers: viaCf('evil.example') })).statusCode).toBe(404);
    const data = await app.inject({ method: 'GET', url: '/telemetria/api/summary', headers: viaCf(HOST, 'http') });
    expect(data.statusCode).toBe(403);
    expect(data.json()).toEqual({ error: 'https_required' });
  });
});

describe('envelope validation (relay 1.19.2)', () => {
  let dir: string;
  let app: FastifyInstance;
  let call: ReturnType<typeof client>;
  let child: ReturnType<typeof newDevice>;
  let familyId: string;

  beforeEach(async () => {
    dir = mkdtempSync(join(tmpdir(), 'sf-envelope-'));
    app = await buildApp({
      store: new MemoryStore(),
      push: new RecordingPushSender(),
      rateLimitPerMinute: 10_000,
      operatorToken: OPERATOR,
    });
    call = client(app);
    child = newDevice();
    const parent = newDevice();
    await register(app, child, 'android');
    await register(app, parent, 'ios');
    familyId = await pair(app, child, parent);
  });
  afterEach(async () => {
    await app.close();
    rmSync(dir, { recursive: true, force: true });
  });

  const post = (env: unknown) => call(child, 'POST', `/families/${familyId}/messages`, env);

  it('rejects a familyId outside the URL-safe charset', async () => {
    const env = envelopeFor(familyId, child.id);
    for (const bad of ['bad family!', 'f.with.dot', 'x'.repeat(65), '', 'f/../etc']) {
      const res = await post({ ...env, id: randomUUID(), familyId: bad });
      expect(res.status).toBe(400);
      expect(res.json.error).toBe('invalid_request');
    }
    // The relay's own family ids (f_ + base64url) still pass, and a schema-valid but foreign
    // familyId fails on the mismatch check, not on the charset.
    expect((await post({ ...env, id: randomUUID() })).status).toBe(201);
    const foreign = await post({ ...env, id: randomUUID(), familyId: 'a'.repeat(64) });
    expect(foreign.status).toBe(400);
    expect(foreign.json.error).toBe('envelope_mismatch');
  });

  it('rejects an envelope stamped too far in the past, like one from the future', async () => {
    // Owner decision: the past bound equals the relay's own mailbox retention, so anything
    // younger than messageTtlMs is still accepted (a phone offline for days sends an old ts
    // on purpose — its outbox seals the envelope when it is queued).
    expect(LIMITS.envelopePastMs).toBe(LIMITS.messageTtlMs);
    const env = envelopeFor(familyId, child.id);
    const old = await post({ ...env, id: randomUUID(), ts: Date.now() - LIMITS.envelopePastMs - 60_000 });
    expect(old.status).toBe(400);
    expect(old.json.error).toBe('envelope_too_old');
    const future = await post({ ...env, id: randomUUID(), ts: Date.now() + LIMITS.envelopeFutureMs + 60_000 });
    expect(future.status).toBe(400);
    expect(future.json.error).toBe('envelope_from_future');
    // Just inside both bounds is accepted — including a ts almost a week old (a weekend offline).
    const inside = await post({ ...env, id: randomUUID(), ts: Date.now() - LIMITS.envelopePastMs + 60_000 });
    expect(inside.status).toBe(201);
    const weekend = await post({ ...env, id: randomUUID(), ts: Date.now() - 60 * 3600_000 });
    expect(weekend.status).toBe(201);
  });

  it('caps the envelope size in bytes and answers with the limit', async () => {
    // Every envelope field is ASCII-validated (familyId charset, base64url ct/nonce, uuid id), so
    // characters and bytes agree here; the cap is still measured in bytes, like the body limit.
    const base = { v: 1, id: randomUUID(), familyId, sender: child.id, ts: Date.now(), nonce: 'A'.repeat(16) };
    const fits = await post({ ...base, ct: 'A'.repeat(60_000) });
    expect(fits.status).toBe(201);
    // Over the envelope cap (60 KiB) but under the body cap (64 KiB), so this check answers.
    const big = await post({ ...base, id: randomUUID(), ct: 'A'.repeat(61_400) });
    expect(big.status).toBe(413);
    expect(big.json).toEqual({ error: 'too_large', limit: LIMITS.envelopeBytes });
  });
});

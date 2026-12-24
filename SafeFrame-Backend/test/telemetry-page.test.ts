import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import type { FastifyInstance } from 'fastify';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { buildApp } from '../src/api/http-routes.js';
import { FailedLoginLimiter, hostOf, SessionSigner, visitorScheme } from '../src/telemetry/telemetry-dashboard-api.js';
import { RecordingPushSender } from '../src/notifications/push-notifications.js';
import { MemoryStore } from '../src/database/in-memory-store.js';
import { detectionLogIn } from '../src/telemetry/detection-log-storage.js';
import { client, newDevice, register } from './test-helpers.js';

/** Relay 1.12.0: the telemetry page, its password login and its data endpoint (docs/OPERATIONS_AND_DEPLOY_GUIDE.md). */

// The session signer resolves its salt from the env at construction; pin it here so the tests never
// read or write a real salt file (~/.safeframe/telemetry-session-salt) on the machine running them.
process.env.SAFEFRAME_TELEMETRY_SESSION_SALT ??= 'telemetry-page-test-salt';

const PASSWORD = 'correct horse battery staple';
const TOKEN = 'a'.repeat(48);
const HOST = 'telemetria.csg.technology';
/** A request as cloudflared delivers it: the visitor's address, the hostname and the scheme. */
const viaCf = (host = HOST, scheme = 'https', ip = '198.51.100.7') => ({
  'cf-connecting-ip': ip,
  host,
  'cf-visitor': JSON.stringify({ scheme }),
  'x-forwarded-proto': scheme,
});
const bearer = (token = TOKEN) => ({ authorization: `Bearer ${token}` });
/** The cookie a successful login sets, as a request header. */
const cookieOf = (res: { headers: Record<string, unknown> }) => String(res.headers['set-cookie']).split(';')[0];

describe('telemetry page (relay 1.12.0)', () => {
  let dir: string;
  let app: FastifyInstance;

  // `null` = the relay has no credential at all (a default parameter would swallow undefined).
  async function build(password: string | null = PASSWORD, withLog = true) {
    await app?.close();
    app = await buildApp({
      store: new MemoryStore(),
      push: new RecordingPushSender(),
      detections: withLog ? detectionLogIn(dir) : undefined,
      rateLimitPerMinute: 10_000,
      // The admin token stays set: the ops endpoints must keep working while the page is off.
      adminToken: TOKEN,
      telemetryPassword: password ?? undefined,
      telemetryHosts: [HOST],
    });
    return app;
  }

  async function login(ip = '198.51.100.7', password = PASSWORD) {
    return app.inject({
      method: 'POST', url: '/telemetria/api/login',
      headers: { ...viaCf(HOST, 'https', ip), 'content-type': 'application/json' },
      payload: { password },
    });
  }

  beforeEach(async () => {
    dir = mkdtempSync(join(tmpdir(), 'sf-telemetry-page-'));
    await build();
  });
  afterEach(async () => {
    await app.close();
    rmSync(dir, { recursive: true, force: true });
  });

  describe('the page', () => {
    it('is the front page of the telemetry host, over HTTPS, uncached, unindexed and locked down', async () => {
      for (const url of ['/', '/telemetria']) {
        const res = await app.inject({ method: 'GET', url, headers: viaCf() });
        expect(res.statusCode).toBe(200);
        expect(res.headers['content-type']).toContain('text/html');
        expect(res.body).toContain('telemetria.js');
        expect(res.body).toContain('id="password"');
        expect(res.body).not.toContain('id="token"');
        expect(res.headers['cache-control']).toBe('no-store');
        expect(res.headers['x-robots-tag']).toBe('noindex, nofollow');
        expect(res.headers['content-security-policy']).toContain("default-src 'none'");
        expect(res.headers['content-security-policy']).toContain("frame-ancestors 'none'");
        expect(res.headers['strict-transport-security']).toBeDefined();
      }
    });

    it('leaves the existing hostnames as they were', async () => {
      const home = await app.inject({ method: 'GET', url: '/', headers: viaCf('safeframe.csg.technology') });
      expect(home.statusCode).toBe(200);
      expect(home.body).not.toContain('telemetria.js');
      for (const host of ['safeframe.csg.technology', 'safeframe-api.csg.technology']) {
        expect((await app.inject({ method: 'GET', url: '/telemetria', headers: viaCf(host) })).statusCode).toBe(404);
        expect((await app.inject({ method: 'GET', url: '/telemetria/api/summary', headers: viaCf(host) })).statusCode).toBe(404);
        expect((await app.inject({ method: 'POST', url: '/telemetria/api/login', headers: { ...viaCf(host), 'content-type': 'application/json' }, payload: { password: PASSWORD } })).statusCode).toBe(404);
      }
      // X-Forwarded-Host cannot move a request onto the telemetry host.
      const spoofed = await app.inject({
        method: 'GET', url: '/telemetria', headers: { ...viaCf('safeframe.csg.technology'), 'x-forwarded-host': HOST },
      });
      expect(spoofed.statusCode).toBe(404);
    });

    it('keeps the host-only endpoints host-only on the telemetry host too', async () => {
      for (const url of ['/debug/detections/summary', '/metrics', '/health/deep']) {
        expect((await app.inject({ method: 'GET', url, headers: { ...viaCf(), ...bearer() } })).statusCode).toBe(404);
      }
    });

    it('refuses plain HTTP through Cloudflare, page and data alike', async () => {
      const page = await app.inject({ method: 'GET', url: '/telemetria', headers: viaCf(HOST, 'http') });
      expect(page.statusCode).toBe(403);
      expect(page.body).toContain('HTTPS');
      const data = await app.inject({ method: 'GET', url: '/telemetria/api/summary', headers: viaCf(HOST, 'http') });
      expect(data.statusCode).toBe(403);
      expect(data.json()).toEqual({ error: 'https_required' });
      const loginRes = await app.inject({
        method: 'POST', url: '/telemetria/api/login', headers: { ...viaCf(HOST, 'http'), 'content-type': 'application/json' },
        payload: { password: PASSWORD },
      });
      expect(loginRes.statusCode).toBe(403);
      expect(loginRes.headers['set-cookie']).toBeUndefined();
    });

    it('answers on the host itself (no Cloudflare headers) for checks', async () => {
      expect((await app.inject({ method: 'GET', url: '/telemetria' })).statusCode).toBe(200);
      // The bare front page on the host stays the download page.
      expect((await app.inject({ method: 'GET', url: '/' })).body).not.toContain('telemetria.js');
    });

    it('is not reachable as a plain static file', async () => {
      expect((await app.inject({ method: 'GET', url: '/telemetria.html', headers: viaCf() })).statusCode).toBe(404);
      expect((await app.inject({ method: 'GET', url: '/telemetria.html' })).statusCode).toBe(404);
    });

    it('fails closed without a telemetry password', async () => {
      await build(null);
      const page = await app.inject({ method: 'GET', url: '/telemetria', headers: viaCf() });
      expect(page.statusCode).toBe(404);
      expect(page.body).toContain('ki van kapcsolva');
      const loginRes = await login();
      expect(loginRes.statusCode).toBe(404);
      expect(loginRes.json()).toEqual({ error: 'admin_disabled' });
      // Even with a session cookie there is nothing to answer with.
      expect((await app.inject({ method: 'GET', url: '/telemetria/api/summary', headers: viaCf() })).statusCode).toBe(404);
      // The admin token alone does not open the page's data: no password means no page.
      expect((await app.inject({ method: 'GET', url: '/telemetria/api/summary', headers: { ...viaCf(), ...bearer() } })).statusCode).toBe(404);
    });
  });

  describe('the password login', () => {
    it('sets an HttpOnly, SameSite, scoped, Secure session cookie and nothing else', async () => {
      const res = await login();
      expect(res.statusCode).toBe(200);
      expect(res.json()).toEqual({ ok: true });
      const cookie = String(res.headers['set-cookie']);
      expect(cookie).toContain('sf_tel=');
      expect(cookie).toContain('HttpOnly');
      expect(cookie).toContain('SameSite=Strict');
      expect(cookie).toContain('Path=/telemetria');
      expect(cookie).toContain('Secure');
      // The password is never echoed back.
      expect(res.body).not.toContain(PASSWORD);
      // The token never travels in the body or a header the page would have to keep.
      expect(cookie).not.toContain(PASSWORD);
    });

    it('does not mark the cookie Secure on the host itself (plain HTTP for checks)', async () => {
      const res = await app.inject({
        method: 'POST', url: '/telemetria/api/login',
        headers: { 'content-type': 'application/json' }, payload: { password: PASSWORD },
      });
      expect(res.statusCode).toBe(200);
      expect(String(res.headers['set-cookie'])).not.toContain('Secure');
    });

    it('refuses a wrong password and counts it, then locks the client out', async () => {
      for (let i = 0; i < 10; i++) {
        const res = await login('198.51.100.7', `wrong-${i}`);
        expect(res.statusCode).toBe(401);
        expect(res.headers['set-cookie']).toBeUndefined();
      }
      const locked = await login();
      expect(locked.statusCode).toBe(429);
      expect(locked.json().error).toBe('too_many_attempts');
      // Only that client: another address still logs in.
      expect((await login('198.51.100.8')).statusCode).toBe(200);
    });

    it('never accepts the password in the URL or an empty body', async () => {
      expect((await app.inject({ method: 'GET', url: `/telemetria/api/login?password=${encodeURIComponent(PASSWORD)}`, headers: viaCf() })).statusCode).toBe(404);
      const empty = await app.inject({ method: 'POST', url: '/telemetria/api/login', headers: { ...viaCf(), 'content-type': 'application/json' }, payload: {} });
      expect(empty.statusCode).toBe(401);
    });

    it('clears the cookie on logout', async () => {
      const res = await app.inject({ method: 'POST', url: '/telemetria/api/logout', headers: viaCf() });
      expect(res.statusCode).toBe(200);
      expect(String(res.headers['set-cookie'])).toContain('Max-Age=0');
    });
  });

  describe('the data endpoint', () => {
    it('needs the login session cookie', async () => {
      const none = await app.inject({ method: 'GET', url: '/telemetria/api/summary', headers: viaCf() });
      expect(none.statusCode).toBe(401);
      expect(none.headers['cache-control']).toBe('no-store');
      expect(none.headers['x-robots-tag']).toBe('noindex, nofollow');
      // A made-up cookie is not a session.
      const forged = await app.inject({ method: 'GET', url: '/telemetria/api/summary', headers: { ...viaCf(), cookie: 'sf_tel=9999999999999.deadbeef' } });
      expect(forged.statusCode).toBe(401);
      // A password in the query string is not a credential.
      const inUrl = await app.inject({ method: 'GET', url: `/telemetria/api/summary?password=${encodeURIComponent(PASSWORD)}`, headers: viaCf() });
      expect(inUrl.statusCode).toBe(401);
      const ok = await app.inject({ method: 'GET', url: '/telemetria/api/summary', headers: { ...viaCf(), cookie: cookieOf(await login()) } });
      expect(ok.statusCode).toBe(200);
      expect(ok.headers['cache-control']).toBe('no-store');
    });

    it('still answers the operator token on the host itself (ops checks)', async () => {
      const res = await app.inject({ method: 'GET', url: '/telemetria/api/summary', headers: { ...bearer() } });
      expect(res.statusCode).toBe(200);
      // A wrong token is refused like a wrong cookie.
      expect((await app.inject({ method: 'GET', url: '/telemetria/api/summary', headers: { ...bearer('b'.repeat(48)) } })).statusCode).toBe(401);
    });

    it('locks a client out after 10 wrong credentials, whatever X-Forwarded-For says, and only that client', async () => {
      for (let i = 0; i < 10; i++) {
        const res = await app.inject({
          method: 'GET', url: '/telemetria/api/summary',
          headers: { ...viaCf(), ...bearer(`wrong-${i}`.padEnd(48, 'x')), 'x-forwarded-for': `203.0.113.${i}` },
        });
        expect(res.statusCode).toBe(401);
      }
      const locked = await app.inject({ method: 'GET', url: '/telemetria/api/summary', headers: { ...viaCf(), ...bearer() } });
      expect(locked.statusCode).toBe(429);
      expect(locked.json().error).toBe('too_many_attempts');
      const other = await app.inject({ method: 'GET', url: '/telemetria/api/summary', headers: { ...viaCf(HOST, 'https', '198.51.100.8'), ...bearer() } });
      expect(other.statusCode).toBe(200);
    });

    it('says so when the relay keeps no detection log', async () => {
      await build(PASSWORD, false);
      const res = await app.inject({ method: 'GET', url: '/telemetria/api/summary', headers: { ...viaCf(), cookie: cookieOf(await login()) } });
      expect(res.statusCode).toBe(404);
      expect(res.json()).toEqual({ error: 'detections_disabled' });
    });

    it('answers an empty log honestly', async () => {
      const res = await app.inject({ method: 'GET', url: '/telemetria/api/summary?days=1', headers: { ...viaCf(), cookie: cookieOf(await login()) } });
      const body = res.json();
      expect(body.lastUpload).toBeNull();
      expect(body.totals).toEqual({ phones: 0, frames: 0, detections: 0, masked: 0, repeats: 0 });
      expect(body.byDay).toEqual([]);
      expect(body.byClass).toEqual([]);
      expect(body.byPhoneType).toEqual([]);
    });

    it('serves aggregates and phone types, never device ids', async () => {
      const phone = newDevice();
      await register(app, phone, 'android');
      const call = client(app);
      const tiktok = 'com.zhiliaoapp.musically';
      const status = await call(phone, 'POST', '/debug/detections', {
        appVersion: '2.17.0',
        model: 'safeframe_vision_320',
        device: 'Xiaomi 25010PN30G',
        frames: { [tiktok]: 300, 'com.instagram.android': 100 },
        events: [
          { t: 1_000, app: tiktok, cls: 3, s: 0.91, a: 0.04, m: true, k: 0.6, tl: 2 },
          { t: 60_000, app: tiktok, cls: 16, s: 0.45, a: 0.03, m: false, k: 0.1, tl: 2, why: 'skin' },
          { t: 120_000, app: tiktok, cls: 16, s: 0.2 + 0.1, a: 0.002, m: false, tl: 2 },
          { t: 180_000, app: 'com.instagram.android', cls: 13, s: 0.7, a: 0.3, m: false, tl: 2, why: 'chrome' },
        ],
        perf: [{ t: 1_000, p50: 41, p90: 63, temp: 33.5, tl: 2 }],
      });
      expect(status.status).toBe(204);

      const res = await app.inject({ method: 'GET', url: '/telemetria/api/summary?days=1', headers: { ...viaCf(), cookie: cookieOf(await login()) } });
      expect(res.statusCode).toBe(200);
      expect(res.body).not.toContain(phone.id);
      const body = res.json();
      expect(body.lastUpload).toEqual(expect.any(Number));
      expect(body.totals).toMatchObject({ phones: 1, frames: 400, detections: 4, masked: 1 });
      expect(body.apps).toEqual(['com.instagram.android', tiktok]);
      expect(body.byDay).toHaveLength(1);
      expect(body.byDay[0]).toMatchObject({ frames: 400, detections: 4, masked: 1 });
      const breast = body.byClass.find((c: { cls: number }) => c.cls === 16);
      expect(breast).toMatchObject({ count: 2, masked: 0, appThreshold: 0.38, max: 0.45 });
      expect(breast.skipped.skin).toBe(1);
      expect(breast.atOrAbove['0.40']).toBe(1);
      expect(body.byWhy).toEqual({ below: 1, skin: 1, size: 0, wait: 0, shape: 0, huge: 0, aspect: 0, flat: 0, edge: 0, chrome: 1, scale: 0 });
      expect(body.byPhoneType).toEqual([
        expect.objectContaining({ device: 'Xiaomi 25010PN30G', phones: 1, latencyP50: 41, latencyP90: 63, tempMax: 33.5, lastSeen: expect.any(Number) }),
      ]);
      expect(Object.keys(body.byPhoneType[0])).not.toContain('ids');

      // The app filter narrows the numbers but not the picker.
      const filtered = (
        await app.inject({ method: 'GET', url: `/telemetria/api/summary?days=1&app=${tiktok}`, headers: { ...viaCf(), cookie: cookieOf(await login()) } })
      ).json();
      expect(filtered.app).toBe(tiktok);
      expect(filtered.totals).toMatchObject({ frames: 300, detections: 3 });
      expect(filtered.apps).toEqual(['com.instagram.android', tiktok]);
      expect(filtered.byApp.map((a: { app: string }) => a.app)).toEqual([tiktok]);
    });

    it('validates the filters', async () => {
      const cookie = cookieOf(await login());
      for (const q of ['days=0', 'days=31', 'days=x', `app=${'x'.repeat(129)}`]) {
        const res = await app.inject({ method: 'GET', url: `/telemetria/api/summary?${q}`, headers: { ...viaCf(), cookie } });
        expect(res.statusCode).toBe(400);
      }
    });
  });
});

describe('telemetry helpers', () => {
  it('counts failures per client inside the window', () => {
    const l = new FailedLoginLimiter(3, 1_000, 2);
    l.fail('a', 0);
    l.fail('a', 10);
    expect(l.blockedFor('a', 20)).toBe(0);
    l.fail('a', 30);
    expect(l.blockedFor('a', 40)).toBe(960);
    expect(l.blockedFor('a', 1_000)).toBe(0); // window over
    l.fail('b', 0);
    l.succeed('b');
    expect(l.blockedFor('b', 1)).toBe(0);
    // Bounded: a third client pushes out the oldest.
    l.fail('c', 0);
    l.fail('d', 0);
    l.fail('e', 0);
    expect(l.blockedFor('c', 1)).toBe(0);
  });

  it('reads the host and the visitor scheme', () => {
    expect(hostOf('Telemetria.CSG.technology:443')).toBe('telemetria.csg.technology');
    expect(hostOf('  telemetria.csg.technology  ')).toBe('telemetria.csg.technology');
    expect(hostOf(undefined)).toBe('');
    expect(visitorScheme({ 'cf-visitor': '{"scheme":"https"}' })).toBe('https');
    expect(visitorScheme({ 'cf-visitor': 'nonsense', 'x-forwarded-proto': 'http, https' })).toBe('http');
    expect(visitorScheme({})).toBe('');
  });

  it('signs, verifies and expires session cookies', () => {
    const s = new SessionSigner('a-password', 1_000, { salt: 'test-salt' });
    const cookie = s.issue(0);
    expect(s.verify(cookie, 500)).toBe(true);
    expect(s.verify(cookie, 1_001)).toBe(false); // expired
    // A different password does not verify another signer's cookie.
    expect(new SessionSigner('other-password', 1_000, { salt: 'test-salt' }).verify(cookie, 500)).toBe(false);
    // Tampering with the expiry invalidates the signature.
    const [exp, sig] = cookie.split('.');
    expect(s.verify(`${Number(exp) + 99999}.${sig}`, 500)).toBe(false);
    expect(s.verify('garbage', 500)).toBe(false);
    expect(s.verify(undefined, 500)).toBe(false);
  });
});

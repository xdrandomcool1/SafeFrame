import { createHash } from 'node:crypto';
import { mkdtempSync, readFileSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import type { FastifyInstance } from 'fastify';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { buildApp, VERSION } from '../src/api/http-routes.js';
import { DOWNLOADS_FILE, downloadCounterIn } from '../src/releases/public-apk-downloads.js';
import { RecordingPushSender } from '../src/notifications/push-notifications.js';
import { releasesFrom } from '../src/releases/app-update-releases.js';
import { MemoryStore } from '../src/database/in-memory-store.js';

const sha = (b: Buffer) => createHash('sha256').update(b).digest('hex');

describe('download counter', () => {
  let dir: string;
  let app: FastifyInstance | null;
  const apk = Buffer.from('PK\u0003\u0004 relay status apk');
  const universalApk = Buffer.from('PK\u0003\u0004 relay status universal apk');

  function publish() {
    writeFileSync(join(dir, 'SafeFrame-v2.9.0.apk'), apk);
    writeFileSync(join(dir, 'SafeFrame-v2.9.0-universal.apk'), universalApk);
    writeFileSync(
      join(dir, 'latest.json'),
      JSON.stringify({
        versionCode: 58,
        versionName: '2.9.0',
        file: 'SafeFrame-v2.9.0.apk',
        sha256: sha(apk),
        size: apk.length,
        universal: { file: 'SafeFrame-v2.9.0-universal.apk', sha256: sha(universalApk), size: universalApk.length },
      }),
    );
  }

  async function start(): Promise<FastifyInstance> {
    const a = await buildApp({
      store: new MemoryStore(),
      push: new RecordingPushSender(),
      releases: releasesFrom(dir),
      rateLimitPerMinute: 10_000,
    });
    app = a;
    return a;
  }

  const status = async (a: FastifyInstance) => (await a.inject({ method: 'GET', url: '/status' })).json();

  beforeEach(() => {
    dir = mkdtempSync(join(tmpdir(), 'sf-status-'));
    app = null;
    publish();
  });
  afterEach(async () => {
    if (app) await app.close();
    rmSync(dir, { recursive: true, force: true });
  });

  it('counts every APK served, by channel', async () => {
    const a = await start();
    expect((await status(a)).downloads).toMatchObject({ persistent: true, total: 0, release: 0, universal: 0, since: null });

    expect((await a.inject({ method: 'GET', url: '/app/android/universal/58' })).statusCode).toBe(200);
    expect((await a.inject({ method: 'GET', url: '/app/android/universal/58' })).statusCode).toBe(200);
    expect((await a.inject({ method: 'GET', url: '/app/android/apk/58' })).statusCode).toBe(200);

    const after = (await status(a)).downloads;
    expect(after).toMatchObject({ total: 3, release: 1, universal: 2 });
    // The measurement has a start: the first counted download, as an ISO time.
    expect(after.since).toMatch(/^\d{4}-\d{2}-\d{2}T/);
  });

  it('does not count what was not a download', async () => {
    const a = await start();
    // A version that was never published, a route that is not an APK, and a HEAD probe.
    expect((await a.inject({ method: 'GET', url: '/app/android/universal/59' })).statusCode).toBe(404);
    expect((await a.inject({ method: 'GET', url: '/app/android/apk/not-a-version' })).statusCode).toBe(404);
    expect((await a.inject({ method: 'HEAD', url: '/app/android/apk/58' })).statusCode).toBe(200);
    expect((await a.inject({ method: 'GET', url: '/app/android/download' })).statusCode).toBe(200);
    expect((await a.inject({ method: 'GET', url: '/letoltes' })).statusCode).toBe(302);
    expect((await status(a)).downloads.total).toBe(0);
  });

  it('survives a restart: the counts are on disk, written atomically', async () => {
    const first = await start();
    await first.inject({ method: 'GET', url: '/app/android/universal/58' });
    await first.inject({ method: 'GET', url: '/app/android/universal/58' });
    await first.inject({ method: 'GET', url: '/app/android/apk/58' });
    // Closing the app flushes what the timer had not written yet.
    await first.close();
    app = null;

    // Nothing half-written is left behind, and the file is exactly the documented shape.
    expect(readdirSync(dir).filter((n) => n.includes('.part-'))).toEqual([]);
    const saved = JSON.parse(readFileSync(join(dir, DOWNLOADS_FILE), 'utf8'));
    expect(saved).toMatchObject({ version: 1, total: 3, release: 1, universal: 2 });
    expect(Object.keys(saved).sort()).toEqual(['release', 'since', 'total', 'universal', 'updatedAt', 'version']);

    const second = await start();
    expect((await status(second)).downloads).toMatchObject({ persistent: true, total: 3, release: 1, universal: 2 });
    // And it keeps counting from there.
    await second.inject({ method: 'GET', url: '/app/android/apk/58' });
    expect((await status(second)).downloads).toMatchObject({ total: 4, release: 2, universal: 2 });
  });

  it('starts the count again from a corrupt file instead of failing', async () => {
    writeFileSync(join(dir, DOWNLOADS_FILE), '{"total": "lots"}');
    const a = await start();
    const res = await a.inject({ method: 'GET', url: '/status' });
    expect(res.statusCode).toBe(200);
    expect(res.json().downloads).toMatchObject({ total: 0, persistent: true });
  });

  it('counts in memory when the relay has no releases directory, and says so', async () => {
    const bare = await buildApp({ store: new MemoryStore(), push: new RecordingPushSender() });
    const res = await bare.inject({ method: 'GET', url: '/status' });
    expect(res.json().downloads).toEqual({ persistent: false, total: 0, release: 0, universal: 0, since: null });
    await bare.close();
  });

  it('records synchronously and flushes on demand', async () => {
    const counter = downloadCounterIn(dir);
    counter.record('release');
    counter.record('universal');
    counter.record('universal');
    // In memory at once, before anything touches the disk.
    expect(counter.totals()).toMatchObject({ total: 3, release: 1, universal: 2 });
    await counter.flush();
    const reloaded = downloadCounterIn(dir);
    await reloaded.flush(); // waits for the file to be read
    expect(reloaded.totals()).toMatchObject({ total: 3, release: 1, universal: 2 });
    // Closing stops the flush timer: no timer outlives the test and retries into a removed dir.
    await counter.close();
    await reloaded.close();
  });
});

describe('/status', () => {
  let dir: string;
  let app: FastifyInstance;

  beforeEach(async () => {
    dir = mkdtempSync(join(tmpdir(), 'sf-status-'));
    app = await buildApp({
      store: new MemoryStore(),
      push: new RecordingPushSender(),
      releases: releasesFrom(dir),
      rateLimitPerMinute: 10_000,
      // A token, so the leak test below has something real to look for.
      adminToken: 'test-admin-token-0123456789abcdef',
    });
  });
  afterEach(async () => {
    await app.close();
    rmSync(dir, { recursive: true, force: true });
  });

  it('has the documented shape with nothing published', async () => {
    const res = await app.inject({ method: 'GET', url: '/status' });
    expect(res.statusCode).toBe(200);
    expect(res.headers['content-type']).toContain('application/json');
    expect(res.json()).toEqual({
      ok: true,
      version: VERSION,
      uptimeSeconds: expect.any(Number),
      app: { published: false, versionCode: null, versionName: null, universal: false, canary: false, rollout: false },
      downloads: { persistent: true, total: 0, release: 0, universal: 0, since: null },
    });
  });

  it('reports what is published, and whether a universal build and a canary exist', async () => {
    const apk = Buffer.from('PK\u0003\u0004 status apk');
    writeFileSync(join(dir, 'SafeFrame-v2.9.0.apk'), apk);
    writeFileSync(join(dir, 'SafeFrame-v2.9.0-universal.apk'), apk);
    writeFileSync(
      join(dir, 'latest.json'),
      JSON.stringify({
        versionCode: 58,
        versionName: '2.9.0',
        file: 'SafeFrame-v2.9.0.apk',
        sha256: sha(apk),
        size: apk.length,
        universal: { file: 'SafeFrame-v2.9.0-universal.apk', sha256: sha(apk), size: apk.length },
        canary: { versionCode: 59, versionName: '2.9.1', file: 'SafeFrame-v2.9.1.apk', sha256: sha(apk), size: apk.length },
        rollout: { percent: 10, minVersionCode: 58 },
      }),
    );
    // The canary APK is not there, so the canary itself is not offered — the flag says so.
    const body = (await app.inject({ method: 'GET', url: '/status' })).json();
    expect(body.app).toEqual({
      published: true,
      versionCode: 58,
      versionName: '2.9.0',
      universal: true,
      canary: false,
      rollout: true,
    });
  });

  it('leaks no secret, no path and no device or family data', async () => {
    const res = await app.inject({ method: 'GET', url: '/status' });
    const body = res.json();
    // Exact keys, so a field added later has to be looked at on purpose.
    expect(Object.keys(body).sort()).toEqual(['app', 'downloads', 'ok', 'uptimeSeconds', 'version']);
    expect(Object.keys(body.app).sort()).toEqual(['canary', 'published', 'rollout', 'universal', 'versionCode', 'versionName']);
    expect(Object.keys(body.downloads).sort()).toEqual(['persistent', 'release', 'since', 'total', 'universal']);
    // The operator token, the releases directory and the manifest's file name are all absent.
    expect(res.body).not.toContain('test-admin-token');
    expect(res.body).not.toContain(dir);
    expect(res.body).not.toContain('.apk');
    expect(res.body).not.toContain('sha256');
    // Nothing about a device, a family or a push token can appear: none of it is read.
    for (const key of ['device', 'deviceId', 'family', 'familyId', 'pushToken', 'token', 'adminToken', 'databaseUrl']) {
      expect(res.body).not.toContain(key);
    }
  });

  it('is public, and separate from the liveness and readiness checks', async () => {
    expect((await app.inject({ method: 'GET', url: '/health' })).json()).toEqual({
      ok: true,
      version: VERSION,
      uptimeSeconds: expect.any(Number),
    });
    expect((await app.inject({ method: 'GET', url: '/ready' })).json()).toEqual({ ok: true });
    // Through the tunnel too: the download page is public, so is this.
    expect((await app.inject({ method: 'GET', url: '/status', headers: { 'cf-connecting-ip': '203.0.113.7' } })).statusCode).toBe(200);
  });

  it('serves the same numbers as a page, so the count reads without JavaScript', async () => {
    const res = await app.inject({ method: 'GET', url: '/allapot' });
    expect(res.statusCode).toBe(200);
    expect(res.headers['content-type']).toContain('text/html');
    expect(res.body).toContain('Letöltés indult');
    expect(res.body).toContain('nincs kint');
    expect(res.body).toContain('/static/plain.css');
    expect(res.body).toContain('/static/favicon.svg');
    // Nothing from the JSON document that should not be on a public page.
    expect(res.body).not.toContain('test-admin-token');
  });

  it('serves the privacy page and the download page', async () => {
    const privacy = await app.inject({ method: 'GET', url: '/adatvedelem' });
    expect(privacy.statusCode).toBe(200);
    expect(privacy.headers['content-type']).toContain('text/html');
    // The promises docs/PRIVACY.md makes, in the page's own words.
    expect(privacy.body).toContain('7 nap');
    expect(privacy.body).toContain('eszköz-azonosító');
    expect(privacy.body).toContain('Soha nem pixel');
    const page = await app.inject({ method: 'GET', url: '/' });
    expect(page.body).toContain('href="/adatvedelem"');
    expect(page.body).toContain('href="/letoltes"');
  });
});

describe('/letoltes', () => {
  let dir: string;
  let app: FastifyInstance;

  beforeEach(async () => {
    dir = mkdtempSync(join(tmpdir(), 'sf-status-'));
    app = await buildApp({ store: new MemoryStore(), push: new RecordingPushSender(), releases: releasesFrom(dir), rateLimitPerMinute: 10_000 });
  });
  afterEach(async () => {
    await app.close();
    rmSync(dir, { recursive: true, force: true });
  });

  it('redirects to the build the page would have offered, and 404s without a release', async () => {
    expect((await app.inject({ method: 'GET', url: '/letoltes' })).statusCode).toBe(404);
    // A browser (or the page's own button) gets a page, not a bare JSON error.
    const html = await app.inject({ method: 'GET', url: '/letoltes', headers: { accept: 'text/html,application/xhtml+xml' } });
    expect(html.statusCode).toBe(404);
    expect(html.headers['content-type']).toContain('text/html');
    expect(html.body).toContain('nincs közzétett APK');

    const apk = Buffer.from('PK\u0003\u0004 status apk');
    writeFileSync(join(dir, 'SafeFrame-v2.9.0.apk'), apk);
    writeFileSync(
      join(dir, 'latest.json'),
      JSON.stringify({ versionCode: 58, versionName: '2.9.0', file: 'SafeFrame-v2.9.0.apk', sha256: sha(apk), size: apk.length }),
    );
    const arm = await app.inject({ method: 'GET', url: '/letoltes' });
    expect(arm.statusCode).toBe(302);
    // Without a universal build the page offers the self-update APK, and so does this.
    expect(arm.headers.location).toBe('/app/android/apk/58');

    writeFileSync(join(dir, 'SafeFrame-v2.9.0-universal.apk'), apk);
    // A new mtime, or the release cache would keep the manifest it already read.
    await new Promise((r) => setTimeout(r, 10));
    writeFileSync(
      join(dir, 'latest.json'),
      JSON.stringify({
        versionCode: 58,
        versionName: '2.9.0',
        file: 'SafeFrame-v2.9.0.apk',
        sha256: sha(apk),
        size: apk.length,
        universal: { file: 'SafeFrame-v2.9.0-universal.apk', sha256: sha(apk), size: apk.length },
      }),
    );
    const all = await app.inject({ method: 'GET', url: '/letoltes' });
    expect(all.statusCode).toBe(302);
    expect(all.headers.location).toBe('/app/android/universal/58');
  });
});

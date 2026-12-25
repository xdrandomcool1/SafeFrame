import { createHash } from 'node:crypto';
import { spawnSync } from 'node:child_process';
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import type { FastifyInstance } from 'fastify';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { buildApp, etagOfVersion, LIMITS, matchesEtag, VERSION } from '../src/api/http-routes.js';
import { loadConfig } from '../src/server-config.js';
import { RecordingPushSender } from '../src/notifications/push-notifications.js';
import { releasesFrom } from '../src/releases/app-update-releases.js';
import { remoteConfigFrom } from '../src/releases/remote-config.js';
import { MemoryStore } from '../src/database/in-memory-store.js';
import { detectionLogIn } from '../src/telemetry/detection-log-storage.js';
import { client, newDevice, register, signedHeaders } from './test-helpers.js';

const DAY = 24 * 3600_000;
/** 1.19.2: the host-only ops endpoints need this Bearer token (SF_OPERATOR_TOKEN on a relay). */
const OPERATOR_TOKEN = 'o'.repeat(48);
const operator = { authorization: `Bearer ${OPERATOR_TOKEN}` };

describe('relay 1.8.0', () => {
  let dir: string;
  let app: FastifyInstance;
  let store: MemoryStore;
  const apk = Buffer.from('PK\u0003\u0004 relay 1.8.0 apk');
  const sha256 = createHash('sha256').update(apk).digest('hex');
  const manifest = { versionCode: 60, versionName: '2.8.0', file: 'SafeFrame-v2.8.0.apk', sha256, size: apk.length };

  function publish(extra: Record<string, unknown> = {}) {
    writeFileSync(join(dir, 'SafeFrame-v2.8.0.apk'), apk);
    writeFileSync(join(dir, 'latest.json'), JSON.stringify({ ...manifest, ...extra }));
  }

  beforeEach(async () => {
    dir = mkdtempSync(join(tmpdir(), 'sf-180-'));
    store = new MemoryStore();
    app = await buildApp({
      store,
      push: new RecordingPushSender(),
      releases: releasesFrom(dir),
      remoteConfig: remoteConfigFrom(dir),
      detections: detectionLogIn(dir),
      rateLimitPerMinute: 10_000,
      detectionsRatePerMinute: 12,
      operatorToken: OPERATOR_TOKEN,
    });
  });
  afterEach(async () => {
    await app.close();
    rmSync(dir, { recursive: true, force: true });
  });

  describe('conditional GET (idea 131)', () => {
    it('serves /latest with a weak ETag and revalidation headers', async () => {
      publish();
      const first = await app.inject({ method: 'GET', url: '/app/android/latest' });
      expect(first.statusCode).toBe(200);
      const tag = first.headers.etag as string;
      expect(tag).toMatch(/^W\/"[A-Za-z0-9_-]{22}"$/);
      // Revalidate every time, and never let a shared cache cross phones.
      expect(first.headers['cache-control']).toBe('private, no-cache');

      const again = await app.inject({ method: 'GET', url: '/app/android/latest', headers: { 'if-none-match': tag } });
      expect(again.statusCode).toBe(304);
      // No body, same headers: a 304 that dropped the ETag would make the phone refetch.
      expect(again.body).toBe('');
      expect(again.headers.etag).toBe(tag);
      expect(again.headers['cache-control']).toBe('private, no-cache');
      expect(again.headers['x-request-id']).toBeTruthy();
    });

    it('changes the ETag when the manifest changes, not when the answer does not', async () => {
      publish();
      const first = await app.inject({ method: 'GET', url: '/app/android/latest' });
      const tag = first.headers.etag as string;
      // Same content, a new mtime: the file version moved, so the tag moves too.
      await new Promise((r) => setTimeout(r, 10));
      publish();
      const second = await app.inject({ method: 'GET', url: '/app/android/latest', headers: { 'if-none-match': tag } });
      expect(second.statusCode).toBe(200);
      expect(second.headers.etag).not.toBe(tag);
    });

    it('gives a canary device a different tag from the stable one', async () => {
      const d = newDevice();
      await register(app, d, 'android');
      publish({ canary: { ...manifest, versionCode: 61, versionName: '2.8.1', devices: [d.id] } });
      const stable = await app.inject({ method: 'GET', url: '/app/android/latest' });
      const canary = await app.inject({ method: 'GET', url: '/app/android/latest', headers: signedHeaders(d, 'GET', '/app/android/latest', '') });
      expect(stable.json().versionCode).toBe(60);
      expect(canary.json().versionCode).toBe(61);
      // One file, two answers: the tag must follow the answer or a phone could be told "unchanged".
      expect(canary.headers.etag).not.toBe(stable.headers.etag);
    });

    it('serves /config with the same treatment', async () => {
      writeFileSync(join(dir, 'config.json'), JSON.stringify({ minSkin: 0.2 }));
      const first = await app.inject({ method: 'GET', url: '/app/android/config' });
      const tag = first.headers.etag as string;
      expect(first.headers['cache-control']).toBe('no-cache');
      const again = await app.inject({ method: 'GET', url: '/app/android/config', headers: { 'if-none-match': tag } });
      expect(again.statusCode).toBe(304);
      expect(again.body).toBe('');
      expect(again.headers.etag).toBe(tag);
    });

    it('accepts an If-None-Match list and *, and compares weakly', () => {
      const tag = etagOfVersion('1-2');
      expect(matchesEtag(`W/"other", ${tag}`, tag)).toBe(true);
      expect(matchesEtag('*', tag)).toBe(true);
      expect(matchesEtag('W/"other"', tag)).toBe(false);
      expect(matchesEtag(undefined, tag)).toBe(false);
      // Weak comparison: a client may echo the tag without the W/ prefix.
      expect(matchesEtag(tag.replace(/^W\//, ''), tag)).toBe(true);
      // The variant keeps the two answers about one file apart.
      expect(etagOfVersion('1-2', 60)).not.toBe(etagOfVersion('1-2', 61));
    });
  });

  describe('/health/deep (idea 135)', () => {
    it('leaves /health exactly as it was', async () => {
      const res = await app.inject({ method: 'GET', url: '/health' });
      expect(res.json()).toEqual({ ok: true, version: VERSION, uptimeSeconds: expect.any(Number) });
    });

    it('answers 200 with every check when the relay is healthy', async () => {
      const res = await app.inject({ method: 'GET', url: '/health/deep', headers: operator });
      expect(res.statusCode).toBe(200);
      expect(res.json()).toMatchObject({ ok: true, version: VERSION, checks: { store: true, releases: true, detections: true } });
      expect(res.json().releasesFreeBytes).toBeGreaterThan(0);
    });

    it('answers 503 when the database is down', async () => {
      store.ping = async () => {
        throw new Error('down');
      };
      const res = await app.inject({ method: 'GET', url: '/health/deep', headers: operator });
      expect(res.statusCode).toBe(503);
      expect(res.json()).toMatchObject({ ok: false, checks: { store: false }, store: 'unreachable' });
      // /health is a liveness check: it still answers 200 while the store is gone.
      expect((await app.inject({ method: 'GET', url: '/health' })).statusCode).toBe(200);
    });

    it('answers 503 when the detections directory cannot be written', async () => {
      const log = detectionLogIn(dir);
      // A file where the directory should be: mkdir fails, the probe cannot be written.
      const blocker = join(dir, 'not-a-dir');
      writeFileSync(blocker, 'x');
      const broken = await buildApp({
        store: new MemoryStore(),
        push: new RecordingPushSender(),
        detections: { ...log, dir: blocker },
        rateLimitPerMinute: 10_000,
        operatorToken: OPERATOR_TOKEN,
      });
      const res = await broken.inject({ method: 'GET', url: '/health/deep', headers: operator });
      expect(res.statusCode).toBe(503);
      expect(res.json()).toMatchObject({ ok: false, checks: { detections: false }, detections: 'not_writable' });
      await broken.close();
    });

    it('treats an unconfigured releases/detections dir as fine, not as a fault', async () => {
      const bare = await buildApp({ store: new MemoryStore(), push: new RecordingPushSender(), operatorToken: OPERATOR_TOKEN });
      const res = await bare.inject({ method: 'GET', url: '/health/deep', headers: operator });
      expect(res.statusCode).toBe(200);
      expect(res.json()).toMatchObject({ checks: { store: true, releases: true, detections: true } });
      await bare.close();
    });

    it('answers on the host only, like /metrics — a token does not open the tunnel either', async () => {
      const res = await app.inject({ method: 'GET', url: '/health/deep', headers: { ...operator, 'cf-connecting-ip': '203.0.113.7' } });
      expect(res.statusCode).toBe(404);
    });
  });

  describe('detection upload rate limit (idea 139)', () => {
    const batch = {
      appVersion: '2.8.0',
      model: 'nudenet_320n_int8',
      frames: { 'com.example': 5 },
      events: [],
    };

    it('has its own budget and does not spend the global one', async () => {
      const d = newDevice();
      await register(app, d, 'android');
      const call = client(app);
      const statuses: number[] = [];
      for (let i = 0; i < LIMITS.detectionsPerMinute + 1; i++) statuses.push((await call(d, 'POST', '/debug/detections', batch)).status);
      expect(statuses.slice(0, LIMITS.detectionsPerMinute).every((s) => s === 204)).toBe(true);
      expect(statuses.at(-1)).toBe(429);

      // The rest of the API still works for this phone: its global budget was untouched.
      expect((await call(d, 'PUT', `/devices/${d.id}/push-token`, { pushToken: 'tok' })).status).toBe(204);
      expect((await call(d, 'POST', '/pairing')).status).toBe(201);
    });

    it('takes the limit from the environment value', async () => {
      const tight = await buildApp({
        store: new MemoryStore(),
        push: new RecordingPushSender(),
        detections: detectionLogIn(dir),
        rateLimitPerMinute: 10_000,
        detectionsRatePerMinute: 2,
      });
      const d = newDevice();
      await register(tight, d, 'android');
      const call = client(tight);
      expect((await call(d, 'POST', '/debug/detections', batch)).status).toBe(204);
      expect((await call(d, 'POST', '/debug/detections', batch)).status).toBe(204);
      expect((await call(d, 'POST', '/debug/detections', batch)).status).toBe(429);
      await tight.close();
    });
  });

  describe('summary endpoint (idea 134)', () => {
    const now = Date.now();
    async function seed() {
      const d = newDevice();
      await register(app, d, 'android');
      await client(app)(d, 'POST', '/debug/detections', {
        appVersion: '2.8.0',
        model: 'nudenet_320n_int8',
        device: 'Xiaomi 25010PN30G',
        frames: { 'com.example': 30 },
        events: [
          { t: now, app: 'com.example', cls: 16, s: 0.7, a: 0.02, m: true, k: 0.5, tl: 2 },
          { t: now + 1000, app: 'com.example', cls: 16, s: 0.5, a: 0.002, m: false, k: 0.6, tl: 2, why: 'size' },
        ],
        perf: [{ t: now, p50: 40, p90: 70, temp: 33, tl: 1 }],
      });
    }

    it('returns the compact documented shape for format=json', async () => {
      await seed();
      const res = await app.inject({ method: 'GET', url: '/debug/detections/summary?days=1&format=json', headers: operator });
      expect(res.statusCode).toBe(200);
      expect(res.headers['content-type']).toContain('application/json');
      const body = res.json();
      expect(Object.keys(body).sort()).toEqual(['app', 'byClass', 'byDay', 'byWhy', 'days', 'devices', 'frames', 'heatRatio']);
      expect(body).toMatchObject({ days: 1, app: null, devices: 1, frames: 30, heatRatio: 1 });
      expect(body.byClass).toEqual([
        { cls: 16, name: 'FEMALE_BREAST_COVERED', count: 2, masked: 1, medianScore: 0.7, medianArea: 0.02, medianSkin: 0.6 },
      ]);
      expect(body.byWhy).toEqual({ below: 0, size: 1, skin: 0, wait: 0, shape: 0, huge: 0, aspect: 0, flat: 0, edge: 0, chrome: 0, scale: 0 });
      expect(body.byDay).toHaveLength(1);
      expect(body.byDay[0]).toMatchObject({ analysed: 30, covered: 1 });
    });

    it('keeps the bare request the 1.7.0 full dump', async () => {
      await seed();
      const bare = await app.inject({ method: 'GET', url: '/debug/detections/summary?days=1', headers: operator });
      expect(bare.json()).toMatchObject({ days: 1, devices: 1, frames: 30, detections: 2, repeats: 0 });
      expect(bare.json().classes[0].histogram).toBeDefined();
      // `full` is the same answer, spelled out.
      const full = await app.inject({ method: 'GET', url: '/debug/detections/summary?days=1&format=full', headers: operator });
      expect(full.body).toBe(bare.body);
    });

    it('still serves text and csv, and stays off the tunnel', async () => {
      await seed();
      const text = await app.inject({ method: 'GET', url: '/debug/detections/summary?days=1&format=text', headers: operator });
      expect(text.headers['content-type']).toContain('text/plain');
      expect(text.body).toContain('FEMALE_BREAST_COVERED');
      const csv = await app.inject({ method: 'GET', url: '/debug/detections/summary?days=1&format=csv', headers: operator });
      expect(csv.headers['content-type']).toContain('text/csv');
      const viaTunnel = await app.inject({ method: 'GET', url: '/debug/detections/summary?format=json', headers: { ...operator, 'cf-connecting-ip': '203.0.113.7' } });
      expect(viaTunnel.statusCode).toBe(404);
    });

    it('reads a gzipped day after rotation', async () => {
      await seed();
      const old = Date.now() - 5 * DAY;
      // Move the batch into a 5-day-old file, as if it had been uploaded then.
      const d = newDevice();
      await register(app, d, 'android');
      const log = detectionLogIn(dir);
      await log.append(d.id, { appVersion: '2.8.0', model: 'm', frames: { 'com.example': 11 }, events: [] }, old);
      await log.maintain(Date.now());

      const res = await app.inject({ method: 'GET', url: '/debug/detections/summary?days=7&format=json', headers: operator });
      // 30 frames today + 11 from the gzipped day.
      expect(res.json().frames).toBe(41);
    });
  });
});

describe('config (relay 1.8.0)', () => {
  it('defaults the new values and takes them from the environment', () => {
    const defaults = loadConfig({} as NodeJS.ProcessEnv);
    expect(defaults.detectionsRatePerMinute).toBe(12);
    expect(defaults.detectionsRetentionDays).toBe(30);

    const set = loadConfig({
      SAFEFRAME_DETECTIONS_RATE_PER_MINUTE: '6',
      SAFEFRAME_DETECTIONS_RETENTION_DAYS: '14',
    } as NodeJS.ProcessEnv);
    expect(set.detectionsRatePerMinute).toBe(6);
    expect(set.detectionsRetentionDays).toBe(14);
  });

  it('refuses a retention shorter than the 2 days the summary needs, or a silly rate', () => {
    expect(() => loadConfig({ SAFEFRAME_DETECTIONS_RETENTION_DAYS: '1' } as NodeJS.ProcessEnv)).toThrow();
    expect(() => loadConfig({ SAFEFRAME_DETECTIONS_RATE_PER_MINUTE: '0' } as NodeJS.ProcessEnv)).toThrow();
  });
});

describe('scripts/verify-deploy.sh', () => {
  const script = new URL('../scripts/verify-deploy.sh', import.meta.url).pathname.replace(/^\/([A-Za-z]:)/, '$1');
  const hasBash = (() => {
    try {
      spawnSync('bash', ['-c', 'true']);
      return true;
    } catch {
      return false;
    }
  })();

  it.skipIf(!hasBash)('is valid bash and documents itself', () => {
    // `bash -n` catches a syntax error before an operator runs it on the server.
    expect(spawnSync('bash', ['-n', script]).status).toBe(0);
    const help = spawnSync('bash', [script, '--help'], { encoding: 'utf8' });
    expect(help.status).toBe(0);
    expect(help.stdout).toContain('--expect-version');
    // No argument is a usage error (2), not a failed check (1).
    expect(spawnSync('bash', [script], { encoding: 'utf8' }).status).toBe(2);
    expect(spawnSync('bash', [script, '--nope', 'http://x'], { encoding: 'utf8' }).status).toBe(2);
  });
});

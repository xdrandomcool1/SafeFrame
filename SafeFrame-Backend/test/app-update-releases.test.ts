import { createHash } from 'node:crypto';
import { mkdtempSync, rmSync, utimesSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import type { FastifyInstance } from 'fastify';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { buildApp } from '../src/api/http-routes.js';
import { RecordingPushSender } from '../src/notifications/push-notifications.js';
import { releasesFrom, rolloutBucket } from '../src/releases/app-update-releases.js';
import { remoteConfigFrom } from '../src/releases/remote-config.js';
import { MemoryStore } from '../src/database/in-memory-store.js';
import { client, newDevice, register, signedHeaders } from './test-helpers.js';

describe('Android self-update', () => {
  let dir: string;
  let app: FastifyInstance;
  const apk = Buffer.from('PK\u0003\u0004 fake apk bytes');
  const sha256 = createHash('sha256').update(apk).digest('hex');

  function publish(manifest: Record<string, unknown>, bytes: Buffer | null = apk) {
    if (bytes) writeFileSync(join(dir, 'SafeFrame-v2.2.0.apk'), bytes);
    const latest = join(dir, 'latest.json');
    writeFileSync(latest, JSON.stringify(manifest));
    // The relay tells manifests apart by time and size; two writes can share one file system tick.
    published += 1;
    utimesSync(latest, published, published);
  }
  let published = 1_000_000;
  const good = { versionCode: 48, versionName: '2.2.0', file: 'SafeFrame-v2.2.0.apk', sha256, size: apk.length };

  beforeEach(async () => {
    dir = mkdtempSync(join(tmpdir(), 'sf-releases-'));
    app = await buildApp({
      store: new MemoryStore(),
      push: new RecordingPushSender(),
      releases: releasesFrom(dir),
      remoteConfig: remoteConfigFrom(dir),
      rateLimitPerMinute: 10_000,
      // The rollout tests register up to 80 synthetic devices from one address per test.
      deviceRegistrationsPerMinute: 10_000,
    });
  });
  afterEach(async () => {
    await app.close();
    rmSync(dir, { recursive: true, force: true });
  });

  it('answers no_release until something is published', async () => {
    const res = await app.inject({ method: 'GET', url: '/app/android/latest' });
    expect(res.statusCode).toBe(404);
    expect(res.json()).toEqual({ error: 'no_release' });
  });

  it('serves the manifest and the APK by version', async () => {
    publish({ ...good, notes: 'Frissítés' });
    const latest = await app.inject({ method: 'GET', url: '/app/android/latest' });
    expect(latest.statusCode).toBe(200);
    expect(latest.json()).toEqual({ versionCode: 48, versionName: '2.2.0', sha256, size: apk.length, notes: 'Frissítés', path: '/app/android/apk/48' });

    const file = await app.inject({ method: 'GET', url: '/app/android/apk/48' });
    expect(file.statusCode).toBe(200);
    expect(file.headers['content-type']).toBe('application/vnd.android.package-archive');
    expect(file.rawPayload.equals(apk)).toBe(true);

    expect((await app.inject({ method: 'GET', url: '/app/android/apk/47' })).statusCode).toBe(404);
  });

  it('does not offer a release whose APK is missing or incomplete', async () => {
    publish(good, null);
    expect((await app.inject({ method: 'GET', url: '/app/android/latest' })).statusCode).toBe(404);
    publish({ ...good, size: apk.length + 1 });
    expect((await app.inject({ method: 'GET', url: '/app/android/latest' })).statusCode).toBe(404);
  });

  it('rejects a manifest that points outside the directory', async () => {
    publish({ ...good, file: '../SafeFrame-v2.2.0.apk' });
    expect((await app.inject({ method: 'GET', url: '/app/android/latest' })).statusCode).toBe(404);
  });

  it('is off without a releases directory', async () => {
    const bare = await buildApp({ store: new MemoryStore(), push: new RecordingPushSender() });
    expect((await bare.inject({ method: 'GET', url: '/app/android/latest' })).statusCode).toBe(404);
    await bare.close();
  });

  describe('canary rollout', () => {
    const canaryApk = Buffer.from('PK\u0003\u0004 canary apk bytes');
    const canarySha = createHash('sha256').update(canaryApk).digest('hex');
    const canaryBlock = (devices: string[], versionCode = 53) => ({
      versionCode,
      versionName: '2.5.0',
      file: 'SafeFrame-v2.5.0.apk',
      sha256: canarySha,
      size: canaryApk.length,
      devices,
    });
    function publishCanary(devices: string[], versionCode = 53) {
      writeFileSync(join(dir, 'SafeFrame-v2.5.0.apk'), canaryApk);
      publish({ ...good, canary: canaryBlock(devices, versionCode) });
    }
    const latestFor = async (d: ReturnType<typeof newDevice>) => (await client(app)(d, 'GET', '/app/android/latest')).json;

    it('gives a canary device the canary version', async () => {
      const d = newDevice();
      await register(app, d, 'android');
      publishCanary([d.id]);
      expect(await latestFor(d)).toMatchObject({ versionCode: 53, versionName: '2.5.0', sha256: canarySha, path: '/app/android/apk/53' });
      const file = await app.inject({ method: 'GET', url: '/app/android/apk/53' });
      expect(file.statusCode).toBe(200);
      expect(file.rawPayload.equals(canaryApk)).toBe(true);
    });

    it('gives every other device the stable version', async () => {
      const listed = newDevice();
      const other = newDevice();
      await register(app, listed, 'android');
      await register(app, other, 'android');
      publishCanary([listed.id]);
      expect(await latestFor(other)).toMatchObject({ versionCode: 48, versionName: '2.2.0', sha256 });
      // Both APKs stay downloadable.
      expect((await app.inject({ method: 'GET', url: '/app/android/apk/48' })).statusCode).toBe(200);
      expect((await app.inject({ method: 'GET', url: '/app/android/apk/53' })).statusCode).toBe(200);
      expect((await app.inject({ method: 'GET', url: '/app/android/apk/54' })).statusCode).toBe(404);
      expect((await app.inject({ method: 'GET', url: '/app/android/apk/53abc' })).statusCode).toBe(404);
    });

    it('gives unsigned and badly signed requests the stable version', async () => {
      const d = newDevice();
      await register(app, d, 'android');
      publishCanary([d.id]);
      const unsigned = await app.inject({ method: 'GET', url: '/app/android/latest' });
      expect(unsigned.json()).toMatchObject({ versionCode: 48 });
      // Signed for another URL: the signature does not verify, so it counts as unsigned.
      const forged = await app.inject({ method: 'GET', url: '/app/android/latest', headers: signedHeaders(d, 'GET', '/other', '') });
      expect(forged.statusCode).toBe(200);
      expect(forged.json()).toMatchObject({ versionCode: 48 });
      // An unregistered device on the list gets stable too.
      const stranger = newDevice();
      publishCanary([d.id, stranger.id]);
      expect(await latestFor(stranger)).toMatchObject({ versionCode: 48 });
    });

    it('asks a phone with a wrong clock to re-sign', async () => {
      const d = newDevice();
      await register(app, d, 'android');
      publishCanary([d.id]);
      const res = await app.inject({
        method: 'GET',
        url: '/app/android/latest',
        headers: signedHeaders(d, 'GET', '/app/android/latest', '', Date.now() - 3600_000),
      });
      expect(res.statusCode).toBe(401);
      expect(res.json()).toMatchObject({ error: 'stale' });
    });

    it('ends the canary once stable catches up, and survives a missing canary APK', async () => {
      const d = newDevice();
      await register(app, d, 'android');
      publishCanary([d.id], 48);
      expect(await latestFor(d)).toMatchObject({ versionCode: 48, sha256 });
      // Canary APK not copied yet: stable for everyone, canary appears once the file is there.
      rmSync(join(dir, 'SafeFrame-v2.5.0.apk'));
      publish({ ...good, canary: canaryBlock([d.id]) });
      expect(await latestFor(d)).toMatchObject({ versionCode: 48 });
      writeFileSync(join(dir, 'SafeFrame-v2.5.0.apk'), canaryApk);
      expect(await latestFor(d)).toMatchObject({ versionCode: 53 });
    });

    it('rejects a canary block with an invalid device id', async () => {
      writeFileSync(join(dir, 'SafeFrame-v2.5.0.apk'), canaryApk);
      publish({ ...good, canary: canaryBlock(['../../etc']) });
      expect((await app.inject({ method: 'GET', url: '/app/android/latest' })).statusCode).toBe(404);
    });

    describe('percentage rollout (relay 1.8.0)', () => {
      function publishRollout(rollout: Record<string, unknown> | undefined, devices: string[] = []) {
        writeFileSync(join(dir, 'SafeFrame-v2.5.0.apk'), canaryApk);
        publish({ ...good, canary: canaryBlock(devices), ...(rollout ? { rollout } : {}) });
      }
      /** Registers [n] devices and asks each for /latest with a signed request. */
      async function signedVersions(n: number) {
        const versions: number[] = [];
        for (let i = 0; i < n; i++) {
          const d = newDevice();
          await register(app, d, 'android');
          versions.push((await client(app)(d, 'GET', '/app/android/latest')).json.versionCode);
        }
        return versions;
      }

      it('sends about the requested share of paired devices to the canary', async () => {
        // 1000 synthetic ids through the same bucket function the route uses: the distribution the
        // operator relies on, without registering 1000 keys.
        const buckets = Array.from({ length: 1000 }, (_, i) => rolloutBucket(`synthetic-${i}`.padEnd(22, 'x')));
        const share = buckets.filter((b) => b < 10).length / buckets.length;
        // ±3 percentage points: a deterministic hash still has to be roughly uniform.
        expect(share).toBeGreaterThan(0.07);
        expect(share).toBeLessThan(0.13);
      });

      it('routes a signed request by its own bucket, end to end', async () => {
        publishRollout({ percent: 10 });
        // Register until there is a device on each side of the cut, so the test is not a coin flip.
        let inside: ReturnType<typeof newDevice> | null = null;
        let outside: ReturnType<typeof newDevice> | null = null;
        for (let i = 0; i < 400 && (!inside || !outside); i++) {
          const d = newDevice();
          if (rolloutBucket(d.id) < 10) inside ??= d;
          else outside ??= d;
        }
        expect(inside, 'no device in the first 10 % of 400 tries').not.toBeNull();
        expect(outside, 'no device outside the first 10 % of 400 tries').not.toBeNull();
        for (const d of [inside!, outside!]) await register(app, d, 'android');
        expect(await latestFor(inside!)).toMatchObject({ versionCode: 53 });
        expect(await latestFor(outside!)).toMatchObject({ versionCode: 48 });
      });

      it('gives 0 % nobody and 100 % every paired device', async () => {
        publishRollout({ percent: 0 });
        expect((await signedVersions(40)).every((v) => v === 48)).toBe(true);
        publishRollout({ percent: 100 });
        // A fresh manifest, so the mtime cache is not in the way (the write above changed it).
        expect((await signedVersions(40)).every((v) => v === 53)).toBe(true);
      });

      it('never gives a canary to an unsigned request, whatever the percentage', async () => {
        publishRollout({ percent: 100 });
        const res = await app.inject({ method: 'GET', url: '/app/android/latest' });
        expect(res.json()).toMatchObject({ versionCode: 48, versionName: '2.2.0' });
      });

      it('keeps the device list ahead of the percentage', async () => {
        const listed = newDevice();
        await register(app, listed, 'android');
        publishRollout({ percent: 0 }, [listed.id]);
        expect(await latestFor(listed)).toMatchObject({ versionCode: 53 });
      });

      it('stays dormant until the canary reaches minVersionCode', async () => {
        publishRollout({ percent: 100, minVersionCode: 54 });
        expect((await signedVersions(20)).every((v) => v === 48)).toBe(true);
        publishRollout({ percent: 100, minVersionCode: 53 });
        expect((await signedVersions(20)).every((v) => v === 53)).toBe(true);
      });

      it('rejects a rollout outside 0..100 or with an unknown field', async () => {
        for (const bad of [{ percent: 101 }, { percent: -1 }, { percent: '10' }, { percent: 10, extra: true }]) {
          publishRollout(bad);
          expect((await app.inject({ method: 'GET', url: '/app/android/latest' })).statusCode, JSON.stringify(bad)).toBe(404);
        }
      });

      it('derives a stable bucket per device, spread over 0..99', () => {
        const buckets = new Set<number>();
        for (let i = 0; i < 500; i++) {
          const bucket = rolloutBucket(`device-${i}`.padEnd(22, 'x'));
          expect(bucket).toBeGreaterThanOrEqual(0);
          expect(bucket).toBeLessThan(100);
          expect(rolloutBucket(`device-${i}`.padEnd(22, 'x'))).toBe(bucket); // deterministic
          buckets.add(bucket);
        }
        expect(buckets.size).toBeGreaterThan(80);
      });
    });
  });

  describe('remote config', () => {
    it('answers no_config until config.json exists', async () => {
      const res = await app.inject({ method: 'GET', url: '/app/android/config' });
      expect(res.statusCode).toBe(404);
      expect(res.json()).toEqual({ error: 'no_config' });
    });

    it('serves config.json', async () => {
      const cfg = { smallBoxBoost: 0.2, smallBoxArea: 0.01, tinyBoxArea: 0.003, tinyBoxMinScore: 0.8, minSkin: 0.2, minSkinTorso: 0.3, tiles: 2 };
      writeFileSync(join(dir, 'config.json'), JSON.stringify(cfg));
      const res = await app.inject({ method: 'GET', url: '/app/android/config' });
      expect(res.statusCode).toBe(200);
      expect(res.json()).toEqual(cfg);
    });

    it('serves the 2.6.0 fields: confirm margin and per-app class boosts', async () => {
      const cfg = { confirmMargin: 0.15, apps: { 'com.zhiliaoapp.musically': { '16': 0.25, '17': 0.1 } } };
      writeFileSync(join(dir, 'config.json'), JSON.stringify(cfg));
      const res = await app.inject({ method: 'GET', url: '/app/android/config' });
      expect(res.statusCode).toBe(200);
      expect(res.json()).toEqual(cfg);
      rmSync(join(dir, 'config.json'));
    });

    it('serves the 2.18.3 fields: plate hold time and ring tolerance', async () => {
      const cfg = { holdMaxMs: 0, ringTolerance: 12 };
      writeFileSync(join(dir, 'config.json'), JSON.stringify(cfg));
      const res = await app.inject({ method: 'GET', url: '/app/android/config' });
      expect(res.statusCode).toBe(200);
      expect(res.json()).toEqual(cfg);
      rmSync(join(dir, 'config.json'));
    });

    it('serves the 3.1.0 kill switches: skin rule and confirmation window', async () => {
      const cfg = { skinRule: 1, confirmWindow: 1 };
      writeFileSync(join(dir, 'config.json'), JSON.stringify(cfg));
      const res = await app.inject({ method: 'GET', url: '/app/android/config' });
      expect(res.statusCode).toBe(200);
      expect(res.json()).toEqual(cfg);
      rmSync(join(dir, 'config.json'));
    });

    it('serves the 3.5.0 scheduler switch both ways (relay 1.18.0)', async () => {
      for (const cfg of [{ scheduler: 0 }, { scheduler: 1, tiles: 2 }]) {
        writeFileSync(join(dir, 'config.json'), JSON.stringify(cfg));
        const res = await app.inject({ method: 'GET', url: '/app/android/config' });
        expect(res.statusCode, JSON.stringify(cfg)).toBe(200);
        expect(res.json()).toEqual(cfg);
        rmSync(join(dir, 'config.json'));
      }
    });

    it('serves the 3.6.2 motion switch both ways (relay 1.19.0)', async () => {
      for (const cfg of [{ motion: 0 }, { motion: 1, scheduler: 1 }, { scaleCheck: 0, skinFirst: 0 }, { scaleCheck: 1 }]) {
        writeFileSync(join(dir, 'config.json'), JSON.stringify(cfg));
        const res = await app.inject({ method: 'GET', url: '/app/android/config' });
        expect(res.statusCode, JSON.stringify(cfg)).toBe(200);
        expect(res.json()).toEqual(cfg);
        rmSync(join(dir, 'config.json'));
      }
    });

    it('refuses values outside the limits or unknown fields', async () => {
      for (const bad of [
        { minSkin: 0.9 }, { tiles: 3 }, { smallBoxBoost: -0.1 }, { classThreshold: 0.9 },
        { confirmMargin: 0.5 }, { apps: { 'com.x': { '16': 0.5 } } }, { apps: { 'com.x': { '18': 0.1 } } },
        { apps: { 'com.x': { '16': -0.1 } } },
        { holdMaxMs: 200_000 }, { holdMaxMs: -1 }, { holdMaxMs: 1.5 }, { ringTolerance: 1 }, { ringTolerance: 40 },
        { skinRule: 0 }, { skinRule: 3 }, { confirmWindow: 0 }, { confirmWindow: 3 }, { confirmWindow: 1.5 },
        { scheduler: 2 }, { scheduler: -1 }, { scheduler: 0.5 }, { scheduler: '0' }, { scheduler: true },
        { motion: 2 }, { motion: -1 }, { motion: 0.5 }, { motion: '0' }, { motion: false },
        { scaleCheck: 2 }, { scaleCheck: true }, { skinFirst: -1 }, { skinFirst: '1' },
      ]) {
        writeFileSync(join(dir, 'config.json'), JSON.stringify(bad));
        // a new mtime for every write
        const res = await app.inject({ method: 'GET', url: '/app/android/config' });
        expect(res.statusCode, JSON.stringify(bad)).toBe(404);
        rmSync(join(dir, 'config.json'));
      }
    });
  });
});

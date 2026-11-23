import { createHash } from 'node:crypto';
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import type { FastifyInstance } from 'fastify';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { buildApp } from '../src/app.js';
import { RecordingPushSender } from '../src/push.js';
import { releasesFrom } from '../src/releases.js';
import { MemoryStore } from '../src/store/memory.js';

describe('Android self-update', () => {
  let dir: string;
  let app: FastifyInstance;
  const apk = Buffer.from('PK\u0003\u0004 fake apk bytes');
  const sha256 = createHash('sha256').update(apk).digest('hex');

  function publish(manifest: Record<string, unknown>, bytes: Buffer | null = apk) {
    if (bytes) writeFileSync(join(dir, 'SafeFrame-v2.2.0.apk'), bytes);
    writeFileSync(join(dir, 'latest.json'), JSON.stringify(manifest));
  }
  const good = { versionCode: 48, versionName: '2.2.0', file: 'SafeFrame-v2.2.0.apk', sha256, size: apk.length };

  beforeEach(async () => {
    dir = mkdtempSync(join(tmpdir(), 'sf-releases-'));
    app = await buildApp({ store: new MemoryStore(), push: new RecordingPushSender(), releases: releasesFrom(dir), rateLimitPerMinute: 10_000 });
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
});

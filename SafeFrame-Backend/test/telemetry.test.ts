import { mkdtempSync, readdirSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import type { FastifyInstance } from 'fastify';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { buildApp } from '../src/app.js';
import { RecordingPushSender } from '../src/push.js';
import { MemoryStore } from '../src/store/memory.js';
import { detectionLogIn } from '../src/telemetry.js';
import { client, newDevice, register } from './helpers.js';

describe('detection log', () => {
  let dir: string;
  let app: FastifyInstance;
  const batch = {
    appVersion: '2.3.0',
    model: 'nudenet_320n_int8',
    frames: { 'com.zhiliaoapp.musically': 120 },
    events: [
      { t: 1, app: 'com.zhiliaoapp.musically', cls: 16, s: 0.41, a: 0.05, m: false },
      { t: 2, app: 'com.zhiliaoapp.musically', cls: 16, s: 0.88, a: 0.06, m: false },
      { t: 3, app: 'com.zhiliaoapp.musically', cls: 3, s: 0.97, a: 0.04, m: true },
    ],
  };

  beforeEach(async () => {
    dir = mkdtempSync(join(tmpdir(), 'sf-detections-'));
    app = await buildApp({ store: new MemoryStore(), push: new RecordingPushSender(), detections: detectionLogIn(dir), rateLimitPerMinute: 10_000 });
  });
  afterEach(async () => {
    await app.close();
    rmSync(dir, { recursive: true, force: true });
  });

  it('accepts batches only from registered, signed devices', async () => {
    const d = newDevice();
    const unsigned = await app.inject({ method: 'POST', url: '/debug/detections', payload: batch });
    expect(unsigned.statusCode).toBe(401);
    expect((await client(app)(d, 'POST', '/debug/detections', batch)).status).toBe(401); // not registered
    await register(app, d, 'android');
    expect((await client(app)(d, 'POST', '/debug/detections', batch)).status).toBe(204);
    expect(readdirSync(dir).filter((f) => f.endsWith('.ndjson'))).toHaveLength(1);
  });

  it('rejects anything but numbers per detection', async () => {
    const d = newDevice();
    await register(app, d, 'android');
    const withImage = { ...batch, events: [{ ...batch.events[0], image: 'aGVsbG8' }] };
    expect((await client(app)(d, 'POST', '/debug/detections', withImage)).status).toBe(400);
  });

  it('summarises what each threshold would mask, on the server only', async () => {
    const d = newDevice();
    await register(app, d, 'android');
    await client(app)(d, 'POST', '/debug/detections', batch);

    const res = await app.inject({ method: 'GET', url: '/debug/detections/summary?days=1' });
    expect(res.statusCode).toBe(200);
    const s = res.json();
    expect(s).toMatchObject({ devices: 1, frames: 120, detections: 3 });
    const covered = s.classes.find((c: { cls: number }) => c.cls === 16);
    expect(covered).toMatchObject({ name: 'FEMALE_BREAST_COVERED', count: 2, masked: 0 });
    expect(covered.atOrAbove['0.40']).toBe(2);
    expect(covered.atOrAbove['0.90']).toBe(0);
    expect(covered.max).toBe(0.88);
    expect(covered.median).toBe(0.88);

    const text = await app.inject({ method: 'GET', url: '/debug/detections/summary?days=1&format=text' });
    expect(text.body).toContain('FEMALE_BREAST_EXPOSED');
    expect(text.body).toContain('median');

    const viaTunnel = await app.inject({ method: 'GET', url: '/debug/detections/summary', headers: { 'cf-connecting-ip': '203.0.113.7' } });
    expect(viaTunnel.statusCode).toBe(404);
  });

  it('is off without a directory', async () => {
    const bare = await buildApp({ store: new MemoryStore(), push: new RecordingPushSender() });
    expect((await bare.inject({ method: 'GET', url: '/debug/detections/summary' })).statusCode).toBe(404);
    await bare.close();
  });
});

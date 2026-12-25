import { mkdtempSync, readdirSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import type { FastifyInstance } from 'fastify';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { buildApp } from '../src/api/http-routes.js';
import { RecordingPushSender } from '../src/notifications/push-notifications.js';
import { MemoryStore } from '../src/database/in-memory-store.js';
import { detectionLogIn } from '../src/telemetry/detection-log-storage.js';
import { client, newDevice, register } from './test-helpers.js';

/** 1.19.2: the host-only ops endpoints need this Bearer token (SF_OPERATOR_TOKEN on a relay). */
const OPERATOR_TOKEN = 'o'.repeat(48);
const operator = { authorization: `Bearer ${OPERATOR_TOKEN}` };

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
    app = await buildApp({ store: new MemoryStore(), push: new RecordingPushSender(), detections: detectionLogIn(dir), rateLimitPerMinute: 10_000, operatorToken: OPERATOR_TOKEN });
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

    const res = await app.inject({ method: 'GET', url: '/debug/detections/summary?days=1', headers: operator });
    expect(res.statusCode).toBe(200);
    const s = res.json();
    expect(s).toMatchObject({ devices: 1, frames: 120, detections: 3 });
    const covered = s.classes.find((c: { cls: number }) => c.cls === 16);
    expect(covered).toMatchObject({ name: 'FEMALE_BREAST_COVERED', count: 2, masked: 0 });
    expect(covered.atOrAbove['0.40']).toBe(2);
    expect(covered.atOrAbove['0.90']).toBe(0);
    expect(covered.max).toBe(0.88);
    expect(covered.median).toBe(0.88);

    const text = await app.inject({ method: 'GET', url: '/debug/detections/summary?days=1&format=text', headers: operator });
    expect(text.body).toContain('FEMALE_BREAST_EXPOSED');
    expect(text.body).toContain('median');

    const viaTunnel = await app.inject({ method: 'GET', url: '/debug/detections/summary', headers: { ...operator, 'cf-connecting-ip': '203.0.113.7' } });
    expect(viaTunnel.statusCode).toBe(404);
  });

  it('is off without a directory', async () => {
    const bare = await buildApp({ store: new MemoryStore(), push: new RecordingPushSender() });
    expect((await bare.inject({ method: 'GET', url: '/debug/detections/summary' })).statusCode).toBe(404);
    await bare.close();
  });

  it('answers 429 when a device exceeds its daily byte quota (1.19.2)', async () => {
    const quotaDir = mkdtempSync(join(tmpdir(), 'sf-detections-quota-'));
    const quotaApp = await buildApp({
      store: new MemoryStore(),
      push: new RecordingPushSender(),
      detections: detectionLogIn(quotaDir, { dailyBytesPerDevice: 1 }),
      rateLimitPerMinute: 10_000,
    });
    try {
      const d = newDevice();
      await register(quotaApp, d, 'android');
      const res = await client(quotaApp)(d, 'POST', '/debug/detections', batch);
      expect(res.status).toBe(429);
    } finally {
      await quotaApp.close();
      rmSync(quotaDir, { recursive: true, force: true });
    }
  });

  it('rejects a frames record with more than 200 app keys (1.19.2)', async () => {
    const d = newDevice();
    await register(app, d, 'android');
    const frames: Record<string, number> = {};
    for (let i = 0; i < 201; i++) frames[`com.example.app${i}`] = 1;
    const res = await client(app)(d, 'POST', '/debug/detections', { ...batch, frames });
    expect(res.status).toBe(400);
  });

  describe('2.5.0 fields', () => {
    const t0 = 1_700_000_000_000;
    const batch25 = {
      appVersion: '2.5.0',
      model: 'nudenet_320n_int8',
      device: 'Xiaomi 25010PN30G',
      frames: { 'com.instagram.android': 300 },
      events: [
        { t: t0, app: 'com.instagram.android', cls: 5, s: 0.7, a: 0.004, m: false, k: 0.05, tl: 2, why: 'skin' },
        // The same box 2 s later (area within 2%): not counted again.
        { t: t0 + 2000, app: 'com.instagram.android', cls: 5, s: 0.71, a: 0.00405, m: false, k: 0.05, tl: 2, why: 'skin' },
        // 11 s later: counted again.
        { t: t0 + 11_000, app: 'com.instagram.android', cls: 5, s: 0.7, a: 0.004, m: false, k: 0.04, tl: 1, why: 'skin' },
        { t: t0 + 3000, app: 'com.instagram.android', cls: 16, s: 0.5, a: 0.002, m: false, k: 0.6, tl: 2, why: 'size' },
        { t: t0 + 4000, app: 'com.instagram.android', cls: 3, s: 0.9, a: 0.03, m: true, k: 0.7, tl: 2 },
        { t: t0 + 5000, app: 'com.instagram.android', cls: 3, s: 0.3, a: 0.02, m: false, k: -1, tl: 2 },
      ],
      perf: [
        { t: t0, p50: 60, p90: 95, temp: 34.5, tl: 2 },
        { t: t0 + 60_000, p50: 70, p90: 130, temp: 38.4, tl: 1 },
      ],
    };

    it('accepts the new optional fields and still accepts a 2.4.0 batch', async () => {
      const d = newDevice();
      await register(app, d, 'android');
      expect((await client(app)(d, 'POST', '/debug/detections', batch25)).status).toBe(204);
      expect((await client(app)(d, 'POST', '/debug/detections', batch)).status).toBe(204);
    });

    it('accepts the 2.6.0 reason "wait" and counts it', async () => {
      const d = newDevice();
      await register(app, d, 'android');
      const wait = { ...batch25, events: [{ ...batch25.events[0], m: false, why: 'wait' }] };
      expect((await client(app)(d, 'POST', '/debug/detections', wait)).status).toBe(204);
    });

    it('rejects unknown reasons and fields in perf entries', async () => {
      const d = newDevice();
      await register(app, d, 'android');
      const badWhy = { ...batch25, events: [{ ...batch25.events[0], why: 'colour' }] };
      expect((await client(app)(d, 'POST', '/debug/detections', badWhy)).status).toBe(400);
      const badPerf = { ...batch25, perf: [{ ...batch25.perf[0], screenshot: 'x' }] };
      expect((await client(app)(d, 'POST', '/debug/detections', badPerf)).status).toBe(400);
      const badTiles = { ...batch25, events: [{ ...batch25.events[0], tl: 3 }] };
      expect((await client(app)(d, 'POST', '/debug/detections', badTiles)).status).toBe(400);
    });

    it('counts a box once per 10 s and breaks the summary down by phone type and reason', async () => {
      const d = newDevice();
      await register(app, d, 'android');
      await client(app)(d, 'POST', '/debug/detections', batch25);
      const s = (await app.inject({ method: 'GET', url: '/debug/detections/summary?days=1', headers: operator })).json();
      expect(s.detections).toBe(5);
      expect(s.repeats).toBe(1);
      const chest = s.classes.find((c: { cls: number }) => c.cls === 5);
      expect(chest).toMatchObject({ count: 2, masked: 0, skipped: { skin: 2, size: 0, wait: 0 } });
      expect(s.classes.find((c: { cls: number }) => c.cls === 16).skipped).toEqual({ skin: 0, size: 1, wait: 0, shape: 0, huge: 0, aspect: 0, flat: 0, edge: 0, chrome: 0, scale: 0 });
      expect(s.devicesByType).toEqual([
        {
          device: 'Xiaomi 25010PN30G',
          phones: 1,
          frames: 300,
          detections: 5,
          masked: 1,
          skipped: { skin: 2, size: 1, wait: 0, shape: 0, huge: 0, aspect: 0, flat: 0, edge: 0, chrome: 0, scale: 0 },
          latencyP50: 60,
          latencyP90: 130,
          tempMax: 38.4,
          oneTileMinutes: 1,
          perfMinutes: 2,
        },
      ]);
      const text = (await app.inject({ method: 'GET', url: '/debug/detections/summary?days=1&format=text', headers: operator })).body;
      expect(text).toContain('Xiaomi 25010PN30G');
      expect(text).toContain('repeats');
      expect(text).toContain('MALE_BREAST_EXPOSED');
    });

    it('accepts every skip reason the app sends and counts it', async () => {
      const d = newDevice();
      await register(app, d, 'android');
      const reasons = ['skin', 'size', 'wait', 'shape', 'huge', 'aspect', 'flat', 'edge', 'chrome', 'scale'];
      const events = reasons.map((why, i) => ({ t: 1_000_000 + i * 20_000, app: 'a.b', cls: 5, s: 0.9, a: 0.05, m: false, why }));
      const res = await client(app)(d, 'POST', '/debug/detections', { appVersion: '2.17.0', model: 'm.onnx', frames: {}, events });
      expect(res.status).toBe(204);
      const s = (await app.inject({ method: 'GET', url: '/debug/detections/summary?days=1&format=json', headers: operator })).json();
      expect(s.byWhy).toEqual({ below: 0, ...Object.fromEntries(reasons.map((r) => [r, 1])) });
      const csv = (await app.inject({ method: 'GET', url: '/debug/detections/summary?days=1&format=csv', headers: operator })).body;
      expect(csv).toContain(',ge_0.95,huge,aspect,flat,edge,chrome');
    });

    it('puts phones of older apps under (unknown)', async () => {
      const d = newDevice();
      await register(app, d, 'android');
      await client(app)(d, 'POST', '/debug/detections', batch);
      const s = (await app.inject({ method: 'GET', url: '/debug/detections/summary?days=1', headers: operator })).json();
      expect(s.devicesByType[0]).toMatchObject({ device: '(unknown)', detections: 3, latencyP50: null, tempMax: null });
    });
  });
});

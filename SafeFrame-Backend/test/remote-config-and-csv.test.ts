import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import type { FastifyInstance } from 'fastify';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { buildApp, LIMITS, requestIdFrom } from '../src/api/http-routes.js';
import { RecordingPushSender } from '../src/notifications/push-notifications.js';
import { remoteConfigFrom } from '../src/releases/remote-config.js';
import { MemoryStore } from '../src/database/in-memory-store.js';
import { detectionLogIn, summaryCsv } from '../src/telemetry/detection-log-storage.js';
import { client, envelopeFor, newDevice, pair, register } from './test-helpers.js';

/** 1.19.2: the host-only ops endpoints need this Bearer token (SF_OPERATOR_TOKEN on a relay). */
const OPERATOR_TOKEN = 'o'.repeat(48);
const operator = { authorization: `Bearer ${OPERATOR_TOKEN}` };

describe('relay 1.7.0', () => {
  let dir: string;
  let app: FastifyInstance;
  let store: MemoryStore;

  beforeEach(async () => {
    dir = mkdtempSync(join(tmpdir(), 'sf-170-'));
    store = new MemoryStore();
    app = await buildApp({
      store,
      push: new RecordingPushSender(),
      remoteConfig: remoteConfigFrom(dir),
      detections: detectionLogIn(dir),
      rateLimitPerMinute: 10_000,
      operatorToken: OPERATOR_TOKEN,
    });
  });
  afterEach(async () => {
    await app.close();
    rmSync(dir, { recursive: true, force: true });
  });

  it('answers ready while the store answers, 503 when it does not', async () => {
    expect((await app.inject({ method: 'GET', url: '/ready' })).json()).toEqual({ ok: true });
    store.ping = async () => {
      throw new Error('down');
    };
    const res = await app.inject({ method: 'GET', url: '/ready' });
    expect(res.statusCode).toBe(503);
    expect(res.json().error).toBe('store_unavailable');
  });

  it('sets security headers and echoes a request id', async () => {
    const res = await app.inject({ method: 'GET', url: '/health', headers: { 'x-request-id': 'abc12345-phone' } });
    expect(res.headers['x-content-type-options']).toBe('nosniff');
    expect(res.headers['referrer-policy']).toBe('no-referrer');
    expect(res.headers['x-frame-options']).toBe('DENY');
    expect(res.headers['cache-control']).toBe('no-store');
    expect(res.headers['x-request-id']).toBe('abc12345-phone');
    expect(requestIdFrom('bad id with spaces')).toMatch(/^[0-9a-f-]{36}$/);
  });

  it('answers unknown routes with JSON', async () => {
    const res = await app.inject({ method: 'GET', url: '/nope' });
    expect(res.statusCode).toBe(404);
    expect(res.json()).toEqual({ error: 'not_found' });
  });

  it('serves the remote config with an ETag, 304 when unchanged, without the operator note', async () => {
    writeFileSync(join(dir, 'config.json'), JSON.stringify({ _comment: 'TikTok covered breast +0.25', confirmMargin: 0.1 }));
    const first = await app.inject({ method: 'GET', url: '/app/android/config' });
    expect(first.statusCode).toBe(200);
    expect(first.json()).toEqual({ confirmMargin: 0.1 });
    const tag = first.headers.etag as string;
    // 1.8.0: the tag follows the file (mtime + size), not the answer body.
    expect(tag).toMatch(/^W\/"[A-Za-z0-9_-]{22}"$/);
    const again = await app.inject({ method: 'GET', url: '/app/android/config', headers: { 'if-none-match': tag } });
    expect(again.statusCode).toBe(304);
    expect(again.body).toBe('');
    expect(again.headers.etag).toBe(tag);
  });

  it('refuses envelopes stamped a day ahead and tells when a page is full', async () => {
    const child = newDevice();
    const parent = newDevice();
    await register(app, child, 'android');
    await register(app, parent, 'android');
    const familyId = await pair(app, child, parent);
    const call = client(app);
    const future = { ...envelopeFor(familyId, child.id), ts: Date.now() + LIMITS.envelopeFutureMs + 60_000 };
    const res = await call(child, 'POST', `/families/${familyId}/messages`, future);
    expect(res.status).toBe(400);
    expect(res.json.error).toBe('envelope_from_future');

    for (let i = 0; i < 2; i++) await call(child, 'POST', `/families/${familyId}/messages`, envelopeFor(familyId, child.id));
    const page = await call(parent, 'GET', `/families/${familyId}/messages?since=0&limit=1`);
    expect(page.json.messages).toHaveLength(1);
    expect(page.json.more).toBe(true);
    const rest = await call(parent, 'GET', `/families/${familyId}/messages?since=${page.json.next}&limit=5`);
    expect(rest.json.more).toBe(false);
  });

  it('caps pairing requests per device', async () => {
    const child = newDevice();
    await register(app, child, 'android');
    const call = client(app);
    const statuses: number[] = [];
    for (let i = 0; i < LIMITS.pairingPerMinute + 1; i++) statuses.push((await call(child, 'POST', '/pairing')).status);
    expect(statuses.slice(0, LIMITS.pairingPerMinute).every((s) => s === 201)).toBe(true);
    expect(statuses.at(-1)).toBe(429);
  });

  it('accepts the shape reason and exports the summary as CSV', async () => {
    const d = newDevice();
    await register(app, d, 'android');
    const now = Date.now();
    const batch = {
      appVersion: '2.7.0', model: 'nudenet_320n_int8.onnx', frames: { 'com.example': 10 },
      events: [{ t: now, app: 'com.example', cls: 16, s: 0.7, a: 0.02, m: false, why: 'shape' }],
    };
    const res = await client(app)(d, 'POST', '/debug/detections', batch);
    expect(res.status).toBe(204);
    const summary = await app.inject({ method: 'GET', url: '/debug/detections/summary?days=1&format=csv', headers: operator });
    expect(summary.headers['content-type']).toContain('text/csv');
    const [head, row] = summary.body.trim().split('\n');
    expect(head).toContain('shape');
    expect(row!.split(',')[9]).toBe('1');
    expect(summaryCsv({ days: 1, devices: 0, frames: 0, detections: 0, repeats: 0, apps: [], classes: [], devicesByType: [], byDay: [], heat: { oneTileMinutes: 0, perfMinutes: 0 }, appsSeen: [], lastSeenByType: {} }).trim().split('\n')).toHaveLength(1);
  });
});

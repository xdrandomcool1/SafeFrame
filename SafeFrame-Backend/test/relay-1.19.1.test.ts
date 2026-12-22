import { randomBytes, randomUUID } from 'node:crypto';
import type { FastifyInstance } from 'fastify';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { buildApp, LIMITS, logPath, VERSION } from '../src/api/http-routes.js';
import { seal } from '../src/api/signature-crypto.js';
import { loadConfig } from '../src/server-config.js';
import { MemoryStore } from '../src/database/in-memory-store.js';
import { RecordingPushSender } from '../src/notifications/push-notifications.js';
import { client, newDevice, pair, register } from './test-helpers.js';

/** An envelope whose encrypted body is about [plainBytes] long (an app list of that size). */
function bigEnvelope(familyId: string, sender: string, plainBytes: number) {
  const body = Buffer.from(JSON.stringify({ type: 'app_list', body: { apps: 'x'.repeat(plainBytes) }, sentAt: 0 }));
  return seal(randomBytes(32), randomBytes(12), { familyId, sender, id: randomUUID(), ts: Date.now() }, body);
}

describe('relay 1.19.1', () => {
  let app: FastifyInstance;
  let store: MemoryStore;
  let call: ReturnType<typeof client>;

  beforeEach(async () => {
    store = new MemoryStore();
    app = await buildApp({ store, push: new RecordingPushSender(), rateLimitPerMinute: 10_000 });
    call = client(app);
  });
  afterEach(async () => {
    await app.close();
  });

  it('reports the current version (1.21.0)', async () => {
    expect(VERSION).toBe('1.21.0');
    expect((await app.inject({ method: 'GET', url: '/health' })).json().version).toBe('1.21.0');
  });

  it('accepts an envelope the 16 KiB cap used to drop (a 400-app list)', async () => {
    const child = newDevice();
    const parent = newDevice();
    await register(app, child, 'android');
    await register(app, parent, 'ios');
    const familyId = await pair(app, child, parent);

    // ~32 KiB of plain text: 400 apps at ~80 bytes, base64 makes it ~43 KiB on the wire.
    const env = bigEnvelope(familyId, child.id, 32 * 1024);
    expect(JSON.stringify(env).length).toBeGreaterThan(16 * 1024);
    expect(JSON.stringify(env).length).toBeLessThan(LIMITS.envelopeBytes);
    expect((await call(child, 'POST', `/families/${familyId}/messages`, env)).status).toBe(201);
    const fetched = await call(parent, 'GET', `/families/${familyId}/messages?since=0`);
    expect(fetched.json.messages).toHaveLength(1);
  });

  it('refuses an oversized envelope with 413 and tells the client the limit', async () => {
    const child = newDevice();
    const parent = newDevice();
    await register(app, child, 'android');
    await register(app, parent, 'ios');
    const familyId = await pair(app, child, parent);

    // Over the envelope cap but under the body cap, so the envelope check (not Fastify) answers.
    const env = bigEnvelope(familyId, child.id, 46 * 1024);
    const size = JSON.stringify(env).length;
    expect(size).toBeGreaterThan(LIMITS.envelopeBytes);
    expect(size).toBeLessThan(LIMITS.bodyBytes);
    const res = await call(child, 'POST', `/families/${familyId}/messages`, env);
    expect(res.status).toBe(413);
    expect(res.json).toEqual({ error: 'too_large', limit: LIMITS.envelopeBytes });
  });

  it('keeps the envelope cap under the body cap', () => {
    expect(LIMITS.envelopeBytes).toBeLessThan(LIMITS.bodyBytes);
  });

  it('logs unknown paths without their query', () => {
    expect(logPath('/wp-login.php?user=admin&pw=x')).toBe('/wp-login.php');
    expect(logPath('/a b<script>')).toBe('/a?b?script?');
    expect(logPath('/' + 'x'.repeat(500))).toHaveLength(120);
  });

  it('still answers 404 for unknown paths', async () => {
    const res = await app.inject({ method: 'GET', url: '/nope?token=secret' });
    expect(res.statusCode).toBe(404);
    expect(res.json()).toEqual({ error: 'not_found' });
  });

  it('allows 240 requests per device per minute by default', () => {
    expect(loadConfig({} as NodeJS.ProcessEnv).rateLimitPerMinute).toBe(240);
  });
});

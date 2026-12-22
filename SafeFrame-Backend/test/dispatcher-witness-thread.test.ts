import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import type { FastifyInstance } from 'fastify';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { buildApp } from '../src/api/http-routes.js';
import { RecordingPushSender } from '../src/notifications/push-notifications.js';
import { MemoryStore } from '../src/database/in-memory-store.js';

/** The dispatcher's reply to one witness: that witness reads it, nobody else does. */

const TOKEN = 'test-dispatcher-token-0123456789abcdef';

describe('dispatcher reply to a witness', () => {
  let app: FastifyInstance;
  let store: MemoryStore;
  let dir: string;
  let cookie: string;
  let familyChats: string[];

  beforeEach(async () => {
    dir = mkdtempSync(join(tmpdir(), 'sf-witness-thread-'));
    store = new MemoryStore();
    familyChats = [];
    app = await buildApp({
      store,
      push: new RecordingPushSender(),
      rateLimitPerMinute: 10_000,
      dispatcherToken: TOKEN,
      witnessPhotosDir: dir,
      dispatcherHooks: {
        dispatcherChat: (_incident, chat) => familyChats.push(chat.message),
        resolvedByDispatcher: () => {},
        witnessReport: () => {},
      },
    });
    const login = await app.inject({ method: 'POST', url: '/api/dispatcher/login', payload: { token: TOKEN } });
    cookie = String(login.headers['set-cookie']).split(';')[0]!;
    for (const id of ['i1', 'i2']) {
      await store.insertDispatcherIncident({
        id, familyId: 'f_1', childName: 'Teszt', lat: 47.5, lon: 19, accuracy: null,
        severity: 'HIGH', status: 'active', createdAt: 1, updatedAt: 1, organization: 'Diszpécser',
      });
    }
    for (const id of ['w1', 'w2']) {
      await store.insertWitnessReport({
        id, incidentId: 'i1', lat: 47.5, lon: 19, description: null, photoPath: '', photoMime: 'image/jpeg', createdAt: 1,
      });
    }
  });

  afterEach(async () => {
    await app.close();
    rmSync(dir, { recursive: true, force: true });
  });

  const send = (incident: string, payload: Record<string, unknown>) =>
    app.inject({ method: 'POST', url: `/api/dispatcher/incidents/${incident}/chat`, headers: { cookie }, payload });
  const witnessSees = async (id: string) =>
    (await app.inject({ method: 'GET', url: `/api/witness/chat/${id}` })).json().messages.map((m: { message: string }) => m.message);

  it('reaches that witness only, not the family', async () => {
    expect((await send('i1', { message: 'Merre indult?', reportId: 'w1' })).statusCode).toBe(201);
    expect(await witnessSees('w1')).toEqual(['Merre indult?']);
    expect(await witnessSees('w2')).toEqual([]);
    expect(familyChats).toEqual([]);
    const list = await app.inject({ method: 'GET', url: '/api/dispatcher/incidents/i1/chat', headers: { cookie } });
    expect(list.json().messages[0].reportId).toBe('w1');
  });

  it('keeps a message to the family away from every witness', async () => {
    expect((await send('i1', { message: 'Látjuk a helyzetét.' })).statusCode).toBe(201);
    expect(familyChats).toEqual(['Látjuk a helyzetét.']);
    expect(await witnessSees('w1')).toEqual([]);
  });

  it('refuses a report of another incident', async () => {
    expect((await send('i2', { message: 'x', reportId: 'w1' })).statusCode).toBe(404);
    expect((await send('i1', { message: 'x', reportId: 'nincs' })).statusCode).toBe(404);
  });
});

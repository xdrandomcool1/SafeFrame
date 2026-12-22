import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import type { FastifyInstance } from 'fastify';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { buildApp } from '../src/api/http-routes.js';
import { MemoryStore } from '../src/database/in-memory-store.js';
import type { DispatcherEvent } from '../src/dispatcher/dispatcher-port.js';
import { loadDemoSeed } from '../src/dispatcher/demo-seed-loader.js';
import { StoreDispatcherPort } from '../src/dispatcher/store-port.js';
import { RecordingPushSender } from '../src/notifications/push-notifications.js';

/** The real DispatcherSimulationPort: family SOS → dashboard rows, dashboard actions → events. */

const FAMILY = 'fam_aaaaaaaaaaaaaaaaaaaaaa';
const OTHER = 'fam_bbbbbbbbbbbbbbbbbbbbbb';
const INCIDENT = '7c1a4c52-8e7b-4d4e-9a52-0d3f3c1b2a10';
const T0 = 1_797_000_000_000;

function sos(overrides: Partial<Parameters<StoreDispatcherPort['ingestFamilySos']>[0]> = {}) {
  return { familyId: FAMILY, incidentId: INCIDENT, childName: 'Bence', lat: 47.51, lon: 19.01, accuracy: 15, atMillis: T0, ...overrides };
}

describe('StoreDispatcherPort', () => {
  let store: MemoryStore;
  let clock: number;
  let port: StoreDispatcherPort;
  let events: DispatcherEvent[];

  beforeEach(() => {
    store = new MemoryStore();
    clock = T0 + 1000;
    port = new StoreDispatcherPort({ store, now: () => clock });
    events = [];
    port.onEvent((e) => events.push(e));
  });

  it('creates the incident from a family SOS once and emits "received"', async () => {
    expect(await port.ingestFamilySos(sos())).toEqual({ incidentId: INCIDENT, created: true });
    const row = await store.getDispatcherIncident(INCIDENT);
    expect(row).toMatchObject({ familyId: FAMILY, childName: 'Bence', lat: 47.51, lon: 19.01, status: 'active', severity: 'HIGH', createdAt: T0 });
    expect(events).toEqual([expect.objectContaining({ kind: 'status', familyId: FAMILY, incidentId: INCIDENT, status: 'received' })]);

    // The same id again: no second "received", a newer fix moves the incident.
    expect(await port.ingestFamilySos(sos({ lat: 47.6, atMillis: T0 + 5000 }))).toEqual({ incidentId: INCIDENT, created: false });
    expect(events).toHaveLength(1);
    expect((await store.getDispatcherIncident(INCIDENT))?.lat).toBe(47.6);
  });

  it('applies only newer locations of the own family', async () => {
    await port.ingestFamilySos(sos());
    await port.updateFamilyLocation(FAMILY, INCIDENT, 47.7, 19.2, 5, T0 - 1);
    expect((await store.getDispatcherIncident(INCIDENT))?.lat).toBe(47.51);
    await port.updateFamilyLocation(OTHER, INCIDENT, 47.8, 19.3, 5, T0 + 10_000);
    expect((await store.getDispatcherIncident(INCIDENT))?.lat).toBe(47.51);
    await port.updateFamilyLocation(FAMILY, INCIDENT, 47.7, 19.2, 5, T0 + 10_000);
    expect(await store.getDispatcherIncident(INCIDENT)).toMatchObject({ lat: 47.7, lon: 19.2, accuracy: 5 });
  });

  it('never lets another family touch the incident', async () => {
    await port.ingestFamilySos(sos());
    expect(await port.ingestFamilySos(sos({ familyId: OTHER, lat: 10 }))).toEqual({ incidentId: INCIDENT, created: false });
    await port.ingestFamilyChat({ familyId: OTHER, incidentId: INCIDENT, id: 'c-x', senderName: 'Idegen', senderRole: 'PARENT', message: 'hi', atMillis: T0 });
    await port.resolveFromFamily(OTHER, INCIDENT, T0);
    const row = await store.getDispatcherIncident(INCIDENT);
    expect(row).toMatchObject({ familyId: FAMILY, lat: 47.51, status: 'active' });
    expect(await store.listDispatcherChat(INCIDENT)).toEqual([]);
  });

  it('stores family chat once as senderType "family"', async () => {
    await port.ingestFamilySos(sos());
    const msg = { familyId: FAMILY, incidentId: INCIDENT, id: 'chat-1', senderName: 'Anya', senderRole: 'PARENT' as const, message: 'Úton vagyok', atMillis: T0 + 2000 };
    await port.ingestFamilyChat(msg);
    await port.ingestFamilyChat(msg);
    const chat = await store.listDispatcherChat(INCIDENT);
    expect(chat).toHaveLength(1);
    expect(chat[0]).toMatchObject({ id: 'chat-1', senderType: 'family', senderName: 'Anya', message: 'Úton vagyok' });
  });

  it('resolves from the family without echoing a status back', async () => {
    await port.ingestFamilySos(sos());
    events.length = 0;
    await port.resolveFromFamily(FAMILY, INCIDENT, T0 + 3000);
    expect((await store.getDispatcherIncident(INCIDENT))?.status).toBe('resolved');
    expect(events).toEqual([]);
  });

  it('stores a quiet request as severity REQUEST with its own "received" text', async () => {
    await port.ingestFamilySos(sos({ kind: 'request' }));
    expect((await store.getDispatcherIncident(INCIDENT))?.severity).toBe('REQUEST');
    expect(events).toEqual([expect.objectContaining({ kind: 'status', status: 'received', message: expect.stringContaining('térképen') })]);
  });

  it('turns dashboard actions into events for the incident family', async () => {
    await port.ingestFamilySos(sos());
    const incident = (await store.getDispatcherIncident(INCIDENT))!;
    events.length = 0;
    port.dispatcherChat(incident, { id: 'd-1', senderName: 'Diszpécser', message: 'Látlak.', atMillis: clock });
    port.witnessReport(incident, { id: 'w-1', hasPhoto: true, description: 'Látom', lat: 47.5, lon: 19.0, atMillis: clock });
    port.resolvedByDispatcher(incident);
    expect(events.map((e) => [e.kind, e.familyId, e.kind === 'status' ? e.status : null])).toEqual([
      ['chat', FAMILY, null],
      ['witness', FAMILY, null],
      ['status', FAMILY, 'resolved'],
    ]);
  });
});

describe('dashboard routes → dispatcher hooks', () => {
  const TOKEN = 'test-dispatcher-token-0123456789abcdef';
  let app: FastifyInstance;
  let store: MemoryStore;
  let calls: string[];

  beforeEach(async () => {
    store = new MemoryStore();
    calls = [];
    app = await buildApp({
      store,
      push: new RecordingPushSender(),
      rateLimitPerMinute: 10_000,
      dispatcherToken: TOKEN,
      dispatcherHooks: {
        dispatcherChat: (i, c) => calls.push(`chat:${i.familyId}:${c.message}`),
        resolvedByDispatcher: (i) => calls.push(`resolved:${i.familyId}`),
        witnessReport: (i) => calls.push(`witness:${i.familyId}`),
      },
      dispatcherBridge: null,
    });
  });

  afterEach(async () => {
    await app.close();
  });

  it('calls the hooks for chat and resolve; no dispatch route; bridge routes answer bridge_disabled', async () => {
    await store.insertDispatcherIncident({ id: INCIDENT, familyId: FAMILY, childName: 'Bence', lat: 47.5, lon: 19, accuracy: null, severity: 'HIGH', status: 'active', createdAt: T0, updatedAt: T0 });
    const login = await app.inject({ method: 'POST', url: '/api/dispatcher/login', payload: { token: TOKEN } });
    const cookie = String(login.headers['set-cookie']).split(';')[0]!;
    const h = { cookie };
    expect((await app.inject({ method: 'POST', url: `/api/dispatcher/incidents/${INCIDENT}/take`, headers: h })).statusCode).toBe(200);
    expect((await app.inject({ method: 'POST', url: `/api/dispatcher/incidents/${INCIDENT}/chat`, headers: h, payload: { message: 'Szia' } })).statusCode).toBe(201);
    // Unit dispatch was removed (owner's decision 2026-12-21).
    expect((await app.inject({ method: 'POST', url: `/api/dispatcher/incidents/${INCIDENT}/dispatch`, headers: h, payload: { unitType: 'police', unitCount: 1 } })).statusCode).toBe(404);
    expect((await app.inject({ method: 'GET', url: '/api/dispatcher/units', headers: h })).statusCode).toBe(404);
    expect((await app.inject({ method: 'POST', url: `/api/dispatcher/incidents/${INCIDENT}/resolve`, headers: h, payload: { reason: 'SAFE' } })).statusCode).toBe(200);
    // A second resolve of an already resolved incident tells nobody.
    expect((await app.inject({ method: 'POST', url: `/api/dispatcher/incidents/${INCIDENT}/resolve`, headers: h, payload: { reason: 'SAFE' } })).statusCode).toBe(409);
    expect(calls).toEqual([`chat:${FAMILY}:Szia`, `resolved:${FAMILY}`]);

    const invite = await app.inject({ method: 'POST', url: '/api/dispatcher/bridge/invite', headers: h });
    expect(invite.statusCode).toBe(404);
    expect(invite.json()).toEqual({ error: 'bridge_disabled' });
  });
});

describe('witness photo under the dispatcher cookie path', () => {
  it('serves the photo at /api/dispatcher/witness/photo/:id and the detail links there', async () => {
    const dir = mkdtempSync(join(tmpdir(), 'sf-photo-'));
    const TOKEN = 'test-dispatcher-token-0123456789abcdef';
    const store = new MemoryStore();
    const app = await buildApp({ store, push: new RecordingPushSender(), rateLimitPerMinute: 10_000, dispatcherToken: TOKEN });
    try {
      const photoPath = join(dir, 'w.jpg');
      writeFileSync(photoPath, Buffer.from([0xff, 0xd8, 0xff, 0xd9]));
      await store.insertDispatcherIncident({ id: INCIDENT, familyId: FAMILY, childName: 'Bence', lat: 47.5, lon: 19, accuracy: null, severity: 'HIGH', status: 'active', createdAt: T0, updatedAt: T0 });
      await store.insertWitnessReport({ id: 'w-1', incidentId: INCIDENT, lat: 47.5, lon: 19, description: null, photoPath, photoMime: 'image/jpeg', createdAt: T0 });
      const login = await app.inject({ method: 'POST', url: '/api/dispatcher/login', payload: { token: TOKEN } });
      // The cookie is scoped to the dispatcher API; the browser sends it only below that path.
      expect(String(login.headers['set-cookie'])).toContain('Path=/api/dispatcher');
      const cookie = String(login.headers['set-cookie']).split(';')[0]!;
      const detail = await app.inject({ method: 'GET', url: `/api/dispatcher/incidents/${INCIDENT}`, headers: { cookie } });
      const url = detail.json().witnessReports[0].photoUrl as string;
      expect(url).toBe('/api/dispatcher/witness/photo/w-1');
      const photo = await app.inject({ method: 'GET', url, headers: { cookie } });
      expect(photo.statusCode).toBe(200);
      expect(photo.headers['content-type']).toBe('image/jpeg');
      expect((await app.inject({ method: 'GET', url })).statusCode).toBe(401);
    } finally {
      await app.close();
      rmSync(dir, { recursive: true, force: true });
    }
  });
});

describe('loadDemoSeed', () => {
  let dir: string;
  beforeEach(() => { dir = mkdtempSync(join(tmpdir(), 'sf-seed-')); });
  afterEach(() => rmSync(dir, { recursive: true, force: true }));

  it('loads incidents, witnesses and chat, ignores units, idempotently', async () => {
    const file = join(dir, 'demo-seed.json');
    writeFileSync(file, JSON.stringify({
      incidents: [
        { id: 'demo-inc-1', alias: 'Demo – Pécs', city: 'Pécs', lat: 46.07, lon: 18.23, status: 'dispatched', severity: 'high', createdAt: T0 },
        { id: 'demo-inc-2', alias: 'Demo – Győr', city: 'Győr', lat: 47.68, lon: 17.63, status: 'resolved', severity: 'medium', createdAt: T0 },
      ],
      units: [
        { id: 'u1', incidentId: 'demo-inc-1', type: 'police', status: 'en_route' },
        { id: 'u2', incidentId: 'demo-inc-2', type: 'ambulance', status: 'en_route' },
      ],
      witnessReports: [{ id: 'w1', incidentId: 'demo-inc-1', lat: 46.07, lon: 18.23, photo: 'witness-photos/demo-1.jpg', note: 'Látom', createdAt: T0 }],
      chatMessages: [
        { id: 'c1', incidentId: 'demo-inc-1', from: 'dispatcher', text: 'Jó napot', createdAt: T0 },
        { id: 'c2', incidentId: 'demo-inc-1', from: 'witness', text: 'Itt vagyok', createdAt: T0 + 1 },
      ],
    }));
    const store = new MemoryStore();

    expect(await loadDemoSeed(store, file, { now: () => T0 })).toEqual({ incidents: 2, witnessReports: 1, chatMessages: 2 });
    expect(await store.getDispatcherIncident('demo-inc-1')).toMatchObject({ familyId: 'f_demo_pecs', status: 'active', severity: 'HIGH' });
    expect((await store.getDispatcherIncident('demo-inc-2'))?.status).toBe('resolved');
    expect((await store.getWitnessReport('w1'))?.photoPath).toBe(join(dir, 'witness-photos/demo-1.jpg'));
    const chat = await store.listDispatcherChat('demo-inc-1');
    expect(chat.map((c) => [c.senderType, c.reportId])).toEqual([['dispatcher', 'w1'], ['witness', 'w1']]);

    // Second run: nothing new.
    expect(await loadDemoSeed(store, file, { now: () => T0 })).toEqual({ incidents: 0, witnessReports: 0, chatMessages: 0 });
  });
});

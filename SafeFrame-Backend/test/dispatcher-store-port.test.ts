import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import type { FastifyInstance } from 'fastify';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { buildApp } from '../src/api/http-routes.js';
import { MemoryStore } from '../src/database/in-memory-store.js';
import type { DispatcherEvent } from '../src/dispatcher/dispatcher-port.js';
import { loadDemoSeed } from '../src/dispatcher/demo-seed-loader.js';
import { SimulatedUnitsEngine, type BaseStation } from '../src/dispatcher/simulated-units.js';
import { StoreDispatcherPort } from '../src/dispatcher/store-port.js';
import { RecordingPushSender } from '../src/notifications/push-notifications.js';

/** The real DispatcherSimulationPort: family SOS → dashboard rows, dashboard actions → events. */

const FAMILY = 'fam_aaaaaaaaaaaaaaaaaaaaaa';
const OTHER = 'fam_bbbbbbbbbbbbbbbbbbbbbb';
const INCIDENT = '7c1a4c52-8e7b-4d4e-9a52-0d3f3c1b2a10';
const T0 = 1_797_000_000_000;

const BASES: BaseStation[] = [
  { name: 'Teszt kapitányság', type: 'police', lat: 47.5, lon: 19.0 },
  { name: 'Teszt mentőállomás', type: 'ambulance', lat: 47.5, lon: 19.0 },
];

function sos(overrides: Partial<Parameters<StoreDispatcherPort['ingestFamilySos']>[0]> = {}) {
  return { familyId: FAMILY, incidentId: INCIDENT, childName: 'Bence', lat: 47.51, lon: 19.01, accuracy: 15, atMillis: T0, ...overrides };
}

describe('StoreDispatcherPort', () => {
  let store: MemoryStore;
  let clock: number;
  let engine: SimulatedUnitsEngine;
  let port: StoreDispatcherPort;
  let events: DispatcherEvent[];

  beforeEach(() => {
    // The engine asks OSRM for a road route; tests stay offline and keep the straight-line route.
    vi.stubGlobal('fetch', vi.fn(async () => { throw new Error('offline'); }));
    store = new MemoryStore();
    clock = T0 + 1000;
    engine = new SimulatedUnitsEngine({ now: () => clock, random: () => 0.5, bases: BASES, autoStart: false, logger: () => {} });
    port = new StoreDispatcherPort({ store, engine, now: () => clock, etaRefreshMs: 0 });
    events = [];
    port.onEvent((e) => events.push(e));
    port.start();
  });

  afterEach(() => {
    port.stop();
    engine.reset();
    vi.unstubAllGlobals();
  });

  it('creates the incident from a family SOS once and emits "received"', async () => {
    expect(await port.ingestFamilySos(sos())).toEqual({ incidentId: INCIDENT, created: true });
    const row = await store.getDispatcherIncident(INCIDENT);
    expect(row).toMatchObject({ familyId: FAMILY, childName: 'Bence', lat: 47.51, lon: 19.01, status: 'active', createdAt: T0 });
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

  it('turns dashboard actions into events for the incident family', async () => {
    await port.ingestFamilySos(sos());
    const incident = (await store.getDispatcherIncident(INCIDENT))!;
    events.length = 0;
    port.dispatcherChat(incident, { id: 'd-1', senderName: 'Diszpécser', message: 'Jönnek.', atMillis: clock });
    const units = engine.dispatchUnits(INCIDENT, incident.lat, incident.lon, 'police', 2);
    port.unitsDispatched(incident, units);
    port.witnessReport(incident, { id: 'w-1', hasPhoto: true, description: 'Látom', lat: 47.5, lon: 19.0, atMillis: clock });
    port.resolvedByDispatcher(incident);
    expect(events.map((e) => [e.kind, e.familyId, e.kind === 'status' ? e.status : null])).toEqual([
      ['chat', FAMILY, null],
      ['status', FAMILY, 'units_dispatched'],
      ['witness', FAMILY, null],
      ['status', FAMILY, 'resolved'],
    ]);
    const dispatched = events[1] as Extract<DispatcherEvent, { kind: 'status' }>;
    expect(dispatched.message).toContain('2 rendőrautó');
    expect(dispatched.estimatedArrivalMin).toBeGreaterThanOrEqual(0);
    expect(dispatched.estimatedArrivalMin).toBeLessThanOrEqual(180);
  });

  it('emits "on_scene" when a unit arrives and updates its row', async () => {
    await port.ingestFamilySos(sos());
    const incident = (await store.getDispatcherIncident(INCIDENT))!;
    const [unit] = engine.dispatchUnits(INCIDENT, incident.lat, incident.lon, 'ambulance', 1);
    await store.insertDispatchedUnit({ id: unit!.id, incidentId: INCIDENT, unitType: 'ambulance', unitCount: 1, status: 'dispatched', lat: unit!.lat, lon: unit!.lon, createdAt: clock, updatedAt: clock });
    events.length = 0;
    // ~1.5 km at ≥ 60 km/h: well within 10 minutes of 2 s ticks.
    for (let i = 0; i < 300 && engine.getUnitStatus(unit!.id)?.status === 'en_route'; i++) {
      clock += 2000;
      engine.tick();
    }
    await vi.waitFor(() => expect(events.some((e) => e.kind === 'status' && e.status === 'on_scene')).toBe(true));
    const onScene = events.find((e) => e.kind === 'status' && e.status === 'on_scene') as Extract<DispatcherEvent, { kind: 'status' }>;
    expect(onScene).toMatchObject({ familyId: FAMILY, incidentId: INCIDENT, estimatedArrivalMin: 0 });
    await vi.waitFor(async () => expect((await store.getDispatchedUnit(unit!.id))?.status).toBe('on_scene'));
  });

  it('refreshes the ETA only for incidents whose units are all on the way', async () => {
    await port.ingestFamilySos(sos());
    const incident = (await store.getDispatcherIncident(INCIDENT))!;
    engine.dispatchUnits(INCIDENT, incident.lat, incident.lon, 'police', 1);
    events.length = 0;
    await port.refreshEtas();
    expect(events).toEqual([expect.objectContaining({ kind: 'status', status: 'units_dispatched', familyId: FAMILY })]);
    await store.updateDispatcherIncident(INCIDENT, { status: 'resolved' });
    events.length = 0;
    await port.refreshEtas();
    expect(events).toEqual([]);
  });
});

describe('dashboard routes → dispatcher hooks', () => {
  const TOKEN = 'test-dispatcher-token-0123456789abcdef';
  let app: FastifyInstance;
  let store: MemoryStore;
  let calls: string[];

  beforeEach(async () => {
    vi.stubGlobal('fetch', vi.fn(async () => { throw new Error('offline'); }));
    store = new MemoryStore();
    calls = [];
    app = await buildApp({
      store,
      push: new RecordingPushSender(),
      rateLimitPerMinute: 10_000,
      dispatcherToken: TOKEN,
      dispatcherHooks: {
        dispatcherChat: (i, c) => calls.push(`chat:${i.familyId}:${c.message}`),
        unitsDispatched: (i, u) => calls.push(`units:${i.familyId}:${u.length}`),
        resolvedByDispatcher: (i) => calls.push(`resolved:${i.familyId}`),
        witnessReport: (i) => calls.push(`witness:${i.familyId}`),
      },
      dispatcherBridge: null,
    });
  });

  afterEach(async () => {
    await app.close();
    vi.unstubAllGlobals();
  });

  it('calls the hooks for chat, dispatch and resolve; bridge routes answer bridge_disabled', async () => {
    await store.insertDispatcherIncident({ id: INCIDENT, familyId: FAMILY, childName: 'Bence', lat: 47.5, lon: 19, accuracy: null, severity: 'HIGH', status: 'active', createdAt: T0, updatedAt: T0 });
    const login = await app.inject({ method: 'POST', url: '/api/dispatcher/login', payload: { token: TOKEN } });
    const cookie = String(login.headers['set-cookie']).split(';')[0]!;
    const h = { cookie };
    expect((await app.inject({ method: 'POST', url: `/api/dispatcher/incidents/${INCIDENT}/chat`, headers: h, payload: { message: 'Szia' } })).statusCode).toBe(201);
    expect((await app.inject({ method: 'POST', url: `/api/dispatcher/incidents/${INCIDENT}/dispatch`, headers: h, payload: { unitType: 'police', unitCount: 1 } })).statusCode).toBe(201);
    expect((await app.inject({ method: 'POST', url: `/api/dispatcher/incidents/${INCIDENT}/resolve`, headers: h })).statusCode).toBe(200);
    // A second resolve of an already resolved incident tells nobody.
    expect((await app.inject({ method: 'POST', url: `/api/dispatcher/incidents/${INCIDENT}/resolve`, headers: h })).statusCode).toBe(200);
    expect(calls).toEqual([`chat:${FAMILY}:Szia`, `units:${FAMILY}:1`, `resolved:${FAMILY}`]);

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

  it('loads incidents, witnesses, chat and dispatches en_route units, idempotently', async () => {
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
    const dispatched: string[] = [];
    const dispatch = ((id: string, _lat: number, _lon: number, type: string) => {
      dispatched.push(`${id}:${type}`);
      return [{}] as never;
    }) as never;

    expect(await loadDemoSeed(store, file, { now: () => T0, dispatch })).toEqual({ incidents: 2, witnessReports: 1, chatMessages: 2, units: 1 });
    expect(await store.getDispatcherIncident('demo-inc-1')).toMatchObject({ familyId: 'f_demo_pecs', status: 'active', severity: 'HIGH' });
    expect((await store.getDispatcherIncident('demo-inc-2'))?.status).toBe('resolved');
    expect((await store.getWitnessReport('w1'))?.photoPath).toBe(join(dir, 'witness-photos/demo-1.jpg'));
    const chat = await store.listDispatcherChat('demo-inc-1');
    expect(chat.map((c) => [c.senderType, c.reportId])).toEqual([['dispatcher', null], ['witness', 'w1']]);
    expect(dispatched).toEqual(['demo-inc-1:police']);

    // Second run: nothing new.
    expect(await loadDemoSeed(store, file, { now: () => T0, dispatch })).toEqual({ incidents: 0, witnessReports: 0, chatMessages: 0, units: 0 });
  });
});

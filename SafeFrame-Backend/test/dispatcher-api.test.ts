import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import type { FastifyInstance } from 'fastify';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { buildApp } from '../src/api/http-routes.js';
import { RecordingPushSender } from '../src/notifications/push-notifications.js';
import { MemoryStore } from '../src/database/in-memory-store.js';

/** Dispatcher demo API: auth, incidents, witness reports, chat, simulated units. */

const DISPATCHER_TOKEN = 'test-dispatcher-token-0123456789abcdef';
const PHOTO_DIR_PREFIX = 'sf-dispatcher-test-';

/** The cookie a successful login sets, as a request header. */
const cookieOf = (res: { headers: Record<string, unknown> }): string =>
  String(res.headers['set-cookie']).split(';')[0]!;

describe('dispatcher API (demo)', () => {
  let dir: string;
  let app: FastifyInstance;
  let store: MemoryStore;

  async function build(token: string | null = DISPATCHER_TOKEN) {
    await app?.close();
    store = new MemoryStore();
    app = await buildApp({
      store,
      push: new RecordingPushSender(),
      rateLimitPerMinute: 10_000,
      dispatcherToken: token ?? undefined,
      witnessPhotosDir: dir,
    });
    return app;
  }

  async function login(token = DISPATCHER_TOKEN) {
    return app.inject({
      method: 'POST',
      url: '/api/dispatcher/login',
      headers: { 'content-type': 'application/json' },
      payload: { token },
    });
  }

  /** Log in and return the session cookie header. */
  async function dispatcherCookie(): Promise<string> {
    const res = await login();
    expect(res.statusCode).toBe(200);
    return cookieOf(res);
  }

  /** Report a demo SOS incident, returns the incident id. */
  async function reportIncident(overrides: Record<string, unknown> = {}): Promise<string> {
    const res = await app.inject({
      method: 'POST',
      url: '/api/dispatcher/incidents/report',
      headers: { 'content-type': 'application/json' },
      payload: {
        familyId: 'f_test123',
        childName: 'Teszt Gyerek',
        lat: 47.4979,
        lon: 19.0402,
        accuracy: 10,
        severity: 'HIGH',
        ...overrides,
      },
    });
    expect(res.statusCode).toBe(201);
    return res.json().incidentId;
  }

  beforeEach(async () => {
    dir = mkdtempSync(join(tmpdir(), PHOTO_DIR_PREFIX));
    await build();
  });

  afterEach(async () => {
    await app.close();
    rmSync(dir, { recursive: true, force: true });
  });

  // --- Auth ---

  describe('dispatcher auth', () => {
    it('answers 404 when no dispatcher token is configured', async () => {
      await build(null);
      const res = await app.inject({
        method: 'POST',
        url: '/api/dispatcher/login',
        headers: { 'content-type': 'application/json' },
        payload: { token: 'anything' },
      });
      expect(res.statusCode).toBe(404);
      expect(res.json().error).toBe('dispatcher_disabled');
    });

    it('logs in with the correct token and sets a session cookie', async () => {
      const res = await login();
      expect(res.statusCode).toBe(200);
      expect(res.json().ok).toBe(true);
      const cookie = String(res.headers['set-cookie']);
      expect(cookie).toContain('sf_disp=');
      expect(cookie).toContain('HttpOnly');
      expect(cookie).toContain('Path=/api/dispatcher');
      expect(cookie).toContain('Max-Age=28800'); // 8 hours
    });

    it('rejects a wrong token with 401', async () => {
      const res = await login('wrong-token');
      expect(res.statusCode).toBe(401);
      expect(res.json().error).toBe('unauthorized');
    });

    it('rejects dispatcher endpoints without a session cookie', async () => {
      const res = await app.inject({ method: 'GET', url: '/api/dispatcher/incidents' });
      expect(res.statusCode).toBe(401);
    });

    it('accepts dispatcher endpoints with a valid session cookie', async () => {
      const cookie = await dispatcherCookie();
      const res = await app.inject({
        method: 'GET',
        url: '/api/dispatcher/incidents',
        headers: { cookie },
      });
      expect(res.statusCode).toBe(200);
      expect(res.json().incidents).toEqual([]);
    });

    it('logout clears the session cookie', async () => {
      const res = await app.inject({ method: 'POST', url: '/api/dispatcher/logout' });
      expect(res.statusCode).toBe(200);
      expect(String(res.headers['set-cookie'])).toContain('Max-Age=0');
    });
  });

  // --- Incident reporting + listing ---

  describe('incidents', () => {
    it('reports a new SOS incident', async () => {
      const id = await reportIncident();
      expect(id).toBeTruthy();
      const row = await store.getDispatcherIncident(id);
      expect(row).not.toBeNull();
      expect(row!.childName).toBe('Teszt Gyerek');
      expect(row!.status).toBe('active');
      expect(row!.lat).toBeCloseTo(47.4979);
    });

    it('lists all active incidents for the dispatcher', async () => {
      const cookie = await dispatcherCookie();
      await reportIncident({ childName: 'Első Gyerek' });
      await reportIncident({ childName: 'Második Gyerek', familyId: 'f_other' });

      const res = await app.inject({
        method: 'GET',
        url: '/api/dispatcher/incidents',
        headers: { cookie },
      });
      expect(res.statusCode).toBe(200);
      const incidents = res.json().incidents;
      expect(incidents).toHaveLength(2);
      expect(incidents[0].childName).toBe('Első Gyerek');
      expect(incidents[1].childName).toBe('Második Gyerek');
      expect(incidents[0]).toMatchObject({
        familyId: expect.any(String),
        lat: expect.any(Number),
        lon: expect.any(Number),
        status: 'active',
        severity: 'HIGH',
      });
    });

    it('filters incidents by status', async () => {
      const cookie = await dispatcherCookie();
      const id = await reportIncident();
      // Resolve it
      await app.inject({
        method: 'POST',
        url: `/api/dispatcher/incidents/${id}/resolve`,
        headers: { cookie },
      });
      await reportIncident({ childName: 'Aktív Gyerek' });

      const active = await app.inject({
        method: 'GET',
        url: '/api/dispatcher/incidents?status=active',
        headers: { cookie },
      });
      expect(active.json().incidents).toHaveLength(1);
      expect(active.json().incidents[0].childName).toBe('Aktív Gyerek');

      const resolved = await app.inject({
        method: 'GET',
        url: '/api/dispatcher/incidents?status=resolved',
        headers: { cookie },
      });
      expect(resolved.json().incidents).toHaveLength(1);
    });

    it('gets incident details with chat, reports and units', async () => {
      const cookie = await dispatcherCookie();
      const id = await reportIncident();

      const res = await app.inject({
        method: 'GET',
        url: `/api/dispatcher/incidents/${id}`,
        headers: { cookie },
      });
      expect(res.statusCode).toBe(200);
      expect(res.json().incident.id).toBe(id);
      expect(res.json().chat).toEqual([]);
      expect(res.json().witnessReports).toEqual([]);
      expect(res.json().units).toEqual([]);
    });

    it('answers 404 for an unknown incident', async () => {
      const cookie = await dispatcherCookie();
      const res = await app.inject({
        method: 'GET',
        url: '/api/dispatcher/incidents/nonexistent',
        headers: { cookie },
      });
      expect(res.statusCode).toBe(404);
      expect(res.json().error).toBe('incident_not_found');
    });

    it('resolves an incident', async () => {
      const cookie = await dispatcherCookie();
      const id = await reportIncident();
      const res = await app.inject({
        method: 'POST',
        url: `/api/dispatcher/incidents/${id}/resolve`,
        headers: { cookie },
      });
      expect(res.statusCode).toBe(200);
      const row = await store.getDispatcherIncident(id);
      expect(row!.status).toBe('resolved');
    });
  });

  // --- Witness reports ---

  describe('witness reports', () => {
    // A minimal valid JPEG header + some bytes
    const jpegBytes = Buffer.from([
      0xff, 0xd8, 0xff, 0xe0, 0x00, 0x10, 0x4a, 0x46, 0x49, 0x46, 0x00, 0x01,
      0x01, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00, 0xff, 0xd9,
    ]);

    function multipartBody(fields: Record<string, string>, photo?: Buffer, photoMime = 'image/jpeg') {
      const boundary = '----testboundary1234';
      const encoder = new TextEncoder();
      const chunks: Buffer[] = [];
      for (const [name, value] of Object.entries(fields)) {
        chunks.push(Buffer.from(`--${boundary}\r\nContent-Disposition: form-data; name="${name}"\r\n\r\n`, 'utf8'));
        chunks.push(Buffer.from(value, 'utf8'));
        chunks.push(Buffer.from('\r\n', 'utf8'));
      }
      if (photo) {
        chunks.push(Buffer.from(`--${boundary}\r\nContent-Disposition: form-data; name="photo"; filename="photo.jpg"\r\nContent-Type: ${photoMime}\r\n\r\n`, 'utf8'));
        chunks.push(photo);
        chunks.push(Buffer.from('\r\n', 'utf8'));
      }
      chunks.push(Buffer.from(`--${boundary}--\r\n`, 'utf8'));
      return { body: Buffer.concat(chunks), contentType: `multipart/form-data; boundary=${boundary}` };
    }

    it('accepts a witness report with photo', async () => {
      const { body, contentType } = multipartBody(
        { lat: '47.5', lon: '19.04', description: 'Láttam valamit' },
        jpegBytes,
      );
      const res = await app.inject({
        method: 'POST',
        url: '/api/witness/report',
        headers: { 'content-type': contentType },
        payload: body,
      });
      expect(res.statusCode).toBe(201);
      expect(res.json().ok).toBe(true);
      expect(res.json().reportId).toBeTruthy();

      const report = await store.getWitnessReport(res.json().reportId);
      expect(report).not.toBeNull();
      expect(report!.lat).toBeCloseTo(47.5);
      expect(report!.description).toBe('Láttam valamit');
    });

    it('links a witness report to an incident', async () => {
      const incidentId = await reportIncident();
      const { body, contentType } = multipartBody(
        { lat: '47.5', lon: '19.04', incidentId },
        jpegBytes,
      );
      const res = await app.inject({
        method: 'POST',
        url: '/api/witness/report',
        headers: { 'content-type': contentType },
        payload: body,
      });
      expect(res.statusCode).toBe(201);
      const report = await store.getWitnessReport(res.json().reportId);
      expect(report!.incidentId).toBe(incidentId);
    });

    it('rejects a report without a photo', async () => {
      const { body, contentType } = multipartBody({ lat: '47.5', lon: '19.04' });
      const res = await app.inject({
        method: 'POST',
        url: '/api/witness/report',
        headers: { 'content-type': contentType },
        payload: body,
      });
      expect(res.statusCode).toBe(400);
      expect(res.json().error).toBe('photo_required');
    });

    it('rejects a non-JPEG/PNG photo', async () => {
      const { body, contentType } = multipartBody(
        { lat: '47.5', lon: '19.04' },
        Buffer.from('GIF89a'),
        'image/gif',
      );
      const res = await app.inject({
        method: 'POST',
        url: '/api/witness/report',
        headers: { 'content-type': contentType },
        payload: body,
      });
      expect(res.statusCode).toBe(400);
      expect(res.json().error).toBe('invalid_photo_type');
    });

    it('rejects invalid coordinates', async () => {
      const { body, contentType } = multipartBody(
        { lat: '999', lon: '19.04' },
        jpegBytes,
      );
      const res = await app.inject({
        method: 'POST',
        url: '/api/witness/report',
        headers: { 'content-type': contentType },
        payload: body,
      });
      expect(res.statusCode).toBe(400);
      expect(res.json().error).toBe('invalid_lat');
    });

    it('serves the witness photo to the dispatcher', async () => {
      const cookie = await dispatcherCookie();
      const { body, contentType } = multipartBody(
        { lat: '47.5', lon: '19.04' },
        jpegBytes,
      );
      const report = await app.inject({
        method: 'POST',
        url: '/api/witness/report',
        headers: { 'content-type': contentType },
        payload: body,
      });
      const reportId = report.json().reportId;

      const photo = await app.inject({
        method: 'GET',
        url: `/api/witness/photo/${reportId}`,
        headers: { cookie },
      });
      expect(photo.statusCode).toBe(200);
      expect(photo.headers['content-type']).toBe('image/jpeg');
    });

    it('refuses the witness photo without a dispatcher session', async () => {
      const { body, contentType } = multipartBody(
        { lat: '47.5', lon: '19.04' },
        jpegBytes,
      );
      const report = await app.inject({
        method: 'POST',
        url: '/api/witness/report',
        headers: { 'content-type': contentType },
        payload: body,
      });
      const res = await app.inject({
        method: 'GET',
        url: `/api/witness/photo/${report.json().reportId}`,
      });
      expect(res.statusCode).toBe(401);
    });
  });

  // --- Chat ---

  describe('chat', () => {
    it('dispatcher sends a chat message to an incident', async () => {
      const cookie = await dispatcherCookie();
      const id = await reportIncident();
      const res = await app.inject({
        method: 'POST',
        url: `/api/dispatcher/incidents/${id}/chat`,
        headers: { cookie, 'content-type': 'application/json' },
        payload: { message: 'Rendőrség úton van', senderName: 'Diszpécser Anna' },
      });
      expect(res.statusCode).toBe(201);
      expect(res.json().ok).toBe(true);
    });

    it('dispatcher lists the incident chat', async () => {
      const cookie = await dispatcherCookie();
      const id = await reportIncident();
      await app.inject({
        method: 'POST',
        url: `/api/dispatcher/incidents/${id}/chat`,
        headers: { cookie, 'content-type': 'application/json' },
        payload: { message: 'Hívjon vissza', senderName: 'Diszpécser' },
      });

      const res = await app.inject({
        method: 'GET',
        url: `/api/dispatcher/incidents/${id}/chat`,
        headers: { cookie },
      });
      expect(res.statusCode).toBe(200);
      expect(res.json().messages).toHaveLength(1);
      expect(res.json().messages[0].message).toBe('Hívjon vissza');
      expect(res.json().messages[0].senderType).toBe('dispatcher');
    });

    it('witness sends a chat message to their report thread', async () => {
      // First create a witness report
      const jpegBytes = Buffer.from([0xff, 0xd8, 0xff, 0xd9]);
      const boundary = '----testboundary1234';
      const mpBody = Buffer.concat([
        Buffer.from(`--${boundary}\r\nContent-Disposition: form-data; name="lat"\r\n\r\n47.5\r\n`, 'utf8'),
        Buffer.from(`--${boundary}\r\nContent-Disposition: form-data; name="lon"\r\n\r\n19.04\r\n`, 'utf8'),
        Buffer.from(`--${boundary}\r\nContent-Disposition: form-data; name="photo"; filename="p.jpg"\r\nContent-Type: image/jpeg\r\n\r\n`, 'utf8'),
        jpegBytes,
        Buffer.from('\r\n', 'utf8'),
        Buffer.from(`--${boundary}--\r\n`, 'utf8'),
      ]);
      const report = await app.inject({
        method: 'POST',
        url: '/api/witness/report',
        headers: { 'content-type': `multipart/form-data; boundary=${boundary}` },
        payload: mpBody,
      });
      const reportId = report.json().reportId;

      // Witness sends a chat message
      const chat = await app.inject({
        method: 'POST',
        url: `/api/witness/chat/${reportId}`,
        headers: { 'content-type': 'application/json' },
        payload: { message: 'Még mindig itt vannak', senderName: 'Szemtanú Béla' },
      });
      expect(chat.statusCode).toBe(201);

      // Witness reads their thread
      const thread = await app.inject({
        method: 'GET',
        url: `/api/witness/chat/${reportId}`,
      });
      expect(thread.statusCode).toBe(200);
      expect(thread.json().messages).toHaveLength(1);
      expect(thread.json().messages[0].message).toBe('Még mindig itt vannak');
      expect(thread.json().messages[0].senderType).toBe('witness');
    });

    it('witness chat to unknown report answers 404', async () => {
      const res = await app.inject({
        method: 'POST',
        url: '/api/witness/chat/nonexistent',
        headers: { 'content-type': 'application/json' },
        payload: { message: 'hello' },
      });
      expect(res.statusCode).toBe(404);
      expect(res.json().error).toBe('report_not_found');
    });

    it('dispatcher chat to unknown incident answers 404', async () => {
      const cookie = await dispatcherCookie();
      const res = await app.inject({
        method: 'POST',
        url: '/api/dispatcher/incidents/nonexistent/chat',
        headers: { cookie, 'content-type': 'application/json' },
        payload: { message: 'hello' },
      });
      expect(res.statusCode).toBe(404);
    });

    it('rejects an empty chat message', async () => {
      const cookie = await dispatcherCookie();
      const id = await reportIncident();
      const res = await app.inject({
        method: 'POST',
        url: `/api/dispatcher/incidents/${id}/chat`,
        headers: { cookie, 'content-type': 'application/json' },
        payload: { message: '' },
      });
      expect(res.statusCode).toBe(400);
    });
  });

  // --- Unit dispatch ---

  describe('unit dispatch', () => {
    it('dispatches a police unit to an incident', async () => {
      const cookie = await dispatcherCookie();
      const id = await reportIncident();
      const res = await app.inject({
        method: 'POST',
        url: `/api/dispatcher/incidents/${id}/dispatch`,
        headers: { cookie, 'content-type': 'application/json' },
        payload: { unitType: 'police', unitCount: 2 },
      });
      expect(res.statusCode).toBe(201);
      expect(res.json().ok).toBe(true);
      expect(res.json().unitId).toBeTruthy();

      const unit = await store.getDispatchedUnit(res.json().unitId);
      expect(unit).not.toBeNull();
      expect(unit!.unitType).toBe('police');
      expect(unit!.unitCount).toBe(2);
      expect(unit!.status).toBe('dispatched');
      expect(unit!.incidentId).toBe(id);
    });

    it('dispatches an ambulance unit', async () => {
      const cookie = await dispatcherCookie();
      const id = await reportIncident();
      const res = await app.inject({
        method: 'POST',
        url: `/api/dispatcher/incidents/${id}/dispatch`,
        headers: { cookie, 'content-type': 'application/json' },
        payload: { unitType: 'ambulance', unitCount: 1 },
      });
      expect(res.statusCode).toBe(201);
      const unit = await store.getDispatchedUnit(res.json().unitId);
      expect(unit!.unitType).toBe('ambulance');
    });

    it('rejects an invalid unit type', async () => {
      const cookie = await dispatcherCookie();
      const id = await reportIncident();
      const res = await app.inject({
        method: 'POST',
        url: `/api/dispatcher/incidents/${id}/dispatch`,
        headers: { cookie, 'content-type': 'application/json' },
        payload: { unitType: 'firetruck', unitCount: 1 },
      });
      expect(res.statusCode).toBe(400);
    });

    it('lists all active units', async () => {
      const cookie = await dispatcherCookie();
      const id = await reportIncident();
      await app.inject({
        method: 'POST',
        url: `/api/dispatcher/incidents/${id}/dispatch`,
        headers: { cookie, 'content-type': 'application/json' },
        payload: { unitType: 'police', unitCount: 1 },
      });
      await app.inject({
        method: 'POST',
        url: `/api/dispatcher/incidents/${id}/dispatch`,
        headers: { cookie, 'content-type': 'application/json' },
        payload: { unitType: 'ambulance', unitCount: 1 },
      });

      const res = await app.inject({
        method: 'GET',
        url: '/api/dispatcher/units',
        headers: { cookie },
      });
      expect(res.statusCode).toBe(200);
      expect(res.json().units).toHaveLength(2);
    });

    it('updates a unit position (simulator)', async () => {
      const cookie = await dispatcherCookie();
      const id = await reportIncident();
      const dispatch = await app.inject({
        method: 'POST',
        url: `/api/dispatcher/incidents/${id}/dispatch`,
        headers: { cookie, 'content-type': 'application/json' },
        payload: { unitType: 'police', unitCount: 1 },
      });
      const unitId = dispatch.json().unitId;

      const res = await app.inject({
        method: 'POST',
        url: `/api/dispatcher/units/${unitId}/position`,
        headers: { cookie, 'content-type': 'application/json' },
        payload: { lat: 47.5, lon: 19.05, status: 'on_scene' },
      });
      expect(res.statusCode).toBe(200);

      const unit = await store.getDispatchedUnit(unitId);
      expect(unit!.lat).toBeCloseTo(47.5);
      expect(unit!.lon).toBeCloseTo(19.05);
      expect(unit!.status).toBe('on_scene');
    });

    it('returned units are not listed as active', async () => {
      const cookie = await dispatcherCookie();
      const id = await reportIncident();
      const dispatch = await app.inject({
        method: 'POST',
        url: `/api/dispatcher/incidents/${id}/dispatch`,
        headers: { cookie, 'content-type': 'application/json' },
        payload: { unitType: 'police', unitCount: 1 },
      });
      const unitId = dispatch.json().unitId;
      await app.inject({
        method: 'POST',
        url: `/api/dispatcher/units/${unitId}/position`,
        headers: { cookie, 'content-type': 'application/json' },
        payload: { status: 'returned' },
      });

      const res = await app.inject({
        method: 'GET',
        url: '/api/dispatcher/units',
        headers: { cookie },
      });
      expect(res.json().units).toHaveLength(0);
    });

    it('dispatch to unknown incident answers 404', async () => {
      const cookie = await dispatcherCookie();
      const res = await app.inject({
        method: 'POST',
        url: '/api/dispatcher/incidents/nonexistent/dispatch',
        headers: { cookie, 'content-type': 'application/json' },
        payload: { unitType: 'police', unitCount: 1 },
      });
      expect(res.statusCode).toBe(404);
    });

    it('dispatch without auth answers 401', async () => {
      const id = await reportIncident();
      const res = await app.inject({
        method: 'POST',
        url: `/api/dispatcher/incidents/${id}/dispatch`,
        headers: { 'content-type': 'application/json' },
        payload: { unitType: 'police', unitCount: 1 },
      });
      expect(res.statusCode).toBe(401);
    });
  });

  // --- Incident detail includes witness reports and units ---

  describe('incident detail aggregation', () => {
    it('includes witness reports and units in the incident detail', async () => {
      const cookie = await dispatcherCookie();
      const id = await reportIncident();

      // Add a witness report linked to this incident
      const jpegBytes = Buffer.from([0xff, 0xd8, 0xff, 0xd9]);
      const boundary = '----testboundary1234';
      const mpBody = Buffer.concat([
        Buffer.from(`--${boundary}\r\nContent-Disposition: form-data; name="lat"\r\n\r\n47.5\r\n`, 'utf8'),
        Buffer.from(`--${boundary}\r\nContent-Disposition: form-data; name="lon"\r\n\r\n19.04\r\n`, 'utf8'),
        Buffer.from(`--${boundary}\r\nContent-Disposition: form-data; name="incidentId"\r\n\r\n${id}\r\n`, 'utf8'),
        Buffer.from(`--${boundary}\r\nContent-Disposition: form-data; name="photo"; filename="p.jpg"\r\nContent-Type: image/jpeg\r\n\r\n`, 'utf8'),
        jpegBytes,
        Buffer.from('\r\n', 'utf8'),
        Buffer.from(`--${boundary}--\r\n`, 'utf8'),
      ]);
      await app.inject({
        method: 'POST',
        url: '/api/witness/report',
        headers: { 'content-type': `multipart/form-data; boundary=${boundary}` },
        payload: mpBody,
      });

      // Dispatch a unit
      await app.inject({
        method: 'POST',
        url: `/api/dispatcher/incidents/${id}/dispatch`,
        headers: { cookie, 'content-type': 'application/json' },
        payload: { unitType: 'police', unitCount: 2 },
      });

      // Send a chat message
      await app.inject({
        method: 'POST',
        url: `/api/dispatcher/incidents/${id}/chat`,
        headers: { cookie, 'content-type': 'application/json' },
        payload: { message: 'Egységek a helyszínen' },
      });

      const detail = await app.inject({
        method: 'GET',
        url: `/api/dispatcher/incidents/${id}`,
        headers: { cookie },
      });
      expect(detail.statusCode).toBe(200);
      expect(detail.json().witnessReports).toHaveLength(1);
      expect(detail.json().units).toHaveLength(1);
      expect(detail.json().chat).toHaveLength(1);
      expect(detail.json().units[0].unitType).toBe('police');
      expect(detail.json().units[0].unitCount).toBe(2);
    });
  });
});

import { existsSync, mkdtempSync, readdirSync, rmSync, utimesSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import type { FastifyInstance } from 'fastify';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { buildApp } from '../src/api/http-routes.js';
import { RecordingPushSender } from '../src/notifications/push-notifications.js';
import { loadConfig } from '../src/server-config.js';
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

  async function build(token: string | null = DISPATCHER_TOKEN, extra: { witnessPhotosMaxBytes?: number } = {}) {
    await app?.close();
    store = new MemoryStore();
    app = await buildApp({
      store,
      push: new RecordingPushSender(),
      rateLimitPerMinute: 10_000,
      dispatcherToken: token ?? undefined,
      witnessPhotosDir: dir,
      ...extra,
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

  /** Report a demo SOS incident (dispatcher session since 1.20.0), returns the incident id. */
  async function reportIncident(overrides: Record<string, unknown> = {}): Promise<string> {
    const cookie = await dispatcherCookie();
    const res = await app.inject({
      method: 'POST',
      url: '/api/dispatcher/incidents/report',
      headers: { 'content-type': 'application/json', cookie },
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

  /** An incident the demo organization already took: answering and closing need that (1.23.0). */
  async function takenIncident(): Promise<string> {
    const id = await reportIncident();
    const res = await app.inject({ method: 'POST', url: `/api/dispatcher/incidents/${id}/take`, headers: { cookie: await dispatcherCookie() } });
    expect(res.statusCode).toBe(200);
    return id;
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

  describe('public surface (1.20.0)', () => {
    it('refuses incident reports without a dispatcher session', async () => {
      const res = await app.inject({
        method: 'POST',
        url: '/api/dispatcher/incidents/report',
        headers: { 'content-type': 'application/json' },
        payload: { familyId: 'f_x', childName: 'X', lat: 47.5, lon: 19 },
      });
      expect(res.statusCode).toBe(401);
    });

    it('has no witness or POI endpoints while the dispatcher is off', async () => {
      await build(null);
      expect((await app.inject({ method: 'GET', url: '/api/pois' })).statusCode).toBe(404);
      expect((await app.inject({ method: 'GET', url: '/api/witness/chat/r1' })).statusCode).toBe(404);
      expect((await app.inject({
        method: 'POST', url: '/api/witness/chat/r1', headers: { 'content-type': 'application/json' }, payload: { message: 'hi' },
      })).statusCode).toBe(404);
      expect((await app.inject({
        method: 'POST', url: '/api/witness/report', headers: { 'content-type': 'multipart/form-data; boundary=x' }, payload: '--x--\r\n',
      })).statusCode).toBeOneOf([404, 415]); // 415: no multipart parser without the dispatcher
    });
  });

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
      const id = await takenIncident();
      // Resolve it
      await app.inject({
        method: 'POST',
        url: `/api/dispatcher/incidents/${id}/resolve`,
        headers: { cookie },
        payload: { reason: 'SAFE' },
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

    it('gets incident details with chat and reports (no units since 2026-12-21)', async () => {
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
      expect(res.json().units).toBeUndefined();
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
      const id = await takenIncident();
      const res = await app.inject({
        method: 'POST',
        url: `/api/dispatcher/incidents/${id}/resolve`,
        headers: { cookie },
        payload: { reason: 'SAFE' },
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

    /** A witness reports to an open case; every build() starts with an empty store. */
    const openCase = () =>
      store.insertDispatcherIncident({
        id: 'open-case', familyId: 'f_open', childName: 'Teszt', lat: 47.5, lon: 19, accuracy: null,
        severity: 'HIGH', status: 'active', createdAt: Date.now(), updatedAt: Date.now(),
      });
    beforeEach(openCase);

    function multipartBody(given: Record<string, string>, photo?: Buffer, photoMime = 'image/jpeg') {
      const fields: Record<string, string> = { incidentId: 'open-case', ...given };
      const boundary = '----testboundary1234';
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

    const send = (ip = '203.0.113.1', photo = jpegBytes) => {
      const { body, contentType } = multipartBody({ lat: '47.5', lon: '19.04' }, photo);
      return app.inject({
        method: 'POST', url: '/api/witness/report', headers: { 'content-type': contentType, 'cf-connecting-ip': ip }, payload: body,
      });
    };

    it('limits each visitor behind the tunnel separately', async () => {
      for (let i = 0; i < 5; i++) expect((await send('203.0.113.1')).statusCode).toBe(201);
      expect((await send('203.0.113.1')).statusCode).toBe(429);
      expect((await send('203.0.113.2')).statusCode).toBe(201);
    });

    it('limits the chat routes per visitor too', async () => {
      const id = (await send()).json().reportId;
      const chat = (method: 'GET' | 'POST', ip: string) => app.inject({
        method, url: `/api/witness/chat/${id}`, headers: { 'cf-connecting-ip': ip }, ...(method === 'POST' ? { payload: { message: 'x' } } : {}),
      });
      for (const [method, max, ok] of [['POST', 10, 201], ['GET', 120, 200]] as const) {
        for (let i = 0; i < max; i++) expect((await chat(method, '203.0.113.1')).statusCode).toBe(ok);
        expect((await chat(method, '203.0.113.1')).statusCode).toBe(429);
        expect((await chat(method, '203.0.113.2')).statusCode).toBe(ok);
      }
    });

    it('refuses a photo over the total size cap, also for parallel uploads', async () => {
      await build(DISPATCHER_TOKEN, { witnessPhotosMaxBytes: 2 * 4096 });
      await openCase();
      const codes = (await Promise.all([1, 2, 3, 4].map((n) => send(`203.0.113.${n}`)))).map((x) => x.statusCode);
      expect(codes.sort()).toEqual([201, 201, 507, 507]);
      expect(readdirSync(dir)).toHaveLength(2);
      expect(await store.listWitnessReports()).toHaveLength(2);
      // Purging makes room again.
      expect(await app.purgeWitnessReports(Date.now() + 1000)).toBe(2);
      expect((await send('203.0.113.9')).statusCode).toBe(201);
    });

    it('refuses a photo when the disk is nearly full', async () => {
      process.env.SF_MIN_FREE_BYTES = String(Number.MAX_SAFE_INTEGER);
      try {
        await build();
        await openCase();
        const res = await send();
        expect(res.statusCode).toBe(507);
        expect(res.json().error).toBe('insufficient_storage');
        expect(readdirSync(dir)).toEqual([]);
      } finally {
        delete process.env.SF_MIN_FREE_BYTES;
      }
    });

    it('purges old reports with photo and chat, keeps new ones, seeded ones and demo photos', async () => {
      const oldId = (await send()).json().reportId;
      await app.inject({ method: 'POST', url: `/api/witness/chat/${oldId}`, payload: { message: 'x' } });
      const old = (await store.getWitnessReport(oldId))!;
      await store.insertWitnessReport({ ...old, createdAt: 1000 });
      const newId = (await send()).json().reportId;
      const seeded = join(dir, 'demo-1.jpg');
      const orphan = join(dir, '00000000-0000-4000-8000-000000000000.jpg');
      for (const f of [seeded, orphan]) {
        writeFileSync(f, 'x');
        utimesSync(f, 1, 1);
      }
      await store.insertWitnessReport({ ...old, id: 'w-demo', photoPath: seeded, createdAt: 1000 });

      expect(await app.purgeWitnessReports(2000)).toBe(1);
      expect(await store.getWitnessReport(oldId)).toBeNull();
      expect(await store.listWitnessChat(oldId)).toEqual([]);
      expect(existsSync(old.photoPath)).toBe(false);
      expect(existsSync(orphan)).toBe(false);
      expect(existsSync(seeded)).toBe(true);
      expect(await store.getWitnessReport('w-demo')).not.toBeNull();
      expect(existsSync((await store.getWitnessReport(newId))!.photoPath)).toBe(true);
    });

    it('keeps reports for 72 hours by default, as the witness page promises', () => {
      expect(loadConfig({}).witnessRetentionHours).toBe(72);
      expect(loadConfig({ SF_WITNESS_RETENTION_HOURS: '24' }).witnessRetentionHours).toBe(24);
    });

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

    it('refuses a photo over 10 MB', async () => {
      const { body, contentType } = multipartBody({ lat: '47.5', lon: '19.04' }, Buffer.alloc(10 * 1024 * 1024 + 1));
      const res = await app.inject({
        method: 'POST',
        url: '/api/witness/report',
        headers: { 'content-type': contentType },
        payload: body,
      });
      expect(res.statusCode).toBe(413);
      expect(res.json().error).toBe('photo_too_large');
    });

    it('refuses a report without an open case', async () => {
      const closed = await reportIncident();
      await store.updateDispatcherIncident(closed, { status: 'resolved' });
      for (const incidentId of ['', closed, 'no-such-case']) {
        const { body, contentType } = multipartBody({ lat: '47.5', lon: '19.04', incidentId }, jpegBytes);
        const res = await app.inject({
          method: 'POST', url: '/api/witness/report', headers: { 'content-type': contentType }, payload: body,
        });
        expect(res.statusCode).toBe(404);
      }
      expect(await store.listWitnessReports()).toEqual([]);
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
      const id = await takenIncident();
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
      const id = await takenIncident();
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
      const incidentId = await reportIncident();
      const mpBody = Buffer.concat([
        Buffer.from(`--${boundary}\r\nContent-Disposition: form-data; name="incidentId"\r\n\r\n${incidentId}\r\n`, 'utf8'),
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
      const id = await takenIncident();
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

  // --- Unit dispatch was removed (owner's decision 2026-12-21) ---

  describe('unit dispatch removed', () => {
    it('has no dispatch or units routes', async () => {
      const cookie = await dispatcherCookie();
      const id = await reportIncident();
      const res = await app.inject({
        method: 'POST',
        url: `/api/dispatcher/incidents/${id}/dispatch`,
        headers: { cookie, 'content-type': 'application/json' },
        payload: { unitType: 'police', unitCount: 1 },
      });
      expect(res.statusCode).toBe(404);
      for (const url of ['/api/dispatcher/units', '/api/dispatcher/units/police-1', `/api/dispatcher/incidents/${id}/units`]) {
        expect((await app.inject({ method: 'GET', url, headers: { cookie } })).statusCode).toBe(404);
      }
    });
  });

  describe('incident detail aggregation', () => {
    it('includes witness reports and chat in the incident detail', async () => {
      const cookie = await dispatcherCookie();
      const id = await takenIncident();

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

      // Send a chat message
      await app.inject({
        method: 'POST',
        url: `/api/dispatcher/incidents/${id}/chat`,
        headers: { cookie, 'content-type': 'application/json' },
        payload: { message: 'Látom a helyzetet' },
      });

      const detail = await app.inject({
        method: 'GET',
        url: `/api/dispatcher/incidents/${id}`,
        headers: { cookie },
      });
      expect(detail.statusCode).toBe(200);
      expect(detail.json().witnessReports).toHaveLength(1);
      expect(detail.json().chat).toHaveLength(1);
    });
  });
});

// Tests for the dispatcher demo's public POI endpoint (GET /api/pois) and for the committed
// real-data file data/hu-pois.geojson (fetched from OpenStreetMap by scripts/fetch-hu-pois.ts).
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import type { FastifyInstance } from 'fastify';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { buildApp } from '../src/api/http-routes.js';
import {
  countByType,
  createPoiLoader,
  filterPois,
  parseBbox,
  parsePoiType,
  validatePoiDocument,
  type PoiDocument,
  type PoiFeature,
} from '../src/api/poi-service.js';
import { distanceM, normalizeName, toFeatures, typeOf, type OsmElement } from '../scripts/fetch-hu-pois.js';
import { MemoryStore } from '../src/database/in-memory-store.js';
import { RecordingPushSender } from '../src/notifications/push-notifications.js';

const feature = (name: string, type: 'hospital' | 'police' | 'ambulance', lon: number, lat: number, extra: Record<string, unknown> = {}): PoiFeature => ({
  type: 'Feature',
  geometry: { type: 'Point', coordinates: [lon, lat] },
  properties: { name, type, ...extra },
});

/** A small hand-written fixture: three POIs in Budapest, one in Pécs, one in Győr. */
const FIXTURE: PoiDocument = {
  type: 'FeatureCollection',
  metadata: { source: 'test fixture', counts: { hospital: 2, police: 2, ambulance: 1, total: 5 } },
  features: [
    feature('Szent Imre Kórház', 'hospital', 19.0522, 47.4811, { address: '1115 Budapest, Tétényi út 12-16', phone: '+36 1 464 8600' }),
    feature('Pécsi Klinika', 'hospital', 18.2313, 46.0727),
    feature('BRFK Központi Rendőrörs', 'police', 19.0422, 47.4979, { address: '1139 Budapest, Teve utca 4-6' }),
    feature('Győri Rendőrörs', 'police', 17.6318, 47.6815),
    feature('Budai mentőállomás', 'ambulance', 19.0349, 47.4887, { operator: 'Országos Mentőszolgálat' }),
  ],
};

const BUDAPEST_BBOX = '18.9,47.4,19.3,47.6';

describe('fetch script cleaning rules', () => {
  it('maps the OSM tags to the three dispatcher types', () => {
    expect(typeOf({ amenity: 'hospital' })).toBe('hospital');
    expect(typeOf({ amenity: 'police' })).toBe('police');
    expect(typeOf({ amenity: 'ambulance_station' })).toBe('ambulance');
    expect(typeOf({ emergency: 'ambulance_station' })).toBe('ambulance');
    expect(typeOf({ amenity: 'pharmacy' })).toBeUndefined();
    expect(typeOf({})).toBeUndefined();
  });

  it('normalizes names: whitespace, trailing punctuation, unicode', () => {
    expect(normalizeName('  Szent   Imre  Kórház ')).toBe('Szent Imre Kórház');
    expect(normalizeName('Szent Imre Kórház,')).toBe('Szent Imre Kórház');
    expect(normalizeName('Szent Imre Kórház -')).toBe('Szent Imre Kórház');
    // "Kórház" vs "Hospital"-style case differences collapse in the dedupe key (lowercased there).
    expect(normalizeName('KÓRHÁZ').toLowerCase()).toBe(normalizeName('kórház').toLowerCase());
  });

  it('drops nameless POIs and merges duplicates within 75 m, keeping the richer entry', () => {
    const elements: OsmElement[] = [
      { type: 'node', id: 1, lat: 47.4811, lon: 19.0522, tags: { amenity: 'hospital', name: 'Szent Imre Kórház' } },
      // same place mapped as a way 30 m away, but with a phone and an address
      {
        type: 'way',
        id: 2,
        center: { lat: 47.4814, lon: 19.0525 },
        tags: { amenity: 'hospital', name: 'Szent Imre  Kórház', phone: '+36 1 464 8600', 'addr:city': 'Budapest', 'addr:street': 'Tétényi út', 'addr:housenumber': '12-16', 'addr:postcode': '1115' },
      },
      // the same name in another city is NOT a duplicate
      { type: 'node', id: 3, lat: 46.0727, lon: 18.2313, tags: { amenity: 'hospital', name: 'Szent Imre Kórház' } },
      { type: 'node', id: 4, lat: 47.5, lon: 19.05, tags: { amenity: 'police' } }, // no name
      { type: 'node', id: 5, lat: 47.5, lon: 19.05, tags: { amenity: 'pharmacy', name: 'Gyógyszertár' } }, // not ours
    ];
    const { features, dropped } = toFeatures(elements);
    expect(dropped.nameless).toBe(1);
    expect(dropped.duplicates).toBe(1);
    expect(features).toHaveLength(2);
    const budapest = features.find((f) => f.geometry.coordinates[0] > 19)!;
    expect(budapest.properties.phone).toBe('+36 1 464 8600');
    expect(budapest.properties.address).toBe('1115 Budapest, Tétényi út 12-16');
    expect(budapest.properties.name).toBe('Szent Imre Kórház');
  });

  it('computes real distances for the dedupe radius', () => {
    expect(distanceM(47.4811, 19.0522, 47.4811, 19.0522)).toBe(0);
    expect(distanceM(47.4811, 19.0522, 47.4814, 19.0525)).toBeLessThan(75);
    expect(distanceM(47.4811, 19.0522, 46.0727, 18.2313)).toBeGreaterThan(100_000);
  });
});

describe('poi-service query parsing', () => {
  it('parses ?type=', () => {
    expect(parsePoiType(undefined)).toBe('all');
    expect(parsePoiType('all')).toBe('all');
    expect(parsePoiType('hospital')).toBe('hospital');
    expect(parsePoiType('police')).toBe('police');
    expect(parsePoiType('ambulance')).toBe('ambulance');
    expect(parsePoiType('bogus')).toBeNull();
    expect(parsePoiType('HOSPITAL')).toBeNull();
    expect(parsePoiType(5)).toBeNull();
  });

  it('parses ?bbox=minLon,minLat,maxLon,maxLat', () => {
    expect(parseBbox(undefined)).toBeUndefined();
    expect(parseBbox('18.9,47.4,19.3,47.6')).toEqual([18.9, 47.4, 19.3, 47.6]);
    expect(parseBbox('18.9,47.4,19.3')).toBeNull();
    expect(parseBbox('a,b,c,d')).toBeNull();
    expect(parseBbox('19.3,47.4,18.9,47.6')).toBeNull(); // minLon >= maxLon
    expect(parseBbox('18.9,47.6,19.3,47.4')).toBeNull(); // minLat >= maxLat
    expect(parseBbox('-200,47.4,19.3,47.6')).toBeNull(); // out of range
    expect(parseBbox('18.9,47.4,19.3,95')).toBeNull();
    expect(parseBbox(42)).toBeNull();
  });

  it('filters by type and bounding box', () => {
    const bbox = parseBbox(BUDAPEST_BBOX)!;
    expect(filterPois(FIXTURE.features, { type: 'all' })).toHaveLength(5);
    expect(filterPois(FIXTURE.features, { type: 'hospital' })).toHaveLength(2);
    expect(filterPois(FIXTURE.features, { type: 'all', bbox })).toHaveLength(3);
    const hospitalsInBox = filterPois(FIXTURE.features, { type: 'hospital', bbox });
    expect(hospitalsInBox).toHaveLength(1);
    expect(hospitalsInBox[0]?.properties.name).toBe('Szent Imre Kórház');
    expect(filterPois(FIXTURE.features, { type: 'ambulance', bbox: [16, 45, 17, 46] })).toHaveLength(0);
    expect(countByType(filterPois(FIXTURE.features, { type: 'all', bbox }))).toEqual({ hospital: 1, police: 1, ambulance: 1, total: 3 });
  });

  it('validates a document and rejects broken ones', () => {
    expect(validatePoiDocument(FIXTURE).features).toHaveLength(5);
    expect(() => validatePoiDocument(null)).toThrow();
    expect(() => validatePoiDocument({ type: 'FeatureCollection' })).toThrow();
    expect(() => validatePoiDocument({ type: 'FeatureCollection', features: [{ type: 'Feature', geometry: { type: 'Point', coordinates: [19, 47] }, properties: { name: 'X', type: 'spaceport' } }] })).toThrow();
    expect(() => validatePoiDocument({ type: 'FeatureCollection', features: [{ type: 'Feature', geometry: { type: 'Point', coordinates: [19] }, properties: { name: 'X', type: 'hospital' } }] })).toThrow();
    expect(() => validatePoiDocument({ type: 'FeatureCollection', features: [{ type: 'Feature', geometry: { type: 'Point', coordinates: [19, 47] }, properties: { type: 'hospital' } }] })).toThrow();
  });
});

describe('poi loader cache', () => {
  let dir: string;
  beforeEach(() => {
    dir = mkdtempSync(join(tmpdir(), 'sf-pois-'));
  });
  afterEach(() => {
    rmSync(dir, { recursive: true, force: true });
  });

  it('returns null for a missing file and serves a valid one, re-reading on change', async () => {
    const path = join(dir, 'hu-pois.geojson');
    const load = createPoiLoader(path);
    expect(await load()).toBeNull();

    writeFileSync(path, JSON.stringify(FIXTURE));
    const first = await load();
    expect(first?.features).toHaveLength(5);

    // Same loader instance: an unchanged file comes from the cache, a changed one is re-read.
    expect(await load()).toBe(first);
    const smaller: PoiDocument = { type: 'FeatureCollection', features: [FIXTURE.features[0]!] };
    writeFileSync(path, JSON.stringify(smaller));
    const second = await load();
    expect(second?.features).toHaveLength(1);

    // A corrupt file fails closed (null), it does not throw into the route.
    writeFileSync(path, 'not json');
    expect(await load()).toBeNull();
  });
});

describe('GET /api/pois', () => {
  let dir: string;
  let app: FastifyInstance | null = null;

  async function start(poiDataFile?: string): Promise<FastifyInstance> {
    const a = await buildApp({
      store: new MemoryStore(),
      push: new RecordingPushSender(),
      rateLimitPerMinute: 10_000,
      dispatcherToken: 'test-dispatcher-token-0123456789abcdef',
      ...(poiDataFile ? { poiDataFile } : {}),
    });
    app = a;
    return a;
  }

  beforeEach(() => {
    dir = mkdtempSync(join(tmpdir(), 'sf-pois-api-'));
    writeFileSync(join(dir, 'fixture.geojson'), JSON.stringify(FIXTURE));
  });

  afterEach(async () => {
    if (app) await app.close();
    app = null;
    rmSync(dir, { recursive: true, force: true });
  });

  it('serves every POI as GeoJSON without any authentication', async () => {
    const a = await start(join(dir, 'fixture.geojson'));
    const res = await a.inject({ method: 'GET', url: '/api/pois' });
    expect(res.statusCode).toBe(200);
    expect(res.headers['content-type']).toContain('application/json');
    const body = res.json();
    expect(body.type).toBe('FeatureCollection');
    expect(body.features).toHaveLength(5);
    expect(body.metadata.servedCounts).toEqual({ hospital: 2, police: 2, ambulance: 1, total: 5 });
    expect(body.metadata.filter).toEqual({ type: 'all', bbox: null });
    expect(body.features[0].geometry.type).toBe('Point');
    expect(body.features[0].properties.name).toBeTruthy();
  });

  it('filters by ?type=', async () => {
    const a = await start(join(dir, 'fixture.geojson'));
    for (const [type, n] of [['hospital', 2], ['police', 2], ['ambulance', 1], ['all', 5]] as const) {
      const res = await a.inject({ method: 'GET', url: `/api/pois?type=${type}` });
      expect(res.statusCode).toBe(200);
      const body = res.json();
      expect(body.features).toHaveLength(n);
      expect(body.metadata.servedCounts.total).toBe(n);
      for (const f of body.features) {
        if (type !== 'all') expect(f.properties.type).toBe(type);
      }
    }
  });

  it('rejects an unknown ?type= with 400', async () => {
    const a = await start(join(dir, 'fixture.geojson'));
    const res = await a.inject({ method: 'GET', url: '/api/pois?type=spaceport' });
    expect(res.statusCode).toBe(400);
    expect(res.json()).toEqual({ error: 'invalid_type' });
  });

  it('filters by ?bbox= and combines it with ?type=', async () => {
    const a = await start(join(dir, 'fixture.geojson'));
    const res = await a.inject({ method: 'GET', url: `/api/pois?bbox=${BUDAPEST_BBOX}` });
    expect(res.statusCode).toBe(200);
    expect(res.json().features).toHaveLength(3);

    const combined = await a.inject({ method: 'GET', url: `/api/pois?type=police&bbox=${BUDAPEST_BBOX}` });
    expect(combined.json().features).toHaveLength(1);
    expect(combined.json().features[0].properties.name).toBe('BRFK Központi Rendőrörs');

    const empty = await a.inject({ method: 'GET', url: '/api/pois?bbox=16,45,17,46' });
    expect(empty.statusCode).toBe(200);
    expect(empty.json().features).toHaveLength(0);
    expect(empty.json().metadata.servedCounts.total).toBe(0);
  });

  it('rejects a malformed ?bbox= with 400', async () => {
    const a = await start(join(dir, 'fixture.geojson'));
    for (const bad of ['1,2,3', 'a,b,c,d', '19.3,47.4,18.9,47.6', '18.9,47.4,19.3,95']) {
      const res = await a.inject({ method: 'GET', url: `/api/pois?bbox=${bad}` });
      expect(res.statusCode).toBe(400);
      expect(res.json()).toEqual({ error: 'invalid_bbox' });
    }
  });

  it('answers 404 when the data file is missing', async () => {
    const a = await start(join(dir, 'no-such-file.geojson'));
    const res = await a.inject({ method: 'GET', url: '/api/pois' });
    expect(res.statusCode).toBe(404);
    expect(res.json()).toEqual({ error: 'no_poi_data' });
  });

  it('supports ETag revalidation (304 on an unchanged answer)', async () => {
    const a = await start(join(dir, 'fixture.geojson'));
    const first = await a.inject({ method: 'GET', url: '/api/pois?type=police' });
    expect(first.statusCode).toBe(200);
    const etag = first.headers['etag'];
    expect(etag).toBeTruthy();
    expect(first.headers['cache-control']).toBe('public, max-age=300');
    const second = await a.inject({ method: 'GET', url: '/api/pois?type=police', headers: { 'if-none-match': etag as string } });
    expect(second.statusCode).toBe(304);
    expect(second.body).toBe('');
    // A different query is a different answer, not a 304.
    const other = await a.inject({ method: 'GET', url: '/api/pois?type=hospital', headers: { 'if-none-match': etag as string } });
    expect(other.statusCode).toBe(200);
  });

  it('serves the committed real data file through the default path', async () => {
    // No poiDataFile override: the route must find data/hu-pois.geojson next to the backend root.
    const a = await start();
    const res = await a.inject({ method: 'GET', url: '/api/pois' });
    expect(res.statusCode).toBe(200);
    const body = res.json();
    expect(body.features.length).toBeGreaterThan(500);
    expect(body.metadata.source).toContain('OpenStreetMap');
  });
});

describe('the committed data/hu-pois.geojson (real OpenStreetMap data)', () => {
  const path = join(dirname(fileURLToPath(import.meta.url)), '..', 'data', 'hu-pois.geojson');

  it('is a valid POI FeatureCollection with several hundred real POIs', async () => {
    const load = createPoiLoader(path);
    const doc = await load();
    expect(doc).not.toBeNull();
    const features = doc!.features;
    expect(features.length).toBeGreaterThan(500);

    const counts = countByType(features);
    expect(counts.hospital).toBeGreaterThan(100);
    expect(counts.police).toBeGreaterThan(100);
    expect(counts.ambulance).toBeGreaterThan(50);
    // The file's own metadata agrees with its features.
    expect(doc!.metadata?.counts).toMatchObject({ total: features.length, hospital: counts.hospital, police: counts.police, ambulance: counts.ambulance });

    for (const f of features) {
      expect(f.properties.name.length).toBeGreaterThan(0);
      const [lon, lat] = f.geometry.coordinates;
      // Hungary's rough extent — a coordinate outside it means the area query leaked.
      expect(lon).toBeGreaterThan(15.5);
      expect(lon).toBeLessThan(23.5);
      expect(lat).toBeGreaterThan(45.5);
      expect(lat).toBeLessThan(49);
    }
  });

  it('has no duplicate name+type pairs left within the 75 m dedupe radius', async () => {
    const doc = await createPoiLoader(path)();
    const byKey = new Map<string, PoiFeature[]>();
    for (const f of doc!.features) {
      const key = `${f.properties.type}|${f.properties.name.toLowerCase()}`;
      byKey.set(key, [...(byKey.get(key) ?? []), f]);
    }
    for (const [key, group] of byKey) {
      for (let i = 0; i < group.length; i++) {
        for (let j = i + 1; j < group.length; j++) {
          const a = group[i]!.geometry.coordinates;
          const b = group[j]!.geometry.coordinates;
          expect(distanceM(a[1], a[0], b[1], b[0]), `duplicate left in the file: ${key}`).toBeGreaterThanOrEqual(75);
        }
      }
    }
  });

  it('carries useful contact data: addresses and phone numbers on many POIs', async () => {
    const doc = await createPoiLoader(path)();
    const features = doc!.features;
    const withAddress = features.filter((f) => f.properties.address).length;
    const withPhone = features.filter((f) => f.properties.phone).length;
    expect(withAddress).toBeGreaterThan(200);
    expect(withPhone).toBeGreaterThan(50);
    // Spot-check a well-known real place: the national ambulance service operates in Budapest.
    const oms = features.filter((f) => f.properties.operator === 'Országos Mentőszolgálat');
    expect(oms.length).toBeGreaterThan(0);
  });
});

import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  HUNGARIAN_CITIES,
  SimulatedUnitsEngine,
  createDemoIncident,
  destinationPoint,
  dispatchUnits,
  fallbackBaseStations,
  getActiveUnits,
  getUnitsForIncident,
  getUnitStatus,
  haversineKm,
  parsePoiGeoJson,
  simulatedUnitsEngine,
  toDispatcherRowStatus,
  type LatLon,
} from '../src/dispatcher/simulated-units.js';

/** Deterministic PRNG for reproducible routes/traffic. */
function mulberry32(seed: number): () => number {
  let a = seed >>> 0;
  return () => {
    a = (a + 0x6d2b79f5) >>> 0;
    let t = a;
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

/** random = 0.5: straight-line route (zero waypoint offset), no traffic, mid speeds/dwell. */
const CALM = () => 0.5;

const BUDAPEST_POLICE = { lat: 47.4979 + 0.018, lon: 19.0402 + 0.026 };

function makeEngine(overrides: ConstructorParameters<typeof SimulatedUnitsEngine>[0] = {}) {
  return new SimulatedUnitsEngine({
    now: () => Date.now(),
    random: CALM,
    logger: () => {},
    poiFilePath: null,
    ...overrides,
  });
}

/** Advances fake time 2 s at a time until predicate() holds; returns whether it did. */
function advanceUntil(predicate: () => boolean, maxTicks = 400): boolean {
  for (let i = 0; i < maxTicks; i++) {
    if (predicate()) return true;
    vi.advanceTimersByTime(2000);
  }
  return predicate();
}

describe('simulated units engine', () => {
  beforeEach(() => {
    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval', 'Date'] });
  });

  afterEach(() => {
    simulatedUnitsEngine.reset();
    vi.useRealTimers();
  });

  describe('spawn', () => {
    it('dispatches units from the base nearest to the incident', () => {
      const engine = makeEngine();
      const incident = destinationPoint(BUDAPEST_POLICE, 90, 1); // 1 km east of the base
      const units = engine.dispatchUnits('inc-1', incident.lat, incident.lon, 'police', 2);

      expect(units).toHaveLength(2);
      for (const u of units) {
        expect(u.type).toBe('police');
        expect(u.status).toBe('en_route');
        expect(u.targetIncidentId).toBe('inc-1');
        expect(u.speedKmh).toBeGreaterThanOrEqual(50);
        expect(u.speedKmh).toBeLessThanOrEqual(80);
        expect(u.heading).toBeGreaterThanOrEqual(0);
        expect(u.heading).toBeLessThanOrEqual(360);
        // Starts at the Budapest police base (nearest fallback base).
        expect(haversineKm(u, BUDAPEST_POLICE)).toBeLessThan(0.001);
        expect(u.baseName).toContain('Budapest');
        // Route: origin + waypoints + destination.
        expect(u.route.length).toBeGreaterThanOrEqual(2);
        expect(haversineKm(u.route[u.route.length - 1]!, incident)).toBeLessThan(0.001);
      }
      expect(units[0]!.id).not.toBe(units[1]!.id);
      expect(engine.isRunning).toBe(true); // autoStart: first dispatch started the interval
    });

    it('picks the nearest city base for incidents elsewhere in Hungary', () => {
      const engine = makeEngine();
      const debrecen = HUNGARIAN_CITIES.find((c) => c.name === 'Debrecen')!;
      const units = engine.dispatchUnits('inc-2', debrecen.lat, debrecen.lon, 'ambulance', 1);
      expect(units).toHaveLength(1);
      expect(units[0]!.baseName).toContain('Debrecen');
      expect(units[0]!.type).toBe('ambulance');
      expect(units[0]!.speedKmh).toBeGreaterThanOrEqual(60);
      expect(units[0]!.speedKmh).toBeLessThanOrEqual(90);
    });

    it('keeps speeds inside the type ranges over many spawns', () => {
      const engine = makeEngine({ random: mulberry32(7) });
      const incident = destinationPoint(BUDAPEST_POLICE, 45, 3);
      for (let i = 0; i < 40; i++) {
        const police = engine.dispatchUnits(`p-${i}`, incident.lat, incident.lon, 'police', 1)[0]!;
        expect(police.speedKmh).toBeGreaterThanOrEqual(50);
        expect(police.speedKmh).toBeLessThanOrEqual(80);
        const ambulance = engine.dispatchUnits(`a-${i}`, incident.lat, incident.lon, 'ambulance', 1)[0]!;
        expect(ambulance.speedKmh).toBeGreaterThanOrEqual(60);
        expect(ambulance.speedKmh).toBeLessThanOrEqual(90);
      }
    });

    it('spreads several units over nearby bases, never far-away ones', () => {
      const incident: LatLon = { lat: 47.5, lon: 19.0 };
      const engine = makeEngine({
        bases: [
          { name: 'A-近', type: 'police', lat: 47.51, lon: 19.0 }, // ~1.1 km
          { name: 'B-近', type: 'police', lat: 47.5, lon: 19.02 }, // ~1.5 km
          { name: 'C-távoli', type: 'police', lat: 48.1, lon: 20.8 }, // ~150 km
          { name: 'D-mentő', type: 'ambulance', lat: 47.5, lon: 19.0 },
        ],
      });
      const units = engine.dispatchUnits('inc-3', incident.lat, incident.lon, 'police', 4);
      expect(units.map((u) => u.baseName)).toEqual(['A-近', 'B-近', 'A-近', 'B-近']);
    });

    it('returns no units for count 0 or when no base of the type exists', () => {
      const engine = makeEngine();
      expect(engine.dispatchUnits('inc-4', 47.5, 19.0, 'police', 0)).toEqual([]);
      const empty = makeEngine({ bases: [] });
      expect(empty.dispatchUnits('inc-5', 47.5, 19.0, 'police', 2)).toEqual([]);
    });
  });

  describe('movement (fake timers, 2 s tick)', () => {
    it('moves the unit toward the incident every 2 s', () => {
      const engine = makeEngine();
      const incident = destinationPoint(BUDAPEST_POLICE, 90, 5); // 5 km east
      const [unit] = engine.dispatchUnits('inc-m', incident.lat, incident.lon, 'police', 1);
      expect(unit).toBeDefined();
      const id = unit!.id;
      const d0 = haversineKm(unit!, incident);

      vi.advanceTimersByTime(2000);
      const after1 = engine.getUnitStatus(id)!;
      expect(after1.status).toBe('en_route');
      expect(haversineKm(after1, BUDAPEST_POLICE)).toBeGreaterThan(0.001); // left the base
      const d1 = haversineKm(after1, incident);
      expect(d1).toBeLessThan(d0);

      vi.advanceTimersByTime(10_000);
      const after2 = engine.getUnitStatus(id)!;
      const d2 = haversineKm(after2, incident);
      expect(d2).toBeLessThan(d1);
      // Heading roughly east (straight calm route).
      expect(Math.abs(after2.heading - 90)).toBeLessThan(3);
    });

    it('does not move while stopped at a red light, then resumes', () => {
      let r = 0; // roll 0 < P_STOP every tick → permanent red light
      const engine = makeEngine({ random: () => r });
      const incident = destinationPoint(BUDAPEST_POLICE, 90, 5);
      const [unit] = engine.dispatchUnits('inc-t', incident.lat, incident.lon, 'police', 1);
      const id = unit!.id;
      const start = engine.getUnitStatus(id)!;

      vi.advanceTimersByTime(6000); // 3 ticks, all stopped
      const stopped = engine.getUnitStatus(id)!;
      expect(haversineKm(stopped, start)).toBeLessThan(1e-9);

      r = 0.999; // no more traffic events → full speed
      vi.advanceTimersByTime(2000);
      const moving = engine.getUnitStatus(id)!;
      expect(haversineKm(moving, start)).toBeGreaterThan(0.001);
    });

    it('clamps a huge dt so a suspended process cannot teleport units', () => {
      let t = 1_000_000;
      const engine = makeEngine({ now: () => t, autoStart: false });
      const incident = destinationPoint(BUDAPEST_POLICE, 90, 50);
      const [unit] = engine.dispatchUnits('inc-c', incident.lat, incident.lon, 'police', 1);
      expect(engine.isRunning).toBe(false);
      const speed = unit!.speedKmh;

      t += 60_000; // a full minute passed, but one tick may cover at most 10 s
      engine.tick();
      const moved = haversineKm(engine.getUnitStatus(unit!.id)!, BUDAPEST_POLICE);
      expect(moved).toBeLessThanOrEqual((speed * 10) / 3600 + 1e-6);
      expect(moved).toBeGreaterThan(0);
    });
  });

  describe('state machine: en_route → on_scene → returning → idle', () => {
    it('arrives, waits on scene, returns to base and goes idle', () => {
      const logs: string[] = [];
      const engine = makeEngine({ logger: (m) => logs.push(m) });
      const incident = destinationPoint(BUDAPEST_POLICE, 90, 1); // 1 km → ~55 s at 65 km/h
      const [unit] = engine.dispatchUnits('inc-s', incident.lat, incident.lon, 'police', 1);
      const id = unit!.id;

      // Arrival.
      expect(advanceUntil(() => engine.getUnitStatus(id)!.status === 'on_scene')).toBe(true);
      const onScene = engine.getUnitStatus(id)!;
      expect(haversineKm(onScene, incident)).toBeLessThan(0.001); // snapped to the incident
      expect(engine.getActiveUnits().map((u) => u.id)).toContain(id);

      // On-scene dwell is 30–120 s; with random 0.5 it is exactly 75 s.
      expect(advanceUntil(() => engine.getUnitStatus(id)!.status === 'returning', 100)).toBe(true);
      const returning = engine.getUnitStatus(id)!;
      expect(returning.targetIncidentId).toBe('inc-s');

      // Back at the base → idle, disappears from the active list.
      expect(advanceUntil(() => engine.getUnitStatus(id)!.status === 'idle', 100)).toBe(true);
      const idle = engine.getUnitStatus(id)!;
      expect(haversineKm(idle, BUDAPEST_POLICE)).toBeLessThan(0.001);
      expect(idle.targetIncidentId).toBeNull();
      expect(engine.getActiveUnits()).toEqual([]);

      // Every transition was logged, in order.
      const order = ['en_route', 'on_scene', 'returning', 'idle'];
      const seen = logs
        .filter((l) => l.includes(`${id}:`))
        .map((l) => order.find((s) => l.includes(`→ ${s}`)))
        .filter((s): s is string => Boolean(s));
      expect(seen).toEqual(['on_scene', 'returning', 'idle']);
      expect(logs.some((l) => l.includes(`${id} (police) elindult`))).toBe(true);
    });

    it('keeps on_scene units on scene until their dwell time ends', () => {
      const engine = makeEngine();
      const incident = destinationPoint(BUDAPEST_POLICE, 90, 0.5);
      const [unit] = engine.dispatchUnits('inc-w', incident.lat, incident.lon, 'police', 1);
      const id = unit!.id;
      expect(advanceUntil(() => engine.getUnitStatus(id)!.status === 'on_scene')).toBe(true);
      const arrivedAt = engine.getUnitStatus(id)!.statusChangedAt;
      // 30 s later it must still be on scene (minimum dwell is 30 s).
      vi.advanceTimersByTime(29_000);
      expect(engine.getUnitStatus(id)!.status).toBe('on_scene');
      expect(engine.getUnitStatus(id)!.statusChangedAt).toBe(arrivedAt);
    });
  });

  describe('multiple units in parallel', () => {
    it('three police cars approach on different routes and all make progress', () => {
      const engine = makeEngine({ random: mulberry32(42) });
      const incident = destinationPoint(BUDAPEST_POLICE, 90, 5);
      const units = engine.dispatchUnits('inc-multi', incident.lat, incident.lon, 'police', 3);
      expect(units).toHaveLength(3);
      expect(new Set(units.map((u) => u.id)).size).toBe(3);

      // Same base (only one local fallback base), but different waypoint noise.
      const routes = units.map((u) => JSON.stringify(u.route));
      expect(new Set(routes).size).toBe(3);

      const d0 = units.map((u) => haversineKm(u, incident));
      vi.advanceTimersByTime(30_000); // 15 ticks
      const moved = units.map((u) => engine.getUnitStatus(u.id)!);
      for (let i = 0; i < 3; i++) {
        expect(moved[i]!.status).toBe('en_route');
        expect(haversineKm(moved[i]!, incident)).toBeLessThan(d0[i]!);
      }
      // Different routes → different positions.
      const positions = moved.map((u) => `${u.lat.toFixed(5)},${u.lon.toFixed(5)}`);
      expect(new Set(positions).size).toBe(3);
    });

    it('getUnitsForIncident lists every unit assigned to the incident', () => {
      const engine = makeEngine();
      const incident = destinationPoint(BUDAPEST_POLICE, 90, 5);
      engine.dispatchUnits('inc-a', incident.lat, incident.lon, 'police', 2);
      engine.dispatchUnits('inc-b', incident.lat, incident.lon, 'ambulance', 1);
      expect(engine.getUnitsForIncident('inc-a')).toHaveLength(2);
      expect(engine.getUnitsForIncident('inc-b')).toHaveLength(1);
      expect(engine.getUnitsForIncident('inc-nope')).toEqual([]);
    });
  });

  describe('snapshot safety', () => {
    it('getActiveUnits/getUnitStatus return copies, not internal references', () => {
      const engine = makeEngine();
      const incident = destinationPoint(BUDAPEST_POLICE, 90, 5);
      const [unit] = engine.dispatchUnits('inc-snap', incident.lat, incident.lon, 'police', 1);
      const snapshot = engine.getUnitStatus(unit!.id)!;
      snapshot.lat = 0;
      snapshot.route.length = 0;
      const again = engine.getUnitStatus(unit!.id)!;
      expect(again.lat).not.toBe(0);
      expect(again.route.length).toBeGreaterThan(0);
      expect(engine.getUnitStatus('no-such-unit')).toBeUndefined();
    });
  });

  describe('base stations: POI file and fallback', () => {
    it('fallback table has a police and an ambulance base for each of the 8 cities', () => {
      const bases = fallbackBaseStations();
      expect(bases).toHaveLength(16);
      for (const city of HUNGARIAN_CITIES) {
        expect(bases.some((b) => b.type === 'police' && b.name.includes(city.name))).toBe(true);
        expect(bases.some((b) => b.type === 'ambulance' && b.name.includes(city.name))).toBe(true);
      }
    });

    it('loads real POI bases from a GeoJSON file when present', () => {
      const dir = mkdtempSync(join(tmpdir(), 'sf-pois-'));
      try {
        const file = join(dir, 'hu-pois.geojson');
        writeFileSync(
          file,
          JSON.stringify({
            type: 'FeatureCollection',
            features: [
              {
                type: 'Feature',
                geometry: { type: 'Point', coordinates: [19.05, 47.5] },
                properties: { amenity: 'police', name: 'Teszt Rendőrőrs' },
              },
              {
                type: 'Feature',
                geometry: { type: 'Point', coordinates: [20.14, 46.25] },
                properties: { emergency: 'ambulance_station', name: 'Teszt Mentőállomás' },
              },
              {
                type: 'Feature',
                geometry: { type: 'Point', coordinates: [19.0, 47.4] },
                properties: { amenity: 'cafe', name: 'Kávézó' },
              },
            ],
          }),
        );
        const engine = makeEngine({ poiFilePath: file });
        expect(engine.baseCount).toBe(2);
        const units = engine.dispatchUnits('inc-poi', 47.5, 19.05, 'police', 1);
        expect(units[0]!.baseName).toBe('Teszt Rendőrőrs');
        expect(haversineKm(units[0]!, { lat: 47.5, lon: 19.05 })).toBeLessThan(0.001);
        const ambulance = engine.dispatchUnits('inc-poi2', 46.25, 20.14, 'ambulance', 1);
        expect(ambulance[0]!.baseName).toBe('Teszt Mentőállomás');
      } finally {
        rmSync(dir, { recursive: true, force: true });
      }
    });

    it('falls back to the built-in cities when the POI file is missing', () => {
      const engine = makeEngine({ poiFilePath: join(tmpdir(), 'no-such-pois.geojson') });
      expect(engine.baseCount).toBe(16);
    });

    it('parsePoiGeoJson is tolerant of bad input', () => {
      expect(parsePoiGeoJson('not json')).toEqual([]);
      expect(parsePoiGeoJson('{}')).toEqual([]);
      expect(parsePoiGeoJson('{"features": "nope"}')).toEqual([]);
      expect(
        parsePoiGeoJson(
          JSON.stringify({
            features: [
              { geometry: { type: 'LineString', coordinates: [[19, 47], [20, 48]] }, properties: { amenity: 'police' } },
              { geometry: { type: 'Point', coordinates: ['x', 47] }, properties: { amenity: 'police' } },
              { geometry: { type: 'Point', coordinates: [19, 47] }, properties: { amenity: 'police', name: 'P' } },
            ],
          }),
        ),
      ).toEqual([{ name: 'P', type: 'police', lat: 47, lon: 19 }]);
    });
  });

  describe('module-level API (shared engine for the routes)', () => {
    it('dispatchUnits/getActiveUnits/getUnitStatus delegate to the shared engine', () => {
      const incident = destinationPoint(BUDAPEST_POLICE, 90, 5);
      const units = dispatchUnits('inc-mod', incident.lat, incident.lon, 'police', 1);
      expect(units).toHaveLength(1);
      const id = units[0]!.id;
      expect(getActiveUnits().map((u) => u.id)).toContain(id);
      expect(getUnitStatus(id)!.status).toBe('en_route');
      expect(getUnitsForIncident('inc-mod').map((u) => u.id)).toEqual([id]);
      expect(getUnitStatus('nope')).toBeUndefined();
    });

    it('toDispatcherRowStatus maps the engine statuses onto the API row enum', () => {
      expect(toDispatcherRowStatus('en_route')).toBe('dispatched');
      expect(toDispatcherRowStatus('returning')).toBe('dispatched');
      expect(toDispatcherRowStatus('on_scene')).toBe('on_scene');
      expect(toDispatcherRowStatus('idle')).toBe('returned');
    });
  });
});

describe('createDemoIncident', () => {
  it('generates incidents in Hungarian cities, max 5 km from the centre', () => {
    for (let i = 0; i < 200; i++) {
      const inc = createDemoIncident();
      const city = HUNGARIAN_CITIES.find((c) => c.name === inc.city);
      expect(city).toBeDefined();
      expect(haversineKm(inc, city!)).toBeLessThanOrEqual(5.000001);
      expect(['Anna', 'Bence', 'Léna', 'Máté', 'Zóra', 'Levente', 'Sára', 'Dávid']).toContain(inc.childAlias);
      expect(inc.kind).toBe('sos');
      expect(inc.id).toMatch(/^demo-/);
      expect(inc.lat).toBeGreaterThan(45.5);
      expect(inc.lat).toBeLessThan(48.6);
      expect(inc.lon).toBeGreaterThan(16);
      expect(inc.lon).toBeLessThan(23);
      expect(typeof inc.createdAt).toBe('number');
    }
  });

  it('is deterministic with an injected random and clock', () => {
    const inc = createDemoIncident({ random: () => 0, now: () => 1_700_000_000_000 });
    expect(inc.city).toBe('Budapest');
    expect(inc.childAlias).toBe('Anna');
    // random 0 → zero offset → exactly the city centre.
    expect(haversineKm(inc, HUNGARIAN_CITIES[0]!)).toBeLessThan(1e-9);
    expect(inc.createdAt).toBe(1_700_000_000_000);

    const far = createDemoIncident({ random: () => 0.999999, now: () => 0 });
    expect(far.city).toBe('Nyíregyháza');
    const city = HUNGARIAN_CITIES.find((c) => c.name === 'Nyíregyháza')!;
    expect(haversineKm(far, city)).toBeGreaterThan(4.9);
    expect(haversineKm(far, city)).toBeLessThanOrEqual(5.000001);
  });

  it('produces distinct incidents across calls', () => {
    const ids = new Set(Array.from({ length: 50 }, () => createDemoIncident().id));
    expect(ids.size).toBe(50);
  });
});

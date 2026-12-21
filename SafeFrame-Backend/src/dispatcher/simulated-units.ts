/**
 * Simulated dispatcher units engine — SafeFrame dispatcher system (demo/competition mode).
 *
 * When the dispatcher "sends a unit" to an SOS incident, simulated police cars and ambulances
 * appear on the map and MOVE toward the scene. This module is that movement engine. It is
 * deliberately self-contained (no store, no relay protocol, no fastify): the dispatcher API
 * routes (a separate module/agent) call the public functions below.
 *
 * ── Integration guide for the dispatcher routes ─────────────────────────────────────────────
 *
 *   import {
 *     dispatchUnits, getActiveUnits, getUnitStatus, getUnitsForIncident,
 *     createDemoIncident, startSimulatedUnitsEngine, stopSimulatedUnitsEngine,
 *   } from '../dispatcher/simulated-units.js';
 *
 *   POST /api/dispatcher/incidents/:id/dispatch
 *     body: { unitType: 'police' | 'ambulance', count: number }
 *     → const units = dispatchUnits(incident.id, incident.lat, incident.lon, unitType, count);
 *       answer 201 with units (each has id, lat, lon, status, speedKmh, heading, route).
 *
 *   GET  /api/dispatcher/units           → getActiveUnits()        (polled by the frontend every 2 s)
 *   GET  /api/dispatcher/units/:unitId   → getUnitStatus(unitId)   (full snapshot, or undefined)
 *   GET  /api/dispatcher/incidents/:id/units → getUnitsForIncident(incidentId)
 *   POST /api/dispatcher/demo-incident   → createDemoIncident()    (random SOS in a HU city)
 *
 *   Server lifecycle: the engine's own setInterval (2 s) starts lazily on the first dispatch;
 *   call startSimulatedUnitsEngine() at boot if you want it running before the first dispatch,
 *   and stopSimulatedUnitsEngine() on shutdown.
 *
 * ── If the routes persist units in their own rows ─────────────────────────────────────────────
 *
 *   This engine is the movement authority (in-memory). If a route instead keeps a
 *   `dispatched_units` row per dispatch with the status enum 'dispatched' | 'on_scene' |
 *   'returned', map statuses with `toDispatcherRowStatus()`:
 *     en_route / returning → 'dispatched', on_scene → 'on_scene', idle → 'returned'.
 *   Note the row model stores one row per dispatch call (with a unitCount), while this engine
 *   models one unit per vehicle — getActiveUnits() returns one entry per vehicle, which is what
 *   a map needs in order to draw every car.
 *
 * ── How the movement simulation works ────────────────────────────────────────────────────────
 *
 *   - Spawn: units start from the base station (police station / ambulance station) nearest to
 *     the incident. Bases come from `data/hu-pois.geojson` when that file exists (another agent
 *     downloads it; the parser is tolerant about property names), otherwise from a built-in
 *     fallback table of 8 Hungarian cities. With several units, they are spread round-robin over
 *     the bases within 15 km of the nearest one; when only one local base exists (the fallback
 *     table has one station per city), all units start there but each with its own waypoint
 *     noise, so they still approach on different routes.
 *   - Route: not a straight line. Each unit gets 3–5 intermediate waypoints placed along the
 *     origin→destination line with a random perpendicular offset (per-unit noise, so 3 police
 *     cars dispatched together approach on 3 different routes).
 *   - Movement: every tick (2 s, the engine's own setInterval) the unit advances along its
 *     waypoint path by speedKmh * dt. Police 50–80 km/h, ambulance 60–90 km/h (assigned at
 *     spawn). Heading is the bearing of the last movement (0 = north).
 *   - Traffic (optional flavour): per tick a small random chance of a slowdown (0.45–0.70×
 *     speed for 2–5 ticks, "dugó") or a full stop for 1–2 ticks ("piros lámpa").
 *   - State machine: idle → en_route (dispatch) → on_scene (arrival; stays 30–120 s, random) →
 *     returning (drives back to its base on a fresh noisy route) → idle (stays at the base,
 *     disappears from getActiveUnits()). Every transition is logged through the logger.
 *   - Storage: in-memory only (Map<unitId, InternalUnit>). Nothing is persisted; a restart
 *     clears all units. getActiveUnits()/getUnitStatus() return copies, never internal refs.
 *
 * Testability: the class takes `now`, `random`, `tickMs`, `logger` and `poiFilePath` as
 * constructor options, so vitest can drive it with fake timers and a seeded PRNG.
 */

import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';

export type UnitType = 'police' | 'ambulance';
export type UnitStatus = 'idle' | 'en_route' | 'on_scene' | 'returning';

export interface LatLon {
  lat: number;
  lon: number;
}

/** Public snapshot of a simulated unit. Always a copy — mutating it changes nothing inside. */
export interface SimulatedUnit extends LatLon {
  id: string;
  type: UnitType;
  status: UnitStatus;
  /** The incident this unit was dispatched to (null once it is idle again). */
  targetIncidentId: string | null;
  /** Cruise speed assigned at spawn (police 50–80, ambulance 60–90 km/h). */
  speedKmh: number;
  /** Bearing of the last movement, degrees, 0 = north, 90 = east. */
  heading: number;
  baseName: string;
  baseLat: number;
  baseLon: number;
  /** The planned waypoint path (origin … current destination), for drawing the route. */
  route: LatLon[];
  dispatchedAt: number;
  statusChangedAt: number;
}

/** Status change of one unit; `incidentId` = the incident it served (kept for the → idle step). */
export type UnitTransitionListener = (unit: SimulatedUnit, prev: UnitStatus, incidentId: string | null) => void;

/**
 * Remaining distance and minutes to arrival for a unit heading to `incident` (route-aware upper
 * bound: straight line, stretched up to 1.4x by the planned path). on_scene → 0 / 0; idle and
 * returning → 0 / null.
 */
export function unitEta(u: SimulatedUnit, incident: LatLon | null): { remainingKm: number; etaMin: number | null } {
  if (u.status === 'on_scene') return { remainingKm: 0, etaMin: 0 };
  if (u.status === 'idle' || u.status === 'returning') return { remainingKm: 0, etaMin: null };
  const current: LatLon = { lat: u.lat, lon: u.lon };
  const lastWaypoint: LatLon = u.route.length > 0 ? (u.route[u.route.length - 1] ?? current) : current;
  const target: LatLon = incident ? { lat: incident.lat, lon: incident.lon } : lastWaypoint;
  let remainingKm = haversineKm(current, target);
  if (u.route.length > 1) {
    let pathKm = 0;
    for (let i = 0; i < u.route.length - 1; i++) {
      const a = u.route[i];
      const b = u.route[i + 1];
      if (a && b) pathKm += haversineKm(a, b);
    }
    remainingKm = Math.max(remainingKm, Math.min(pathKm, remainingKm * 1.4));
  }
  const etaMin = u.speedKmh > 0 ? Math.ceil((remainingKm / u.speedKmh) * 60) : null;
  return { remainingKm: Math.round(remainingKm * 10) / 10, etaMin };
}

export interface BaseStation extends LatLon {
  name: string;
  type: UnitType;
}

export interface DemoIncident extends LatLon {
  id: string;
  kind: 'sos';
  childAlias: string;
  city: string;
  createdAt: number;
}

export interface SimulatedUnitsEngineOptions {
  /** Clock, epoch ms. Default: Date.now. Fake it in tests together with vi.useFakeTimers(). */
  now?: () => number;
  /** PRNG in [0, 1). Default: Math.random. Inject a seeded one for deterministic tests. */
  random?: () => number;
  /** Position refresh interval, ms. Default: 2000 (the frontend polls every 2 s). */
  tickMs?: number;
  /** State-change log sink. Default: console.log with a [simulated-units] prefix. */
  logger?: (message: string) => void;
  /**
   * GeoJSON file with real POI bases. Default: <cwd>/data/hu-pois.geojson.
   * Pass null to force the built-in fallback cities, or a path to a fixture in tests.
   * A missing/unreadable file never throws — the fallback table is used.
   */
  poiFilePath?: string | null;
  /** Fully override the base list (skips POI loading). Mainly for tests. */
  bases?: BaseStation[];
  /** Start the 2 s interval on the first dispatch. Default: true. */
  autoStart?: boolean;
}

/** The 8 demo cities (city-centre coordinates). */
export const HUNGARIAN_CITIES: ReadonlyArray<{ name: string; lat: number; lon: number }> = [
  { name: 'Budapest', lat: 47.4979, lon: 19.0402 },
  { name: 'Debrecen', lat: 47.5316, lon: 21.6273 },
  { name: 'Szeged', lat: 46.253, lon: 20.1414 },
  { name: 'Pécs', lat: 46.0727, lon: 18.233 },
  { name: 'Győr', lat: 47.6875, lon: 17.6504 },
  { name: 'Miskolc', lat: 48.1035, lon: 20.7784 },
  { name: 'Székesfehérvár', lat: 47.186, lon: 18.4221 },
  { name: 'Nyíregyháza', lat: 47.9495, lon: 21.7087 },
];

const CHILD_ALIASES = ['Anna', 'Bence', 'Léna', 'Máté', 'Zóra', 'Levente', 'Sára', 'Dávid'] as const;

const EARTH_RADIUS_KM = 6371;
const KM_PER_DEG_LAT = 111.32;
/** Hard cap for one tick's dt, so a slept/ suspended process does not teleport units. */
const MAX_TICK_MS = 10_000;
/** Waypoint count range and perpendicular noise for the generated routes. */
const MIN_WAYPOINTS = 3;
const WAYPOINT_SPAN = 3; // +0..2 → 3–5 waypoints
const MAX_ROUTE_OFFSET_KM = 3;
const ROUTE_OFFSET_FRACTION = 0.15; // of the origin→destination distance
/** On-scene dwell time range (seconds). */
const ON_SCENE_MIN_S = 30;
const ON_SCENE_SPAN_S = 91; // +0..90 → 30–120 s
/** Traffic simulation probabilities per tick (while moving). */
const P_STOP = 0.03;
const P_SLOW = 0.12;
/** Units spread over every base within this radius of the nearest one (km). */
const NEARBY_BASE_RADIUS_KM = 15;

// ── OSRM real-road routing ──────────────────────────────────────────────────────────────────

/**
 * OSRM public demo server — real road routing on OpenStreetMap data.
 * Free, no API key. Rate-limited, so we cache aggressively and fall back to the
 * noisy straight-line route when unavailable.
 */
const OSRM_BASE_URL = 'https://router.project-osrm.org';
/** Cache OSRM routes so we never ask twice for the same origin→destination pair. */
const osrmRouteCache = new Map<string, LatLon[]>();
/** In-flight OSRM requests, deduplicated by cache key. */
const osrmInFlight = new Map<string, Promise<LatLon[] | null>>();

function osrmCacheKey(origin: LatLon, destination: LatLon): string {
  // Round to ~100 m so nearby requests share a cache entry.
  const r = (v: number) => v.toFixed(3);
  return `${r(origin.lon)},${r(origin.lat)};${r(destination.lon)},${r(destination.lat)}`;
}

/**
 * Fetch a real road route from OSRM. Returns the geometry as LatLon[] (following actual
 * roads), or null when the service is unreachable / rate-limited / returns no route.
 * Never throws — callers fall back to the noisy straight-line route.
 */
async function fetchOsrmRoute(origin: LatLon, destination: LatLon): Promise<LatLon[] | null> {
  const key = osrmCacheKey(origin, destination);
  const cached = osrmRouteCache.get(key);
  if (cached) return cached;
  const inflight = osrmInFlight.get(key);
  if (inflight) return inflight;

  const promise = (async (): Promise<LatLon[] | null> => {
    try {
      const url =
        `${OSRM_BASE_URL}/route/v1/driving/` +
        `${origin.lon},${origin.lat};${destination.lon},${destination.lat}` +
        `?overview=full&geometries=geojson`;
      const controller = new AbortController();
      const timeout = setTimeout(() => controller.abort(), 8000);
      try {
        const res = await fetch(url, { signal: controller.signal });
        if (!res.ok) return null;
        const data = await res.json() as {
          code?: string;
          routes?: Array<{ geometry?: { coordinates?: number[][] } }>;
        };
        if (data.code !== 'Ok' || !data.routes?.[0]?.geometry?.coordinates) return null;
        const coords = data.routes[0].geometry.coordinates;
        const path: LatLon[] = coords
          .filter((c): c is number[] => Array.isArray(c) && c.length >= 2)
          .map((c) => ({ lat: c[1]!, lon: c[0]! }));
        if (path.length < 2) return null;
        // Simplify: OSRM full geometry can have thousands of points. Keep every Nth
        // so the frontend polyline stays light, always keeping the last point.
        const MAX_POINTS = 200;
        if (path.length > MAX_POINTS) {
          const step = Math.ceil(path.length / MAX_POINTS);
          const simplified: LatLon[] = [];
          for (let i = 0; i < path.length; i += step) simplified.push(path[i]!);
          simplified.push(path[path.length - 1]!);
          osrmRouteCache.set(key, simplified);
          return simplified;
        }
        osrmRouteCache.set(key, path);
        return path;
      } finally {
        clearTimeout(timeout);
      }
    } catch {
      return null; // network error, abort, DNS failure — fall back silently
    } finally {
      osrmInFlight.delete(key);
    }
  })();

  osrmInFlight.set(key, promise);
  return promise;
}

// ── geo helpers ──────────────────────────────────────────────────────────────────────────────

/** Great-circle distance in km. */
export function haversineKm(a: LatLon, b: LatLon): number {
  const dLat = toRad(b.lat - a.lat);
  const dLon = toRad(b.lon - a.lon);
  const s =
    Math.sin(dLat / 2) * Math.sin(dLat / 2) +
    Math.cos(toRad(a.lat)) * Math.cos(toRad(b.lat)) * Math.sin(dLon / 2) * Math.sin(dLon / 2);
  return 2 * EARTH_RADIUS_KM * Math.asin(Math.min(1, Math.sqrt(s)));
}

/** Initial bearing from a to b, degrees, 0 = north. */
export function bearingDeg(a: LatLon, b: LatLon): number {
  const dLon = toRad(b.lon - a.lon);
  const y = Math.sin(dLon) * Math.cos(toRad(b.lat));
  const x =
    Math.cos(toRad(a.lat)) * Math.sin(toRad(b.lat)) -
    Math.sin(toRad(a.lat)) * Math.cos(toRad(b.lat)) * Math.cos(dLon);
  return (toDeg(Math.atan2(y, x)) + 360) % 360;
}

/** Destination point reached from `from` by bearing (degrees) and distance (km). */
export function destinationPoint(from: LatLon, bearing: number, distKm: number): LatLon {
  const delta = distKm / EARTH_RADIUS_KM;
  const theta = toRad(bearing);
  const phi1 = toRad(from.lat);
  const lambda1 = toRad(from.lon);
  const phi2 = Math.asin(
    Math.sin(phi1) * Math.cos(delta) + Math.cos(phi1) * Math.sin(delta) * Math.cos(theta),
  );
  const lambda2 =
    lambda1 +
    Math.atan2(
      Math.sin(theta) * Math.sin(delta) * Math.cos(phi1),
      Math.cos(delta) - Math.sin(phi1) * Math.sin(phi2),
    );
  return { lat: toDeg(phi2), lon: ((toDeg(lambda2) + 540) % 360) - 180 };
}

function toRad(deg: number): number {
  return (deg * Math.PI) / 180;
}

function toDeg(rad: number): number {
  return (rad * 180) / Math.PI;
}

function kmToDegLat(km: number): number {
  return km / KM_PER_DEG_LAT;
}

function kmToDegLon(km: number, atLat: number): number {
  const cos = Math.cos(toRad(atLat));
  return km / (KM_PER_DEG_LAT * (Math.abs(cos) < 1e-12 ? 1e-12 : cos));
}

// ── base stations (POI file + fallback) ───────────────────────────────────────────────────────

/**
 * Built-in fallback bases: every demo city gets a simulated police station and ambulance
 * station a couple of km from the centre (the real POI file replaces these when present).
 */
export function fallbackBaseStations(): BaseStation[] {
  const bases: BaseStation[] = [];
  for (const city of HUNGARIAN_CITIES) {
    bases.push(
      {
        name: `${city.name} – rendőrőrs (szimulált)`,
        type: 'police',
        lat: city.lat + 0.018,
        lon: city.lon + 0.026,
      },
      {
        name: `${city.name} – mentőállomás (szimulált)`,
        type: 'ambulance',
        lat: city.lat - 0.016,
        lon: city.lon - 0.024,
      },
    );
  }
  return bases;
}

interface PoiFeature {
  geometry?: { type?: string; coordinates?: unknown };
  properties?: Record<string, unknown>;
}

/**
 * Tolerant parser for `data/hu-pois.geojson`: accepts a FeatureCollection of Points and
 * classifies each feature by scanning all of its string property values for police /
 * ambulance keywords (English or Hungarian). Missing file or unparseable content → [].
 */
export function parsePoiGeoJson(raw: string): BaseStation[] {
  let doc: unknown;
  try {
    doc = JSON.parse(raw);
  } catch {
    return [];
  }
  if (typeof doc !== 'object' || doc === null) return [];
  const features = (doc as { features?: unknown }).features;
  if (!Array.isArray(features)) return [];
  const bases: BaseStation[] = [];
  for (const feature of features as PoiFeature[]) {
    if (typeof feature !== 'object' || feature === null) continue;
    const geometry = feature.geometry;
    if (geometry?.type !== 'Point' || !Array.isArray(geometry.coordinates)) continue;
    const coords = geometry.coordinates as unknown[];
    const lon = coords[0];
    const lat = coords[1];
    if (typeof lon !== 'number' || typeof lat !== 'number') continue;
    if (Math.abs(lat) > 90 || Math.abs(lon) > 180) continue;
    const props = feature.properties ?? {};
    const haystack = Object.values(props)
      .filter((v): v is string => typeof v === 'string')
      .join(' ')
      .toLowerCase();
    const name =
      (typeof props['name'] === 'string' && props['name']) ||
      (typeof props['name:hu'] === 'string' && props['name:hu']) ||
      'POI';
    const type: UnitType | null = /police|rendőr|rendor/.test(haystack)
      ? 'police'
      : /ambulance|mentő|mento|hospital|korház|korhaz|clinic/.test(haystack)
        ? 'ambulance'
        : null;
    if (type === null) continue;
    bases.push({ name: String(name), type, lat, lon });
  }
  return bases;
}

// ── internal unit state ───────────────────────────────────────────────────────────────────────

interface InternalUnit {
  id: string;
  type: UnitType;
  lat: number;
  lon: number;
  status: UnitStatus;
  targetIncidentId: string | null;
  speedKmh: number;
  heading: number;
  base: BaseStation;
  /** Full planned path, origin … destination. */
  path: LatLon[];
  /** Index of the waypoint currently steered at. */
  pathIndex: number;
  stopTicks: number;
  slowTicks: number;
  /** Epoch ms until which an on_scene unit stays on scene. */
  statusUntil: number;
  dispatchedAt: number;
  statusChangedAt: number;
}

// ── the engine ────────────────────────────────────────────────────────────────────────────────

export class SimulatedUnitsEngine {
  private readonly now: () => number;
  private readonly random: () => number;
  private readonly tickMs: number;
  private readonly logger: (message: string) => void;
  private readonly autoStart: boolean;
  private readonly units = new Map<string, InternalUnit>();
  private readonly bases: BaseStation[];
  private timer: ReturnType<typeof setInterval> | null = null;
  private lastTickAt: number;
  private counter = 0;
  private readonly transitionListeners = new Set<UnitTransitionListener>();

  constructor(options: SimulatedUnitsEngineOptions = {}) {
    this.now = options.now ?? (() => Date.now());
    this.random = options.random ?? Math.random;
    this.tickMs = options.tickMs ?? 2000;
    this.logger =
      options.logger ?? ((message: string) => console.log(`[simulated-units] ${message}`));
    this.autoStart = options.autoStart ?? true;
    this.lastTickAt = this.now();
    this.bases = options.bases ?? this.loadBases(options.poiFilePath);
  }

  private loadBases(poiFilePath: string | null | undefined): BaseStation[] {
    const path = poiFilePath === undefined ? resolve(process.cwd(), 'data/hu-pois.geojson') : poiFilePath;
    if (path !== null) {
      try {
        const pois = parsePoiGeoJson(readFileSync(path, 'utf8'));
        if (pois.length > 0) {
          this.logger(`POI bázisok betöltve: ${pois.length} állomás (${path})`);
          return pois;
        }
        this.logger(`POI fájl nem használható (${path}) – beépített város-bázisok.`);
      } catch {
        this.logger(`POI fájl hiányzik (${path}) – beépített város-bázisok.`);
      }
    }
    return fallbackBaseStations();
  }

  /**
   * Subscribes to unit status changes (en_route → on_scene → returning → idle). `incidentId` is
   * the incident the unit served, also for the final → idle step (the unit's own target is
   * cleared by then). A throwing listener is logged, never breaks the tick. Returns unsubscribe.
   */
  onTransition(listener: UnitTransitionListener): () => void {
    this.transitionListeners.add(listener);
    return () => this.transitionListeners.delete(listener);
  }

  /** Number of loaded base stations (diagnostics for the routes). */
  get baseCount(): number {
    return this.bases.length;
  }

  get baseStations(): ReadonlyArray<BaseStation> {
    return this.bases;
  }

  /** Starts the 2 s position-refresh interval. Idempotent. */
  start(): void {
    if (this.timer !== null) return;
    this.lastTickAt = this.now();
    this.timer = setInterval(() => this.tick(), this.tickMs);
  }

  /** Stops the interval. Units stay in memory. */
  stop(): void {
    if (this.timer !== null) {
      clearInterval(this.timer);
      this.timer = null;
    }
  }

  /** Stops the interval and deletes every unit. */
  reset(): void {
    this.stop();
    this.units.clear();
  }

  get isRunning(): boolean {
    return this.timer !== null;
  }

  /**
   * Dispatches `count` units of `unitType` to the incident at (incidentLat, incidentLon).
   * Units start from the nearest base(s) of that type, each with its own noisy route.
   * Returns the spawned units (snapshots). Starts the tick interval on first use when
   * autoStart is on.
   */
  dispatchUnits(
    incidentId: string,
    incidentLat: number,
    incidentLon: number,
    unitType: UnitType,
    count: number,
  ): SimulatedUnit[] {
    if (this.autoStart) this.start();
    const n = Math.max(0, Math.floor(count));
    if (n === 0) return [];
    const incident: LatLon = { lat: incidentLat, lon: incidentLon };
    const basesOfType = this.bases
      .filter((b) => b.type === unitType)
      .map((b) => ({ base: b, distKm: haversineKm(b, incident) }))
      .sort((a, b) => a.distKm - b.distKm);
    if (basesOfType.length === 0) {
      this.logger(`Nincs ${unitType} bázis – a dispatch elutasítva (${incidentId}).`);
      return [];
    }
    const nearest = basesOfType[0];
    if (!nearest) return [];
    // Spread the units over the bases close to the incident, never over far-away cities.
    const nearBases = basesOfType.filter((b) => b.distKm <= nearest.distKm + NEARBY_BASE_RADIUS_KM);
    const spawned: SimulatedUnit[] = [];
    for (let i = 0; i < n; i++) {
      const pick = nearBases[i % nearBases.length];
      if (!pick) break;
      const unit = this.spawnUnit(incidentId, incident, unitType, pick.base);
      spawned.push(this.snapshot(unit));
    }
    return spawned;
  }

  private spawnUnit(
    incidentId: string,
    incident: LatLon,
    type: UnitType,
    base: BaseStation,
  ): InternalUnit {
    const speedKmh =
      type === 'police' ? 50 + this.random() * 30 : 60 + this.random() * 30;
    const origin: LatLon = { lat: base.lat, lon: base.lon };
    const path = this.buildRoute(origin, incident);
    const firstStep = path[1] ?? incident;
    const unit: InternalUnit = {
      id: `${type}-${++this.counter}`,
      type,
      lat: origin.lat,
      lon: origin.lon,
      status: 'en_route',
      targetIncidentId: incidentId,
      speedKmh,
      heading: bearingDeg(origin, firstStep),
      base,
      path,
      pathIndex: 1,
      stopTicks: 0,
      slowTicks: 0,
      statusUntil: 0,
      dispatchedAt: this.now(),
      statusChangedAt: this.now(),
    };
    this.units.set(unit.id, unit);
    this.logger(
      `${unit.id} (${type}) elindult: ${base.name} → ${incidentId} ` +
        `(${haversineKm(origin, incident).toFixed(1)} km, ${speedKmh.toFixed(0)} km/h)`,
    );
    // Asynchronously fetch the real road route from OSRM. When it arrives, snap the
    // unit onto actual roads (if it is still en_route). Until then it follows the
    // noisy straight-line fallback, so movement starts immediately.
    void fetchOsrmRoute(origin, incident).then((osrmPath) => {
      if (!osrmPath || osrmPath.length < 2) return;
      const current = this.units.get(unit.id);
      if (!current || current.status !== 'en_route') return;
      // Find the closest point on the OSRM path to the unit's current position,
      // so the unit does not teleport backwards when the road route arrives.
      let bestIdx = 0;
      let bestDist = Infinity;
      for (let i = 0; i < osrmPath.length; i++) {
        const d = haversineKm(current, osrmPath[i]!);
        if (d < bestDist) { bestDist = d; bestIdx = i; }
      }
      current.path = osrmPath;
      current.pathIndex = Math.min(bestIdx + 1, osrmPath.length - 1);
      this.logger(
        `${unit.id} OSRM útvonal ráállítva (${osrmPath.length} pont, ` +
          `legközelebbi index ${bestIdx}, ${bestDist.toFixed(2)} km eltérés)`,
      );
    });
    return unit;
  }

  /**
   * Builds a noisy route: MIN_WAYPOINTS..MIN_WAYPOINTS+2 intermediate waypoints along the
   * origin→destination line, each shifted perpendicular by a random offset (per-unit noise).
   */
  private buildRoute(origin: LatLon, destination: LatLon): LatLon[] {
    const totalKm = haversineKm(origin, destination);
    const waypointCount = MIN_WAYPOINTS + Math.floor(this.random() * WAYPOINT_SPAN);
    const maxOffsetKm = Math.min(MAX_ROUTE_OFFSET_KM, totalKm * ROUTE_OFFSET_FRACTION);
    // Unit vector origin→destination in local km space, and its perpendicular.
    const dLatKm = (destination.lat - origin.lat) * KM_PER_DEG_LAT;
    const dLonKm =
      (destination.lon - origin.lon) * KM_PER_DEG_LAT * Math.cos(toRad(origin.lat));
    const len = Math.hypot(dLatKm, dLonKm) || 1e-9;
    const perpLat = -dLonKm / len;
    const perpLon = dLatKm / len;
    const path: LatLon[] = [{ ...origin }];
    for (let i = 1; i <= waypointCount; i++) {
      const t = i / (waypointCount + 1);
      const offsetKm = (this.random() * 2 - 1) * maxOffsetKm;
      const alongJitterKm = (this.random() * 2 - 1) * maxOffsetKm * 0.3;
      const latKm = dLatKm * t + perpLat * offsetKm + (dLatKm / len) * alongJitterKm;
      const lonKm = dLonKm * t + perpLon * offsetKm + (dLonKm / len) * alongJitterKm;
      path.push({
        lat: origin.lat + kmToDegLat(latKm),
        lon: origin.lon + kmToDegLon(lonKm, origin.lat + kmToDegLat(latKm)),
      });
    }
    path.push({ ...destination });
    return path;
  }

  /** Active units = everything not idle (en_route, on_scene, returning). Snapshots. */
  getActiveUnits(): SimulatedUnit[] {
    const out: SimulatedUnit[] = [];
    for (const unit of this.units.values()) {
      if (unit.status !== 'idle') out.push(this.snapshot(unit));
    }
    return out;
  }

  /** Full snapshot of one unit (its `status` field is the state), or undefined if unknown. */
  getUnitStatus(unitId: string): SimulatedUnit | undefined {
    const unit = this.units.get(unitId);
    return unit ? this.snapshot(unit) : undefined;
  }

  /** Every unit (any status) assigned to an incident. Snapshots. */
  getUnitsForIncident(incidentId: string): SimulatedUnit[] {
    const out: SimulatedUnit[] = [];
    for (const unit of this.units.values()) {
      if (unit.targetIncidentId === incidentId) out.push(this.snapshot(unit));
    }
    return out;
  }

  private snapshot(unit: InternalUnit): SimulatedUnit {
    return {
      id: unit.id,
      type: unit.type,
      lat: unit.lat,
      lon: unit.lon,
      status: unit.status,
      targetIncidentId: unit.targetIncidentId,
      speedKmh: unit.speedKmh,
      heading: unit.heading,
      baseName: unit.base.name,
      baseLat: unit.base.lat,
      baseLon: unit.base.lon,
      route: unit.path.map((p) => ({ ...p })),
      dispatchedAt: unit.dispatchedAt,
      statusChangedAt: unit.statusChangedAt,
    };
  }

  private transition(unit: InternalUnit, next: UnitStatus, now: number, incidentId = unit.targetIncidentId): void {
    const prev = unit.status;
    unit.status = next;
    unit.statusChangedAt = now;
    this.logger(`${unit.id}: ${prev} → ${next}`);
    if (this.transitionListeners.size === 0) return;
    const snap = this.snapshot(unit);
    for (const listener of this.transitionListeners) {
      try {
        listener(snap, prev, incidentId);
      } catch (e) {
        this.logger(`transition listener hiba: ${(e as Error).message}`);
      }
    }
  }

  /**
   * One simulation step. Normally driven by the engine's own setInterval (every tickMs);
   * public so tests can also drive it by hand.
   */
  tick(): void {
    const now = this.now();
    const dtMs = Math.min(Math.max(now - this.lastTickAt, 0), MAX_TICK_MS);
    this.lastTickAt = now;
    if (dtMs === 0) return;
    for (const unit of this.units.values()) {
      switch (unit.status) {
        case 'en_route':
        case 'returning':
          this.moveUnit(unit, dtMs, now);
          break;
        case 'on_scene':
          if (now >= unit.statusUntil) this.sendHome(unit, now);
          break;
        case 'idle':
          break;
      }
    }
  }

  private effectiveSpeedKmh(unit: InternalUnit): number {
    if (unit.stopTicks > 0) {
      unit.stopTicks--;
      return 0; // piros lámpa
    }
    if (unit.slowTicks > 0) {
      unit.slowTicks--;
      return unit.speedKmh * (0.45 + this.random() * 0.25); // dugó
    }
    const roll = this.random();
    if (roll < P_STOP) {
      unit.stopTicks = Math.floor(this.random() * 2);
      return 0;
    }
    if (roll < P_SLOW) {
      unit.slowTicks = 1 + Math.floor(this.random() * 3);
      return unit.speedKmh * (0.45 + this.random() * 0.25);
    }
    return unit.speedKmh;
  }

  /** Advances a moving unit along its waypoint path; handles arrival. */
  private moveUnit(unit: InternalUnit, dtMs: number, now: number): void {
    let budgetKm = (this.effectiveSpeedKmh(unit) * dtMs) / 3_600_000;
    const previous: LatLon = { lat: unit.lat, lon: unit.lon };
    while (budgetKm > 0 && unit.pathIndex < unit.path.length) {
      const waypoint = unit.path[unit.pathIndex];
      if (!waypoint) break;
      const distKm = haversineKm(unit, waypoint);
      if (distKm <= budgetKm) {
        unit.lat = waypoint.lat;
        unit.lon = waypoint.lon;
        budgetKm -= distKm;
        unit.pathIndex++;
      } else {
        const fraction = budgetKm / distKm;
        unit.lat += (waypoint.lat - unit.lat) * fraction;
        unit.lon += (waypoint.lon - unit.lon) * fraction;
        budgetKm = 0;
      }
    }
    const movedKm = haversineKm(previous, unit);
    if (movedKm > 1e-6) unit.heading = bearingDeg(previous, unit);
    if (unit.pathIndex >= unit.path.length) {
      // Reached the last waypoint of the current path.
      if (unit.status === 'en_route') {
        const dwellS = ON_SCENE_MIN_S + Math.floor(this.random() * ON_SCENE_SPAN_S);
        unit.statusUntil = now + dwellS * 1000;
        this.transition(unit, 'on_scene', now);
        this.logger(`${unit.id} a helyszínen (${unit.targetIncidentId}), ${dwellS} mp-ig marad.`);
      } else {
        const served = unit.targetIncidentId;
        unit.targetIncidentId = null;
        this.transition(unit, 'idle', now, served);
        this.logger(`${unit.id} visszaért a bázisra (${unit.base.name}), idle.`);
      }
    }
  }

  /** on_scene → returning: fresh noisy route back to the unit's base. */
  private sendHome(unit: InternalUnit, now: number): void {
    const home: LatLon = { lat: unit.base.lat, lon: unit.base.lon };
    const origin: LatLon = { lat: unit.lat, lon: unit.lon };
    unit.path = this.buildRoute(origin, home);
    unit.pathIndex = 1;
    unit.stopTicks = 0;
    unit.slowTicks = 0;
    this.transition(unit, 'returning', now);
    // Also try to snap the return trip onto real roads via OSRM.
    void fetchOsrmRoute(origin, home).then((osrmPath) => {
      if (!osrmPath || osrmPath.length < 2) return;
      const current = this.units.get(unit.id);
      if (!current || current.status !== 'returning') return;
      let bestIdx = 0;
      let bestDist = Infinity;
      for (let i = 0; i < osrmPath.length; i++) {
        const d = haversineKm(current, osrmPath[i]!);
        if (d < bestDist) { bestDist = d; bestIdx = i; }
      }
      current.path = osrmPath;
      current.pathIndex = Math.min(bestIdx + 1, osrmPath.length - 1);
    });
  }
}

// ── demo incident generator ───────────────────────────────────────────────────────────────────

export interface DemoIncidentOptions {
  now?: () => number;
  random?: () => number;
}

/**
 * Creates a random demo SOS incident: a random Hungarian city, a random offset of at most 5 km
 * from its centre, and a random child alias. Returns the incident data (not persisted anywhere;
 * the demo routes decide what to do with it).
 */
export function createDemoIncident(options: DemoIncidentOptions = {}): DemoIncident {
  const now = options.now ?? (() => Date.now());
  const random = options.random ?? Math.random;
  const city = HUNGARIAN_CITIES[Math.floor(random() * HUNGARIAN_CITIES.length)] ?? HUNGARIAN_CITIES[0]!;
  const bearing = random() * 360;
  const distKm = random() * 5;
  const point = destinationPoint(city, bearing, distKm);
  const alias = CHILD_ALIASES[Math.floor(random() * CHILD_ALIASES.length)] ?? CHILD_ALIASES[0];
  return {
    id: `demo-${Math.floor(random() * 0xffffffff).toString(36)}-${now().toString(36)}`,
    kind: 'sos',
    childAlias: alias,
    city: city.name,
    lat: point.lat,
    lon: point.lon,
    createdAt: now(),
  };
}

// ── shared default engine + module-level API for the dispatcher routes ────────────────────────

/**
 * Maps this engine's status onto a dispatcher-API row enum ('dispatched' | 'on_scene' |
 * 'returned') for routes that persist units in their own rows. This engine stays the authority.
 */
export function toDispatcherRowStatus(status: UnitStatus): 'dispatched' | 'on_scene' | 'returned' {
  switch (status) {
    case 'on_scene':
      return 'on_scene';
    case 'idle':
      return 'returned';
    case 'en_route':
    case 'returning':
      return 'dispatched';
  }
}

/** The shared engine the module-level functions delegate to. Lazy: no interval until used. */
export const simulatedUnitsEngine = new SimulatedUnitsEngine();

export function dispatchUnits(
  incidentId: string,
  incidentLat: number,
  incidentLon: number,
  unitType: UnitType,
  count: number,
): SimulatedUnit[] {
  return simulatedUnitsEngine.dispatchUnits(incidentId, incidentLat, incidentLon, unitType, count);
}

export function getActiveUnits(): SimulatedUnit[] {
  return simulatedUnitsEngine.getActiveUnits();
}

export function getUnitStatus(unitId: string): SimulatedUnit | undefined {
  return simulatedUnitsEngine.getUnitStatus(unitId);
}

export function getUnitsForIncident(incidentId: string): SimulatedUnit[] {
  return simulatedUnitsEngine.getUnitsForIncident(incidentId);
}

export function startSimulatedUnitsEngine(): void {
  simulatedUnitsEngine.start();
}

export function stopSimulatedUnitsEngine(): void {
  simulatedUnitsEngine.stop();
}

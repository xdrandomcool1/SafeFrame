// The dispatcher demo's public POI data: real Hungarian hospitals, police stations and ambulance
// stations from OpenStreetMap (data/hu-pois.geojson, fetched by scripts/fetch-hu-pois.ts, ODbL 1.0).
// The names and addresses of emergency services are public information, so GET /api/pois needs no
// device signature — unlike every family route. This module owns the file's shape, the query
// parsing and the in-memory cache; http-routes.ts only wires it to the URL.

import { readFile, stat } from 'node:fs/promises';

export type PoiType = 'hospital' | 'police' | 'ambulance';
export const POI_TYPES: readonly PoiType[] = ['hospital', 'police', 'ambulance'];

export interface PoiProperties {
  name: string;
  type: PoiType;
  address?: string;
  phone?: string;
  operator?: string;
  osmType?: string;
  osmId?: number;
}

export interface PoiFeature {
  type: 'Feature';
  geometry: { type: 'Point'; coordinates: [number, number] };
  properties: PoiProperties;
}

export interface PoiDocument {
  type: 'FeatureCollection';
  metadata?: Record<string, unknown>;
  features: PoiFeature[];
}

/** ?type= — absent or "all" means every type; a string that is not a known type is null (→ 400). */
export function parsePoiType(raw: unknown): PoiType | 'all' | null {
  if (raw === undefined || raw === 'all') return 'all';
  if (typeof raw === 'string' && (POI_TYPES as readonly string[]).includes(raw)) return raw as PoiType;
  return null;
}

export type Bbox = [number, number, number, number]; // [minLon, minLat, maxLon, maxLat]

/**
 * ?bbox=minLon,minLat,maxLon,maxLat — undefined when the parameter is absent (no filter), null
 * when it is malformed (→ 400): not four finite numbers, out of range, or an empty/degenerate box.
 */
export function parseBbox(raw: unknown): Bbox | null | undefined {
  if (raw === undefined) return undefined;
  if (typeof raw !== 'string') return null;
  const parts = raw.split(',');
  if (parts.length !== 4) return null;
  const nums = parts.map((p) => Number(p.trim()));
  if (nums.some((n) => !Number.isFinite(n))) return null;
  const [minLon, minLat, maxLon, maxLat] = nums as Bbox;
  if (minLon < -180 || maxLon > 180 || minLat < -90 || maxLat > 90) return null;
  if (minLon >= maxLon || minLat >= maxLat) return null;
  return [minLon, minLat, maxLon, maxLat];
}

/** Type and bounding-box filter over the features. The box is inclusive on every edge. */
export function filterPois(features: PoiFeature[], filter: { type: PoiType | 'all'; bbox?: Bbox }): PoiFeature[] {
  return features.filter((f) => {
    if (filter.type !== 'all' && f.properties.type !== filter.type) return false;
    if (filter.bbox) {
      const [lon, lat] = f.geometry.coordinates;
      const [minLon, minLat, maxLon, maxLat] = filter.bbox;
      if (lon < minLon || lon > maxLon || lat < minLat || lat > maxLat) return false;
    }
    return true;
  });
}

/** How many features of each type a response carries (unknown types are impossible after validation). */
export function countByType(features: PoiFeature[]): Record<PoiType | 'total', number> {
  const counts: Record<PoiType | 'total', number> = { hospital: 0, police: 0, ambulance: 0, total: features.length };
  for (const f of features) counts[f.properties.type]++;
  return counts;
}

/** Validates the parsed file. Throws on anything that is not a usable POI FeatureCollection. */
export function validatePoiDocument(doc: unknown): PoiDocument {
  if (typeof doc !== 'object' || doc === null) throw new Error('poi file is not an object');
  const d = doc as Partial<PoiDocument>;
  if (d.type !== 'FeatureCollection' || !Array.isArray(d.features)) throw new Error('poi file is not a FeatureCollection');
  for (const f of d.features) {
    const feat = f as Partial<PoiFeature>;
    const coords = feat.geometry?.coordinates;
    if (feat.type !== 'Feature' || feat.geometry?.type !== 'Point' || !Array.isArray(coords) || coords.length !== 2) {
      throw new Error('poi feature is not a Point');
    }
    const [lon, lat] = coords;
    if (typeof lon !== 'number' || typeof lat !== 'number' || !Number.isFinite(lon) || !Number.isFinite(lat)) {
      throw new Error('poi feature has invalid coordinates');
    }
    const props = feat.properties as Partial<PoiProperties> | undefined;
    if (!props || typeof props.name !== 'string' || props.name.length === 0) throw new Error('poi feature has no name');
    if (typeof props.type !== 'string' || !(POI_TYPES as readonly string[]).includes(props.type)) {
      throw new Error(`poi feature has unknown type: ${String(props.type)}`);
    }
  }
  return d as PoiDocument;
}

/**
 * A loader with an mtime-checked in-memory cache: the file is read and validated once, then every
 * call only stats it, so a map full of markers costs one stat per request and a redeployed file is
 * picked up without a restart. Returns null when the file is missing or unreadable (→ 404).
 */
export function createPoiLoader(path: string): () => Promise<PoiDocument | null> {
  let cache: { mtimeMs: number; size: number; doc: PoiDocument } | null = null;
  return async () => {
    try {
      const st = await stat(path);
      if (cache && cache.mtimeMs === st.mtimeMs && cache.size === st.size) return cache.doc;
      const doc = validatePoiDocument(JSON.parse(await readFile(path, 'utf8')));
      cache = { mtimeMs: st.mtimeMs, size: st.size, doc };
      return doc;
    } catch {
      return null;
    }
  };
}

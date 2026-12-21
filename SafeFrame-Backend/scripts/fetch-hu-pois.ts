// Fetches REAL Hungarian emergency POIs (hospitals, police stations, ambulance stations) from the
// Overpass API (OpenStreetMap) and writes them as GeoJSON to data/hu-pois.geojson. The dispatcher
// demo map and GET /api/pois serve that committed file — never mock data.
//
// Run:  npx tsx scripts/fetch-hu-pois.ts [--out path] [--endpoint url]
//
// The public overpass-api.de instance is often at capacity (502), so the script walks a list of
// mirrors and takes the first answer that is valid JSON with a non-empty elements array (some
// mirrors answer HTTP 200 with an XML error page, and country-limited mirrors answer 200 with zero
// Hungarian elements — both count as failures here). Data (c) OpenStreetMap contributors, ODbL 1.0.

import { mkdirSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = dirname(fileURLToPath(import.meta.url));
const DEFAULT_OUT = join(HERE, '..', 'data', 'hu-pois.geojson');

const ENDPOINTS = [
  'https://overpass-api.de/api/interpreter',
  'https://overpass.openstreetmap.fr/api/interpreter',
  'https://maps.mail.ru/osm/tools/overpass/api/interpreter',
  'https://overpass.kumi.systems/api/interpreter',
  'https://overpass.private.coffee/api/interpreter',
];

const QUERY = `[out:json][timeout:120];
area["ISO3166-1"="HU"][admin_level=2]->.hu;
(
  node["amenity"="hospital"](area.hu);
  way["amenity"="hospital"](area.hu);
  relation["amenity"="hospital"](area.hu);
  node["amenity"="police"](area.hu);
  way["amenity"="police"](area.hu);
  relation["amenity"="police"](area.hu);
  node["amenity"="ambulance_station"](area.hu);
  way["amenity"="ambulance_station"](area.hu);
  relation["amenity"="ambulance_station"](area.hu);
  node["emergency"="ambulance_station"](area.hu);
  way["emergency"="ambulance_station"](area.hu);
  relation["emergency"="ambulance_station"](area.hu);
);
out center tags;`;

export type PoiType = 'hospital' | 'police' | 'ambulance';

export interface OsmElement {
  type: 'node' | 'way' | 'relation';
  id: number;
  lat?: number;
  lon?: number;
  center?: { lat: number; lon: number };
  tags?: Record<string, string>;
}

export interface PoiFeature {
  type: 'Feature';
  geometry: { type: 'Point'; coordinates: [number, number] };
  properties: {
    name: string;
    type: PoiType;
    address?: string;
    phone?: string;
    operator?: string;
    osmType: string;
    osmId: number;
  };
}

function arg(name: string): string | undefined {
  const i = process.argv.indexOf(`--${name}`);
  return i >= 0 ? process.argv[i + 1] : undefined;
}

/** amenity/emergency tags -> the three dispatcher types; undefined = not one of ours. */
export function typeOf(tags: Record<string, string>): PoiType | undefined {
  if (tags['amenity'] === 'hospital') return 'hospital';
  if (tags['amenity'] === 'police') return 'police';
  if (tags['amenity'] === 'ambulance_station' || tags['emergency'] === 'ambulance_station') return 'ambulance';
  return undefined;
}

/** "Kórház" vs "Hospital", double spaces, stray punctuation: one canonical form for display and
 *  a lowercase key for dedup, so the same place spelled twice collapses to one feature. */
export function normalizeName(raw: string): string {
  return raw
    .normalize('NFC')
    .replace(/\s+/g, ' ')
    .replace(/[\s,;\-–—]+$/g, '')
    .trim();
}

/** Hungarian address order: "1135 Budapest, Szövetség utca 12." — from whatever addr:* tags exist. */
export function addressOf(tags: Record<string, string>): string | undefined {
  const city = [tags['addr:postcode'], tags['addr:city']].filter(Boolean).join(' ');
  const street = [tags['addr:street'], tags['addr:housenumber']].filter(Boolean).join(' ');
  const parts = [city, street, tags['addr:place'], tags['addr:full']].filter(Boolean);
  return parts.length > 0 ? parts.join(', ') : undefined;
}

export function phoneOf(tags: Record<string, string>): string | undefined {
  return tags['phone'] ?? tags['contact:phone'] ?? tags['contact:mobile'];
}

/** Great-circle distance in metres (haversine), for the duplicate check. */
export function distanceM(aLat: number, aLon: number, bLat: number, bLon: number): number {
  const rad = Math.PI / 180;
  const dLat = (bLat - aLat) * rad;
  const dLon = (bLon - aLon) * rad;
  const h =
    Math.sin(dLat / 2) ** 2 + Math.cos(aLat * rad) * Math.cos(bLat * rad) * Math.sin(dLon / 2) ** 2;
  return 2 * 6371000 * Math.asin(Math.sqrt(h));
}

/** Same normalized name (case-insensitive) within 75 m = the same place mapped twice (a node and
 *  the building way around it, say). The keeps-the-richer-one rule prefers the entry that carries
 *  a phone number and an address. */
const DEDUPE_METRES = 75;

function richness(f: PoiFeature): number {
  return (f.properties.phone ? 2 : 0) + (f.properties.address ? 1 : 0) + (f.properties.operator ? 1 : 0);
}

export function toFeatures(elements: OsmElement[]): { features: PoiFeature[]; dropped: { nameless: number; duplicates: number; noCoord: number } } {
  const dropped = { nameless: 0, duplicates: 0, noCoord: 0 };
  const byName = new Map<string, PoiFeature[]>();
  for (const el of elements) {
    const tags = el.tags ?? {};
    const type = typeOf(tags);
    if (!type) continue;
    const lat = el.lat ?? el.center?.lat;
    const lon = el.lon ?? el.center?.lon;
    if (lat === undefined || lon === undefined) {
      dropped.noCoord++;
      continue;
    }
    const name = normalizeName(tags['name'] ?? '');
    if (!name) {
      dropped.nameless++;
      continue;
    }
    const address = addressOf(tags);
    const phone = phoneOf(tags);
    const feature: PoiFeature = {
      type: 'Feature',
      geometry: { type: 'Point', coordinates: [lon, lat] },
      properties: {
        name,
        type,
        ...(address ? { address } : {}),
        ...(phone ? { phone } : {}),
        ...(tags['operator'] ? { operator: tags['operator'] } : {}),
        osmType: el.type,
        osmId: el.id,
      },
    };
    const key = `${type}|${name.toLowerCase()}`;
    const bucket = byName.get(key) ?? [];
    const dupe = bucket.find(
      (f) => distanceM(f.geometry.coordinates[1], f.geometry.coordinates[0], lat, lon) < DEDUPE_METRES,
    );
    if (dupe) {
      dropped.duplicates++;
      if (richness(feature) > richness(dupe)) Object.assign(dupe, feature);
      continue;
    }
    bucket.push(feature);
    byName.set(key, bucket);
  }
  const features = [...byName.values()].flat();
  features.sort((a, b) => a.properties.type.localeCompare(b.properties.type) || a.properties.name.localeCompare(b.properties.name, 'hu'));
  return { features, dropped };
}

interface OverpassAnswer {
  elements: OsmElement[];
  osm3s?: { timestamp_osm_base?: string };
}

/** One POST to one mirror. Returns null on any failure (http error, non-JSON, XML error page,
 *  empty element list) so the caller can move to the next mirror. */
async function askEndpoint(endpoint: string, attempt: number): Promise<OverpassAnswer | null> {
  try {
    const res = await fetch(endpoint, {
      method: 'POST',
      headers: {
        'content-type': 'application/x-www-form-urlencoded',
        'user-agent': 'SafeFrame-Backend/1.19 (dispatcher demo POI fetch; OpenStreetMap ODbL)',
      },
      body: `data=${encodeURIComponent(QUERY)}`,
      signal: AbortSignal.timeout(240_000),
    });
    if (!res.ok) {
      console.warn(`  ${endpoint} -> HTTP ${res.status} (attempt ${attempt})`);
      return null;
    }
    const text = await res.text();
    let doc: OverpassAnswer;
    try {
      doc = JSON.parse(text) as OverpassAnswer;
    } catch {
      // Mirrors with a broken database answer 200 with an XML error document.
      console.warn(`  ${endpoint} -> not JSON (attempt ${attempt}): ${text.slice(0, 120).replace(/\s+/g, ' ')}`);
      return null;
    }
    if (!Array.isArray(doc.elements) || doc.elements.length === 0) {
      console.warn(`  ${endpoint} -> empty element list (attempt ${attempt})`);
      return null;
    }
    return doc;
  } catch (err) {
    console.warn(`  ${endpoint} -> ${err instanceof Error ? err.message : String(err)} (attempt ${attempt})`);
    return null;
  }
}

async function fetchOverpass(endpoints: string[]): Promise<OverpassAnswer> {
  for (const endpoint of endpoints) {
    for (let attempt = 1; attempt <= 2; attempt++) {
      const doc = await askEndpoint(endpoint, attempt);
      if (doc) {
        console.log(`  OK: ${endpoint} (${doc.elements.length} elements, base ${doc.osm3s?.timestamp_osm_base ?? '?'})`);
        return doc;
      }
      await new Promise((r) => setTimeout(r, attempt * 3000));
    }
  }
  throw new Error('Every Overpass endpoint failed; try again later or pass --endpoint <url>');
}

async function main() {
  const out = resolve(arg('out') ?? process.env.POI_OUT ?? DEFAULT_OUT);
  const forced = arg('endpoint') ?? process.env.OVERPASS_ENDPOINT;
  const endpoints = forced ? [forced] : ENDPOINTS;

  console.log(`Querying Overpass for Hungarian hospitals, police stations and ambulance stations…`);
  const doc = await fetchOverpass(endpoints);
  const { features, dropped } = toFeatures(doc.elements);
  if (features.length === 0) throw new Error('The query returned no usable POIs; refusing to write an empty file');

  const counts: Record<string, number> = { total: features.length };
  for (const f of features) counts[f.properties.type] = (counts[f.properties.type] ?? 0) + 1;

  const geojson = {
    type: 'FeatureCollection',
    metadata: {
      title: 'Hungarian emergency POIs (hospitals, police stations, ambulance stations)',
      source: 'OpenStreetMap via Overpass API',
      license: 'ODbL 1.0 — (c) OpenStreetMap contributors, https://www.openstreetmap.org/copyright',
      osmTimestamp: doc.osm3s?.timestamp_osm_base ?? null,
      generatedAt: new Date().toISOString(),
      area: 'Hungary (ISO3166-1=HU, admin_level=2)',
      tags: 'amenity=hospital|police|ambulance_station, emergency=ambulance_station (node, way, relation)',
      cleaning: `nameless dropped (${dropped.nameless}), duplicates merged within ${DEDUPE_METRES} m (${dropped.duplicates}), no coordinates (${dropped.noCoord})`,
      counts,
    },
    features,
  };

  mkdirSync(dirname(out), { recursive: true });
  writeFileSync(out, JSON.stringify(geojson), 'utf8');
  console.log(`\nWrote ${features.length} POIs to ${out}`);
  console.log(`  hospital:  ${counts['hospital'] ?? 0}`);
  console.log(`  police:    ${counts['police'] ?? 0}`);
  console.log(`  ambulance: ${counts['ambulance'] ?? 0}`);
  console.log(`  dropped:   ${dropped.nameless} nameless, ${dropped.duplicates} duplicates, ${dropped.noCoord} without coordinates`);
}

const invokedDirectly = process.argv[1] !== undefined && resolve(process.argv[1]) === fileURLToPath(import.meta.url);
if (invokedDirectly) {
  main().catch((err) => {
    console.error(err instanceof Error ? err.message : err);
    process.exit(1);
  });
}

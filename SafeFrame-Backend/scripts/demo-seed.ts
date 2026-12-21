/**
 * demo-seed.ts — a SafeFrame diszpécser demo feltöltése demo adatokkal.
 *
 * Két mód:
 *
 *   1) FÁJL mód (alapértelmezett):
 *        npx tsx scripts/demo-seed.ts
 *      Megírja a data/demo-seed.json fájlt. A diszpécser backend demo módban
 *      (SF_DEMO_MODE=true) induláskor betölti ezt a fájlt. Idempotens: a fájl
 *      felülíródik, újrafuttatás NEM duplikál.
 *
 *   2) HTTP mód (már futó szerverhez):
 *        npx tsx scripts/demo-seed.ts --http
 *      A REST API-n keresztül tölti fel az entitásokat determinisztikus demo-* ID-kkal;
 *      a már létezőket (GET ellenőrzés) kihagyja, így itt sem duplikál.
 *      Konfiguráció env-ből: DEMO_BASE_URL (alap http://localhost:8080),
 *      SF_DISPATCHER_TOKEN (alap demo-dispatcher-token-2026).
 *
 * A demo adatok (magyar POI-k, incidensek, egységek, szemtanúk, chat) a
 * scripts/lib/demo-data.ts-ben vannak egy helyen.
 */
import { mkdirSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { buildDemoSeed, DEMO_DISPATCHER_TOKEN, type DemoSeed } from './lib/demo-data.js';

const HERE = dirname(fileURLToPath(import.meta.url));
const BACKEND_ROOT = join(HERE, '..');
const SEED_FILE = join(BACKEND_ROOT, 'data', 'demo-seed.json');

const USE_HTTP = process.argv.includes('--http');
const BASE_URL = (process.env.DEMO_BASE_URL ?? 'http://localhost:8080').replace(/\/$/, '');
const TOKEN = process.env.SF_DISPATCHER_TOKEN ?? DEMO_DISPATCHER_TOKEN;

function log(msg: string): void {
  console.log(msg);
}

// ---------------------------------------------------------------------------
// FÁJL mód
// ---------------------------------------------------------------------------
function seedToFile(seed: DemoSeed): void {
  mkdirSync(dirname(SEED_FILE), { recursive: true });
  writeFileSync(SEED_FILE, JSON.stringify(seed, null, 2) + '\n', 'utf8');
  log(`[seed] Fájl mód: demo adatok kiírva ide: ${SEED_FILE}`);
  log(`[seed]   incidensek : ${seed.incidents.length}`);
  log(`[seed]   egységek   : ${seed.units.length}`);
  log(`[seed]   szemtanúk  : ${seed.witnessReports.length}`);
  log(`[seed]   chat üzenet: ${seed.chatMessages.length}`);
  log(`[seed]   POI-k      : ${seed.pois.length}`);
  log('[seed] A backend SF_DEMO_MODE=true mellett induláskor betölti ezt a fájlt.');
}

// ---------------------------------------------------------------------------
// HTTP mód
// ---------------------------------------------------------------------------
async function httpJson<T>(
  method: string,
  path: string,
  body?: unknown,
  token?: string,
): Promise<{ status: number; json: T | null }> {
  const headers: Record<string, string> = { 'content-type': 'application/json' };
  if (token) headers['x-dispatcher-token'] = token;
  const res = await fetch(BASE_URL + path, {
    method,
    headers,
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  let json: T | null = null;
  const text = await res.text();
  try {
    json = text ? (JSON.parse(text) as T) : null;
  } catch {
    json = null;
  }
  return { status: res.status, json };
}

/** Meglévő demo entitás ID-k lekérése, hogy ne duplikáljunk. */
async function existingIds(path: string): Promise<Set<string>> {
  const { status, json } = await httpJson<{ incidents?: { id: string }[]; reports?: { id: string }[] }>(
    'GET',
    path,
    undefined,
    TOKEN,
  );
  const ids = new Set<string>();
  if (status !== 200 || !json) return ids;
  for (const list of [json.incidents ?? [], json.reports ?? []]) {
    for (const e of list) if (typeof e.id === 'string') ids.add(e.id);
  }
  // Általános: ha a válasz tömb, vegyük az id-ket
  if (Array.isArray(json)) {
    for (const e of json as { id?: string }[]) if (typeof e.id === 'string') ids.add(e.id);
  }
  return ids;
}

async function seedToHttp(seed: DemoSeed): Promise<void> {
  log(`[seed] HTTP mód: feltöltés ide: ${BASE_URL}`);

  // 1) POI-k
  const existingPois = await existingIds('/api/pois');
  let poisAdded = 0;
  for (const poi of seed.pois) {
    if (existingPois.has(poi.id)) continue;
    const { status } = await httpJson('POST', '/api/pois', poi, TOKEN);
    if (status < 300) poisAdded++;
  }
  log(`[seed]   POI-k: ${poisAdded} új, ${seed.pois.length - poisAdded} már létezett`);

  // 2) Incidensek
  const existingInc = await existingIds('/api/dispatcher/incidents');
  let incAdded = 0;
  for (const inc of seed.incidents) {
    if (existingInc.has(inc.id)) continue;
    const { status } = await httpJson('POST', '/api/dispatcher/incidents', inc, TOKEN);
    if (status < 300) incAdded++;
  }
  log(`[seed]   incidensek: ${incAdded} új, ${seed.incidents.length - incAdded} már létezett`);

  // 3) Egységek
  let unitsAdded = 0;
  for (const u of seed.units) {
    const { status } = await httpJson('POST', `/api/dispatcher/incidents/${u.incidentId}/units`, u, TOKEN);
    if (status < 300) unitsAdded++;
  }
  log(`[seed]   egységek: ${unitsAdded} kiküldve`);

  // 4) Szemtanú jelentések
  const existingWit = await existingIds('/api/witness/reports');
  let witAdded = 0;
  for (const w of seed.witnessReports) {
    if (existingWit.has(w.id)) continue;
    const { status } = await httpJson('POST', '/api/witness/reports', w, TOKEN);
    if (status < 300) witAdded++;
  }
  log(`[seed]   szemtanúk: ${witAdded} új, ${seed.witnessReports.length - witAdded} már létezett`);

  // 5) Chat üzenetek
  let chatAdded = 0;
  for (const m of seed.chatMessages) {
    const { status } = await httpJson('POST', `/api/dispatcher/incidents/${m.incidentId}/chat`, m, TOKEN);
    if (status < 300) chatAdded++;
  }
  log(`[seed]   chat üzenet: ${chatAdded} elküldve`);

  log('[seed] Kész. A demo a diszpécser felületen látható.');
}

// ---------------------------------------------------------------------------
async function main(): Promise<void> {
  const seed = buildDemoSeed();
  if (USE_HTTP) {
    await seedToHttp(seed);
  } else {
    seedToFile(seed);
  }
}

main().catch((e: Error) => {
  console.error(`[seed] HIBA: ${e.message}`);
  process.exit(1);
});

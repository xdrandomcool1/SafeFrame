/**
 * Loads data/demo-seed.json (written by scripts/demo-seed.ts) into the store when the relay runs
 * with SF_DEMO_MODE=true. DEMO ONLY: fictional incidents, witnesses and chat for the dashboard.
 *
 * Idempotent: an incident (and everything attached to it) that is already in the store is left
 * alone, so a Postgres-backed demo can restart without duplicates. Seed units are ignored: the
 * dashboard sends no units (owner's decision 2026-12-21).
 */
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import type { ChatSenderType, NewDispatcherIncident, Store } from '../database/store-interface.js';

interface SeedIncident {
  id: string;
  alias: string;
  city: string;
  lat: number;
  lon: number;
  status: string;
  severity: string;
  createdAt: number;
}
interface SeedWitness {
  id: string;
  incidentId: string | null;
  lat: number;
  lon: number;
  photo: string | null;
  note: string | null;
  createdAt: number;
}
interface SeedChat {
  id: string;
  incidentId: string;
  from: string;
  text: string;
  createdAt: number;
}
interface DemoSeedFile {
  incidents?: SeedIncident[];
  witnessReports?: SeedWitness[];
  chatMessages?: SeedChat[];
}

export interface DemoSeedResult {
  incidents: number;
  witnessReports: number;
  chatMessages: number;
}

const SENDER_NAME: Record<ChatSenderType, string> = { dispatcher: 'Diszpécser', witness: 'Szemtanú', family: 'Család' };

function cityKey(city: string): string {
  return city
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, '_');
}

/** Reads the seed file and inserts what is missing. Throws when the file is missing or not JSON. */
export async function loadDemoSeed(store: Store, file: string, opts: { now?: () => number } = {}): Promise<DemoSeedResult> {
  const now = opts.now ?? Date.now;
  const seed = JSON.parse(readFileSync(file, 'utf8')) as DemoSeedFile;
  const dataDir = dirname(file);
  const result: DemoSeedResult = { incidents: 0, witnessReports: 0, chatMessages: 0 };
  const fresh = new Map<string, NewDispatcherIncident>();

  for (const inc of seed.incidents ?? []) {
    if (await store.getDispatcherIncident(inc.id)) continue;
    const row: NewDispatcherIncident = {
      id: inc.id,
      familyId: `f_demo_${cityKey(inc.city)}`,
      childName: inc.alias,
      lat: inc.lat,
      lon: inc.lon,
      accuracy: 20,
      severity: inc.severity.toUpperCase(),
      // The dashboard knows active/resolved only; dispatched / on_scene seed incidents are open.
      status: inc.status === 'resolved' ? 'resolved' : 'active',
      createdAt: inc.createdAt,
      updatedAt: now(),
    };
    await store.insertDispatcherIncident(row);
    fresh.set(row.id, row);
    result.incidents++;
  }

  const firstReport = new Map<string, string>();
  for (const w of seed.witnessReports ?? []) {
    if (w.incidentId && !fresh.has(w.incidentId)) continue;
    if (await store.getWitnessReport(w.id)) continue;
    const photoPath = w.photo ? join(dataDir, w.photo) : '';
    await store.insertWitnessReport({
      id: w.id,
      incidentId: w.incidentId,
      lat: w.lat,
      lon: w.lon,
      description: w.note,
      photoPath,
      photoMime: photoPath.endsWith('.png') ? 'image/png' : 'image/jpeg',
      createdAt: w.createdAt,
    });
    if (w.incidentId && !firstReport.has(w.incidentId)) firstReport.set(w.incidentId, w.id);
    result.witnessReports++;
  }

  for (const c of seed.chatMessages ?? []) {
    if (!fresh.has(c.incidentId)) continue;
    const senderType: ChatSenderType = c.from === 'dispatcher' || c.from === 'witness' ? c.from : 'family';
    await store.insertDispatcherChat({
      id: c.id,
      incidentId: c.incidentId,
      // A seed incident has no real family, so the dispatcher's seed lines answer the witness.
      reportId: senderType === 'family' ? null : (firstReport.get(c.incidentId) ?? null),
      senderType,
      senderName: SENDER_NAME[senderType],
      message: c.text,
      createdAt: c.createdAt,
    });
    result.chatMessages++;
  }

  return result;
}

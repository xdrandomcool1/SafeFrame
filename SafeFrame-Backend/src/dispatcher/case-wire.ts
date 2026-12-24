/**
 * Wire shapes of dispatcher cases (docs/PAIRING_PROTOCOL.md §12). Pure functions; the apps mirror
 * them, vectors in docs/test-vectors/dispatcher-cases.json.
 *
 * Every SOS has its own random 32-byte case key. The child wraps it for the dispatcher with X25519
 * between its own device key and the dispatcher's key that is built into the app; the family gets it
 * inside the E2E `sos_incident`. The family key never leaves the family.
 */
import { randomBytes } from 'node:crypto';
import { hkdf, open, seal, x25519Shared, type Envelope } from '../api/signature-crypto.js';
import type { DispatcherCloseReason } from '../database/store-interface.js';
import { cleanText, isIncidentId, isLat, isLon, isSafeTimestamp, LIMITS, parseFamilyChat, type Fix } from './bridge/wire.js';

/** The §4 envelope `familyId` of a wrapped case key. */
export const CASE_WRAP_FAMILY_ID = 'dispatcher-case';
export const CASE_HKDF_INFO = 'safeframe/dispatcher-case/v1';
export const CLOSE_NOTE_MAX = 120;

export const caseWrapKey = (shared: Uint8Array, caseId: string): Buffer => hkdf(shared, Buffer.from(caseId, 'utf8'), CASE_HKDF_INFO, 32);

/** The child's side (tests and vectors). */
export function wrapCaseKey(o: {
  childX25519Private: Uint8Array;
  childX25519Public: Uint8Array;
  childDeviceId: string;
  dispatcherX25519Public: Uint8Array;
  caseId: string;
  caseKey: Uint8Array;
  ts: number;
  nonce?: Uint8Array;
}): Envelope {
  const key = caseWrapKey(x25519Shared(o.childX25519Private, o.childX25519Public, o.dispatcherX25519Public), o.caseId);
  return seal(key, o.nonce ?? randomBytes(12), { familyId: CASE_WRAP_FAMILY_ID, sender: o.childDeviceId, id: o.caseId, ts: o.ts }, o.caseKey);
}

/** The dispatcher's side: checks the header binding and returns the 32 raw key bytes; throws otherwise. */
export function unwrapCaseKey(o: {
  dispatcherX25519Private: Uint8Array;
  dispatcherX25519Public: Uint8Array;
  childX25519Public: Uint8Array;
  childDeviceId: string;
  caseId: string;
  wrapped: Envelope;
}): Buffer {
  const w = o.wrapped;
  if (w.familyId !== CASE_WRAP_FAMILY_ID || w.id !== o.caseId || w.sender !== o.childDeviceId) throw new Error('wrapped key header mismatch');
  const key = open(caseWrapKey(x25519Shared(o.dispatcherX25519Private, o.dispatcherX25519Public, o.childX25519Public), o.caseId), w);
  if (key.length !== 32) throw new Error('case key must be 32 bytes');
  return key;
}

type Body = Record<string, unknown>;

/** A position is optional everywhere; an invalid one is dropped, never the message around it. */
function fixOf(b: Body, at: unknown, fallbackAt: number): Fix | null {
  if (!isLat(b.lat) || !isLon(b.lon)) return null;
  const accuracy = typeof b.accuracy === 'number' && Number.isFinite(b.accuracy) && b.accuracy >= 0 ? b.accuracy : null;
  const when = isSafeTimestamp(at) && at > 0 ? at : isSafeTimestamp(fallbackAt) ? fallbackAt : null;
  if (when === null) return null;
  return { lat: b.lat, lon: b.lon, accuracy, at: when };
}

const time = (v: unknown): number | null => (isSafeTimestamp(v) && v > 0 ? v : null);

/** `case_open`: `{incidentId, createdAt, childName?, lat?, lon?, accuracy?, locAt?}`. */
export function parseCaseOpen(b: Body): { incidentId: string; createdAt: number; childName: string | null; fix: Fix | null } | null {
  const createdAt = time(b.createdAt);
  if (!isIncidentId(b.incidentId) || createdAt === null) return null;
  return { incidentId: b.incidentId, createdAt, childName: cleanText(b.childName, LIMITS.childName), fix: fixOf(b, b.locAt, createdAt) };
}

/** `case_location`: `{incidentId, lat, lon, accuracy?, at}`. */
export function parseCaseLocation(b: Body): { incidentId: string; fix: Fix } | null {
  const at = time(b.at);
  const fix = at === null ? null : fixOf(b, at, at);
  return isIncidentId(b.incidentId) && fix ? { incidentId: b.incidentId, fix } : null;
}

/** `case_end`: `{incidentId, at}`. */
export function parseCaseEnd(b: Body): { incidentId: string; at: number } | null {
  const at = time(b.at);
  return isIncidentId(b.incidentId) && at !== null ? { incidentId: b.incidentId, at } : null;
}

/** `case_chat`: `{id, incidentId, senderName, message, atMillis}`, the same both ways. */
export const parseCaseChat = parseFamilyChat;

export type CaseStatus = 'received' | 'taken' | 'closed';

/** `case_status` (dispatcher → family). */
export function caseStatusBody(o: {
  incidentId: string;
  status: CaseStatus;
  atMillis: number;
  organization?: string | null;
  reason?: DispatcherCloseReason | null;
  note?: string | null;
}): Body {
  const body: Body = { incidentId: o.incidentId, status: o.status, atMillis: o.atMillis };
  if (o.organization) body.organization = o.organization;
  if (o.reason) body.reason = o.reason;
  if (o.note) body.note = o.note;
  return body;
}

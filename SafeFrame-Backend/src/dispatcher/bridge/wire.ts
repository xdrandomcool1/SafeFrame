/**
 * Wire shapes the dispatcher bridge reads and writes (docs/PAIRING_PROTOCOL.md §4, §10, §11, §11a),
 * mirrored from Android `FamilyMessageBuilders.kt` / `DispatcherModels.kt` and SafeFrameParentKit
 * `WireCodec`. Pure functions; vectors: docs/test-vectors/dispatcher.json, dispatcher-invite.json.
 * DEMO ONLY.
 */
import { randomBytes, randomUUID } from 'node:crypto';
import { b64u, dispatcherKey, open, seal, x25519Shared, type Envelope } from '../../api/signature-crypto.js';
import type { DispatcherEvent } from '../dispatcher-port.js';

export const DISPATCHER_NAME = 'SafeFrame Diszpécser (DEMÓ)';

export const LIMITS = {
  chat: 280,
  senderName: 40,
  statusMessage: 120,
  reportDescription: 200,
  childName: 40,
  etaMax: 180,
} as const;

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
/** Lowercase 8-4-4-4-12 hex, as `SosIncident.isValidId` on both apps. */
export const isIncidentId = (v: unknown): v is string => typeof v === 'string' && UUID.test(v);

const segmenter = new Intl.Segmenter(undefined, { granularity: 'grapheme' });

/**
 * `DispatcherRules.cleanText`: control characters → space, space runs → one space (Java's ASCII
 * `\\s`, all of which are controls already), trimmed,
 * cut to [max] user-perceived characters (graphemes, like `AnswerNote.cut`); blank → null.
 */
export function cleanText(raw: unknown, max: number): string | null {
  if (typeof raw !== 'string') return null;
  // eslint-disable-next-line no-control-regex
  const flat = raw.replace(/[\u0000-\u001f\u007f-\u009f]/g, ' ').replace(/ +/g, ' ').trim();
  if (!flat) return null;
  let out = '';
  let n = 0;
  for (const { segment } of segmenter.segment(flat)) {
    if (++n > max) break;
    out += segment;
  }
  return out.trimEnd() || null;
}

// --- plaintext ---

export interface WirePlaintext {
  type: string;
  body: Record<string, unknown>;
  sentAt: number;
}

export function encodePlaintext(type: string, body: Record<string, unknown>, sentAt: number): Buffer {
  return Buffer.from(JSON.stringify({ type, body, sentAt }), 'utf8');
}

export function decodePlaintext(bytes: Buffer): WirePlaintext | null {
  try {
    const o = JSON.parse(bytes.toString('utf8')) as unknown;
    if (!isObj(o) || typeof o.type !== 'string') return null;
    const sentAt = isSafeTimestamp(o.sentAt) ? o.sentAt : 0;
    return { type: o.type, body: isObj(o.body) ? o.body : {}, sentAt };
  } catch {
    return null;
  }
}

/** Seals one family message (§4): fresh uuid id, random 12-byte nonce. */
export function sealFamilyMessage(familyKey: Uint8Array, familyId: string, sender: string, ts: number, type: string, body: Record<string, unknown>): Envelope {
  return seal(familyKey, randomBytes(12), { familyId, sender, id: randomUUID(), ts }, encodePlaintext(type, body, ts));
}

export function parseEnvelope(v: unknown): Envelope | null {
  if (!isObj(v)) return null;
  const { id, familyId, sender, ts, nonce, ct } = v;
  if (v.v !== 1 || typeof id !== 'string' || typeof familyId !== 'string' || typeof sender !== 'string') return null;
  if (!isSafeTimestamp(ts) || typeof nonce !== 'string' || typeof ct !== 'string') return null;
  return { v: 1, id, familyId, sender, ts, nonce, ct };
}

// --- outgoing bodies (§11), key order as the Android builders ---

/** null when the event cannot be expressed on the wire (bad incident id, empty text). */
export function outgoingFor(event: DispatcherEvent): { type: string; body: Record<string, unknown> } | null {
  if (!isIncidentId(event.incidentId)) return null;
  switch (event.kind) {
    case 'status': {
      if (!['received', 'units_dispatched', 'on_scene', 'resolved'].includes(event.status)) return null;
      const body: Record<string, unknown> = { incidentId: event.incidentId, status: event.status, atMillis: event.atMillis };
      const message = cleanText(event.message, LIMITS.statusMessage);
      if (message) body.message = message;
      const eta = clampEta(event.estimatedArrivalMin);
      if (eta !== null) body.estimatedArrivalMin = eta;
      return { type: 'dispatcher_status', body };
    }
    case 'chat': {
      const message = cleanText(event.message, LIMITS.chat);
      if (!message || !event.id) return null;
      return {
        type: 'dispatcher_chat',
        body: {
          id: event.id,
          incidentId: event.incidentId,
          senderName: cleanText(event.senderName, LIMITS.senderName) ?? DISPATCHER_NAME,
          senderRole: 'DISPATCHER',
          message,
          atMillis: event.atMillis,
        },
      };
    }
    case 'witness': {
      if (!event.reportId) return null;
      const body: Record<string, unknown> = {
        incidentId: event.incidentId,
        reportId: event.reportId,
        hasPhoto: event.hasPhoto === true,
        atMillis: event.atMillis,
      };
      const description = cleanText(event.description, LIMITS.reportDescription);
      if (description) body.description = description;
      if (isLat(event.lat) && isLon(event.lon)) {
        body.lat = event.lat;
        body.lon = event.lon;
      }
      return { type: 'witness_report_alert', body };
    }
  }
}

/** Whole minutes in 0..180; anything not a finite number is left out. */
export function clampEta(v: unknown): number | null {
  if (typeof v !== 'number' || !Number.isFinite(v)) return null;
  return Math.min(LIMITS.etaMax, Math.max(0, Math.round(v)));
}

// --- incoming (§10 legacy SOS + location, sos_incident, sos_resolve, dispatcher_chat) ---

export interface Fix {
  lat: number;
  lon: number;
  accuracy: number | null;
  at: number;
}

export const isLat = (v: unknown): v is number => typeof v === 'number' && Number.isFinite(v) && v >= -90 && v <= 90;
export const isLon = (v: unknown): v is number => typeof v === 'number' && Number.isFinite(v) && v >= -180 && v <= 180;
/** Non-negative safe integer epoch timestamp; rejects floats and out-of-int64 values before Postgres bigint columns. */
export const isSafeTimestamp = (v: unknown): v is number => typeof v === 'number' && Number.isSafeInteger(v) && v >= 0;

function fixFrom(lat: unknown, lon: unknown, accuracy: unknown, at: unknown, fallbackAt: number): Fix | null {
  if (!isLat(lat) || !isLon(lon)) return null;
  const acc = typeof accuracy === 'number' && Number.isFinite(accuracy) && accuracy >= 0 ? accuracy : null;
  const when = isSafeTimestamp(at) && at > 0 ? at : isSafeTimestamp(fallbackAt) ? fallbackAt : null;
  if (when === null) return null;
  return { lat, lon, accuracy: acc, at: when };
}

/** `location` body: `{lat, lon, accuracy, speed, at}`. */
export const parseLocation = (b: Record<string, unknown>, sentAt: number): Fix | null => fixFrom(b.lat, b.lon, b.accuracy, b.at, sentAt);

/** Legacy SOS `signal`: `{category:"SOS", severity, atMillis, lat?, lon?, accuracy?, speed?, locAt?}`; null for any other signal. */
export function parseLegacySos(b: Record<string, unknown>, sentAt: number): { atMillis: number; fix: Fix | null } | null {
  if (b.category !== 'SOS') return null;
  const atMillis = isSafeTimestamp(b.atMillis) && b.atMillis > 0 ? b.atMillis : isSafeTimestamp(sentAt) ? sentAt : null;
  if (atMillis === null) return null;
  return { atMillis, fix: fixFrom(b.lat, b.lon, b.accuracy, b.locAt, atMillis) };
}

export function parseSosIncident(b: Record<string, unknown>): { id: string; createdAt: number } | null {
  if (!isIncidentId(b.id) || !isSafeTimestamp(b.createdAt) || b.createdAt <= 0) return null;
  return { id: b.id, createdAt: b.createdAt };
}

export function parseSosResolve(b: Record<string, unknown>): { incidentId: string; resolvedAt: number } | null {
  if (!isIncidentId(b.incidentId) || !isSafeTimestamp(b.resolvedAt)) return null;
  return { incidentId: b.incidentId, resolvedAt: b.resolvedAt };
}

/**
 * `dispatcher_request` (§11b, child → dispatcher): `{id, active, at, lat?, lon?, accuracy?, locAt?}`.
 * A quiet "show me on the dispatcher's map" request, not an SOS: `active: false` closes it.
 */
export function parseDispatcherRequest(b: Record<string, unknown>): { id: string; active: boolean; at: number; fix: Fix | null } | null {
  if (!isIncidentId(b.id) || typeof b.active !== 'boolean' || !isSafeTimestamp(b.at) || b.at <= 0) return null;
  return { id: b.id, active: b.active, at: b.at, fix: b.active ? fixFrom(b.lat, b.lon, b.accuracy, b.locAt, b.at) : null };
}

/** A family reply; `senderRole` in the body is ignored (the relay's member row decides). */
export function parseFamilyChat(b: Record<string, unknown>): { id: string; incidentId: string; senderName: string; message: string; atMillis: number } | null {
  if (typeof b.id !== 'string' || !b.id.trim() || b.id.length > 64 || !isIncidentId(b.incidentId)) return null;
  const senderName = cleanText(b.senderName, LIMITS.senderName);
  const message = cleanText(b.message, LIMITS.chat);
  if (!senderName || !message || !isSafeTimestamp(b.atMillis)) return null;
  return { id: b.id, incidentId: b.incidentId, senderName, message, atMillis: b.atMillis };
}

// --- §11a invite ---

export interface InviteLinkParts {
  baseUrl: string;
  deviceId: string;
  x25519Public: string;
  inviteId: string;
  inviteSecret: string;
  expiresAt: number;
}

export function buildInviteLink(p: InviteLinkParts): string {
  return (
    `safeframe://dispatcher?u=${b64u.encode(Buffer.from(p.baseUrl, 'utf8'))}&d=${p.deviceId}&k=${p.x25519Public}` +
    `&i=${p.inviteId}&s=${p.inviteSecret}&e=${p.expiresAt}`
  );
}

export function parseInviteLink(link: string): InviteLinkParts | null {
  let url: URL;
  try {
    url = new URL(link);
  } catch {
    return null;
  }
  if (url.protocol !== 'safeframe:' || url.hostname !== 'dispatcher') return null;
  const q = url.searchParams;
  const [u, d, k, i, s, e] = ['u', 'd', 'k', 'i', 's', 'e'].map((n) => q.get(n));
  if (!u || !d || !k || !i || !s || !e || !/^\d+$/.test(e)) return null;
  const expiresAt = Number(e);
  if (!Number.isSafeInteger(expiresAt)) return null;
  return { baseUrl: b64u.decode(u).toString('utf8'), deviceId: d, x25519Public: k, inviteId: i, inviteSecret: s, expiresAt };
}

/** Parent side of §11a step 3–4 (used by tests and documentation). */
export function wrapFamilyKey(opts: {
  parentX25519Private: Uint8Array;
  parentX25519Public: Uint8Array;
  parentDeviceId: string;
  dispatcherX25519Public: Uint8Array;
  inviteId: string;
  familyKey: Uint8Array;
  ts: number;
  nonce?: Uint8Array;
}): Envelope {
  const shared = x25519Shared(opts.parentX25519Private, opts.parentX25519Public, opts.dispatcherX25519Public);
  const key = dispatcherKey(shared, opts.inviteId);
  return seal(key, opts.nonce ?? randomBytes(12), { familyId: 'dispatcher', sender: opts.parentDeviceId, id: opts.inviteId, ts: opts.ts }, opts.familyKey);
}

/** Dispatcher side: checks the header binding and returns the 32 raw family-key bytes; throws otherwise. */
export function unwrapFamilyKey(opts: {
  dispatcherX25519Private: Uint8Array;
  dispatcherX25519Public: Uint8Array;
  parentX25519Public: Uint8Array;
  parentDeviceId: string;
  inviteId: string;
  wrapped: Envelope;
}): Buffer {
  const w = opts.wrapped;
  if (w.familyId !== 'dispatcher' || w.id !== opts.inviteId || w.sender !== opts.parentDeviceId) throw new Error('wrapped key header mismatch');
  const shared = x25519Shared(opts.dispatcherX25519Private, opts.dispatcherX25519Public, opts.parentX25519Public);
  const key = open(dispatcherKey(shared, opts.inviteId), w);
  if (key.length !== 32) throw new Error('family key must be 32 bytes');
  return key;
}

function isObj(v: unknown): v is Record<string, unknown> {
  return typeof v === 'object' && v !== null && !Array.isArray(v);
}

/**
 * The encrypted family bridge (docs/DISPATCHER_BRIDGE.md, docs/PAIRING_PROTOCOL.md §11, §11a).
 * DEMO ONLY — the dispatcher is simulated, no real emergency service is involved.
 *
 * A server-side dispatcher device that a parent explicitly invites into ONE child's family. It
 * polls that family's mailbox on the relay like any member, decrypts, and passes only the child's
 * SOS (legacy `signal` SOS + `location`, `sos_incident`, `sos_resolve`) and the family's
 * `dispatcher_chat` replies to the simulation port. Everything else is dropped unread-in-effect:
 * it is decrypted only to learn its type and never stored. Dispatcher events for bridged families
 * go back as `dispatcher_status` / `dispatcher_chat` / `witness_report_alert` envelopes.
 *
 * Correlation rule (SOS 2.0 dual-send, §10): the child sends `location` → legacy `signal` →
 * `sos_incident`, in that order through one outbox. A legacy SOS and an `sos_incident` whose
 * timestamps are within SOS_DUAL_SEND_WINDOW_MS (5 min, Android `TodayHomeModel`) are ONE incident
 * whose id is the `sos_incident` id:
 *  - a legacy SOS with no matching `sos_incident` yet is held up to `legacyHoldMs` (10 s); when an
 *    `sos_incident` arrives within the window it takes the held SOS over (and its location);
 *  - a held SOS that times out becomes a legacy-only incident with a fresh uuid;
 *  - an `sos_incident` that arrives after its legacy SOS already became legacy-only (> 10 s late)
 *    becomes the incident and the legacy-only duplicate is resolved (superseded);
 *  - a legacy SOS that arrives after its `sos_incident` is simply linked to it (its location is
 *    applied as an update).
 * Location: the signal's embedded fix, else the newest `location` message not older than 10 min
 * before the SOS, else the incident waits (not yet ingested) for the next `location` message.
 * Later `location` messages update every open incident of the family.
 *
 * Roles come from the relay member row (`GET /families/:id`), never from a body: SOS types and
 * `location` need CHILD, `dispatcher_chat` PARENT or CHILD; unknown/missing → dropped.
 */
import { createHash, randomBytes, randomUUID, timingSafeEqual } from 'node:crypto';
import type { DispatcherBridgeFamilyRow, Store } from '../../database/store-interface.js';
import { b64u, open, type Envelope } from '../../api/signature-crypto.js';
import type { DispatcherEvent, DispatcherSimulationPort } from '../dispatcher-port.js';
import { familyKeyLabel, type AtRestSealer, type BridgeIdentity } from './identity.js';
import { RelayError, type RelayClient } from './relay-client.js';
import {
  DISPATCHER_NAME,
  LIMITS,
  buildInviteLink,
  cleanText,
  decodePlaintext,
  outgoingFor,
  parseEnvelope,
  parseDispatcherRequest,
  parseFamilyChat,
  parseLegacySos,
  parseLocation,
  parseSosIncident,
  parseSosResolve,
  sealFamilyMessage,
  unwrapFamilyKey,
  type Fix,
} from './wire.js';

/** Android `TodayHomeModel.SOS_DUAL_SEND_WINDOW_MS` / SafeFrameParentKit `SosRules`. */
export const SOS_DUAL_SEND_WINDOW_MS = 5 * 60_000;
export const DEFAULTS = {
  pollIntervalMs: 3_000,
  legacyHoldMs: 10_000,
  inviteTtlMs: 15 * 60_000,
  /** A `location` older than this before the SOS is not used as the SOS position. */
  locationMaxAgeMs: 10 * 60_000,
  membersRefreshMs: 60_000,
  /** §11a: an unchanged status is re-sent for an ETA move of ≥ 1 min, at most every 30 s. */
  etaMinIntervalMs: 30_000,
  outboxMax: 200,
  outboxMaxAttempts: 20,
  outboxMaxAgeMs: 15 * 60_000,
  /** Relay LIMITS.envelopeBytes (60 KiB since 1.19.1). */
  envelopeMaxBytes: 60 * 1024,
  lastSeenWriteMs: 60_000,
} as const;

/** The only plaintext types the bridge acts on (§11a "What the bridge reads"). */
const HANDLED = new Set(['signal', 'location', 'sos_incident', 'sos_resolve', 'dispatcher_chat', 'dispatcher_request']);
const FUTURE_SKEW_MS = 5 * 60_000;

export interface BridgeLogger {
  info(obj: Record<string, unknown>, msg: string): void;
  warn(obj: Record<string, unknown>, msg: string): void;
}
const silent: BridgeLogger = { info: () => {}, warn: () => {} };

export interface DispatcherBridgeDeps {
  store: Store;
  port: DispatcherSimulationPort;
  relay: RelayClient;
  identity: BridgeIdentity;
  sealer: AtRestSealer;
  /** The public base URL that goes into the invite link (`u`); unset = invites answer 503. */
  publicBaseUrl?: string;
  pollIntervalMs?: number;
  legacyHoldMs?: number;
  inviteTtlMs?: number;
  now?: () => number;
  log?: BridgeLogger;
}

interface Tracked {
  id: string;
  /** 'request' = a child's quiet dispatcher_request (§11b), never linked to a legacy SOS. */
  source: 'sos2' | 'legacy' | 'request';
  createdBy: string | null;
  createdAt: number;
  legacyLinked: boolean;
  ingested: boolean;
  resolved: boolean;
  resolvedAt: number | null;
  fixAt: number;
}

interface FamilyRuntime {
  familyId: string;
  childName: string;
  key: Buffer;
  cursor: number;
  members: Map<string, string>;
  membersAt: number;
  lastFix: Fix | null;
  pendingLegacy: { atMillis: number; fix: Fix | null; receivedAt: number; sender: string } | null;
  incidents: Map<string, Tracked>;
  sent: Map<string, { status: string; eta: number | null; at: number }>;
  lastSeenWrittenAt: number;
}

interface OutboxItem {
  familyId: string;
  envelope: Envelope;
  attempts: number;
  nextAt: number;
  createdAt: number;
}

export interface JoinRequest {
  inviteId: string;
  inviteSecret: string;
  familyId: string;
  parentDeviceId: string;
  parentX25519: string;
  childName?: string | null;
  wrappedFamilyKey: Envelope;
}

export type JoinResult =
  | { ok: true; dispatcherName: string }
  | { ok: false; status: number; error: string };

export interface BridgeFamilyView {
  familyId: string;
  childName: string;
  joinedAt: number;
  lastSeenAt: number | null;
  state: 'active' | 'removed';
}

export class DispatcherBridge {
  readonly identity: BridgeIdentity;
  private readonly store: Store;
  private readonly port: DispatcherSimulationPort;
  private readonly relay: RelayClient;
  private readonly sealer: AtRestSealer;
  private readonly now: () => number;
  private readonly log: BridgeLogger;
  private readonly pollIntervalMs: number;
  private readonly legacyHoldMs: number;
  private readonly inviteTtlMs: number;
  private readonly publicBaseUrl?: string;

  private readonly families = new Map<string, FamilyRuntime>();
  private outbox: OutboxItem[] = [];
  private registered = false;
  private loaded = false;
  private timer: NodeJS.Timeout | null = null;
  private unsubscribe: (() => void) | null = null;
  private ticking: Promise<void> | null = null;
  private flushing: Promise<void> | null = null;

  constructor(deps: DispatcherBridgeDeps) {
    this.store = deps.store;
    this.port = deps.port;
    this.relay = deps.relay;
    this.identity = deps.identity;
    this.sealer = deps.sealer;
    this.now = deps.now ?? Date.now;
    this.log = deps.log ?? silent;
    this.pollIntervalMs = deps.pollIntervalMs ?? DEFAULTS.pollIntervalMs;
    this.legacyHoldMs = deps.legacyHoldMs ?? DEFAULTS.legacyHoldMs;
    this.inviteTtlMs = deps.inviteTtlMs ?? DEFAULTS.inviteTtlMs;
    this.publicBaseUrl = deps.publicBaseUrl;
  }

  // --- lifecycle ---

  /** Subscribes to the port and starts the poll timer. Relay registration retries on every tick. */
  start(): void {
    if (this.timer) return;
    this.subscribe();
    this.timer = setInterval(() => void this.tick(), this.pollIntervalMs);
    this.timer.unref();
    void this.tick();
  }

  /** Listens to the port's dispatcher → family events (start() does this; tests call it alone). */
  subscribe(): void {
    if (this.unsubscribe) return;
    this.unsubscribe = this.port.onEvent((e) => {
      this.onDispatcherEvent(e).catch((err: Error) => this.log.warn({ err: err.message }, 'dispatcher bridge: event failed'));
    });
  }

  async stop(): Promise<void> {
    if (this.timer) clearInterval(this.timer);
    this.timer = null;
    this.unsubscribe?.();
    this.unsubscribe = null;
    await this.ticking;
    await this.flushing;
  }

  /** One round: register if needed, poll every active family, flush the outbox. Never throws. */
  tick(): Promise<void> {
    if (this.ticking) return this.ticking;
    const run = async () => {
      try {
        await this.ensureRegistered();
        await this.pollOnce();
        await this.flushOutbox();
        await this.store.deleteExpiredDispatcherBridgeInvites(this.now() - 3600_000);
      } catch (e) {
        this.noteRelayError(e);
        this.log.warn({ err: (e as Error).message }, 'dispatcher bridge: tick failed');
      }
    };
    // Cleared in .finally (always asynchronous), never inside run(): a run that finishes
    // synchronously would otherwise clear the guard before it is assigned.
    const p: Promise<void> = run().finally(() => {
      if (this.ticking === p) this.ticking = null;
    });
    this.ticking = p;
    return p;
  }

  /** `POST /devices` once per process (idempotent on the relay). */
  async ensureRegistered(): Promise<void> {
    if (this.registered) return;
    await this.relay.registerDevice();
    this.registered = true;
  }

  private noteRelayError(e: unknown): void {
    if (e instanceof RelayError && e.status === 401 && e.code === 'unknown_device') {
      this.registered = false;
    }
  }

  private async loadFamilies(): Promise<void> {
    if (this.loaded) return;
    for (const row of await this.store.listDispatcherBridgeFamilies()) {
      if (row.state !== 'active' || !row.sealedFamilyKey || this.families.has(row.familyId)) continue;
      try {
        this.families.set(row.familyId, this.runtimeFor(row, this.sealer.open(familyKeyLabel(row.familyId), row.sealedFamilyKey)));
      } catch {
        this.log.warn({ familyId: row.familyId }, 'dispatcher bridge: family key does not open (secret changed?)');
      }
    }
    this.loaded = true;
  }

  private runtimeFor(row: DispatcherBridgeFamilyRow, key: Buffer): FamilyRuntime {
    return {
      familyId: row.familyId,
      childName: row.childName,
      key,
      cursor: row.cursor,
      members: new Map(),
      membersAt: 0,
      lastFix: null,
      pendingLegacy: null,
      incidents: new Map(),
      sent: new Map(),
      lastSeenWrittenAt: 0,
    };
  }

  // --- invites (§11a) ---

  async createInvite(): Promise<{ inviteId: string; link: string; expiresAt: number } | null> {
    if (!this.publicBaseUrl) return null;
    const now = this.now();
    const idBytes = randomBytes(16);
    const secretBytes = randomBytes(16);
    const inviteId = b64u.encode(idBytes);
    const expiresAt = now + this.inviteTtlMs;
    await this.store.insertDispatcherBridgeInvite({ id: inviteId, secretHash: secretHash(secretBytes), expiresAt, usedAt: null, createdAt: now });
    const link = buildInviteLink({
      baseUrl: this.publicBaseUrl,
      deviceId: this.identity.deviceId,
      x25519Public: this.identity.x25519Public,
      inviteId,
      inviteSecret: b64u.encode(secretBytes),
      expiresAt,
    });
    return { inviteId, link, expiresAt };
  }

  async acceptInvite(req: JoinRequest): Promise<JoinResult> {
    const fail = (status: number, error: string): JoinResult => ({ ok: false, status, error });
    const now = this.now();
    const invite = await this.store.getDispatcherBridgeInvite(req.inviteId);
    // Same answer for an unknown id and a wrong secret: nothing to learn from probing ids.
    if (!invite || !secretMatches(req.inviteSecret, invite.secretHash)) return fail(403, 'invalid_invite');
    if (invite.usedAt !== null) return fail(409, 'invite_used');
    if (invite.expiresAt <= now) return fail(410, 'invite_expired');

    try {
      await this.ensureRegistered();
    } catch {
      return fail(502, 'relay_unavailable');
    }
    let members;
    try {
      members = await this.relay.members(req.familyId);
    } catch (e) {
      this.noteRelayError(e);
      if (e instanceof RelayError && e.accessLost) return fail(403, 'dispatcher_not_member');
      return fail(502, 'relay_unavailable');
    }
    if (!members.some((m) => m.deviceId === this.identity.deviceId && m.role === 'DISPATCHER')) return fail(403, 'dispatcher_not_member');
    const parent = members.find((m) => m.deviceId === req.parentDeviceId && m.role === 'PARENT');
    if (!parent) return fail(403, 'parent_not_member');
    if (!parent.x25519Public || parent.x25519Public !== req.parentX25519) return fail(403, 'parent_key_mismatch');

    let familyKey: Buffer;
    try {
      familyKey = unwrapFamilyKey({
        dispatcherX25519Private: this.identity.x25519Private,
        dispatcherX25519Public: b64u.decode(this.identity.x25519Public),
        parentX25519Public: b64u.decode(parent.x25519Public),
        parentDeviceId: req.parentDeviceId,
        inviteId: req.inviteId,
        wrapped: req.wrappedFamilyKey,
      });
    } catch {
      return fail(400, 'bad_wrapped_key');
    }

    // The dispatcher sees the family only from the moment it was invited: skip (and ack) the
    // mailbox history the relay would otherwise hand a member that joined with ackCursor 0.
    let cursor: number;
    try {
      cursor = await this.skipHistory(req.familyId);
    } catch (e) {
      this.noteRelayError(e);
      if (e instanceof RelayError && e.accessLost) return fail(403, 'dispatcher_not_member');
      return fail(502, 'relay_unavailable');
    }

    if (!(await this.store.useDispatcherBridgeInvite(req.inviteId, now))) return fail(409, 'invite_used');

    const row: DispatcherBridgeFamilyRow = {
      familyId: req.familyId,
      childName: cleanText(req.childName, LIMITS.childName) ?? 'A gyerek',
      parentDeviceId: req.parentDeviceId,
      sealedFamilyKey: this.sealer.seal(familyKeyLabel(req.familyId), familyKey),
      cursor,
      joinedAt: now,
      lastSeenAt: now,
      state: 'active',
    };
    await this.store.upsertDispatcherBridgeFamily(row);
    const rt = this.runtimeFor(row, familyKey);
    rt.members = new Map(members.map((m) => [m.deviceId, m.role]));
    rt.membersAt = now;
    this.families.set(req.familyId, rt);
    this.log.info({ familyId: req.familyId }, 'dispatcher bridge: family joined');
    return { ok: true, dispatcherName: DISPATCHER_NAME };
  }

  private async skipHistory(familyId: string): Promise<number> {
    let since = 0;
    for (let page = 0; page < 1000; page++) {
      const r = await this.relay.fetchMessages(familyId, since, 200);
      since = Math.max(since, r.next);
      if (!r.more) break;
    }
    if (since > 0) await this.relay.ack(familyId, since);
    return since;
  }

  async listFamilies(): Promise<BridgeFamilyView[]> {
    return (await this.store.listDispatcherBridgeFamilies()).map((r) => ({
      familyId: r.familyId,
      childName: r.childName,
      joinedAt: r.joinedAt,
      lastSeenAt: r.lastSeenAt,
      state: r.state,
    }));
  }

  /**
   * The dashboard removes the dispatcher from a family: leave on the relay, delete the key. The
   * key is deleted even when the relay cannot be reached (privacy first); `relayLeft` says so.
   */
  async removeFamily(familyId: string): Promise<{ found: boolean; relayLeft: boolean }> {
    const row = await this.store.getDispatcherBridgeFamily(familyId);
    if (!row) return { found: false, relayLeft: false };
    let relayLeft = row.state === 'removed';
    if (!relayLeft) {
      try {
        await this.relay.leaveFamily(familyId);
        relayLeft = true;
      } catch (e) {
        this.noteRelayError(e);
        relayLeft = e instanceof RelayError && (e.accessLost || e.status === 404);
      }
    }
    await this.markRemoved(familyId, 'dashboard');
    return { found: true, relayLeft };
  }

  private async markRemoved(familyId: string, why: string): Promise<void> {
    this.families.delete(familyId);
    this.outbox = this.outbox.filter((o) => o.familyId !== familyId);
    await this.store.updateDispatcherBridgeFamily(familyId, { state: 'removed', sealedFamilyKey: null });
    this.log.info({ familyId, why }, 'dispatcher bridge: family removed');
  }

  /** Active families (tests, dashboards). */
  activeFamilyIds(): string[] {
    return [...this.families.keys()];
  }

  // --- family → dispatcher ---

  async pollOnce(): Promise<void> {
    await this.loadFamilies();
    for (const rt of [...this.families.values()]) {
      try {
        await this.pollFamily(rt);
      } catch (e) {
        this.noteRelayError(e);
        if (e instanceof RelayError && e.accessLost) await this.markRemoved(rt.familyId, e.code);
        else this.log.warn({ familyId: rt.familyId, err: (e as Error).message }, 'dispatcher bridge: poll failed');
      }
    }
  }

  private async pollFamily(rt: FamilyRuntime): Promise<void> {
    const now = this.now();
    if (now - rt.membersAt >= DEFAULTS.membersRefreshMs) await this.refreshMembers(rt);
    let since = rt.cursor;
    let refreshedThisPoll = false;
    for (let page = 0; page < 20; page++) {
      const r = await this.relay.fetchMessages(rt.familyId, since);
      for (const m of r.messages) {
        const env = parseEnvelope(m.envelope);
        if (!env || env.familyId !== rt.familyId || env.sender === this.identity.deviceId) continue;
        if (!rt.members.has(env.sender) && !refreshedThisPoll) {
          await this.refreshMembers(rt);
          refreshedThisPoll = true;
        }
        try {
          await this.handle(rt, env);
        } catch (e) {
          // A port failure must not wedge the mailbox; the message is skipped.
          this.log.warn({ familyId: rt.familyId, err: (e as Error).message }, 'dispatcher bridge: message failed');
        }
      }
      since = Math.max(since, r.next);
      if (!r.more || r.messages.length === 0) break;
    }
    if (!this.families.has(rt.familyId)) return;
    const patch: Partial<DispatcherBridgeFamilyRow> = {};
    if (since > rt.cursor) {
      await this.relay.ack(rt.familyId, since);
      rt.cursor = since;
      patch.cursor = since;
    }
    await this.releaseHeld(rt);
    const t = this.now();
    if (patch.cursor !== undefined || t - rt.lastSeenWrittenAt >= DEFAULTS.lastSeenWriteMs) {
      patch.lastSeenAt = t;
      rt.lastSeenWrittenAt = t;
      await this.store.updateDispatcherBridgeFamily(rt.familyId, patch);
    }
  }

  private async refreshMembers(rt: FamilyRuntime): Promise<void> {
    const members = await this.relay.members(rt.familyId);
    if (!members.some((m) => m.deviceId === this.identity.deviceId && m.role === 'DISPATCHER')) {
      throw new RelayError(403, 'not_member');
    }
    rt.members = new Map(members.map((m) => [m.deviceId, m.role]));
    rt.membersAt = this.now();
  }

  private async handle(rt: FamilyRuntime, env: Envelope): Promise<void> {
    let bytes: Buffer;
    try {
      bytes = open(rt.key, env);
    } catch {
      return; // not for this key (e.g. a rotated key the dispatcher was not given)
    }
    const pt = decodePlaintext(bytes);
    if (!pt || !HANDLED.has(pt.type)) return;
    const role = rt.members.get(env.sender);
    const now = this.now();
    const clamp = (t: number) => {
      if (!Number.isSafeInteger(t)) return now;
      if (t < 0) return 0;
      return t > now + FUTURE_SKEW_MS ? now : t;
    };
    switch (pt.type) {
      case 'location': {
        if (role !== 'CHILD') return;
        const fix = parseLocation(pt.body, pt.sentAt || env.ts);
        if (fix) await this.onLocation(rt, { ...fix, at: clamp(fix.at) });
        return;
      }
      case 'signal': {
        if (role !== 'CHILD') return;
        const sos = parseLegacySos(pt.body, pt.sentAt || env.ts);
        if (sos) await this.onLegacySos(rt, env.sender, clamp(sos.atMillis), sos.fix ? { ...sos.fix, at: clamp(sos.fix.at) } : null);
        return;
      }
      case 'sos_incident': {
        if (role !== 'CHILD') return;
        const inc = parseSosIncident(pt.body);
        if (inc) await this.onSosIncident(rt, env.sender, inc.id, clamp(inc.createdAt));
        return;
      }
      case 'sos_resolve': {
        if (role !== 'CHILD') return;
        const r = parseSosResolve(pt.body);
        if (r) await this.onSosResolve(rt, env.sender, r.incidentId, clamp(r.resolvedAt));
        return;
      }
      case 'dispatcher_request': {
        if (role !== 'CHILD') return;
        const r = parseDispatcherRequest(pt.body);
        if (!r) return;
        if (r.active) await this.onDispatcherRequest(rt, env.sender, r.id, clamp(r.at), r.fix ? { ...r.fix, at: clamp(r.fix.at) } : null);
        else await this.onSosResolve(rt, env.sender, r.id, clamp(r.at));
        return;
      }
      case 'dispatcher_chat': {
        if (role !== 'PARENT' && role !== 'CHILD') return;
        const c = parseFamilyChat(pt.body);
        if (!c) return;
        await this.port.ingestFamilyChat({ familyId: rt.familyId, incidentId: c.incidentId, id: c.id, senderName: c.senderName, senderRole: role, message: c.message, atMillis: clamp(c.atMillis) });
        return;
      }
    }
  }

  private freshFix(rt: FamilyRuntime, at: number): Fix | null {
    const f = rt.lastFix;
    return f && f.at >= at - DEFAULTS.locationMaxAgeMs ? f : null;
  }

  private async onLocation(rt: FamilyRuntime, fix: Fix): Promise<void> {
    if (rt.lastFix && fix.at < rt.lastFix.at) return;
    rt.lastFix = fix;
    if (rt.pendingLegacy && !rt.pendingLegacy.fix) rt.pendingLegacy.fix = fix;
    for (const inc of rt.incidents.values()) {
      if (inc.resolved) continue;
      if (!inc.ingested) await this.ingest(rt, inc, fix);
      else if (fix.at > inc.fixAt) {
        inc.fixAt = fix.at;
        await this.port.updateFamilyLocation(rt.familyId, inc.id, fix.lat, fix.lon, fix.accuracy, fix.at);
      }
    }
  }

  private async onLegacySos(rt: FamilyRuntime, sender: string, atMillis: number, fix: Fix | null): Promise<void> {
    // Its sos_incident came first (or the hold already ran out): link, apply the position.
    const match = this.openIncidentNear(rt, atMillis, (i) => !i.legacyLinked);
    if (match) {
      match.legacyLinked = true;
      const f = fix ?? this.freshFix(rt, atMillis);
      if (f && !match.ingested) await this.ingest(rt, match, f);
      else if (f && match.ingested && f.at > match.fixAt) {
        match.fixAt = f.at;
        await this.port.updateFamilyLocation(rt.familyId, match.id, f.lat, f.lon, f.accuracy, f.at);
      }
      return;
    }
    const held = rt.pendingLegacy;
    if (held && Math.abs(held.atMillis - atMillis) <= SOS_DUAL_SEND_WINDOW_MS) {
      // A repeated SOS while one is held: one incident, the newest position.
      held.fix = fix ?? held.fix;
      return;
    }
    if (held) await this.promoteLegacy(rt); // an older held SOS from outside the window goes out on its own
    rt.pendingLegacy = { atMillis, fix: fix ?? this.freshFix(rt, atMillis), receivedAt: this.now(), sender };
  }

  private async onSosIncident(rt: FamilyRuntime, sender: string, id: string, createdAt: number): Promise<void> {
    if (rt.incidents.has(id)) return;
    const inc: Tracked = { id, source: 'sos2', createdBy: sender, createdAt, legacyLinked: false, ingested: false, resolved: false, resolvedAt: null, fixAt: 0 };
    let fix: Fix | null = null;
    const held = rt.pendingLegacy;
    if (held && Math.abs(held.atMillis - createdAt) <= SOS_DUAL_SEND_WINDOW_MS) {
      inc.legacyLinked = true;
      fix = held.fix;
      rt.pendingLegacy = null;
    } else {
      // Late sos_incident: its legacy SOS already became a legacy-only incident → superseded.
      const dup = this.openIncidentNear(rt, createdAt, (i) => i.source === 'legacy');
      if (dup) {
        inc.legacyLinked = true;
        dup.resolved = true;
        dup.resolvedAt = this.now();
        if (dup.ingested) await this.port.resolveFromFamily(rt.familyId, dup.id, this.now());
      }
    }
    fix = fix ?? this.freshFix(rt, createdAt);
    this.track(rt, inc);
    if (fix) await this.ingest(rt, inc, fix);
  }

  /** A child's quiet request (§11b): its own incident, never correlated with a legacy SOS. */
  private async onDispatcherRequest(rt: FamilyRuntime, sender: string, id: string, at: number, fix: Fix | null): Promise<void> {
    const known = rt.incidents.get(id);
    if (known) {
      // A repeat (the child's outbox resent it): only a newer position matters.
      if (known.createdBy === sender && !known.resolved && fix) await this.onLocation(rt, fix);
      return;
    }
    const inc: Tracked = { id, source: 'request', createdBy: sender, createdAt: at, legacyLinked: true, ingested: false, resolved: false, resolvedAt: null, fixAt: 0 };
    this.track(rt, inc);
    if (fix && (!rt.lastFix || fix.at >= rt.lastFix.at)) rt.lastFix = fix;
    const f = fix ?? this.freshFix(rt, at);
    if (f) await this.ingest(rt, inc, f);
  }

  private async onSosResolve(rt: FamilyRuntime, sender: string, incidentId: string, resolvedAt: number): Promise<void> {
    const inc = rt.incidents.get(incidentId);
    if (inc) {
      // Only the device that created it may close it (§10, like sos_primary_accept).
      if (inc.createdBy !== sender || inc.resolved) return;
      inc.resolved = true;
      inc.resolvedAt = resolvedAt;
      if (inc.ingested) await this.port.resolveFromFamily(rt.familyId, incidentId, resolvedAt);
      return;
    }
    // Not tracked in memory (opened before a restart): a CHILD of this family may still close it;
    // the port only resolves an incident it holds for this familyId.
    await this.port.resolveFromFamily(rt.familyId, incidentId, resolvedAt);
  }

  private openIncidentNear(rt: FamilyRuntime, at: number, extra: (i: Tracked) => boolean): Tracked | null {
    let best: Tracked | null = null;
    for (const i of rt.incidents.values()) {
      if (i.resolved || !extra(i) || Math.abs(i.createdAt - at) > SOS_DUAL_SEND_WINDOW_MS) continue;
      if (!best || Math.abs(i.createdAt - at) < Math.abs(best.createdAt - at)) best = i;
    }
    return best;
  }

  /** Held legacy SOS whose `sos_incident` did not come within `legacyHoldMs` → legacy-only incident. */
  private async releaseHeld(rt: FamilyRuntime): Promise<void> {
    const held = rt.pendingLegacy;
    if (held && this.now() - held.receivedAt >= this.legacyHoldMs) await this.promoteLegacy(rt);
  }

  private async promoteLegacy(rt: FamilyRuntime): Promise<void> {
    const held = rt.pendingLegacy;
    if (!held) return;
    rt.pendingLegacy = null;
    const inc: Tracked = { id: randomUUID(), source: 'legacy', createdBy: held.sender, createdAt: held.atMillis, legacyLinked: true, ingested: false, resolved: false, resolvedAt: null, fixAt: 0 };
    this.track(rt, inc);
    const fix = held.fix ?? this.freshFix(rt, held.atMillis);
    if (fix) await this.ingest(rt, inc, fix);
  }

  private track(rt: FamilyRuntime, inc: Tracked): void {
    rt.incidents.set(inc.id, inc);
    // Keep at most 20, resolved ones dropped after 24 h (SosRules retention).
    const cutoff = this.now() - 24 * 3600_000;
    for (const [id, i] of rt.incidents) if (i.resolved && (i.resolvedAt ?? 0) < cutoff) rt.incidents.delete(id);
    while (rt.incidents.size > 20) rt.incidents.delete(rt.incidents.keys().next().value!);
  }

  private async ingest(rt: FamilyRuntime, inc: Tracked, fix: Fix): Promise<void> {
    inc.ingested = true;
    inc.fixAt = fix.at;
    await this.port.ingestFamilySos({
      familyId: rt.familyId,
      incidentId: inc.id,
      childName: rt.childName,
      lat: fix.lat,
      lon: fix.lon,
      accuracy: fix.accuracy,
      atMillis: inc.createdAt,
      kind: inc.source === 'request' ? 'request' : 'sos',
    });
  }

  // --- dispatcher → family ---

  private async onDispatcherEvent(e: DispatcherEvent): Promise<void> {
    if (!e.familyId) return;
    const rt = this.families.get(e.familyId);
    if (!rt) return;
    const out = outgoingFor(e);
    if (!out) return;
    const now = this.now();
    if (e.kind === 'status') {
      const prev = rt.sent.get(e.incidentId);
      const eta = typeof out.body.estimatedArrivalMin === 'number' ? out.body.estimatedArrivalMin : null;
      if (prev && prev.status === e.status) {
        const moved = eta !== null && (prev.eta === null || Math.abs(eta - prev.eta) >= 1);
        if (!moved || now - prev.at < DEFAULTS.etaMinIntervalMs) return;
      }
      rt.sent.set(e.incidentId, { status: e.status, eta, at: now });
      if (rt.sent.size > 50) rt.sent.delete(rt.sent.keys().next().value!);
    }
    const envelope = sealFamilyMessage(rt.key, rt.familyId, this.identity.deviceId, now, out.type, out.body);
    if (Buffer.byteLength(JSON.stringify(envelope), 'utf8') > DEFAULTS.envelopeMaxBytes) return;
    this.outbox.push({ familyId: rt.familyId, envelope, attempts: 0, nextAt: now, createdAt: now });
    while (this.outbox.length > DEFAULTS.outboxMax) this.outbox.shift();
    await this.flushOutbox();
  }

  /** Sends what is due, in order; retries with backoff (1 s doubling to 60 s), drops after 15 min. */
  flushOutbox(): Promise<void> {
    if (this.flushing) return this.flushing.then(() => this.flushOutbox());
    const run = async () => {
      const now = this.now();
      for (const item of [...this.outbox]) {
        if (!this.outbox.includes(item)) continue;
        const drop = () => (this.outbox = this.outbox.filter((o) => o !== item));
        if (!this.families.has(item.familyId) || now - item.createdAt > DEFAULTS.outboxMaxAgeMs || item.attempts >= DEFAULTS.outboxMaxAttempts) {
          drop();
          continue;
        }
        if (item.nextAt > now) continue;
        try {
          await this.relay.postMessage(item.familyId, item.envelope);
          drop();
        } catch (e) {
          this.noteRelayError(e);
          if (e instanceof RelayError && e.accessLost) {
            await this.markRemoved(item.familyId, e.code);
          } else if (e instanceof RelayError && (e.status === 400 || e.status === 413)) {
            drop();
          } else {
            item.attempts += 1;
            item.nextAt = now + Math.min(60_000, 1000 * 2 ** item.attempts);
          }
        }
      }
    };
    const p: Promise<void> = run().finally(() => {
      if (this.flushing === p) this.flushing = null;
    });
    this.flushing = p;
    return p;
  }

  /** Pending outgoing envelopes (tests). */
  outboxSize(): number {
    return this.outbox.length;
  }
}

const secretHash = (secret: Uint8Array) => createHash('sha256').update(secret).digest('hex');

/** Constant-time over the SHA-256 digests (both 32 bytes whatever the input). */
function secretMatches(secretB64u: string, storedHex: string): boolean {
  const given = Buffer.from(secretHash(b64u.decode(secretB64u)), 'hex');
  const stored = Buffer.from(storedHex, 'hex');
  return stored.length === given.length && timingSafeEqual(given, stored);
}

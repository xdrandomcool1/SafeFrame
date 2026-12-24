/**
 * Dispatcher cases (relay 1.23.0, docs/PAIRING_PROTOCOL.md §12). DEMO ONLY — no real emergency
 * service is behind it.
 *
 * A child's phone opens a case by itself when the parent switched the dispatcher on for that child.
 * The dispatcher gets the key of that one case and nothing else: not the family key, no other
 * message, no position outside an open case. Its answers go into the family's mailbox sealed with
 * the case key, so the apps receive them through their ordinary sync.
 *
 * The child's own end of the SOS does not close the case: it stops the position and is shown to the
 * dispatcher, because someone may have forced the child to end it.
 */
import { HttpError } from '../api/http-error.js';
import { b64u, open, type Envelope } from '../api/signature-crypto.js';
import type { DispatcherIncidentRow, Role, Store } from '../database/store-interface.js';
import type { AtRestSealer, BridgeIdentity } from './bridge/identity.js';
import { decodePlaintext, outgoingFor, sealFamilyMessage, type Fix, type WirePlaintext } from './bridge/wire.js';
import { caseStatusBody, parseCaseChat, parseCaseEnd, parseCaseLocation, parseCaseOpen, unwrapCaseKey, type CaseStatus } from './case-wire.js';
import type { DispatcherEvent } from './dispatcher-port.js';

/** Open cases of one family at the same time; a stuck phone cannot fill the dashboard. */
export const MAX_OPEN_CASES = 10;
const FUTURE_SKEW_MS = 5 * 60_000;

/** Puts an envelope from the dispatcher into the family's mailbox and wakes the phones. */
export type CaseDelivery = (familyId: string, senderId: string, envelope: Envelope) => Promise<unknown>;

const caseKeyLabel = (caseId: string) => `case-key|${caseId}`;

export class DispatcherCases {
  private readonly store: Store;
  private readonly identity: BridgeIdentity;
  private readonly sealer: AtRestSealer;
  private readonly now: () => number;
  private deliver: CaseDelivery = async () => {
    throw new Error('dispatcher cases: no delivery bound');
  };

  constructor(deps: { store: Store; identity: BridgeIdentity; sealer: AtRestSealer; now?: () => number }) {
    this.store = deps.store;
    this.identity = deps.identity;
    this.sealer = deps.sealer;
    this.now = deps.now ?? Date.now;
  }

  bindDelivery(deliver: CaseDelivery): void {
    this.deliver = deliver;
  }

  /** What the apps compare with the key they carry; they never take a key from here. */
  get publicInfo(): { deviceId: string; x25519Public: string } {
    return { deviceId: this.identity.deviceId, x25519Public: this.identity.x25519Public };
  }

  // --- family → dispatcher ---

  /** Returns false for a repeat of a case this child already opened (a retry after a lost answer). */
  async open(
    familyId: string,
    child: { id: string; x25519Public: string },
    req: { caseId: string; dispatcher: string; wrappedKey: Envelope; opening: Envelope },
  ): Promise<boolean> {
    if (req.dispatcher !== this.identity.deviceId) throw new HttpError(409, 'dispatcher_changed');
    const existing = await this.store.getDispatcherIncident(req.caseId);
    if (existing) {
      if (existing.familyId === familyId && existing.createdBy === child.id) return false;
      throw new HttpError(409, 'case_conflict');
    }
    let key: Buffer;
    try {
      key = unwrapCaseKey({
        dispatcherX25519Private: this.identity.x25519Private,
        dispatcherX25519Public: b64u.decode(this.identity.x25519Public),
        childX25519Public: b64u.decode(child.x25519Public),
        childDeviceId: child.id,
        caseId: req.caseId,
        wrapped: req.wrappedKey,
      });
    } catch {
      throw new HttpError(400, 'bad_case_key');
    }
    const pt = this.read(key, req.opening);
    const opening = pt.type === 'case_open' ? parseCaseOpen(pt.body) : null;
    if (!opening || opening.incidentId !== req.caseId) throw new HttpError(400, 'bad_case_message');
    const open = (await this.store.listDispatcherIncidents('active')).filter((i) => i.familyId === familyId);
    if (open.length >= MAX_OPEN_CASES) throw new HttpError(429, 'too_many_cases');

    const fix = opening.fix && this.clamped(opening.fix);
    await this.store.insertDispatcherIncident({
      id: req.caseId,
      familyId,
      childName: opening.childName ?? 'A gyerek',
      lat: fix?.lat ?? null,
      lon: fix?.lon ?? null,
      accuracy: fix?.accuracy ?? null,
      locatedAt: fix?.at ?? null,
      severity: 'HIGH',
      status: 'active',
      createdAt: this.clamp(opening.createdAt),
      updatedAt: this.now(),
      createdBy: child.id,
      sealedCaseKey: this.sealer.seal(caseKeyLabel(req.caseId), key),
    });
    const saved = await this.store.getDispatcherIncident(req.caseId);
    if (!saved || saved.familyId !== familyId || saved.createdBy !== child.id) {
      throw new HttpError(409, 'case_conflict');
    }
    await this.sendStatus(saved, 'received');
    return true;
  }

  /** Handles one message of an open case. True = the other family members should get it too. */
  async receive(familyId: string, caseId: string, sender: { deviceId: string; role: Role }, env: Envelope): Promise<boolean> {
    const row = await this.store.getDispatcherIncident(caseId);
    if (!row || row.familyId !== familyId || !row.createdBy) throw new HttpError(404, 'unknown_case');
    const key = this.keyOf(row);
    if (row.status !== 'active' || !key) throw new HttpError(409, 'case_closed');
    const pt = this.read(key, env);
    const creator = sender.role === 'CHILD' && sender.deviceId === row.createdBy;
    const bad = () => new HttpError(400, 'bad_case_message');
    switch (pt.type) {
      case 'case_location': {
        if (!creator) throw new HttpError(403, 'not_case_creator');
        if (row.familyEndedAt !== null) throw new HttpError(409, 'case_ended');
        const m = parseCaseLocation(pt.body);
        if (!m || m.incidentId !== caseId) throw bad();
        const fix = this.clamped(m.fix);
        if (row.locatedAt === null || fix.at > row.locatedAt) {
          await this.store.updateDispatcherIncident(caseId, { lat: fix.lat, lon: fix.lon, accuracy: fix.accuracy, locatedAt: fix.at, updatedAt: this.now() });
        }
        return false;
      }
      case 'case_end': {
        if (!creator) throw new HttpError(403, 'not_case_creator');
        const m = parseCaseEnd(pt.body);
        if (!m || m.incidentId !== caseId) throw bad();
        if (row.familyEndedAt === null) await this.store.updateDispatcherIncident(caseId, { familyEndedAt: this.clamp(m.at), updatedAt: this.now() });
        return false;
      }
      case 'case_chat': {
        if (sender.role === 'CHILD' && !creator) throw new HttpError(403, 'not_case_creator');
        const m = parseCaseChat(pt.body);
        if (!m || m.incidentId !== caseId) throw bad();
        await this.store.insertDispatcherChat({
          id: m.id, incidentId: caseId, reportId: null, senderType: 'family', senderName: m.senderName, message: m.message, createdAt: this.clamp(m.atMillis),
        });
        await this.store.updateDispatcherIncident(caseId, { updatedAt: this.now() });
        return true;
      }
      default:
        throw bad();
    }
  }

  /** The parent switched the dispatcher off: its keys to this family's open cases are gone at once. */
  async withdraw(familyId: string): Promise<void> {
    for (const row of await this.store.listDispatcherIncidents('active')) {
      if (row.familyId !== familyId || !row.sealedCaseKey) continue;
      await this.store.updateDispatcherIncident(row.id, { sealedCaseKey: null, familyEndedAt: row.familyEndedAt ?? this.now(), updatedAt: this.now() });
    }
  }

  // --- dispatcher → family ---

  /** Tells the family what happened to the case. After `closed` the key is deleted. */
  async sendStatus(row: DispatcherIncidentRow, status: CaseStatus): Promise<void> {
    await this.send(row, 'case_status', caseStatusBody({
      incidentId: row.id, status, atMillis: this.now(), organization: row.organization, reason: row.closeReason, note: row.closeNote,
    }));
    if (status === 'closed') await this.store.updateDispatcherIncident(row.id, { sealedCaseKey: null });
  }

  async sendEvent(row: DispatcherIncidentRow, event: Exclude<DispatcherEvent, { kind: 'status' }>): Promise<void> {
    const out = outgoingFor(event);
    if (!out) return;
    if (event.kind === 'chat') delete out.body.senderRole; // the envelope's sender says who wrote it
    await this.send(row, event.kind === 'chat' ? 'case_chat' : 'case_witness', out.body);
  }

  private async send(row: DispatcherIncidentRow, type: string, body: Record<string, unknown>): Promise<void> {
    // Re-read the incident from the store before unsealing so a concurrent withdraw()
    // (sealedCaseKey = null) cannot be bypassed by a caller's stale snapshot.
    const fresh = await this.store.getDispatcherIncident(row.id);
    if (!fresh || fresh.familyId !== row.familyId) return;
    const key = this.keyOf(fresh);
    if (!key) return;
    await this.deliver(fresh.familyId, this.identity.deviceId, sealFamilyMessage(key, fresh.familyId, this.identity.deviceId, this.now(), type, body));
  }

  // --- internals ---

  private keyOf(row: DispatcherIncidentRow): Buffer | null {
    return row.sealedCaseKey ? this.sealer.open(caseKeyLabel(row.id), row.sealedCaseKey) : null;
  }

  private read(key: Buffer, env: Envelope): WirePlaintext {
    let pt: WirePlaintext | null = null;
    try {
      pt = decodePlaintext(open(key, env));
    } catch {
      // wrong key or a changed envelope: the same answer as an unreadable text
    }
    if (!pt) throw new HttpError(400, 'bad_case_message');
    return pt;
  }

  private clamp(t: number): number {
    const now = this.now();
    if (!Number.isSafeInteger(t)) return now;
    if (t < 0) return 0;
    return t > now + FUTURE_SKEW_MS ? now : t;
  }
  private clamped(fix: Fix): Fix {
    return { ...fix, at: this.clamp(fix.at) };
  }
}

/**
 * The real DispatcherSimulationPort (src/dispatcher/dispatcher-port.ts): connects the encrypted
 * family bridge (src/dispatcher/bridge/) to the dashboard's store rows. DEMO ONLY — no real
 * emergency service is contacted, and since 2026-12-21 (owner's decision) no units are sent or
 * simulated either: the dashboard is a map + chat.
 *
 * Family → dispatcher: the bridge calls ingest*; they write dispatcher_incidents /
 * dispatcher_chat rows the dashboard already reads. Every call checks that the incident belongs
 * to the caller's familyId (docs/DISPATCHER_BRIDGE.md "What it reads"), so one family can never
 * touch another family's or a demo incident. A child's quiet request (§11b) is stored with
 * severity `REQUEST`, an SOS with `HIGH`.
 *
 * Dispatcher → family: the dashboard routes call the `DispatcherDashboardHooks` methods; they
 * become DispatcherEvents for `onEvent`; the bridge forwards only events of families that
 * invited it (others, e.g. `f_demo_*` incidents, are dropped there).
 */
import type { DispatcherIncidentRow, Store } from '../database/store-interface.js';
import type {
  DispatcherEvent,
  DispatcherSimulationPort,
  FamilyChatInput,
  FamilySosInput,
} from './dispatcher-port.js';

/** Severity the dashboard shows for a child's quiet "show me on the map" request (§11b). */
export const REQUEST_SEVERITY = 'REQUEST';

/** What the dashboard routes report, so the families that invited the dispatcher hear about it. */
export interface DispatcherDashboardHooks {
  dispatcherChat(incident: DispatcherIncidentRow, chat: { id: string; senderName: string; message: string; atMillis: number }): void;
  resolvedByDispatcher(incident: DispatcherIncidentRow): void;
  witnessReport(
    incident: DispatcherIncidentRow,
    report: { id: string; hasPhoto: boolean; description: string | null; lat: number; lon: number; atMillis: number },
  ): void;
}

export interface StorePortLogger {
  warn(obj: Record<string, unknown>, msg: string): void;
}

export interface StoreDispatcherPortDeps {
  store: Store;
  now?: () => number;
  log?: StorePortLogger;
}

const SEEN_CHAT_MAX = 2000;

export class StoreDispatcherPort implements DispatcherSimulationPort, DispatcherDashboardHooks {
  private readonly store: Store;
  private readonly now: () => number;
  private readonly log?: StorePortLogger;
  private readonly listeners = new Set<(event: DispatcherEvent) => void>();
  /** Time of the newest child fix per incident (the row's updatedAt also moves on resolve). */
  private readonly locationAt = new Map<string, number>();
  private readonly seenChat = new Set<string>();

  constructor(deps: StoreDispatcherPortDeps) {
    this.store = deps.store;
    this.now = deps.now ?? Date.now;
    this.log = deps.log;
  }

  onEvent(listener: (event: DispatcherEvent) => void): () => void {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  }

  private emit(event: DispatcherEvent): void {
    for (const l of this.listeners) {
      try {
        l(event);
      } catch (e) {
        this.log?.warn({ err: (e as Error).message, kind: event.kind }, 'dispatcher event listener failed');
      }
    }
  }

  /** The incident, only when it belongs to `familyId`. */
  private async ownIncident(familyId: string, incidentId: string): Promise<DispatcherIncidentRow | null> {
    const row = await this.store.getDispatcherIncident(incidentId);
    return row && row.familyId === familyId ? row : null;
  }

  // --- family → dispatcher (called by the bridge) ---

  async ingestFamilySos(input: FamilySosInput): Promise<{ incidentId: string; created: boolean }> {
    const existing = await this.store.getDispatcherIncident(input.incidentId);
    if (existing) {
      // Another family's id (or a demo row) is never refreshed from this family.
      if (existing.familyId === input.familyId && existing.status === 'active') {
        await this.updateFamilyLocation(input.familyId, input.incidentId, input.lat, input.lon, input.accuracy ?? null, input.atMillis);
      }
      return { incidentId: existing.id, created: false };
    }
    const t = this.now();
    const request = input.kind === 'request';
    await this.store.insertDispatcherIncident({
      id: input.incidentId,
      familyId: input.familyId,
      childName: input.childName || 'A gyerek',
      lat: input.lat,
      lon: input.lon,
      accuracy: input.accuracy ?? null,
      severity: request ? REQUEST_SEVERITY : 'HIGH',
      status: 'active',
      createdAt: input.atMillis,
      updatedAt: t,
    });
    this.locationAt.set(input.incidentId, input.atMillis);
    this.emit({
      kind: 'status',
      familyId: input.familyId,
      incidentId: input.incidentId,
      status: 'received',
      message: request ? 'A diszpécser látja a helyzetedet a térképen (DEMÓ).' : 'A diszpécser megkapta a riasztást (DEMÓ).',
      atMillis: t,
    });
    return { incidentId: input.incidentId, created: true };
  }

  async updateFamilyLocation(
    familyId: string,
    incidentId: string,
    lat: number,
    lon: number,
    accuracy: number | null,
    atMillis: number,
  ): Promise<void> {
    const row = await this.ownIncident(familyId, incidentId);
    if (!row || row.status !== 'active') return;
    const last = this.locationAt.get(incidentId) ?? row.createdAt;
    if (atMillis <= last) return;
    this.locationAt.set(incidentId, atMillis);
    await this.store.updateDispatcherIncident(incidentId, { lat, lon, accuracy, updatedAt: this.now() });
  }

  async ingestFamilyChat(input: FamilyChatInput): Promise<void> {
    if (this.seenChat.has(input.id)) return;
    const row = await this.ownIncident(input.familyId, input.incidentId);
    if (!row) return;
    this.rememberChat(input.id);
    try {
      await this.store.insertDispatcherChat({
        id: input.id,
        incidentId: row.id,
        reportId: null,
        senderType: 'family',
        senderName: input.senderName || (input.senderRole === 'CHILD' ? 'A gyerek' : 'Szülő'),
        message: input.message,
        createdAt: input.atMillis,
      });
    } catch (e) {
      // A duplicate id after a restart (the in-memory set is empty then) is not an error.
      this.log?.warn({ err: (e as Error).message }, 'family chat insert failed');
    }
  }

  async resolveFromFamily(familyId: string, incidentId: string, atMillis: number): Promise<void> {
    void atMillis; // the row records when the dispatcher applied it, not the child's clock
    const row = await this.ownIncident(familyId, incidentId);
    if (!row || row.status !== 'active') return;
    await this.store.updateDispatcherIncident(incidentId, { status: 'resolved', updatedAt: this.now() });
    this.locationAt.delete(incidentId);
  }

  private rememberChat(id: string): void {
    this.seenChat.add(id);
    if (this.seenChat.size > SEEN_CHAT_MAX) {
      const first = this.seenChat.values().next().value;
      if (first !== undefined) this.seenChat.delete(first);
    }
  }

  // --- dispatcher → family (called by the dashboard routes) ---

  dispatcherChat(incident: DispatcherIncidentRow, chat: { id: string; senderName: string; message: string; atMillis: number }): void {
    this.emit({
      kind: 'chat',
      familyId: incident.familyId,
      incidentId: incident.id,
      id: chat.id,
      senderName: chat.senderName,
      message: chat.message,
      atMillis: chat.atMillis,
    });
  }

  resolvedByDispatcher(incident: DispatcherIncidentRow): void {
    this.locationAt.delete(incident.id);
    this.emit({
      kind: 'status',
      familyId: incident.familyId,
      incidentId: incident.id,
      status: 'resolved',
      message: 'A diszpécser lezárta az esetet.',
      atMillis: this.now(),
    });
  }

  witnessReport(
    incident: DispatcherIncidentRow,
    report: { id: string; hasPhoto: boolean; description: string | null; lat: number; lon: number; atMillis: number },
  ): void {
    this.emit({
      kind: 'witness',
      familyId: incident.familyId,
      incidentId: incident.id,
      reportId: report.id,
      hasPhoto: report.hasPhoto,
      description: report.description ?? undefined,
      lat: report.lat,
      lon: report.lon,
      atMillis: report.atMillis,
    });
  }
}

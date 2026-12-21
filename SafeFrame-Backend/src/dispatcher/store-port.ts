/**
 * The real DispatcherSimulationPort (src/dispatcher/dispatcher-port.ts): connects the encrypted
 * family bridge (src/dispatcher/bridge/) to the dashboard's store rows and the simulated units
 * engine. DEMO ONLY — no real emergency service is contacted.
 *
 * Family → dispatcher: the bridge calls ingest*; they write dispatcher_incidents /
 * dispatcher_chat rows the dashboard already reads. Every call checks that the incident belongs
 * to the caller's familyId (docs/DISPATCHER_BRIDGE.md "What it reads"), so one family can never
 * touch another family's or a demo incident.
 *
 * Dispatcher → family: the dashboard routes call the `DispatcherDashboardHooks` methods, the
 * units engine reports arrivals, and a 30 s timer refreshes the ETA of units on the way. All of
 * them become DispatcherEvents for `onEvent`; the bridge forwards only events of families that
 * invited it (others, e.g. `f_demo_*` incidents, are dropped there).
 */
import type { DispatcherIncidentRow, Store } from '../database/store-interface.js';
import type {
  DispatcherEvent,
  DispatcherSimulationPort,
  FamilyChatInput,
  FamilySosInput,
} from './dispatcher-port.js';
import {
  simulatedUnitsEngine,
  toDispatcherRowStatus,
  unitEta,
  type SimulatedUnit,
  type SimulatedUnitsEngine,
  type UnitStatus,
} from './simulated-units.js';

/** What the dashboard routes report, so the families that invited the dispatcher hear about it. */
export interface DispatcherDashboardHooks {
  dispatcherChat(incident: DispatcherIncidentRow, chat: { id: string; senderName: string; message: string; atMillis: number }): void;
  unitsDispatched(incident: DispatcherIncidentRow, units: SimulatedUnit[]): void;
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
  engine?: SimulatedUnitsEngine;
  now?: () => number;
  /** ETA refresh for units on the way (default 30 s; the bridge resends only a ≥ 1 min change). */
  etaRefreshMs?: number;
  log?: StorePortLogger;
}

const SEEN_CHAT_MAX = 2000;
const UNIT_NAME: Record<SimulatedUnit['type'], string> = { police: 'rendőrautó', ambulance: 'mentő' };

export class StoreDispatcherPort implements DispatcherSimulationPort, DispatcherDashboardHooks {
  private readonly store: Store;
  private readonly engine: SimulatedUnitsEngine;
  private readonly now: () => number;
  private readonly etaRefreshMs: number;
  private readonly log?: StorePortLogger;
  private readonly listeners = new Set<(event: DispatcherEvent) => void>();
  /** Time of the newest child fix per incident (the row's updatedAt also moves on resolve). */
  private readonly locationAt = new Map<string, number>();
  private readonly seenChat = new Set<string>();
  private unsubscribeEngine: (() => void) | null = null;
  private etaTimer: ReturnType<typeof setInterval> | null = null;

  constructor(deps: StoreDispatcherPortDeps) {
    this.store = deps.store;
    this.engine = deps.engine ?? simulatedUnitsEngine;
    this.now = deps.now ?? Date.now;
    this.etaRefreshMs = deps.etaRefreshMs ?? 30_000;
    this.log = deps.log;
  }

  /** Subscribes to unit arrivals and starts the ETA refresh. Idempotent. */
  start(): void {
    if (!this.unsubscribeEngine) {
      this.unsubscribeEngine = this.engine.onTransition((unit, prev, incidentId) => {
        void this.onUnitTransition(unit, prev, incidentId);
      });
    }
    if (!this.etaTimer && this.etaRefreshMs > 0) {
      this.etaTimer = setInterval(() => void this.refreshEtas(), this.etaRefreshMs);
      this.etaTimer.unref?.();
    }
  }

  stop(): void {
    this.unsubscribeEngine?.();
    this.unsubscribeEngine = null;
    if (this.etaTimer) clearInterval(this.etaTimer);
    this.etaTimer = null;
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
    await this.store.insertDispatcherIncident({
      id: input.incidentId,
      familyId: input.familyId,
      childName: input.childName || 'A gyerek',
      lat: input.lat,
      lon: input.lon,
      accuracy: input.accuracy ?? null,
      severity: 'HIGH',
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
      message: 'A diszpécser megkapta a riasztást (DEMÓ).',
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

  unitsDispatched(incident: DispatcherIncidentRow, units: SimulatedUnit[]): void {
    if (units.length === 0) return;
    const counts = new Map<SimulatedUnit['type'], number>();
    for (const u of units) counts.set(u.type, (counts.get(u.type) ?? 0) + 1);
    const what = [...counts].map(([type, n]) => `${n} ${UNIT_NAME[type]}`).join(', ');
    this.emitEta(incident, units, `Úton: ${what} (szimulált egység).`);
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

  // --- units engine ---

  private emitEta(incident: DispatcherIncidentRow, units: SimulatedUnit[], message: string): void {
    let eta: number | undefined;
    for (const u of units) {
      const e = unitEta(u, incident).etaMin;
      if (e !== null && (eta === undefined || e < eta)) eta = e;
    }
    this.emit({
      kind: 'status',
      familyId: incident.familyId,
      incidentId: incident.id,
      status: 'units_dispatched',
      message,
      estimatedArrivalMin: eta === undefined ? undefined : Math.max(0, Math.min(180, eta)),
      atMillis: this.now(),
    });
  }

  private async onUnitTransition(unit: SimulatedUnit, _prev: UnitStatus, incidentId: string | null): Promise<void> {
    try {
      const row = await this.store.getDispatchedUnit(unit.id);
      if (row) await this.store.updateDispatchedUnit(unit.id, { status: toDispatcherRowStatus(unit.status), lat: unit.lat, lon: unit.lon, updatedAt: this.now() });
      if (unit.status !== 'on_scene' || !incidentId) return;
      const incident = await this.store.getDispatcherIncident(incidentId);
      if (!incident || incident.status !== 'active') return;
      this.emit({
        kind: 'status',
        familyId: incident.familyId,
        incidentId: incident.id,
        status: 'on_scene',
        message: `A ${UNIT_NAME[unit.type]} a helyszínre ért (szimulált).`,
        estimatedArrivalMin: 0,
        atMillis: this.now(),
      });
    } catch (e) {
      this.log?.warn({ err: (e as Error).message, unit: unit.id }, 'unit transition handling failed');
    }
  }

  /** ETA of incidents whose units are all still on the way (none on scene yet). */
  async refreshEtas(): Promise<void> {
    const byIncident = new Map<string, SimulatedUnit[]>();
    for (const u of this.engine.getActiveUnits()) {
      if (!u.targetIncidentId) continue;
      const list = byIncident.get(u.targetIncidentId) ?? [];
      list.push(u);
      byIncident.set(u.targetIncidentId, list);
    }
    for (const [incidentId, units] of byIncident) {
      if (units.some((u) => u.status === 'on_scene')) continue;
      const enRoute = units.filter((u) => u.status === 'en_route');
      if (enRoute.length === 0) continue;
      try {
        const incident = await this.store.getDispatcherIncident(incidentId);
        if (!incident || incident.status !== 'active') continue;
        this.emitEta(incident, enRoute, 'Az egység úton van (szimulált).');
      } catch (e) {
        this.log?.warn({ err: (e as Error).message, incidentId }, 'eta refresh failed');
      }
    }
  }
}

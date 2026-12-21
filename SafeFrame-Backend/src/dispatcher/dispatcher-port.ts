/**
 * Contract between the dispatcher simulation (incidents, units, timeline) and the encrypted
 * family bridge (src/dispatcher/bridge/). DEMO ONLY — no real emergency service.
 *
 * Direction family → dispatcher: the bridge decrypts a family's SOS envelopes and calls the
 * ingest* methods. Direction dispatcher → family: the simulation emits DispatcherEvents and the
 * bridge encrypts them as `dispatcher_status` / `dispatcher_chat` / `witness_report_alert`
 * (docs/PAIRING_PROTOCOL.md §11) for families that invited the dispatcher (§11a).
 *
 * Incident ids: an incident created from a family SOS uses the SOS 2.0 incident id (uuid) as its
 * own id, so the apps can attach dispatcher status to the matching SOS card. A legacy-only SOS
 * (no sos_incident within the window) gets a fresh uuid.
 */
export type DispatcherIncidentStatus = 'received' | 'units_dispatched' | 'on_scene' | 'resolved';

export interface FamilySosInput {
  familyId: string;
  incidentId: string;
  /** Display name the parent gave at join (≤ 40 chars), never empty: "A gyerek" fallback. */
  childName: string;
  lat: number;
  lon: number;
  accuracy?: number | null;
  atMillis: number;
  /** 'request' = the child's quiet dispatcher_request (§11b), not an emergency. Default 'sos'. */
  kind?: 'sos' | 'request';
}

export interface FamilyChatInput {
  familyId: string;
  incidentId: string;
  id: string;
  senderName: string;
  senderRole: 'PARENT' | 'CHILD';
  message: string;
  atMillis: number;
}

export type DispatcherEvent =
  | {
      kind: 'status';
      /** null for incidents that did not come from a bridged family (demo/seed incidents). */
      familyId: string | null;
      incidentId: string;
      status: DispatcherIncidentStatus;
      /** ≤ 120 chars, Hungarian. */
      message?: string;
      /** 0..180 */
      estimatedArrivalMin?: number;
      atMillis: number;
    }
  | {
      kind: 'chat';
      familyId: string | null;
      incidentId: string;
      id: string;
      senderName: string;
      /** ≤ 280 chars */
      message: string;
      atMillis: number;
    }
  | {
      kind: 'witness';
      familyId: string | null;
      incidentId: string;
      reportId: string;
      hasPhoto: boolean;
      description?: string;
      lat?: number;
      lon?: number;
      atMillis: number;
    };

export interface DispatcherSimulationPort {
  /** Creates (or, for a known id, refreshes) the incident. Emits a 'received' status when created. */
  ingestFamilySos(input: FamilySosInput): Promise<{ incidentId: string; created: boolean }>;
  /** Newer child location for an open incident; older-than-stored fixes are ignored. */
  updateFamilyLocation(familyId: string, incidentId: string, lat: number, lon: number, accuracy: number | null, atMillis: number): Promise<void>;
  /** A family member's reply in the dispatcher chat (dispatcher_chat from PARENT/CHILD). */
  ingestFamilyChat(input: FamilyChatInput): Promise<void>;
  /** The child closed the SOS (sos_resolve) — the dispatcher incident is resolved too. */
  resolveFromFamily(familyId: string, incidentId: string, atMillis: number): Promise<void>;
  /** Subscribe to dispatcher → family events. Returns an unsubscribe function. */
  onEvent(listener: (event: DispatcherEvent) => void): () => void;
}

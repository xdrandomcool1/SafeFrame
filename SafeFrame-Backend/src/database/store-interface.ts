// Everything the relay persists. Note what is absent: no names, no minutes, no categories,
// no plaintext of any kind. `envelope` is opaque ciphertext JSON.

import { sha256 } from '../api/signature-crypto.js';

export type Platform = 'ios' | 'android';
/**
 * 4.1.0 dispatcher demo: 'DISPATCHER' is a virtual family member — the dispatcher web dashboard
 * registers a device identity and joins the family with this role, then posts E2E-encrypted
 * envelopes like any other member. The relay still sees only ciphertext; the apps accept its
 * messages because the sender is in the member list and the role row says DISPATCHER.
 * See docs/PAIRING_PROTOCOL.md §11.
 */
export type Role = 'PARENT' | 'CHILD' | 'DISPATCHER';

export interface DeviceRow {
  id: string;
  ed25519Public: string;
  x25519Public: string;
  platform: Platform;
  pushToken: string | null;
  createdAt: number;
}

export interface MemberRow {
  familyId: string;
  deviceId: string;
  role: Role;
  ackCursor: number;
  joinedAt: number;
}

export type PairingStatus = 'open' | 'claimed' | 'confirmed';

export interface PairingRow {
  sid: string;
  codeHash: string;
  childDeviceId: string;
  childFamilyId: string | null;
  parentDeviceId: string | null;
  familyId: string | null;
  /** Family key wrapped under the pairing key, by whichever side already had a family. */
  wrappedKeyFromParent: string | null;
  wrappedKeyFromChild: string | null;
  attempts: number;
  status: PairingStatus;
  expiresAt: number;
  /**
   * 1.11.0: the family PIN check (docs/PAIRING_PROTOCOL.md §3a). The child's PBKDF2 salt and
   * rounds, and `verifier` = HMAC-SHA256(QR secret, PBKDF2 hash). The QR secret never reaches the
   * relay, so these three cannot be brute-forced here. All null = a legacy (2.14.x) session.
   */
  pinSalt: string | null;
  pinIter: number | null;
  pinVerifier: string | null;
  /** Wrong PINs in this session; the session is deleted at `LIMITS.pinMaxAttempts`. */
  pinAttempts: number;
  /** The parent's proof for the child's own check (bound to the parent's key); opaque here. */
  pinConfirm: string | null;
}

/**
 * 1.11.0: wrong-PIN lockout per child device, across sessions. A session dies after
 * `LIMITS.pinMaxAttempts` wrong PINs; each death locks the child device out of new sessions for
 * 15 min, doubling up to 24 h. A correct PIN clears the row.
 */
export interface PinLockRow {
  deviceId: string;
  /** Sessions that ran out of PIN attempts since the last correct PIN. */
  lockouts: number;
  lockedUntil: number;
}

export interface MessageRow {
  cursor: number;
  id: string;
  familyId: string;
  sender: string;
  envelope: string;
  expiresAt: number;
}

/**
 * Audit finding (GDPR erasure): `messages.sender` has no foreign key, so deleting a device leaves
 * the messages it sent behind in every family that still has members, with the sender id and the
 * ciphertext metadata readable until the mailbox TTL purges them. `anonymizeDeviceMessages` is the
 * store-level fix: the sender becomes an unlinkable pseudonym and the payload is wiped. The
 * DELETE /devices/:id route must call it (docs/GDPR_DELETION.md).
 */
export const ANONYMIZED_SENDER_PREFIX = 'deleted_';

/**
 * The pseudonym a deleted device's messages keep. The device id is itself a 132-bit key hash, so
 * a plain SHA-256 of it cannot be reversed, and the original id is gone from every other table
 * once deleteDevice has run: the messages stay deliverable but no longer identify anyone.
 */
export function anonymizedSenderFor(deviceId: string): string {
  return ANONYMIZED_SENDER_PREFIX + sha256(deviceId).toString('hex').slice(0, 16);
}

/**
 * Defense in depth under the http layer's own validation: a familyId is an opaque relay-generated
 * id (`f_` + base64url, docs/PAIRING_PROTOCOL.md). Reads treat a malformed id as "no such family"
 * (empty result, exactly like an unknown id); writes that would persist one refuse it.
 */
export const FAMILY_ID_PATTERN = /^[A-Za-z0-9_-]{1,64}$/;
export function isValidFamilyId(familyId: string): boolean {
  return FAMILY_ID_PATTERN.test(familyId);
}

/** GDPR Art. 20 export: everything the relay holds about one family, as plain JSON-able rows. */
export interface FamilyDataExport {
  family: { id: string; createdAt: number } | null;
  members: MemberRow[];
  messages: MessageRow[];
  backups: BackupRow[];
}

/**
 * Optional parent account (Google sign-in) for restoring a family on a new phone. The id is a
 * hash of the Google subject; no e-mail or name is stored. `blob` is the family key sealed under
 * a key derived from the parent's 12-character restore code, which the relay never sees.
 */
export interface BackupRow {
  accountId: string;
  familyId: string;
  blob: string;
  /** SHA-256 of a proof key derived from the family key; restoring must present the proof. */
  verifier: string;
  updatedAt: number;
}

// --- Dispatcher system (demo competition: SOS map, witness reports, chat, simulated units) ---
// These tables are separate from the E2E wire protocol. The relay never sees plaintext family
// messages; dispatcher incidents are reported through their own endpoint for the demo.

export type DispatcherIncidentStatus = 'active' | 'resolved';

export interface DispatcherIncidentRow {
  id: string;
  familyId: string;
  childName: string;
  /** Null until the phone knows where it is: an SOS without a position still reaches the dispatcher. */
  lat: number | null;
  lon: number | null;
  accuracy: number | null;
  severity: string;
  status: DispatcherIncidentStatus;
  createdAt: number;
  updatedAt: number;
  // 1.23.0 (PAIRING_PROTOCOL.md §12)
  /** Time of the stored position, on the child's clock. */
  locatedAt: number | null;
  /** The organization that took the case; null = new, visible to every one of them. */
  organization: string | null;
  takenAt: number | null;
  closeReason: DispatcherCloseReason | null;
  closeNote: string | null;
  /** When the child ended its SOS. The case stays open until the dispatcher closes it. */
  familyEndedAt: number | null;
  /** The child device that opened the case; null for demo and §11a incidents. */
  createdBy: string | null;
  /** The key of this one case, sealed at rest; null once closed or when the parent withdrew. */
  sealedCaseKey: string | null;
}

export const DISPATCHER_CLOSE_REASONS = ['SAFE', 'FALSE_ALARM', 'HANDED_OVER', 'UNREACHABLE'] as const;
export type DispatcherCloseReason = (typeof DISPATCHER_CLOSE_REASONS)[number];

type CaseFields = 'locatedAt' | 'organization' | 'takenAt' | 'closeReason' | 'closeNote' | 'familyEndedAt' | 'createdBy' | 'sealedCaseKey';
/** A new incident; the §12 fields are null unless given. */
export type NewDispatcherIncident = Omit<DispatcherIncidentRow, CaseFields> & Partial<Pick<DispatcherIncidentRow, CaseFields>>;

export interface WitnessReportRow {
  id: string;
  incidentId: string | null;
  lat: number;
  lon: number;
  description: string | null;
  photoPath: string;
  photoMime: string;
  createdAt: number;
}

/** 'family' = a parent's or the child's reply that came in through the encrypted bridge. */
export type ChatSenderType = 'dispatcher' | 'witness' | 'family';

export interface DispatcherChatRow {
  id: string;
  incidentId: string | null;
  reportId: string | null;
  senderType: ChatSenderType;
  senderName: string;
  message: string;
  createdAt: number;
}

export type DispatchedUnitType = 'police' | 'ambulance';
export type DispatchedUnitStatus = 'dispatched' | 'on_scene' | 'returned';

export interface DispatchedUnitRow {
  id: string;
  incidentId: string;
  unitType: DispatchedUnitType;
  unitCount: number;
  status: DispatchedUnitStatus;
  lat: number | null;
  lon: number | null;
  createdAt: number;
  updatedAt: number;
}

// --- Dispatcher bridge (demo, docs/DISPATCHER_BRIDGE.md, PAIRING_PROTOCOL.md §11a) ---
// ADD-ONLY block owned by the encrypted family bridge (src/dispatcher/bridge/). Kept separate
// from the dispatcher simulation's rows above so the two can be merged independently.

/** The bridge's own device identity (x25519 + ed25519 private keys), sealed with SF_DISPATCHER_BRIDGE_SECRET. */
export interface DispatcherBridgeIdentityRow {
  id: string;
  sealed: string;
  createdAt: number;
}

/** A single-use dashboard invite (15 min). Only a SHA-256 of the 16-byte secret is kept. */
export interface DispatcherBridgeInviteRow {
  id: string;
  secretHash: string;
  expiresAt: number;
  usedAt: number | null;
  createdAt: number;
}

export type DispatcherBridgeFamilyState = 'active' | 'removed';

/** A family that invited the dispatcher. `sealedFamilyKey` is null once removed (key deleted). */
export interface DispatcherBridgeFamilyRow {
  familyId: string;
  childName: string;
  parentDeviceId: string;
  sealedFamilyKey: string | null;
  cursor: number;
  joinedAt: number;
  lastSeenAt: number | null;
  state: DispatcherBridgeFamilyState;
}

// --- Dispatcher access (relay 1.22.0, docs/DISPATCHER_ACCESS.md) ---

/** One person of one organization. Without a password hash the account is still being set up. */
export interface DispatcherAccountRow {
  id: string;
  organization: string;
  name: string;
  /** Lower case, unique. */
  email: string;
  passwordHash: string | null;
  sealedTotpSecret: string;
  /** The newest TOTP time step that was accepted; a code never works twice. */
  totpLastStep: number;
  /** SHA-256 of the one-time setup token; null once used. */
  setupHash: string | null;
  setupExpiresAt: number | null;
  createdAt: number;
  lastLoginAt: number | null;
}

export interface DispatcherSessionRow {
  tokenHash: string;
  accountId: string;
  createdAt: number;
  expiresAt: number;
}

export interface DispatcherAuditRow {
  seq: number;
  at: number;
  accountId: string | null;
  actor: string;
  organization: string;
  action: string;
  target: string | null;
}

export interface Store {
  getDevice(id: string): Promise<DeviceRow | null>;
  insertDevice(row: DeviceRow): Promise<void>;
  setPushToken(id: string, token: string | null): Promise<void>;
  /** Erases the device, its memberships, nonces and families left without members. */
  deleteDevice(id: string): Promise<void>;
  /**
   * GDPR erasure (docs/GDPR_DELETION.md): anonymizes the sender of every message the device sent
   * (to `deleted_<hash>`, unlinkable without the deleted id) and wipes the payload. Returns how
   * many messages were anonymized. Idempotent: a second call anonymizes nothing.
   */
  anonymizeDeviceMessages(deviceId: string): Promise<number>;
  /**
   * GDPR Art. 20 data export (docs/GDPR_DELETION.md): every row the relay holds for one family.
   * Null when the family does not exist (or the id is malformed).
   */
  exportFamilyData(familyId: string): Promise<FamilyDataExport | null>;

  /** Returns false when the nonce was already used (replay). */
  useNonce(deviceId: string, nonce: string, expiresAt: number): Promise<boolean>;

  /** Creates the family; an existing one is left as it is (a repeated pairing confirm). */
  createFamily(id: string, now: number): Promise<void>;
  familyOf(deviceId: string): Promise<string | null>;
  /**
   * 1.14.0: every family the device is a member of, oldest membership first. A child is in one;
   * a parent with several children is in one family per child (docs/PAIRING_PROTOCOL.md §3).
   */
  familiesOf(deviceId: string): Promise<{ familyId: string; role: Role }[]>;
  members(familyId: string): Promise<MemberRow[]>;
  /** No-op for a member; throws when the family does not exist. */
  addMember(row: MemberRow): Promise<void>;
  /** Removes the member; deletes the family (and its mailbox) if it becomes empty. */
  removeMember(familyId: string, deviceId: string): Promise<void>;
  setAckCursor(familyId: string, deviceId: string, cursor: number): Promise<void>;
  /** 1.19.2: the newest cursor in the family's mailbox (0 when empty); the ack and join clamps. */
  maxCursor(familyId: string): Promise<number>;

  insertPairing(row: PairingRow): Promise<void>;
  getPairing(sid: string): Promise<PairingRow | null>;
  updatePairing(sid: string, patch: Partial<PairingRow>): Promise<void>;
  /**
   * 1.19.2: claims a session atomically — the patch applies only while the status is still
   * 'open'. Returns false when another claim won the race (the route answers 409 already_claimed).
   */
  claimPairing(sid: string, patch: Partial<PairingRow>): Promise<boolean>;
  /**
   * Atomically counts one try against an open session. Returns the new count, or null when the
   * session is gone or no longer open. Parallel requests each get their own number.
   */
  countPairingTry(sid: string, counter: 'attempts' | 'pinAttempts'): Promise<number | null>;
  deletePairing(sid: string): Promise<void>;

  /** 1.11.0: the child device's wrong-PIN lockout, or null. */
  getPinLock(deviceId: string): Promise<PinLockRow | null>;
  /** Atomically adds one lockout; `lockedUntil` gets the new number of lockouts. */
  addPinLockout(deviceId: string, lockedUntil: (lockouts: number) => number): Promise<PinLockRow>;
  clearPinLock(deviceId: string): Promise<void>;

  /** Returns the new cursor, or null when the id already exists (idempotent retry). */
  insertMessage(row: Omit<MessageRow, 'cursor'>): Promise<number | null>;
  messagesSince(familyId: string, excludeSender: string, since: number, limit: number): Promise<MessageRow[]>;

  /** Creates the account if needed and links the device to it (a device has one account). */
  linkAccount(accountId: string, deviceId: string, now: number): Promise<void>;
  accountOf(deviceId: string): Promise<string | null>;
  accountDevices(accountId: string): Promise<string[]>;
  putBackup(row: BackupRow): Promise<void>;
  /** 1.14.0: drops one family's backup (the parent removed that child on its phone). */
  deleteBackup(accountId: string, familyId: string): Promise<void>;
  backups(accountId: string): Promise<BackupRow[]>;
  /** Removes the account, its device links and backups. */
  deleteAccount(accountId: string): Promise<void>;

  /**
   * TTL purge: expired pairings, nonces, messages, messages every recipient acked, and device rows
   * older than the inactivity window that belong to no family (1.19.2). Kept: a device in a live
   * pairing (it joins its family only at confirm) and `protectedDeviceIds` (the dispatcher bridge,
   * which is in no family when it only handles §12 cases).
   */
  purge(
    now: number,
    protectedDeviceIds?: ReadonlySet<string> | readonly string[],
  ): Promise<{ pairings: number; nonces: number; messages: number; devices: number }>;
  /** Relay 1.7.0 (`GET /ready`): throws when the database cannot be reached. */
  ping(): Promise<void>;
  close(): Promise<void>;

  // --- Dispatcher system (demo) ---

  insertDispatcherIncident(row: NewDispatcherIncident): Promise<void>;
  getDispatcherIncident(id: string): Promise<DispatcherIncidentRow | null>;
  listDispatcherIncidents(status?: DispatcherIncidentStatus): Promise<DispatcherIncidentRow[]>;
  updateDispatcherIncident(id: string, patch: Partial<DispatcherIncidentRow>): Promise<void>;
  /** 1.23.0: atomically gives an open, untaken case to the organization; false = someone else has it, or it is closed. */
  takeDispatcherIncident(id: string, organization: string, at: number): Promise<boolean>;
  /**
   * Atomically changes a case only while it is open and belongs to `organization` (hand back,
   * close). Returns the changed row, or null when it was closed or taken over in the meantime.
   */
  updateTakenDispatcherIncident(
    id: string,
    organization: string,
    patch: Partial<DispatcherIncidentRow>,
  ): Promise<DispatcherIncidentRow | null>;
  /** 1.23.0: deletes cases not touched since `before`, with their chat. Returns how many. */
  purgeDispatcherIncidents(before: number): Promise<number>;
  /** 1.23.0: the parent's switch for this child (§12). */
  dispatcherSharing(familyId: string): Promise<boolean>;
  setDispatcherSharing(familyId: string, on: boolean): Promise<void>;

  insertWitnessReport(row: WitnessReportRow): Promise<void>;
  getWitnessReport(id: string): Promise<WitnessReportRow | null>;
  listWitnessReports(incidentId?: string): Promise<WitnessReportRow[]>;
  /** Deletes the reports and their chat threads (the photo files belong to WitnessPhotos). */
  deleteWitnessReports(ids: string[]): Promise<void>;

  insertDispatcherChat(row: DispatcherChatRow): Promise<void>;
  listDispatcherChat(incidentId: string): Promise<DispatcherChatRow[]>;
  listWitnessChat(reportId: string): Promise<DispatcherChatRow[]>;

  insertDispatchedUnit(row: DispatchedUnitRow): Promise<void>;
  getDispatchedUnit(id: string): Promise<DispatchedUnitRow | null>;
  listDispatchedUnits(incidentId?: string): Promise<DispatchedUnitRow[]>;
  listActiveDispatchedUnits(): Promise<DispatchedUnitRow[]>;
  updateDispatchedUnit(id: string, patch: Partial<DispatchedUnitRow>): Promise<void>;

  // --- Dispatcher bridge (demo) — ADD-ONLY block, see DispatcherBridge*Row above ---

  /** The stored identity, or null. */
  getDispatcherBridgeIdentity(id: string): Promise<DispatcherBridgeIdentityRow | null>;
  /** Inserts the identity unless one exists (first write wins); returns the stored row. */
  initDispatcherBridgeIdentity(row: DispatcherBridgeIdentityRow): Promise<DispatcherBridgeIdentityRow>;
  insertDispatcherBridgeInvite(row: DispatcherBridgeInviteRow): Promise<void>;
  getDispatcherBridgeInvite(id: string): Promise<DispatcherBridgeInviteRow | null>;
  /** Atomically marks the invite used while it is unused and unexpired; false = someone else won / expired. */
  useDispatcherBridgeInvite(id: string, now: number): Promise<boolean>;
  /** Drops invites that expired before [before]; returns how many. */
  deleteExpiredDispatcherBridgeInvites(before: number): Promise<number>;
  /** Inserts or replaces the family's row (a re-invite after removal replaces it). */
  upsertDispatcherBridgeFamily(row: DispatcherBridgeFamilyRow): Promise<void>;
  getDispatcherBridgeFamily(familyId: string): Promise<DispatcherBridgeFamilyRow | null>;
  /** Every bridged family, oldest join first. */
  listDispatcherBridgeFamilies(): Promise<DispatcherBridgeFamilyRow[]>;
  updateDispatcherBridgeFamily(familyId: string, patch: Partial<Omit<DispatcherBridgeFamilyRow, 'familyId'>>): Promise<void>;

  // --- Dispatcher access (relay 1.22.0) ---

  /** False when the e-mail address already has an account. */
  insertDispatcherAccount(row: DispatcherAccountRow): Promise<boolean>;
  getDispatcherAccount(id: string): Promise<DispatcherAccountRow | null>;
  getDispatcherAccountByEmail(email: string): Promise<DispatcherAccountRow | null>;
  getDispatcherAccountBySetupHash(setupHash: string): Promise<DispatcherAccountRow | null>;
  /** Oldest first. */
  listDispatcherAccounts(): Promise<DispatcherAccountRow[]>;
  updateDispatcherAccount(id: string, patch: Partial<Omit<DispatcherAccountRow, 'id'>>): Promise<void>;
  /** Deletes the account and its sessions; the audit log stays. */
  deleteDispatcherAccount(id: string): Promise<void>;
  /** Atomically moves the last accepted TOTP step forward; false = this step (or a later one) was already used. */
  useDispatcherTotpStep(id: string, step: number): Promise<boolean>;
  insertDispatcherSession(row: DispatcherSessionRow): Promise<void>;
  getDispatcherSession(tokenHash: string): Promise<DispatcherSessionRow | null>;
  deleteDispatcherSession(tokenHash: string): Promise<void>;
  deleteDispatcherSessionsOf(accountId: string): Promise<void>;
  insertDispatcherAudit(row: Omit<DispatcherAuditRow, 'seq'>): Promise<void>;
  /** Newest first; `before` = only rows with a smaller `seq`. */
  listDispatcherAudit(limit: number, before?: number): Promise<DispatcherAuditRow[]>;
  /** Drops sessions expired at `now` and audit rows older than `auditBefore`. */
  purgeDispatcherAccess(now: number, auditBefore: number): Promise<{ sessions: number; audit: number }>;
}

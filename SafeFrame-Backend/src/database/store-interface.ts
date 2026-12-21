// Everything the relay persists. Note what is absent: no names, no minutes, no categories,
// no plaintext of any kind. `envelope` is opaque ciphertext JSON.

export type Platform = 'ios' | 'android';
export type Role = 'PARENT' | 'CHILD';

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
  lat: number;
  lon: number;
  accuracy: number | null;
  severity: string;
  status: DispatcherIncidentStatus;
  createdAt: number;
  updatedAt: number;
}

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

export type ChatSenderType = 'dispatcher' | 'witness';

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

export interface Store {
  getDevice(id: string): Promise<DeviceRow | null>;
  insertDevice(row: DeviceRow): Promise<void>;
  setPushToken(id: string, token: string | null): Promise<void>;
  /** Erases the device, its memberships, nonces and families left without members. */
  deleteDevice(id: string): Promise<void>;

  /** Returns false when the nonce was already used (replay). */
  useNonce(deviceId: string, nonce: string, expiresAt: number): Promise<boolean>;

  createFamily(id: string, now: number): Promise<void>;
  familyOf(deviceId: string): Promise<string | null>;
  /**
   * 1.14.0: every family the device is a member of, oldest membership first. A child is in one;
   * a parent with several children is in one family per child (docs/PAIRING_PROTOCOL.md §3).
   */
  familiesOf(deviceId: string): Promise<{ familyId: string; role: Role }[]>;
  members(familyId: string): Promise<MemberRow[]>;
  addMember(row: MemberRow): Promise<void>;
  /** Removes the member; deletes the family (and its mailbox) if it becomes empty. */
  removeMember(familyId: string, deviceId: string): Promise<void>;
  setAckCursor(familyId: string, deviceId: string, cursor: number): Promise<void>;

  insertPairing(row: PairingRow): Promise<void>;
  getPairing(sid: string): Promise<PairingRow | null>;
  updatePairing(sid: string, patch: Partial<PairingRow>): Promise<void>;
  deletePairing(sid: string): Promise<void>;

  /** 1.11.0: the child device's wrong-PIN lockout, or null. */
  getPinLock(deviceId: string): Promise<PinLockRow | null>;
  putPinLock(row: PinLockRow): Promise<void>;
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

  /** TTL purge: expired pairings, nonces, messages, and messages every recipient acked. */
  purge(now: number): Promise<{ pairings: number; nonces: number; messages: number }>;
  /** Relay 1.7.0 (`GET /ready`): throws when the database cannot be reached. */
  ping(): Promise<void>;
  close(): Promise<void>;

  // --- Dispatcher system (demo) ---

  insertDispatcherIncident(row: DispatcherIncidentRow): Promise<void>;
  getDispatcherIncident(id: string): Promise<DispatcherIncidentRow | null>;
  listDispatcherIncidents(status?: DispatcherIncidentStatus): Promise<DispatcherIncidentRow[]>;
  updateDispatcherIncident(id: string, patch: Partial<DispatcherIncidentRow>): Promise<void>;

  insertWitnessReport(row: WitnessReportRow): Promise<void>;
  getWitnessReport(id: string): Promise<WitnessReportRow | null>;
  listWitnessReports(incidentId?: string): Promise<WitnessReportRow[]>;

  insertDispatcherChat(row: DispatcherChatRow): Promise<void>;
  listDispatcherChat(incidentId: string): Promise<DispatcherChatRow[]>;
  listWitnessChat(reportId: string): Promise<DispatcherChatRow[]>;

  insertDispatchedUnit(row: DispatchedUnitRow): Promise<void>;
  getDispatchedUnit(id: string): Promise<DispatchedUnitRow | null>;
  listDispatchedUnits(incidentId?: string): Promise<DispatchedUnitRow[]>;
  listActiveDispatchedUnits(): Promise<DispatchedUnitRow[]>;
  updateDispatchedUnit(id: string, patch: Partial<DispatchedUnitRow>): Promise<void>;
}

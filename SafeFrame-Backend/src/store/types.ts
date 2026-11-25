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
  members(familyId: string): Promise<MemberRow[]>;
  addMember(row: MemberRow): Promise<void>;
  /** Removes the member; deletes the family (and its mailbox) if it becomes empty. */
  removeMember(familyId: string, deviceId: string): Promise<void>;
  setAckCursor(familyId: string, deviceId: string, cursor: number): Promise<void>;

  insertPairing(row: PairingRow): Promise<void>;
  getPairing(sid: string): Promise<PairingRow | null>;
  updatePairing(sid: string, patch: Partial<PairingRow>): Promise<void>;
  deletePairing(sid: string): Promise<void>;

  /** Returns the new cursor, or null when the id already exists (idempotent retry). */
  insertMessage(row: Omit<MessageRow, 'cursor'>): Promise<number | null>;
  messagesSince(familyId: string, excludeSender: string, since: number, limit: number): Promise<MessageRow[]>;

  /** Creates the account if needed and links the device to it (a device has one account). */
  linkAccount(accountId: string, deviceId: string, now: number): Promise<void>;
  accountOf(deviceId: string): Promise<string | null>;
  accountDevices(accountId: string): Promise<string[]>;
  putBackup(row: BackupRow): Promise<void>;
  backups(accountId: string): Promise<BackupRow[]>;
  /** Removes the account, its device links and backups. */
  deleteAccount(accountId: string): Promise<void>;

  /** TTL purge: expired pairings, nonces, messages, and messages every recipient acked. */
  purge(now: number): Promise<{ pairings: number; nonces: number; messages: number }>;
  /** Relay 1.7.0 (`GET /ready`): throws when the database cannot be reached. */
  ping(): Promise<void>;
  close(): Promise<void>;
}

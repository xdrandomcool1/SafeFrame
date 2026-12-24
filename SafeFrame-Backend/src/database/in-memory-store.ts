import {
  anonymizedSenderFor,
  isValidFamilyId,
  type BackupRow,
  type DispatcherAccountRow,
  type DispatcherAuditRow,
  type DispatcherBridgeFamilyRow,
  type DispatcherBridgeIdentityRow,
  type DispatcherBridgeInviteRow,
  type DeviceRow,
  type DispatchedUnitRow,
  type DispatcherChatRow,
  type DispatcherIncidentRow,
  type DispatcherIncidentStatus,
  type NewDispatcherIncident,
  type DispatcherSessionRow,
  type FamilyDataExport,
  type MemberRow,
  type MessageRow,
  type PairingRow,
  type PinLockRow,
  type Store,
  type WitnessReportRow,
} from './store-interface.js';

/** 1.19.2: same inactivity window as PgStore (90 days). */
const DEVICE_PURGE_AFTER_MS = 90 * 24 * 3600_000;

/** In-process store for unit tests and local development. Same semantics as PgStore. */
export class MemoryStore implements Store {
  private devices = new Map<string, DeviceRow>();
  private nonces = new Map<string, number>();
  private families = new Map<string, number>();
  private sharingFamilies = new Set<string>();
  private memberRows: MemberRow[] = [];
  private pairings = new Map<string, PairingRow>();
  private pinLocks = new Map<string, PinLockRow>();
  private messages: MessageRow[] = [];
  private nextCursor = 1;
  private accounts = new Set<string>();
  private accountOfDevice = new Map<string, string>();
  private backupRows: BackupRow[] = [];
  // Dispatcher system (demo)
  private dispatcherIncidents = new Map<string, DispatcherIncidentRow>();
  private witnessReports = new Map<string, WitnessReportRow>();
  private dispatcherChatRows: DispatcherChatRow[] = [];
  private dispatchedUnits = new Map<string, DispatchedUnitRow>();
  // Dispatcher bridge (demo) — ADD-ONLY
  private bridgeIdentities = new Map<string, DispatcherBridgeIdentityRow>();
  private bridgeInvites = new Map<string, DispatcherBridgeInviteRow>();
  private bridgeFamilies = new Map<string, DispatcherBridgeFamilyRow>();

  // Dispatcher access (relay 1.22.0)
  private dispatcherAccounts = new Map<string, DispatcherAccountRow>();
  private dispatcherSessions = new Map<string, DispatcherSessionRow>();
  private dispatcherAudit: DispatcherAuditRow[] = [];
  private dispatcherAuditSeq = 0;

  async getDevice(id: string) {
    return this.devices.get(id) ?? null;
  }
  async insertDevice(row: DeviceRow) {
    // PgStore uses onConflictDoNothing(): the first row wins, a re-insert is a no-op.
    // MemoryStore must match — overwriting here diverged from the Postgres behaviour.
    if (!this.devices.has(row.id)) this.devices.set(row.id, { ...row });
  }
  async setPushToken(id: string, token: string | null) {
    const d = this.devices.get(id);
    if (d) d.pushToken = token;
  }
  async deleteDevice(id: string) {
    for (const m of this.memberRows.filter((m) => m.deviceId === id)) await this.removeMember(m.familyId, id);
    for (const key of [...this.nonces.keys()]) if (key.startsWith(`${id}|`)) this.nonces.delete(key);
    for (const [sid, p] of this.pairings) if (p.childDeviceId === id || p.parentDeviceId === id) this.pairings.delete(sid);
    this.pinLocks.delete(id);
    this.devices.delete(id);
    this.accountOfDevice.delete(id);
  }

  async anonymizeDeviceMessages(deviceId: string) {
    const sender = anonymizedSenderFor(deviceId);
    let count = 0;
    for (const m of this.messages) {
      if (m.sender === deviceId) {
        m.sender = sender;
        m.envelope = '';
        count++;
      }
    }
    return count;
  }

  async exportFamilyData(familyId: string): Promise<FamilyDataExport | null> {
    if (!isValidFamilyId(familyId)) return null;
    const family = this.families.has(familyId) ? { id: familyId, createdAt: this.families.get(familyId) ?? 0 } : null;
    const members = this.memberRows.filter((m) => m.familyId === familyId).map((m) => ({ ...m }));
    const messages = this.messages.filter((m) => m.familyId === familyId).map((m) => ({ ...m }));
    const backups = this.backupRows.filter((b) => b.familyId === familyId).map((b) => ({ ...b }));
    if (!family && members.length === 0 && messages.length === 0 && backups.length === 0) return null;
    return { family, members, messages, backups };
  }

  async useNonce(deviceId: string, nonce: string, expiresAt: number) {
    const key = `${deviceId}|${nonce}`;
    if (this.nonces.has(key)) return false;
    this.nonces.set(key, expiresAt);
    return true;
  }

  async createFamily(id: string, now: number) {
    if (!isValidFamilyId(id)) throw new Error('invalid familyId');
    if (!this.families.has(id)) this.families.set(id, now);
  }
  async familyOf(deviceId: string) {
    // Same rule as PgStore (1.19.2): the oldest membership by joinedAt, deterministically.
    const rows = this.memberRows.filter((m) => m.deviceId === deviceId).sort((a, b) => a.joinedAt - b.joinedAt);
    return rows[0]?.familyId ?? null;
  }
  async familiesOf(deviceId: string) {
    return this.memberRows
      .filter((m) => m.deviceId === deviceId)
      .sort((a, b) => a.joinedAt - b.joinedAt)
      .map((m) => ({ familyId: m.familyId, role: m.role }));
  }
  async members(familyId: string) {
    if (!isValidFamilyId(familyId)) return [];
    return this.memberRows.filter((m) => m.familyId === familyId).map((m) => ({ ...m }));
  }
  async addMember(row: MemberRow) {
    if (!isValidFamilyId(row.familyId)) throw new Error('invalid familyId');
    // PgStore: members.family_id is a foreign key, so a deleted family never gets an orphan member.
    if (!this.families.has(row.familyId)) {
      throw new Error(`insert on table "members" violates foreign key constraint (family_id=${row.familyId})`);
    }
    if (!this.memberRows.some((m) => m.familyId === row.familyId && m.deviceId === row.deviceId)) {
      this.memberRows.push({ ...row });
    }
  }
  async removeMember(familyId: string, deviceId: string) {
    // An id that cannot exist has nothing to remove: an idempotent no-op, never an error.
    if (!isValidFamilyId(familyId)) return;
    this.memberRows = this.memberRows.filter((m) => !(m.familyId === familyId && m.deviceId === deviceId));
    if (!this.memberRows.some((m) => m.familyId === familyId)) {
      this.families.delete(familyId);
      this.sharingFamilies.delete(familyId);
      this.messages = this.messages.filter((m) => m.familyId !== familyId);
      this.backupRows = this.backupRows.filter((b) => b.familyId !== familyId);
    }
  }
  async setAckCursor(familyId: string, deviceId: string, cursor: number) {
    if (!isValidFamilyId(familyId)) throw new Error('invalid familyId');
    const m = this.memberRows.find((r) => r.familyId === familyId && r.deviceId === deviceId);
    if (m) m.ackCursor = Math.max(m.ackCursor, cursor);
  }
  async maxCursor(familyId: string) {
    let max = 0;
    for (const m of this.messages) if (m.familyId === familyId && m.cursor > max) max = m.cursor;
    return max;
  }

  async insertPairing(row: PairingRow) {
    // PgStore does a plain INSERT: a duplicate sid violates the primary key and throws.
    // MemoryStore must match — silently overwriting here diverged from the Postgres behaviour.
    if (this.pairings.has(row.sid)) {
      throw new Error(`duplicate key value violates unique constraint "pairings_pkey" (sid=${row.sid})`);
    }
    this.pairings.set(row.sid, { ...row });
  }
  async getPairing(sid: string) {
    const p = this.pairings.get(sid);
    return p ? { ...p } : null;
  }
  async updatePairing(sid: string, patch: Partial<PairingRow>) {
    const p = this.pairings.get(sid);
    if (p) Object.assign(p, patch);
  }
  async claimPairing(sid: string, patch: Partial<PairingRow>) {
    const p = this.pairings.get(sid);
    if (!p || p.status !== 'open') return false;
    Object.assign(p, patch);
    return true;
  }
  async countPairingTry(sid: string, counter: 'attempts' | 'pinAttempts') {
    const p = this.pairings.get(sid);
    if (!p || p.status !== 'open') return null;
    return ++p[counter];
  }
  async deletePairing(sid: string) {
    this.pairings.delete(sid);
  }

  async getPinLock(deviceId: string) {
    const r = this.pinLocks.get(deviceId);
    return r ? { ...r } : null;
  }
  async addPinLockout(deviceId: string, lockedUntil: (lockouts: number) => number) {
    const lockouts = (this.pinLocks.get(deviceId)?.lockouts ?? 0) + 1;
    const row = { deviceId, lockouts, lockedUntil: lockedUntil(lockouts) };
    this.pinLocks.set(deviceId, row);
    return { ...row };
  }
  async clearPinLock(deviceId: string) {
    this.pinLocks.delete(deviceId);
  }

  async insertMessage(row: Omit<MessageRow, 'cursor'>) {
    if (!isValidFamilyId(row.familyId)) throw new Error('invalid familyId');
    if (this.messages.some((m) => m.id === row.id)) return null;
    const cursor = this.nextCursor++;
    this.messages.push({ ...row, cursor });
    return cursor;
  }
  async messagesSince(familyId: string, excludeSender: string, since: number, limit: number) {
    if (!isValidFamilyId(familyId)) return [];
    return this.messages
      .filter((m) => m.familyId === familyId && m.sender !== excludeSender && m.cursor > since)
      .slice(0, limit)
      .map((m) => ({ ...m }));
  }

  async linkAccount(accountId: string, deviceId: string) {
    this.accounts.add(accountId);
    this.accountOfDevice.set(deviceId, accountId);
  }
  async accountOf(deviceId: string) {
    return this.accountOfDevice.get(deviceId) ?? null;
  }
  async accountDevices(accountId: string) {
    return [...this.accountOfDevice].filter(([, a]) => a === accountId).map(([d]) => d);
  }
  async putBackup(row: BackupRow) {
    if (!isValidFamilyId(row.familyId)) throw new Error('invalid familyId');
    this.backupRows = this.backupRows.filter((b) => !(b.accountId === row.accountId && b.familyId === row.familyId));
    this.backupRows.push({ ...row });
  }
  async deleteBackup(accountId: string, familyId: string) {
    // Unguarded route input (DELETE /accounts/backups/:familyId): a malformed id deletes nothing.
    if (!isValidFamilyId(familyId)) return;
    this.backupRows = this.backupRows.filter((b) => !(b.accountId === accountId && b.familyId === familyId));
  }
  async backups(accountId: string) {
    return this.backupRows.filter((b) => b.accountId === accountId).map((b) => ({ ...b }));
  }
  async deleteAccount(accountId: string) {
    this.accounts.delete(accountId);
    for (const [d, a] of [...this.accountOfDevice]) if (a === accountId) this.accountOfDevice.delete(d);
    this.backupRows = this.backupRows.filter((b) => b.accountId !== accountId);
  }

  async purge(now: number, protectedDeviceIds: ReadonlySet<string> | readonly string[] = []) {
    let pairings = 0;
    for (const [sid, p] of this.pairings) {
      if (p.expiresAt <= now) {
        this.pairings.delete(sid);
        pairings++;
      }
    }
    let nonces = 0;
    for (const [key, exp] of this.nonces) {
      if (exp <= now) {
        this.nonces.delete(key);
        nonces++;
      }
    }
    const before = this.messages.length;
    this.messages = this.messages.filter((m) => {
      if (m.expiresAt <= now) return false;
      const recipients = this.memberRows.filter((r) => r.familyId === m.familyId && r.deviceId !== m.sender);
      return recipients.some((r) => r.ackCursor < m.cursor);
    });
    // 1.19.2: same device rule as PgStore — no family membership and older than the window.
    const kept = new Set(protectedDeviceIds);
    for (const p of this.pairings.values()) {
      kept.add(p.childDeviceId);
      if (p.parentDeviceId) kept.add(p.parentDeviceId);
    }
    let devices = 0;
    for (const [id, d] of this.devices) {
      if (d.createdAt <= now - DEVICE_PURGE_AFTER_MS && !kept.has(id) && !this.memberRows.some((m) => m.deviceId === id)) {
        this.devices.delete(id);
        this.accountOfDevice.delete(id);
        this.pinLocks.delete(id);
        devices++;
      }
    }
    return { pairings, nonces, messages: before - this.messages.length, devices };
  }

  async ping() {}
  async close() {}

  // --- Dispatcher system (demo) ---

  async insertDispatcherIncident(row: NewDispatcherIncident) {
    if (this.dispatcherIncidents.has(row.id)) return; // PgStore: ON CONFLICT DO NOTHING
    this.dispatcherIncidents.set(row.id, {
      locatedAt: null, organization: null, takenAt: null, closeReason: null, closeNote: null,
      familyEndedAt: null, createdBy: null, sealedCaseKey: null, ...row,
    });
  }
  async takeDispatcherIncident(id: string, organization: string, at: number) {
    const r = this.dispatcherIncidents.get(id);
    if (!r || r.status !== 'active' || r.organization !== null) return false;
    Object.assign(r, { organization, takenAt: at, updatedAt: at });
    return true;
  }
  async updateTakenDispatcherIncident(id: string, organization: string, patch: Partial<DispatcherIncidentRow>) {
    const r = this.dispatcherIncidents.get(id);
    if (!r || r.status !== 'active' || r.organization !== organization) return null;
    Object.assign(r, patch);
    return { ...r };
  }
  async purgeDispatcherIncidents(before: number) {
    let n = 0;
    for (const [id, r] of this.dispatcherIncidents) {
      if (r.updatedAt >= before) continue;
      this.dispatcherIncidents.delete(id);
      this.dispatcherChatRows = this.dispatcherChatRows.filter((c) => c.incidentId !== id);
      for (const w of this.witnessReports.values()) if (w.incidentId === id) w.incidentId = null;
      n++;
    }
    return n;
  }
  async dispatcherSharing(familyId: string) {
    return this.sharingFamilies.has(familyId);
  }
  async setDispatcherSharing(familyId: string, on: boolean) {
    if (on && this.families.has(familyId)) this.sharingFamilies.add(familyId);
    else this.sharingFamilies.delete(familyId);
  }
  async getDispatcherIncident(id: string) {
    const r = this.dispatcherIncidents.get(id);
    return r ? { ...r } : null;
  }
  async listDispatcherIncidents(status?: DispatcherIncidentStatus) {
    const all = [...this.dispatcherIncidents.values()].map((r) => ({ ...r }));
    if (status) return all.filter((r) => r.status === status);
    return all;
  }
  async updateDispatcherIncident(id: string, patch: Partial<DispatcherIncidentRow>) {
    const r = this.dispatcherIncidents.get(id);
    if (r) Object.assign(r, patch);
  }

  async insertWitnessReport(row: WitnessReportRow) {
    this.witnessReports.set(row.id, { ...row });
  }
  async getWitnessReport(id: string) {
    const r = this.witnessReports.get(id);
    return r ? { ...r } : null;
  }
  async listWitnessReports(incidentId?: string) {
    const all = [...this.witnessReports.values()].map((r) => ({ ...r }));
    if (incidentId) return all.filter((r) => r.incidentId === incidentId);
    return all;
  }
  async deleteWitnessReports(ids: string[]) {
    const gone = new Set(ids);
    for (const id of gone) this.witnessReports.delete(id);
    // PgStore: dispatcher_chat.report_id is ON DELETE CASCADE.
    this.dispatcherChatRows = this.dispatcherChatRows.filter((c) => !c.reportId || !gone.has(c.reportId));
  }

  async insertDispatcherChat(row: DispatcherChatRow) {
    if (this.dispatcherChatRows.some((r) => r.id === row.id)) return; // PgStore: ON CONFLICT DO NOTHING
    this.dispatcherChatRows.push({ ...row });
  }
  async listDispatcherChat(incidentId: string) {
    return this.dispatcherChatRows.filter((r) => r.incidentId === incidentId).map((r) => ({ ...r }));
  }
  async listWitnessChat(reportId: string) {
    return this.dispatcherChatRows.filter((r) => r.reportId === reportId).map((r) => ({ ...r }));
  }

  async insertDispatchedUnit(row: DispatchedUnitRow) {
    this.dispatchedUnits.set(row.id, { ...row });
  }
  async getDispatchedUnit(id: string) {
    const r = this.dispatchedUnits.get(id);
    return r ? { ...r } : null;
  }
  async listDispatchedUnits(incidentId?: string) {
    const all = [...this.dispatchedUnits.values()].map((r) => ({ ...r }));
    if (incidentId) return all.filter((r) => r.incidentId === incidentId);
    return all;
  }
  async listActiveDispatchedUnits() {
    return [...this.dispatchedUnits.values()]
      .filter((r) => r.status !== 'returned')
      .map((r) => ({ ...r }));
  }
  async updateDispatchedUnit(id: string, patch: Partial<DispatchedUnitRow>) {
    const r = this.dispatchedUnits.get(id);
    if (r) Object.assign(r, patch);
  }

  // --- Dispatcher bridge (demo) — ADD-ONLY block ---

  async getDispatcherBridgeIdentity(id: string) {
    const r = this.bridgeIdentities.get(id);
    return r ? { ...r } : null;
  }
  async initDispatcherBridgeIdentity(row: DispatcherBridgeIdentityRow) {
    if (!this.bridgeIdentities.has(row.id)) this.bridgeIdentities.set(row.id, { ...row });
    return { ...this.bridgeIdentities.get(row.id)! };
  }
  async insertDispatcherBridgeInvite(row: DispatcherBridgeInviteRow) {
    if (this.bridgeInvites.has(row.id)) throw new Error('duplicate key value violates unique constraint');
    this.bridgeInvites.set(row.id, { ...row });
  }
  async getDispatcherBridgeInvite(id: string) {
    const r = this.bridgeInvites.get(id);
    return r ? { ...r } : null;
  }
  async useDispatcherBridgeInvite(id: string, now: number) {
    const r = this.bridgeInvites.get(id);
    if (!r || r.usedAt !== null || r.expiresAt <= now) return false;
    r.usedAt = now;
    return true;
  }
  async deleteExpiredDispatcherBridgeInvites(before: number) {
    let n = 0;
    for (const [id, r] of this.bridgeInvites) if (r.expiresAt < before) { this.bridgeInvites.delete(id); n++; }
    return n;
  }
  async upsertDispatcherBridgeFamily(row: DispatcherBridgeFamilyRow) {
    this.bridgeFamilies.set(row.familyId, { ...row });
  }
  async getDispatcherBridgeFamily(familyId: string) {
    const r = this.bridgeFamilies.get(familyId);
    return r ? { ...r } : null;
  }
  async listDispatcherBridgeFamilies() {
    return [...this.bridgeFamilies.values()].sort((a, b) => a.joinedAt - b.joinedAt).map((r) => ({ ...r }));
  }
  async updateDispatcherBridgeFamily(familyId: string, patch: Partial<Omit<DispatcherBridgeFamilyRow, 'familyId'>>) {
    const r = this.bridgeFamilies.get(familyId);
    if (r) Object.assign(r, patch);
  }

  // --- Dispatcher access (relay 1.22.0) ---

  private findDispatcherAccount(match: (r: DispatcherAccountRow) => boolean) {
    for (const r of this.dispatcherAccounts.values()) if (match(r)) return { ...r };
    return null;
  }
  async insertDispatcherAccount(row: DispatcherAccountRow) {
    if (this.findDispatcherAccount((r) => r.email === row.email)) return false;
    this.dispatcherAccounts.set(row.id, { ...row });
    return true;
  }
  async getDispatcherAccount(id: string) {
    return this.findDispatcherAccount((r) => r.id === id);
  }
  async getDispatcherAccountByEmail(email: string) {
    return this.findDispatcherAccount((r) => r.email === email);
  }
  async getDispatcherAccountBySetupHash(setupHash: string) {
    return this.findDispatcherAccount((r) => r.setupHash === setupHash);
  }
  async listDispatcherAccounts() {
    return [...this.dispatcherAccounts.values()].sort((a, b) => a.createdAt - b.createdAt).map((r) => ({ ...r }));
  }
  async updateDispatcherAccount(id: string, patch: Partial<Omit<DispatcherAccountRow, 'id'>>) {
    const r = this.dispatcherAccounts.get(id);
    if (r) Object.assign(r, patch);
  }
  async deleteDispatcherAccount(id: string) {
    this.dispatcherAccounts.delete(id);
    await this.deleteDispatcherSessionsOf(id);
  }
  async useDispatcherTotpStep(id: string, step: number) {
    const r = this.dispatcherAccounts.get(id);
    if (!r || r.totpLastStep >= step) return false;
    r.totpLastStep = step;
    return true;
  }
  async insertDispatcherSession(row: DispatcherSessionRow) {
    this.dispatcherSessions.set(row.tokenHash, { ...row });
  }
  async getDispatcherSession(tokenHash: string) {
    const r = this.dispatcherSessions.get(tokenHash);
    return r ? { ...r } : null;
  }
  async deleteDispatcherSession(tokenHash: string) {
    this.dispatcherSessions.delete(tokenHash);
  }
  async deleteDispatcherSessionsOf(accountId: string) {
    for (const [k, r] of this.dispatcherSessions) if (r.accountId === accountId) this.dispatcherSessions.delete(k);
  }
  async insertDispatcherAudit(row: Omit<DispatcherAuditRow, 'seq'>) {
    this.dispatcherAudit.push({ ...row, seq: ++this.dispatcherAuditSeq });
  }
  async listDispatcherAudit(limit: number, before?: number) {
    return this.dispatcherAudit
      .filter((r) => before === undefined || r.seq < before)
      .sort((a, b) => b.seq - a.seq)
      .slice(0, limit)
      .map((r) => ({ ...r }));
  }
  async purgeDispatcherAccess(now: number, auditBefore: number) {
    let sessions = 0;
    for (const [k, r] of this.dispatcherSessions) if (r.expiresAt <= now) { this.dispatcherSessions.delete(k); sessions++; }
    const n = this.dispatcherAudit.length;
    this.dispatcherAudit = this.dispatcherAudit.filter((r) => r.at >= auditBefore);
    return { sessions, audit: n - this.dispatcherAudit.length };
  }
}

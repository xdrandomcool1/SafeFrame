import type {
  BackupRow,
  DeviceRow,
  DispatchedUnitRow,
  DispatcherChatRow,
  DispatcherIncidentRow,
  DispatcherIncidentStatus,
  MemberRow,
  MessageRow,
  PairingRow,
  PinLockRow,
  Store,
  WitnessReportRow,
} from './store-interface.js';

/** In-process store for unit tests and local development. Same semantics as PgStore. */
export class MemoryStore implements Store {
  private devices = new Map<string, DeviceRow>();
  private nonces = new Map<string, number>();
  private families = new Set<string>();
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

  async getDevice(id: string) {
    return this.devices.get(id) ?? null;
  }
  async insertDevice(row: DeviceRow) {
    this.devices.set(row.id, { ...row });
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

  async useNonce(deviceId: string, nonce: string, expiresAt: number) {
    const key = `${deviceId}|${nonce}`;
    if (this.nonces.has(key)) return false;
    this.nonces.set(key, expiresAt);
    return true;
  }

  async createFamily(id: string) {
    this.families.add(id);
  }
  async familyOf(deviceId: string) {
    return this.memberRows.find((m) => m.deviceId === deviceId)?.familyId ?? null;
  }
  async familiesOf(deviceId: string) {
    return this.memberRows
      .filter((m) => m.deviceId === deviceId)
      .sort((a, b) => a.joinedAt - b.joinedAt)
      .map((m) => ({ familyId: m.familyId, role: m.role }));
  }
  async members(familyId: string) {
    return this.memberRows.filter((m) => m.familyId === familyId).map((m) => ({ ...m }));
  }
  async addMember(row: MemberRow) {
    if (!this.memberRows.some((m) => m.familyId === row.familyId && m.deviceId === row.deviceId)) {
      this.memberRows.push({ ...row });
    }
  }
  async removeMember(familyId: string, deviceId: string) {
    this.memberRows = this.memberRows.filter((m) => !(m.familyId === familyId && m.deviceId === deviceId));
    if (!this.memberRows.some((m) => m.familyId === familyId)) {
      this.families.delete(familyId);
      this.messages = this.messages.filter((m) => m.familyId !== familyId);
      this.backupRows = this.backupRows.filter((b) => b.familyId !== familyId);
    }
  }
  async setAckCursor(familyId: string, deviceId: string, cursor: number) {
    const m = this.memberRows.find((r) => r.familyId === familyId && r.deviceId === deviceId);
    if (m) m.ackCursor = Math.max(m.ackCursor, cursor);
  }

  async insertPairing(row: PairingRow) {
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
  async deletePairing(sid: string) {
    this.pairings.delete(sid);
  }

  async getPinLock(deviceId: string) {
    const r = this.pinLocks.get(deviceId);
    return r ? { ...r } : null;
  }
  async putPinLock(row: PinLockRow) {
    this.pinLocks.set(row.deviceId, { ...row });
  }
  async clearPinLock(deviceId: string) {
    this.pinLocks.delete(deviceId);
  }

  async insertMessage(row: Omit<MessageRow, 'cursor'>) {
    if (this.messages.some((m) => m.id === row.id)) return null;
    const cursor = this.nextCursor++;
    this.messages.push({ ...row, cursor });
    return cursor;
  }
  async messagesSince(familyId: string, excludeSender: string, since: number, limit: number) {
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
    this.backupRows = this.backupRows.filter((b) => !(b.accountId === row.accountId && b.familyId === row.familyId));
    this.backupRows.push({ ...row });
  }
  async deleteBackup(accountId: string, familyId: string) {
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

  async purge(now: number) {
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
    return { pairings, nonces, messages: before - this.messages.length };
  }

  async ping() {}
  async close() {}

  // --- Dispatcher system (demo) ---

  async insertDispatcherIncident(row: DispatcherIncidentRow) {
    this.dispatcherIncidents.set(row.id, { ...row });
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

  async insertDispatcherChat(row: DispatcherChatRow) {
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
}

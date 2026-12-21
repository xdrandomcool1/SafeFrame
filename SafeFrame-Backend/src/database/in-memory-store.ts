import type { BackupRow, DeviceRow, MemberRow, MessageRow, PairingRow, PinLockRow, Store } from './store-interface.js';

/** 1.19.2: same inactivity window as PgStore (90 days). */
const DEVICE_PURGE_AFTER_MS = 90 * 24 * 3600_000;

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

  async useNonce(deviceId: string, nonce: string, expiresAt: number) {
    const key = `${deviceId}|${nonce}`;
    if (this.nonces.has(key)) return false;
    this.nonces.set(key, expiresAt);
    return true;
  }

  async createFamily(id: string, now?: number) {
    void now; // the PgStore persists createdAt; the memory store only needs the id.
    this.families.add(id);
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
    // 1.19.2: same device rule as PgStore — no family membership and older than the window.
    let devices = 0;
    for (const [id, d] of this.devices) {
      if (d.createdAt <= now - DEVICE_PURGE_AFTER_MS && !this.memberRows.some((m) => m.deviceId === id)) {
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
}

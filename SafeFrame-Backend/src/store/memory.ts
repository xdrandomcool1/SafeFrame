import type { DeviceRow, MemberRow, MessageRow, PairingRow, Store } from './types.js';

/** In-process store for unit tests and local development. Same semantics as PgStore. */
export class MemoryStore implements Store {
  private devices = new Map<string, DeviceRow>();
  private nonces = new Map<string, number>();
  private families = new Set<string>();
  private memberRows: MemberRow[] = [];
  private pairings = new Map<string, PairingRow>();
  private messages: MessageRow[] = [];
  private nextCursor = 1;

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
    this.devices.delete(id);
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

  async close() {}
}

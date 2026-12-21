import { and, asc, eq, gt, lte, ne, sql } from 'drizzle-orm';
import { drizzle, type PostgresJsDatabase } from 'drizzle-orm/postgres-js';
import postgres from 'postgres';
import * as s from './database-tables.js';
import {
  anonymizedSenderFor,
  isValidFamilyId,
  type BackupRow,
  type DeviceRow,
  type FamilyDataExport,
  type MemberRow,
  type MessageRow,
  type PairingRow,
  type PinLockRow,
  type Store,
} from './store-interface.js';

function assertValidFamilyId(familyId: string): void {
  if (!isValidFamilyId(familyId)) throw new Error('invalid familyId');
}

export class PgStore implements Store {
  private readonly client: postgres.Sql;
  readonly db: PostgresJsDatabase<typeof s>;

  constructor(url: string) {
    this.client = postgres(url, { max: 10, onnotice: () => {} });
    this.db = drizzle(this.client, { schema: s });
  }

  async getDevice(id: string) {
    const [row] = await this.db.select().from(s.devices).where(eq(s.devices.id, id));
    return (row as DeviceRow | undefined) ?? null;
  }
  async insertDevice(row: DeviceRow) {
    await this.db.insert(s.devices).values(row).onConflictDoNothing();
  }
  async setPushToken(id: string, token: string | null) {
    await this.db.update(s.devices).set({ pushToken: token }).where(eq(s.devices.id, id));
  }
  async deleteDevice(id: string) {
    await this.db.transaction(async (tx) => {
      const fams = await tx.select({ f: s.members.familyId }).from(s.members).where(eq(s.members.deviceId, id));
      await tx.delete(s.nonces).where(eq(s.nonces.deviceId, id));
      await tx.delete(s.devices).where(eq(s.devices.id, id)); // cascades members + pairings
      for (const { f } of fams) await deleteFamilyIfEmpty(tx, f);
    });
  }

  async anonymizeDeviceMessages(deviceId: string) {
    const rows = await this.db
      .update(s.messages)
      .set({ sender: anonymizedSenderFor(deviceId), envelope: '' })
      .where(eq(s.messages.sender, deviceId))
      .returning({ cursor: s.messages.cursor });
    return rows.length;
  }

  async exportFamilyData(familyId: string): Promise<FamilyDataExport | null> {
    if (!isValidFamilyId(familyId)) return null;
    const [family] = await this.db.select().from(s.families).where(eq(s.families.id, familyId));
    const members = (await this.db.select().from(s.members).where(eq(s.members.familyId, familyId))) as MemberRow[];
    const messages = (await this.db
      .select()
      .from(s.messages)
      .where(eq(s.messages.familyId, familyId))
      .orderBy(asc(s.messages.cursor))) as MessageRow[];
    const backups = (await this.db
      .select()
      .from(s.accountBackups)
      .where(eq(s.accountBackups.familyId, familyId))) as BackupRow[];
    if (!family && members.length === 0 && messages.length === 0 && backups.length === 0) return null;
    return { family: family ?? null, members, messages, backups };
  }

  async useNonce(deviceId: string, nonce: string, expiresAt: number) {
    const rows = await this.db
      .insert(s.nonces)
      .values({ deviceId, nonce, expiresAt })
      .onConflictDoNothing()
      .returning({ n: s.nonces.nonce });
    return rows.length === 1;
  }

  async createFamily(id: string, now: number) {
    assertValidFamilyId(id);
    await this.db.insert(s.families).values({ id, createdAt: now });
  }
  async familyOf(deviceId: string) {
    const [row] = await this.db.select({ f: s.members.familyId }).from(s.members).where(eq(s.members.deviceId, deviceId));
    return row?.f ?? null;
  }
  async familiesOf(deviceId: string) {
    return this.db
      .select({ familyId: s.members.familyId, role: s.members.role })
      .from(s.members)
      .where(eq(s.members.deviceId, deviceId))
      .orderBy(asc(s.members.joinedAt));
  }
  async members(familyId: string) {
    if (!isValidFamilyId(familyId)) return [];
    return (await this.db.select().from(s.members).where(eq(s.members.familyId, familyId))) as MemberRow[];
  }
  async addMember(row: MemberRow) {
    assertValidFamilyId(row.familyId);
    await this.db.insert(s.members).values(row).onConflictDoNothing();
  }
  async removeMember(familyId: string, deviceId: string) {
    // An id that cannot exist has nothing to remove: an idempotent no-op, never an error.
    if (!isValidFamilyId(familyId)) return;
    await this.db.transaction(async (tx) => {
      await tx.delete(s.members).where(and(eq(s.members.familyId, familyId), eq(s.members.deviceId, deviceId)));
      await deleteFamilyIfEmpty(tx, familyId);
    });
  }
  async setAckCursor(familyId: string, deviceId: string, cursor: number) {
    assertValidFamilyId(familyId);
    await this.db
      .update(s.members)
      .set({ ackCursor: sql`GREATEST(${s.members.ackCursor}, ${cursor})` })
      .where(and(eq(s.members.familyId, familyId), eq(s.members.deviceId, deviceId)));
  }

  async insertPairing(row: PairingRow) {
    await this.db.insert(s.pairings).values(row);
  }
  async getPairing(sid: string) {
    const [row] = await this.db.select().from(s.pairings).where(eq(s.pairings.sid, sid));
    return (row as PairingRow | undefined) ?? null;
  }
  async updatePairing(sid: string, patch: Partial<PairingRow>) {
    await this.db.update(s.pairings).set(patch).where(eq(s.pairings.sid, sid));
  }
  async deletePairing(sid: string) {
    await this.db.delete(s.pairings).where(eq(s.pairings.sid, sid));
  }

  async getPinLock(deviceId: string) {
    const [row] = await this.db.select().from(s.pinLocks).where(eq(s.pinLocks.deviceId, deviceId));
    return (row as PinLockRow | undefined) ?? null;
  }
  async putPinLock(row: PinLockRow) {
    await this.db
      .insert(s.pinLocks)
      .values(row)
      .onConflictDoUpdate({ target: s.pinLocks.deviceId, set: { lockouts: row.lockouts, lockedUntil: row.lockedUntil } });
  }
  async clearPinLock(deviceId: string) {
    await this.db.delete(s.pinLocks).where(eq(s.pinLocks.deviceId, deviceId));
  }

  async insertMessage(row: Omit<MessageRow, 'cursor'>) {
    assertValidFamilyId(row.familyId);
    const rows = await this.db.insert(s.messages).values(row).onConflictDoNothing().returning({ cursor: s.messages.cursor });
    return rows[0]?.cursor ?? null;
  }
  async messagesSince(familyId: string, excludeSender: string, since: number, limit: number) {
    if (!isValidFamilyId(familyId)) return [];
    return (await this.db
      .select()
      .from(s.messages)
      .where(and(eq(s.messages.familyId, familyId), ne(s.messages.sender, excludeSender), gt(s.messages.cursor, since)))
      .orderBy(asc(s.messages.cursor))
      .limit(limit)) as MessageRow[];
  }

  async linkAccount(accountId: string, deviceId: string, now: number) {
    await this.db.transaction(async (tx) => {
      await tx.insert(s.accounts).values({ id: accountId, createdAt: now }).onConflictDoNothing();
      await tx
        .insert(s.accountDevices)
        .values({ deviceId, accountId })
        .onConflictDoUpdate({ target: s.accountDevices.deviceId, set: { accountId } });
    });
  }
  async accountOf(deviceId: string) {
    const [row] = await this.db.select().from(s.accountDevices).where(eq(s.accountDevices.deviceId, deviceId));
    return row?.accountId ?? null;
  }
  async accountDevices(accountId: string) {
    const rows = await this.db.select().from(s.accountDevices).where(eq(s.accountDevices.accountId, accountId));
    return rows.map((r) => r.deviceId);
  }
  async putBackup(row: BackupRow) {
    assertValidFamilyId(row.familyId);
    await this.db
      .insert(s.accountBackups)
      .values(row)
      .onConflictDoUpdate({
        target: [s.accountBackups.accountId, s.accountBackups.familyId],
        set: { blob: row.blob, verifier: row.verifier, updatedAt: row.updatedAt },
      });
  }
  async backups(accountId: string) {
    return (await this.db.select().from(s.accountBackups).where(eq(s.accountBackups.accountId, accountId))) as BackupRow[];
  }
  async deleteBackup(accountId: string, familyId: string) {
    // Unguarded route input (DELETE /accounts/backups/:familyId): a malformed id deletes nothing.
    if (!isValidFamilyId(familyId)) return;
    await this.db
      .delete(s.accountBackups)
      .where(and(eq(s.accountBackups.accountId, accountId), eq(s.accountBackups.familyId, familyId)));
  }
  async deleteAccount(accountId: string) {
    await this.db.delete(s.accounts).where(eq(s.accounts.id, accountId)); // cascades links + backups
  }

  async purge(now: number) {
    const p = await this.db.delete(s.pairings).where(lte(s.pairings.expiresAt, now)).returning({ x: s.pairings.sid });
    const n = await this.db.delete(s.nonces).where(lte(s.nonces.expiresAt, now)).returning({ x: s.nonces.nonce });
    const m = await this.db.execute<{ cursor: number }>(sql`
      DELETE FROM messages m
      WHERE m.expires_at <= ${now}
         OR NOT EXISTS (
           SELECT 1 FROM members r
           WHERE r.family_id = m.family_id AND r.device_id <> m.sender AND r.ack_cursor < m.cursor)
      RETURNING m.cursor`);
    return { pairings: p.length, nonces: n.length, messages: m.length };
  }

  async ping() {
    await this.client`select 1`;
  }
  async close() {
    await this.client.end({ timeout: 5 });
  }
}

type Tx = Parameters<Parameters<PostgresJsDatabase<typeof s>['transaction']>[0]>[0];

async function deleteFamilyIfEmpty(tx: Tx, familyId: string) {
  const [left] = await tx.select({ c: sql<number>`count(*)::int` }).from(s.members).where(eq(s.members.familyId, familyId));
  if ((left?.c ?? 0) === 0) await tx.delete(s.families).where(eq(s.families.id, familyId)); // cascades messages
}

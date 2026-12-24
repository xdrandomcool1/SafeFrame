import { and, asc, desc, eq, gt, inArray, isNull, lt, lte, max, ne, sql } from 'drizzle-orm';
import { drizzle, type PostgresJsDatabase } from 'drizzle-orm/postgres-js';
import postgres from 'postgres';
import * as s from './database-tables.js';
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

function assertValidFamilyId(familyId: string): void {
  if (!isValidFamilyId(familyId)) throw new Error('invalid familyId');
}

/** 1.19.2: device rows with no family membership are purged after this much time (90 days). */
export const DEVICE_PURGE_AFTER_MS = 90 * 24 * 3600_000;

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
    return { family: family ? { id: family.id, createdAt: family.createdAt } : null, members, messages, backups };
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
    await this.db.insert(s.families).values({ id, createdAt: now }).onConflictDoNothing();
  }
  async familyOf(deviceId: string) {
    // 1.19.2: ORDER BY joinedAt so two families return the same one every time (the oldest
    // membership, matching familiesOf and the MemoryStore). Without it Postgres picks arbitrarily.
    const [row] = await this.db
      .select({ f: s.members.familyId })
      .from(s.members)
      .where(eq(s.members.deviceId, deviceId))
      .orderBy(asc(s.members.joinedAt))
      .limit(1);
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
  async maxCursor(familyId: string) {
    // max() maps through the column's own decoder (bigint mode number), so this is a number.
    const [row] = await this.db.select({ m: max(s.messages.cursor) }).from(s.messages).where(eq(s.messages.familyId, familyId));
    return row?.m ?? 0;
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
  async claimPairing(sid: string, patch: Partial<PairingRow>) {
    // The status guard lives in the UPDATE itself: two parallel claims cannot both match.
    const rows = await this.db
      .update(s.pairings)
      .set(patch)
      .where(and(eq(s.pairings.sid, sid), eq(s.pairings.status, 'open')))
      .returning({ sid: s.pairings.sid });
    return rows.length === 1;
  }
  async countPairingTry(sid: string, counter: 'attempts' | 'pinAttempts') {
    const column = s.pairings[counter];
    const [row] = await this.db
      .update(s.pairings)
      .set({ [counter]: sql`${column} + 1` })
      .where(and(eq(s.pairings.sid, sid), eq(s.pairings.status, 'open')))
      .returning({ n: column });
    return row?.n ?? null;
  }
  async deletePairing(sid: string) {
    await this.db.delete(s.pairings).where(eq(s.pairings.sid, sid));
  }

  async getPinLock(deviceId: string) {
    const [row] = await this.db.select().from(s.pinLocks).where(eq(s.pinLocks.deviceId, deviceId));
    return (row as PinLockRow | undefined) ?? null;
  }
  async addPinLockout(deviceId: string, lockedUntil: (lockouts: number) => number) {
    return this.db.transaction(async (tx) => {
      // The upsert locks the row until commit, so a parallel lockout counts on from this one.
      const [counted] = await tx
        .insert(s.pinLocks)
        .values({ deviceId, lockouts: 1, lockedUntil: lockedUntil(1) })
        .onConflictDoUpdate({ target: s.pinLocks.deviceId, set: { lockouts: sql`${s.pinLocks.lockouts} + 1` } })
        .returning();
      const row = { ...counted!, lockedUntil: lockedUntil(counted!.lockouts) };
      await tx.update(s.pinLocks).set({ lockedUntil: row.lockedUntil }).where(eq(s.pinLocks.deviceId, deviceId));
      return row;
    });
  }
  async clearPinLock(deviceId: string) {
    await this.db.delete(s.pinLocks).where(eq(s.pinLocks.deviceId, deviceId));
  }

  async insertMessage(row: Omit<MessageRow, 'cursor'>) {
    assertValidFamilyId(row.familyId);
    // The cursor is drawn at INSERT but visible only at COMMIT. Without the per-family lock a later
    // cursor could commit first, and a reader that acked it would never see the earlier message.
    return this.db.transaction(async (tx) => {
      await tx.execute(sql`SELECT pg_advisory_xact_lock(hashtext(${row.familyId}))`);
      const rows = await tx.insert(s.messages).values(row).onConflictDoNothing().returning({ cursor: s.messages.cursor });
      return rows[0]?.cursor ?? null;
    });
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

  async purge(now: number, protectedDeviceIds: ReadonlySet<string> | readonly string[] = []) {
    const p = await this.db.delete(s.pairings).where(lte(s.pairings.expiresAt, now)).returning({ x: s.pairings.sid });
    const n = await this.db.delete(s.nonces).where(lte(s.nonces.expiresAt, now)).returning({ x: s.nonces.nonce });
    const m = await this.db.execute<{ cursor: number }>(sql`
      DELETE FROM messages m
      WHERE m.expires_at <= ${now}
         OR NOT EXISTS (
           SELECT 1 FROM members r
           WHERE r.family_id = m.family_id AND r.device_id <> m.sender AND r.ack_cursor < m.cursor)
      RETURNING m.cursor`);
    // 1.19.2: device rows used to live forever. A device that is in no family cannot sync
    // anything, so one older than the inactivity window is dead weight (a phone that registered
    // but never paired, or whose family was removed). Devices with memberships are never touched,
    // nor are the caller's protected ones and those in a pairing that has not expired.
    const kept = [...protectedDeviceIds];
    const d = await this.db.execute<{ id: string }>(sql`
      DELETE FROM devices d
      WHERE d.created_at <= ${now - DEVICE_PURGE_AFTER_MS}
        AND NOT EXISTS (SELECT 1 FROM members m WHERE m.device_id = d.id)
        AND NOT EXISTS (SELECT 1 FROM pairings p WHERE p.child_device_id = d.id OR p.parent_device_id = d.id)
        ${kept.length > 0 ? sql`AND d.id NOT IN ${kept}` : sql``}
      RETURNING d.id`);
    return { pairings: p.length, nonces: n.length, messages: m.length, devices: d.length };
  }

  async ping() {
    await this.client`select 1`;
  }
  async close() {
    await this.client.end({ timeout: 5 });
  }

  // --- Dispatcher system (demo) ---

  async insertDispatcherIncident(row: NewDispatcherIncident) {
    await this.db.insert(s.dispatcherIncidents).values(row).onConflictDoNothing();
  }
  async takeDispatcherIncident(id: string, organization: string, at: number) {
    const rows = await this.db
      .update(s.dispatcherIncidents)
      .set({ organization, takenAt: at, updatedAt: at })
      .where(and(eq(s.dispatcherIncidents.id, id), eq(s.dispatcherIncidents.status, 'active'), isNull(s.dispatcherIncidents.organization)))
      .returning({ id: s.dispatcherIncidents.id });
    return rows.length === 1;
  }
  async updateTakenDispatcherIncident(id: string, organization: string, patch: Partial<DispatcherIncidentRow>) {
    const [row] = await this.db
      .update(s.dispatcherIncidents)
      .set(patch)
      .where(and(eq(s.dispatcherIncidents.id, id), eq(s.dispatcherIncidents.status, 'active'), eq(s.dispatcherIncidents.organization, organization)))
      .returning();
    return (row as DispatcherIncidentRow | undefined) ?? null;
  }
  async purgeDispatcherIncidents(before: number) {
    const rows = await this.db
      .delete(s.dispatcherIncidents) // cascades chat; witness reports only lose their link
      .where(lt(s.dispatcherIncidents.updatedAt, before))
      .returning({ id: s.dispatcherIncidents.id });
    return rows.length;
  }
  async dispatcherSharing(familyId: string) {
    const [row] = await this.db.select({ on: s.families.dispatcherSharing }).from(s.families).where(eq(s.families.id, familyId));
    return row?.on ?? false;
  }
  async setDispatcherSharing(familyId: string, on: boolean) {
    await this.db.update(s.families).set({ dispatcherSharing: on }).where(eq(s.families.id, familyId));
  }
  async getDispatcherIncident(id: string) {
    const [row] = await this.db.select().from(s.dispatcherIncidents).where(eq(s.dispatcherIncidents.id, id));
    return (row as DispatcherIncidentRow | undefined) ?? null;
  }
  async listDispatcherIncidents(status?: DispatcherIncidentStatus) {
    const q = this.db.select().from(s.dispatcherIncidents).orderBy(asc(s.dispatcherIncidents.createdAt));
    if (status) return (await q.where(eq(s.dispatcherIncidents.status, status))) as DispatcherIncidentRow[];
    return (await q) as DispatcherIncidentRow[];
  }
  async updateDispatcherIncident(id: string, patch: Partial<DispatcherIncidentRow>) {
    await this.db.update(s.dispatcherIncidents).set(patch).where(eq(s.dispatcherIncidents.id, id));
  }

  async insertWitnessReport(row: WitnessReportRow) {
    await this.db.insert(s.witnessReports).values(row).onConflictDoNothing();
  }
  async getWitnessReport(id: string) {
    const [row] = await this.db.select().from(s.witnessReports).where(eq(s.witnessReports.id, id));
    return (row as WitnessReportRow | undefined) ?? null;
  }
  async listWitnessReports(incidentId?: string) {
    const q = this.db.select().from(s.witnessReports).orderBy(asc(s.witnessReports.createdAt));
    if (incidentId) return (await q.where(eq(s.witnessReports.incidentId, incidentId))) as WitnessReportRow[];
    return (await q) as WitnessReportRow[];
  }
  async deleteWitnessReports(ids: string[]) {
    if (ids.length === 0) return;
    await this.db.delete(s.witnessReports).where(inArray(s.witnessReports.id, ids)); // cascades chat
  }

  async insertDispatcherChat(row: DispatcherChatRow) {
    await this.db.insert(s.dispatcherChat).values(row).onConflictDoNothing();
  }
  async listDispatcherChat(incidentId: string) {
    return (await this.db
      .select()
      .from(s.dispatcherChat)
      .where(eq(s.dispatcherChat.incidentId, incidentId))
      .orderBy(asc(s.dispatcherChat.createdAt))) as DispatcherChatRow[];
  }
  async listWitnessChat(reportId: string) {
    return (await this.db
      .select()
      .from(s.dispatcherChat)
      .where(eq(s.dispatcherChat.reportId, reportId))
      .orderBy(asc(s.dispatcherChat.createdAt))) as DispatcherChatRow[];
  }

  async insertDispatchedUnit(row: DispatchedUnitRow) {
    await this.db.insert(s.dispatchedUnits).values(row).onConflictDoNothing();
  }
  async getDispatchedUnit(id: string) {
    const [row] = await this.db.select().from(s.dispatchedUnits).where(eq(s.dispatchedUnits.id, id));
    return (row as DispatchedUnitRow | undefined) ?? null;
  }
  async listDispatchedUnits(incidentId?: string) {
    const q = this.db.select().from(s.dispatchedUnits).orderBy(asc(s.dispatchedUnits.createdAt));
    if (incidentId) return (await q.where(eq(s.dispatchedUnits.incidentId, incidentId))) as DispatchedUnitRow[];
    return (await q) as DispatchedUnitRow[];
  }
  async listActiveDispatchedUnits() {
    return (await this.db
      .select()
      .from(s.dispatchedUnits)
      .where(ne(s.dispatchedUnits.status, 'returned'))
      .orderBy(asc(s.dispatchedUnits.createdAt))) as DispatchedUnitRow[];
  }
  async updateDispatchedUnit(id: string, patch: Partial<DispatchedUnitRow>) {
    await this.db.update(s.dispatchedUnits).set(patch).where(eq(s.dispatchedUnits.id, id));
  }

  // --- Dispatcher bridge (demo) — ADD-ONLY block ---

  async getDispatcherBridgeIdentity(id: string) {
    const [row] = await this.db.select().from(s.dispatcherBridgeIdentity).where(eq(s.dispatcherBridgeIdentity.id, id));
    return (row as DispatcherBridgeIdentityRow | undefined) ?? null;
  }
  async initDispatcherBridgeIdentity(row: DispatcherBridgeIdentityRow) {
    await this.db.insert(s.dispatcherBridgeIdentity).values(row).onConflictDoNothing();
    const stored = await this.getDispatcherBridgeIdentity(row.id);
    if (!stored) throw new Error('dispatcher bridge identity insert failed');
    return stored;
  }
  async insertDispatcherBridgeInvite(row: DispatcherBridgeInviteRow) {
    await this.db.insert(s.dispatcherBridgeInvites).values(row);
  }
  async getDispatcherBridgeInvite(id: string) {
    const [row] = await this.db.select().from(s.dispatcherBridgeInvites).where(eq(s.dispatcherBridgeInvites.id, id));
    return (row as DispatcherBridgeInviteRow | undefined) ?? null;
  }
  async useDispatcherBridgeInvite(id: string, now: number) {
    const rows = await this.db
      .update(s.dispatcherBridgeInvites)
      .set({ usedAt: now })
      .where(and(eq(s.dispatcherBridgeInvites.id, id), isNull(s.dispatcherBridgeInvites.usedAt), gt(s.dispatcherBridgeInvites.expiresAt, now)))
      .returning({ id: s.dispatcherBridgeInvites.id });
    return rows.length === 1;
  }
  async deleteExpiredDispatcherBridgeInvites(before: number) {
    const rows = await this.db
      .delete(s.dispatcherBridgeInvites)
      .where(lt(s.dispatcherBridgeInvites.expiresAt, before))
      .returning({ id: s.dispatcherBridgeInvites.id });
    return rows.length;
  }
  async upsertDispatcherBridgeFamily(row: DispatcherBridgeFamilyRow) {
    const { childName, parentDeviceId, sealedFamilyKey, cursor, joinedAt, lastSeenAt, state } = row;
    await this.db
      .insert(s.dispatcherBridgeFamilies)
      .values(row)
      .onConflictDoUpdate({
        target: s.dispatcherBridgeFamilies.familyId,
        set: { childName, parentDeviceId, sealedFamilyKey, cursor, joinedAt, lastSeenAt, state },
      });
  }
  async getDispatcherBridgeFamily(familyId: string) {
    const [row] = await this.db.select().from(s.dispatcherBridgeFamilies).where(eq(s.dispatcherBridgeFamilies.familyId, familyId));
    return (row as DispatcherBridgeFamilyRow | undefined) ?? null;
  }
  async listDispatcherBridgeFamilies() {
    return (await this.db
      .select()
      .from(s.dispatcherBridgeFamilies)
      .orderBy(asc(s.dispatcherBridgeFamilies.joinedAt))) as DispatcherBridgeFamilyRow[];
  }
  async updateDispatcherBridgeFamily(familyId: string, patch: Partial<Omit<DispatcherBridgeFamilyRow, 'familyId'>>) {
    if (Object.keys(patch).length === 0) return;
    await this.db.update(s.dispatcherBridgeFamilies).set(patch).where(eq(s.dispatcherBridgeFamilies.familyId, familyId));
  }

  // --- Dispatcher access (relay 1.22.0) ---

  async insertDispatcherAccount(row: DispatcherAccountRow) {
    const rows = await this.db
      .insert(s.dispatcherAccounts)
      .values(row)
      .onConflictDoNothing({ target: s.dispatcherAccounts.email })
      .returning({ id: s.dispatcherAccounts.id });
    return rows.length === 1;
  }
  async getDispatcherAccount(id: string) {
    const [row] = await this.db.select().from(s.dispatcherAccounts).where(eq(s.dispatcherAccounts.id, id));
    return row ?? null;
  }
  async getDispatcherAccountByEmail(email: string) {
    const [row] = await this.db.select().from(s.dispatcherAccounts).where(eq(s.dispatcherAccounts.email, email));
    return row ?? null;
  }
  async getDispatcherAccountBySetupHash(setupHash: string) {
    const [row] = await this.db.select().from(s.dispatcherAccounts).where(eq(s.dispatcherAccounts.setupHash, setupHash));
    return row ?? null;
  }
  async listDispatcherAccounts() {
    return this.db.select().from(s.dispatcherAccounts).orderBy(asc(s.dispatcherAccounts.createdAt));
  }
  async updateDispatcherAccount(id: string, patch: Partial<Omit<DispatcherAccountRow, 'id'>>) {
    await this.db.update(s.dispatcherAccounts).set(patch).where(eq(s.dispatcherAccounts.id, id));
  }
  async deleteDispatcherAccount(id: string) {
    await this.db.delete(s.dispatcherAccounts).where(eq(s.dispatcherAccounts.id, id)); // cascades sessions
  }
  async useDispatcherTotpStep(id: string, step: number) {
    const rows = await this.db
      .update(s.dispatcherAccounts)
      .set({ totpLastStep: step })
      .where(and(eq(s.dispatcherAccounts.id, id), lt(s.dispatcherAccounts.totpLastStep, step)))
      .returning({ id: s.dispatcherAccounts.id });
    return rows.length === 1;
  }
  async insertDispatcherSession(row: DispatcherSessionRow) {
    await this.db.insert(s.dispatcherSessions).values(row);
  }
  async getDispatcherSession(tokenHash: string) {
    const [row] = await this.db.select().from(s.dispatcherSessions).where(eq(s.dispatcherSessions.tokenHash, tokenHash));
    return row ?? null;
  }
  async deleteDispatcherSession(tokenHash: string) {
    await this.db.delete(s.dispatcherSessions).where(eq(s.dispatcherSessions.tokenHash, tokenHash));
  }
  async deleteDispatcherSessionsOf(accountId: string) {
    await this.db.delete(s.dispatcherSessions).where(eq(s.dispatcherSessions.accountId, accountId));
  }
  async insertDispatcherAudit(row: Omit<DispatcherAuditRow, 'seq'>) {
    await this.db.insert(s.dispatcherAudit).values(row);
  }
  async listDispatcherAudit(limit: number, before?: number) {
    return this.db
      .select()
      .from(s.dispatcherAudit)
      .where(before === undefined ? undefined : lt(s.dispatcherAudit.seq, before))
      .orderBy(desc(s.dispatcherAudit.seq))
      .limit(limit);
  }
  async purgeDispatcherAccess(now: number, auditBefore: number) {
    const sessions = await this.db
      .delete(s.dispatcherSessions)
      .where(lte(s.dispatcherSessions.expiresAt, now))
      .returning({ id: s.dispatcherSessions.tokenHash });
    const audit = await this.db
      .delete(s.dispatcherAudit)
      .where(lt(s.dispatcherAudit.at, auditBefore))
      .returning({ seq: s.dispatcherAudit.seq });
    return { sessions: sessions.length, audit: audit.length };
  }
}

type Tx = Parameters<Parameters<PostgresJsDatabase<typeof s>['transaction']>[0]>[0];

async function deleteFamilyIfEmpty(tx: Tx, familyId: string) {
  const [left] = await tx.select({ c: sql<number>`count(*)::int` }).from(s.members).where(eq(s.members.familyId, familyId));
  if ((left?.c ?? 0) === 0) await tx.delete(s.families).where(eq(s.families.id, familyId)); // cascades messages
}

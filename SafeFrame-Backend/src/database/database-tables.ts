import { bigint, bigserial, integer, pgTable, primaryKey, text, index } from 'drizzle-orm/pg-core';

const ms = (name: string) => bigint(name, { mode: 'number' });

export const devices = pgTable('devices', {
  id: text('id').primaryKey(),
  ed25519Public: text('ed25519_public').notNull(),
  x25519Public: text('x25519_public').notNull(),
  platform: text('platform', { enum: ['ios', 'android'] }).notNull(),
  pushToken: text('push_token'),
  createdAt: ms('created_at').notNull(),
});

export const nonces = pgTable(
  'nonces',
  {
    deviceId: text('device_id').notNull(),
    nonce: text('nonce').notNull(),
    expiresAt: ms('expires_at').notNull(),
  },
  (t) => [primaryKey({ columns: [t.deviceId, t.nonce] }), index('nonces_expires').on(t.expiresAt)],
);

export const families = pgTable('families', {
  id: text('id').primaryKey(),
  createdAt: ms('created_at').notNull(),
});

export const members = pgTable(
  'members',
  {
    familyId: text('family_id').notNull().references(() => families.id, { onDelete: 'cascade' }),
    deviceId: text('device_id').notNull().references(() => devices.id, { onDelete: 'cascade' }),
    role: text('role', { enum: ['PARENT', 'CHILD', 'DISPATCHER'] }).notNull(),
    ackCursor: ms('ack_cursor').notNull().default(0),
    joinedAt: ms('joined_at').notNull(),
  },
  (t) => [primaryKey({ columns: [t.familyId, t.deviceId] }), index('members_device').on(t.deviceId)],
);

export const pairings = pgTable(
  'pairings',
  {
    sid: text('sid').primaryKey(),
    codeHash: text('code_hash').notNull(),
    childDeviceId: text('child_device_id').notNull().references(() => devices.id, { onDelete: 'cascade' }),
    childFamilyId: text('child_family_id'),
    parentDeviceId: text('parent_device_id').references(() => devices.id, { onDelete: 'cascade' }),
    familyId: text('family_id'),
    wrappedKeyFromParent: text('wrapped_key_from_parent'),
    wrappedKeyFromChild: text('wrapped_key_from_child'),
    attempts: integer('attempts').notNull().default(0),
    status: text('status', { enum: ['open', 'claimed', 'confirmed'] }).notNull(),
    expiresAt: ms('expires_at').notNull(),
    // 1.11.0 (drizzle/0002_family_pin.sql): the family PIN check, docs/PAIRING_PROTOCOL.md §3a.
    pinSalt: text('pin_salt'),
    pinIter: integer('pin_iter'),
    pinVerifier: text('pin_verifier'),
    pinAttempts: integer('pin_attempts').notNull().default(0),
    pinConfirm: text('pin_confirm'),
  },
  (t) => [index('pairings_expires').on(t.expiresAt)],
);

/** 1.11.0: wrong-PIN lockout per child device (survives the 10-minute pairing sessions). */
export const pinLocks = pgTable('pin_locks', {
  deviceId: text('device_id').primaryKey().references(() => devices.id, { onDelete: 'cascade' }),
  lockouts: integer('lockouts').notNull().default(0),
  lockedUntil: ms('locked_until').notNull(),
});

export const accounts = pgTable('accounts', {
  id: text('id').primaryKey(),
  createdAt: ms('created_at').notNull(),
});

export const accountDevices = pgTable(
  'account_devices',
  {
    deviceId: text('device_id').primaryKey().references(() => devices.id, { onDelete: 'cascade' }),
    accountId: text('account_id').notNull().references(() => accounts.id, { onDelete: 'cascade' }),
  },
  (t) => [index('account_devices_account').on(t.accountId)],
);

export const accountBackups = pgTable(
  'account_backups',
  {
    accountId: text('account_id').notNull().references(() => accounts.id, { onDelete: 'cascade' }),
    familyId: text('family_id').notNull().references(() => families.id, { onDelete: 'cascade' }),
    blob: text('blob').notNull(),
    verifier: text('verifier').notNull(),
    updatedAt: ms('updated_at').notNull(),
  },
  (t) => [primaryKey({ columns: [t.accountId, t.familyId] })],
);

export const messages = pgTable(
  'messages',
  {
    cursor: bigserial('cursor', { mode: 'number' }).primaryKey(),
    id: text('id').notNull().unique(),
    familyId: text('family_id').notNull().references(() => families.id, { onDelete: 'cascade' }),
    sender: text('sender').notNull(),
    envelope: text('envelope').notNull(),
    expiresAt: ms('expires_at').notNull(),
  },
  (t) => [index('messages_family_cursor').on(t.familyId, t.cursor), index('messages_expires').on(t.expiresAt)],
);

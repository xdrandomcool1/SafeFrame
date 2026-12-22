import { bigint, bigserial, boolean, doublePrecision, integer, pgTable, primaryKey, text, index, uniqueIndex } from 'drizzle-orm/pg-core';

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
  /** 1.23.0: a parent lets this child's SOS reach the dispatcher (PAIRING_PROTOCOL.md §12). */
  dispatcherSharing: boolean('dispatcher_sharing').notNull().default(false),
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

// --- Dispatcher system (demo competition) ---
// Separate from the E2E wire protocol: the relay never sees plaintext family messages.
// Dispatcher incidents are reported through their own endpoint for the demo.

export const dispatcherIncidents = pgTable(
  'dispatcher_incidents',
  {
    id: text('id').primaryKey(),
    familyId: text('family_id').notNull(),
    childName: text('child_name').notNull(),
    lat: doublePrecision('lat'),
    lon: doublePrecision('lon'),
    accuracy: doublePrecision('accuracy'),
    severity: text('severity').notNull().default('HIGH'),
    status: text('status', { enum: ['active', 'resolved'] }).notNull().default('active'),
    createdAt: ms('created_at').notNull(),
    updatedAt: ms('updated_at').notNull(),
    locatedAt: ms('located_at'),
    organization: text('organization'),
    takenAt: ms('taken_at'),
    closeReason: text('close_reason'),
    closeNote: text('close_note'),
    familyEndedAt: ms('family_ended_at'),
    createdBy: text('created_by'),
    sealedCaseKey: text('sealed_case_key'),
  },
  (t) => [
    index('dispatcher_incidents_status').on(t.status),
    index('dispatcher_incidents_family').on(t.familyId),
    index('dispatcher_incidents_updated').on(t.updatedAt),
  ],
);

export const witnessReports = pgTable(
  'witness_reports',
  {
    id: text('id').primaryKey(),
    incidentId: text('incident_id').references(() => dispatcherIncidents.id, { onDelete: 'set null' }),
    lat: doublePrecision('lat').notNull(),
    lon: doublePrecision('lon').notNull(),
    description: text('description'),
    photoPath: text('photo_path').notNull(),
    photoMime: text('photo_mime').notNull(),
    createdAt: ms('created_at').notNull(),
  },
  (t) => [index('witness_reports_incident').on(t.incidentId)],
);

export const dispatcherChat = pgTable(
  'dispatcher_chat',
  {
    id: text('id').primaryKey(),
    incidentId: text('incident_id').references(() => dispatcherIncidents.id, { onDelete: 'cascade' }),
    reportId: text('report_id').references(() => witnessReports.id, { onDelete: 'cascade' }),
    senderType: text('sender_type', { enum: ['dispatcher', 'witness', 'family'] }).notNull(),
    senderName: text('sender_name').notNull(),
    message: text('message').notNull(),
    createdAt: ms('created_at').notNull(),
  },
  (t) => [index('dispatcher_chat_incident').on(t.incidentId), index('dispatcher_chat_report').on(t.reportId)],
);

export const dispatchedUnits = pgTable(
  'dispatched_units',
  {
    id: text('id').primaryKey(),
    incidentId: text('incident_id').notNull().references(() => dispatcherIncidents.id, { onDelete: 'cascade' }),
    unitType: text('unit_type', { enum: ['police', 'ambulance'] }).notNull(),
    unitCount: integer('unit_count').notNull().default(1),
    status: text('status', { enum: ['dispatched', 'on_scene', 'returned'] }).notNull().default('dispatched'),
    lat: doublePrecision('lat'),
    lon: doublePrecision('lon'),
    createdAt: ms('created_at').notNull(),
    updatedAt: ms('updated_at').notNull(),
  },
  (t) => [index('dispatched_units_incident').on(t.incidentId), index('dispatched_units_status').on(t.status)],
);

// --- Dispatcher bridge (demo, docs/DISPATCHER_BRIDGE.md) — ADD-ONLY block, migration 0005 ---
// The encrypted family bridge's own state: its device identity and every family key, sealed at
// rest with SF_DISPATCHER_BRIDGE_SECRET; invites keep only a hash of their secret.

export const dispatcherBridgeIdentity = pgTable('dispatcher_bridge_identity', {
  id: text('id').primaryKey(),
  sealed: text('sealed').notNull(),
  createdAt: ms('created_at').notNull(),
});

export const dispatcherBridgeInvites = pgTable(
  'dispatcher_bridge_invites',
  {
    id: text('id').primaryKey(),
    secretHash: text('secret_hash').notNull(),
    expiresAt: ms('expires_at').notNull(),
    usedAt: ms('used_at'),
    createdAt: ms('created_at').notNull(),
  },
  (t) => [index('dispatcher_bridge_invites_expires').on(t.expiresAt)],
);

export const dispatcherBridgeFamilies = pgTable('dispatcher_bridge_families', {
  familyId: text('family_id').primaryKey(),
  childName: text('child_name').notNull(),
  parentDeviceId: text('parent_device_id').notNull(),
  sealedFamilyKey: text('sealed_family_key'),
  cursor: ms('cursor').notNull().default(0),
  joinedAt: ms('joined_at').notNull(),
  lastSeenAt: ms('last_seen_at'),
  state: text('state', { enum: ['active', 'removed'] }).notNull().default('active'),
});

// --- Dispatcher access (relay 1.22.0, docs/DISPATCHER_ACCESS.md) — migration 0006 ---

export const dispatcherAccounts = pgTable(
  'dispatcher_accounts',
  {
    id: text('id').primaryKey(),
    organization: text('organization').notNull(),
    name: text('name').notNull(),
    email: text('email').notNull(),
    passwordHash: text('password_hash'),
    sealedTotpSecret: text('sealed_totp_secret').notNull(),
    totpLastStep: ms('totp_last_step').notNull().default(0),
    setupHash: text('setup_hash'),
    setupExpiresAt: ms('setup_expires_at'),
    createdAt: ms('created_at').notNull(),
    lastLoginAt: ms('last_login_at'),
  },
  (t) => [uniqueIndex('dispatcher_accounts_email').on(t.email), uniqueIndex('dispatcher_accounts_setup').on(t.setupHash)],
);

export const dispatcherSessions = pgTable(
  'dispatcher_sessions',
  {
    tokenHash: text('token_hash').primaryKey(),
    accountId: text('account_id').notNull().references(() => dispatcherAccounts.id, { onDelete: 'cascade' }),
    createdAt: ms('created_at').notNull(),
    expiresAt: ms('expires_at').notNull(),
  },
  (t) => [index('dispatcher_sessions_account').on(t.accountId), index('dispatcher_sessions_expires').on(t.expiresAt)],
);

/** No foreign key on purpose: the log keeps who did what after the account is deleted. */
export const dispatcherAudit = pgTable(
  'dispatcher_audit',
  {
    seq: bigserial('seq', { mode: 'number' }).primaryKey(),
    at: ms('at').notNull(),
    accountId: text('account_id'),
    actor: text('actor').notNull(),
    organization: text('organization').notNull(),
    action: text('action').notNull(),
    target: text('target'),
  },
  (t) => [index('dispatcher_audit_at').on(t.at)],
);

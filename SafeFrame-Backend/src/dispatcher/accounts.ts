/**
 * Dispatcher accounts (relay 1.22.0, docs/DISPATCHER_ACCESS.md): who may open the dispatcher
 * dashboard. There is no registration: the operator creates a named account for a person of an
 * organization and hands over a one-time setup link; that person sets a password and an
 * authenticator app (TOTP). Every sign-in needs both.
 *
 * - Passwords: scrypt with a random salt. TOTP secrets: sealed at rest (AtRestSealer). Setup and
 *   session tokens: 32 random bytes, only their SHA-256 is stored.
 * - Sessions live in the store, so deleting or resetting an account ends them at once.
 * - Who did what goes to the audit log (`audit`), without message texts or positions.
 */
import { createHmac, randomBytes, randomUUID, scrypt, timingSafeEqual, type ScryptOptions } from 'node:crypto';
import { b64u, sha256 } from '../api/signature-crypto.js';
import type { DispatcherAccountRow, Store } from '../database/store-interface.js';
import { FailedLoginLimiter } from '../telemetry/telemetry-dashboard-api.js';
import type { AtRestSealer } from './bridge/identity.js';

export const DISPATCHER_SESSION_TTL_MS = 8 * 3600_000;
export const DISPATCHER_SETUP_TTL_MS = 72 * 3600_000;
export const DISPATCHER_AUDIT_RETENTION_MS = 365 * 24 * 3600_000;
export const DISPATCHER_PASSWORD_MIN = 12;
export const DISPATCHER_PASSWORD_MAX = 200;

// --- password hashing ---

const SCRYPT = { N: 32768, r: 8, p: 3 };

function scryptKey(password: string, salt: Buffer, o: typeof SCRYPT): Promise<Buffer> {
  const opts: ScryptOptions = { ...o, maxmem: 128 * o.N * o.r * 2 };
  return new Promise((resolve, reject) => {
    scrypt(password.normalize('NFKC'), salt, 32, opts, (e, key) => (e ? reject(e) : resolve(key)));
  });
}

/** `scrypt$N$r$p$<salt>$<key>`: the cost is stored, so it can be raised later. */
export async function hashPassword(password: string): Promise<string> {
  const salt = randomBytes(16);
  const key = await scryptKey(password, salt, SCRYPT);
  return ['scrypt', SCRYPT.N, SCRYPT.r, SCRYPT.p, b64u.encode(salt), b64u.encode(key)].join('$');
}

export async function verifyPassword(password: string, stored: string): Promise<boolean> {
  const [kind, N, r, p, salt, key] = stored.split('$');
  if (kind !== 'scrypt' || !salt || !key) return false;
  const expected = b64u.decode(key);
  const given = await scryptKey(password, b64u.decode(salt), { N: Number(N), r: Number(r), p: Number(p) });
  return given.length === expected.length && timingSafeEqual(given, expected);
}

// --- TOTP (RFC 6238: SHA-1, 6 digits, 30 s — what every authenticator app supports) ---

const TOTP_STEP_MS = 30_000;
const BASE32 = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567';

export function base32(bytes: Uint8Array): string {
  let out = '';
  let buffer = 0;
  let bits = 0;
  for (const byte of bytes) {
    buffer = ((buffer << 8) | byte) & 0xffff;
    bits += 8;
    while (bits >= 5) {
      bits -= 5;
      out += BASE32[(buffer >> bits) & 31];
    }
  }
  if (bits > 0) out += BASE32[(buffer << (5 - bits)) & 31];
  return out;
}

export function totpCode(secret: Uint8Array, step: number): string {
  const counter = Buffer.alloc(8);
  counter.writeBigUInt64BE(BigInt(step));
  const mac = createHmac('sha1', secret).update(counter).digest();
  const at = mac[mac.length - 1]! & 15;
  return String((mac.readUInt32BE(at) & 0x7fffffff) % 1_000_000).padStart(6, '0');
}

export const totpStepAt = (now: number): number => Math.floor(now / TOTP_STEP_MS);

/** The time step the code belongs to (one step of clock drift either way), or null. */
export function matchTotp(secret: Uint8Array, code: string, now: number): number | null {
  if (!/^\d{6}$/.test(code)) return null;
  let found: number | null = null;
  for (const drift of [-1, 0, 1]) {
    const step = totpStepAt(now) + drift;
    if (timingSafeEqual(Buffer.from(totpCode(secret, step)), Buffer.from(code))) found = step;
  }
  return found;
}

// --- accounts ---

/** Who is behind a dashboard request; `accountId` is null for the operator and the local demo. */
export interface DispatcherActor {
  accountId: string | null;
  name: string;
  organization: string;
}

export const OPERATOR: DispatcherActor = { accountId: null, name: 'Operátor', organization: 'SafeFrame' };

export type DispatcherAuditAction =
  | 'account_created' | 'account_reset' | 'account_deleted' | 'setup_completed'
  | 'login' | 'login_failed' | 'logout'
  | 'incident_taken' | 'incident_released'
  | 'incident_viewed' | 'photo_viewed' | 'chat_sent' | 'incident_resolved' | 'incident_created'
  | 'invite_created' | 'family_removed';

export function auditDispatcher(
  store: Store, at: number, who: DispatcherActor, action: DispatcherAuditAction, target: string | null = null,
): Promise<void> {
  return store.insertDispatcherAudit({ at, accountId: who.accountId, actor: who.name, organization: who.organization, action, target });
}

export interface DispatcherAccountView {
  id: string;
  organization: string;
  name: string;
  email: string;
  state: 'active' | 'invited' | 'expired';
  createdAt: number;
  lastLoginAt: number | null;
}

const totpLabel = (accountId: string) => `dispatcher-totp|${accountId}`;
const tokenHash = (token: string) => sha256(token).toString('hex');
const actorOf = (a: DispatcherAccountRow): DispatcherActor => ({ accountId: a.id, name: a.name, organization: a.organization });

export class DispatcherAccounts {
  private readonly store: Store;
  private readonly sealer: AtRestSealer;
  private readonly now: () => number;
  /**
   * Wrong codes after a RIGHT password, per account: guessing a six-digit code from many addresses
   * stops here. Wrong passwords never count against the account, so nobody can lock a dispatcher
   * out by knowing the e-mail address.
   */
  private readonly wrongCodes = new FailedLoginLimiter(5);
  private dummyHash?: Promise<string>;

  constructor(deps: { store: Store; sealer: AtRestSealer; now?: () => number }) {
    this.store = deps.store;
    this.sealer = deps.sealer;
    this.now = deps.now ?? Date.now;
  }

  // --- the operator's side ---

  async create(input: { organization: string; name: string; email: string }) {
    const id = randomUUID();
    const setup = this.freshSetup(id);
    // Cases belong to an organization by its name, so a different spelling must not make a second one.
    const same = (a: string, b: string) => a.localeCompare(b, 'hu', { sensitivity: 'accent' }) === 0;
    const organization = (await this.store.listDispatcherAccounts()).find((a) => same(a.organization, input.organization))?.organization ?? input.organization;
    const row: DispatcherAccountRow = { id, ...input, organization, ...setup.patch, createdAt: this.now(), lastLoginAt: null };
    if (!(await this.store.insertDispatcherAccount(row))) return null;
    await auditDispatcher(this.store, this.now(), OPERATOR, 'account_created', input.email);
    return { account: this.view(row), setupToken: setup.token, expiresAt: setup.patch.setupExpiresAt };
  }

  /** A new setup link: the old password, authenticator and sessions stop working at once. */
  async reset(id: string) {
    const row = await this.store.getDispatcherAccount(id);
    if (!row) return null;
    const setup = this.freshSetup(id);
    await this.store.updateDispatcherAccount(id, setup.patch);
    await this.store.deleteDispatcherSessionsOf(id);
    await auditDispatcher(this.store, this.now(), OPERATOR, 'account_reset', row.email);
    return { account: this.view({ ...row, ...setup.patch }), setupToken: setup.token, expiresAt: setup.patch.setupExpiresAt };
  }

  async remove(id: string): Promise<boolean> {
    const row = await this.store.getDispatcherAccount(id);
    if (!row) return false;
    await this.store.deleteDispatcherAccount(id);
    await auditDispatcher(this.store, this.now(), OPERATOR, 'account_deleted', row.email);
    return true;
  }

  async list(): Promise<DispatcherAccountView[]> {
    return (await this.store.listDispatcherAccounts()).map((r) => this.view(r));
  }

  // --- the dispatcher's side ---

  /** What the setup page shows. The same until the setup is finished, so a reload is harmless. */
  async setupInfo(token: string) {
    const row = await this.pending(token);
    if (!row) return null;
    const secret = base32(this.secretOf(row));
    const issuer = 'SafeFrame Diszpécser';
    return {
      name: row.name,
      organization: row.organization,
      email: row.email,
      secret,
      otpauth: `otpauth://totp/${encodeURIComponent(issuer)}:${encodeURIComponent(row.email)}?secret=${secret}&issuer=${encodeURIComponent(issuer)}`,
    };
  }

  async finishSetup(token: string, password: string, code: string): Promise<{ session: string } | 'invalid_setup' | 'bad_code'> {
    const row = await this.pending(token);
    if (!row) return 'invalid_setup';
    if (!(await this.acceptCode(row, code))) return 'bad_code';
    await this.store.updateDispatcherAccount(row.id, {
      passwordHash: await hashPassword(password),
      setupHash: null,
      setupExpiresAt: null,
      lastLoginAt: this.now(),
    });
    await this.store.deleteDispatcherSessionsOf(row.id);
    await auditDispatcher(this.store, this.now(), actorOf(row), 'setup_completed');
    return { session: await this.openSession(row.id) };
  }

  /** Null for every reason alike: unknown address, wrong password, wrong or reused code, too many codes. */
  async login(email: string, password: string, code: string): Promise<{ session: string } | null> {
    const row = await this.store.getDispatcherAccountByEmail(email);
    if (!row?.passwordHash) {
      // The same work as a real check, so the answer time does not tell which addresses exist.
      this.dummyHash ??= hashPassword(randomBytes(16).toString('hex'));
      await verifyPassword(password, await this.dummyHash);
      return null;
    }
    const passwordOk = await verifyPassword(password, row.passwordHash);
    const ok = passwordOk && this.wrongCodes.blockedFor(row.id, this.now()) === 0 && (await this.acceptCode(row, code));
    if (!ok) {
      if (passwordOk) this.wrongCodes.fail(row.id, this.now());
      await auditDispatcher(this.store, this.now(), actorOf(row), 'login_failed');
      return null;
    }
    this.wrongCodes.succeed(row.id);
    await this.store.updateDispatcherAccount(row.id, { lastLoginAt: this.now() });
    await auditDispatcher(this.store, this.now(), actorOf(row), 'login');
    return { session: await this.openSession(row.id) };
  }

  async actorFor(session: string | undefined): Promise<DispatcherActor | null> {
    if (!session) return null;
    const s = await this.store.getDispatcherSession(tokenHash(session));
    if (!s || s.expiresAt <= this.now()) return null;
    const row = await this.store.getDispatcherAccount(s.accountId);
    return row?.passwordHash ? actorOf(row) : null;
  }

  async logout(session: string): Promise<void> {
    const who = await this.actorFor(session);
    await this.store.deleteDispatcherSession(tokenHash(session));
    if (who) await auditDispatcher(this.store, this.now(), who, 'logout');
  }

  // --- internals ---

  private freshSetup(id: string) {
    const token = b64u.encode(randomBytes(32));
    return {
      token,
      patch: {
        passwordHash: null,
        sealedTotpSecret: this.sealer.seal(totpLabel(id), randomBytes(20)),
        totpLastStep: 0,
        setupHash: tokenHash(token),
        setupExpiresAt: this.now() + DISPATCHER_SETUP_TTL_MS,
      },
    };
  }

  private async pending(token: string): Promise<DispatcherAccountRow | null> {
    const row = await this.store.getDispatcherAccountBySetupHash(tokenHash(token));
    return row && row.setupExpiresAt !== null && row.setupExpiresAt > this.now() ? row : null;
  }

  private secretOf(row: DispatcherAccountRow): Buffer {
    return this.sealer.open(totpLabel(row.id), row.sealedTotpSecret);
  }

  private async acceptCode(row: DispatcherAccountRow, code: string): Promise<boolean> {
    const step = matchTotp(this.secretOf(row), code, this.now());
    return step !== null && (await this.store.useDispatcherTotpStep(row.id, step));
  }

  private async openSession(accountId: string): Promise<string> {
    const token = b64u.encode(randomBytes(32));
    const t = this.now();
    await this.store.insertDispatcherSession({ tokenHash: tokenHash(token), accountId, createdAt: t, expiresAt: t + DISPATCHER_SESSION_TTL_MS });
    return token;
  }

  private view(r: DispatcherAccountRow): DispatcherAccountView {
    const state = r.passwordHash ? 'active' : (r.setupExpiresAt ?? 0) > this.now() ? 'invited' : 'expired';
    return { id: r.id, organization: r.organization, name: r.name, email: r.email, state, createdAt: r.createdAt, lastLoginAt: r.lastLoginAt };
  }
}

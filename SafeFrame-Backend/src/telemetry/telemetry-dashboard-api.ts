/**
 * Relay 1.12.0: the telemetry page (`web/telemetria.html`, served on the telemetry host, by default
 * telemetria.csg.technology). The page reads one JSON document, built here from the detection
 * log's summary (telemetry.ts).
 *
 * What it may show is deliberately narrow (docs/PRIVACY.md "Detection log"): aggregates per day,
 * class, app (package name), skip reason and phone type (manufacturer + model). Never a device id,
 * never a single raw line, never a file to download.
 *
 * Apart from the session signer (which resolves its salt from the environment or a persisted file
 * once, at construction) and the Redis-backed login limiter, this module is pure: no files, no
 * requests on the request path.
 */
import { createHmac, pbkdf2Sync, randomBytes, timingSafeEqual } from 'node:crypto';
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { homedir } from 'node:os';
import { dirname, join } from 'node:path';
import { SKIP_REASONS, type SkipCounts } from '../notifications/daily-digest-builder.js';
import { SUMMARY_THRESHOLDS, type Summary } from './detection-log-storage.js';

/**
 * The app's per-class mask thresholds (PreciseSpatialDetector.getPerClassThreshold, app 2.17.0).
 * Classes missing here have no safety category and are never masked (faces, feet, armpits).
 * Shown next to the measured scores; the page labels them as the app's built-in values, because
 * the remote config can raise them per app.
 */
export const APP_THRESHOLDS: Record<number, number> = {
  4: 0.3, 14: 0.3, 6: 0.3,
  3: 0.32, 2: 0.32,
  0: 0.35, 15: 0.35,
  16: 0.38, 17: 0.38,
  5: 0.5,
  13: 0.55,
};

export interface TelemetryView {
  generatedAt: number;
  days: number;
  /** The app filter of this answer; null = every app. */
  app: string | null;
  /** Newest upload of any phone (the newest day file's write time), ms; null = none in 2 days. */
  lastUpload: number | null;
  /** Every app seen in the period, for the picker (independent of the filter). */
  apps: string[];
  totals: { phones: number; frames: number; detections: number; masked: number; repeats: number };
  thresholds: string[];
  byDay: { day: string; frames: number; detections: number; masked: number }[];
  byApp: { app: string; frames: number; detections: number; masked: number }[];
  byClass: {
    cls: number;
    name: string;
    appThreshold: number | null;
    count: number;
    masked: number;
    median: number;
    max: number;
    medianArea: number;
    medianSkin: number | null;
    atOrAbove: Record<string, number>;
    histogram: Record<string, number>;
    skipped: SkipCounts;
  }[];
  /** Not masked, by reason: `below` = under the class threshold (or an app older than 2.5.0). */
  byWhy: { below: number } & SkipCounts;
  byPhoneType: {
    device: string;
    phones: number;
    frames: number;
    detections: number;
    masked: number;
    latencyP50: number | null;
    latencyP90: number | null;
    tempMax: number | null;
    oneTileMinutes: number;
    perfMinutes: number;
    lastSeen: number | null;
  }[];
}

export function telemetryView(s: Summary, opts: { app?: string; lastUpload: number | null; now: number }): TelemetryView {
  const skippedOf = (c: Summary['classes'][number]) => SKIP_REASONS.reduce((n, r) => n + c.skipped[r], 0);
  const masked = s.classes.reduce((n, c) => n + c.masked, 0);
  // Without a fresh file (2+ days of silence) the newest line in the period still tells when.
  const seen = Object.values(s.lastSeenByType);
  const lastUpload = opts.lastUpload ?? (seen.length ? Math.max(...seen) : null);
  return {
    generatedAt: opts.now,
    days: s.days,
    app: opts.app ?? null,
    lastUpload,
    apps: s.appsSeen,
    totals: { phones: s.devices, frames: s.frames, detections: s.detections, masked, repeats: s.repeats },
    thresholds: SUMMARY_THRESHOLDS.map((t) => t.toFixed(2)),
    byDay: s.byDay.map((d) => ({
      day: d.day,
      frames: d.frames,
      detections: Object.values(d.byClass).reduce((n, c) => n + c.count, 0),
      masked: d.covered,
    })),
    byApp: s.apps.map((a) => ({ app: a.app, frames: a.frames, detections: a.detections, masked: a.masked })),
    byClass: s.classes.map((c) => ({
      cls: c.cls,
      name: c.name,
      appThreshold: APP_THRESHOLDS[c.cls] ?? null,
      count: c.count,
      masked: c.masked,
      median: c.median,
      max: c.max,
      medianArea: c.medianArea,
      medianSkin: c.medianSkin,
      atOrAbove: c.atOrAbove,
      histogram: c.histogram,
      skipped: c.skipped,
    })),
    byWhy: {
      below: s.classes.reduce((n, c) => n + Math.max(0, c.count - c.masked - skippedOf(c)), 0),
      ...(Object.fromEntries(SKIP_REASONS.map((r) => [r, s.classes.reduce((n, c) => n + c.skipped[r], 0)])) as SkipCounts),
    },
    byPhoneType: s.devicesByType.map((d) => ({
      device: d.device,
      phones: d.phones,
      frames: d.frames,
      detections: d.detections,
      masked: d.masked,
      latencyP50: d.latencyP50,
      latencyP90: d.latencyP90,
      tempMax: d.tempMax,
      oneTileMinutes: d.oneTileMinutes,
      perfMinutes: d.perfMinutes,
      lastSeen: s.lastSeenByType[d.device] ?? null,
    })),
  };
}

/**
 * Failed operator-token attempts per client (relay 1.12.0). The token is long and random, so this
 * is not what keeps it secret; it keeps a guessing script from running at the global request
 * budget. Keyed by the address Cloudflare saw (`cf-connecting-ip`, which a visitor cannot set
 * through Cloudflare), else the socket address: `req.ip` follows X-Forwarded-For, which a visitor
 * can fill with anything.
 *
 * The counters live in this process's memory. That is fine for a single-replica deployment (the
 * intended one, docs/OPERATIONS_AND_DEPLOY_GUIDE.md "Telemetry page"); with several replicas each
 * replica counts on its own, so a guesser gets N x the attempts. For a multi-replica deployment
 * wire `RedisFailedLoginLimiter` instead (see below; the wiring point is `new FailedLoginLimiter()`
 * in api/http-routes.ts, owned by that file's session). `limiterDeploymentWarning` is logged at
 * startup (start-server.ts) so an unintended multi-replica run is visible in the logs.
 */
export class FailedLoginLimiter {
  private readonly failures = new Map<string, { count: number; since: number }>();

  constructor(
    private readonly maxFailures = 10,
    private readonly windowMs = 15 * 60_000,
    /** Clients tracked at most; the oldest entry goes first, so memory stays bounded. */
    private readonly maxClients = 10_000,
  ) {}

  /** Ms until this client may try again; 0 = it may. */
  blockedFor(key: string, now: number): number {
    const f = this.failures.get(key);
    if (!f) return 0;
    if (now - f.since >= this.windowMs) {
      this.failures.delete(key);
      return 0;
    }
    return f.count >= this.maxFailures ? f.since + this.windowMs - now : 0;
  }

  fail(key: string, now: number) {
    const f = this.failures.get(key);
    if (f && now - f.since < this.windowMs) {
      f.count++;
      return;
    }
    this.failures.delete(key);
    if (this.failures.size >= this.maxClients) {
      const oldest = this.failures.keys().next().value;
      if (oldest !== undefined) this.failures.delete(oldest);
    }
    this.failures.set(key, { count: 1, since: now });
  }

  succeed(key: string) {
    this.failures.delete(key);
  }
}

/**
 * The startup warning about the per-process login limiter, or null when there is nothing to say.
 * Pure: the env is handed in, so it is trivially testable. Logged once from start-server.ts.
 *
 * - No `SF_REDIS_URL`: the in-memory `FailedLoginLimiter` is in use. Single replica = fine;
 *   several replicas = each counts on its own, so say so loudly.
 * - `SF_REDIS_URL` set: the operator asked for shared counters, but the relay wiring
 *   (api/http-routes.ts) still constructs the in-memory limiter until that file's owner switches
 *   it to `openSharedFailedLoginLimiter()` — say that too, honestly.
 */
export function limiterDeploymentWarning(env: NodeJS.ProcessEnv = process.env): string | null {
  if (env.SF_REDIS_URL) {
    return 'WARNING: SF_REDIS_URL is set but the login limiter still keeps counters in per-process memory ' +
      '(api/http-routes.ts constructs FailedLoginLimiter; switch it to openSharedFailedLoginLimiter() to share them). ' +
      'Until then: do not run multiple replicas.';
  }
  return 'WARNING: FailedLoginLimiter is per-process, do not run multiple replicas ' +
    '(single-replica deployment is fine; for shared counters set SF_REDIS_URL and wire openSharedFailedLoginLimiter()).';
}

/**
 * The minimal Redis command set the shared limiter needs. Maps 1:1 to ioredis (`eval`, `del`);
 * with node-redis wrap `sendCommand`. Kept this small so the limiter is testable without a server.
 */
export interface LimiterRedisClient {
  eval(script: string, numKeys: number, ...args: Array<string | number>): Promise<unknown>;
  del(key: string): Promise<unknown>;
}

/** Atomic increment-with-window: only the first increment sets the expiry, so a crash mid-way cannot reset the window. */
export const REDIS_FAIL_SCRIPT = `local c = redis.call('INCR', KEYS[1])
if c == 1 then
  redis.call('PEXPIRE', KEYS[1], ARGV[1])
end
return c`;

/** Returns {count, pttl}; pttl is -2 when the key is gone, -1 when it lost its expiry. */
export const REDIS_STATE_SCRIPT = `local c = redis.call('GET', KEYS[1])
if not c then
  return {0, -2}
end
return {tonumber(c), redis.call('PTTL', KEYS[1])}`;

/**
 * The Redis-backed variant of `FailedLoginLimiter`: the same 10-failures-per-15-minutes policy,
 * but the counters live in Redis, so every replica of the relay shares one count. Expiry is
 * Redis-side, so the clock is not handed in. Fail-closed: a key that lost its expiry (a crash
 * between INCR and PEXPIRE) blocks for a full window instead of forgetting.
 *
 * Not wired into api/http-routes.ts from here — that file is owned by another session; the
 * one-line switch is `new FailedLoginLimiter()` → `await openSharedFailedLoginLimiter()` (with the
 * call sites awaiting the now-async methods).
 */
export class RedisFailedLoginLimiter {
  constructor(
    private readonly redis: LimiterRedisClient,
    private readonly maxFailures = 10,
    private readonly windowMs = 15 * 60_000,
    private readonly keyPrefix = 'sf:telemetry:fail:',
  ) {}

  private key(key: string): string {
    return this.keyPrefix + key;
  }

  /** Ms until this client may try again; 0 = it may. */
  async blockedFor(key: string): Promise<number> {
    const [count, pttl] = (await this.redis.eval(REDIS_STATE_SCRIPT, 1, this.key(key))) as [number, number];
    if (!count || count < this.maxFailures) return 0;
    if (pttl === -2) return 0;
    if (pttl < 0) return this.windowMs; // no expiry left: fail closed for a full window
    return pttl;
  }

  async fail(key: string): Promise<void> {
    await this.redis.eval(REDIS_FAIL_SCRIPT, 1, this.key(key), this.windowMs);
  }

  async succeed(key: string): Promise<void> {
    await this.redis.del(this.key(key));
  }
}

/**
 * Opens the shared limiter when `SF_REDIS_URL` is set, else null. The ioredis import is dynamic so
 * a relay without Redis pays nothing at startup; the package is a regular dependency, so the import
 * only fails when the installation is broken. `connect` is a test seam (an injected client factory);
 * production leaves it out. Wiring into api/http-routes.ts belongs to that file's owner (see
 * `RedisFailedLoginLimiter`).
 */
export async function openSharedFailedLoginLimiter(
  env: NodeJS.ProcessEnv = process.env,
  connect?: (url: string) => LimiterRedisClient,
): Promise<RedisFailedLoginLimiter | null> {
  const url = env.SF_REDIS_URL?.trim();
  if (!url) return null;
  if (connect) return new RedisFailedLoginLimiter(connect(url));
  // Named export: ioredis 6 is CJS without an "exports" map, and its `.default` does not type as
  // constructable under node16/nodenext resolution (at runtime `default` and `Redis` are the same).
  const { Redis } = await import('ioredis');
  const client = new Redis(url, { maxRetriesPerRequest: 2, enableOfflineQueue: false });
  // Without a listener an ioredis 'error' event throws; warn instead of taking the relay down.
  client.on('error', (err: Error) => console.warn(`telemetry login limiter redis: ${err.message}`));
  return new RedisFailedLoginLimiter(client);
}

/**
 * Telemetry session-key derivation (hardened 2026-12-21, security audit). The pre-audit scheme was
 * a single fast HMAC of the password (`createHmac('sha256', 'safeframe-telemetry-session-v1')`),
 * so anyone holding a cookie (`<exp>.<sig>`) could brute-force the password offline at full speed,
 * past any server-side rate limit. Now the key is PBKDF2-HMAC-SHA256 with 100 000 iterations over
 * a random, persisted salt: one guess costs ~10^5 SHA-256 compressions instead of one, and the
 * salt forces a per-installation rainbow table.
 *
 * The label is versioned (`...-v2`): cookies signed with the old v1 key never verify, so every
 * existing session is invalidated by this change (accepted: an operator tool, re-login is fine).
 */
export const SESSION_KDF_ITERATIONS = 100_000;
/** Domain-separation label, versioned. v2 = PBKDF2 + random salt; v1 cookies never verify again. */
export const SESSION_KDF_LABEL = 'safeframe-telemetry-session-v2';

/** PBKDF2-HMAC-SHA256 over `label:salt`, 32 bytes out. Exported so the KDF itself is unit-testable. */
export function deriveSessionKey(
  password: string,
  salt: string | Buffer,
  iterations: number = SESSION_KDF_ITERATIONS,
): Buffer {
  const saltBytes = Buffer.isBuffer(salt) ? salt : Buffer.from(String(salt), 'utf8');
  return pbkdf2Sync(password, Buffer.concat([Buffer.from(`${SESSION_KDF_LABEL}:`, 'utf8'), saltBytes]), iterations, 32, 'sha256');
}

export interface SessionSignerOptions {
  /** Explicit salt (tests, embedding). Wins over every env var and file. */
  salt?: string | Buffer;
  /** Read-or-create path for a generated random salt; defaults to `SAFEFRAME_TELEMETRY_SALT_FILE` or `~/.safeframe/telemetry-session-salt`. */
  saltFile?: string;
  /** PBKDF2 iterations; defaults to `SESSION_KDF_ITERATIONS` (100 000). Lower only in tests. */
  iterations?: number;
  /** Where a non-fatal salt warning goes; defaults to console.warn. */
  logger?: (line: string) => void;
}

/**
 * Resolves the session salt, in order: explicit option → `SAFEFRAME_TELEMETRY_SESSION_SALT` →
 * `SAFEFRAME_TELEMETRY_SESSION_SALT_FILE` (Docker-secrets style, the file's content is the salt) →
 * a read-or-create salt file (`SAFEFRAME_TELEMETRY_SALT_FILE`, default
 * `~/.safeframe/telemetry-session-salt`; generated as 32 random bytes, written 0600).
 *
 * The salt is not secret — it only has to be random and stable — but it must not be guessable
 * ahead of time, and every signer in a process must resolve the same one. If the file can neither
 * be read nor written, the process falls back to one ephemeral random salt (shared by all signers
 * in the process) and warns: sessions then do not survive a restart, which fails safe.
 */
export function resolveSessionSalt(opts: SessionSignerOptions = {}, env: NodeJS.ProcessEnv = process.env): Buffer {
  if (opts.salt !== undefined) {
    return Buffer.isBuffer(opts.salt) ? opts.salt : Buffer.from(String(opts.salt), 'utf8');
  }
  const inline = env.SAFEFRAME_TELEMETRY_SESSION_SALT?.trim();
  if (inline) return Buffer.from(inline, 'utf8');
  const secretFile = env.SAFEFRAME_TELEMETRY_SESSION_SALT_FILE?.trim();
  if (secretFile) {
    // Pointed at a secrets file that is missing or empty: fail loudly at startup, not silently.
    const content = readFileSync(secretFile, 'utf8').trim();
    if (!content) throw new Error(`SAFEFRAME_TELEMETRY_SESSION_SALT_FILE (${secretFile}) is empty`);
    return Buffer.from(content, 'utf8');
  }
  const path = (opts.saltFile ?? env.SAFEFRAME_TELEMETRY_SALT_FILE ?? join(homedir(), '.safeframe', 'telemetry-session-salt')).trim();
  try {
    const existing = readFileSync(path, 'utf8').trim();
    if (existing) return Buffer.from(existing, 'utf8');
  } catch {
    // missing or unreadable: fall through to generate
  }
  const generated = randomBytes(32).toString('hex');
  try {
    mkdirSync(dirname(path), { recursive: true });
    writeFileSync(path, generated + '\n', { mode: 0o600 });
    return Buffer.from(generated, 'utf8');
  } catch {
    return ephemeralSalt(opts.logger ?? ((line) => console.warn(line)));
  }
}

/** One random salt per process, for when no salt could be persisted; sessions die on restart (safe). */
let processEphemeralSalt: Buffer | null = null;
function ephemeralSalt(log: (line: string) => void): Buffer {
  if (!processEphemeralSalt) {
    processEphemeralSalt = randomBytes(32);
    log('WARNING: the telemetry session salt could not be persisted; sessions will not survive a restart');
  }
  return processEphemeralSalt;
}

/**
 * Relay 1.12.0: the telemetry page's login. The operator types a password once; the server hands
 * back a signed, HttpOnly session cookie, so the password itself is never stored in the browser and
 * never rides on every request. A cookie is `<expiryMs>.<sig>`; the expiry is inside the signed
 * text, so it cannot be pushed out by editing the value.
 *
 * Hardened 2026-12-21 (security audit): the signing key is now PBKDF2-HMAC-SHA256 (100 000
 * iterations) over the password and a random, persisted salt (see `resolveSessionSalt`), not a
 * single fast HMAC — a stolen cookie no longer allows fast offline password guessing. The label
 * bumped to v2, so all pre-hardening cookies are invalid and every operator logs in again.
 *
 * Cookie flags are set at the route, in api/http-routes.ts (owned by another session, not edited
 * here): `HttpOnly; SameSite=Strict; Path=/telemetria`, plus `Secure` only when the visitor's
 * scheme is HTTPS (`visitorScheme` — the page itself refuses plain HTTP through Cloudflare, so the
 * password and the cookie never cross the internet in clear text). The route's `Max-Age` is
 * client-side only; what the server enforces is the signed expiry inside the cookie, which this
 * class issues with a 4 h TTL (was 12 h).
 *
 * Password rotation is an env-var change plus a restart (`SAFEFRAME_TELEMETRY_PASSWORD`, minimum
 * 12 chars since the hardening, enforced in server-config.ts): the derived key changes with the
 * password, so every outstanding session dies with the rotation — there is no change-password
 * endpoint that could skip proving the old password.
 */
export class SessionSigner {
  private readonly key: Buffer;

  constructor(
    password: string,
    private readonly ttlMs = 4 * 3600_000,
    opts: SessionSignerOptions = {},
  ) {
    this.key = deriveSessionKey(password, resolveSessionSalt(opts), opts.iterations ?? SESSION_KDF_ITERATIONS);
  }

  /** A fresh cookie value for a login at `now`. */
  issue(now: number): string {
    const exp = now + this.ttlMs;
    return `${exp}.${this.sign(String(exp))}`;
  }

  /** True when the value is one we issued and it has not expired. */
  verify(value: unknown, now: number): boolean {
    if (typeof value !== 'string') return false;
    const dot = value.indexOf('.');
    if (dot <= 0) return false;
    const exp = Number(value.slice(0, dot));
    if (!Number.isFinite(exp) || exp <= now) return false;
    const expected = Buffer.from(this.sign(value.slice(0, dot)));
    const given = Buffer.from(value.slice(dot + 1));
    return expected.length === given.length && timingSafeEqual(expected, given);
  }

  private sign(text: string): string {
    return createHmac('sha256', this.key).update(text).digest('base64url');
  }
}

/** The Host header without a port, lower case. The raw header: X-Forwarded-Host is the visitor's to set. */
export function hostOf(header: unknown): string {
  if (typeof header !== 'string') return '';
  return header.trim().toLowerCase().replace(/:\d+$/, '');
}

/**
 * The scheme the visitor used on Cloudflare's edge: `cf-visitor` (`{"scheme":"https"}`), else
 * `x-forwarded-proto`. Only meaningful on a request that came through Cloudflare.
 */
export function visitorScheme(headers: Record<string, unknown>): string {
  const visitor = headers['cf-visitor'];
  if (typeof visitor === 'string') {
    try {
      const scheme = (JSON.parse(visitor) as { scheme?: unknown }).scheme;
      if (typeof scheme === 'string') return scheme.toLowerCase();
    } catch {
      // fall through to x-forwarded-proto
    }
  }
  const proto = headers['x-forwarded-proto'];
  return typeof proto === 'string' ? proto.split(',')[0]!.trim().toLowerCase() : '';
}

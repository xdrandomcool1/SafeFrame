import { createHmac } from 'node:crypto';
import { mkdtempSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { afterEach, describe, expect, it } from 'vitest';
import { loadConfig } from '../src/server-config.js';
import {
  deriveSessionKey,
  FailedLoginLimiter,
  limiterDeploymentWarning,
  openSharedFailedLoginLimiter,
  REDIS_FAIL_SCRIPT,
  REDIS_STATE_SCRIPT,
  RedisFailedLoginLimiter,
  resolveSessionSalt,
  SESSION_KDF_ITERATIONS,
  SessionSigner,
  type LimiterRedisClient,
} from '../src/telemetry/telemetry-dashboard-api.js';

/**
 * 2026-12-21 security audit hardening of the telemetry dashboard auth:
 * PBKDF2+salt session keys (offline brute-force), salt persistence, old-cookie invalidation,
 * 4 h sessions, the 12-char password floor, the per-process limiter warning and the Redis-backed
 * limiter option. Route-level flags (Secure/HttpOnly/SameSite, Max-Age) live in api/http-routes.ts,
 * owned by another session, and are covered by telemetry-page.test.ts.
 */

const PASSWORD = 'correct horse battery staple';
const NOW = 1_700_000_000_000;

describe('session key derivation (PBKDF2, audit finding 1)', () => {
  it('derives 32 bytes, deterministically, from password + salt + iterations', () => {
    const a = deriveSessionKey(PASSWORD, 'salt-1');
    expect(a.length).toBe(32);
    expect(deriveSessionKey(PASSWORD, 'salt-1').equals(a)).toBe(true);
    expect(deriveSessionKey(PASSWORD, 'salt-2').equals(a)).toBe(false); // salt is mixed in
    expect(deriveSessionKey('other-password', 'salt-1').equals(a)).toBe(false);
    expect(deriveSessionKey(PASSWORD, 'salt-1', 1_000).equals(deriveSessionKey(PASSWORD, 'salt-1', 2_000))).toBe(false);
  });

  it('uses 100 000 PBKDF2 iterations by default, not a single fast HMAC', () => {
    // The default equals an explicit 100 000-iteration run and differs from a fast one.
    expect(deriveSessionKey(PASSWORD, 'salt').equals(deriveSessionKey(PASSWORD, 'salt', SESSION_KDF_ITERATIONS))).toBe(true);
    expect(SESSION_KDF_ITERATIONS).toBe(100_000);
    expect(deriveSessionKey(PASSWORD, 'salt').equals(deriveSessionKey(PASSWORD, 'salt', 1))).toBe(false);
    // And it is not the pre-audit key, which was one fast HMAC of the password.
    const legacyKey = createHmac('sha256', 'safeframe-telemetry-session-v1').update(PASSWORD).digest();
    expect(deriveSessionKey(PASSWORD, 'salt').equals(legacyKey)).toBe(false);
  });
});

describe('SessionSigner (hardened)', () => {
  it('verifies across instances with the same password and salt (a restart keeps sessions)', () => {
    const cookie = new SessionSigner(PASSWORD, 60_000, { salt: 's' }).issue(NOW);
    expect(new SessionSigner(PASSWORD, 60_000, { salt: 's' }).verify(cookie, NOW + 1)).toBe(true);
  });

  it('does not verify with a different salt: the salt is part of the key', () => {
    const cookie = new SessionSigner(PASSWORD, 60_000, { salt: 's1' }).issue(NOW);
    expect(new SessionSigner(PASSWORD, 60_000, { salt: 's2' }).verify(cookie, NOW + 1)).toBe(false);
  });

  it('invalidates every pre-hardening (v1) session cookie', () => {
    // Forge a cookie exactly the way the pre-audit code signed it: one fast HMAC, no salt, v1 label.
    const legacyKey = createHmac('sha256', 'safeframe-telemetry-session-v1').update(PASSWORD).digest();
    const exp = String(NOW + 3600_000);
    const legacyCookie = `${exp}.${createHmac('sha256', legacyKey).update(exp).digest('base64url')}`;
    expect(new SessionSigner(PASSWORD, undefined, { salt: 'any-salt' }).verify(legacyCookie, NOW)).toBe(false);
  });

  it('issues 4 h sessions by default (was 12 h)', () => {
    const cookie = new SessionSigner(PASSWORD, undefined, { salt: 's' }).issue(NOW);
    expect(Number(cookie.slice(0, cookie.indexOf('.')))).toBe(NOW + 4 * 3600_000);
    // …and the server still enforces the signed expiry, not the browser's Max-Age.
    const s = new SessionSigner(PASSWORD, undefined, { salt: 's' });
    expect(s.verify(cookie, NOW + 4 * 3600_000 - 1)).toBe(true);
    expect(s.verify(cookie, NOW + 4 * 3600_000)).toBe(false);
  });

  it('keeps sessions across a "restart" when the salt is persisted to a file', () => {
    const dir = mkdtempSync(join(tmpdir(), 'sf-signer-salt-'));
    try {
      const saltFile = join(dir, 'salt');
      const cookie = new SessionSigner(PASSWORD, 60_000, { saltFile }).issue(NOW);
      // A new signer (new process) reads the same salt file and verifies the old cookie.
      expect(new SessionSigner(PASSWORD, 60_000, { saltFile }).verify(cookie, NOW + 1)).toBe(true);
    } finally {
      rmSync(dir, { recursive: true, force: true });
    }
  });
});

describe('resolveSessionSalt', () => {
  it('prefers the explicit option over every env var', () => {
    const salt = resolveSessionSalt({ salt: 'explicit' }, { SAFEFRAME_TELEMETRY_SESSION_SALT: 'env' });
    expect(salt.toString('utf8')).toBe('explicit');
  });

  it('takes the inline env salt, then the Docker-secrets file', () => {
    expect(resolveSessionSalt({}, { SAFEFRAME_TELEMETRY_SESSION_SALT: 'env-salt' }).toString('utf8')).toBe('env-salt');
    const dir = mkdtempSync(join(tmpdir(), 'sf-salt-secret-'));
    try {
      const file = join(dir, 'secret');
      writeFileSync(file, 'file-salt\n');
      expect(resolveSessionSalt({}, { SAFEFRAME_TELEMETRY_SESSION_SALT_FILE: file }).toString('utf8')).toBe('file-salt');
      // A secrets file that is missing or empty fails loudly at startup, not silently.
      writeFileSync(file, '  \n');
      expect(() => resolveSessionSalt({}, { SAFEFRAME_TELEMETRY_SESSION_SALT_FILE: file })).toThrow();
      expect(() => resolveSessionSalt({}, { SAFEFRAME_TELEMETRY_SESSION_SALT_FILE: join(dir, 'missing') })).toThrow();
    } finally {
      rmSync(dir, { recursive: true, force: true });
    }
  });

  it('generates a random salt file (0600) on first run and reuses it after', () => {
    const dir = mkdtempSync(join(tmpdir(), 'sf-salt-file-'));
    try {
      const file = join(dir, 'nested', 'telemetry-session-salt');
      const first = resolveSessionSalt({ saltFile: file }, {});
      expect(first.toString('utf8')).toMatch(/^[0-9a-f]{64}$/);
      expect(statSync(file).mode & 0o777).toBe(0o600);
      // Second run (a restart) reads the same salt back.
      expect(resolveSessionSalt({ saltFile: file }, {}).equals(first)).toBe(true);
      // An existing file is never overwritten.
      writeFileSync(file, 'operator-chosen\n');
      expect(resolveSessionSalt({ saltFile: file }, {}).toString('utf8')).toBe('operator-chosen');
      // The env var points at the same kind of file.
      const viaEnv = join(dir, 'via-env');
      expect(resolveSessionSalt({}, { SAFEFRAME_TELEMETRY_SALT_FILE: viaEnv }).toString('utf8')).toMatch(/^[0-9a-f]{64}$/);
    } finally {
      rmSync(dir, { recursive: true, force: true });
    }
  });

  it('falls back to one ephemeral per-process salt (with a warning) when nothing can be persisted', () => {
    const dir = mkdtempSync(join(tmpdir(), 'sf-salt-ephemeral-'));
    try {
      // A path under a regular file can neither be read nor created.
      const blocker = join(dir, 'blocker');
      writeFileSync(blocker, 'x');
      const warnings: string[] = [];
      const opts = { saltFile: join(blocker, 'sub', 'salt'), logger: (l: string) => warnings.push(l) };
      const first = resolveSessionSalt(opts, {});
      const second = resolveSessionSalt(opts, {});
      expect(first.length).toBe(32);
      expect(second.equals(first)).toBe(true); // one salt per process, so signers agree
      expect(warnings.join('\n')).toContain('could not be persisted');
    } finally {
      rmSync(dir, { recursive: true, force: true });
    }
  });
});

describe('limiterDeploymentWarning (audit finding 2)', () => {
  it('warns at startup when no Redis is configured: per-process, single replica only', () => {
    const warning = limiterDeploymentWarning({});
    expect(warning).toContain('FailedLoginLimiter is per-process');
    expect(warning).toContain('do not run multiple replicas');
  });

  it('says so honestly when SF_REDIS_URL is set but the limiter is still in-process', () => {
    const warning = limiterDeploymentWarning({ SF_REDIS_URL: 'redis://127.0.0.1:6379' });
    expect(warning).toContain('SF_REDIS_URL');
    expect(warning).toContain('per-process');
  });
});

/** A minimal in-memory Redis double: just the two scripts and DEL, with a hand-driven clock. */
class FakeRedis implements LimiterRedisClient {
  readonly store = new Map<string, { count: number; expiresAt: number | null }>();
  now = 0;

  async eval(script: string, _numKeys: number, ...args: Array<string | number>): Promise<unknown> {
    const key = String(args[0]);
    const live = () => {
      const e = this.store.get(key);
      if (e && e.expiresAt !== null && e.expiresAt <= this.now) this.store.delete(key);
      return this.store.get(key);
    };
    if (script === REDIS_FAIL_SCRIPT) {
      const windowMs = Number(args[1]);
      const e = live();
      if (!e) {
        this.store.set(key, { count: 1, expiresAt: this.now + windowMs });
        return 1;
      }
      e.count += 1;
      return e.count;
    }
    if (script === REDIS_STATE_SCRIPT) {
      const e = live();
      if (!e) return [0, -2];
      return [e.count, e.expiresAt === null ? -1 : e.expiresAt - this.now];
    }
    throw new Error('unexpected script');
  }

  async del(key: string): Promise<unknown> {
    this.store.delete(key);
    return 1;
  }
}

describe('RedisFailedLoginLimiter (SF_REDIS_URL option)', () => {
  it('blocks after maxFailures inside the window and frees the client when it passes', async () => {
    const redis = new FakeRedis();
    const limiter = new RedisFailedLoginLimiter(redis, 3, 1_000);
    await limiter.fail('cf:1.2.3.4');
    await limiter.fail('cf:1.2.3.4');
    expect(await limiter.blockedFor('cf:1.2.3.4')).toBe(0); // under the threshold
    await limiter.fail('cf:1.2.3.4');
    const wait = await limiter.blockedFor('cf:1.2.3.4');
    expect(wait).toBeGreaterThan(0);
    expect(wait).toBeLessThanOrEqual(1_000);
    redis.now += 1_001; // window over
    expect(await limiter.blockedFor('cf:1.2.3.4')).toBe(0);
    await limiter.fail('cf:1.2.3.4'); // a fresh window starts at 1, not at the old count
    expect(await limiter.blockedFor('cf:1.2.3.4')).toBe(0);
  });

  it('shares the counters between replicas (two limiters, one Redis)', async () => {
    const redis = new FakeRedis();
    const replicaA = new RedisFailedLoginLimiter(redis, 2, 60_000);
    const replicaB = new RedisFailedLoginLimiter(redis, 2, 60_000);
    await replicaA.fail('cf:1.2.3.4');
    await replicaB.fail('cf:1.2.3.4'); // the other replica's failure counts too
    expect(await replicaA.blockedFor('cf:1.2.3.4')).toBeGreaterThan(0);
    expect(await replicaB.blockedFor('cf:1.2.3.4')).toBeGreaterThan(0);
    // A different key prefix is a different counter (no cross-talk between uses).
    const other = new RedisFailedLoginLimiter(redis, 2, 60_000, 'other:');
    expect(await other.blockedFor('cf:1.2.3.4')).toBe(0);
  });

  it('clears the counter on success and fails closed on a key that lost its expiry', async () => {
    const redis = new FakeRedis();
    const limiter = new RedisFailedLoginLimiter(redis, 2, 60_000);
    await limiter.fail('k');
    await limiter.fail('k');
    expect(await limiter.blockedFor('k')).toBeGreaterThan(0);
    await limiter.succeed('k');
    expect(await limiter.blockedFor('k')).toBe(0);
    // A crash between INCR and PEXPIRE leaves a key with no expiry: block a full window, never forget.
    redis.store.set('sf:telemetry:fail:k', { count: 5, expiresAt: null });
    expect(await limiter.blockedFor('k')).toBe(60_000);
  });

  it('names keys with the prefix so operators can find them', async () => {
    const redis = new FakeRedis();
    await new RedisFailedLoginLimiter(redis).fail('cf:9.9.9.9');
    expect([...redis.store.keys()]).toEqual(['sf:telemetry:fail:cf:9.9.9.9']);
  });
});

describe('openSharedFailedLoginLimiter', () => {
  it('answers null without SF_REDIS_URL (and imports nothing)', async () => {
    expect(await openSharedFailedLoginLimiter({})).toBeNull();
    expect(await openSharedFailedLoginLimiter({ SF_REDIS_URL: '   ' })).toBeNull();
  });

  it('builds a working shared limiter from SF_REDIS_URL through the injected connector', async () => {
    const redis = new FakeRedis();
    let seenUrl = '';
    const limiter = await openSharedFailedLoginLimiter({ SF_REDIS_URL: 'redis://example:6379' }, (url) => {
      seenUrl = url;
      return redis;
    });
    expect(seenUrl).toBe('redis://example:6379');
    expect(limiter).toBeInstanceOf(RedisFailedLoginLimiter);
    for (let i = 0; i < 10; i++) await limiter!.fail('cf:1.2.3.4');
    expect(await limiter!.blockedFor('cf:1.2.3.4')).toBeGreaterThan(0);
  });
});

describe('the in-memory limiter is unchanged in behaviour', () => {
  it('still counts per client inside the window', () => {
    const l = new FailedLoginLimiter(3, 1_000, 2);
    l.fail('a', 0);
    l.fail('a', 10);
    expect(l.blockedFor('a', 20)).toBe(0);
    l.fail('a', 30);
    expect(l.blockedFor('a', 40)).toBe(960);
    expect(l.blockedFor('a', 1_000)).toBe(0);
  });
});

describe('telemetry password floor (audit finding 1d)', () => {
  // loadConfig reads secrets from the real process.env (Docker-secrets helper), so pin it here.
  const KEY = 'SAFEFRAME_TELEMETRY_PASSWORD';
  const FILE_KEY = 'SAFEFRAME_TELEMETRY_PASSWORD_FILE';
  const saved = { value: process.env[KEY], file: process.env[FILE_KEY] };

  afterEach(() => {
    if (saved.value === undefined) delete process.env[KEY];
    else process.env[KEY] = saved.value;
    if (saved.file === undefined) delete process.env[FILE_KEY];
    else process.env[FILE_KEY] = saved.file;
  });

  it('refuses a telemetry password shorter than 12 characters', () => {
    delete process.env[FILE_KEY];
    process.env[KEY] = 'short';
    expect(() => loadConfig({} as NodeJS.ProcessEnv)).toThrow();
    process.env[KEY] = 'abcdefghijk'; // 11
    expect(() => loadConfig({} as NodeJS.ProcessEnv)).toThrow();
  });

  it('accepts 12 characters and stays optional', () => {
    delete process.env[FILE_KEY];
    process.env[KEY] = 'abcdefghijkl'; // 12
    expect(loadConfig({} as NodeJS.ProcessEnv).telemetryPassword).toBe('abcdefghijkl');
    delete process.env[KEY];
    expect(loadConfig({} as NodeJS.ProcessEnv).telemetryPassword).toBeUndefined();
  });
});

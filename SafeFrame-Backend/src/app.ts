import { randomBytes, randomInt, randomUUID, timingSafeEqual } from 'node:crypto';
import { mkdir, statfs, unlink, writeFile } from 'node:fs/promises';
import { join } from 'node:path';
import Fastify, { type FastifyInstance, type FastifyReply, type FastifyRequest } from 'fastify';
import rateLimit from '@fastify/rate-limit';
import { Counter, Histogram, Registry, collectDefaultMetrics } from 'prom-client';
import { z } from 'zod';
import { b64u, canonicalRequest, deviceIdFor, sha256, verifyRequest } from './crypto.js';
import type { GoogleVerifier } from './google.js';
import { pushPayloadFor, type PushSender } from './push.js';
import type { ReleaseSource } from './releases.js';
import type { RemoteConfigSource } from './remoteConfig.js';
import { detectionBatchSchema, summaryCsv, summaryJson, summaryText, type DetectionLog } from './telemetry.js';
import type { DeviceRow, Role, Store } from './store/types.js';

export const VERSION = '1.8.0';

export const LIMITS = {
  clockSkewMs: 5 * 60_000,
  nonceTtlMs: 10 * 60_000,
  pairingTtlMs: 10 * 60_000,
  pairingMaxAttempts: 5,
  messageTtlMs: 7 * 24 * 3600_000,
  bodyBytes: 64 * 1024,
  envelopeBytes: 16 * 1024,
  fetchLimit: 200,
  /** 1.7.0: an envelope stamped further ahead than this is refused (a phone's clock gone wild). */
  envelopeFutureMs: 24 * 3600_000,
  /** 1.7.0: per device per minute on the pairing endpoints (code guessing is also capped per session). */
  pairingPerMinute: 20,
  /** 1.8.0: the detection upload has its own budget, so one broken phone cannot starve the rest. */
  detectionsPerMinute: 12,
  /** 1.8.0: below this much free space in the releases directory a publish would fail. */
  minFreeBytes: 64 * 1024 * 1024,
};

/** 1.7.0: a weak ETag of a JSON body, so phones polling an unchanged answer get a 304. */
export function etagOf(body: string): string {
  return `W/"${sha256(body).toString('base64url').slice(0, 22)}"`;
}

/**
 * 1.8.0: the ETag of a file-backed answer, from the file's mtime and size. Hashing the body would
 * cost the same as sending it; a phone polls `/latest` every 30 minutes for an answer that changes
 * a few times a year. `variant` separates answers that share a file (the canary and the stable
 * release come from one `latest.json`), so a phone switched between them is never told "unchanged".
 */
export function etagOfVersion(version: string, variant?: string | number): string {
  return etagOf(variant === undefined ? version : `${version}|${variant}`);
}

/**
 * If-None-Match against one tag: a comma-separated list or `*` (RFC 9110). The comparison is the
 * weak one (`W/"x"` matches `"x"`), because these tags are weak by design: an unchanged answer only
 * has to be equivalent, not byte-identical.
 */
export function matchesEtag(header: unknown, tag: string): boolean {
  if (typeof header !== 'string') return false;
  const bare = (t: string) => t.trim().replace(/^W\//, '');
  const want = bare(tag);
  return header.split(',').some((part) => part.trim() === '*' || bare(part) === want);
}

/**
 * Sends [body] as JSON with an ETag, or a bodiless 304 when the client already has it. A 304 keeps
 * the same `etag` and `cache-control`, so the next poll revalidates the same way.
 */
function sendCached(req: FastifyRequest, reply: FastifyReply, body: unknown, cacheControl: string, tag: string) {
  reply.header('etag', tag).header('cache-control', cacheControl);
  if (matchesEtag(req.headers['if-none-match'], tag)) return reply.code(304).send();
  return reply.type('application/json; charset=utf-8').send(JSON.stringify(body));
}

/** An incoming x-request-id is kept when it is short and plain, otherwise a new one is made. */
export function requestIdFrom(header: unknown): string {
  return typeof header === 'string' && /^[A-Za-z0-9._-]{8,64}$/.test(header) ? header : randomUUID();
}

export interface AppDeps {
  store: Store;
  push: PushSender;
  now?: () => number;
  logger?: boolean;
  trustProxy?: boolean;
  /** Per-device/IP requests per minute. */
  rateLimitPerMinute?: number;
  /** 1.8.0: `POST /debug/detections` per device per minute (its own budget, 12 when unset). */
  detectionsRatePerMinute?: number;
  /** Verifies Google ID tokens; absent = sign-in is off (`/accounts/*` answer 404). */
  google?: GoogleVerifier;
  /** Android self-update files; absent = `/app/android/*` answer 404 (no_release). */
  releases?: ReleaseSource;
  /** Detector tuning (`config.json`); absent = `/app/android/config` answers 404 (no_config). */
  remoteConfig?: RemoteConfigSource;
  /** Detection log for threshold tuning; absent = `/debug/detections*` answer 404. */
  detections?: DetectionLog;
}

declare module 'fastify' {
  interface FastifyRequest {
    rawBody?: Buffer;
    device?: DeviceRow;
  }
  interface FastifyInstance {
    /** 1.7.0: counts what the TTL purge removed (safeframe_purged_total). */
    recordPurge(result: Record<string, number>): void;
  }
}

const b64uKey = z.string().regex(/^[A-Za-z0-9_-]{43}$/, '32-byte base64url key');
const b64uBlob = z.string().regex(/^[A-Za-z0-9_-]+$/).max(4096);

const envelopeSchema = z
  .object({
    v: z.literal(1),
    id: z.string().uuid(),
    familyId: z.string().min(1).max(64),
    sender: z.string().length(22),
    ts: z.number().int().nonnegative(),
    nonce: z.string().regex(/^[A-Za-z0-9_-]{16}$/, '12-byte nonce'),
    ct: z.string().regex(/^[A-Za-z0-9_-]+$/),
  })
  .strict();

class HttpError extends Error {
  constructor(
    readonly status: number,
    readonly code: string,
    /** Extra fields for the error body (e.g. serverTime on a stale signature). */
    readonly extra?: Record<string, unknown>,
  ) {
    super(code);
  }
}

function parse<T>(schema: z.ZodType<T>, value: unknown): T {
  const r = schema.safeParse(value);
  if (!r.success) throw new HttpError(400, 'invalid_request');
  return r.data;
}

const codeHash = (sid: string, code: string) => sha256(`${sid}:${code}`).toString('hex');

export async function buildApp(deps: AppDeps): Promise<FastifyInstance> {
  const { store, push } = deps;
  const now = deps.now ?? Date.now;

  const startedAt = now();
  const app = Fastify({
    bodyLimit: LIMITS.bodyBytes,
    trustProxy: deps.trustProxy ?? true,
    // 1.7.0: one id per request, echoed back, so a phone's error can be found in the log.
    genReqId: (req) => requestIdFrom(req.headers['x-request-id']),
    // Structured logs without bodies, headers or push tokens.
    logger: deps.logger
      ? {
          serializers: {
            req: (req) => ({ method: req.method, route: req.routeOptions?.url }),
            res: (res) => ({ statusCode: res.statusCode }),
          },
        }
      : false,
  });

  // --- metrics ---
  const registry = new Registry();
  collectDefaultMetrics({ register: registry });
  const requests = new Counter({
    name: 'safeframe_http_requests_total',
    help: 'HTTP requests by route and status',
    labelNames: ['route', 'status'],
    registers: [registry],
  });
  const pushes = new Counter({
    name: 'safeframe_push_total',
    help: 'Push attempts by platform and result',
    labelNames: ['platform', 'result'],
    registers: [registry],
  });
  const relayed = new Counter({ name: 'safeframe_messages_total', help: 'Envelopes accepted', registers: [registry] });
  const durations = new Histogram({
    name: 'safeframe_http_request_duration_seconds',
    help: 'HTTP request duration by route',
    labelNames: ['route'],
    buckets: [0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1, 2.5],
    registers: [registry],
  });
  const pairings = new Counter({
    name: 'safeframe_pairing_total',
    help: 'Pairing steps by result',
    labelNames: ['step', 'result'],
    registers: [registry],
  });
  const purged = new Counter({
    name: 'safeframe_purged_total',
    help: 'Rows removed by the TTL purge, by kind',
    labelNames: ['kind'],
    registers: [registry],
  });
  // Exposed for server.ts, which runs the purge loop.
  app.decorate('recordPurge', (r: Record<string, number>) => {
    for (const [kind, n] of Object.entries(r)) if (n > 0) purged.inc({ kind }, n);
  });
  app.addHook('onResponse', async (req, reply) => {
    const route = req.routeOptions?.url ?? 'unknown';
    requests.inc({ route, status: reply.statusCode });
    durations.observe({ route }, reply.elapsedTime / 1000);
  });

  // 1.7.0: the API is never framed, sniffed or cached by a proxy unless a route says otherwise.
  app.addHook('onSend', async (req, reply, payload) => {
    reply.header('x-request-id', req.id);
    reply.header('x-content-type-options', 'nosniff');
    reply.header('referrer-policy', 'no-referrer');
    reply.header('x-frame-options', 'DENY');
    if (!reply.hasHeader('cache-control')) reply.header('cache-control', 'no-store');
    return payload;
  });

  app.setNotFoundHandler((req, reply) => reply.code(404).send({ error: 'not_found' }));

  // Keep the raw bytes: the signature covers the body hash.
  app.addContentTypeParser('application/json', { parseAs: 'buffer' }, (req, body: Buffer, done) => {
    req.rawBody = body;
    if (body.length === 0) return done(null, {});
    try {
      done(null, JSON.parse(body.toString('utf8')));
    } catch {
      done(new HttpError(400, 'invalid_json'), undefined);
    }
  });

  await app.register(rateLimit, {
    max: deps.rateLimitPerMinute ?? 120,
    timeWindow: '1 minute',
    keyGenerator: (req) => {
      const device = req.headers['x-sf-device'];
      return typeof device === 'string' && device.length === 22 ? `d:${device}` : `ip:${req.ip}`;
    },
  });

  app.setErrorHandler((err: Error & { statusCode?: number; code?: string }, req, reply) => {
    if (err instanceof HttpError) {
      // The error code only (e.g. self_pairing): enough to diagnose a client, no request data.
      req.log.info({ error: err.code }, 'request rejected');
      return reply.status(err.status).send({ error: err.code, ...err.extra });
    }
    const status = err.statusCode ?? 500;
    if (status >= 500) app.log.error({ err: err.message }, 'unhandled');
    return reply.status(status).send({ error: status === 429 ? 'rate_limited' : status === 413 ? 'too_large' : 'error' });
  });

  // --- Android self-update (public: the APK is no secret, and phones that are not paired yet update too) ---
  // A signed request from a device on the canary list (or in the rollout percentage) gets the canary
  // version; every other device, and every unsigned request, gets the stable one.
  app.get('/app/android/latest', async (req, reply) => {
    let deviceId: string | null = null;
    if (typeof req.headers['x-sf-device'] === 'string') {
      try {
        deviceId = (await auth(req)).id;
      } catch (e) {
        // A phone whose clock is off re-signs with the server time (RelayApi); anything else
        // (unknown device, bad signature) is simply treated as unsigned.
        if (e instanceof HttpError && e.code === 'stale') throw e;
      }
    }
    const [release, version] = await Promise.all([deps.releases?.releaseFor(deviceId), deps.releases?.version()]);
    if (!release) throw new HttpError(404, 'no_release');
    return sendCached(
      req,
      reply,
      {
        versionCode: release.versionCode,
        versionName: release.versionName,
        sha256: release.sha256,
        size: release.size,
        notes: release.notes ?? '',
        path: `/app/android/apk/${release.versionCode}`,
      },
      // `private`: the answer differs per phone (canary, rollout), so a shared cache must not hand
      // one family's version to another. `no-cache`: revalidate on every poll, the ETag is cheap.
      'private, no-cache',
      // The chosen versionCode is part of the tag: a phone moved from stable to canary (or back)
      // must get the new answer even though latest.json itself did not change.
      etagOfVersion(version ?? 'none', release.versionCode),
    );
  });

  app.get<{ Params: { versionCode: string } }>(
    '/app/android/apk/:versionCode',
    { config: { rateLimit: { max: 10, timeWindow: '1 minute' } } },
    async (req, reply) => {
      const code = /^\d{1,9}$/.test(req.params.versionCode) ? Number(req.params.versionCode) : -1;
      const release = code > 0 ? await deps.releases?.byVersionCode(code) : null;
      if (!release) throw new HttpError(404, 'no_release');
      return reply
        .header('content-type', 'application/vnd.android.package-archive')
        .header('content-length', release.size)
        .header('content-disposition', `attachment; filename="${release.file}"`)
        // One URL per version: the bytes behind it never change.
        .header('cache-control', 'public, max-age=31536000, immutable')
        .send(deps.releases!.open(release));
    },
  );

  // Detector tuning without a new APK; the app clamps every value again.
  app.get('/app/android/config', async (req, reply) => {
    const [config, version] = await Promise.all([deps.remoteConfig?.get(), deps.remoteConfig?.version()]);
    if (!config) throw new HttpError(404, 'no_config');
    // The operator's note stays on the server (deleted from a copy, so the cached config is whole).
    const forPhones = { ...config };
    delete forPhones._comment;
    return sendCached(req, reply, forPhones, 'no-cache', etagOfVersion(version ?? 'none'));
  });

  // --- signed-request auth ---
  async function checkSignature(req: FastifyRequest, ed25519Public: string): Promise<string> {
    const h = req.headers;
    const deviceId = h['x-sf-device'];
    const ts = h['x-sf-timestamp'];
    const nonce = h['x-sf-nonce'];
    const sig = h['x-sf-signature'];
    if (typeof deviceId !== 'string' || typeof ts !== 'string' || typeof nonce !== 'string' || typeof sig !== 'string') {
      throw new HttpError(401, 'unsigned');
    }
    const tsNum = Number(ts);
    // A phone whose clock is off gets the server time back and re-signs with that offset, so a
    // wrong (or deliberately changed) clock cannot cut the family's sync.
    if (!/^\d{1,16}$/.test(ts) || Math.abs(now() - tsNum) > LIMITS.clockSkewMs) {
      throw new HttpError(401, 'stale', { serverTime: now() });
    }
    if (!/^[A-Za-z0-9_-]{22}$/.test(nonce)) throw new HttpError(401, 'bad_nonce');
    const canonical = canonicalRequest(req.method, req.url, ts, nonce, req.rawBody ?? Buffer.alloc(0));
    if (!verifyRequest(b64u.decode(ed25519Public), canonical, sig)) throw new HttpError(401, 'bad_signature');
    // Only after the signature checks out, so strangers cannot burn a device's nonces.
    if (!(await store.useNonce(deviceId, nonce, now() + LIMITS.nonceTtlMs))) throw new HttpError(401, 'replay');
    return deviceId;
  }

  async function auth(req: FastifyRequest): Promise<DeviceRow> {
    const id = req.headers['x-sf-device'];
    const device = typeof id === 'string' ? await store.getDevice(id) : null;
    if (!device) throw new HttpError(401, 'unknown_device');
    await checkSignature(req, device.ed25519Public);
    return device;
  }

  async function requireMember(familyId: string, deviceId: string) {
    const members = await store.members(familyId);
    const me = members.find((m) => m.deviceId === deviceId);
    if (!me) throw new HttpError(403, 'not_member');
    return { me, members };
  }

  // --- public ---
  app.get('/health', async () => ({ ok: true, version: VERSION, uptimeSeconds: Math.floor((now() - startedAt) / 1000) }));
  // 1.7.0: ready = the database answers too (for Docker / Uptime Kuma); /health stays a pure liveness check.
  app.get('/ready', async (req, reply) => {
    try {
      await store.ping();
      return { ok: true };
    } catch {
      return reply.code(503).send({ ok: false, error: 'store_unavailable' });
    }
  });
  /**
   * 1.8.0 (idea 135): the checks a deploy or a bad night actually needs, without changing `/health`
   * (the app, Docker's HEALTHCHECK and deploy-relay.sh parse its version string, so that route must
   * keep its exact shape). 200 only when every check passes; 503 with the failing ones listed.
   * Answers only on the host, like /metrics: the free space and the file paths are not for the
   * internet.
   */
  app.get('/health/deep', { config: { rateLimit: false } }, async (req, reply) => {
    if (req.headers['cf-connecting-ip']) return reply.code(404).send({ error: 'not_found' });
    const checks = {
      store: false,
      releases: false,
      detections: false,
    };
    const detail: Record<string, string | number> = {};

    try {
      await store.ping();
      checks.store = true;
    } catch {
      detail.store = 'unreachable';
    }

    // The releases directory is read-only for the relay, so a probe write is not possible; the
    // check is that the path is a directory with room for the next APK.
    if (deps.releases?.dir) {
      try {
        const fs = await statfs(deps.releases.dir);
        const freeBytes = fs.bavail * fs.bsize;
        detail.releasesFreeBytes = freeBytes;
        checks.releases = freeBytes >= LIMITS.minFreeBytes;
        if (!checks.releases) detail.releases = 'low_disk_space';
      } catch {
        detail.releases = 'unreadable';
      }
    } else {
      // Off is not a fault: without a releases directory the relay simply has no self-update.
      checks.releases = true;
      detail.releases = 'off';
    }

    // The detection log is writable only if a file can be created and removed there; `access(W_OK)`
    // lies on some overlay filesystems (read-only mount reported as writable).
    if (deps.detections?.dir) {
      const probe = join(deps.detections.dir, `.probe-${randomUUID()}`);
      try {
        await mkdir(deps.detections.dir, { recursive: true });
        await writeFile(probe, '');
        await unlink(probe);
        checks.detections = true;
      } catch {
        detail.detections = 'not_writable';
        await unlink(probe).catch(() => undefined);
      }
    } else {
      checks.detections = true;
      detail.detections = 'off';
    }

    const ok = checks.store && checks.releases && checks.detections;
    return reply.code(ok ? 200 : 503).send({ ok, version: VERSION, checks, ...detail });
  });
  // Scraped on the host only: anything that came through Cloudflare carries cf-connecting-ip.
  app.get('/metrics', { config: { rateLimit: false } }, async (req, reply) => {
    if (req.headers['cf-connecting-ip']) return reply.code(404).send({ error: 'not_found' });
    return reply.type(registry.contentType).send(await registry.metrics());
  });

  // --- detection log (threshold tuning; numbers only, never pixels) ---
  // 1.8.0 (idea 139): its own budget. A phone with a stuck upload loop used to eat the shared
  // per-device minute and then lose its pairing and mailbox calls too; now it only loses the log.
  app.post(
    '/debug/detections',
    {
      bodyLimit: 512 * 1024,
      config: {
        rateLimit: {
          max: deps.detectionsRatePerMinute ?? LIMITS.detectionsPerMinute,
          timeWindow: '1 minute',
          // Keyed like the global limiter but in its own bucket (groupId), so the two counters
          // cannot consume each other.
          groupId: 'detections',
          keyGenerator: (req: FastifyRequest) => {
            const device = req.headers['x-sf-device'];
            return typeof device === 'string' && device.length === 22 ? `d:${device}` : `ip:${req.ip}`;
          },
        },
      },
    },
    async (req, reply) => {
      if (!deps.detections) throw new HttpError(404, 'detections_disabled');
      const device = await auth(req);
      const batch = parse(detectionBatchSchema, req.body);
      await deps.detections.append(device.id, batch, now());
      return reply.status(204).send();
    },
  );

  // Read on the server only (like /metrics): nothing that came through Cloudflare.
  app.get<{ Querystring: { days?: string; app?: string; format?: string } }>(
    '/debug/detections/summary',
    async (req, reply) => {
      if (!deps.detections || req.headers['cf-connecting-ip']) return reply.code(404).send({ error: 'not_found' });
      const q = parse(
        z.object({
          days: z.coerce.number().int().min(1).max(30).default(7),
          app: z.string().max(128).optional(),
          // 1.8.0: `json` is the compact documented shape the app reads. A request without
          // `format` keeps the 1.7.0 dump (histograms, per-phone rows), so an existing script
          // sees exactly what it saw before; that dump is also spelled `full` now.
          format: z.enum(['json', 'text', 'csv', 'full']).default('full'),
        }),
        req.query,
      );
      const summary = await deps.detections.summary(q.days, q.app, now());
      if (q.format === 'text') return reply.type('text/plain; charset=utf-8').send(summaryText(summary));
      if (q.format === 'csv') return reply.type('text/csv; charset=utf-8').send(summaryCsv(summary));
      // 1.8.0: `json` is the compact, documented shape for the app (summaryJson); the old full dump
      // (histograms, per-phone rows) stays available as `format=full` for the tuning workflow.
      if (q.format === 'full') return summary;
      return summaryJson(summary, q.app);
    },
  );

  // --- devices ---
  app.post('/devices', async (req, reply) => {
    const body = parse(
      z.object({
        ed25519Public: b64uKey,
        x25519Public: b64uKey,
        platform: z.enum(['ios', 'android']),
        pushToken: z.string().max(512).optional(),
      }),
      req.body,
    );
    const id = deviceIdFor(b64u.decode(body.ed25519Public));
    if (req.headers['x-sf-device'] !== id) throw new HttpError(400, 'device_id_mismatch');
    await checkSignature(req, body.ed25519Public); // proof of possession
    const existing = await store.getDevice(id);
    if (existing) {
      if (existing.x25519Public !== body.x25519Public) throw new HttpError(409, 'key_mismatch');
      if (body.pushToken !== undefined) await store.setPushToken(id, body.pushToken);
      return reply.status(200).send({ deviceId: id });
    }
    await store.insertDevice({
      id,
      ed25519Public: body.ed25519Public,
      x25519Public: body.x25519Public,
      platform: body.platform,
      pushToken: body.pushToken ?? null,
      createdAt: now(),
    });
    return reply.status(201).send({ deviceId: id });
  });

  app.put<{ Params: { id: string } }>('/devices/:id/push-token', async (req, reply) => {
    const device = await auth(req);
    if (device.id !== req.params.id) throw new HttpError(403, 'forbidden');
    const body = parse(z.object({ pushToken: z.string().max(512).nullable() }), req.body);
    await store.setPushToken(device.id, body.pushToken);
    return reply.status(204).send();
  });

  // GDPR erasure: the device row, push token, nonces, memberships, empty families.
  app.delete<{ Params: { id: string } }>('/devices/:id', async (req, reply) => {
    const device = await auth(req);
    if (device.id !== req.params.id) throw new HttpError(403, 'forbidden');
    await store.deleteDevice(device.id);
    return reply.status(204).send();
  });

  // --- pairing ---
  const pairingLimit = { config: { rateLimit: { max: LIMITS.pairingPerMinute, timeWindow: '1 minute' } } };
  app.post('/pairing', pairingLimit, async (req, reply) => {
    const child = await auth(req);
    pairings.inc({ step: 'create', result: 'ok' });
    const sid = b64u.encode(randomBytes(16));
    const code = String(randomInt(0, 1_000_000)).padStart(6, '0');
    const expiresAt = now() + LIMITS.pairingTtlMs;
    const childFamilyId = await store.familyOf(child.id);
    await store.insertPairing({
      sid,
      codeHash: codeHash(sid, code),
      childDeviceId: child.id,
      childFamilyId,
      parentDeviceId: null,
      familyId: null,
      wrappedKeyFromParent: null,
      wrappedKeyFromChild: null,
      attempts: 0,
      status: 'open',
      expiresAt,
    });
    return reply.status(201).send({ sid, code, expiresAt, childFamilyId });
  });

  async function livePairing(sid: string) {
    const p = await store.getPairing(sid);
    if (!p || p.expiresAt <= now()) throw new HttpError(404, 'pairing_not_found');
    return p;
  }

  app.post<{ Params: { sid: string } }>('/pairing/:sid/claim', pairingLimit, async (req, reply) => {
    const parent = await auth(req);
    const body = parse(z.object({ code: z.string().regex(/^\d{6}$/), wrappedFamilyKey: b64uBlob.optional() }), req.body);
    const p = await livePairing(req.params.sid);
    if (p.status !== 'open') throw new HttpError(409, 'already_claimed');
    if (p.childDeviceId === parent.id) throw new HttpError(400, 'self_pairing');

    const expected = Buffer.from(p.codeHash, 'hex');
    const given = Buffer.from(codeHash(p.sid, body.code), 'hex');
    if (!timingSafeEqual(expected, given)) {
      pairings.inc({ step: 'claim', result: 'wrong_code' });
      const attempts = p.attempts + 1;
      if (attempts >= LIMITS.pairingMaxAttempts) await store.deletePairing(p.sid);
      else await store.updatePairing(p.sid, { attempts });
      throw new HttpError(403, 'wrong_code');
    }

    const parentFamily = await store.familyOf(parent.id);
    if (parentFamily) {
      const role = (await store.members(parentFamily)).find((m) => m.deviceId === parent.id)?.role;
      if (role !== 'PARENT') throw new HttpError(403, 'not_parent');
    }
    let familyId: string;
    if (parentFamily && p.childFamilyId && parentFamily !== p.childFamilyId) throw new HttpError(409, 'different_families');
    if (parentFamily) {
      if (!body.wrappedFamilyKey) throw new HttpError(400, 'wrapped_key_required');
      familyId = parentFamily;
    } else if (p.childFamilyId) {
      if (body.wrappedFamilyKey) throw new HttpError(400, 'child_supplies_key');
      familyId = p.childFamilyId;
    } else {
      if (!body.wrappedFamilyKey) throw new HttpError(400, 'wrapped_key_required');
      familyId = `f_${b64u.encode(randomBytes(12))}`;
      await store.createFamily(familyId, now());
      await store.addMember({ familyId, deviceId: parent.id, role: 'PARENT', ackCursor: 0, joinedAt: now() });
    }
    await store.updatePairing(p.sid, {
      status: 'claimed',
      parentDeviceId: parent.id,
      familyId,
      wrappedKeyFromParent: body.wrappedFamilyKey ?? null,
    });
    const child = await store.getDevice(p.childDeviceId);
    pairings.inc({ step: 'claim', result: 'ok' });
    return reply.send({
      familyId,
      childSuppliesKey: !body.wrappedFamilyKey,
      child: { deviceId: p.childDeviceId, x25519Public: child?.x25519Public, ed25519Public: child?.ed25519Public },
    });
  });

  app.get<{ Params: { sid: string } }>('/pairing/:sid', async (req) => {
    const device = await auth(req);
    const p = await livePairing(req.params.sid);
    if (device.id !== p.childDeviceId && device.id !== p.parentDeviceId) throw new HttpError(404, 'pairing_not_found');
    const parent = p.parentDeviceId ? await store.getDevice(p.parentDeviceId) : null;
    return {
      status: p.status,
      familyId: p.familyId,
      parent: parent
        ? { deviceId: parent.id, x25519Public: parent.x25519Public, ed25519Public: parent.ed25519Public }
        : null,
      wrappedKeyFromParent: p.wrappedKeyFromParent,
      wrappedKeyFromChild: p.wrappedKeyFromChild,
      expiresAt: p.expiresAt,
    };
  });

  // Called on the child's phone after the emoji match and the parent PIN.
  app.post<{ Params: { sid: string } }>('/pairing/:sid/confirm', async (req, reply) => {
    const child = await auth(req);
    const body = parse(z.object({ wrappedFamilyKey: b64uBlob.optional() }), req.body ?? {});
    const p = await livePairing(req.params.sid);
    if (p.childDeviceId !== child.id) throw new HttpError(404, 'pairing_not_found');
    if (p.status !== 'claimed' || !p.familyId || !p.parentDeviceId) throw new HttpError(409, 'not_claimed');
    const childSupplies = p.wrappedKeyFromParent == null;
    if (childSupplies && !body.wrappedFamilyKey) throw new HttpError(400, 'wrapped_key_required');
    const t = now();
    await store.addMember({ familyId: p.familyId, deviceId: child.id, role: 'CHILD', ackCursor: 0, joinedAt: t });
    await store.addMember({ familyId: p.familyId, deviceId: p.parentDeviceId, role: 'PARENT', ackCursor: 0, joinedAt: t });
    // Single use: once confirmed it can never be claimed or confirmed again; the row only
    // lingers (until its 10-minute TTL) so the parent can fetch a child-supplied key.
    await store.updatePairing(p.sid, { status: 'confirmed', wrappedKeyFromChild: body.wrappedFamilyKey ?? null });
    pairings.inc({ step: 'confirm', result: 'ok' });
    return reply.send({ familyId: p.familyId });
  });

  // --- families ---
  app.get<{ Params: { id: string } }>('/families/:id', async (req) => {
    const device = await auth(req);
    const { members } = await requireMember(req.params.id, device.id);
    const rows = await Promise.all(
      members.map(async (m) => {
        const d = await store.getDevice(m.deviceId);
        return { deviceId: m.deviceId, role: m.role, x25519Public: d?.x25519Public, ed25519Public: d?.ed25519Public };
      }),
    );
    return { familyId: req.params.id, members: rows };
  });

  app.delete<{ Params: { id: string; deviceId: string } }>('/families/:id/members/:deviceId', async (req, reply) => {
    const device = await auth(req);
    const { me, members } = await requireMember(req.params.id, device.id);
    const target = members.find((m) => m.deviceId === req.params.deviceId);
    if (!target) throw new HttpError(404, 'not_member');
    if (target.deviceId !== me.deviceId && me.role !== ('PARENT' satisfies Role)) throw new HttpError(403, 'forbidden');
    await store.removeMember(req.params.id, target.deviceId);
    return reply.status(204).send();
  });

  app.post<{ Params: { id: string } }>('/families/:id/messages', async (req, reply) => {
    const device = await auth(req);
    const { members } = await requireMember(req.params.id, device.id);
    const env = parse(envelopeSchema, req.body);
    if (env.familyId !== req.params.id || env.sender !== device.id) throw new HttpError(400, 'envelope_mismatch');
    // 1.7.0: a timestamp a day ahead is a broken clock; it would also outlive the 7-day mailbox logic.
    if (env.ts > now() + LIMITS.envelopeFutureMs) throw new HttpError(400, 'envelope_from_future');
    const envelopeJson = JSON.stringify(env);
    if (envelopeJson.length > LIMITS.envelopeBytes) throw new HttpError(413, 'too_large');

    const cursor = await store.insertMessage({
      id: env.id,
      familyId: env.familyId,
      sender: device.id,
      envelope: envelopeJson,
      expiresAt: now() + LIMITS.messageTtlMs,
    });
    if (cursor == null) return reply.status(200).send({ duplicate: true });
    relayed.inc();

    // Push after answering: a slow or failing FCM call must not hold up the sender's sync round.
    const payload = pushPayloadFor(env.familyId, cursor, envelopeJson);
    const recipients = members.filter((m) => m.deviceId !== device.id);
    void Promise.all(
      recipients.map(async (m) => {
        const target = await store.getDevice(m.deviceId);
        if (!target) return;
        const result = await push.send(target, payload);
        pushes.inc({ platform: target.platform, result });
        if (result === 'invalid_token') await store.setPushToken(target.id, null);
      }),
    ).catch((e: Error) => app.log.error({ err: e.message }, 'push failed'));
    return reply.status(201).send({ cursor });
  });

  app.get<{ Params: { id: string }; Querystring: { since?: string; limit?: string } }>(
    '/families/:id/messages',
    async (req) => {
      const device = await auth(req);
      await requireMember(req.params.id, device.id);
      const q = parse(
        z.object({
          since: z.coerce.number().int().nonnegative().default(0),
          limit: z.coerce.number().int().min(1).max(LIMITS.fetchLimit).default(100),
        }),
        req.query,
      );
      const rows = await store.messagesSince(req.params.id, device.id, q.since, q.limit);
      return {
        messages: rows.map((r) => ({ cursor: r.cursor, envelope: JSON.parse(r.envelope) })),
        next: rows.at(-1)?.cursor ?? q.since,
        // 1.7.0: a full page means there may be more; older apps ignore the field.
        more: rows.length === q.limit,
      };
    },
  );

  app.post<{ Params: { id: string } }>('/families/:id/messages/ack', async (req, reply) => {
    const device = await auth(req);
    await requireMember(req.params.id, device.id);
    const body = parse(z.object({ cursor: z.number().int().nonnegative() }), req.body);
    await store.setAckCursor(req.params.id, device.id, body.cursor);
    return reply.status(204).send();
  });

  // --- optional parent account: Google sign-in + code-locked family backup ---
  // The relay stores a hash of the Google subject, the device link and an opaque blob per family.
  // Restoring needs the proof key from inside the blob, so a Google account alone is not enough.
  const accountIdFor = (sub: string) => `a_${sha256(`google:${sub}`).toString('base64url').slice(0, 22)}`;

  async function requireAccount(deviceId: string) {
    const accountId = await store.accountOf(deviceId);
    if (!accountId) throw new HttpError(403, 'no_account');
    return accountId;
  }

  app.post('/accounts/google', async (req, reply) => {
    if (!deps.google) throw new HttpError(404, 'accounts_disabled');
    const device = await auth(req);
    const body = parse(z.object({ idToken: z.string().min(20).max(4096) }), req.body);
    let sub: string;
    try {
      sub = (await deps.google(body.idToken)).sub;
    } catch {
      throw new HttpError(401, 'bad_id_token');
    }
    const accountId = accountIdFor(sub);
    await store.linkAccount(accountId, device.id, now());
    const backups = await store.backups(accountId);
    return reply.send({ accountId, backups: backups.map((b) => ({ familyId: b.familyId, updatedAt: b.updatedAt })) });
  });

  app.get('/accounts/backups', async (req) => {
    if (!deps.google) throw new HttpError(404, 'accounts_disabled');
    const device = await auth(req);
    const accountId = await requireAccount(device.id);
    const rows = await store.backups(accountId);
    return { backups: rows.map((b) => ({ familyId: b.familyId, blob: b.blob, updatedAt: b.updatedAt })) };
  });

  app.put<{ Params: { familyId: string } }>('/accounts/backups/:familyId', async (req, reply) => {
    if (!deps.google) throw new HttpError(404, 'accounts_disabled');
    const device = await auth(req);
    const accountId = await requireAccount(device.id);
    const { me } = await requireMember(req.params.familyId, device.id);
    if (me.role !== 'PARENT') throw new HttpError(403, 'not_parent');
    const body = parse(z.object({ blob: b64uBlob, verifier: b64uKey }), req.body);
    await store.putBackup({ accountId, familyId: req.params.familyId, blob: body.blob, verifier: body.verifier, updatedAt: now() });
    return reply.status(204).send();
  });

  app.post('/accounts/restore', async (req, reply) => {
    if (!deps.google) throw new HttpError(404, 'accounts_disabled');
    const device = await auth(req);
    const accountId = await requireAccount(device.id);
    const body = parse(z.object({ familyId: z.string().min(1).max(64), proof: b64uKey }), req.body);
    const backup = (await store.backups(accountId)).find((b) => b.familyId === body.familyId);
    if (!backup) throw new HttpError(404, 'no_backup');
    const expected = Buffer.from(backup.verifier, 'base64url');
    const given = sha256(Buffer.from(body.proof, 'base64url'));
    if (expected.length !== given.length || !timingSafeEqual(expected, given)) throw new HttpError(403, 'wrong_proof');
    const current = await store.familyOf(device.id);
    if (current && current !== body.familyId) throw new HttpError(409, 'different_families');
    // The new phone replaces this account's old phone(s) in the family: a lost phone loses access.
    const members = await store.members(body.familyId);
    const mine = new Set(await store.accountDevices(accountId));
    for (const m of members) {
      if (m.deviceId !== device.id && m.role === 'PARENT' && mine.has(m.deviceId)) await store.removeMember(body.familyId, m.deviceId);
    }
    await store.addMember({ familyId: body.familyId, deviceId: device.id, role: 'PARENT', ackCursor: 0, joinedAt: now() });
    return reply.send({ familyId: body.familyId });
  });

  app.delete('/accounts/me', async (req, reply) => {
    if (!deps.google) throw new HttpError(404, 'accounts_disabled');
    const device = await auth(req);
    const accountId = await store.accountOf(device.id);
    if (accountId) await store.deleteAccount(accountId);
    return reply.status(204).send();
  });

  return app;
}

import { randomBytes, randomInt, randomUUID, timingSafeEqual } from 'node:crypto';
import { mkdir, statfs, unlink, writeFile } from 'node:fs/promises';
import { BlockList, isIP } from 'node:net';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import Fastify, { type FastifyInstance, type FastifyReply, type FastifyRequest } from 'fastify';
import multipart from '@fastify/multipart';
import rateLimit from '@fastify/rate-limit';
import fastifyStatic from '@fastify/static';
import { Counter, Histogram, Registry, collectDefaultMetrics } from 'prom-client';
import { z } from 'zod';
import { b64u, canonicalRequest, deviceIdFor, sha256, verifyRequest, type Envelope } from './signature-crypto.js';
import { downloadCounterIn } from '../releases/public-apk-downloads.js';
import type { GoogleVerifier } from './google-signin-verify.js';
import { describeReleases, publishRelease, PublishError, type Channel } from '../releases/admin-release-publisher.js';
import { pushPayloadFor, type PushSender } from '../notifications/push-notifications.js';
import type { ReleaseSource } from '../releases/app-update-releases.js';
import type { RemoteConfigSource } from '../releases/remote-config.js';
import { FailedLoginLimiter, hostOf, SessionSigner, telemetryView, visitorScheme } from '../telemetry/telemetry-dashboard-api.js';
import { buildStatusDocument, noReleasePage, statusPage } from './relay-health-status.js';
import { countByType, createPoiLoader, filterPois, parseBbox, parsePoiType } from './poi-service.js';
import { detectionBatchSchema, summaryCsv, summaryJson, summaryText, type DetectionLog } from '../telemetry/detection-log-storage.js';
import type {
  DeviceRow,
  DispatcherIncidentStatus,
  Role,
  Store,
} from '../database/store-interface.js';
import { createDemoIncident } from '../dispatcher/simulated-units.js';
import { WitnessPhotos, WitnessStorageFullError } from '../dispatcher/witness-photos.js';
import type { DispatcherDashboardHooks } from '../dispatcher/store-port.js';
import type { DispatcherBridge } from '../dispatcher/bridge/bridge.js';
import { registerDispatcherBridgeRoutes } from './dispatcher-bridge-routes.js';
import { registerDispatcherAccess } from './dispatcher-access-routes.js';
import { registerDispatcherCaseRoutes } from './dispatcher-case-routes.js';
import { CLOSE_NOTE_MAX } from '../dispatcher/case-wire.js';
import type { DispatcherCases } from '../dispatcher/cases.js';
import { cleanText } from '../dispatcher/bridge/wire.js';
import { DISPATCHER_CLOSE_REASONS, type DispatcherIncidentRow } from '../database/store-interface.js';
import type { DispatcherAccounts } from '../dispatcher/accounts.js';
import { HttpError, parse } from './http-error.js';

export const VERSION = '1.23.1';

export const LIMITS = {
  clockSkewMs: 5 * 60_000,
  nonceTtlMs: 10 * 60_000,
  pairingTtlMs: 10 * 60_000,
  pairingMaxAttempts: 5,
  messageTtlMs: 7 * 24 * 3600_000,
  bodyBytes: 64 * 1024,
  /**
   * 1.19.1: raised from 16 KiB. A child's app list (up to 400 launcher apps, package + name) is
   * ~30 KiB once encrypted, and the 16 KiB cap dropped it without a trace (5 × 413 on 2026-12-20).
   * The envelope is the whole request body, so it stays a little under `bodyBytes`.
   */
  envelopeBytes: 60 * 1024,
  fetchLimit: 200,
  /** 1.7.0: an envelope stamped further ahead than this is refused (a phone's clock gone wild). */
  envelopeFutureMs: 24 * 3600_000,
  /**
   * 1.19.2: an envelope stamped further in the past than this is refused too (a clock stuck in
   * 1970, an ancient replay). Aligned with messageTtlMs on purpose (owner decision): the relay
   * keeps a message exactly this long, so anything younger than its own retention must be
   * accepted — and the bound must tolerate the phones' outbox, where an envelope is sealed when
   * it is queued and a phone that was offline for days sends an old ts on purpose.
   */
  envelopePastMs: 7 * 24 * 3600_000,
  /** 1.7.0: per device per minute on the pairing endpoints (code guessing is also capped per session). */
  pairingPerMinute: 20,
  /** 1.8.0: the detection upload has its own budget, so one broken phone cannot starve the rest. */
  detectionsPerMinute: 12,
  /** 1.8.0: below this much free space in the releases directory a publish would fail. */
  minFreeBytes: 64 * 1024 * 1024,
  /** All witness photos together; above it the public upload answers 507 until old ones are purged. */
  witnessPhotosMaxBytes: 1024 * 1024 * 1024,
  /** 1.9.0: the largest APK the website accepts (the universal build is ~155 MB). */
  uploadBytes: 300 * 1024 * 1024,
  /** 1.11.0: wrong family PINs per pairing session before it is deleted (docs/PAIRING_PROTOCOL.md §3a). */
  pinMaxAttempts: 5,
  /** 1.11.0: PBKDF2 rounds a child may announce (Android 100 000, iOS up to 210 000). */
  pinMinIterations: 10_000,
  pinMaxIterations: 2_000_000,
  /** 1.11.0: first wrong-PIN lockout of a child device; doubles per exhausted session, at most a day. */
  pinLockoutBaseMs: 15 * 60_000,
  pinLockoutMaxMs: 24 * 3600_000,
  /** 1.14.0: families (= children) one parent device may be in (docs/PAIRING_PROTOCOL.md §3). */
  familiesPerParent: 8,
  /** 1.19.2: anonymous device registrations per IP per minute (a keypair is free, an IP is not). */
  deviceRegistrationsPerMinute: 10,
  /**
   * 1.19.2: the pre-auth per-IP safety net per minute. It runs before authentication, so it can
   * only key by IP; it sits far above one device's quota so phones sharing one router or carrier
   * IP (CGNAT) never merge their budgets. The per-device quota is enforced after auth in auth().
   */
  ipFloodPerMinute: 5000,
};

/** 1.11.0: how long the n-th exhausted session (1-based) locks the child device out. */
export function pinLockoutMs(lockouts: number): number {
  const n = Math.max(1, Math.min(lockouts, 20));
  return Math.min(LIMITS.pinLockoutMaxMs, LIMITS.pinLockoutBaseMs * 2 ** (n - 1));
}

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

/**
 * 1.19.2: the Content-Security-Policy of the /admin pages (the telemetry and demo pages have had
 * one since 1.12.0/1.17.0). The inline script of web/admin.html is pinned by its SHA-256 —
 * test/relay-1.19.2.test.ts recomputes the hash from the file, so editing the script fails the
 * test until the hash here is updated. Style attributes need 'unsafe-inline' (hashes do not cover
 * them); scripts get no 'unsafe-inline' at all. connect-src 'self' is the fetch/XHR upload.
 */
const ADMIN_CSP =
  "default-src 'none'; script-src 'sha256-zcqZ1o+vNef0G+dHyHo9GHVvewz9nZLqh5TVIMqmB3o='; " +
  "style-src 'self' 'unsafe-inline'; font-src 'self'; img-src 'self'; connect-src 'self'; " +
  "base-uri 'none'; form-action 'none'; frame-ancestors 'none'";

/**
 * The public witness page, with its two inline scripts pinned like the admin page's
 * (test/routes-store-fixes.test.ts recomputes the hashes). The map tiles are the one other origin.
 */
const WITNESS_CSP =
  "default-src 'none'; script-src 'self' 'sha256-ljH7gH+WsGELr7DVyt4YPji6My6HgRlYyDtnsKLRuRg=' " +
  "'sha256-cCKyCS6H49UpPZWBls7tD58a7LuG27rcsSS1k61D9wU='; " +
  "style-src 'self' 'unsafe-inline'; font-src 'self'; " +
  "img-src 'self' data: blob: https://tile.openstreetmap.org; connect-src 'self'; " +
  "base-uri 'none'; form-action 'none'; frame-ancestors 'none'";

/**
 * Socket peers whose Cloudflare headers count: the host itself and private networks, where
 * cloudflared runs. Anyone else reached the origin directly and wrote the headers themselves.
 */
const TUNNEL_PEERS = new BlockList();
TUNNEL_PEERS.addSubnet('127.0.0.0', 8);
TUNNEL_PEERS.addSubnet('10.0.0.0', 8);
TUNNEL_PEERS.addSubnet('172.16.0.0', 12);
TUNNEL_PEERS.addSubnet('192.168.0.0', 16);
TUNNEL_PEERS.addAddress('::1', 'ipv6');
TUNNEL_PEERS.addSubnet('fc00::', 7, 'ipv6');
export function isTunnelPeer(address: string | undefined): boolean {
  const version = isIP(address ?? '');
  return version !== 0 && TUNNEL_PEERS.check(address!, version === 6 ? 'ipv6' : 'ipv4');
}

/**
 * `/admin` on a relay without SAFEFRAME_ADMIN_TOKEN. A page, not a JSON error: whoever followed the
 * link is a person, and the reason is a configuration choice, not a fault.
 */
function adminDisabledPage(): string {
  return `<!doctype html><html lang="hu"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="robots" content="noindex"><title>SafeFrame — feltöltés kikapcsolva</title>
<meta name="color-scheme" content="dark"><meta name="theme-color" content="#0E1310">
<link rel="icon" href="/static/favicon.svg" type="image/svg+xml">
<link rel="stylesheet" href="/static/plain.css"></head>
<body><div class="wrap"><main>
<p class="eyebrow">Kiadás</p>
<h1>A feltöltés <em>nincs</em> bekapcsolva.</h1>
<p class="lede">Ezen a szerveren nincs beállítva a <code class="mono">SAFEFRAME_ADMIN_TOKEN</code>,
ezért nincs webes feltöltő. A kiadás ilyenkor a régi úton megy: <code class="mono">gradlew
publishUpdate</code>, majd a két fájl a szerver <code class="mono">releases/</code> könyvtárába
(docs/OPERATIONS_AND_DEPLOY_GUIDE.md).</p>
<p><a class="btn ghost" href="/">Vissza a letöltő oldalra</a></p>
</main></div></body></html>`;
}

export interface AppDeps {
  store: Store;
  push: PushSender;
  now?: () => number;
  logger?: boolean;
  /**
   * 1.19.2: trusted proxies for the client IP. Default `false`: X-Forwarded-For is never followed,
   * so `req.ip` is the socket address. Never `true` — that takes the leftmost X-Forwarded-For
   * entry, which the client forges (refused in server-config too). The pre-auth limiters key by
   * cf-connecting-ip else req.ip (clientKey), so the tunnel deployment needs no proxy trust.
   */
  trustProxy?: boolean;
  /** Per-device requests per minute, counted only after authentication (1.19.2). */
  rateLimitPerMinute?: number;
  /** 1.19.2: `POST /devices` per client per minute (LIMITS.deviceRegistrationsPerMinute when unset). */
  deviceRegistrationsPerMinute?: number;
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
  /**
   * 1.9.0: the operator token that unlocks publishing a release from the website. Absent = the
   * upload endpoints answer 404 and the site has no admin page.
   */
  adminToken?: string;
  /**
   * 1.19.2: the operator token for the host-only ops endpoints (`/health/deep`, `/metrics`,
   * `/debug/detections/summary`). They used to check only the absence of a cf-connecting-ip
   * header, which is not authentication: with the origin reachable directly they were public.
   * Sent as `Authorization: Bearer …` (SF_OPERATOR_TOKEN). Absent = the endpoints answer 404
   * (fail closed).
   */
  operatorToken?: string;
  /** 1.9.0: an explicit directory for the site's static files (tests); default `web/`. */
  webDir?: string;
  /**
   * 1.11.0: refuse pairing sessions without the family PIN check (2.14.x children) with 426
   * `app_update_required`. Off by default so two not-yet-updated phones can still pair during the
   * rollout; switch on once every phone runs 2.15.0 (SAFEFRAME_REQUIRE_PIN_PAIRING=true).
   */
  requirePinPairing?: boolean;
  /**
   * 1.12.0: the hostnames that serve the telemetry page (`/` and `/telemetria`) through Cloudflare.
   * Any other public hostname answers 404 there; a request on the host itself (no
   * cf-connecting-ip) always may. Empty = the page is host-only.
   */
  telemetryHosts?: string[];
  /**
   * 1.12.0: the telemetry page's login password. The page asks for it once; the relay answers with
   * a signed, HttpOnly session cookie, so the password never lives in the browser and never rides
   * on every request. Unset (and no admin token) = the page is disabled.
   */
  telemetryPassword?: string;
  /**
  /**
   * 1.22.0: named dispatcher accounts (docs/DISPATCHER_ACCESS.md). Without them and without
   * `dispatcherToken` the dispatcher API is off (404).
   */
  dispatcherAccounts?: DispatcherAccounts;
  /** 1.23.0: cases opened by the child's phone (PAIRING_PROTOCOL.md §12); absent = 404 dispatcher_disabled. */
  dispatcherCases?: DispatcherCases;
  /** 1.22.0: the only hostnames the dashboard answers on through Cloudflare; empty = every one. */
  dispatcherHosts?: string[];
  /**
   * 1.22.0: the relay device id of the one approved dispatcher. A parent can add no other device as
   * a family's dispatcher; undefined = none at all (fail closed).
   */
  approvedDispatcherDeviceId?: () => string | undefined;
  /** The shared token of the local, in-memory competition demo; start-server.ts never passes it with a database. */
  dispatcherToken?: string;
  /** Dispatcher demo: directory for witness report photos; default `data/witness-photos/`. */
  witnessPhotosDir?: string;
  /** Total size cap of that directory in bytes; default LIMITS.witnessPhotosMaxBytes. */
  witnessPhotosMaxBytes?: number;
  /**
   * Dispatcher demo: the GeoJSON file GET /api/pois serves (default `data/hu-pois.geojson`, fetched
   * from OpenStreetMap by scripts/fetch-hu-pois.ts). Absent file = the route answers 404.
   * Overridable so tests can point at a fixture.
   */
  poiDataFile?: string;
  /**
   * Dispatcher demo: told about dashboard actions (chat, dispatch, resolve, witness report) so
   * the encrypted bridge can tell the families that invited the dispatcher (src/dispatcher/store-port.ts).
   */
  dispatcherHooks?: DispatcherDashboardHooks;
  /**
   * Dispatcher demo: the encrypted family bridge (docs/DISPATCHER_BRIDGE.md). Given (even null),
   * the /api/dispatcher/bridge/* routes are registered; null = they answer 404 bridge_disabled.
   */
  dispatcherBridge?: DispatcherBridge | null;
}

/**
 * 1.12.0: the telemetry page on a relay with neither a telemetry password nor an admin token. Fail
 * closed: there is no credential to check against, so the page does not exist.
 */
function telemetryDisabledPage(): string {
  return `<!doctype html><html lang="hu"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="robots" content="noindex, nofollow"><title>SafeFrame — telemetria kikapcsolva</title>
<link rel="stylesheet" href="/static/telemetria.css"></head>
<body><main class="wrap"><p class="eyebrow">Telemetria</p>
<h1>Ez az oldal itt <em>ki van kapcsolva</em>.</h1>
<p class="lede">A szerveren nincs beállítva telemetria-jelszó (<code>SAFEFRAME_TELEMETRY_PASSWORD</code>),
ezért a detekciós napló nem nézhető meg innen. Az összesítő a szerveren továbbra is elérhető
(docs/OPERATIONS_AND_DEPLOY_GUIDE.md, „Detection log”).</p></main></body></html>`;
}

/** 1.12.0: the telemetry page reached over plain HTTP through Cloudflare. The password never goes over it. */
function httpsRequiredPage(): string {
  return `<!doctype html><html lang="hu"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="robots" content="noindex, nofollow"><title>SafeFrame — csak HTTPS</title>
<link rel="stylesheet" href="/static/telemetria.css"></head>
<body><main class="wrap"><p class="eyebrow">Telemetria</p>
<h1>Csak <em>HTTPS</em>-en.</h1>
<p class="lede">Ez az oldal jelszót kér, ezért titkosítatlan kapcsolaton nem nyílik meg.
Nyisd meg <code>https://</code> előtaggal.</p></main></body></html>`;
}

declare module 'fastify' {
  interface FastifyRequest {
    rawBody?: Buffer;
    device?: DeviceRow;
  }
  interface FastifyInstance {
    /** 1.7.0: counts what the TTL purge removed (safeframe_purged_total). */
    recordPurge(result: Record<string, number>): void;
    /** Deletes witness reports created before `before`, with their chat and photo files. */
    purgeWitnessReports(before: number): Promise<number>;
  }
}

const b64uKey = z.string().regex(/^[A-Za-z0-9_-]{43}$/, '32-byte base64url key');
const b64uBlob = z.string().regex(/^[A-Za-z0-9_-]+$/).max(4096);

const envelopeSchema = z
  .object({
    v: z.literal(1),
    id: z.string().uuid(),
    familyId: z.string().regex(/^[a-zA-Z0-9_-]{1,64}$/, 'family id: 1-64 URL-safe characters'),
    sender: z.string().length(22),
    ts: z.number().int().nonnegative(),
    nonce: z.string().regex(/^[A-Za-z0-9_-]{16}$/, '12-byte nonce'),
    // 1.19.2: an explicit length bound on the ciphertext, at the envelope cap. It cannot reject a
    // body the raw-byte cap below already accepts (ct is part of that body, minus the JSON
    // overhead); it is schema-level defense in depth, and the raw check runs first so an over-cap
    // body always gets the 413 + limit answer, never a 400 from here.
    ct: z.string().regex(/^[A-Za-z0-9_-]+$/).max(LIMITS.envelopeBytes),
  })
  .strict();

/** 1.19.1: a request path for the log: no query, at most 120 characters, only URL-safe characters. */
export function logPath(url: string): string {
  return (url.split('?')[0] ?? '').slice(0, 120).replace(/[^A-Za-z0-9/._~%-]/g, '?');
}

const codeHash = (sid: string, code: string) => sha256(`${sid}:${code}`).toString('hex');

export async function buildApp(deps: AppDeps): Promise<FastifyInstance> {
  const { store, push } = deps;
  const dispatcherOn = !!(deps.dispatcherAccounts || deps.dispatcherToken);
  const now = deps.now ?? Date.now;

  const startedAt = now();
  const app = Fastify({
    bodyLimit: LIMITS.bodyBytes,
    // 1.19.2: never `true` — with it Fastify takes the leftmost X-Forwarded-For entry, the one the
    // client forges. The default false ignores X-Forwarded-For entirely (req.ip = socket address);
    // the limiters key by cf-connecting-ip else req.ip (clientKey).
    trustProxy: deps.trustProxy ?? false,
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

  // First of all hooks, so no limiter, gate or route (here or in another module) sees a forged one.
  app.addHook('onRequest', async (req) => {
    if (isTunnelPeer(req.socket.remoteAddress)) return;
    delete req.raw.headers['cf-connecting-ip'];
    delete req.raw.headers['cf-visitor'];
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

  // --- the download page's counter (see `src/public-apk-downloads.ts`) ---
  // Counted from the response, not from the request: only a GET that answered 2xx is a download
  // (a HEAD probe, a 404 for a version that was never published, or a rate-limited retry is not).
  // An APK transfer the phone cut off halfway still counts: this is "downloads started", which is
  // what the page says. The counts live next to `latest.json`, so they survive a restart.
  // Registered here, before the routes: Fastify binds the hooks an instance has when a route is
  // added.
  const downloads = downloadCounterIn(deps.releases?.dir ?? null);
  app.addHook('onResponse', async (req, reply) => {
    if (req.method !== 'GET' || reply.statusCode < 200 || reply.statusCode >= 300) return;
    const route = req.routeOptions?.url;
    if (route === '/app/android/apk/:versionCode') downloads.record('release');
    else if (route === '/app/android/universal/:versionCode') downloads.record('universal');
  });
  // The timer writes the file while the relay runs; this covers the last few seconds of a stop.
  app.addHook('onClose', async () => {
    await downloads.close();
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

  app.setNotFoundHandler((req, reply) => {
    // 1.19.1: the path without its query (no tokens or ids from a query string), so a broken link
    // or a scanner can be told apart in the log. Unknown routes only; real routes log their pattern.
    req.log.info({ method: req.method, path: logPath(req.url) }, 'not found');
    return reply.code(404).send({ error: 'not_found' });
  });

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

  // 1.9.0: release uploads (docs/OPERATIONS_AND_DEPLOY_GUIDE.md "Publishing from the website"). Attached only when the
  // operator token is configured, so nothing changes on a relay that does not publish this way.
  // Dispatcher demo: also attached when the dispatcher token is set, for witness photo uploads.
  if (deps.adminToken || dispatcherOn) {
    await app.register(multipart, {
      limits: { fileSize: LIMITS.uploadBytes, files: 1, fields: 8, parts: 10 },
    });
  }

  /**
   * Who a request belongs to for the pre-auth limiters and the failed-login counters: the address
   * Cloudflare saw (`cf-connecting-ip`, which the tunnel overwrites on every proxied request, so
   * a visitor cannot set it through Cloudflare; dropped unless the peer is a tunnel, see the first
   * onRequest hook), else `req.ip`. With the default `trustProxy:
   * false` that is the socket address; `req.ip` only follows X-Forwarded-For when the operator
   * configured trusted proxies — never with `trustProxy: true`, which takes the leftmost,
   * client-forged entry (the 1.19.1 bypass). Route-level rate limits inherit this keyGenerator.
   */
  const clientKey = (req: FastifyRequest) => {
    const cf = req.headers['cf-connecting-ip'];
    return typeof cf === 'string' && cf ? `cf:${cf}` : `ip:${req.ip}`;
  };

  // 1.19.2: the global limiter is a per-client flood net only. It runs before authentication, so
  // its key can never be the device — the old keyGenerator trusted the x-sf-device header, and
  // anyone could rotate random 22-character ids for a fresh quota. The key is the address
  // Cloudflare saw, else the socket's (clientKey below); the per-device quota is enforced after
  // the signature verifies, in auth(), keyed by the authenticated device row.
  await app.register(rateLimit, {
    max: Math.max(deps.rateLimitPerMinute ?? 240, LIMITS.ipFloodPerMinute),
    timeWindow: '1 minute',
    keyGenerator: (req) => clientKey(req),
  });

  // The website (relay 1.9.0): a static download page and the operator's upload page. Served from
  // this service rather than a second one, so a release and the page that offers it cannot drift.
  const webDir = deps.webDir ?? join(dirname(fileURLToPath(import.meta.url)), '..', '..', 'web');
  await app.register(fastifyStatic, {
    root: webDir,
    prefix: '/',
    index: false,
    // No directory listing, and no serving of anything outside these two files plus the assets.
    serve: true,
    // The pages are small and change with a deploy; the fonts and CSS are content-hashed by hand
    // in the HTML, so a short cache keeps a release from needing a hard refresh.
    maxAge: 0,
    // 1.12.0: the telemetry page goes out only through its own routes (host gate, no-store, CSP).
    // 1.17.0: the demo page only through /demo, which adds its Content-Security-Policy; the admin
    // and witness pages likewise.
    allowedPath: (pathName) =>
      !['/telemetria.html', '/demo.html', '/dispatcher.html', '/admin.html', '/witness.html'].includes(pathName),
  });

  // --- telemetry page (relay 1.12.0, docs/OPERATIONS_AND_DEPLOY_GUIDE.md "Telemetry page") ---
  const telemetryHosts = new Set((deps.telemetryHosts ?? []).map((h) => hostOf(h)).filter(Boolean));
  /**
   * 1.12.0: password login. The operator types the password once; the relay answers with a signed,
   * HttpOnly session cookie scoped to /telemetria. The cookie's signing key is derived from the
   * password, so a restart does not log anyone out and there is no second secret to keep.
   */
  const sessions = deps.telemetryPassword ? new SessionSigner(deps.telemetryPassword) : null;
  const SESSION_COOKIE = 'sf_tel';
  /** The telemetry login cookie, if the request carries one. */
  function sessionCookie(req: FastifyRequest): string | undefined {
    const raw = req.headers.cookie;
    if (typeof raw !== 'string') return undefined;
    for (const part of raw.split(';')) {
      const eq = part.indexOf('=');
      if (eq > 0 && part.slice(0, eq).trim() === SESSION_COOKIE) return part.slice(eq + 1).trim();
    }
    return undefined;
  }
  /**
   * The socket peer is the host itself (curl on the relay, an SSH tunnel). The socket address is
   * used, never `req.ip`: with trustProxy on, `req.ip` comes from X-Forwarded-For, which a direct
   * caller chooses for itself. The IPv4-mapped form (`::ffff:127.0.0.1`) counts too.
   */
  function isLocalRequest(req: FastifyRequest): boolean {
    const addr = req.socket.remoteAddress ?? '';
    return addr === '127.0.0.1' || addr === '::1' || addr === '::ffff:127.0.0.1';
  }
  /**
   * Where the page and its data may answer. Through Cloudflare: only on a telemetry hostname, and
   * only over HTTPS (the password must never cross the internet in clear text). On the host itself:
   * always, for checks with curl or an SSH tunnel.
   * 1.19.2: fail closed. A request with no cf-connecting-ip header that does NOT come from the
   * host itself is refused — before, omitting the header skipped the host allowlist and the HTTPS
   * rule entirely, so a direct hit on the origin (Cloudflare bypassed, a wide firewall) could
   * reach the password login over plain HTTP.
   */
  function telemetryGate(req: FastifyRequest): 'ok' | 'not_found' | 'https_required' {
    if (!req.headers['cf-connecting-ip']) return isLocalRequest(req) ? 'ok' : 'not_found';
    if (!telemetryHosts.has(hostOf(req.headers.host))) return 'not_found';
    return visitorScheme(req.headers) === 'https' ? 'ok' : 'https_required';
  }
  function telemetryHeaders(req: FastifyRequest, reply: FastifyReply) {
    reply.header('cache-control', 'no-store');
    reply.header('x-robots-tag', 'noindex, nofollow');
    if (req.headers['cf-connecting-ip'] && visitorScheme(req.headers) === 'https') {
      reply.header('strict-transport-security', 'max-age=31536000');
    }
  }

  // --- dispatcher dashboard (relay 1.22.0, docs/DISPATCHER_ACCESS.md) ---
  const dispatcherHosts = (deps.dispatcherHosts ?? []).map((h) => hostOf(h)).filter(Boolean);
  /** The telemetry gate's rules on the dispatcher's own hostnames. No hostname set = no gate. */
  function dispatcherGate(req: FastifyRequest) {
    if (dispatcherHosts.length === 0) return;
    if (!req.headers['cf-connecting-ip']) {
      if (isLocalRequest(req)) return;
      throw new HttpError(404, 'not_found');
    }
    if (!dispatcherHosts.includes(hostOf(req.headers.host))) throw new HttpError(404, 'not_found');
    if (visitorScheme(req.headers) !== 'https') throw new HttpError(403, 'https_required');
  }
  async function dispatcherPage(req: FastifyRequest, reply: FastifyReply) {
    if (!dispatcherOn) throw new HttpError(404, 'not_found');
    dispatcherGate(req);
    telemetryHeaders(req, reply);
    // Own scripts only; the map tiles are the one thing from another origin.
    reply.header(
      'content-security-policy',
      "default-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'; font-src 'self'; " +
        "img-src 'self' data: blob: https://tile.openstreetmap.org https://*.tile.openstreetmap.org; " +
        "connect-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'",
    );
    return reply.sendFile('dispatcher.html', { cacheControl: false });
  }

  async function telemetryPage(req: FastifyRequest, reply: FastifyReply) {
    telemetryHeaders(req, reply);
    // Own assets only; the data comes from the same origin with the session cookie.
    reply.header(
      'content-security-policy',
      "default-src 'none'; script-src 'self'; style-src 'self'; font-src 'self'; img-src 'self' data:; " +
        "connect-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'",
    );
    const gate = telemetryGate(req);
    if (gate === 'not_found') return reply.code(404).send({ error: 'not_found' });
    if (gate === 'https_required') return reply.code(403).type('text/html; charset=utf-8').send(httpsRequiredPage());
    // Fail closed: with no password there is nothing to log in against.
    if (!deps.telemetryPassword) return reply.code(404).type('text/html; charset=utf-8').send(telemetryDisabledPage());
    return reply.sendFile('telemetria.html', { cacheControl: false });
  }

  app.get('/', (req, reply) => {
    // The telemetry hostname's front page is the telemetry page; every other host keeps the
    // download page exactly as before.
    if (req.headers['cf-connecting-ip'] && telemetryHosts.has(hostOf(req.headers.host))) return telemetryPage(req, reply);
    if (req.headers['cf-connecting-ip'] && dispatcherHosts.includes(hostOf(req.headers.host))) return dispatcherPage(req, reply);
    return reply.sendFile('index.html');
  });
  app.get('/dispatcher.html', dispatcherPage);
  // Linked from the dashboard's QR code; public, but only while there is a dispatcher to report to.
  app.get('/witness.html', async (req, reply) => {
    if (!dispatcherOn) throw new HttpError(404, 'not_found');
    return reply.header('content-security-policy', WITNESS_CSP).sendFile('witness.html');
  });
  app.get('/telemetria', telemetryPage);
  // The retention explainer (docs/PRIVACY.md, in plain language): what the relay stores and what it
  // never stores. A page, not JSON, and it needs no script: the content is the HTML.
  app.get('/adatvedelem', (req, reply) => reply.sendFile('adatvedelem.html'));
  // 1.17.0: the interactive demo (web/demo.html, static/demo-model.js, demo.js, demo.css): a child
  // phone and a parent phone simulated in the visitor's browser, drawn pictures only. The policy
  // makes "the demo sends nothing" a browser-enforced fact: own scripts and styles, no connections.
  // GET answers HEAD too, which the landing page's "Próbáld ki" button checks before it shows.
  app.get('/demo', (req, reply) => {
    reply.header(
      'content-security-policy',
      "default-src 'none'; script-src 'self'; style-src 'self'; font-src 'self'; img-src 'self' data:; " +
        "connect-src 'none'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'",
    );
    return reply.sendFile('demo.html');
  });
  app.get('/admin', async (req, reply) => {
    // 1.19.2: the admin pages carry a CSP like the telemetry and demo pages (ADMIN_CSP above).
    reply.header('content-security-policy', ADMIN_CSP);
    // A relay without a token has no upload page: saying so is friendlier than a broken form.
    if (!deps.adminToken) return reply.code(404).type('text/html; charset=utf-8').send(adminDisabledPage());
    return reply.sendFile('admin.html');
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
        // (unknown device, bad signature) is simply treated as unsigned. A 429 is a 429, though:
        // it must reach the phone, not be swallowed into "unsigned".
        if (e instanceof HttpError && (e.code === 'stale' || e.code === 'rate_limited')) throw e;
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

  // --- the download page (relay 1.9.0, docs/OPERATIONS_AND_DEPLOY_GUIDE.md "Download page") ---
  // The page's own build: all ABIs, so the link works on any phone and on an emulator.
  app.get<{ Params: { versionCode: string } }>(
    '/app/android/universal/:versionCode',
    { config: { rateLimit: { max: 10, timeWindow: '1 minute' } } },
    async (req, reply) => {
      const code = /^\d{1,9}$/.test(req.params.versionCode) ? Number(req.params.versionCode) : -1;
      const universal = code > 0 ? await deps.releases?.universalByVersionCode(code) : null;
      if (!universal) throw new HttpError(404, 'no_release');
      return reply
        .header('content-type', 'application/vnd.android.package-archive')
        .header('content-length', universal.size)
        .header('content-disposition', `attachment; filename="${universal.file}"`)
        .header('cache-control', 'public, max-age=31536000, immutable')
        .send(deps.releases!.open(universal));
    },
  );

  // What the download page shows. Public on purpose (the page is), and only what that page needs:
  // a version, a size, a checksum. Never the canary, which is for listed test phones.
  app.get('/app/android/download', async (req, reply) => {
    const all = await deps.releases?.releases();
    const stable = all?.stable;
    if (!stable) throw new HttpError(404, 'no_release');
    const universal = all?.universal ?? null;
    // The universal APK carries the same version as the stable release, so the page can hand out
    // either; without one (an older publish) it offers the self-update build.
    const chosen = universal ?? stable;
    return sendCached(
      req,
      reply,
      {
        versionCode: stable.versionCode,
        versionName: stable.versionName,
        notes: stable.notes ?? '',
        file: chosen.file,
        sha256: chosen.sha256,
        size: chosen.size,
        downloadPath: universal
          ? `/app/android/universal/${stable.versionCode}`
          : `/app/android/apk/${stable.versionCode}`,
        abis: universal ? ['arm64-v8a', 'armeabi-v7a', 'x86_64'] : ['arm64-v8a', 'armeabi-v7a'],
      },
      'public, max-age=300',
      etagOfVersion(`${stable.versionCode}-${chosen.sha256}`),
    );
  });

  // --- the download page's status document and its counter (see `src/public-apk-downloads.ts`) ---
  // The download without JavaScript: the page's link points here, and this picks the build the page
  // would have offered. A redirect, so the request that counts is still the APK route above.
  app.get('/letoltes', async (req, reply) => {
    const all = await deps.releases?.releases();
    const stable = all?.stable;
    if (!stable) {
      // A person following the button gets a page; a script asking for JSON still gets the code.
      if (!String(req.headers.accept ?? '').includes('text/html')) throw new HttpError(404, 'no_release');
      return reply.code(404).type('text/html; charset=utf-8').send(noReleasePage());
    }
    return reply.redirect(
      all?.universal ? `/app/android/universal/${stable.versionCode}` : `/app/android/apk/${stable.versionCode}`,
    );
  });

  // The same document as a page, so the download page's count reads without JavaScript (its
  // `<noscript>` points here). One source: the two answers cannot disagree.
  app.get('/allapot', async (req, reply) => {
    const doc = await buildStatusDocument({ version: VERSION, startedAt, now, releases: deps.releases, downloads });
    return reply.type('text/html; charset=utf-8').send(statusPage(doc));
  });

  // A machine-readable health document: uptime, the relay's version, what app release is live and
  // the download count. Public on purpose — it is what the download page already shows and nothing
  // else: no secrets, no device or family data. `/health` stays the liveness probe the deploy
  // script and Docker parse, `/ready` stays the readiness check that pings the store.
  app.get('/status', async () =>
    buildStatusDocument({ version: VERSION, startedAt, now, releases: deps.releases, downloads }),
  );

  // --- dispatcher demo: public Hungarian emergency POIs (OpenStreetMap, ODbL 1.0) ---
  // Real hospitals, police stations and ambulance stations, fetched by scripts/fetch-hu-pois.ts
  // into data/hu-pois.geojson. Public data — no device signature, unlike the family routes (auth
  // is opt-in per route in this relay, and this one deliberately never calls it). The document is
  // cached in memory and re-read only when the file changes, so a map full of markers costs one
  // stat per request. `metadata.counts` describes the whole file, `servedCounts` this response
  // after the type/bbox filter.
  const loadPois = createPoiLoader(
    deps.poiDataFile ?? join(dirname(fileURLToPath(import.meta.url)), '..', '..', 'data', 'hu-pois.geojson'),
  );
  app.get<{ Querystring: { type?: string; bbox?: string } }>('/api/pois', async (req, reply) => {
    // 1.20.0: part of the dispatcher demo; a relay without a dispatcher has no map.
    if (!dispatcherOn) throw new HttpError(404, 'dispatcher_disabled');
    const type = parsePoiType(req.query.type);
    if (type === null) throw new HttpError(400, 'invalid_type');
    const bbox = parseBbox(req.query.bbox);
    if (bbox === null) throw new HttpError(400, 'invalid_bbox');
    const doc = await loadPois();
    if (!doc) throw new HttpError(404, 'no_poi_data');
    const features = filterPois(doc.features, { type, ...(bbox ? { bbox } : {}) });
    const body = {
      type: 'FeatureCollection',
      metadata: {
        ...(doc.metadata ?? {}),
        filter: { type, bbox: bbox ?? null },
        servedCounts: countByType(features),
      },
      features,
    };
    return sendCached(req, reply, body, 'public, max-age=300', etagOf(JSON.stringify(body)));
  });

  // --- publishing from the website (relay 1.9.0, docs/OPERATIONS_AND_DEPLOY_GUIDE.md "Publishing from the website") ---
  // Everything under /admin needs the operator token. A missing token on the server disables the
  // whole area (404), so a relay that never sets one is not an exposed upload endpoint.
  // 1.12.0: wrong tokens are counted per client (10 per 15 minutes), on every admin endpoint.
  const failedLogins = new FailedLoginLimiter();
  async function requireAdmin(req: FastifyRequest) {
    if (!deps.adminToken) throw new HttpError(404, 'admin_disabled');
    const key = clientKey(req);
    const wait = failedLogins.blockedFor(key, now());
    if (wait > 0) throw new HttpError(429, 'too_many_attempts', { retryAfterSeconds: Math.ceil(wait / 1000) });
    const header = req.headers.authorization;
    const given = typeof header === 'string' && header.startsWith('Bearer ') ? header.slice(7).trim() : '';
    // Constant-time even on a length mismatch: compare digests, never the raw strings.
    const ok = timingSafeEqual(sha256(given), sha256(deps.adminToken));
    if (!ok) {
      failedLogins.fail(key, now());
      throw new HttpError(401, 'unauthorized');
    }
    failedLogins.succeed(key);
  }

  /**
   * 1.19.2: the host-only ops endpoints (/health/deep, /metrics, /debug/detections/summary) used
   * to trust only the absence of a cf-connecting-ip header — no authentication at all, so anyone
   * who reached the origin directly (Cloudflare bypassed, a wide firewall) could read file paths,
   * free disk space and the per-phone detection summary. They now need the operator token
   * (SF_OPERATOR_TOKEN) as a Bearer credential, compared in constant time like the admin token;
   * wrong tokens count against the same failed-login limiter. Unset = 404 (fail closed).
   */
  async function requireOperator(req: FastifyRequest) {
    if (!deps.operatorToken) throw new HttpError(404, 'operator_disabled');
    const key = clientKey(req);
    const wait = failedLogins.blockedFor(key, now());
    if (wait > 0) throw new HttpError(429, 'too_many_attempts', { retryAfterSeconds: Math.ceil(wait / 1000) });
    const header = req.headers.authorization;
    const given = typeof header === 'string' && header.startsWith('Bearer ') ? header.slice(7).trim() : '';
    // Constant-time even on a length mismatch: compare digests, never the raw strings.
    const ok = timingSafeEqual(sha256(given), sha256(deps.operatorToken));
    if (!ok) {
      failedLogins.fail(key, now());
      throw new HttpError(401, 'unauthorized');
    }
    failedLogins.succeed(key);
  }

  /**
   * 1.12.0: the telemetry page's login. POST { password }; on success the relay sets the signed
   * session cookie and answers { ok: true }. Wrong passwords are counted per client by the same
   * limiter as the admin token, so a guessing script is stopped after ten tries.
   */
  app.post<{ Body: { password?: unknown } }>(
    '/telemetria/api/login',
    {
      config: {
        rateLimit: { max: 20, timeWindow: '1 minute', groupId: 'telemetry-login', keyGenerator: (req: FastifyRequest) => clientKey(req) },
      },
    },
    async (req, reply) => {
      telemetryHeaders(req, reply);
      const gate = telemetryGate(req);
      if (gate === 'not_found') throw new HttpError(404, 'not_found');
      if (gate === 'https_required') throw new HttpError(403, 'https_required');
      if (!deps.telemetryPassword || !sessions) throw new HttpError(404, 'admin_disabled');
      const key = clientKey(req);
      const wait = failedLogins.blockedFor(key, now());
      if (wait > 0) throw new HttpError(429, 'too_many_attempts', { retryAfterSeconds: Math.ceil(wait / 1000) });
      const given = typeof req.body?.password === 'string' ? req.body.password : '';
      // Constant-time even on a length mismatch: compare digests, never the raw strings.
      const ok = timingSafeEqual(sha256(given), sha256(deps.telemetryPassword));
      if (!ok) {
        failedLogins.fail(key, now());
        throw new HttpError(401, 'unauthorized');
      }
      failedLogins.succeed(key);
      reply.header(
        'set-cookie',
        `${SESSION_COOKIE}=${sessions.issue(now())}; Path=/telemetria; HttpOnly; SameSite=Strict; Max-Age=${12 * 3600}` +
          (visitorScheme(req.headers) === 'https' ? '; Secure' : ''),
      );
      return { ok: true };
    },
  );

  app.post('/telemetria/api/logout', async (req, reply) => {
    telemetryHeaders(req, reply);
    reply.header('set-cookie', `${SESSION_COOKIE}=; Path=/telemetria; HttpOnly; SameSite=Strict; Max-Age=0`);
    return { ok: true };
  });

  /**
   * 1.12.0: the telemetry page's data: aggregates of the detection log (src/telemetry-dashboard-api.ts), never a
   * device id or a raw line. Needs the login session cookie (the page's path) or, for curl on the
   * host, the admin token in the Authorization header — never a credential in the URL.
   */
  app.get<{ Querystring: { days?: string; app?: string } }>(
    '/telemetria/api/summary',
    {
      config: {
        rateLimit: { max: 30, timeWindow: '1 minute', groupId: 'telemetry', keyGenerator: (req: FastifyRequest) => clientKey(req) },
      },
    },
    async (req, reply) => {
      telemetryHeaders(req, reply);
      const gate = telemetryGate(req);
      if (gate === 'not_found') throw new HttpError(404, 'not_found');
      if (gate === 'https_required') throw new HttpError(403, 'https_required');
      // The page is off without a password, so its data endpoint is off too: fail closed, not a
      // token-only side door.
      if (!deps.telemetryPassword) throw new HttpError(404, 'admin_disabled');
      const key = clientKey(req);
      const wait = failedLogins.blockedFor(key, now());
      if (wait > 0) throw new HttpError(429, 'too_many_attempts', { retryAfterSeconds: Math.ceil(wait / 1000) });
      const viaSession = sessions ? sessions.verify(sessionCookie(req), now()) : false;
      if (!viaSession) {
        // No session: fall back to the operator token for host-side checks (curl, an SSH tunnel).
        const header = req.headers.authorization;
        const bearer = typeof header === 'string' && header.startsWith('Bearer ') ? header.slice(7).trim() : '';
        const tokenOk = !!deps.adminToken && timingSafeEqual(sha256(bearer), sha256(deps.adminToken));
        if (!tokenOk) {
          // The page asks here before anyone logged in: without a credential it is not a guess.
          if (header !== undefined || sessionCookie(req)) failedLogins.fail(key, now());
          throw new HttpError(401, 'unauthorized');
        }
      }
      failedLogins.succeed(key);
      if (!deps.detections) throw new HttpError(404, 'detections_disabled');
      const q = parse(
        z.object({
          days: z.coerce.number().int().min(1).max(30).default(7),
          app: z.string().min(1).max(128).optional(),
        }),
        req.query,
      );
      const [summary, lastUpload] = await Promise.all([
        deps.detections.summary(q.days, q.app, now()),
        deps.detections.lastWrite(),
      ]);
      return telemetryView(summary, { app: q.app, lastUpload, now: now() });
    },
  );

  app.get('/admin/releases', async (req, reply) => {
    reply.header('content-security-policy', ADMIN_CSP);
    await requireAdmin(req);
    const dir = deps.releases?.dir;
    return { admin: true, current: dir ? await describeReleases(dir) : null };
  });

  app.post<{ Params: { channel: string } }>(
    '/admin/releases/:channel',
    {
      // An APK is tens of megabytes; the global 64 KB body limit is for signed JSON requests.
      bodyLimit: LIMITS.uploadBytes,
      config: { rateLimit: { max: 6, timeWindow: '1 minute', groupId: 'admin' } },
    },
    async (req, reply) => {
      reply.header('content-security-policy', ADMIN_CSP);
      await requireAdmin(req);
      const dir = deps.releases?.dir;
      if (!dir) throw new HttpError(404, 'no_release');
      const channel = req.params.channel as Channel;
      if (channel !== 'release' && channel !== 'universal') throw new HttpError(400, 'bad_channel');
      if (!req.isMultipart()) throw new HttpError(400, 'not_multipart');

      // The APK is read into memory (the universal build is ~155 MB, the cap is 300 MB): writing it
      // to disk first would leave a half-written release behind on any later error, and the
      // manifest is what makes a file visible to phones anyway.
      let bytes: Buffer | null = null;
      let fileName: string | undefined;
      let notes: string | undefined;
      for await (const part of req.parts()) {
        if (part.type === 'file') {
          if (part.fieldname !== 'apk') {
            part.file.resume();
            continue;
          }
          bytes = await part.toBuffer();
          fileName = part.filename;
        } else if (part.fieldname === 'notes' && typeof part.value === 'string') {
          notes = part.value;
        }
      }
      if (!bytes) throw new HttpError(400, 'empty_file');

      try {
        const published = await publishRelease(dir, {
          channel,
          bytes,
          fileName,
          notes: channel === 'release' ? notes : undefined,
        });
        return reply.status(201).send({
          versionCode: published.versionCode,
          versionName: published.versionName,
          channel: published.channel,
          file: published.file,
          sha256: published.sha256,
          size: published.size,
          abis: published.abis,
        });
      } catch (e) {
        if (e instanceof PublishError) throw new HttpError(e.status, e.code);
        throw e;
      }
    },
  );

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

  /**
   * 1.19.2: the per-device request quota, counted only after the signature verified. The key is
   * the authenticated device row's id — never the x-sf-device header, which is read before auth
   * and can be rotated for a fresh bucket (the bypass this fixes). A fixed one-minute window per
   * device; the map is swept when it grows, so a flood of device ids cannot grow it without bound.
   */
  const deviceWindows = new Map<string, { start: number; count: number }>();
  function checkDeviceQuota(deviceId: string) {
    const max = deps.rateLimitPerMinute ?? 240;
    const t = now();
    let w = deviceWindows.get(deviceId);
    if (!w || t - w.start >= 60_000) {
      w = { start: t, count: 0 };
      deviceWindows.set(deviceId, w);
    }
    w.count += 1;
    if (w.count > max) throw new HttpError(429, 'rate_limited');
    if (deviceWindows.size > 10_000) {
      for (const [id, e] of deviceWindows) if (t - e.start >= 60_000) deviceWindows.delete(id);
    }
  }

  async function auth(req: FastifyRequest): Promise<DeviceRow> {
    const id = req.headers['x-sf-device'];
    const device = typeof id === 'string' ? await store.getDevice(id) : null;
    if (!device) throw new HttpError(401, 'unknown_device');
    await checkSignature(req, device.ed25519Public);
    checkDeviceQuota(device.id);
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
   * internet. 1.19.2: and only with the operator token — the missing cf-connecting-ip header was
   * never authentication.
   */
  app.get('/health/deep', { config: { rateLimit: false } }, async (req, reply) => {
    if (req.headers['cf-connecting-ip']) return reply.code(404).send({ error: 'not_found' });
    await requireOperator(req);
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
  // 1.19.2: and only with the operator token — a Prometheus scraper sends it as a Bearer
  // credential (authorization in the scrape config).
  app.get('/metrics', { config: { rateLimit: false } }, async (req, reply) => {
    if (req.headers['cf-connecting-ip']) return reply.code(404).send({ error: 'not_found' });
    await requireOperator(req);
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
          // Its own bucket (groupId), so the two counters cannot consume each other. Keyed by
          // clientKey like the global net (1.19.2: the x-sf-device header is client-forged); the
          // device itself is metered after auth in auth().
          groupId: 'detections',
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

  // Read on the server only (like /metrics): nothing that came through Cloudflare, and 1.19.2
  // only with the operator token — the per-phone rows are not for the internet either.
  app.get<{ Querystring: { days?: string; app?: string; format?: string } }>(
    '/debug/detections/summary',
    async (req, reply) => {
      if (!deps.detections || req.headers['cf-connecting-ip']) return reply.code(404).send({ error: 'not_found' });
      await requireOperator(req);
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
  // 1.19.2: registration is open by design (proof of possession only), so the anonymous-DoS guard
  // is a strict per-client limit: keypairs are free, addresses are not. The key is clientKey
  // (inherited), never the x-sf-device header.
  app.post(
    '/devices',
    { config: { rateLimit: { max: deps.deviceRegistrationsPerMinute ?? LIMITS.deviceRegistrationsPerMinute, timeWindow: '1 minute' } } },
    async (req, reply) => {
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
      // The signature verified, so the id is authenticated now: the per-device quota applies too.
      checkDeviceQuota(id);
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
    },
  );

  app.put<{ Params: { id: string } }>('/devices/:id/push-token', async (req, reply) => {
    const device = await auth(req);
    if (device.id !== req.params.id) throw new HttpError(403, 'forbidden');
    const body = parse(z.object({ pushToken: z.string().max(512).nullable() }), req.body);
    await store.setPushToken(device.id, body.pushToken);
    return reply.status(204).send();
  });

  // GDPR erasure: the device row, push token, nonces, memberships, empty families, and the sender
  // and content of what it sent (docs/GDPR_DELETION.md). Messages first: if the second step fails,
  // the device can still sign a retry.
  app.delete<{ Params: { id: string } }>('/devices/:id', async (req, reply) => {
    const device = await auth(req);
    if (device.id !== req.params.id) throw new HttpError(403, 'forbidden');
    await store.anonymizeDeviceMessages(device.id);
    await store.deleteDevice(device.id);
    return reply.status(204).send();
  });

  // --- pairing ---
  const pairingLimit = { config: { rateLimit: { max: LIMITS.pairingPerMinute, timeWindow: '1 minute' } } };

  /** 1.11.0: a child device locked out after too many wrong PINs (docs/PAIRING_PROTOCOL.md §3a). */
  async function assertNotPinLocked(childDeviceId: string) {
    const lock = await store.getPinLock(childDeviceId);
    if (lock && lock.lockedUntil > now()) {
      throw new HttpError(429, 'pin_locked', { retryAfter: Math.ceil((lock.lockedUntil - now()) / 1000), attemptsLeft: 0 });
    }
  }

  app.post('/pairing', pairingLimit, async (req, reply) => {
    const child = await auth(req);
    // 1.11.0: the child's phone sends the family PIN check with the session. Absent = a 2.14.x
    // child, which still asks for the PIN on its own screen (accepted until requirePinPairing).
    const body = parse(
      z.object({
        pin: z
          .object({
            salt: z.string().regex(/^[A-Za-z0-9_-]{22,86}$/, '16-64 byte salt'),
            iter: z.number().int().min(LIMITS.pinMinIterations).max(LIMITS.pinMaxIterations),
            verifier: b64uKey,
          })
          .strict()
          .optional(),
      }),
      req.body ?? {},
    );
    if (!body.pin && deps.requirePinPairing) throw new HttpError(426, 'app_update_required');
    await assertNotPinLocked(child.id);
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
      pinSalt: body.pin?.salt ?? null,
      pinIter: body.pin?.iter ?? null,
      pinVerifier: body.pin?.verifier ?? null,
      pinAttempts: 0,
      pinConfirm: null,
    });
    // `pinCheck` tells a 2.15.0+ child that this relay stored and will enforce its PIN check: an
    // older relay ignores the body and never says so, and the child refuses to show the QR code.
    return reply.status(201).send({ sid, code, expiresAt, childFamilyId, pinCheck: body.pin != null });
  });

  /** The families of a parent's phone; a child's phone never becomes a parent. */
  async function familiesOfParent(deviceId: string) {
    const families = await store.familiesOf(deviceId);
    if (families.some((f) => f.role !== 'PARENT')) throw new HttpError(403, 'not_parent');
    return families.map((f) => f.familyId);
  }
  function assertRoomForFamily(familyIds: string[], familyId: string) {
    if (!familyIds.includes(familyId) && familyIds.length >= LIMITS.familiesPerParent) {
      throw new HttpError(409, 'too_many_children', { max: LIMITS.familiesPerParent });
    }
  }

  async function livePairing(sid: string) {
    const p = await store.getPairing(sid);
    if (!p || p.expiresAt <= now()) throw new HttpError(404, 'pairing_not_found');
    return p;
  }

  /**
   * The 6-digit code from the QR; wrong codes count against the session as before. Guesses sent in
   * parallel all see the same row, so a right one counts only if the session has tries left after
   * the comparison; past the last try a right and a wrong code get the same answer.
   */
  async function checkCode(p: { sid: string; codeHash: string }, code: string) {
    const expected = Buffer.from(p.codeHash, 'hex');
    const given = Buffer.from(codeHash(p.sid, code), 'hex');
    if (!timingSafeEqual(expected, given)) {
      pairings.inc({ step: 'claim', result: 'wrong_code' });
      const attempts = await store.countPairingTry(p.sid, 'attempts');
      if (attempts === null || attempts > LIMITS.pairingMaxAttempts) throw new HttpError(404, 'pairing_not_found');
      if (attempts === LIMITS.pairingMaxAttempts) await store.deletePairing(p.sid);
      throw new HttpError(403, 'wrong_code');
    }
    if ((await livePairing(p.sid)).attempts >= LIMITS.pairingMaxAttempts) throw new HttpError(404, 'pairing_not_found');
  }

  /**
   * 1.11.0: step 1 for a 2.15.0+ parent. Checks the code and hands out what the parent needs to
   * turn the typed PIN into a proof (the child's PBKDF2 salt and rounds; useless without the QR
   * secret) and how many PIN attempts are left. Nothing is claimed yet.
   */
  app.post<{ Params: { sid: string } }>('/pairing/:sid/pin-params', pairingLimit, async (req, reply) => {
    const parent = await auth(req);
    const body = parse(z.object({ code: z.string().regex(/^\d{6}$/) }), req.body);
    const p = await livePairing(req.params.sid);
    if (p.status !== 'open') throw new HttpError(409, 'already_claimed');
    if (p.childDeviceId === parent.id) throw new HttpError(400, 'self_pairing');
    await checkCode(p, body.code);
    if (!p.pinVerifier || !p.pinSalt || !p.pinIter) throw new HttpError(409, 'child_app_too_old');
    await assertNotPinLocked(p.childDeviceId);
    return reply.send({
      salt: p.pinSalt,
      iter: p.pinIter,
      attemptsLeft: LIMITS.pinMaxAttempts - p.pinAttempts,
      childHasFamily: p.childFamilyId != null,
      // 1.14.0: this relay honours `newFamily` at claim. A multi-child parent app that already has
      // a family refuses to claim without it: an older relay would put the new child into the
      // existing family, next to its sibling.
      separateFamilies: true,
    });
  });

  app.post<{ Params: { sid: string } }>('/pairing/:sid/claim', pairingLimit, async (req, reply) => {
    const parent = await auth(req);
    const body = parse(
      z.object({
        code: z.string().regex(/^\d{6}$/),
        wrappedFamilyKey: b64uBlob.optional(),
        pinProof: b64uKey.optional(),
        pinConfirm: b64uKey.optional(),
        // 1.14.0: a multi-child parent app; this child gets its own family (and family key).
        newFamily: z.boolean().optional(),
      }),
      req.body,
    );
    const p = await livePairing(req.params.sid);
    if (p.status !== 'open') throw new HttpError(409, 'already_claimed');
    if (p.childDeviceId === parent.id) throw new HttpError(400, 'self_pairing');
    await checkCode(p, body.code);

    // 1.11.0: the family PIN. A session that carries a verifier can only be claimed with the
    // matching proof; a parent app that does not send one (2.14.x) is refused, never let through.
    const pinChecked = p.pinVerifier != null;
    if (pinChecked) {
      await assertNotPinLocked(p.childDeviceId);
      if (!body.pinProof || !body.pinConfirm) throw new HttpError(426, 'pin_required');
    } else if (body.pinProof) {
      // A 2.15.0 parent never sends a proof for a session without a verifier (it refuses the QR
      // code first); answering clearly keeps a confused client from believing the PIN was checked.
      throw new HttpError(409, 'child_app_too_old');
    }

    // 1.14.0: one family per child. A parent device may be in several families, a child in one.
    // Decided before the proof is checked, so a claim that cannot succeed costs no PIN try.
    const parentFamilyIds = await familiesOfParent(parent.id);
    let familyId: string;
    if (body.newFamily) {
      // A 1.14.0+ parent app never pulls this child into a sibling's family.
      if (p.childFamilyId) {
        // The child already has a family (a second parent, or the same parent again): join it
        // with the key the child supplies.
        if (body.wrappedFamilyKey) throw new HttpError(400, 'child_supplies_key');
        familyId = p.childFamilyId;
      } else {
        if (!body.wrappedFamilyKey) throw new HttpError(400, 'wrapped_key_required');
        familyId = `f_${b64u.encode(randomBytes(12))}`;
      }
      assertRoomForFamily(parentFamilyIds, familyId);
    } else {
      // An older parent app: exactly the old behaviour while the parent is in at most one family.
      if (parentFamilyIds.length > 1) throw new HttpError(409, 'family_required');
      const parentFamily = parentFamilyIds[0] ?? null;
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
      }
    }

    if (pinChecked) {
      // The try is taken before the proof is looked at: parallel requests each get their own number,
      // and past the last one nobody learns whether the PIN was right.
      const used = await store.countPairingTry(p.sid, 'pinAttempts');
      if (used === null || used > LIMITS.pinMaxAttempts) {
        await assertNotPinLocked(p.childDeviceId);
        if ((await livePairing(p.sid)).status !== 'open') throw new HttpError(409, 'already_claimed');
        throw new HttpError(404, 'pairing_not_found');
      }
      const expected = Buffer.from(p.pinVerifier!, 'base64url');
      const given = Buffer.from(body.pinProof!, 'base64url');
      if (expected.length !== given.length || !timingSafeEqual(expected, given)) {
        pairings.inc({ step: 'claim', result: 'wrong_pin' });
        const left = LIMITS.pinMaxAttempts - used;
        if (left > 0) throw new HttpError(403, 'wrong_pin', { attemptsLeft: left });
        // Out of attempts: the session dies and the child's phone is locked out of new ones for a
        // while, so trying again with a fresh QR code does not reset the count.
        const { lockedUntil } = await store.addPinLockout(p.childDeviceId, (n) => now() + pinLockoutMs(n));
        await store.deletePairing(p.sid);
        throw new HttpError(429, 'pin_locked', { retryAfter: Math.ceil((lockedUntil - now()) / 1000), attemptsLeft: 0 });
      }
    }

    // 1.19.2: the claim is atomic — the status='open' guard lives in the UPDATE itself, so two
    // parallel claims cannot both succeed. The family exists only in this row until the child
    // confirms: an abandoned pairing leaves nothing behind.
    const claimed = await store.claimPairing(p.sid, {
      status: 'claimed',
      parentDeviceId: parent.id,
      familyId,
      wrappedKeyFromParent: body.wrappedFamilyKey ?? null,
      pinConfirm: pinChecked ? body.pinConfirm! : null,
    });
    if (!claimed) throw new HttpError(409, 'already_claimed');
    if (pinChecked) await store.clearPinLock(p.childDeviceId);
    const child = await store.getDevice(p.childDeviceId);
    pairings.inc({ step: 'claim', result: 'ok' });
    return reply.send({
      familyId,
      childSuppliesKey: !body.wrappedFamilyKey,
      child: { deviceId: p.childDeviceId, x25519Public: child?.x25519Public, ed25519Public: child?.ed25519Public },
      // 1.11.0: a 2.15.0+ parent aborts unless the relay says it checked the PIN.
      pinVerified: pinChecked,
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
      // 1.11.0: the child checks the parent's PIN proof itself before it lets the user confirm.
      pinCheck: p.pinVerifier != null,
      pinConfirm: device.id === p.childDeviceId ? p.pinConfirm : null,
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
    // Again: a parent can hold several claimed sessions at once, and only confirmed ones count.
    assertRoomForFamily(await familiesOfParent(p.parentDeviceId), p.familyId);
    const t = now();
    await store.createFamily(p.familyId, t); // no-op when it exists (a second parent)
    // 1.19.2: a joining member starts at the family's newest cursor, not 0 — the mailbox's
    // history from before it joined is not its to download (the fetch clamps to this cursor).
    const joinedAtCursor = await store.maxCursor(p.familyId);
    await store.addMember({ familyId: p.familyId, deviceId: child.id, role: 'CHILD', ackCursor: joinedAtCursor, joinedAt: t });
    await store.addMember({ familyId: p.familyId, deviceId: p.parentDeviceId, role: 'PARENT', ackCursor: joinedAtCursor, joinedAt: t });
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
    const cases = deps.dispatcherCases;
    const rows = await Promise.all(
      members.map(async (m) => {
        const d = await store.getDevice(m.deviceId);
        return { deviceId: m.deviceId, role: m.role, x25519Public: d?.x25519Public, ed25519Public: d?.ed25519Public };
      }),
    );
    return {
      familyId: req.params.id,
      members: rows,
      // 1.23.0 (§12): the switch of this child, and which dispatcher this relay talks to.
      dispatcher: { available: !!cases, sharing: !!cases && (await store.dispatcherSharing(req.params.id)), ...(cases ? cases.publicInfo : {}) },
    };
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

  /**
   * 4.1.0 dispatcher demo (docs/PAIRING_PROTOCOL.md §11): a PARENT member adds a dispatcher
   * device to the family as a virtual member with role 'DISPATCHER'. The dispatcher then posts
   * E2E-encrypted envelopes (dispatcher_chat / dispatcher_status / witness_report_alert) through
   * the ordinary POST /families/:id/messages — the relay forwards them like any other member's
   * mail, sees only ciphertext, and the apps accept them because the sender is in the member
   * list. DEMO ONLY: the "dispatcher" is simulated, not a real emergency service.
   * 1.22.0: only the approved dispatcher device (this relay's own bridge) can be added; before,
   * any registered device could be made a family's dispatcher.
   */
  app.post<{ Params: { id: string } }>('/families/:id/dispatcher', async (req, reply) => {
    const device = await auth(req);
    const { me, members } = await requireMember(req.params.id, device.id);
    if (me.role !== 'PARENT') throw new HttpError(403, 'not_parent');
    const body = parse(z.object({ deviceId: z.string().min(1).max(128) }), req.body);
    const approved = deps.approvedDispatcherDeviceId?.();
    if (!approved) throw new HttpError(404, 'dispatcher_disabled');
    if (body.deviceId !== approved) throw new HttpError(403, 'dispatcher_not_approved');
    if (members.some((m) => m.role === 'DISPATCHER')) throw new HttpError(409, 'dispatcher_exists');
    // 1.23.0: with the §12 switch on, nobody needs the family key any more.
    if (await store.dispatcherSharing(req.params.id)) throw new HttpError(409, 'dispatcher_exists');
    const target = await store.getDevice(body.deviceId);
    if (!target) throw new HttpError(404, 'unknown_device');
    // 1.20.0: the dispatcher starts at the family's current cursor (like confirm/restore), so the
    // mailbox history from before the invite stays out of its reach even for a modified bridge.
    const joinedAtCursor = await store.maxCursor(req.params.id);
    await store.addMember({ familyId: req.params.id, deviceId: body.deviceId, role: 'DISPATCHER', ackCursor: joinedAtCursor, joinedAt: now() });
    return reply.status(201).send({ familyId: req.params.id, deviceId: body.deviceId, role: 'DISPATCHER' });
  });

  app.delete<{ Params: { id: string } }>('/families/:id/dispatcher', async (req, reply) => {
    const device = await auth(req);
    const { me, members } = await requireMember(req.params.id, device.id);
    if (me.role !== 'PARENT') throw new HttpError(403, 'not_parent');
    const dispatcher = members.find((m) => m.role === 'DISPATCHER');
    if (!dispatcher) throw new HttpError(404, 'not_member');
    await store.removeMember(req.params.id, dispatcher.deviceId);
    return reply.status(204).send();
  });

  /** §4: the envelope belongs to this family and this device, and its clock is plausible. */
  function checkEnvelope(env: Envelope, familyId: string, deviceId: string) {
    if (env.familyId !== familyId || env.sender !== deviceId) throw new HttpError(400, 'envelope_mismatch');
    // 1.7.0: a timestamp a day ahead is a broken clock; it would also outlive the 7-day mailbox logic.
    if (env.ts > now() + LIMITS.envelopeFutureMs) throw new HttpError(400, 'envelope_from_future');
    // 1.19.2: too far in the past is refused too (a clock stuck in 1970, an ancient replay). The
    // bound equals messageTtlMs: an envelope is sealed when the phone queues it, so one that was
    // offline sends an old ts on purpose — anything younger than the relay's own mailbox
    // retention must still be accepted.
    if (env.ts < now() - LIMITS.envelopePastMs) throw new HttpError(400, 'envelope_too_old');
  }

  /** Stores the envelope for the family and pushes everyone but the sender. Null = already stored. */
  async function deliver(familyId: string, senderId: string, env: Envelope): Promise<number | null> {
    const members = await store.members(familyId);
    if (members.length === 0) return null; // the family is gone; only the dispatcher can get here
    const envelopeJson = JSON.stringify(env);
    const cursor = await store.insertMessage({
      id: env.id,
      familyId,
      sender: senderId,
      envelope: envelopeJson,
      expiresAt: now() + LIMITS.messageTtlMs,
    });
    if (cursor == null) return null;
    relayed.inc();
    // Push after answering: a slow or failing FCM call must not hold up the sender's sync round.
    const payload = pushPayloadFor(familyId, cursor, envelopeJson);
    void Promise.all(
      members.filter((m) => m.deviceId !== senderId).map(async (m) => {
        const target = await store.getDevice(m.deviceId);
        if (!target) return;
        const result = await push.send(target, payload);
        pushes.inc({ platform: target.platform, result });
        if (result === 'invalid_token') await store.setPushToken(target.id, null);
      }),
    ).catch((e: Error) => app.log.error({ err: e.message }, 'push failed'));
    return cursor;
  }

  registerDispatcherCaseRoutes(app, {
    store,
    cases: deps.dispatcherCases,
    auth,
    requireMember,
    envelopeSchema,
    checkEnvelope,
    deliver,
    async removeInvitedDispatcher(familyId, deviceId) {
      await store.removeMember(familyId, deviceId);
      await deps.dispatcherBridge?.removeFamily(familyId); // deletes its copy of the family key
    },
  });

  app.post<{ Params: { id: string } }>('/families/:id/messages', async (req, reply) => {
    const device = await auth(req);
    await requireMember(req.params.id, device.id);
    // 1.19.2: the cap is measured on the raw request body in bytes, not on the re-serialized
    // JSON — stringify normalizes (whitespace, escapes, key order), so an over-cap body could
    // shrink under the limit. Checked before the schema parse so an over-cap body always gets
    // this 413 + limit answer. The JSON parser keeps the raw bytes (the signature covers them);
    // if they are somehow absent, Fastify's bodyLimit still bounds the request.
    const rawBytes = req.rawBody?.length ?? 0;
    if (rawBytes > LIMITS.envelopeBytes) {
      // The size only (the body is encrypted), and the limit in the answer so a client can shrink
      // what it sends instead of losing it.
      req.log.info({ bytes: rawBytes, limit: LIMITS.envelopeBytes }, 'envelope too large');
      throw new HttpError(413, 'too_large', { limit: LIMITS.envelopeBytes });
    }
    const env = parse(envelopeSchema, req.body);
    checkEnvelope(env, req.params.id, device.id);
    const envelopeJson = JSON.stringify(env);
    // 1.19.2: bytes, not characters — the cap is a byte budget (the body limit counts bytes too).
    // Secondary check after schema parse; the authoritative raw-body check is above (pre-parse).
    const envelopeJsonBytes = Buffer.byteLength(envelopeJson, 'utf8');
    if (envelopeJsonBytes > LIMITS.envelopeBytes) {
      // 1.19.1: the size only (the body is encrypted), and the limit in the answer so a client can
      // shrink what it sends instead of losing it.
      req.log.info({ bytes: envelopeJsonBytes, limit: LIMITS.envelopeBytes }, 'envelope too large');
      throw new HttpError(413, 'too_large', { limit: LIMITS.envelopeBytes });
    }

    const cursor = await deliver(env.familyId, device.id, env);
    if (cursor == null) return reply.status(200).send({ duplicate: true });
    return reply.status(201).send({ cursor });
  });

  app.get<{ Params: { id: string }; Querystring: { since?: string; limit?: string } }>(
    '/families/:id/messages',
    async (req) => {
      const device = await auth(req);
      const { me } = await requireMember(req.params.id, device.id);
      const q = parse(
        z.object({
          since: z.coerce.number().int().nonnegative().default(0),
          limit: z.coerce.number().int().min(1).max(LIMITS.fetchLimit).default(100),
        }),
        req.query,
      );
      // 1.19.2: never fetch below the member's own ack cursor. A phone that joined late starts at
      // the family's cursor at join time (see confirm/restore), so the mailbox's history before
      // it joined stays out of reach even for a client that asks since=0; and what it already
      // acked is gone anyway (the purge deletes it once every recipient acked).
      let since = Math.max(q.since, me.ackCursor);
      let rows = await store.messagesSince(req.params.id, device.id, since, q.limit);
      // An erased device's messages have no content left (anonymizeDeviceMessages). The apps take
      // their next cursor from the messages they get, so a page of nothing but erased ones would
      // stop them there for good: go on to the next page instead.
      const hasContent = (r: { envelope: string }) => r.envelope !== '';
      while (rows.length === q.limit && !rows.some(hasContent)) {
        since = rows.at(-1)!.cursor;
        rows = await store.messagesSince(req.params.id, device.id, since, q.limit);
      }
      return {
        messages: rows.filter(hasContent).map((r) => ({ cursor: r.cursor, envelope: JSON.parse(r.envelope) })),
        next: rows.at(-1)?.cursor ?? since,
        // 1.7.0: a full page means there may be more; older apps ignore the field.
        more: rows.length === q.limit,
      };
    },
  );

  app.post<{ Params: { id: string } }>('/families/:id/messages/ack', async (req, reply) => {
    const device = await auth(req);
    await requireMember(req.params.id, device.id);
    const body = parse(z.object({ cursor: z.number().int().nonnegative() }), req.body);
    // 1.19.2: clamp to the family's newest cursor. Acking beyond it would mark messages the
    // client never saw as read, and the purge would then delete them unread for everyone.
    const max = await store.maxCursor(req.params.id);
    await store.setAckCursor(req.params.id, device.id, Math.min(body.cursor, max));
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

  // 1.14.0: the parent removed this child on its phone; another parent may still be in the family,
  // so the family (and its other backups) stay. No membership needed: the phone may have left already.
  app.delete<{ Params: { familyId: string } }>('/accounts/backups/:familyId', async (req, reply) => {
    if (!deps.google) throw new HttpError(404, 'accounts_disabled');
    const device = await auth(req);
    const accountId = await requireAccount(device.id);
    await store.deleteBackup(accountId, req.params.familyId);
    return reply.status(204).send();
  });

  app.post('/accounts/restore', async (req, reply) => {
    if (!deps.google) throw new HttpError(404, 'accounts_disabled');
    const device = await auth(req);
    const accountId = await requireAccount(device.id);
    const body = parse(
      z.object({
        familyId: z.string().min(1).max(64),
        proof: b64uKey,
        // 1.14.0: a multi-child parent app restoring one of several families onto this phone.
        addFamily: z.boolean().optional(),
      }),
      req.body,
    );
    const backup = (await store.backups(accountId)).find((b) => b.familyId === body.familyId);
    if (!backup) throw new HttpError(404, 'no_backup');
    const expected = Buffer.from(backup.verifier, 'base64url');
    const given = sha256(Buffer.from(body.proof, 'base64url'));
    if (expected.length !== given.length || !timingSafeEqual(expected, given)) throw new HttpError(403, 'wrong_proof');
    const current = await store.familiesOf(device.id);
    const elsewhere = current.filter((f) => f.familyId !== body.familyId);
    if (elsewhere.length > 0) {
      // A child's phone never becomes a parent; an older app keeps its one-family rule.
      if (!body.addFamily || current.some((f) => f.role !== 'PARENT')) throw new HttpError(409, 'different_families');
      if (elsewhere.length >= LIMITS.familiesPerParent) throw new HttpError(409, 'too_many_children', { max: LIMITS.familiesPerParent });
    }
    // 1.19.2: the restored phone joins at the family's newest cursor, not 0 (same join rule as
    // pairing confirm): the mailbox's earlier history is not downloaded onto the new phone.
    const joinedAtCursor = await store.maxCursor(body.familyId);
    await store.addMember({ familyId: body.familyId, deviceId: device.id, role: 'PARENT', ackCursor: joinedAtCursor, joinedAt: now() });
    // The new phone replaces this account's old phone(s) in the family: a lost phone loses access.
    // Only after it joined: a family without members is deleted, and this backup with it.
    const mine = new Set(await store.accountDevices(accountId));
    for (const m of await store.members(body.familyId)) {
      if (m.deviceId !== device.id && m.role === 'PARENT' && mine.has(m.deviceId)) await store.removeMember(body.familyId, m.deviceId);
    }
    return reply.send({ familyId: body.familyId });
  });

  app.delete('/accounts/me', async (req, reply) => {
    if (!deps.google) throw new HttpError(404, 'accounts_disabled');
    const device = await auth(req);
    const accountId = await store.accountOf(device.id);
    if (accountId) await store.deleteAccount(accountId);
    return reply.status(204).send();
  });

  // =========================================================================================
  // DISPATCHER SYSTEM (demo competition) — separate block, do not mix with other agents' routes
  // =========================================================================================
  // The dispatcher sees SOS incidents on a map, receives witness reports with photos, chats, and
  // dispatches simulated units (police, ambulance). NOT a real police integration — demo only.
  // These endpoints are separate from the E2E wire protocol: the relay never sees plaintext
  // family messages. Dispatcher incidents are reported through POST /api/dispatcher/incidents/report.

  const WITNESS_PHOTO_MAX_BYTES = 10 * 1024 * 1024; // 10 MB
  const WITNESS_DESCRIPTION_MAX = 500;
  const CHAT_MESSAGE_MAX = 500;

  const { requireDispatcher, audit, auditView } = registerDispatcherAccess(app, {
    store,
    now,
    accounts: deps.dispatcherAccounts,
    demoToken: deps.dispatcherToken,
    gate: dispatcherGate,
    requireAdmin,
    clientKey,
    dashboardHost: dispatcherHosts[0],
    adminCsp: ADMIN_CSP,
  });

  /** Dashboard → family notices through the bridge; never lets a hook failure fail the request. */
  const hooks = deps.dispatcherHooks;
  function notifyFamily(fn: (h: DispatcherDashboardHooks) => void) {
    if (!hooks) return;
    try {
      fn(hooks);
    } catch (e) {
      app.log.warn({ err: (e as Error).message }, 'dispatcher hook failed');
    }
  }

  /**
   * 1.23.0: a new case is open to every organization; once one takes it, only that one sees it.
   * `act` (answering, closing) needs the case to be taken by the caller's organization.
   */
  async function incidentFor(req: FastifyRequest, id: string, mode: 'view' | 'act') {
    const who = await requireDispatcher(req);
    const incident = await store.getDispatcherIncident(id);
    if (!incident) throw new HttpError(404, 'incident_not_found');
    if (incident.organization !== null && incident.organization !== who.organization) {
      throw new HttpError(403, 'case_taken', { organization: incident.organization });
    }
    if (mode === 'act') {
      if (incident.status !== 'active') throw new HttpError(409, 'case_closed');
      if (incident.organization === null) throw new HttpError(409, 'case_not_taken');
    }
    return { who, incident };
  }
  /** Changes a case its organization holds; if it was closed or taken over since the check, says so. */
  async function updateTaken(req: FastifyRequest, incident: DispatcherIncidentRow, organization: string, patch: Partial<DispatcherIncidentRow>) {
    const updated = await store.updateTakenDispatcherIncident(incident.id, organization, patch);
    if (updated) return updated;
    await incidentFor(req, incident.id, 'act'); // throws what it is now
    throw new HttpError(409, 'case_not_taken');
  }
  const isCase = (i: DispatcherIncidentRow) => i.createdBy !== null;
  const incidentView = (r: DispatcherIncidentRow) => ({
    id: r.id,
    familyId: r.familyId,
    childName: r.childName,
    lat: r.lat,
    lon: r.lon,
    accuracy: r.accuracy,
    locatedAt: r.locatedAt,
    timestamp: r.createdAt,
    status: r.status,
    severity: r.severity,
    organization: r.organization,
    takenAt: r.takenAt,
    closeReason: r.closeReason,
    closeNote: r.closeNote,
    closedAt: r.status === 'resolved' ? r.updatedAt : null,
    familyEndedAt: r.familyEndedAt,
    // False once the parent withdrew the consent: nobody at the family can be written to.
    familyReachable: !isCase(r) || r.sealedCaseKey !== null,
  });

  if (deps.dispatcherBridge !== undefined) {
    registerDispatcherBridgeRoutes(app, { store, requireDispatcher, audit, bridge: deps.dispatcherBridge });
  }

  const witnessPhotosDir =
    deps.witnessPhotosDir ?? join(dirname(fileURLToPath(import.meta.url)), '..', '..', 'data', 'witness-photos');
  const witnessPhotos = new WitnessPhotos(witnessPhotosDir, {
    maxBytes: deps.witnessPhotosMaxBytes ?? LIMITS.witnessPhotosMaxBytes,
    minFreeBytes: Number(process.env.SF_MIN_FREE_BYTES) || LIMITS.minFreeBytes,
  });
  const insufficientStorage = (e: unknown): never => {
    if (!(e instanceof WitnessStorageFullError)) throw e;
    app.log.warn({ reason: e.message }, 'witness upload refused');
    throw new HttpError(507, 'insufficient_storage');
  };
  // Exposed for start-server.ts, which runs the purge loop.
  app.decorate('purgeWitnessReports', (before: number) => witnessPhotos.purge(store, before));

  // --- SOS incident reporting (demo ingestion: the simulator or child app reports metadata here) ---

  app.post(
    '/api/dispatcher/incidents/report',
    {
      config: {
        rateLimit: { max: 30, timeWindow: '1 minute', groupId: 'dispatcher-report', keyGenerator: (req: FastifyRequest) => clientKey(req) },
      },
    },
    async (req, reply) => {
      // 1.20.0: never public. Family SOS reaches the dashboard through the encrypted bridge; this
      // manual ingestion is for the logged-in dispatcher only.
      const who = await requireDispatcher(req);
      const body = parse(
        z.object({
          familyId: z.string().min(1).max(64),
          childName: z.string().min(1).max(128),
          lat: z.number().min(-90).max(90),
          lon: z.number().min(-180).max(180),
          accuracy: z.number().nonnegative().optional(),
          severity: z.string().min(1).max(32).default('HIGH'),
        }),
        req.body,
      );
      const id = randomUUID();
      const t = now();
      await store.insertDispatcherIncident({
        id,
        familyId: body.familyId,
        childName: body.childName,
        lat: body.lat,
        lon: body.lon,
        accuracy: body.accuracy ?? null,
        severity: body.severity,
        status: 'active',
        createdAt: t,
        updatedAt: t,
      });
      await audit(who, 'incident_created', id);
      return reply.status(201).send({ ok: true, incidentId: id });
    },
  );

  // --- Dispatcher: list incidents ---

  app.get<{ Querystring: { status?: string } }>('/api/dispatcher/incidents', async (req) => {
    const who = await requireDispatcher(req);
    const q = parse(z.object({ status: z.enum(['active', 'resolved']).optional() }), req.query);
    const rows = await store.listDispatcherIncidents(q.status as DispatcherIncidentStatus | undefined);
    return {
      incidents: rows.flatMap((r): object[] => {
        if (r.organization === null || r.organization === who.organization) return [incidentView(r)];
        // Another organization's open case: only that it exists and who handles it.
        return r.status === 'active'
          ? [{ id: r.id, status: r.status, timestamp: r.createdAt, organization: r.organization, restricted: true }]
          : [];
      }),
    };
  });

  app.get<{ Params: { id: string } }>('/api/dispatcher/incidents/:id', async (req) => {
    const { who, incident } = await incidentFor(req, req.params.id, 'view');
    await auditView(req, who, 'incident_viewed', incident.id);
    const [chat, reports] = await Promise.all([
      store.listDispatcherChat(incident.id),
      store.listWitnessReports(incident.id),
    ]);
    return {
      incident: incidentView(incident),
      chat: chat.map((c) => ({
        id: c.id,
        senderType: c.senderType,
        senderName: c.senderName,
        message: c.message,
        createdAt: c.createdAt,
      })),
      witnessReports: reports.map((r) => ({
        id: r.id,
        lat: r.lat,
        lon: r.lon,
        description: r.description,
        // Under /api/dispatcher: the session cookie's Path, so an <img> sends it.
        photoUrl: `/api/dispatcher/witness/photo/${r.id}`,
        createdAt: r.createdAt,
      })),
    };
  });

  // --- Dispatcher: take, hand back, close (1.23.0) ---

  app.post<{ Params: { id: string } }>('/api/dispatcher/incidents/:id/take', async (req) => {
    const { who, incident } = await incidentFor(req, req.params.id, 'view');
    if (incident.status !== 'active') throw new HttpError(409, 'case_closed');
    if (incident.organization === who.organization) return { ok: true };
    if (!(await store.takeDispatcherIncident(incident.id, who.organization, now()))) throw new HttpError(409, 'case_taken');
    await audit(who, 'incident_taken', incident.id);
    if (isCase(incident)) await deps.dispatcherCases?.sendStatus((await store.getDispatcherIncident(incident.id))!, 'taken');
    return { ok: true };
  });

  app.post<{ Params: { id: string } }>('/api/dispatcher/incidents/:id/release', async (req) => {
    const { who, incident } = await incidentFor(req, req.params.id, 'act');
    const released = await updateTaken(req, incident, who.organization, { organization: null, takenAt: null, updatedAt: now() });
    await audit(who, 'incident_released', incident.id);
    if (isCase(released)) await deps.dispatcherCases?.sendStatus(released, 'received');
    return { ok: true };
  });

  app.post<{ Params: { id: string } }>('/api/dispatcher/incidents/:id/resolve', async (req) => {
    const { who, incident } = await incidentFor(req, req.params.id, 'act');
    const body = parse(z.object({ reason: z.enum(DISPATCHER_CLOSE_REASONS), note: z.string().max(500).optional() }), req.body);
    const resolved = await updateTaken(req, incident, who.organization, {
      status: 'resolved', closeReason: body.reason, closeNote: cleanText(body.note, CLOSE_NOTE_MAX), updatedAt: now(),
    });
    await audit(who, 'incident_resolved', incident.id);
    if (isCase(resolved)) await deps.dispatcherCases?.sendStatus(resolved, 'closed');
    else notifyFamily((h) => h.resolvedByDispatcher(resolved));
    return { ok: true };
  });

  // --- Witness report (public, rate-limited) ---

  app.post(
    '/api/witness/report',
    {
      bodyLimit: WITNESS_PHOTO_MAX_BYTES + 64 * 1024, // photo + form fields
      config: {
        rateLimit: { max: 5, timeWindow: '1 minute', groupId: 'witness-report', keyGenerator: (req: FastifyRequest) => clientKey(req) },
      },
    },
    async (req, reply) => {
      // 1.20.0: the public witness page exists only while the dispatcher demo is on.
      if (!dispatcherOn) throw new HttpError(404, 'dispatcher_disabled');
      if (!req.isMultipart()) throw new HttpError(400, 'not_multipart');
      // Before the body is read; save() checks again with the real size.
      await witnessPhotos.assertRoom().catch(insufficientStorage);

      let photoBytes: Buffer | null = null;
      let photoMime = '';
      let lat: number | null = null;
      let lon: number | null = null;
      let description: string | null = null;
      let incidentId: string | null = null;

      // The route is public: stop reading at the photo limit, not at the 300 MB shared one.
      for await (const part of req.parts({ limits: { fileSize: WITNESS_PHOTO_MAX_BYTES } })) {
        if (part.type === 'file') {
          if (part.fieldname !== 'photo') {
            part.file.resume();
            continue;
          }
          photoMime = part.mimetype;
          if (photoMime !== 'image/jpeg' && photoMime !== 'image/png') {
            throw new HttpError(400, 'invalid_photo_type');
          }
          photoBytes = await part.toBuffer().catch((err: unknown) => {
            if ((err as { code?: string }).code === 'FST_REQ_FILE_TOO_LARGE') {
              throw new HttpError(413, 'photo_too_large');
            }
            throw err;
          });
        } else if (part.fieldname === 'lat') {
          lat = Number(part.value);
        } else if (part.fieldname === 'lon') {
          lon = Number(part.value);
        } else if (part.fieldname === 'description') {
          description = typeof part.value === 'string' ? part.value.slice(0, WITNESS_DESCRIPTION_MAX) : null;
        } else if (part.fieldname === 'incidentId') {
          incidentId = typeof part.value === 'string' && part.value ? part.value : null;
        }
      }

      if (!photoBytes || photoBytes.length === 0) throw new HttpError(400, 'photo_required');
      if (photoBytes.length > WITNESS_PHOTO_MAX_BYTES) throw new HttpError(413, 'photo_too_large');
      if (lat === null || isNaN(lat) || lat < -90 || lat > 90) throw new HttpError(400, 'invalid_lat');
      if (lon === null || isNaN(lon) || lon < -180 || lon > 180) throw new HttpError(400, 'invalid_lon');

      // Only for an open case: the page needs its link, and without this anyone could fill the
      // photo cap with reports nobody sees.
      const linked = incidentId ? await store.getDispatcherIncident(incidentId) : null;
      if (!linked || linked.status !== 'active') throw new HttpError(404, 'incident_not_found');

      const reportId = randomUUID();
      const ext = photoMime === 'image/png' ? 'png' : 'jpg';
      const photoPath = await witnessPhotos.save(`${reportId}.${ext}`, photoBytes).catch(insufficientStorage);

      await store.insertWitnessReport({
        id: reportId,
        incidentId,
        lat,
        lon,
        description,
        photoPath,
        photoMime,
        createdAt: now(),
      });
      const at = now();
      const report = { hasPhoto: true, lat: lat as number, lon: lon as number, atMillis: at };
      if (isCase(linked)) {
        await deps.dispatcherCases?.sendEvent(linked, {
          kind: 'witness', familyId: linked.familyId, incidentId: linked.id, reportId, description: description ?? undefined, ...report,
        });
      } else notifyFamily((h) => h.witnessReport(linked, { id: reportId, description, ...report }));

      return reply.status(201).send({ ok: true, reportId });
    },
  );

  // --- Witness photo serving (dispatcher session only) ---

  // Two paths, one handler: the session cookie is scoped to Path=/api/dispatcher, so the dashboard's
  // <img> tags use the /api/dispatcher/… one (the old path only works with an explicit Cookie header).
  const witnessPhoto = async (req: FastifyRequest<{ Params: { reportId: string } }>, reply: FastifyReply) => {
    await requireDispatcher(req);
    const report = await store.getWitnessReport(req.params.reportId);
    if (!report?.incidentId) throw new HttpError(404, 'report_not_found');
    const { who } = await incidentFor(req, report.incidentId, 'view');
    await auditView(req, who, 'photo_viewed', report.id);
    const { createReadStream } = await import('node:fs');
    const { stat } = await import('node:fs/promises');
    try {
      const st = await stat(report.photoPath);
      return reply
        .header('content-type', report.photoMime)
        .header('content-length', st.size)
        .header('cache-control', 'private, no-store')
        .send(createReadStream(report.photoPath));
    } catch {
      throw new HttpError(404, 'photo_not_found');
    }
  };
  app.get<{ Params: { reportId: string } }>('/api/dispatcher/witness/photo/:reportId', witnessPhoto);
  app.get<{ Params: { reportId: string } }>('/api/witness/photo/:reportId', witnessPhoto);

  // --- Chat: dispatcher sends to incident thread ---

  app.post<{ Params: { id: string }; Body: { message?: unknown; senderName?: unknown } }>(
    '/api/dispatcher/incidents/:id/chat',
    async (req, reply) => {
      const { who, incident } = await incidentFor(req, req.params.id, 'act');
      // The sender is the signed-in organization, never a name from the request (1.22.0).
      const senderName = who.organization;
      const body = parse(
        z.object({
          message: z.string().min(1).max(CHAT_MESSAGE_MAX),
          // Set = a reply to one witness: it lands in that witness's thread and never reaches the
          // family. Unset = a message to the family, which no witness can read.
          reportId: z.string().min(1).max(64).optional(),
        }),
        req.body,
      );
      if (body.reportId) {
        const report = await store.getWitnessReport(body.reportId);
        if (!report || report.incidentId !== incident.id) throw new HttpError(404, 'report_not_found');
      } else if (isCase(incident) && !incident.sealedCaseKey) {
        throw new HttpError(409, 'family_unreachable');
      }
      const id = randomUUID();
      const at = now();
      await store.insertDispatcherChat({
        id,
        incidentId: incident.id,
        reportId: body.reportId ?? null,
        senderType: 'dispatcher',
        senderName,
        message: body.message,
        createdAt: at,
      });
      await audit(who, 'chat_sent', incident.id);
      await store.updateDispatcherIncident(incident.id, { updatedAt: at });
      if (!body.reportId) {
        const chat = { id, senderName, message: body.message, atMillis: at };
        if (isCase(incident)) await deps.dispatcherCases?.sendEvent(incident, { kind: 'chat', familyId: incident.familyId, incidentId: incident.id, ...chat });
        else notifyFamily((h) => h.dispatcherChat(incident, chat));
      }
      return reply.status(201).send({ ok: true, messageId: id });
    },
  );

  // --- Chat: dispatcher lists incident thread ---

  app.get<{ Params: { id: string } }>('/api/dispatcher/incidents/:id/chat', async (req) => {
    const { who, incident } = await incidentFor(req, req.params.id, 'view');
    await auditView(req, who, 'incident_viewed', incident.id);
    const rows = await store.listDispatcherChat(incident.id);
    return {
      messages: rows.map((c) => ({
        id: c.id,
        reportId: c.reportId,
        senderType: c.senderType,
        senderName: c.senderName,
        message: c.message,
        createdAt: c.createdAt,
      })),
    };
  });

  // --- Chat: witness sends to their report thread (public, rate-limited) ---

  app.post<{ Params: { reportId: string }; Body: { message?: unknown; senderName?: unknown } }>(
    '/api/witness/chat/:reportId',
    {
      config: {
        rateLimit: { max: 10, timeWindow: '1 minute', groupId: 'witness-chat', keyGenerator: (req: FastifyRequest) => clientKey(req) },
      },
    },
    async (req, reply) => {
      if (!dispatcherOn) throw new HttpError(404, 'dispatcher_disabled');
      const report = await store.getWitnessReport(req.params.reportId);
      if (!report) throw new HttpError(404, 'report_not_found');
      const body = parse(
        z.object({
          message: z.string().min(1).max(CHAT_MESSAGE_MAX),
          senderName: z.string().min(1).max(64).default('Szemtanú'),
        }),
        req.body,
      );
      const id = randomUUID();
      await store.insertDispatcherChat({
        id,
        incidentId: report.incidentId,
        reportId: report.id,
        senderType: 'witness',
        senderName: body.senderName,
        message: body.message,
        createdAt: now(),
      });
      return reply.status(201).send({ ok: true, messageId: id });
    },
  );

  // --- Chat: witness reads their own report thread (public, rate-limited) ---

  app.get<{ Params: { reportId: string } }>(
    '/api/witness/chat/:reportId',
    {
      config: {
        // The page polls every 3 s: room for several witnesses behind one address.
        rateLimit: { max: 120, timeWindow: '1 minute', groupId: 'witness-chat-read', keyGenerator: (req: FastifyRequest) => clientKey(req) },
      },
    },
    async (req) => {
      if (!dispatcherOn) throw new HttpError(404, 'dispatcher_disabled');
      const report = await store.getWitnessReport(req.params.reportId);
      if (!report) throw new HttpError(404, 'report_not_found');
      const rows = await store.listWitnessChat(report.id);
      return {
        messages: rows.map((c) => ({
          id: c.id,
          senderType: c.senderType,
          senderName: c.senderName,
          message: c.message,
          createdAt: c.createdAt,
        })),
      };
    },
  );

  // Unit dispatch (police / ambulance) was removed on the owner's decision (2026-12-21): the
  // dashboard is a map + chat for families; it never sends or simulates units.

  // --- Demo incident generator ---

  app.post('/api/dispatcher/demo-incident', async (req, reply) => {
    const who = await requireDispatcher(req);
    const demo = createDemoIncident();
    const t = now();
    await store.insertDispatcherIncident({
      id: demo.id,
      familyId: `f_demo_${demo.city.toLowerCase()}`,
      childName: demo.childAlias,
      lat: demo.lat,
      lon: demo.lon,
      accuracy: 20,
      status: 'active',
      severity: 'HIGH',
      createdAt: t,
      updatedAt: t,
    });
    await audit(who, 'incident_created', demo.id);
    return reply.status(201).send({ ok: true, incident: demo });
  });

  // =========================================================================================
  // END DISPATCHER SYSTEM BLOCK
  // =========================================================================================

  return app;
}

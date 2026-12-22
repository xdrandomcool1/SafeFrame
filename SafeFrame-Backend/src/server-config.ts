import { readFileSync } from 'node:fs';
import { z } from 'zod';

/** Secrets may be passed inline or as a path (Docker secrets: `*_FILE`). */
function secret(name: string): string | undefined {
  const file = process.env[`${name}_FILE`];
  if (file) return readFileSync(file, 'utf8').trim();
  return process.env[name] || undefined;
}

const schema = z.object({
  port: z.coerce.number().int().default(8080),
  host: z.string().default('0.0.0.0'),
  databaseUrl: z.string().optional(),
  publicBaseUrl: z.string().url().optional(),
  /**
   * 1.19.2: X-Forwarded-For is never followed (`false`: req.ip is the socket address). `true` is
   * refused — it made Fastify take the leftmost XFF entry, which the client forges. The pre-auth
   * limiters key by cf-connecting-ip else req.ip (clientKey in http-routes.ts), so the Cloudflare
   * Tunnel deployment needs no proxy trust at all.
   */
  trustProxy: z
    .boolean()
    .default(false)
    .refine((v) => v === false, {
      message: 'TRUST_PROXY=true is refused since relay 1.19.2 (client-forged X-Forwarded-For); leave it unset',
    }),
  apns: z
    .object({
      teamId: z.string(),
      keyId: z.string(),
      privateKeyP8: z.string(),
      topic: z.string().default('com.childsafety.engine'),
      production: z.coerce.boolean().default(false),
    })
    .optional(),
  fcm: z.object({ serviceAccountJson: z.string() }).optional(),
  /** OAuth client ids whose Google ID tokens are accepted (web + iOS). Empty = no sign-in. */
  googleClientIds: z.array(z.string()).default([]),
  /** Directory with the Android update (`latest.json` + APK); unset = no self-update. */
  releasesDir: z.string().optional(),
  /** Directory for the detection log (threshold tuning); unset = off. */
  detectionsDir: z.string().optional(),
  /**
   * 1.19.2: requests per authenticated device per minute, counted after the signature verifies.
   * 1.19.1: 240 when unset (was 120): right after pairing a phone sends its settings, app list
   * and report and syncs after each, which reached 121 in one minute on 2026-12-20 and got 429s.
   * Before auth, a per-client flood net applies instead (LIMITS.ipFloodPerMinute in http-routes.ts).
   */
  rateLimitPerMinute: z.coerce.number().int().min(10).max(10_000).default(240),
  /** 1.8.0: the detection upload's own budget per device per minute; 12 when unset. */
  detectionsRatePerMinute: z.coerce.number().int().min(1).max(600).default(12),
  /**
   * 1.8.0: days of detection files to keep. Older files are gzipped after 2 days and deleted after
   * this many; 30 when unset, at least 2 so a running summary can still read today and yesterday.
   */
  detectionsRetentionDays: z.coerce.number().int().min(2).max(365).default(30),
  /**
   * 1.19.2: maximum detection-log bytes one device may append per UTC day; 50 MiB when unset.
   * Above the quota the upload is refused with 429, so one stuck phone cannot fill the disk.
   */
  detectionsDailyBytesPerDevice: z.coerce.number().int().min(1024).max(10 * 1024 * 1024 * 1024).default(50 * 1024 * 1024),
  /**
   * 1.9.0: the operator token for publishing a release from the website (docs/OPERATIONS_AND_DEPLOY_GUIDE.md
   * "Publishing from the website"). Unset = the upload endpoints answer 404, so a relay without it
   * behaves exactly as before.
   */
  adminToken: z.string().min(32).optional(),
  /**
   * 1.19.2: the operator token for the host-only ops endpoints (/health/deep, /metrics,
   * /debug/detections/summary), which used to trust only the absence of a cf-connecting-ip
   * header. Unset = they answer 404 (fail closed). Sent as `Authorization: Bearer …`.
   */
  operatorToken: z.string().min(32).optional(),
  /**
   * 1.11.0: refuse pairing sessions without the family PIN check (2.14.x child apps). Off until
   * every phone runs 2.15.0 (docs/PAIRING_PROTOCOL.md §3a "Migration").
   */
  requirePinPairing: z.boolean().default(false),
  /**
   * 1.12.0: hostnames that serve the telemetry page through Cloudflare (docs/OPERATIONS_AND_DEPLOY_GUIDE.md
   * "Telemetry page"). Comma-separated; `none` = host-only.
   */
  telemetryHosts: z.array(z.string()).default([]),
  /**
   * 1.12.0: the telemetry page's login password (docs/OPERATIONS_AND_DEPLOY_GUIDE.md "Telemetry page"). The operator
   * types it once and the relay hands back a signed, HttpOnly session cookie. Unset = the page is
   * disabled; it never falls back to a token in the browser.
   *
   * The floor was 8 (the owner's short choice, 2026-12-03); the 2026-12-21 security audit raised it
   * to 12: the session key is now PBKDF2+salt (telemetry-dashboard-api.ts), which slows offline
   * guessing but does not make a short password strong. Anything weaker than 12 is refused.
   */
  telemetryPassword: z.string().min(12).optional(),
  /**
   * The shared token of the local competition demo (scripts/demo-start.sh). 1.22.0: accepted only
   * with SF_DEMO_MODE=true and no database; a real relay uses named accounts
   * (docs/DISPATCHER_ACCESS.md) and ignores it.
   */
  dispatcherToken: z.string().min(16).optional(),
  /**
   * 1.22.0: the only hostnames the dispatcher dashboard answers on through Cloudflare,
   * comma-separated (SF_DISPATCHER_HOSTS). The first one is written into setup links. Empty = every
   * hostname of the relay.
   */
  dispatcherHosts: z.array(z.string()).default([]),
  /**
   * Hours a public witness report (photo, position, text, chat) is kept before it is deleted; 72
   * when unset, because web/witness.html promises that. Change the page together with this.
   */
  witnessRetentionHours: z.coerce.number().int().min(1).max(365 * 24).default(72),
  /** 1.23.0: days a dispatcher case is kept after its last change, with its chat; 30 when unset. */
  dispatcherRetentionDays: z.coerce.number().int().min(1).max(365).default(30),
  /** Total size of all stored witness photos in bytes; 1 GiB when unset. Above it uploads get 507. */
  witnessPhotosMaxBytes: z.coerce.number().int().min(1024 * 1024).default(1024 * 1024 * 1024),
});

/** The public telemetry hostname when SAFEFRAME_TELEMETRY_HOSTS is unset. */
export const DEFAULT_TELEMETRY_HOST = 'telemetria.csg.technology';

export type Config = z.infer<typeof schema>;

export function loadConfig(env = process.env): Config {
  const apnsKey = secret('APNS_PRIVATE_KEY');
  const fcmJson = secret('FCM_SERVICE_ACCOUNT_JSON');
  return schema.parse({
    port: env.PORT,
    host: env.HOST,
    databaseUrl: secret('DATABASE_URL'),
    publicBaseUrl: env.SAFEFRAME_API_BASE_URL,
    trustProxy: env.TRUST_PROXY === 'true' ? true : env.TRUST_PROXY === 'false' ? false : undefined,
    apns:
      apnsKey && env.APNS_TEAM_ID && env.APNS_KEY_ID
        ? {
            teamId: env.APNS_TEAM_ID,
            keyId: env.APNS_KEY_ID,
            privateKeyP8: apnsKey,
            topic: env.APNS_TOPIC,
            production: env.APNS_PRODUCTION === 'true',
          }
        : undefined,
    fcm: fcmJson ? { serviceAccountJson: fcmJson } : undefined,
    releasesDir: env.SAFEFRAME_RELEASES_DIR || undefined,
    detectionsDir: env.SAFEFRAME_DETECTIONS_DIR || undefined,
    rateLimitPerMinute: env.RATE_LIMIT_PER_MINUTE || undefined,
    detectionsRatePerMinute: env.SAFEFRAME_DETECTIONS_RATE_PER_MINUTE || undefined,
    detectionsRetentionDays: env.SAFEFRAME_DETECTIONS_RETENTION_DAYS || undefined,
    detectionsDailyBytesPerDevice: env.SAFEFRAME_DETECTIONS_DAILY_BYTES_PER_DEVICE || undefined,
    adminToken: secret('SAFEFRAME_ADMIN_TOKEN'),
    operatorToken: secret('SF_OPERATOR_TOKEN'),
    requirePinPairing: env.SAFEFRAME_REQUIRE_PIN_PAIRING === 'true',
    googleClientIds: (env.GOOGLE_CLIENT_IDS ?? '').split(',').map((s) => s.trim()).filter(Boolean),
    telemetryHosts: (env.SAFEFRAME_TELEMETRY_HOSTS ?? DEFAULT_TELEMETRY_HOST)
      .split(',')
      .map((s) => s.trim())
      .filter((s) => s && s !== 'none'),
    telemetryPassword: secret('SAFEFRAME_TELEMETRY_PASSWORD'),
    dispatcherToken: secret('SF_DISPATCHER_TOKEN'),
    dispatcherHosts: (env.SF_DISPATCHER_HOSTS ?? '').split(',').map((s) => s.trim()).filter(Boolean),
    dispatcherRetentionDays: env.SF_DISPATCHER_RETENTION_DAYS || undefined,
    witnessRetentionHours: env.SF_WITNESS_RETENTION_HOURS || undefined,
    witnessPhotosMaxBytes: env.SF_WITNESS_PHOTOS_MAX_BYTES || undefined,
  });
}

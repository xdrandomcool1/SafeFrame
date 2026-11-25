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
  trustProxy: z.coerce.boolean().default(true),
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
  /** 1.7.0: requests per device (or IP) per minute; 120 when unset. */
  rateLimitPerMinute: z.coerce.number().int().min(10).max(10_000).default(120),
});

export type Config = z.infer<typeof schema>;

export function loadConfig(env = process.env): Config {
  const apnsKey = secret('APNS_PRIVATE_KEY');
  const fcmJson = secret('FCM_SERVICE_ACCOUNT_JSON');
  return schema.parse({
    port: env.PORT,
    host: env.HOST,
    databaseUrl: secret('DATABASE_URL'),
    publicBaseUrl: env.SAFEFRAME_API_BASE_URL,
    trustProxy: env.TRUST_PROXY,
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
    googleClientIds: (env.GOOGLE_CLIENT_IDS ?? '').split(',').map((s) => s.trim()).filter(Boolean),
  });
}

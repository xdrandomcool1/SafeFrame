import { appendFile, readFile } from 'node:fs/promises';
import { join } from 'node:path';
import { z } from 'zod';
import { sha256 } from '../api/signature-crypto.js';

/**
 * Detector tuning without a new APK (docs/OPERATIONS_AND_DEPLOY_GUIDE.md "Remote config"): `config.json` in the
 * releases directory, served as `GET /app/android/config`. The app fetches it at most hourly and
 * clamps every value again (DetectionTuning.clamped), so even a compromised relay cannot switch the
 * protection off; the limits below only catch typos early. The per-class thresholds are never remote.
 */
export const remoteConfigSchema = z
  .object({
    /** Relay 1.7.0: a note for whoever edits the file ("why TikTok +0.25"); the app ignores it. */
    _comment: z.string().max(500).optional(),
    /** Added to the class threshold for boxes under smallBoxArea. App limit 0..0.3. */
    smallBoxBoost: z.number().min(0).max(0.3).optional(),
    /** Share of the screen under which a box is "small". App limit 0..0.02. */
    smallBoxArea: z.number().min(0).max(0.02).optional(),
    /** Share of the screen under which a box is "tiny". App limit 0..0.006. */
    tinyBoxArea: z.number().min(0).max(0.006).optional(),
    /** Least score for a tiny box. App limit 0..0.9. */
    tinyBoxMinScore: z.number().min(0).max(0.9).optional(),
    /** Least skin share in a box. App limit 0..0.4. */
    minSkin: z.number().min(0).max(0.4).optional(),
    /** Least skin share for male chest and belly. App limit 0..0.4. */
    minSkinTorso: z.number().min(0).max(0.4).optional(),
    /** Most tiles per frame. */
    tiles: z.union([z.literal(1), z.literal(2)]).optional(),
    /** App 2.6.0+: weak detections (under threshold + margin) need a second frame. App limit 0..0.3, 0 = off. */
    confirmMargin: z.number().min(0).max(0.3).optional(),
    /**
     * App 2.18.3+: how long (ms) a masked box stays under its own plate on a still screen without
     * the model seeing it again. App limit 0..120000, 0 = off (2.18.2 behaviour).
     */
    holdMaxMs: z.number().int().min(0).max(120_000).optional(),
    /** App 2.18.3+: luma difference around a held plate that ends the hold. App limit 2..32. */
    ringTolerance: z.number().int().min(2).max(32).optional(),
    /**
     * App 3.1.0+: skin share rule. 2 (default) = only confidently non-skin colour drops a box;
     * 1 = the 3.0.0 share (kill switch).
     */
    skinRule: z.union([z.literal(1), z.literal(2)]).optional(),
    /**
     * App 3.1.0+: earlier analysed frames that may confirm a weak detection. 2 (default) = "2 of the
     * last 3"; 1 = previous frame only, the 3.0.0 rule (kill switch).
     */
    confirmWindow: z.union([z.literal(1), z.literal(2)]).optional(),
    /**
     * Relay 1.18.0, app 3.5.0+: how the live screen is analysed. 0 (the app's default) = the 3.4.0
     * whole-screen tile path; 1 = the grid scheduler (one region of a 2 x 4 grid per slot,
     * hot-zone tracking), for canary phones. Older apps ignore the field.
     */
    scheduler: z.union([z.literal(0), z.literal(1)]).optional(),
    /**
     * Relay 1.19.0, app 3.6.2+: plates that follow a measured scroll. 1 (the app's default) = on;
     * 0 = scrolling handled as in app 3.6.1 (kill switch). Older apps ignore the field.
     */
    motion: z.union([z.literal(0), z.literal(1)]).optional(),
    /**
     * Relay 1.23.3, app 4.3.5+: a small square's hit needs the big square to see something there too.
     * 1 (the app's default) = on; 0 = the 4.3.4 rules (kill switch). Older apps ignore the field.
     */
    scaleCheck: z.union([z.literal(0), z.literal(1)]).optional(),
    /**
     * Relay 1.23.3, app 4.3.5+: a changed screen is analysed from the square with the most
     * skin-coloured content. 1 (the app's default) = on; 0 = the fixed order (kill switch).
     */
    skinFirst: z.union([z.literal(0), z.literal(1)]).optional(),
    /**
     * App 2.6.0+: per package, extra threshold per NudeNet class number ("0".."17"). Only raises
     * thresholds, at most 0.3; the app ignores bare genitalia/anus (4, 14, 6) and caps at 0.9.
     */
    apps: z
      .record(
        z.string().min(1).max(128),
        z.record(z.string().regex(/^(?:[0-9]|1[0-7])$/), z.number().min(0).max(0.3)),
      )
      .refine((a) => Object.keys(a).length <= 32, 'at most 32 apps')
      .optional(),
  })
  .strict();

export type RemoteConfig = z.infer<typeof remoteConfigSchema>;

export interface RemoteConfigSource {
  /** The config, or null when there is none or it does not validate. */
  get(): Promise<RemoteConfig | null>;
  /**
   * Relay 1.8.0: a version string for the ETag. Since the audit fix it is the SHA-256 of the
   * file's content, so the tag changes exactly when the content changes — an mtime-preserving
   * swap (rsync -t, a checkout, an editor that restores timestamps) can no longer serve a stale
   * config under the old tag. Null when the file is gone.
   */
  version(): Promise<string | null>;
}

/** One line of the config audit log (JSON Lines, one object per change). */
export interface RemoteConfigAuditEntry {
  /** ISO timestamp of the observation. */
  ts: string;
  /** SHA-256 of the previously observed content; null when there was none. */
  oldHash: string | null;
  /** SHA-256 of the newly observed content; null when the file is gone. */
  newHash: string | null;
  /**
   * Top-level fields whose values changed, sorted. All keys of the new config on a first
   * observation; `['*']` when either side is missing or does not validate (no field diff possible).
   */
  changed: string[];
}

export interface RemoteConfigOptions {
  /** Where the audit log is appended; default `<dir>/config-audit.log`. Pass false to disable. */
  auditLogPath?: string | false;
}

function changedFields(before: RemoteConfig | null, after: RemoteConfig | null): string[] {
  if (before === null && after !== null) return Object.keys(after).sort();
  if (before === null || after === null) return ['*'];
  const keys = new Set([...Object.keys(before), ...Object.keys(after)]);
  return [...keys]
    .filter((k) => JSON.stringify(before[k as keyof RemoteConfig]) !== JSON.stringify(after[k as keyof RemoteConfig]))
    .sort();
}

export function remoteConfigFrom(dir: string, options?: RemoteConfigOptions): RemoteConfigSource {
  const path = join(dir, 'config.json');
  const auditPath = options?.auditLogPath === false ? null : (options?.auditLogPath ?? join(dir, 'config-audit.log'));
  // The cache key is the content hash, never the mtime: two different files can share an mtime.
  // { hash: null, config: null } is "nothing observed yet", so a missing file at startup is not
  // logged as a change and the first real observation is logged as the baseline.
  let cached: { hash: string | null; config: RemoteConfig | null } = { hash: null, config: null };

  async function observe(): Promise<{ hash: string | null; raw: string | null }> {
    try {
      const raw = await readFile(path, 'utf8');
      return { hash: sha256(raw).toString('hex'), raw };
    } catch {
      return { hash: null, raw: null };
    }
  }

  function parse(raw: string | null): RemoteConfig | null {
    if (raw === null) return null;
    try {
      const parsed = remoteConfigSchema.safeParse(JSON.parse(raw));
      return parsed.success ? parsed.data : null;
    } catch {
      return null;
    }
  }

  /**
   * Audit log (security audit finding): the config's only write path is the operator's SSH, so
   * the relay cannot see who edited it — but it can record every change it observes, with the
   * before/after content hashes and the fields that moved. Best effort: an audit failure must
   * never take the phone-facing endpoint down. Signed config (docs/REMOTE_CONFIG_SIGNING.md) is
   * the follow-up that also authenticates the writer.
   */
  async function audit(oldHash: string | null, newHash: string | null, before: RemoteConfig | null, after: RemoteConfig | null) {
    if (!auditPath) return;
    const entry: RemoteConfigAuditEntry = { ts: new Date().toISOString(), oldHash, newHash, changed: changedFields(before, after) };
    await appendFile(auditPath, JSON.stringify(entry) + '\n', 'utf8').catch(() => {});
  }

  return {
    async get() {
      const { hash, raw } = await observe();
      if (cached.hash === hash) return cached.config;
      const config = parse(raw);
      await audit(cached.hash, hash, cached.config, config);
      cached = { hash, config };
      return config;
    },
    async version() {
      const { hash } = await observe();
      return hash;
    },
  };
}

import { readFile, stat } from 'node:fs/promises';
import { join } from 'node:path';
import { z } from 'zod';

/**
 * Detector tuning without a new APK (docs/RUNBOOK.md "Remote config"): `config.json` in the
 * releases directory, served as `GET /app/android/config`. The app fetches it at most hourly and
 * clamps every value again (DetectionTuning.clamped), so even a compromised relay cannot switch the
 * protection off; the limits below only catch typos early. The per-class thresholds are never remote.
 */
export const remoteConfigSchema = z
  .object({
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
    /** 2 = a new low-score covered/torso box is masked on its second sighting (2.6.0). */
    confirmFrames: z.union([z.literal(1), z.literal(2)]).optional(),
    /** Plates covering this share of the screen become a full-screen block; 0 = off. App limit 0.2..0.6 (2.6.0). */
    blockAreaShare: z.number().min(0).max(0.6).optional(),
  })
  .strict();

export type RemoteConfig = z.infer<typeof remoteConfigSchema>;

export interface RemoteConfigSource {
  /** The config, or null when there is none or it does not validate. */
  get(): Promise<RemoteConfig | null>;
}

export function remoteConfigFrom(dir: string): RemoteConfigSource {
  const path = join(dir, 'config.json');
  let cached: { mtimeMs: number; config: RemoteConfig | null } | undefined;
  return {
    async get() {
      const info = await stat(path).catch(() => null);
      if (!info) return null;
      if (cached?.mtimeMs === info.mtimeMs) return cached.config;
      let config: RemoteConfig | null = null;
      try {
        const parsed = remoteConfigSchema.safeParse(JSON.parse(await readFile(path, 'utf8')));
        if (parsed.success) config = parsed.data;
      } catch {
        config = null;
      }
      cached = { mtimeMs: info.mtimeMs, config };
      return config;
    },
  };
}

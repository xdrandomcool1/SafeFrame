import { createReadStream, type ReadStream } from 'node:fs';
import { stat, readFile } from 'node:fs/promises';
import { join } from 'node:path';
import { z } from 'zod';

/**
 * The Android app's self-update (docs/RUNBOOK.md "App updates"). The releases directory holds the
 * signed APK and a `latest.json` written by the Gradle `updateManifest` task. Nothing here is
 * secret: the APK is the same one parents sideload, and the phone only installs it when it is
 * signed with the key of the installed app.
 */
const manifestSchema = z
  .object({
    versionCode: z.number().int().positive(),
    versionName: z.string().regex(/^[0-9A-Za-z.+-]{1,32}$/),
    // A plain file name in the releases directory: no paths.
    file: z.string().regex(/^SafeFrame-[0-9A-Za-z.+-]{1,64}\.apk$/),
    sha256: z.string().regex(/^[0-9a-f]{64}$/),
    size: z.number().int().positive(),
    notes: z.string().max(500).optional(),
  })
  .strict();

export type Release = z.infer<typeof manifestSchema>;

export interface ReleaseSource {
  /** The current release, or null when none is published (or the files do not agree). */
  latest(): Promise<Release | null>;
  open(release: Release): ReadStream;
}

export function releasesFrom(dir: string): ReleaseSource {
  const manifestPath = join(dir, 'latest.json');
  let cached: { mtimeMs: number; release: Release | null } | undefined;

  return {
    async latest() {
      const info = await stat(manifestPath).catch(() => null);
      if (!info) return null;
      if (cached?.mtimeMs === info.mtimeMs) return cached.release;
      let release: Release | null = null;
      try {
        const parsed = manifestSchema.safeParse(JSON.parse(await readFile(manifestPath, 'utf8')));
        if (parsed.success) {
          // The APK must be there in full: a half-copied upload is not offered.
          const apk = await stat(join(dir, parsed.data.file)).catch(() => null);
          if (apk?.isFile() && apk.size === parsed.data.size) release = parsed.data;
        }
      } catch {
        release = null;
      }
      // Not cached while the APK is still missing, so it shows up once the copy finishes.
      if (release) cached = { mtimeMs: info.mtimeMs, release };
      return release;
    },
    open(release) {
      return createReadStream(join(dir, release.file));
    },
  };
}

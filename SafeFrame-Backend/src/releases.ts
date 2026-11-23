import { createReadStream, type ReadStream } from 'node:fs';
import { stat, readFile } from 'node:fs/promises';
import { join } from 'node:path';
import { z } from 'zod';

/**
 * The Android app's self-update (docs/RUNBOOK.md "App updates"). The releases directory holds the
 * signed APK(s) and a `latest.json` written by the Gradle `publishUpdate` task. Nothing here is
 * secret: the APK is the same one parents sideload, and the phone only installs it when it is
 * signed with the key of the installed app.
 *
 * Staged rollout (2.5.0): `latest.json` may carry a `canary` block. Phones on its `devices` list
 * (device ids, asked with a signed request) get the canary version; everyone else, and every
 * unsigned request, gets the stable one.
 */
const releaseFields = {
  versionCode: z.number().int().positive(),
  versionName: z.string().regex(/^[0-9A-Za-z.+-]{1,32}$/),
  // A plain file name in the releases directory: no paths.
  file: z.string().regex(/^SafeFrame-[0-9A-Za-z.+-]{1,64}\.apk$/),
  sha256: z.string().regex(/^[0-9a-f]{64}$/),
  size: z.number().int().positive(),
  notes: z.string().max(500).optional(),
};

const canarySchema = z
  .object({
    ...releaseFields,
    devices: z.array(z.string().regex(/^[A-Za-z0-9_-]{22}$/)).max(100),
  })
  .strict();

const manifestSchema = z
  .object({
    ...releaseFields,
    canary: canarySchema.optional(),
  })
  .strict();

export type Release = z.infer<z.ZodObject<typeof releaseFields>>;
export type CanaryRelease = z.infer<typeof canarySchema>;

export interface Releases {
  /** The stable release, or null when none is published (or its APK is not complete). */
  stable: Release | null;
  /** The canary release, or null when none is published (or its APK is not complete). */
  canary: CanaryRelease | null;
}

export interface ReleaseSource {
  /** The current stable release (shorthand for `releases().stable`). */
  latest(): Promise<Release | null>;
  releases(): Promise<Releases>;
  /** The release a device should get: the canary for a listed device when it is newer. */
  releaseFor(deviceId: string | null): Promise<Release | null>;
  /** The release (stable or canary) with this version code, for the APK download. */
  byVersionCode(versionCode: number): Promise<Release | null>;
  open(release: Release): ReadStream;
}

const NONE: Releases = { stable: null, canary: null };

export function releasesFrom(dir: string): ReleaseSource {
  const manifestPath = join(dir, 'latest.json');
  let cached: { mtimeMs: number; releases: Releases } | undefined;

  // The APK must be there in full: a half-copied upload is not offered.
  async function complete<T extends Release>(r: T | undefined): Promise<T | null> {
    if (!r) return null;
    const apk = await stat(join(dir, r.file)).catch(() => null);
    return apk?.isFile() && apk.size === r.size ? r : null;
  }

  async function releases(): Promise<Releases> {
    const info = await stat(manifestPath).catch(() => null);
    if (!info) return NONE;
    if (cached?.mtimeMs === info.mtimeMs) return cached.releases;
    let result: Releases = NONE;
    let allComplete = false;
    try {
      const parsed = manifestSchema.safeParse(JSON.parse(await readFile(manifestPath, 'utf8')));
      if (parsed.success) {
        const { canary, ...stable } = parsed.data;
        result = { stable: await complete(stable), canary: await complete(canary) };
        allComplete = result.stable !== null && (canary === undefined || result.canary !== null);
      }
    } catch {
      result = NONE;
    }
    // Not cached while an APK is still missing, so it shows up once the copy finishes.
    if (allComplete) cached = { mtimeMs: info.mtimeMs, releases: result };
    return result;
  }

  return {
    async latest() {
      return (await releases()).stable;
    },
    releases,
    async releaseFor(deviceId) {
      const { stable, canary } = await releases();
      const listed = deviceId !== null && canary !== null && canary.devices.includes(deviceId);
      // A canary older than (or equal to) stable is over: everyone gets stable.
      if (listed && (!stable || canary.versionCode > stable.versionCode)) return canary;
      return stable;
    },
    async byVersionCode(versionCode) {
      const { stable, canary } = await releases();
      if (stable?.versionCode === versionCode) return stable;
      if (canary?.versionCode === versionCode) return canary;
      return null;
    },
    open(release) {
      return createReadStream(join(dir, release.file));
    },
  };
}

import { createReadStream, type ReadStream } from 'node:fs';
import { stat, readFile } from 'node:fs/promises';
import { join } from 'node:path';
import { z } from 'zod';
import { sha256 } from '../api/signature-crypto.js';

/**
 * The Android app's self-update (docs/OPERATIONS_AND_DEPLOY_GUIDE.md "App updates"). The releases directory holds the
 * signed APK(s) and a `latest.json` written by the Gradle `publishUpdate` task. Nothing here is
 * secret: the APK is the same one parents sideload, and the phone only installs it when it is
 * signed with the key of the installed app.
 *
 * Staged rollout (2.5.0): `latest.json` may carry a `canary` block. Phones on its `devices` list
 * (device ids, asked with a signed request) get the canary version; everyone else, and every
 * unsigned request, gets the stable one.
 *
 * Percentage rollout (relay 1.8.0, idea 132): the manifest may also carry
 * `rollout: { "percent": 10, "minVersionCode": 0 }`. A paired device then lands in a bucket derived
 * from its id (see rolloutBucket) and gets the canary when the bucket is under `percent`, so a
 * release reaches a predictable slice of families without listing every device. The list still
 * wins over the percentage, and an unsigned request always gets stable.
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
    // Optional since 1.8.0: a percentage rollout needs no explicit list.
    devices: z.array(z.string().regex(/^[A-Za-z0-9_-]{22}$/)).max(100).default([]),
  })
  .strict();

/**
 * Who gets the canary besides the device list. `percent` is a share of paired devices (0 = off,
 * 100 = everyone paired). `minVersionCode` gates the rollout: the relay cannot see which version a
 * phone runs (the request carries no version), so this is the least canary versionCode the
 * percentage applies to. A manifest staged ahead of its build therefore stays dormant until the
 * canary reaches that code, and an old manifest cannot keep rolling out a stale build.
 */
const rolloutSchema = z
  .object({
    percent: z.number().min(0).max(100),
    minVersionCode: z.number().int().nonnegative().default(0),
  })
  .strict();

/**
 * Relay 1.9.0 (docs/OPERATIONS_AND_DEPLOY_GUIDE.md "Universal APK"): the download page's build. It carries every ABI so
 * it installs anywhere, while the self-update keeps getting the smaller arm-only APK. Same version
 * as the stable release; the publish endpoint refuses a mismatch.
 */
const universalSchema = z
  .object({
    file: releaseFields.file,
    sha256: releaseFields.sha256,
    size: releaseFields.size,
  })
  .strict();

const manifestSchema = z
  .object({
    ...releaseFields,
    universal: universalSchema.optional(),
    canary: canarySchema.optional(),
    rollout: rolloutSchema.optional(),
  })
  .strict();

export type Release = z.infer<z.ZodObject<typeof releaseFields>>;
export type UniversalRelease = z.infer<typeof universalSchema>;
export type CanaryRelease = z.infer<typeof canarySchema>;
export type Rollout = z.infer<typeof rolloutSchema>;

export interface Releases {
  /** The stable release, or null when none is published (or its APK is not complete). */
  stable: Release | null;
  /** The canary release, or null when none is published (or its APK is not complete). */
  canary: CanaryRelease | null;
  /** The percentage rollout of the canary, when the manifest asks for one. */
  rollout: Rollout | null;
  /** 1.9.0: the all-ABI build the download page hands out, when one is published. */
  universal: UniversalRelease | null;
}

export interface ReleaseSource {
  /** The releases directory, for `/health/deep` (disk space). */
  readonly dir?: string;
  /** The current stable release (shorthand for `releases().stable`). */
  latest(): Promise<Release | null>;
  releases(): Promise<Releases>;
  /** The release a device should get: the canary for a listed or rolled-out device when it is newer. */
  releaseFor(deviceId: string | null): Promise<Release | null>;
  /** The release (stable or canary) with this version code, for the APK download. */
  byVersionCode(versionCode: number): Promise<Release | null>;
  /** 1.9.0: the all-ABI build of this version code, for the download page. */
  universalByVersionCode(versionCode: number): Promise<UniversalRelease | null>;
  /**
   * Relay 1.8.0: `latest.json`'s mtime and size, so an ETag follows the file instead of the answer
   * body. Null when nothing is published.
   */
  version(): Promise<string | null>;
  /** Streams an APK; anything with a `file` in the releases directory. */
  open(release: { file: string }): ReadStream;
}

const NONE: Releases = { stable: null, canary: null, rollout: null, universal: null };

/**
 * Relay 1.8.0: the bucket (0..99) a device falls in, from SHA-256 of its id. Deterministic, so a
 * phone stays in the same slice across releases and an operator can compute a device's slice with
 * `printf %s "$id" | sha256sum`. The id is already public (the phone's own key hash).
 */
export function rolloutBucket(deviceId: string): number {
  // The first 4 bytes as an unsigned int, mod 100: sha256 is uniform, so is this.
  return sha256(deviceId).readUInt32BE(0) % 100;
}

export function releasesFrom(dir: string): ReleaseSource {
  const manifestPath = join(dir, 'latest.json');
  let cached: { mtimeMs: number; size: number; releases: Releases } | undefined;

  // The APK must be there in full: a half-copied upload is not offered.
  async function complete<T extends { file: string; size: number }>(r: T | undefined): Promise<T | null> {
    if (!r) return null;
    const apk = await stat(join(dir, r.file)).catch(() => null);
    return apk?.isFile() && apk.size === r.size ? r : null;
  }

  async function releases(): Promise<Releases> {
    const info = await stat(manifestPath).catch(() => null);
    if (!info) return NONE;
    if (cached?.mtimeMs === info.mtimeMs && cached.size === info.size) return cached.releases;
    let result: Releases = NONE;
    let allComplete = false;
    try {
      const parsed = manifestSchema.safeParse(JSON.parse(await readFile(manifestPath, 'utf8')));
      if (parsed.success) {
        // `universal` is not part of releaseFields, so it must not end up in `stable`.
        const { canary, rollout, universal, ...stable } = parsed.data;
        result = {
          stable: await complete(stable),
          canary: await complete(canary),
          rollout: rollout ?? null,
          // The page's build is optional and never a reason to withhold the update.
          universal: universal && (await complete(universal)) ? universal : null,
        };
        allComplete =
          result.stable !== null &&
          (canary === undefined || result.canary !== null) &&
          (universal === undefined || result.universal !== null);
      }
    } catch {
      result = NONE;
    }
    // Not cached while an APK is still missing, so it shows up once the copy finishes.
    if (allComplete) cached = { mtimeMs: info.mtimeMs, size: info.size, releases: result };
    return result;
  }

  return {
    dir,
    async latest() {
      return (await releases()).stable;
    },
    releases,
    async releaseFor(deviceId) {
      const { stable, canary, rollout } = await releases();
      if (!canary) return stable;
      // A canary older than (or equal to) stable is over: everyone gets stable.
      if (stable && canary.versionCode <= stable.versionCode) return stable;
      // Unsigned requests never see a canary: the relay cannot tell whose phone it is.
      if (deviceId === null) return stable;
      // The explicit list always wins, whatever the percentage says.
      if (canary.devices.includes(deviceId)) return canary;
      if (rollout && canary.versionCode >= rollout.minVersionCode && rolloutBucket(deviceId) < rollout.percent) {
        return canary;
      }
      return stable;
    },
    async byVersionCode(versionCode) {
      const { stable, canary } = await releases();
      if (stable?.versionCode === versionCode) return stable;
      if (canary?.versionCode === versionCode) return canary;
      return null;
    },
    async universalByVersionCode(versionCode) {
      const { stable, universal } = await releases();
      // Only the stable version has one: a canary is for listed test phones, which self-update.
      return universal && stable?.versionCode === versionCode ? universal : null;
    },
    async version() {
      const info = await stat(manifestPath).catch(() => null);
      return info ? `${info.mtimeMs}-${info.size}` : null;
    },
    open(release) {
      return createReadStream(join(dir, release.file));
    },
  };
}

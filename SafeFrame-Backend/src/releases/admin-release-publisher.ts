import { createHash, randomBytes } from 'node:crypto';
import { createWriteStream } from 'node:fs';
import { mkdir, open, readdir, readFile, rename, stat, statfs, unlink } from 'node:fs/promises';
import { isAbsolute, join, normalize, resolve, sep } from 'node:path';
import type { Readable } from 'node:stream';
import { Transform } from 'node:stream';
import { pipeline } from 'node:stream/promises';
import { readApk, readApkSigningCertSha256, type ApkInfo } from './apk-reader.js';
import { sha256 } from '../api/signature-crypto.js';

/**
 * Publishing an app release from the web (relay 1.9.0, docs/OPERATIONS_AND_DEPLOY_GUIDE.md "Publishing from the
 * website"). Until now a release reached the server only as two files copied by hand (`latest.json`
 * last, after the APK), which is easy to get wrong and impossible to do from a phone.
 *
 * Two files per version, on purpose:
 *   - `release`    arm-only, the one phones self-update to. Smaller, so a parent on mobile data
 *                  downloads less (the 2.8.0 reason for dropping x86_64).
 *   - `universal`  every ABI, for the public download page. It installs on an emulator and on any
 *                  phone, which is what someone handed a link needs.
 * Both are the same app and the same versionCode; a mismatch is refused.
 *
 * The relay cannot verify an APK signature (a v2/v3 block is its own implementation) and does not
 * pretend to: the phone checks the signer against the installed app before installing anything
 * (`AppUpdater.signedLikeMe`). What the relay does check is everything that would otherwise break
 * an update silently — the package name, the version, a downgrade, a half-uploaded file.
 */

export const PACKAGE_NAME = 'com.childsafety.engine';
const FILE_NAME = /^SafeFrame-[0-9A-Za-z.+-]{1,64}\.apk$/;
/** 1.19.2: versionName goes into the APK file name and latest.json; only a plain semver is safe. */
const VERSION_NAME = /^\d+\.\d+\.\d+$/;
/**
 * 1.19.2: below this much free space in the releases directory a publish is refused (the same
 * floor LIMITS.minFreeBytes documents in http-routes.ts; kept here to avoid a circular import).
 * Overridable with SF_MIN_FREE_BYTES for small disks.
 */
const MIN_FREE_BYTES = 64 * 1024 * 1024;

/**
 * 1.19.2: SHA-256 fingerprints of the APK signing certificates the relay accepts at publish time,
 * from SF_ALLOWED_APK_CERT_SHA256 (comma-separated hex, colons optional). Unset = the check is
 * off (the phone still verifies the signer against the installed app before installing).
 */
function allowedCertSha256(): Set<string> | null {
  const raw = process.env.SF_ALLOWED_APK_CERT_SHA256;
  if (!raw) return null;
  const set = new Set(
    raw
      .split(',')
      .map((s) => s.trim().toLowerCase().replace(/[^0-9a-f]/g, ''))
      .filter((s) => s.length === 64),
  );
  return set.size ? set : null;
}

export type Channel = 'release' | 'universal';

export interface UniversalRelease {
  file: string;
  sha256: string;
  size: number;
}

export interface PublishInput {
  channel: Channel;
  bytes: Buffer;
  /** The uploaded file's name; kept when it is a plain, expected APK name. */
  fileName?: string;
  notes?: string;
}

/**
 * Streaming variant of {@link PublishInput}: the APK arrives as a readable stream (the multipart
 * part's `part.file`) instead of a pre-buffered `Buffer`. The stream is piped to a temp file in
 * the releases directory while SHA-256 is computed incrementally, so a 150 MB upload never holds
 * more than a few MB of heap. The temp file is then validated and renamed into place exactly like
 * the buffered path — a rejected upload leaves no trace.
 *
 * Added for the resource-exhaustion fix (docs/BACKEND_UPLOAD_STREAMING.md): the HTTP layer should
 * pipe `part.file` into this instead of calling `part.toBuffer()`.
 */
export interface PublishStreamInput {
  channel: Channel;
  stream: Readable;
  /** The uploaded file's name; kept when it is a plain, expected APK name. */
  fileName?: string;
  notes?: string;
  /** Hard cap on the accepted byte count; the stream is destroyed past it. */
  maxBytes: number;
}

export interface Published extends ApkInfo {
  channel: Channel;
  file: string;
  sha256: string;
  size: number;
}

export class PublishError extends Error {
  constructor(
    readonly status: number,
    readonly code: string,
  ) {
    super(code);
  }
}

interface Manifest {
  versionCode?: unknown;
  versionName?: unknown;
  file?: unknown;
  sha256?: unknown;
  size?: unknown;
  notes?: unknown;
  universal?: unknown;
  canary?: unknown;
  rollout?: unknown;
}

async function readManifest(dir: string): Promise<Manifest | null> {
  try {
    const parsed: unknown = JSON.parse(await readFile(join(dir, 'latest.json'), 'utf8'));
    return parsed && typeof parsed === 'object' ? (parsed as Manifest) : null;
  } catch {
    return null;
  }
}

/**
 * Writes `data` to `target` so a reader never sees a partial file: a temp file in the same
 * directory, fsynced, then renamed over. The relay streams APKs to phones while they are being
 * replaced, so this is what keeps a download from being cut in half.
 */
async function writeAtomic(target: string, data: Buffer | string): Promise<void> {
  const tmp = `${target}.part-${randomBytes(6).toString('hex')}`;
  const handle = await open(tmp, 'w');
  try {
    await handle.writeFile(data);
    await handle.sync();
  } finally {
    await handle.close();
  }
  await rename(tmp, target);
}

/** `SafeFrame-v<version>[-universal].apk`, unless the upload already had a plain valid name. */
function fileNameFor(channel: Channel, info: ApkInfo, uploaded?: string): string {
  const safe = uploaded?.split(/[\\/]/).pop() ?? '';
  if (FILE_NAME.test(safe)) return safe;
  const suffix = channel === 'universal' ? '-universal' : '';
  return `SafeFrame-v${info.versionName}${suffix}.apk`;
}

/**
 * Publishes one APK into the releases directory and updates `latest.json`.
 *
 * A `release` upload replaces the stable part of the manifest and ends any canary or percentage
 * rollout, exactly like `gradlew publishUpdate` did. A `universal` upload only fills in the
 * `universal` block of the version that is already stable: it must be the same version, because
 * the download page and the self-update must never hand out two different builds under one
 * version number.
 */
export async function publishRelease(dir: string, input: PublishInput): Promise<Published> {
  if (input.bytes.length === 0) throw new PublishError(400, 'empty_file');
  const info = readApk(input.bytes);
  if (!info) throw new PublishError(400, 'not_an_apk');
  if (info.packageName !== PACKAGE_NAME) throw new PublishError(400, 'wrong_package');
  if (info.versionCode <= 0) throw new PublishError(400, 'bad_version');
  // 1.19.2: the versionName lands in the APK file name and in latest.json. A name with "/" or
  // ".." would escape the releases directory or corrupt the manifest for every phone.
  if (!VERSION_NAME.test(info.versionName)) throw new PublishError(400, 'bad_version_name');

  // 1.19.2: when SF_ALLOWED_APK_CERT_SHA256 is set, the signing certificate must be on the list.
  // The relay serves these bytes to every phone's public download page, so a foreign-signed APK
  // must never reach it — the phone's own check is the last line of defence, not the only one.
  const allowedCerts = allowedCertSha256();
  if (allowedCerts) {
    const certSha256 = readApkSigningCertSha256(input.bytes);
    if (!certSha256) throw new PublishError(400, 'apk_unsigned');
    if (!allowedCerts.has(certSha256)) throw new PublishError(403, 'apk_cert_not_allowed');
  }

  // 1.19.2: refuse the publish when the disk is nearly full, before writing anything. LIMITS
  // documents this floor but nothing enforced it; a half-written APK would break every download.
  await mkdir(dir, { recursive: true });
  const minFree = Number(process.env.SF_MIN_FREE_BYTES) || MIN_FREE_BYTES;
  const fs = await statfs(dir).catch(() => null);
  if (fs && Number(fs.bavail) * Number(fs.bsize) < minFree) {
    throw new PublishError(507, 'insufficient_storage');
  }

  const file = fileNameFor(input.channel, info, input.fileName);
  const digest = sha256(input.bytes).toString('hex');
  const current = await readManifest(dir);

  if (input.channel === 'universal') {
    if (!current || typeof current.versionCode !== 'number') {
      throw new PublishError(409, 'publish_release_first');
    }
    if (current.versionCode !== info.versionCode || current.versionName !== info.versionName) {
      // The download page and the self-update would disagree about what "2.9.0" is.
      throw new PublishError(409, 'version_mismatch');
    }
  } else {
    const stableCode = typeof current?.versionCode === 'number' ? current.versionCode : 0;
    // Re-uploading the identical APK is fine (an operator retrying a failed upload); anything
    // older would be a downgrade the phones refuse, and a different build under a used version
    // number would leave two different APKs behind one version.
    if (info.versionCode < stableCode) throw new PublishError(409, 'downgrade');
    if (info.versionCode === stableCode && current?.sha256 !== digest) {
      throw new PublishError(409, 'version_exists');
    }
  }

  // The APK first, the manifest last: the relay only offers a release whose file is there and the
  // right size, so a crash between the two leaves the previous version live.
  await writeAtomic(join(dir, file), input.bytes);

  const universal: UniversalRelease | undefined =
    input.channel === 'universal'
      ? { file, sha256: digest, size: input.bytes.length }
      : typeof current?.universal === 'object' && current.universal !== null
        ? (current.universal as UniversalRelease)
        : undefined;

  const manifest: Record<string, unknown> =
    input.channel === 'universal'
      ? { ...current, universal }
      : {
          versionCode: info.versionCode,
          versionName: info.versionName,
          file,
          sha256: digest,
          size: input.bytes.length,
          notes: (input.notes ?? '').slice(0, 500),
          // A new stable version ends the canary and the rollout: they pointed at the old build.
          ...(universal ? { universal } : {}),
        };

  await writeAtomic(join(dir, 'latest.json'), JSON.stringify(manifest) + '\n');
  await prune(dir, manifest).catch(() => {
    // Old files piling up is a nuisance, never a reason to fail a publish that already succeeded.
  });

  return { ...info, channel: input.channel, file, sha256: digest, size: input.bytes.length };
}

/**
 * Pipes `stream` to a temp file in `dir` while computing SHA-256 incrementally and enforcing
 * `maxBytes`. Returns the temp file path, the hex digest and the byte count. The caller must
 * `unlink` the temp file when it is not renamed into place. Throws `PublishError(413, 'too_large')`
 * when the stream exceeds `maxBytes`.
 */
async function streamToTempFile(
  dir: string,
  stream: Readable,
  maxBytes: number,
): Promise<{ tmpPath: string; digest: string; size: number }> {
  const tmpPath = join(dir, `.upload-${randomBytes(6).toString('hex')}.part`);
  const hash = createHash('sha256');
  let size = 0;
  let tooLarge = false;

  // A Transform that hashes and counts without buffering: each chunk passes straight through.
  const meter = new Transform({
    transform(chunk: Buffer, _enc, cb) {
      size += chunk.length;
      if (size > maxBytes) {
        tooLarge = true;
        cb(new Error('too_large'));
        return;
      }
      hash.update(chunk);
      cb(null, chunk);
    },
  });

  try {
    await pipeline(stream, meter, createWriteStream(tmpPath));
  } catch (e) {
    await unlink(tmpPath).catch(() => undefined);
    if (tooLarge || (e instanceof Error && e.message === 'too_large')) {
      throw new PublishError(413, 'too_large');
    }
    throw e;
  }
  return { tmpPath, digest: hash.digest('hex'), size };
}

/**
 * Streaming variant of {@link publishRelease}. The APK bytes are piped from `input.stream` to a
 * temp file in the releases directory (constant memory, incremental SHA-256), then validated and
 * renamed into place exactly like the buffered path. Use this from the HTTP layer instead of
 * buffering the whole multipart part with `part.toBuffer()` — see
 * docs/BACKEND_UPLOAD_STREAMING.md.
 */
export async function publishReleaseStream(dir: string, input: PublishStreamInput): Promise<Published> {
  const { tmpPath, digest, size } = await streamToTempFile(dir, input.stream, input.maxBytes);
  if (size === 0) {
    await unlink(tmpPath).catch(() => undefined);
    throw new PublishError(400, 'empty_file');
  }

  try {
    // readApk needs random access (the zip central directory sits at the end of the file), so the
    // temp file is read back once for validation. This is a single transient read, not a
    // per-concurrent-upload heap reservation: the streamed write above is what bounds memory.
    const bytes = await readFile(tmpPath);
    const info = readApk(bytes);
    if (!info) throw new PublishError(400, 'not_an_apk');
    if (info.packageName !== PACKAGE_NAME) throw new PublishError(400, 'wrong_package');
    if (info.versionCode <= 0) throw new PublishError(400, 'bad_version');

    const file = fileNameFor(input.channel, info, input.fileName);
    const current = await readManifest(dir);

    if (input.channel === 'universal') {
      if (!current || typeof current.versionCode !== 'number') {
        throw new PublishError(409, 'publish_release_first');
      }
      if (current.versionCode !== info.versionCode || current.versionName !== info.versionName) {
        throw new PublishError(409, 'version_mismatch');
      }
    } else {
      const stableCode = typeof current?.versionCode === 'number' ? current.versionCode : 0;
      if (info.versionCode < stableCode) throw new PublishError(409, 'downgrade');
      if (info.versionCode === stableCode && current?.sha256 !== digest) {
        throw new PublishError(409, 'version_exists');
      }
    }

    // Rename the fully-written temp file into place (atomic on the same filesystem), then the
    // manifest last — same ordering guarantee as the buffered path.
    await rename(tmpPath, join(dir, file));

    const universal: UniversalRelease | undefined =
      input.channel === 'universal'
        ? { file, sha256: digest, size }
        : typeof current?.universal === 'object' && current.universal !== null
          ? (current.universal as UniversalRelease)
          : undefined;

    const manifest: Record<string, unknown> =
      input.channel === 'universal'
        ? { ...current, universal }
        : {
            versionCode: info.versionCode,
            versionName: info.versionName,
            file,
            sha256: digest,
            size,
            notes: (input.notes ?? '').slice(0, 500),
            ...(universal ? { universal } : {}),
          };

    await writeAtomic(join(dir, 'latest.json'), JSON.stringify(manifest) + '\n');
    await prune(dir, manifest).catch(() => undefined);

    return { ...info, channel: input.channel, file, sha256: digest, size };
  } catch (e) {
    // Any rejection leaves no half-written release behind.
    await unlink(tmpPath).catch(() => undefined);
    throw e;
  }
}

/**
 * Deletes APKs the manifest no longer mentions (and half-written temp files). A phone that is
 * mid-download of the previous version keeps working: it already holds the bytes, and the relay
 * serves from the file it opened.
 */
async function prune(dir: string, manifest: Manifest): Promise<void> {
  const keep = new Set<string>();
  for (const value of [manifest.file, (manifest.universal as UniversalRelease | undefined)?.file]) {
    if (typeof value === 'string') keep.add(value);
  }
  const canary = manifest.canary as { file?: unknown } | undefined;
  if (typeof canary?.file === 'string') keep.add(canary.file);
  for (const name of await readdir(dir)) {
    if (!/\.apk$/.test(name) && !/\.part-/.test(name)) continue;
    if (keep.has(name)) continue;
    await unlink(join(dir, name)).catch(() => undefined);
  }
}

/**
 * Security audit finding: `describeReleases` reads `latest.json` without the zod schema that
 * `app-update-releases.ts` enforces, so a hand-edited manifest could make it `stat` an arbitrary
 * path (`join(dir, '../../etc/passwd')`). A `file` name must be a relative path that stays inside
 * the releases directory: no absolute path, no `..` escape, and the normalized result must still
 * be under the directory. Anything else is refused (null), never thrown — a bad manifest must not
 * take the admin page down.
 */
function releaseFilePath(dir: string, name: unknown): string | null {
  if (typeof name !== 'string' || name.length === 0) return null;
  if (isAbsolute(name)) return null;
  const normalized = normalize(name);
  if (normalized === '..' || normalized.startsWith(`..${sep}`) || normalized === '.') return null;
  const root = resolve(dir);
  const full = resolve(root, normalized);
  if (full === root || !full.startsWith(root + sep)) return null;
  return full;
}

/** The manifest as the website shows it, without the operator's own bookkeeping. */
export async function describeReleases(dir: string) {
  const manifest = await readManifest(dir);
  if (!manifest || typeof manifest.versionCode !== 'number') return null;
  const stablePath = releaseFilePath(dir, manifest.file);
  const stable = stablePath ? await stat(stablePath).catch(() => null) : null;
  const universal = (manifest.universal as UniversalRelease | undefined) ?? null;
  const universalPath = releaseFilePath(dir, universal?.file);
  const universalFile = universalPath ? await stat(universalPath).catch(() => null) : null;
  return {
    versionCode: manifest.versionCode,
    versionName: typeof manifest.versionName === 'string' ? manifest.versionName : '',
    notes: typeof manifest.notes === 'string' ? manifest.notes : '',
    size: stable?.size ?? (typeof manifest.size === 'number' ? manifest.size : 0),
    publishedAt: stable?.mtime ?? null,
    universal: universal && universalFile ? { size: universalFile.size, sha256: universal.sha256 } : null,
    canary: typeof manifest.canary === 'object' && manifest.canary !== null,
    rollout: typeof manifest.rollout === 'object' && manifest.rollout !== null,
  };
}

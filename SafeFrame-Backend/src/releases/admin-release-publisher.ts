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
 * The relay verifies the APK's v2/v3 signature only when SF_ALLOWED_APK_CERT_SHA256 names the
 * accepted certificates. Either way the phone checks the signer against the installed app before
 * installing anything (`AppUpdater.signedLikeMe`). What the relay always checks is everything that
 * would otherwise break an update silently — the package name, the version, a downgrade, a
 * half-uploaded file.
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
 * Temp files this process is writing right now. `prune` removes every other one: those were left
 * by an upload that a crash or a restart cut off.
 */
const activeTempFiles = new Set<string>();

/**
 * Writes `data` to `target` so a reader never sees a partial file: a temp file in the same
 * directory, fsynced, then renamed over. The relay streams APKs to phones while they are being
 * replaced, so this is what keeps a download from being cut in half.
 */
async function writeAtomic(target: string, data: Buffer | string): Promise<void> {
  const tmp = `${target}.part-${randomBytes(6).toString('hex')}`;
  activeTempFiles.add(tmp);
  try {
    const handle = await open(tmp, 'w');
    try {
      await handle.writeFile(data);
      await handle.sync();
    } finally {
      await handle.close();
    }
    await rename(tmp, target);
  } catch (e) {
    await unlink(tmp).catch(() => undefined);
    throw e;
  } finally {
    activeTempFiles.delete(tmp);
  }
}

/** `SafeFrame-v<version>[-universal].apk`, unless the upload already had a plain valid name. */
function fileNameFor(channel: Channel, info: ApkInfo, uploaded?: string, current?: Manifest | null): string {
  const safe = uploaded?.split(/[\\/]/).pop() ?? '';
  const stableFile = typeof current?.file === 'string' ? current.file : undefined;
  const suffix = channel === 'universal' ? '-universal' : '';
  const fallback = `SafeFrame-v${info.versionName}${suffix}.apk`;
  const chosen = FILE_NAME.test(safe) ? safe : fallback;
  // A universal upload must never overwrite the stable release's APK file on disk.
  if (channel === 'universal' && stableFile && chosen === stableFile) {
    return fallback !== stableFile ? fallback : `SafeFrame-v${info.versionName}-universal-${info.versionCode}.apk`;
  }
  return chosen;
}

/**
 * Everything the APK itself must satisfy, for the buffered and the streaming path alike. The two
 * used to carry their own copies, and the streaming one missed the 1.19.2 checks.
 */
function checkApk(bytes: Buffer): ApkInfo {
  const info = readApk(bytes);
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
    const certSha256 = readApkSigningCertSha256(bytes);
    if (!certSha256) throw new PublishError(400, 'apk_unsigned');
    if (!allowedCerts.has(certSha256)) throw new PublishError(403, 'apk_cert_not_allowed');
  }
  return info;
}

/**
 * Creates the releases directory and refuses the publish when the disk is nearly full (1.19.2),
 * before anything is written: a half-written APK would break every download.
 */
async function prepareDir(dir: string): Promise<void> {
  await mkdir(dir, { recursive: true });
  const minFree = Number(process.env.SF_MIN_FREE_BYTES) || MIN_FREE_BYTES;
  const fs = await statfs(dir).catch(() => null);
  if (fs && Number(fs.bavail) * Number(fs.bsize) < minFree) {
    throw new PublishError(507, 'insufficient_storage');
  }
}

/** Refuses a version that does not fit what is already published. */
function checkVersion(current: Manifest | null, channel: Channel, info: ApkInfo, digest: string): void {
  if (channel === 'universal') {
    if (!current || typeof current.versionCode !== 'number') {
      throw new PublishError(409, 'publish_release_first');
    }
    if (current.versionCode !== info.versionCode || current.versionName !== info.versionName) {
      // The download page and the self-update would disagree about what "2.9.0" is.
      throw new PublishError(409, 'version_mismatch');
    }
    return;
  }
  const stableCode = typeof current?.versionCode === 'number' ? current.versionCode : 0;
  // Re-uploading the identical APK is fine (an operator retrying a failed upload); anything
  // older would be a downgrade the phones refuse, and a different build under a used version
  // number would leave two different APKs behind one version.
  if (info.versionCode < stableCode) throw new PublishError(409, 'downgrade');
  if (info.versionCode === stableCode && current?.sha256 !== digest) {
    throw new PublishError(409, 'version_exists');
  }
}

/** Writes `latest.json` for an APK that is already in place, then removes what it replaced. */
async function writeManifest(
  dir: string,
  current: Manifest | null,
  info: ApkInfo,
  channel: Channel,
  apk: UniversalRelease,
  notes: string | undefined,
): Promise<Published> {
  let manifest: Record<string, unknown>;
  if (channel === 'universal') {
    manifest = { ...current, universal: apk };
  } else {
    // The universal build belongs to one version. It survives a re-upload of that same version; a
    // new one starts without it, or the old APK would be served under the new versionCode (and
    // stay in caches for a year, the download is `immutable`).
    const keepUniversal =
      current?.versionCode === info.versionCode && typeof current.universal === 'object' && current.universal !== null;
    manifest = {
      versionCode: info.versionCode,
      versionName: info.versionName,
      ...apk,
      notes: (notes ?? '').slice(0, 500),
      // A new stable version ends the canary and the rollout: they pointed at the old build.
      ...(keepUniversal ? { universal: current.universal } : {}),
    };
  }
  await writeAtomic(join(dir, 'latest.json'), JSON.stringify(manifest) + '\n');
  await prune(dir, manifest).catch(() => {
    // Old files piling up is a nuisance, never a reason to fail a publish that already succeeded.
  });
  return { ...info, channel, ...apk };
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
  const info = checkApk(input.bytes);
  await prepareDir(dir);

  const digest = sha256(input.bytes).toString('hex');
  const current = await readManifest(dir);
  checkVersion(current, input.channel, info, digest);

  // The APK first, the manifest last: the relay only offers a release whose file is there and the
  // right size, so a crash between the two leaves the previous version live.
  const file = fileNameFor(input.channel, info, input.fileName, current);
  await writeAtomic(join(dir, file), input.bytes);
  return writeManifest(dir, current, info, input.channel, { file, sha256: digest, size: input.bytes.length }, input.notes);
}

/**
 * Pipes `stream` to a temp file in `dir` while computing SHA-256 incrementally and enforcing
 * `maxBytes`. The file is fsynced before this returns. The caller owns `tmpPath` and must `unlink`
 * it when it is not renamed into place. Throws `PublishError(413, 'too_large')`
 * when the stream exceeds `maxBytes`.
 */
async function streamToTempFile(
  tmpPath: string,
  stream: Readable,
  maxBytes: number,
): Promise<{ digest: string; size: number }> {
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
    await pipeline(stream, meter, createWriteStream(tmpPath, { flush: true }));
  } catch (e) {
    if (tooLarge || (e instanceof Error && e.message === 'too_large')) {
      throw new PublishError(413, 'too_large');
    }
    throw e;
  }
  return { digest: hash.digest('hex'), size };
}

/**
 * Streaming variant of {@link publishRelease}. The APK bytes are piped from `input.stream` to a
 * temp file in the releases directory (constant memory, incremental SHA-256), then validated and
 * renamed into place exactly like the buffered path. Use this from the HTTP layer instead of
 * buffering the whole multipart part with `part.toBuffer()` — see
 * docs/BACKEND_UPLOAD_STREAMING.md.
 */
export async function publishReleaseStream(dir: string, input: PublishStreamInput): Promise<Published> {
  await prepareDir(dir);
  // The same `.part-` marker writeAtomic uses, so `prune` recognises an abandoned upload.
  const tmpPath = join(dir, `.upload-${randomBytes(6).toString('hex')}.part-stream`);
  activeTempFiles.add(tmpPath);
  try {
    const { digest, size } = await streamToTempFile(tmpPath, input.stream, input.maxBytes);
    if (size === 0) throw new PublishError(400, 'empty_file');

    // readApk needs random access (the zip central directory sits at the end of the file), so the
    // temp file is read back once for validation. This is a single transient read, not a
    // per-concurrent-upload heap reservation: the streamed write above is what bounds memory.
    const info = checkApk(await readFile(tmpPath));
    const current = await readManifest(dir);
    checkVersion(current, input.channel, info, digest);

    // Rename the fully-written temp file into place (atomic on the same filesystem), then the
    // manifest last — same ordering guarantee as the buffered path.
    const file = fileNameFor(input.channel, info, input.fileName, current);
    await rename(tmpPath, join(dir, file));
    return await writeManifest(dir, current, info, input.channel, { file, sha256: digest, size }, input.notes);
  } catch (e) {
    // Any rejection leaves no half-written release behind.
    await unlink(tmpPath).catch(() => undefined);
    throw e;
  } finally {
    activeTempFiles.delete(tmpPath);
  }
}

/**
 * Deletes APKs the manifest no longer mentions, and temp files no running upload owns. A phone that is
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
    // `.upload-*.part` is what streamed uploads were called before they got the `.part-` marker.
    if (!/\.apk$/.test(name) && !/\.part-/.test(name) && !/^\.upload-.*\.part$/.test(name)) continue;
    if (keep.has(name) || activeTempFiles.has(join(dir, name))) continue;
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

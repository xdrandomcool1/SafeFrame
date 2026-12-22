import { createHash } from 'node:crypto';
import { inflateRawSync } from 'node:zlib';

/**
 * Just enough APK reading to publish a release safely (relay 1.9.0, docs/OPERATIONS_AND_DEPLOY_GUIDE.md "Universal
 * APK"): the zip entries, and the `package` / `versionCode` / `versionName` of the binary
 * AndroidManifest.xml. The operator uploads a file; the manifest is what phones will compare
 * against, so the relay reads it instead of trusting a typed-in version number.
 *
 * 1.19.2 adds the signing certificate's SHA-256 fingerprint (`readApkSigningCertSha256`): when
 * SF_ALLOWED_APK_CERT_SHA256 is set, publishRelease refuses an APK whose signer is not on the
 * allowlist, because the relay serves these bytes to every phone's public download page. The
 * phone's own `AppUpdater.signedLikeMe` check remains the last line of defence at install time.
 */

interface ZipEntry {
  name: string;
  method: number;
  compressedSize: number;
  localHeaderOffset: number;
}

const EOCD = 0x06054b50;
const CEN = 0x02014b50;
const LOC = 0x04034b50;
/** The EOCD is at the end of the file, after at most this much comment. */
const MAX_COMMENT = 0xffff;

function findEocd(buf: Buffer): number {
  const from = Math.max(0, buf.length - MAX_COMMENT - 22);
  for (let i = buf.length - 22; i >= from; i--) {
    if (buf.readUInt32LE(i) === EOCD) return i;
  }
  return -1;
}

/** The zip's central directory, or null when the bytes are not a zip at all. */
export function zipEntries(buf: Buffer): ZipEntry[] | null {
  const eocd = findEocd(buf);
  if (eocd < 0) return null;
  const count = buf.readUInt16LE(eocd + 10);
  const size = buf.readUInt32LE(eocd + 12);
  const offset = buf.readUInt32LE(eocd + 16);
  // Zip64 (0xffffffff) would need the extra directory; an APK with 65k+ entries is not ours.
  if (count === 0xffff || offset === 0xffffffff || offset + size > buf.length) return null;
  const entries: ZipEntry[] = [];
  let p = offset;
  for (let i = 0; i < count && p + 46 <= buf.length; i++) {
    if (buf.readUInt32LE(p) !== CEN) return null;
    const nameLen = buf.readUInt16LE(p + 28);
    const extraLen = buf.readUInt16LE(p + 30);
    const commentLen = buf.readUInt16LE(p + 32);
    entries.push({
      name: buf.toString('utf8', p + 46, p + 46 + nameLen),
      method: buf.readUInt16LE(p + 10),
      compressedSize: buf.readUInt32LE(p + 20),
      localHeaderOffset: buf.readUInt32LE(p + 42),
    });
    p += 46 + nameLen + extraLen + commentLen;
  }
  return entries;
}

/** One entry's bytes, or null when the entry is missing or the archive is malformed. */
export function zipRead(buf: Buffer, entry: ZipEntry): Buffer | null {
  const h = entry.localHeaderOffset;
  if (h + 30 > buf.length || buf.readUInt32LE(h) !== LOC) return null;
  const start = h + 30 + buf.readUInt16LE(h + 26) + buf.readUInt16LE(h + 28);
  const data = buf.subarray(start, start + entry.compressedSize);
  if (data.length !== entry.compressedSize) return null;
  if (entry.method === 0) return data;
  if (entry.method !== 8) return null;
  try {
    return inflateRawSync(data);
  } catch {
    return null;
  }
}

// --- binary AndroidManifest.xml (AXML) ---

const RES_STRING_POOL = 0x0001;
const RES_XML_START_ELEMENT = 0x0102;
const TYPE_INT_DEC = 0x10;
const TYPE_INT_HEX = 0x11;
const UTF8_FLAG = 0x100;

interface Chunk {
  type: number;
  headerSize: number;
  size: number;
  at: number;
}

function chunkAt(buf: Buffer, at: number): Chunk | null {
  if (at + 8 > buf.length) return null;
  const type = buf.readUInt16LE(at);
  const headerSize = buf.readUInt16LE(at + 2);
  const size = buf.readUInt32LE(at + 4);
  if (size < 8 || at + size > buf.length) return null;
  return { type, headerSize, size, at };
}

/** The string pool of an AXML document: index -> string. Empty on a malformed pool. */
function readStringPool(buf: Buffer, chunk: Chunk): string[] {
  const base = chunk.at;
  const count = buf.readUInt32LE(base + 8);
  const flags = buf.readUInt32LE(base + 16);
  const stringsStart = buf.readUInt32LE(base + 20);
  const utf8 = (flags & UTF8_FLAG) !== 0;
  const out: string[] = [];
  if (count > 100_000) return out;
  for (let i = 0; i < count; i++) {
    const rel = buf.readUInt32LE(base + chunk.headerSize + i * 4);
    let p = base + stringsStart + rel;
    if (p >= base + chunk.size) {
      out.push('');
      continue;
    }
    if (utf8) {
      // Two lengths (chars, then bytes); a set high bit means a two-byte length follows.
      if ((buf[p] ?? 0) & 0x80) p += 2;
      else p += 1;
      let len = buf[p] ?? 0;
      if (len & 0x80) {
        len = ((len & 0x7f) << 8) | (buf[p + 1] ?? 0);
        p += 2;
      } else {
        p += 1;
      }
      out.push(buf.toString('utf8', p, Math.min(p + len, base + chunk.size)));
    } else {
      let len = buf.readUInt16LE(p);
      if (len & 0x8000) {
        len = ((len & 0x7fff) << 16) | buf.readUInt16LE(p + 2);
        p += 4;
      } else {
        p += 2;
      }
      out.push(buf.toString('utf16le', p, Math.min(p + len * 2, base + chunk.size)));
    }
  }
  return out;
}

export interface ApkManifest {
  packageName: string;
  versionCode: number;
  versionName: string;
}

/**
 * `package`, `versionCode` and `versionName` from a binary AndroidManifest.xml. Null when the
 * document cannot be read: an APK the relay cannot describe is one it should not publish.
 */
export function readBinaryManifest(buf: Buffer): ApkManifest | null {
  const root = chunkAt(buf, 0);
  if (!root || root.type !== 0x0003) return null;
  let strings: string[] | null = null;
  let p = root.headerSize;
  while (p + 8 <= buf.length) {
    const c = chunkAt(buf, p);
    if (!c) return null;
    if (c.type === RES_STRING_POOL && !strings) strings = readStringPool(buf, c);
    if (c.type === RES_XML_START_ELEMENT && strings) {
      const name = strings[buf.readUInt32LE(c.at + 20)] ?? '';
      // Only <manifest> carries these; <application>, <activity>… have no versionCode.
      if (name !== 'manifest') return null;
      // attributeStart is measured from the start of the attrExt struct, which begins after the
      // 16-byte node header — not from the chunk start.
      const attrStart = buf.readUInt16LE(c.at + 24);
      const attrSize = buf.readUInt16LE(c.at + 26);
      const attrCount = buf.readUInt16LE(c.at + 28);
      const first = c.at + c.headerSize + attrStart;
      let packageName: string | null = null;
      let versionCode: number | null = null;
      let versionCodeMajor = 0;
      let versionName: string | null = null;
      for (let i = 0; i < attrCount; i++) {
        const a = first + i * attrSize;
        if (a + 20 > c.at + c.size) break;
        const attrName = strings[buf.readUInt32LE(a + 4)] ?? '';
        const rawValue = buf.readInt32LE(a + 8);
        const dataType = buf[a + 15];
        const data = buf.readUInt32LE(a + 16);
        const text = rawValue >= 0 && rawValue < strings.length ? strings[rawValue] : null;
        if (attrName === 'package' && text) packageName = text;
        else if (attrName === 'versionName') versionName = text ?? String(data);
        else if (attrName === 'versionCode') {
          if (dataType === TYPE_INT_DEC || dataType === TYPE_INT_HEX) versionCode = data;
        } else if (attrName === 'versionCodeMajor') {
          if (dataType === TYPE_INT_DEC || dataType === TYPE_INT_HEX) versionCodeMajor = data;
        }
      }
      if (!packageName || versionCode === null || versionName === null) return null;
      // Android 9+ (API 28) reads a long version as (major << 32) | minor; AGP only writes the
      // major part when a build sets it, and longVersionCode is what the phone compares.
      const code = versionCodeMajor > 0 ? versionCodeMajor * 0x1_0000_0000 + versionCode : versionCode;
      return { packageName, versionCode: code, versionName };
    }
    p += c.size;
  }
  return null;
}

export interface ApkInfo extends ApkManifest {
  /** The ABIs the APK carries native libraries for, e.g. `["arm64-v8a", "x86_64"]`. */
  abis: string[];
}

/** Everything the publish endpoint needs to know about an uploaded APK, or null if unreadable. */
export function readApk(buf: Buffer): ApkInfo | null {
  const entries = zipEntries(buf);
  if (!entries) return null;
  const manifestEntry = entries.find((e) => e.name === 'AndroidManifest.xml');
  if (!manifestEntry) return null;
  const manifestBytes = zipRead(buf, manifestEntry);
  if (!manifestBytes) return null;
  const manifest = readBinaryManifest(manifestBytes);
  if (!manifest) return null;
  const abis = [
    ...new Set(
      entries
        .map((e) => /^lib\/([^/]+)\//.exec(e.name)?.[1])
        .filter((abi): abi is string => typeof abi === 'string'),
    ),
  ].sort();
  return { ...manifest, abis };
}

// --- APK Signature Scheme v2/v3 block (1.19.2: publish-time signer allowlist) ---

const APK_SIG_BLOCK_MAGIC = 'APK Sig Block 42';
const ID_V2_SIGNATURE = 0x7109871a;
const ID_V3_SIGNATURE = 0xf05368c0;

/** Reads a little-endian uint32 length-prefixed field; returns [value, nextOffset] or null. */
function lpField(buf: Buffer, at: number): [Buffer, number] | null {
  if (at + 4 > buf.length) return null;
  const len = buf.readUInt32LE(at);
  if (len > buf.length - at - 4) return null;
  return [buf.subarray(at + 4, at + 4 + len), at + 4 + len];
}

/** Reads a little-endian uint64 length-prefixed field (APK Sig Block uses 8-byte lengths). */
function lp64Field(buf: Buffer, at: number): [Buffer, number] | null {
  if (at + 8 > buf.length) return null;
  const len = Number(buf.readBigUInt64LE(at));
  if (len > buf.length - at - 8) return null;
  return [buf.subarray(at + 8, at + 8 + len), at + 8 + len];
}

/**
 * 1.19.2: the SHA-256 fingerprint (lowercase hex) of the first X.509 certificate in the APK
 * Signature Scheme v2 or v3 block, or null when the APK is unsigned or the block is malformed.
 *
 * The signing block sits immediately before the zip central directory:
 *   [size:8][pairs…][size:8]["APK Sig Block 42":16]
 * each pair is [len:8][id:4][value:len-4]. The v2/v3 value is a length-prefixed sequence of
 * signers; a signer is [signedData][signatures][publicKey] (each length-prefixed), and signedData
 * is [digests][certificates][attributes]. The first certificate of the first signer is what
 * `apksigner verify --print-certs` reports as the signer, and what the phone pins against.
 */
export function readApkSigningCertSha256(buf: Buffer): string | null {
  const eocd = findEocd(buf);
  if (eocd < 0) return null;
  const cdOffset = buf.readUInt32LE(eocd + 16);
  // The 24 bytes before the central directory must be [size:8][magic:16].
  if (cdOffset < 24 || cdOffset > buf.length) return null;
  const magicAt = cdOffset - 16;
  if (buf.toString('utf8', magicAt, magicAt + 16) !== APK_SIG_BLOCK_MAGIC) return null;
  const blockSize = Number(buf.readBigUInt64LE(cdOffset - 24));
  const blockStart = cdOffset - blockSize - 8;
  if (blockSize < 24 || blockStart < 0) return null;
  // Sanity: the size at the start of the block must match the one at the end.
  if (Number(buf.readBigUInt64LE(blockStart)) !== blockSize) return null;

  let p = blockStart + 8;
  const pairsEnd = cdOffset - 24;
  while (p + 8 <= pairsEnd) {
    const pair = lp64Field(buf, p);
    if (!pair) return null;
    const [pairValue, next] = pair;
    if (pairValue.length < 4) return null;
    const id = pairValue.readUInt32LE(0);
    const value = pairValue.subarray(4);
    if (id === ID_V2_SIGNATURE || id === ID_V3_SIGNATURE) {
      const cert = firstSignerCertificate(value);
      if (cert) return createHash('sha256').update(cert).digest('hex');
    }
    p = next;
  }
  return null;
}

/** The first X.509 certificate (DER) of the first signer in a v2/v3 signature block value. */
function firstSignerCertificate(v2value: Buffer): Buffer | null {
  // signers: length-prefixed sequence of length-prefixed signer
  const signers = lpField(v2value, 0);
  if (!signers) return null;
  const signer = lpField(signers[0], 0);
  if (!signer) return null;
  // signer: [signedData][signatures][publicKey], each length-prefixed
  const signedData = lpField(signer[0], 0);
  if (!signedData) return null;
  // signedData: [digests][certificates][additionalAttributes]
  const digests = lpField(signedData[0], 0);
  if (!digests) return null;
  const certificates = lpField(signedData[0], digests[1]);
  if (!certificates) return null;
  // certificates: length-prefixed sequence of length-prefixed X.509 certs
  const firstCert = lpField(certificates[0], 0);
  return firstCert ? firstCert[0] : null;
}

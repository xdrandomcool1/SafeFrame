import { inflateRawSync } from 'node:zlib';

/**
 * Just enough APK reading to publish a release safely (relay 1.9.0, docs/OPERATIONS_AND_DEPLOY_GUIDE.md "Universal
 * APK"): the zip entries, and the `package` / `versionCode` / `versionName` of the binary
 * AndroidManifest.xml. The operator uploads a file; the manifest is what phones will compare
 * against, so the relay reads it instead of trusting a typed-in version number.
 *
 * Deliberately not here: signature verification. A v2/v3 APK signature block is a whole
 * implementation, and the check that matters already runs on the phone — `AppUpdater.signedLikeMe`
 * refuses an APK that is not signed with the installed app's key, before PackageInstaller sees it.
 * The relay's job is to serve bytes the right phones will accept, and to refuse an obvious mistake
 * (wrong package, a downgrade) at upload time rather than at install time.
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

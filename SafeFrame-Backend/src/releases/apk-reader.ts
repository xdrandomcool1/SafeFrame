import { constants, createHash, createPublicKey, verify, X509Certificate, type KeyObject } from 'node:crypto';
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
 * fingerprint is only returned when that certificate's key really signed this very file. The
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
/** No entry the relay reads (only the manifest) is near this; past it the upload is a zip bomb. */
const MAX_ENTRY_BYTES = 4 * 1024 * 1024;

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
  if (entry.method === 0) return data.length <= MAX_ENTRY_BYTES ? data : null;
  if (entry.method !== 8) return null;
  try {
    return inflateRawSync(data, { maxOutputLength: MAX_ENTRY_BYTES });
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

/** The string pool of an AXML document: index -> string. Null on a truncated or malformed pool. */
function readStringPool(buf: Buffer, chunk: Chunk): string[] | null {
  const base = chunk.at;
  const end = base + chunk.size;
  if (chunk.headerSize < 28 || chunk.headerSize > chunk.size) return null;
  const count = buf.readUInt32LE(base + 8);
  const flags = buf.readUInt32LE(base + 16);
  const stringsStart = buf.readUInt32LE(base + 20);
  const utf8 = (flags & UTF8_FLAG) !== 0;
  if (count > 100_000 || chunk.headerSize + count * 4 > chunk.size) return null;
  const out: string[] = [];
  // Many offsets may point at one long string, so the decoded total is capped, not just the input.
  let budget = MAX_ENTRY_BYTES;
  for (let i = 0; i < count; i++) {
    let p = base + stringsStart + buf.readUInt32LE(base + chunk.headerSize + i * 4);
    let bytes: number;
    if (utf8) {
      // Two lengths (chars, then bytes); a set high bit means a two-byte length.
      if (p >= end) return null;
      p += buf.readUInt8(p) & 0x80 ? 2 : 1;
      if (p >= end) return null;
      bytes = buf.readUInt8(p);
      if (bytes & 0x80) {
        if (p + 2 > end) return null;
        bytes = ((bytes & 0x7f) << 8) | buf.readUInt8(p + 1);
        p += 2;
      } else {
        p += 1;
      }
    } else {
      if (p + 2 > end) return null;
      let units = buf.readUInt16LE(p);
      p += 2;
      if (units & 0x8000) {
        if (p + 2 > end) return null;
        units = ((units & 0x7fff) << 16) | buf.readUInt16LE(p);
        p += 2;
      }
      bytes = units * 2;
    }
    budget -= bytes;
    if (p + bytes > end || budget < 0) return null;
    out.push(buf.toString(utf8 ? 'utf8' : 'utf16le', p, p + bytes));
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
export function readBinaryManifest(input: Buffer): ApkManifest | null {
  const root = chunkAt(input, 0);
  if (!root || root.type !== 0x0003 || root.headerSize < 8) return null;
  // Nothing past the document's own size belongs to it.
  const buf = input.subarray(0, root.size);
  let strings: string[] | null = null;
  let p = root.headerSize;
  while (p + 8 <= buf.length) {
    const c = chunkAt(buf, p);
    if (!c) return null;
    if (c.type === RES_STRING_POOL && !strings) {
      strings = readStringPool(buf, c);
      if (!strings) return null;
    }
    if (c.type === RES_XML_START_ELEMENT && strings) {
      // The 16-byte node header, then the 20-byte attrExt struct read below.
      if (c.size < 36) return null;
      const name = strings[buf.readUInt32LE(c.at + 20)] ?? '';
      // Only <manifest> carries these; <application>, <activity>… have no versionCode.
      if (name !== 'manifest') return null;
      // attributeStart is measured from the start of the attrExt struct, which begins after the
      // 16-byte node header — not from the chunk start.
      const attrStart = buf.readUInt16LE(c.at + 24);
      const attrSize = buf.readUInt16LE(c.at + 26);
      const attrCount = buf.readUInt16LE(c.at + 28);
      const first = c.at + c.headerSize + attrStart;
      if (attrSize < 20 || first + attrCount * attrSize > c.at + c.size) return null;
      let packageName: string | null = null;
      let versionCode: number | null = null;
      let versionCodeMajor = 0;
      let versionName: string | null = null;
      for (let i = 0; i < attrCount; i++) {
        const a = first + i * attrSize;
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

/** Every item of a sequence of uint32 length-prefixed fields, or null when it does not add up. */
function lpItems(buf: Buffer): Buffer[] | null {
  const items: Buffer[] = [];
  for (let p = 0; p < buf.length; ) {
    const item = lpField(buf, p);
    if (!item) return null;
    items.push(item[0]);
    p = item[1];
  }
  return items;
}

/** Items of the form [algorithm id:4][length-prefixed bytes]: the signatures and the digests. */
function algorithmItems(buf: Buffer): { id: number; value: Buffer }[] | null {
  const items = lpItems(buf);
  if (!items) return null;
  const out: { id: number; value: Buffer }[] = [];
  for (const item of items) {
    const value = lpField(item, 4);
    if (!value) return null;
    out.push({ id: item.readUInt32LE(0), value: value[0] });
  }
  return out;
}

interface SignatureAlgorithm {
  hash: 'sha256' | 'sha512';
  keyType: 'rsa' | 'ec' | 'dsa';
  /** RSA-PSS salt length; the other algorithms have none. */
  pssSalt?: number;
}

/**
 * The APK Signature Scheme v2/v3 algorithms whose content digest is the chunked one. The fs-verity
 * variants (0x0421, 0x0423, 0x0425) are not here: apksigner adds them only on request, and always
 * next to one of these.
 */
const SIGNATURE_ALGORITHMS = new Map<number, SignatureAlgorithm>([
  [0x0101, { hash: 'sha256', keyType: 'rsa', pssSalt: 32 }],
  [0x0102, { hash: 'sha512', keyType: 'rsa', pssSalt: 64 }],
  [0x0103, { hash: 'sha256', keyType: 'rsa' }],
  [0x0104, { hash: 'sha512', keyType: 'rsa' }],
  [0x0201, { hash: 'sha256', keyType: 'ec' }],
  [0x0202, { hash: 'sha512', keyType: 'ec' }],
  [0x0301, { hash: 'sha256', keyType: 'dsa' }],
]);

/** The parts of the file the signature covers: everything but the signing block itself. */
interface SignedSections {
  /** Zip entries, central directory, end of central directory (with its offset normalised). */
  sections: Buffer[];
  /** The value of each block in the signing block, first one wins, as on Android. */
  blocks: Map<number, Buffer>;
}

/**
 * The signing block sits immediately before the zip central directory:
 *   [size:8][pairs…][size:8]["APK Sig Block 42":16]
 * and each pair is [len:8][id:4][value:len-4].
 */
function readSigningBlock(buf: Buffer): SignedSections | null {
  const eocd = findEocd(buf);
  if (eocd < 0) return null;
  const cdSize = buf.readUInt32LE(eocd + 12);
  const cdOffset = buf.readUInt32LE(eocd + 16);
  // Nothing may sit between or after the signed sections, or it would go unverified.
  if (cdOffset + cdSize !== eocd) return null;
  if (eocd + 22 + buf.readUInt16LE(eocd + 20) !== buf.length) return null;
  // The 24 bytes before the central directory must be [size:8][magic:16].
  if (cdOffset < 32 || buf.toString('latin1', cdOffset - 16, cdOffset) !== APK_SIG_BLOCK_MAGIC) return null;
  const blockSize = Number(buf.readBigUInt64LE(cdOffset - 24));
  const blockStart = cdOffset - blockSize - 8;
  if (blockSize < 24 || blockStart < 0) return null;
  // The size at the start of the block must match the one at the end.
  if (Number(buf.readBigUInt64LE(blockStart)) !== blockSize) return null;

  const blocks = new Map<number, Buffer>();
  const pairs = buf.subarray(blockStart + 8, cdOffset - 24);
  for (let p = 0; p < pairs.length; ) {
    const pair = lp64Field(pairs, p);
    if (!pair || pair[0].length < 4) return null;
    const id = pair[0].readUInt32LE(0);
    if (!blocks.has(id)) blocks.set(id, pair[0].subarray(4));
    p = pair[1];
  }

  // The signer digested the file as it was before the block was inserted, so the directory offset
  // has to read as if the block were not there.
  const end = Buffer.from(buf.subarray(eocd));
  end.writeUInt32LE(blockStart, 16);
  return { sections: [buf.subarray(0, blockStart), buf.subarray(cdOffset, eocd), end], blocks };
}

const CONTENT_CHUNK = 1024 * 1024;

/** The v2/v3 content digest: each 1 MB chunk hashed on its own, then the hashes hashed together. */
function contentDigest(sections: Buffer[], hash: 'sha256' | 'sha512'): Buffer {
  const chunkHashes: Buffer[] = [];
  for (const section of sections) {
    for (let at = 0; at < section.length; at += CONTENT_CHUNK) {
      const chunk = section.subarray(at, at + CONTENT_CHUNK);
      const prefix = Buffer.alloc(5, 0xa5);
      prefix.writeUInt32LE(chunk.length, 1);
      chunkHashes.push(createHash(hash).update(prefix).update(chunk).digest());
    }
  }
  const prefix = Buffer.alloc(5, 0x5a);
  prefix.writeUInt32LE(chunkHashes.length, 1);
  const top = createHash(hash).update(prefix);
  for (const h of chunkHashes) top.update(h);
  return top.digest();
}

/**
 * The SHA-256 fingerprint (lowercase hex) of the APK's signing certificate, or null when the APK
 * is unsigned, or its v2/v3 signature does not verify. A certificate is public, so finding one in
 * the file proves nothing: the key in it must have signed the signer block, and the digests in
 * that block must match the rest of the file.
 *
 * v3 wins over v2, as on every phone the app supports (Android 9+). It matters because SafeFrame's
 * releases are key-rotated: v2 carries the old key and v3 the new one. A v3 block that does not
 * verify is a refusal, never a reason to fall back to v2.
 */
export function readApkSigningCertSha256(buf: Buffer): string | null {
  const signed = readSigningBlock(buf);
  if (!signed) return null;
  const v3 = signed.blocks.get(ID_V3_SIGNATURE);
  const value = v3 ?? signed.blocks.get(ID_V2_SIGNATURE);
  if (!value) return null;
  const cert = verifiedSignerCertificate(value, v3 !== undefined, signed.sections);
  return cert && createHash('sha256').update(cert).digest('hex');
}

/**
 * The certificate (DER) of the only signer in a v2/v3 block, once everything about it verified.
 *   signer v2:     [signedData][signatures][publicKey]
 *   signer v3:     [signedData][minSdk:4][maxSdk:4][signatures][publicKey]
 *   signedData v2: [digests][certificates][attributes]
 *   signedData v3: [digests][certificates][minSdk:4][maxSdk:4][attributes]
 * An APK with several signers is refused: a single fingerprint cannot describe it, and the release
 * build never makes one (gradle/rotate-signing.gradle).
 */
function verifiedSignerCertificate(value: Buffer, isV3: boolean, sections: Buffer[]): Buffer | null {
  const signersField = lpField(value, 0);
  const signers = signersField && lpItems(signersField[0]);
  if (!signers || signers.length !== 1) return null;
  const signer = signers[0]!;

  const signedField = lpField(signer, 0);
  if (!signedField) return null;
  const [signedData, afterSigned] = signedField;
  const signaturesField = lpField(signer, afterSigned + (isV3 ? 8 : 0));
  if (!signaturesField) return null;
  const publicKeyField = lpField(signer, signaturesField[1]);
  if (!publicKeyField) return null;

  const digestsField = lpField(signedData, 0);
  if (!digestsField) return null;
  const certsField = lpField(signedData, digestsField[1]);
  if (!certsField) return null;
  if (isV3) {
    // The SDK range outside the signed data is only a copy; Android refuses a mismatch as well.
    const inner = signedData.subarray(certsField[1], certsField[1] + 8);
    if (inner.length !== 8 || !inner.equals(signer.subarray(afterSigned, afterSigned + 8))) return null;
  }

  const signatures = algorithmItems(signaturesField[0]);
  const digests = algorithmItems(digestsField[0]);
  const cert = lpItems(certsField[0])?.[0];
  if (!signatures || !digests || !cert) return null;
  // Both lists must name the same algorithms, or a digest could be listed that nothing vouches for.
  if (signatures.length !== digests.length || signatures.some((s, i) => s.id !== digests[i]!.id)) return null;

  let key: KeyObject;
  try {
    key = new X509Certificate(cert).publicKey;
    if (!createPublicKey({ key: publicKeyField[0], format: 'der', type: 'spki' }).equals(key)) return null;
  } catch {
    return null;
  }

  let verified = 0;
  for (const [i, signature] of signatures.entries()) {
    const algorithm = SIGNATURE_ALGORITHMS.get(signature.id);
    if (!algorithm) continue;
    // The signature first: it is cheap, and the content digest of a large APK is not.
    if (!signatureMatches(algorithm, key, signedData, signature.value)) return null;
    if (!contentDigest(sections, algorithm.hash).equals(digests[i]!.value)) return null;
    verified++;
  }
  return verified > 0 ? cert : null;
}

function signatureMatches(algorithm: SignatureAlgorithm, key: KeyObject, data: Buffer, signature: Buffer): boolean {
  if (key.asymmetricKeyType !== algorithm.keyType) return false;
  try {
    if (algorithm.keyType !== 'rsa') return verify(algorithm.hash, data, key, signature);
    const padding =
      algorithm.pssSalt === undefined
        ? { padding: constants.RSA_PKCS1_PADDING }
        : { padding: constants.RSA_PKCS1_PSS_PADDING, saltLength: algorithm.pssSalt };
    return verify(algorithm.hash, data, { key, ...padding }, signature);
  } catch {
    return false;
  }
}

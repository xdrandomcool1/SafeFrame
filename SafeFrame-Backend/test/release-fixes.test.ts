import {
  constants,
  createHash,
  generateKeyPairSync,
  sign as cryptoSign,
  X509Certificate,
  type KeyObject,
} from 'node:crypto';
import { createWriteStream, existsSync, mkdtempSync, readdirSync, readFileSync, rmSync, utimesSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { Readable } from 'node:stream';
import { crc32, deflateRawSync } from 'node:zlib';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  publishRelease,
  publishReleaseStream,
  type Channel,
  type Published,
} from '../src/releases/admin-release-publisher.js';
import { readApk, readApkSigningCertSha256, readBinaryManifest, zipEntries, zipRead } from '../src/releases/apk-reader.js';
import { releasesFrom } from '../src/releases/app-update-releases.js';

/**
 * Regression tests for the release publishing fixes: a stale universal build under a new
 * versionCode, the APK signature check, the streaming path's missing checks, the release cache and
 * the manifest parser's bounds. The APKs are built here and really signed (keys made on the fly),
 * so the v2/v3 verification is exercised end to end.
 */

// Only to see how the upload's temp file is opened; the real implementation still runs.
vi.mock('node:fs', async (importOriginal) => {
  const actual = await importOriginal<typeof import('node:fs')>();
  return { ...actual, createWriteStream: vi.fn(actual.createWriteStream) };
});

const PACKAGE = 'com.childsafety.engine';
const sha = (b: Buffer) => createHash('sha256').update(b).digest('hex');

// ------------------------------------------------------------------ APK building

const u16 = (n: number) => {
  const b = Buffer.alloc(2);
  b.writeUInt16LE(n);
  return b;
};
const u32 = (n: number) => {
  const b = Buffer.alloc(4);
  b.writeUInt32LE(n >>> 0);
  return b;
};
const u64 = (n: number) => {
  const b = Buffer.alloc(8);
  b.writeBigUInt64LE(BigInt(n));
  return b;
};
const lp = (...parts: Buffer[]) => {
  const body = Buffer.concat(parts);
  return Buffer.concat([u32(body.length), body]);
};
const chunk = (type: number, header: Buffer, body: Buffer) =>
  Buffer.concat([u16(type), u16(8 + header.length), u32(8 + header.length + body.length), header, body]);

/**
 * A binary AndroidManifest.xml with the three attributes the reader looks at. `repeats` adds that
 * many pool entries which all point at one 30 000 character string.
 */
function axml(versionCode: number, versionName: string, opts: { utf8?: boolean; repeats?: number } = {}): Buffer {
  const strings = ['versionCode', 'versionName', 'package', 'manifest', PACKAGE, versionName];
  const encoded: Buffer[] = strings.map((s) =>
    opts.utf8
      ? Buffer.concat([Buffer.from([s.length, s.length]), Buffer.from(s + '\0', 'utf8')])
      : Buffer.concat([u16(s.length), Buffer.from(s + '\0', 'utf16le')]),
  );
  let at = 0;
  const offsets: Buffer[] = encoded.map((e) => u32((at += e.length) - e.length));
  if (opts.repeats) {
    offsets.push(...Array<Buffer>(opts.repeats).fill(u32(at)));
    encoded.push(u16(30_000), Buffer.alloc(60_002, 'a'));
  }
  const poolHeader = Buffer.concat([u32(offsets.length), u32(0), u32(opts.utf8 ? 0x100 : 0), u32(28 + 4 * offsets.length), u32(0)]);
  const pool = chunk(0x0001, poolHeader, Buffer.concat([...offsets, ...encoded]));

  const attr = (name: number, raw: number, type: number, data: number) =>
    Buffer.concat([u32(-1), u32(name), u32(raw), u16(8), Buffer.from([0, type]), u32(data)]);
  const attrs = [attr(2, 4, 0x03, 4), attr(0, -1, 0x10, versionCode), attr(1, 5, 0x03, 5)];
  const ext = Buffer.concat([u32(-1), u32(3), u16(20), u16(20), u16(attrs.length), Buffer.alloc(6)]);
  const element = chunk(0x0102, Buffer.concat([u32(-1), u32(-1)]), Buffer.concat([ext, ...attrs]));
  return chunk(0x0003, Buffer.alloc(0), Buffer.concat([pool, element]));
}

interface Entry {
  name: string;
  data: Buffer;
  deflate?: boolean;
}

/** A zip, with `signingBlock` (when given) between the entries and the central directory. */
function zip(entries: Entry[], signingBlock: (parts: Buffer[]) => Buffer = () => Buffer.alloc(0)): Buffer {
  const locals: Buffer[] = [];
  const centrals: Buffer[] = [];
  let offset = 0;
  for (const { name, data, deflate } of entries) {
    const body = deflate ? deflateRawSync(data) : data;
    const shared = Buffer.concat([
      u16(20), u16(0), u16(deflate ? 8 : 0), u32(0), u32(crc32(data)), u32(body.length), u32(data.length), u16(name.length),
    ]);
    const local = Buffer.concat([u32(0x04034b50), shared, u16(0), Buffer.from(name), body]);
    centrals.push(Buffer.concat([u32(0x02014b50), u16(20), shared, Buffer.alloc(12), u32(offset), Buffer.from(name)]));
    locals.push(local);
    offset += local.length;
  }
  const head = Buffer.concat(locals);
  const directory = Buffer.concat(centrals);
  const eocd = (cdOffset: number) =>
    Buffer.concat([u32(0x06054b50), u32(0), u16(entries.length), u16(entries.length), u32(directory.length), u32(cdOffset), u16(0)]);
  const block = signingBlock([head, directory, eocd(head.length)]);
  return Buffer.concat([head, block, directory, eocd(head.length + block.length)]);
}

function apkEntries(versionCode: number, versionName: string, marker = 'arm'): Entry[] {
  return [
    { name: 'AndroidManifest.xml', data: axml(versionCode, versionName), deflate: true },
    // Over 1 MB, so the content digest has more than one chunk in its first section.
    { name: 'lib/arm64-v8a/libonnxruntime.so', data: Buffer.alloc(1_200_000, marker) },
  ];
}

const plainApk = (versionCode: number, versionName: string, marker?: string) => zip(apkEntries(versionCode, versionName, marker));

// ------------------------------------------------------------------ signing

function der(tag: number, ...parts: Buffer[]): Buffer {
  const body = Buffer.concat(parts);
  const n = body.length;
  const len = n < 0x80 ? [n] : n < 0x100 ? [0x81, n] : [0x82, n >> 8, n & 0xff];
  return Buffer.concat([Buffer.from([tag, ...len]), body]);
}

interface Key {
  privateKey: KeyObject;
  spki: Buffer;
  cert: Buffer;
}

/** A key pair with a minimal X.509 certificate around its public half. */
function makeKey(pair: { publicKey: KeyObject; privateKey: KeyObject }): Key {
  const spki = pair.publicKey.export({ type: 'spki', format: 'der' });
  const algorithm = der(0x30, Buffer.from('06092a864886f70d01010b0500', 'hex')); // sha256WithRSAEncryption
  const name = der(0x30, der(0x31, der(0x30, Buffer.from('0603550403', 'hex'), der(0x0c, Buffer.from('test')))));
  const validity = der(0x30, der(0x17, Buffer.from('250101000000Z')), der(0x17, Buffer.from('450101000000Z')));
  const tbs = der(0x30, der(0x02, Buffer.from([1])), algorithm, name, validity, name, spki);
  // Nobody checks an APK certificate's own signature: it is self-signed, the key is what counts.
  const cert = der(0x30, tbs, algorithm, der(0x03, Buffer.alloc(33)));
  expect(new X509Certificate(cert).publicKey.equals(pair.publicKey)).toBe(true);
  return { privateKey: pair.privateKey, spki, cert };
}

const oldKey = makeKey(generateKeyPairSync('rsa', { modulusLength: 2048 }));
const newKey = makeKey(generateKeyPairSync('rsa', { modulusLength: 2048 }));
const ecKey = makeKey(generateKeyPairSync('ec', { namedCurve: 'P-256' }));
const dsaKey = makeKey(generateKeyPairSync('dsa', { modulusLength: 1024, divisorLength: 160 }));

/** The content digest, written from the scheme's description, not from the code under test. */
function digestOf(sections: Buffer[], hash: string): Buffer {
  const h = (b: Buffer) => createHash(hash).update(b).digest();
  const chunks = sections.flatMap((s) => {
    const out: Buffer[] = [];
    for (let i = 0; i < s.length; i += 1 << 20) {
      const c = s.subarray(i, i + (1 << 20));
      out.push(h(Buffer.concat([Buffer.from([0xa5]), u32(c.length), c])));
    }
    return out;
  });
  return h(Buffer.concat([Buffer.from([0x5a]), u32(chunks.length), ...chunks]));
}

interface SignerOptions {
  algorithm?: number;
  /** Sign with this key while still presenting `key`'s certificate. */
  signWith?: Key;
  /** Present this public key next to `key`'s certificate. */
  publicKey?: Key;
  /** Leave the signatures out, as in a block that only copies a certificate. */
  unsigned?: boolean;
  /** A digest algorithm id that differs from the signature's. */
  digestId?: number;
  /** v3 only: the SDK range outside the signed data. */
  outerMinSdk?: number;
}

function signer(key: Key, isV3: boolean, sections: Buffer[], o: SignerOptions = {}): Buffer {
  const id = o.algorithm ?? 0x0103;
  const hash = [0x0102, 0x0104, 0x0202].includes(id) ? 'sha512' : 'sha256';
  const range = (min: number) => (isV3 ? Buffer.concat([u32(min), u32(0x7fffffff)]) : Buffer.alloc(0));
  const signedData = Buffer.concat([
    lp(lp(u32(o.digestId ?? id), lp(digestOf(sections, hash)))),
    lp(lp(key.cert)),
    range(28),
    lp(),
  ]);
  const pss = { 0x0101: 32, 0x0102: 64 }[id];
  const privateKey = (o.signWith ?? key).privateKey;
  const signature = cryptoSign(
    hash,
    signedData,
    pss ? { key: privateKey, padding: constants.RSA_PKCS1_PSS_PADDING, saltLength: pss } : privateKey,
  );
  return Buffer.concat([
    lp(signedData),
    range(o.outerMinSdk ?? 28),
    lp(...(o.unsigned ? [] : [lp(u32(id), lp(signature))])),
    lp((o.publicKey ?? key).spki),
  ]);
}

const V2 = 0x7109871a;
const V3 = 0xf05368c0;
type Blocks = (sections: Buffer[]) => [number, Buffer[]][];

function signedApk(entries: Entry[], blocks: Blocks): Buffer {
  return zip(entries, (sections) => {
    const pairs = blocks(sections).map(([id, signers]) => {
      const value = Buffer.concat([u32(id), lp(...signers.map((s) => lp(s)))]);
      return Buffer.concat([u64(value.length), value]);
    });
    const body = Buffer.concat(pairs);
    const size = u64(body.length + 24);
    return Buffer.concat([size, body, size, Buffer.from('APK Sig Block 42')]);
  });
}

/** Like SafeFrame's releases: v2 with the old key (first in the file), v3 with the new one. */
const rotatedApk = (versionCode: number, versionName: string) =>
  signedApk(apkEntries(versionCode, versionName), (s) => [
    [V2, [signer(oldKey, false, s)]],
    [V3, [signer(newKey, true, s)]],
  ]);

const v2Apk = (key: Key, o?: SignerOptions) => signedApk(apkEntries(60, '2.9.0'), (s) => [[V2, [signer(key, false, s, o)]]]);
const v3Apk = (key: Key, o?: SignerOptions) => signedApk(apkEntries(60, '2.9.0'), (s) => [[V3, [signer(key, true, s, o)]]]);

// ------------------------------------------------------------------ publishing

type Publish = (dir: string, channel: Channel, bytes: Buffer, fileName?: string) => Promise<Published>;
const buffered: Publish = (dir, channel, bytes, fileName) => publishRelease(dir, { channel, bytes, fileName });
const streamed: Publish = (dir, channel, bytes, fileName) =>
  publishReleaseStream(dir, { channel, stream: Readable.from([bytes]), fileName, maxBytes: 100 * 1024 * 1024 });

let dir: string;
const env = { cert: process.env.SF_ALLOWED_APK_CERT_SHA256, free: process.env.SF_MIN_FREE_BYTES };
const restore = (name: string, value: string | undefined) => {
  if (value === undefined) delete process.env[name];
  else process.env[name] = value;
};
beforeEach(() => {
  dir = mkdtempSync(join(tmpdir(), 'sf-release-fixes-'));
  delete process.env.SF_ALLOWED_APK_CERT_SHA256;
});
afterEach(() => {
  rmSync(dir, { recursive: true, force: true });
  restore('SF_ALLOWED_APK_CERT_SHA256', env.cert);
  restore('SF_MIN_FREE_BYTES', env.free);
});
const manifest = () => JSON.parse(readFileSync(join(dir, 'latest.json'), 'utf8'));

describe.each([
  ['publishRelease', buffered],
  ['publishReleaseStream', streamed],
])('%s', (_name, publish) => {
  it('does not carry the old universal build over to a new versionCode', async () => {
    await publish(dir, 'release', plainApk(60, '2.9.0'));
    const old = await publish(dir, 'universal', plainApk(60, '2.9.0', 'universal'));
    await publish(dir, 'release', plainApk(61, '2.9.1'));

    expect(manifest().versionCode).toBe(61);
    expect(manifest().universal).toBeUndefined();
    expect(existsSync(join(dir, old.file))).toBe(false);
    expect(await releasesFrom(dir).universalByVersionCode(61)).toBeNull();
  });

  it('keeps the universal build when the same release is uploaded again', async () => {
    await publish(dir, 'release', plainApk(60, '2.9.0'));
    const universal = await publish(dir, 'universal', plainApk(60, '2.9.0', 'universal'));
    await publish(dir, 'release', plainApk(60, '2.9.0'));

    expect(manifest().universal).toEqual({ file: universal.file, sha256: universal.sha256, size: universal.size });
    expect(await releasesFrom(dir).universalByVersionCode(60)).not.toBeNull();
  });

  it('refuses a versionName that would leave the releases directory', async () => {
    for (const bad of ['../evil', '1.0.0/../../x', '1.0.0-beta']) {
      await expect(publish(dir, 'release', plainApk(60, bad))).rejects.toMatchObject({ status: 400, code: 'bad_version_name' });
    }
    expect(readdirSync(dir)).toEqual([]);
  });

  it('checks the signing certificate against SF_ALLOWED_APK_CERT_SHA256', async () => {
    process.env.SF_ALLOWED_APK_CERT_SHA256 = sha(newKey.cert);
    await expect(publish(dir, 'release', plainApk(60, '2.9.0'))).rejects.toMatchObject({ status: 400, code: 'apk_unsigned' });
    // The allowed certificate is in the file, but its key signed nothing.
    await expect(publish(dir, 'release', v2Apk(newKey, { unsigned: true }))).rejects.toMatchObject({ code: 'apk_unsigned' });
    await expect(publish(dir, 'release', v3Apk(oldKey))).rejects.toMatchObject({ status: 403, code: 'apk_cert_not_allowed' });
    expect(readdirSync(dir)).toEqual([]);

    await expect(publish(dir, 'release', rotatedApk(60, '2.9.0'))).resolves.toMatchObject({ versionCode: 60 });
  });

  it('creates the releases directory', async () => {
    const nested = join(dir, 'not', 'there');
    await publish(nested, 'release', plainApk(60, '2.9.0'));
    expect(readdirSync(nested).sort()).toEqual(['SafeFrame-v2.9.0.apk', 'latest.json']);
  });

  it('refuses the upload when the disk is nearly full', async () => {
    process.env.SF_MIN_FREE_BYTES = String(Number.MAX_SAFE_INTEGER);
    await expect(publish(dir, 'release', plainApk(60, '2.9.0'))).rejects.toMatchObject({ status: 507, code: 'insufficient_storage' });
    expect(readdirSync(dir)).toEqual([]);
  });

  it('removes the temp files of interrupted uploads', async () => {
    for (const name of ['.upload-0123456789ab.part-stream', '.upload-0123456789ab.part', 'latest.json.part-0123456789ab']) {
      writeFileSync(join(dir, name), 'half');
    }
    await publish(dir, 'release', plainApk(60, '2.9.0'));
    expect(readdirSync(dir).sort()).toEqual(['SafeFrame-v2.9.0.apk', 'latest.json']);
  });
});

describe('publishReleaseStream temp file', () => {
  it('is named so that prune recognises it, survives another publish, and is flushed to disk', async () => {
    await buffered(dir, 'release', plainApk(60, '2.9.0'));
    const apk = plainApk(61, '2.9.1');
    const stream = new Readable({ read() {} });
    const upload = publishReleaseStream(dir, { channel: 'release', stream, maxBytes: 100 * 1024 * 1024 });
    stream.push(apk.subarray(0, 1000));
    await vi.waitFor(() => expect(readdirSync(dir).filter((f) => /^\.upload-.*\.part-/.test(f))).toHaveLength(1));

    // Another publish prunes the directory while this upload is still running.
    await buffered(dir, 'universal', plainApk(60, '2.9.0', 'universal'));
    stream.push(apk.subarray(1000));
    stream.push(null);

    await expect(upload).resolves.toMatchObject({ versionCode: 61 });
    expect(readdirSync(dir).sort()).toEqual(['SafeFrame-v2.9.1.apk', 'latest.json']);
    expect(vi.mocked(createWriteStream)).toHaveBeenLastCalledWith(expect.stringContaining('.part-'), { flush: true });
  });
});

describe('readApkSigningCertSha256', () => {
  it('prefers the v3 signer of a key-rotated APK over the v2 one', () => {
    expect(readApkSigningCertSha256(rotatedApk(60, '2.9.0'))).toBe(sha(newKey.cert));
    expect(readApkSigningCertSha256(v2Apk(oldKey))).toBe(sha(oldKey.cert));
  });

  it.each([
    ['RSA-PSS SHA-256', 0x0101, newKey],
    ['RSA-PSS SHA-512', 0x0102, newKey],
    ['RSA PKCS#1 SHA-256', 0x0103, newKey],
    ['RSA PKCS#1 SHA-512', 0x0104, newKey],
    ['ECDSA SHA-256', 0x0201, ecKey],
    ['ECDSA SHA-512', 0x0202, ecKey],
    ['DSA SHA-256', 0x0301, dsaKey],
  ])('verifies %s', (_name, algorithm, key) => {
    expect(readApkSigningCertSha256(v2Apk(key, { algorithm }))).toBe(sha(key.cert));
    expect(readApkSigningCertSha256(v3Apk(key, { algorithm }))).toBe(sha(key.cert));
    expect(readApkSigningCertSha256(v3Apk(key, { algorithm, signWith: key === newKey ? oldKey : newKey }))).toBeNull();
  });

  it('refuses a certificate whose key did not sign the block', () => {
    for (const make of [v2Apk, v3Apk]) {
      expect(readApkSigningCertSha256(make(newKey, { unsigned: true }))).toBeNull();
      expect(readApkSigningCertSha256(make(newKey, { signWith: oldKey }))).toBeNull();
      // The attacker's own key next to the copied certificate.
      expect(readApkSigningCertSha256(make(newKey, { signWith: oldKey, publicKey: oldKey }))).toBeNull();
    }
  });

  it('refuses a genuine signing block moved onto other content', () => {
    let stolen: [number, Buffer[]][] = [];
    signedApk(apkEntries(60, '2.9.0'), (s) => (stolen = [[V3, [signer(newKey, true, s)]]]));
    expect(readApkSigningCertSha256(signedApk(apkEntries(60, '2.9.0'), () => stolen))).toBe(sha(newKey.cert));
    expect(readApkSigningCertSha256(signedApk(apkEntries(60, '2.9.0', 'evil'), () => stolen))).toBeNull();
  });

  it('refuses a change in any signed section, and bytes added around them', () => {
    const apk = rotatedApk(60, '2.9.0');
    const eocd = apk.length - 22;
    const directory = apk.readUInt32LE(eocd + 16);
    for (const at of [10, 1_100_000, directory + 12, eocd + 4]) {
      const changed = Buffer.from(apk);
      changed[at]! ^= 1;
      expect(readApkSigningCertSha256(changed)).toBeNull();
    }
    expect(readApkSigningCertSha256(Buffer.concat([apk, Buffer.from('x')]))).toBeNull();
  });

  it('does not fall back to v2 when the v3 signature is broken', () => {
    const apk = signedApk(apkEntries(60, '2.9.0'), (s) => [
      [V2, [signer(oldKey, false, s)]],
      [V3, [signer(newKey, true, s, { signWith: oldKey })]],
    ]);
    expect(readApkSigningCertSha256(apk)).toBeNull();
  });

  it('refuses inconsistent signers, several signers and unknown algorithms', () => {
    expect(readApkSigningCertSha256(v3Apk(newKey, { digestId: 0x0104 }))).toBeNull();
    expect(readApkSigningCertSha256(v3Apk(newKey, { outerMinSdk: 30 }))).toBeNull();
    expect(readApkSigningCertSha256(v3Apk(newKey, { algorithm: 0x0999 }))).toBeNull();
    const two = signedApk(apkEntries(60, '2.9.0'), (s) => [[V2, [signer(newKey, false, s), signer(oldKey, false, s)]]]);
    expect(readApkSigningCertSha256(two)).toBeNull();
  });

  it('answers null, never throws, for a damaged signing block', () => {
    const apk = zip([{ name: 'AndroidManifest.xml', data: axml(60, '2.9.0') }], (s) => {
      const value = Buffer.concat([u32(V3), lp(lp(signer(newKey, true, s)))]);
      const size = u64(value.length + 32);
      return Buffer.concat([size, u64(value.length), value, size, Buffer.from('APK Sig Block 42')]);
    });
    expect(readApkSigningCertSha256(apk)).toBe(sha(newKey.cert));
    const directory = apk.readUInt32LE(apk.length - 6);
    for (let at = directory - 2000; at < directory; at++) {
      if (at < 0) continue;
      const damaged = Buffer.from(apk);
      damaged[at] = 0xff;
      expect(() => readApkSigningCertSha256(damaged)).not.toThrow();
    }
  });
});

describe('releasesFrom cache', () => {
  const apk = Buffer.from('stable apk');
  const universal = Buffer.from('universal apk');
  const block = (file: string, bytes: Buffer) => ({ file, sha256: sha(bytes), size: bytes.length });
  const stable = { versionCode: 60, versionName: '2.9.0', ...block('SafeFrame-v2.9.0.apk', apk) };

  it('shows the universal build once its copy finishes', async () => {
    writeFileSync(join(dir, 'SafeFrame-v2.9.0.apk'), apk);
    writeFileSync(join(dir, 'latest.json'), JSON.stringify({ ...stable, universal: block('SafeFrame-v2.9.0-universal.apk', universal) }));
    const source = releasesFrom(dir);
    expect((await source.releases()).stable).not.toBeNull();
    expect((await source.releases()).universal).toBeNull();

    writeFileSync(join(dir, 'SafeFrame-v2.9.0-universal.apk'), universal);
    expect((await source.releases()).universal).not.toBeNull();
  });

  it('reads a manifest rewritten within the same mtime again', async () => {
    const path = join(dir, 'latest.json');
    const when = new Date(1_700_000_000_000);
    const write = (notes: string) => {
      writeFileSync(path, JSON.stringify({ ...stable, notes }));
      utimesSync(path, when, when);
    };
    writeFileSync(join(dir, 'SafeFrame-v2.9.0.apk'), apk);
    const source = releasesFrom(dir);
    write('short');
    expect((await source.latest())?.notes).toBe('short');
    write('a longer note');
    expect((await source.latest())?.notes).toBe('a longer note');
  });
});

describe('manifest parsing limits', () => {
  it.each([false, true])('reads a whole manifest and answers null for every truncation (utf8: %s)', (utf8) => {
    const good = axml(60, '2.9.0', { utf8 });
    expect(readBinaryManifest(good)).toEqual({ packageName: PACKAGE, versionCode: 60, versionName: '2.9.0' });
    for (let n = 0; n < good.length; n++) {
      const cut = Buffer.from(good.subarray(0, n));
      expect(readBinaryManifest(cut)).toBeNull();
      // The same, with a document size that matches the cut, so the inner checks are reached.
      if (n >= 8) {
        cut.writeUInt32LE(n, 4);
        expect(readBinaryManifest(cut)).toBeNull();
      }
    }
  });

  it.each([false, true])('never throws on a damaged manifest (utf8: %s)', (utf8) => {
    const good = axml(60, '2.9.0', { utf8 });
    for (let at = 0; at < good.length; at++) {
      for (const value of [0x00, 0x7f, 0x80, 0xff]) {
        const damaged = Buffer.from(good);
        damaged[at] = value;
        expect(() => readBinaryManifest(damaged)).not.toThrow();
        if (at + 4 <= good.length) {
          damaged.fill(value, at, at + 4);
          expect(() => readBinaryManifest(damaged)).not.toThrow();
        }
      }
    }
  });

  it('refuses a string pool chunk too small for its own header', () => {
    // 8 bytes, at the very end of the document: reading its count used to throw a RangeError.
    expect(readBinaryManifest(chunk(0x0003, Buffer.alloc(0), chunk(0x0001, Buffer.alloc(0), Buffer.alloc(0))))).toBeNull();
  });

  it('refuses a pool that repeats one long string thousands of times', () => {
    // 100 KB in the file, 120 MB once decoded; the rest of the document is a valid manifest.
    expect(readBinaryManifest(axml(60, '2.9.0', { repeats: 1 }))).toMatchObject({ versionCode: 60 });
    expect(readBinaryManifest(axml(60, '2.9.0', { repeats: 2_000 }))).toBeNull();
  });

  it('refuses a zip bomb in place of the manifest', () => {
    const bomb = zip([{ name: 'AndroidManifest.xml', data: Buffer.alloc(64 * 1024 * 1024), deflate: true }]);
    expect(bomb.length).toBeLessThan(100_000);
    // The length, not the buffer: a failure would make vitest print all 64 MB and run out of memory.
    expect(zipRead(bomb, zipEntries(bomb)![0]!)?.length).toBeUndefined();
    expect(readApk(bomb)).toBeNull();
    const fits = zip([{ name: 'AndroidManifest.xml', data: Buffer.alloc(1024 * 1024), deflate: true }]);
    expect(zipRead(fits, zipEntries(fits)![0]!)).toHaveLength(1024 * 1024);
  });
});

import { createHash } from 'node:crypto';
import { mkdtempSync, readFileSync, readdirSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { Readable } from 'node:stream';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import {
  publishRelease,
  publishReleaseStream,
  PublishError,
} from '../src/releases/admin-release-publisher.js';

/**
 * Tests for the streaming publish path (docs/BACKEND_UPLOAD_STREAMING.md §1):
 * publishReleaseStream pipes an upload to disk with constant memory and an incremental SHA-256,
 * enforces a byte cap, and leaves no trace on rejection — same guarantees as the buffered path.
 *
 * The APK fixtures are built by the same fakeApk helper as admin-publish.test.ts (a real zip
 * with a real binary AndroidManifest.xml).
 */

const PACKAGE = 'com.childsafety.engine';

// --- fake APK construction (same approach as admin-publish.test.ts) ---

function axml(packageName: string, versionCode: number, versionName: string): Buffer {
  const strings = ['versionCode', 'versionName', 'package', 'manifest', packageName, versionName];
  const idx = (s: string) => strings.indexOf(s);
  const encoded = strings.map((s) => {
    const body = Buffer.from(s, 'utf16le');
    const len = Buffer.alloc(2);
    len.writeUInt16LE(s.length);
    return Buffer.concat([len, body, Buffer.alloc(2)]);
  });
  const poolHeaderSize = 28;
  const offsets: Buffer[] = [];
  let offset = 0;
  for (const e of encoded) {
    const b = Buffer.alloc(4);
    b.writeUInt32LE(offset, 0);
    offsets.push(b);
    offset += e.length;
  }
  const stringsData = Buffer.concat(encoded);
  const stringsStart = poolHeaderSize + offsets.length * 4;
  const poolSize = stringsStart + stringsData.length;
  const pool = Buffer.alloc(poolSize);
  pool.writeUInt16LE(0x0001, 0);
  pool.writeUInt16LE(poolHeaderSize, 2);
  pool.writeUInt32LE(poolSize, 4);
  pool.writeUInt32LE(strings.length, 8);
  pool.writeUInt32LE(stringsStart, 20);
  offsets.forEach((b, i) => b.copy(pool, poolHeaderSize + i * 4));
  stringsData.copy(pool, stringsStart);

  const attrs: [string, number, number][] = [
    ['package', idx(packageName), idx(packageName)],
    ['versionCode', -1, versionCode],
    ['versionName', idx(versionName), idx(versionName)],
  ];
  const attrSize = 20;
  const nodeHeader = 16;
  const attrStart = 20;
  const elemSize = nodeHeader + attrStart + attrs.length * attrSize;
  const elem = Buffer.alloc(elemSize);
  elem.writeUInt16LE(0x0102, 0);
  elem.writeUInt16LE(nodeHeader, 2);
  elem.writeUInt32LE(elemSize, 4);
  elem.writeInt32LE(-1, 8);
  elem.writeInt32LE(-1, 12);
  elem.writeInt32LE(-1, nodeHeader);
  elem.writeUInt32LE(idx('manifest'), nodeHeader + 4);
  elem.writeUInt16LE(attrStart, nodeHeader + 8);
  elem.writeUInt16LE(attrSize, nodeHeader + 10);
  elem.writeUInt16LE(attrs.length, nodeHeader + 12);
  attrs.forEach(([name, raw, data], i) => {
    const at = nodeHeader + attrStart + i * attrSize;
    elem.writeInt32LE(-1, at);
    elem.writeUInt32LE(idx(name), at + 4);
    elem.writeInt32LE(raw, at + 8);
    elem.writeUInt16LE(8, at + 12);
    elem[at + 15] = 0x03;
    elem.writeUInt32LE(data, at + 16);
  });
  const vc = nodeHeader + attrStart + 1 * attrSize;
  elem[vc + 15] = 0x10;

  const header = Buffer.alloc(8);
  header.writeUInt16LE(0x0003, 0);
  header.writeUInt16LE(8, 2);
  header.writeUInt32LE(8 + poolSize + elemSize, 4);
  return Buffer.concat([header, pool, elem]);
}

let crcTable: Uint32Array | null = null;
function crc32(buf: Buffer): number {
  if (!crcTable) {
    crcTable = new Uint32Array(256);
    for (let n = 0; n < 256; n++) {
      let c = n;
      for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
      crcTable[n] = c >>> 0;
    }
  }
  let c = 0xffffffff;
  for (const byte of buf) c = crcTable[(c ^ byte) & 0xff]! ^ (c >>> 8);
  return (c ^ 0xffffffff) >>> 0;
}

function zip(entries: [string, Buffer][]): Buffer {
  const locals: Buffer[] = [];
  const centrals: Buffer[] = [];
  let offset = 0;
  for (const [name, data] of entries) {
    const nameBytes = Buffer.from(name, 'utf8');
    const crc = crc32(data);
    const local = Buffer.alloc(30 + nameBytes.length);
    local.writeUInt32LE(0x04034b50, 0);
    local.writeUInt16LE(20, 4);
    local.writeUInt32LE(crc, 14);
    local.writeUInt32LE(data.length, 18);
    local.writeUInt32LE(data.length, 22);
    local.writeUInt16LE(nameBytes.length, 26);
    nameBytes.copy(local, 30);
    locals.push(local, data);

    const central = Buffer.alloc(46 + nameBytes.length);
    central.writeUInt32LE(0x02014b50, 0);
    central.writeUInt16LE(20, 4);
    central.writeUInt16LE(20, 6);
    central.writeUInt32LE(crc, 16);
    central.writeUInt32LE(data.length, 20);
    central.writeUInt32LE(data.length, 24);
    central.writeUInt16LE(nameBytes.length, 28);
    central.writeUInt32LE(offset, 42);
    nameBytes.copy(central, 46);
    centrals.push(central);

    offset += local.length + data.length;
  }
  const dir = Buffer.concat(centrals);
  const eocd = Buffer.alloc(22);
  eocd.writeUInt32LE(0x06054b50, 0);
  eocd.writeUInt16LE(entries.length, 8);
  eocd.writeUInt16LE(entries.length, 10);
  eocd.writeUInt32LE(dir.length, 12);
  eocd.writeUInt32LE(offset, 16);
  return Buffer.concat([...locals, dir, eocd]);
}

function fakeApk(opts: {
  versionCode: number;
  versionName: string;
  abis?: string[];
  packageName?: string;
  /** Pad the APK to roughly this many bytes with a stored dummy entry. */
  padTo?: number;
}): Buffer {
  const { versionCode, versionName, abis = ['arm64-v8a', 'armeabi-v7a'], packageName = PACKAGE, padTo } = opts;
  const entries: [string, Buffer][] = [
    ['AndroidManifest.xml', axml(packageName, versionCode, versionName)],
    ['classes.dex', Buffer.from('dex\n035\0 not really')],
  ];
  for (const abi of abis) entries.push([`lib/${abi}/libonnxruntime.so`, Buffer.from(`so for ${abi}`)]);
  if (padTo) {
    const current = entries.reduce((n, [, b]) => n + b.length + 100, 0);
    if (padTo > current) entries.push(['assets/padding.bin', Buffer.alloc(padTo - current, 0xab)]);
  }
  return zip(entries);
}

/** A Readable that yields `chunkSize`-byte chunks, like a multipart file stream. */
function chunkedStream(buf: Buffer, chunkSize = 64 * 1024): Readable {
  let offset = 0;
  return new Readable({
    read() {
      if (offset >= buf.length) {
        this.push(null);
        return;
      }
      const end = Math.min(offset + chunkSize, buf.length);
      this.push(buf.subarray(offset, end));
      offset = end;
    },
  });
}

const MAX_BYTES = 150 * 1024 * 1024;

describe('publishReleaseStream', () => {
  let dir: string;

  beforeEach(() => {
    dir = mkdtempSync(join(tmpdir(), 'sf-pubstream-'));
  });
  afterEach(() => {
    rmSync(dir, { recursive: true, force: true });
  });

  it('publishes a streamed APK identically to the buffered path', async () => {
    const apk = fakeApk({ versionCode: 60, versionName: '2.9.0' });
    const published = await publishReleaseStream(dir, {
      channel: 'release',
      stream: chunkedStream(apk),
      fileName: 'SafeFrame-v2.9.0.apk',
      notes: 'streamed',
      maxBytes: MAX_BYTES,
    });

    expect(published.versionCode).toBe(60);
    expect(published.versionName).toBe('2.9.0');
    expect(published.channel).toBe('release');
    expect(published.file).toBe('SafeFrame-v2.9.0.apk');
    expect(published.sha256).toBe(createHash('sha256').update(apk).digest('hex'));
    expect(published.size).toBe(apk.length);

    // The file on disk is byte-identical to what was streamed.
    expect(readFileSync(join(dir, 'SafeFrame-v2.9.0.apk')).equals(apk)).toBe(true);

    // The manifest was written.
    const manifest = JSON.parse(readFileSync(join(dir, 'latest.json'), 'utf8'));
    expect(manifest.versionCode).toBe(60);
    expect(manifest.sha256).toBe(published.sha256);
    expect(manifest.notes).toBe('streamed');

    // No temp files left behind.
    expect(readdirSync(dir).filter((f) => f.includes('.part') || f.startsWith('.upload-'))).toEqual([]);
  });

  it('produces the same result as publishRelease for the same bytes', async () => {
    const apk = fakeApk({ versionCode: 60, versionName: '2.9.0' });

    const dirA = mkdtempSync(join(tmpdir(), 'sf-pubstream-a-'));
    const dirB = mkdtempSync(join(tmpdir(), 'sf-pubstream-b-'));
    try {
      const streamed = await publishReleaseStream(dirA, {
        channel: 'release',
        stream: chunkedStream(apk, 4096), // small chunks: exercise the incremental hash
        fileName: 'SafeFrame-v2.9.0.apk',
        maxBytes: MAX_BYTES,
      });
      const buffered = await publishRelease(dirB, {
        channel: 'release',
        bytes: apk,
        fileName: 'SafeFrame-v2.9.0.apk',
      });
      expect(streamed.sha256).toBe(buffered.sha256);
      expect(streamed.size).toBe(buffered.size);
      expect(streamed.versionCode).toBe(buffered.versionCode);
      expect(streamed.file).toBe(buffered.file);
    } finally {
      rmSync(dirA, { recursive: true, force: true });
      rmSync(dirB, { recursive: true, force: true });
    }
  });

  it('rejects a stream that exceeds maxBytes with 413 too_large and leaves no file', async () => {
    const apk = fakeApk({ versionCode: 60, versionName: '2.9.0', padTo: 1024 * 1024 });
    const tinyCap = 100 * 1024; // 100 KB cap, 1 MB upload

    await expect(
      publishReleaseStream(dir, {
        channel: 'release',
        stream: chunkedStream(apk),
        maxBytes: tinyCap,
      }),
    ).rejects.toMatchObject({ status: 413, code: 'too_large' satisfies string });

    // No APK, no manifest, no temp file left behind.
    expect(readdirSync(dir).filter((f) => f.endsWith('.apk') || f === 'latest.json')).toEqual([]);
    expect(readdirSync(dir).filter((f) => f.startsWith('.upload-'))).toEqual([]);
  });

  it('rejects an empty stream with 400 empty_file', async () => {
    await expect(
      publishReleaseStream(dir, {
        channel: 'release',
        stream: chunkedStream(Buffer.alloc(0)),
        maxBytes: MAX_BYTES,
      }),
    ).rejects.toMatchObject({ status: 400, code: 'empty_file' });
    expect(readdirSync(dir).filter((f) => f.startsWith('.upload-'))).toEqual([]);
  });

  it('rejects a non-APK stream with 400 not_an_apk and leaves no trace', async () => {
    await expect(
      publishReleaseStream(dir, {
        channel: 'release',
        stream: chunkedStream(Buffer.from('this is not a zip file at all')),
        maxBytes: MAX_BYTES,
      }),
    ).rejects.toMatchObject({ status: 400, code: 'not_an_apk' });
    expect(readdirSync(dir).filter((f) => f.endsWith('.apk') || f === 'latest.json')).toEqual([]);
    expect(readdirSync(dir).filter((f) => f.startsWith('.upload-'))).toEqual([]);
  });

  it('rejects a wrong-package APK and leaves the previous release untouched', async () => {
    // Publish a valid release first.
    const good = fakeApk({ versionCode: 60, versionName: '2.9.0' });
    await publishReleaseStream(dir, {
      channel: 'release',
      stream: chunkedStream(good),
      fileName: 'SafeFrame-v2.9.0.apk',
      maxBytes: MAX_BYTES,
    });

    // Now try a wrong-package upload.
    const bad = fakeApk({ versionCode: 61, versionName: '2.9.1', packageName: 'com.example.evil' });
    await expect(
      publishReleaseStream(dir, {
        channel: 'release',
        stream: chunkedStream(bad),
        maxBytes: MAX_BYTES,
      }),
    ).rejects.toMatchObject({ status: 400, code: 'wrong_package' });

    // The previous release is still the live one.
    const manifest = JSON.parse(readFileSync(join(dir, 'latest.json'), 'utf8'));
    expect(manifest.versionCode).toBe(60);
    expect(readdirSync(dir).filter((f) => f.startsWith('.upload-'))).toEqual([]);
  });

  it('refuses a downgrade and a version clash, like the buffered path', async () => {
    const v60 = fakeApk({ versionCode: 60, versionName: '2.9.0' });
    await publishReleaseStream(dir, {
      channel: 'release',
      stream: chunkedStream(v60),
      fileName: 'SafeFrame-v2.9.0.apk',
      maxBytes: MAX_BYTES,
    });

    const v59 = fakeApk({ versionCode: 59, versionName: '2.8.9' });
    await expect(
      publishReleaseStream(dir, { channel: 'release', stream: chunkedStream(v59), maxBytes: MAX_BYTES }),
    ).rejects.toMatchObject({ status: 409, code: 'downgrade' });

    const v60other = fakeApk({ versionCode: 60, versionName: '2.9.0', abis: ['x86_64'] });
    await expect(
      publishReleaseStream(dir, { channel: 'release', stream: chunkedStream(v60other), maxBytes: MAX_BYTES }),
    ).rejects.toMatchObject({ status: 409, code: 'version_exists' });

    // Re-uploading the identical APK is fine (operator retry).
    const retry = await publishReleaseStream(dir, {
      channel: 'release',
      stream: chunkedStream(v60),
      fileName: 'SafeFrame-v2.9.0.apk',
      maxBytes: MAX_BYTES,
    });
    expect(retry.versionCode).toBe(60);
  });

  it('publishes a universal build only over the matching stable version', async () => {
    const universal = fakeApk({ versionCode: 60, versionName: '2.9.0', abis: ['arm64-v8a', 'armeabi-v7a', 'x86_64'] });

    // Universal before any stable release: refused.
    await expect(
      publishReleaseStream(dir, { channel: 'universal', stream: chunkedStream(universal), maxBytes: MAX_BYTES }),
    ).rejects.toMatchObject({ status: 409, code: 'publish_release_first' });

    const stable = fakeApk({ versionCode: 60, versionName: '2.9.0' });
    await publishReleaseStream(dir, {
      channel: 'release',
      stream: chunkedStream(stable),
      fileName: 'SafeFrame-v2.9.0.apk',
      maxBytes: MAX_BYTES,
    });

    const mismatched = fakeApk({ versionCode: 61, versionName: '2.9.1', abis: ['x86_64'] });
    await expect(
      publishReleaseStream(dir, { channel: 'universal', stream: chunkedStream(mismatched), maxBytes: MAX_BYTES }),
    ).rejects.toMatchObject({ status: 409, code: 'version_mismatch' });

    const ok = await publishReleaseStream(dir, {
      channel: 'universal',
      stream: chunkedStream(universal),
      fileName: 'SafeFrame-v2.9.0-universal.apk',
      maxBytes: MAX_BYTES,
    });
    expect(ok.channel).toBe('universal');
    const manifest = JSON.parse(readFileSync(join(dir, 'latest.json'), 'utf8'));
    expect(manifest.universal.sha256).toBe(ok.sha256);
    expect(manifest.versionCode).toBe(60);
  });

  it('handles a large streamed upload in small chunks without buffering it all', async () => {
    // ~8 MB APK streamed in 16 KB chunks: the incremental hash must match the one-shot hash.
    const apk = fakeApk({ versionCode: 62, versionName: '2.9.2', padTo: 8 * 1024 * 1024 });
    const published = await publishReleaseStream(dir, {
      channel: 'release',
      stream: chunkedStream(apk, 16 * 1024),
      fileName: 'SafeFrame-v2.9.2.apk',
      maxBytes: MAX_BYTES,
    });
    expect(published.size).toBe(apk.length);
    expect(published.sha256).toBe(createHash('sha256').update(apk).digest('hex'));
    expect(readFileSync(join(dir, 'SafeFrame-v2.9.2.apk')).equals(apk)).toBe(true);
  });

  it('PublishError carries status and code for the HTTP layer to map', async () => {
    const err = new PublishError(413, 'too_large');
    expect(err.status).toBe(413);
    expect(err.code).toBe('too_large');
    expect(err.message).toBe('too_large');
    expect(err instanceof Error).toBe(true);
  });
});

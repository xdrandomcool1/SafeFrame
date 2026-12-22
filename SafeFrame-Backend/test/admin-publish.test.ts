import { createHash } from 'node:crypto';
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import type { FastifyInstance } from 'fastify';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { buildApp } from '../src/api/http-routes.js';
import { readApk } from '../src/releases/apk-reader.js';
import { RecordingPushSender } from '../src/notifications/push-notifications.js';
import { releasesFrom } from '../src/releases/app-update-releases.js';
import { MemoryStore } from '../src/database/in-memory-store.js';

/**
 * Relay 1.9.0: publishing a release from the website (docs/OPERATIONS_AND_DEPLOY_GUIDE.md "Publishing from the
 * website"). The APKs here are built by `fakeApk` — a real zip with a real binary
 * AndroidManifest.xml, so the manifest reader is exercised, not stubbed. `readApk` is separately
 * checked against the APKs the Gradle build produces.
 */

const PACKAGE = 'com.childsafety.engine';

/** A binary AndroidManifest.xml (AXML) with exactly the attributes the reader looks at. */
function axml(packageName: string, versionCode: number, versionName: string): Buffer {
  const strings = ['versionCode', 'versionName', 'package', 'manifest', packageName, versionName];
  const idx = (s: string) => strings.indexOf(s);

  // String pool: UTF-16, offsets are relative to stringsStart.
  const encoded = strings.map((s) => {
    const body = Buffer.from(s, 'utf16le');
    const len = Buffer.alloc(2);
    len.writeUInt16LE(s.length);
    return Buffer.concat([len, body, Buffer.alloc(2)]); // trailing NUL
  });
  const poolHeaderSize = 28;
  const offsets: Buffer[] = [];
  let offset = 0;
  for (const e of encoded) {
    const b = Buffer.alloc(4);
    b.writeUInt32LE(offset);
    offsets.push(b);
    offset += e.length;
  }
  const stringsData = Buffer.concat(encoded);
  const stringsStart = poolHeaderSize + offsets.length * 4;
  const poolSize = stringsStart + stringsData.length;
  const pool = Buffer.alloc(poolSize);
  pool.writeUInt16LE(0x0001, 0); // RES_STRING_POOL
  pool.writeUInt16LE(poolHeaderSize, 2);
  pool.writeUInt32LE(poolSize, 4);
  pool.writeUInt32LE(strings.length, 8);
  pool.writeUInt32LE(0, 12); // styleCount
  pool.writeUInt32LE(0, 16); // flags: UTF-16
  pool.writeUInt32LE(stringsStart, 20);
  pool.writeUInt32LE(0, 24); // stylesStart
  offsets.forEach((b, i) => b.copy(pool, poolHeaderSize + i * 4));
  stringsData.copy(pool, stringsStart);

  // One start element: <manifest package versionCode versionName>.
  const attrs: [string, number, number][] = [
    // [name, rawValue index (-1 = none), typed data]
    ['package', idx(packageName), idx(packageName)],
    ['versionCode', -1, versionCode],
    ['versionName', idx(versionName), idx(versionName)],
  ];
  const attrSize = 20;
  const attrCount = attrs.length;
  const nodeHeader = 16;
  const attrStart = 20;
  const elemSize = nodeHeader + attrStart + attrCount * attrSize;
  const elem = Buffer.alloc(elemSize);
  elem.writeUInt16LE(0x0102, 0); // RES_XML_START_ELEMENT
  elem.writeUInt16LE(nodeHeader, 2);
  elem.writeUInt32LE(elemSize, 4);
  elem.writeInt32LE(-1, 8); // lineNumber
  elem.writeInt32LE(-1, 12); // comment
  elem.writeInt32LE(-1, nodeHeader); // ns
  elem.writeUInt32LE(idx('manifest'), nodeHeader + 4);
  elem.writeUInt16LE(attrStart, nodeHeader + 8);
  elem.writeUInt16LE(attrSize, nodeHeader + 10);
  elem.writeUInt16LE(attrCount, nodeHeader + 12);
  attrs.forEach(([name, raw, data], i) => {
    const at = nodeHeader + attrStart + i * attrSize;
    elem.writeInt32LE(-1, at); // ns
    elem.writeUInt32LE(idx(name), at + 4);
    elem.writeInt32LE(raw, at + 8);
    elem.writeUInt16LE(8, at + 12); // typed value size
    elem[at + 14] = 0; // res0
    elem[at + 15] = 0x03; // TYPE_STRING (versionCode is overridden below)
    elem.writeUInt32LE(data, at + 16);
  });
  // versionCode is an integer attribute, not a string reference.
  const vc = nodeHeader + attrStart + 1 * attrSize;
  elem[vc + 15] = 0x10; // TYPE_INT_DEC

  const header = Buffer.alloc(8);
  header.writeUInt16LE(0x0003, 0); // RES_XML_TYPE
  header.writeUInt16LE(8, 2);
  header.writeUInt32LE(8 + poolSize + elemSize, 4);
  return Buffer.concat([header, pool, elem]);
}

/** A store-only zip holding the manifest and one .so per ABI. */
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
    local.writeUInt16LE(0, 6);
    local.writeUInt16LE(0, 8); // stored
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

function fakeApk(opts: {
  versionCode: number;
  versionName: string;
  abis?: string[];
  packageName?: string;
}): Buffer {
  const { versionCode, versionName, abis = ['arm64-v8a', 'armeabi-v7a'], packageName = PACKAGE } = opts;
  const entries: [string, Buffer][] = [
    ['AndroidManifest.xml', axml(packageName, versionCode, versionName)],
    ['classes.dex', Buffer.from('dex\n035\0 not really')],
  ];
  for (const abi of abis) entries.push([`lib/${abi}/libonnxruntime.so`, Buffer.from(`so for ${abi}`)]);
  return zip(entries);
}

const TOKEN = 'a'.repeat(48);

describe('publishing from the website', () => {
  let dir: string;
  let app: FastifyInstance;

  // `null` means "no token configured"; a default parameter would swallow an explicit undefined.
  function makeApp(adminToken: string | null = TOKEN) {
    return buildApp({
      store: new MemoryStore(),
      push: new RecordingPushSender(),
      releases: releasesFrom(dir),
      rateLimitPerMinute: 10_000,
      adminToken: adminToken ?? undefined,
    });
  }

  function multipart(bytes: Buffer, fileName: string, notes?: string) {
    const boundary = '----safeframetest';
    const parts: Buffer[] = [];
    if (notes !== undefined) {
      parts.push(
        Buffer.from(
          `--${boundary}\r\ncontent-disposition: form-data; name="notes"\r\n\r\n${notes}\r\n`,
          'utf8',
        ),
      );
    }
    parts.push(
      Buffer.from(
        `--${boundary}\r\ncontent-disposition: form-data; name="apk"; filename="${fileName}"\r\n` +
          'content-type: application/vnd.android.package-archive\r\n\r\n',
        'utf8',
      ),
      bytes,
      Buffer.from(`\r\n--${boundary}--\r\n`, 'utf8'),
    );
    return {
      payload: Buffer.concat(parts),
      headers: {
        authorization: `Bearer ${TOKEN}`,
        'content-type': `multipart/form-data; boundary=${boundary}`,
      },
    };
  }

  beforeEach(async () => {
    dir = mkdtempSync(join(tmpdir(), 'sf-publish-'));
    app = await makeApp();
  });
  afterEach(async () => {
    await app.close();
    rmSync(dir, { recursive: true, force: true });
  });

  it('reads the version and the ABIs out of a real zip', () => {
    const info = readApk(fakeApk({ versionCode: 60, versionName: '2.9.0', abis: ['x86_64', 'arm64-v8a'] }));
    expect(info).toEqual({
      packageName: PACKAGE,
      versionCode: 60,
      versionName: '2.9.0',
      abis: ['arm64-v8a', 'x86_64'],
    });
    expect(readApk(Buffer.from('not a zip at all'))).toBeNull();
  });

  it('answers 404 for the whole area when no token is configured', async () => {
    await app.close();
    app = await makeApp(null);
    const list = await app.inject({ method: 'GET', url: '/admin/releases', headers: { authorization: `Bearer ${TOKEN}` } });
    expect(list.statusCode).toBe(404);
    expect(list.json()).toEqual({ error: 'admin_disabled' });
    const page = await app.inject({ method: 'GET', url: '/admin' });
    expect(page.statusCode).toBe(404);
    // The download page still exists: it does not depend on the token.
    expect((await app.inject({ method: 'GET', url: '/' })).statusCode).toBe(200);
  });

  it('refuses a missing or wrong token', async () => {
    const none = await app.inject({ method: 'GET', url: '/admin/releases' });
    expect(none.statusCode).toBe(401);
    expect(none.json()).toEqual({ error: 'unauthorized' });
    const wrong = await app.inject({
      method: 'GET',
      url: '/admin/releases',
      headers: { authorization: `Bearer ${'b'.repeat(48)}` },
    });
    expect(wrong.statusCode).toBe(401);
  });

  it('publishes a release and the phones get it', async () => {
    const apk = fakeApk({ versionCode: 60, versionName: '2.9.0' });
    const { payload, headers } = multipart(apk, 'SafeFrame-v2.9.0.apk', 'Első webes kiadás');
    const res = await app.inject({ method: 'POST', url: '/admin/releases/release', headers, payload });
    expect(res.statusCode).toBe(201);
    const body = res.json();
    expect(body).toMatchObject({ versionCode: 60, versionName: '2.9.0', channel: 'release', file: 'SafeFrame-v2.9.0.apk' });
    expect(body.sha256).toBe(createHash('sha256').update(apk).digest('hex'));

    const latest = await app.inject({ method: 'GET', url: '/app/android/latest' });
    expect(latest.json()).toMatchObject({ versionCode: 60, versionName: '2.9.0', notes: 'Első webes kiadás' });
    // And the APK really is downloadable by the version the manifest names.
    const apkRes = await app.inject({ method: 'GET', url: `/app/android/apk/60` });
    expect(apkRes.statusCode).toBe(200);
    expect(Buffer.from(apkRes.rawPayload).equals(apk)).toBe(true);
  });

  it('refuses a downgrade and a different build under a used version number', async () => {
    const first = multipart(fakeApk({ versionCode: 60, versionName: '2.9.0' }), 'SafeFrame-v2.9.0.apk');
    expect((await app.inject({ method: 'POST', url: '/admin/releases/release', headers: first.headers, payload: first.payload })).statusCode).toBe(201);

    const older = multipart(fakeApk({ versionCode: 59, versionName: '2.8.9' }), 'SafeFrame-v2.8.9.apk');
    const down = await app.inject({ method: 'POST', url: '/admin/releases/release', headers: older.headers, payload: older.payload });
    expect(down.statusCode).toBe(409);
    expect(down.json()).toEqual({ error: 'downgrade' });

    const other = multipart(fakeApk({ versionCode: 60, versionName: '2.9.0', abis: ['x86_64'] }), 'SafeFrame-v2.9.0.apk');
    const clash = await app.inject({ method: 'POST', url: '/admin/releases/release', headers: other.headers, payload: other.payload });
    expect(clash.statusCode).toBe(409);
    expect(clash.json()).toEqual({ error: 'version_exists' });

    // The first release is untouched.
    expect((await app.inject({ method: 'GET', url: '/app/android/latest' })).json().versionCode).toBe(60);
  });

  it('refuses a file that is not a SafeFrame APK', async () => {
    const notApk = multipart(Buffer.from('hello'), 'notes.txt');
    const res = await app.inject({ method: 'POST', url: '/admin/releases/release', headers: notApk.headers, payload: notApk.payload });
    expect(res.statusCode).toBe(400);
    expect(res.json()).toEqual({ error: 'not_an_apk' });

    const other = multipart(fakeApk({ versionCode: 60, versionName: '2.9.0', packageName: 'com.example.other' }), 'x.apk');
    const wrong = await app.inject({ method: 'POST', url: '/admin/releases/release', headers: other.headers, payload: other.payload });
    expect(wrong.statusCode).toBe(400);
    expect(wrong.json()).toEqual({ error: 'wrong_package' });
  });

  it('publishes the universal build only for the version that is already stable', async () => {
    const universal = fakeApk({ versionCode: 60, versionName: '2.9.0', abis: ['arm64-v8a', 'armeabi-v7a', 'x86_64'] });

    const early = multipart(universal, 'SafeFrame-v2.9.0-universal.apk');
    const before = await app.inject({ method: 'POST', url: '/admin/releases/universal', headers: early.headers, payload: early.payload });
    expect(before.statusCode).toBe(409);
    expect(before.json()).toEqual({ error: 'publish_release_first' });

    const release = multipart(fakeApk({ versionCode: 60, versionName: '2.9.0' }), 'SafeFrame-v2.9.0.apk');
    expect((await app.inject({ method: 'POST', url: '/admin/releases/release', headers: release.headers, payload: release.payload })).statusCode).toBe(201);

    const mismatch = multipart(fakeApk({ versionCode: 61, versionName: '2.9.1', abis: ['x86_64'] }), 'SafeFrame-v2.9.1-universal.apk');
    const bad = await app.inject({ method: 'POST', url: '/admin/releases/universal', headers: mismatch.headers, payload: mismatch.payload });
    expect(bad.statusCode).toBe(409);
    expect(bad.json()).toEqual({ error: 'version_mismatch' });

    const ok = await app.inject({ method: 'POST', url: '/admin/releases/universal', headers: early.headers, payload: early.payload });
    expect(ok.statusCode).toBe(201);

    // The download page prefers the all-ABI build; the self-update keeps the small one.
    const page = await app.inject({ method: 'GET', url: '/app/android/download' });
    expect(page.json()).toMatchObject({ versionCode: 60, downloadPath: '/app/android/universal/60' });
    expect(page.json().abis).toEqual(['arm64-v8a', 'armeabi-v7a', 'x86_64']);
    expect((await app.inject({ method: 'GET', url: '/app/android/universal/60' })).statusCode).toBe(200);
    const latest = await app.inject({ method: 'GET', url: '/app/android/latest' });
    expect(latest.json().path).toBe('/app/android/apk/60');
  });

  it('keeps the previous version live until the new one is fully written', async () => {
    const first = multipart(fakeApk({ versionCode: 60, versionName: '2.9.0' }), 'SafeFrame-v2.9.0.apk');
    await app.inject({ method: 'POST', url: '/admin/releases/release', headers: first.headers, payload: first.payload });

    // A rejected upload must not leave anything behind: no new manifest, no orphan APK.
    const bad = multipart(fakeApk({ versionCode: 61, versionName: '2.9.1', packageName: 'com.example.other' }), 'x.apk');
    await app.inject({ method: 'POST', url: '/admin/releases/release', headers: bad.headers, payload: bad.payload });

    const manifest = JSON.parse(readFileSync(join(dir, 'latest.json'), 'utf8'));
    expect(manifest.versionCode).toBe(60);
    expect((await app.inject({ method: 'GET', url: '/app/android/latest' })).json().versionCode).toBe(60);
  });

  it('drops the canary and the rollout when a new stable release arrives', async () => {
    writeFileSync(join(dir, 'latest.json'), JSON.stringify({
      versionCode: 60,
      versionName: '2.9.0',
      file: 'SafeFrame-v2.9.0.apk',
      sha256: createHash('sha256').update(fakeApk({ versionCode: 60, versionName: '2.9.0' })).digest('hex'),
      size: fakeApk({ versionCode: 60, versionName: '2.9.0' }).length,
      notes: '',
      rollout: { percent: 10, minVersionCode: 61 },
    }));
    writeFileSync(join(dir, 'SafeFrame-v2.9.0.apk'), fakeApk({ versionCode: 60, versionName: '2.9.0' }));

    const next = multipart(fakeApk({ versionCode: 61, versionName: '2.9.1' }), 'SafeFrame-v2.9.1.apk');
    expect((await app.inject({ method: 'POST', url: '/admin/releases/release', headers: next.headers, payload: next.payload })).statusCode).toBe(201);

    const manifest = JSON.parse(readFileSync(join(dir, 'latest.json'), 'utf8'));
    expect(manifest.versionCode).toBe(61);
    expect(manifest.rollout).toBeUndefined();
    expect(manifest.canary).toBeUndefined();
    // The old APK is pruned; the new one stays.
    expect((await app.inject({ method: 'GET', url: '/app/android/apk/60' })).statusCode).toBe(404);
    expect((await app.inject({ method: 'GET', url: '/app/android/apk/61' })).statusCode).toBe(200);
  });

  it('serves the download page and its assets', async () => {
    const page = await app.inject({ method: 'GET', url: '/' });
    expect(page.statusCode).toBe(200);
    expect(page.headers['content-type']).toContain('text/html');
    expect(page.body).toContain('SafeFrame');
    const css = await app.inject({ method: 'GET', url: '/static/plain.css' });
    expect(css.statusCode).toBe(200);
    expect(css.headers['content-type']).toContain('text/css');
    // 1.13.0: the tab icon, the home-screen icon and the link preview picture.
    expect(page.body).toContain('/static/favicon.svg');
    expect(page.body).toContain('og:image');
    for (const asset of ['/static/favicon.svg', '/static/apple-touch-icon.png', '/static/og-image.jpg']) {
      expect((await app.inject({ method: 'GET', url: asset })).statusCode).toBe(200);
    }
    // The old navy stylesheet is gone; nothing links it any more.
    expect((await app.inject({ method: 'GET', url: '/static/style.css' })).statusCode).toBe(404);
    // No directory listing (a directory is refused, never listed), and nothing above the root.
    expect([403, 404]).toContain((await app.inject({ method: 'GET', url: '/static/' })).statusCode);
    expect((await app.inject({ method: 'GET', url: '/../src/http-routes.ts' })).statusCode).toBe(404);
  });

  it('shows the operator what is published', async () => {
    const empty = await app.inject({ method: 'GET', url: '/admin/releases', headers: { authorization: `Bearer ${TOKEN}` } });
    expect(empty.json()).toEqual({ admin: true, current: null });

    const apk = fakeApk({ versionCode: 60, versionName: '2.9.0' });
    const release = multipart(apk, 'SafeFrame-v2.9.0.apk', 'jegyzet');
    await app.inject({ method: 'POST', url: '/admin/releases/release', headers: release.headers, payload: release.payload });

    const after = await app.inject({ method: 'GET', url: '/admin/releases', headers: { authorization: `Bearer ${TOKEN}` } });
    expect(after.json().current).toMatchObject({
      versionCode: 60,
      versionName: '2.9.0',
      notes: 'jegyzet',
      size: apk.length,
      universal: null,
      canary: false,
      rollout: false,
    });
  });

  // --- 1.19.2 security fixes ---

  it('rejects a versionName that is not plain semver (path traversal, separators)', async () => {
    // The admin upload endpoint is rate-limited to 6/min, so keep the bad cases under that.
    for (const bad of ['../evil', '1.0.0/../../x', '1.0', '1.0.0-beta', 'v1.0.0']) {
      const apk = fakeApk({ versionCode: 61, versionName: bad });
      const req = multipart(apk, 'x.apk');
      const res = await app.inject({ method: 'POST', url: '/admin/releases/release', headers: req.headers, payload: req.payload });
      expect(res.statusCode).toBe(400);
      expect(res.json()).toEqual({ error: 'bad_version_name' });
    }
  });

  it('still publishes a valid semver versionName after the rejections', async () => {
    const good = multipart(fakeApk({ versionCode: 61, versionName: '2.9.1' }), 'SafeFrame-v2.9.1.apk');
    expect((await app.inject({ method: 'POST', url: '/admin/releases/release', headers: good.headers, payload: good.payload })).statusCode).toBe(201);
  });

  it('rejects the publish when SF_ALLOWED_APK_CERT_SHA256 is set and the APK is unsigned', async () => {
    process.env.SF_ALLOWED_APK_CERT_SHA256 = 'ab'.repeat(32);
    try {
      // fakeApk builds no signing block, so the cert parser returns null → apk_unsigned.
      const req = multipart(fakeApk({ versionCode: 62, versionName: '2.9.2' }), 'SafeFrame-v2.9.2.apk');
      const res = await app.inject({ method: 'POST', url: '/admin/releases/release', headers: req.headers, payload: req.payload });
      expect(res.statusCode).toBe(400);
      expect(res.json()).toEqual({ error: 'apk_unsigned' });
    } finally {
      delete process.env.SF_ALLOWED_APK_CERT_SHA256;
    }
  });

  it('publishes normally when SF_ALLOWED_APK_CERT_SHA256 is unset', async () => {
    delete process.env.SF_ALLOWED_APK_CERT_SHA256;
    const req = multipart(fakeApk({ versionCode: 63, versionName: '2.9.3' }), 'SafeFrame-v2.9.3.apk');
    const res = await app.inject({ method: 'POST', url: '/admin/releases/release', headers: req.headers, payload: req.payload });
    expect(res.statusCode).toBe(201);
  });
});

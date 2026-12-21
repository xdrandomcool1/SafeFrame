import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { describeReleases } from '../src/releases/admin-release-publisher.js';

// Security audit finding: describeReleases read latest.json without the zod schema that
// app-update-releases.ts enforces, so a hand-edited manifest could make it stat an arbitrary
// path. A `file` must be a relative path that stays inside the releases directory.
describe('describeReleases refuses manifest file paths outside the releases directory', () => {
  let dir: string;
  let outsideDir: string;

  beforeEach(() => {
    dir = mkdtempSync(join(tmpdir(), 'sf-rel-'));
    outsideDir = mkdtempSync(join(tmpdir(), 'sf-out-'));
  });
  afterEach(() => {
    rmSync(dir, { recursive: true, force: true });
    rmSync(outsideDir, { recursive: true, force: true });
  });

  function manifest(file: unknown, extra: Record<string, unknown> = {}) {
    writeFileSync(join(dir, 'latest.json'), JSON.stringify({ versionCode: 60, versionName: '2.9.0', file, size: 1234, ...extra }));
  }

  it('stats a plain file name inside the directory', async () => {
    writeFileSync(join(dir, 'SafeFrame-v2.9.0.apk'), Buffer.alloc(500));
    manifest('SafeFrame-v2.9.0.apk');
    const info = await describeReleases(dir);
    expect(info?.size).toBe(500);
    expect(info?.publishedAt).not.toBeNull();
  });

  it('allows a relative path that stays inside the directory', async () => {
    mkdirSync(join(dir, 'sub'));
    writeFileSync(join(dir, 'sub', 'app.apk'), Buffer.alloc(400));
    manifest('sub/app.apk');
    const info = await describeReleases(dir);
    expect(info?.size).toBe(400);
    expect(info?.publishedAt).not.toBeNull();
  });

  it('refuses ../ traversal: the outside file is never statted', async () => {
    writeFileSync(join(outsideDir, 'secret.apk'), Buffer.alloc(777));
    // From dir, a working relative path to the outside file (both live in tmpdir()).
    const traversal = `../${outsideDir.split('/').pop()}/secret.apk`;
    manifest(traversal);
    const info = await describeReleases(dir);
    // Refused: the answer falls back to the manifest's own size and has no file mtime.
    // Had the traversal been followed, size would be 777 and publishedAt set.
    expect(info?.size).toBe(1234);
    expect(info?.publishedAt).toBeNull();
  });

  it('refuses an absolute path', async () => {
    const secret = join(outsideDir, 'secret.apk');
    writeFileSync(secret, Buffer.alloc(777));
    manifest(secret);
    const info = await describeReleases(dir);
    expect(info?.size).toBe(1234);
    expect(info?.publishedAt).toBeNull();
  });

  it('refuses a normalized escape (a/../../x) and a bare ..', async () => {
    for (const file of ['a/../../x.apk', '..', '../x.apk', './..']) {
      manifest(file);
      const info = await describeReleases(dir);
      expect(info?.publishedAt).toBeNull();
      expect(info?.size).toBe(1234);
    }
  });

  it('refuses a traversal in universal.file too, and still reports a legitimate universal build', async () => {
    writeFileSync(join(dir, 'SafeFrame-v2.9.0.apk'), Buffer.alloc(500));
    manifest('SafeFrame-v2.9.0.apk', { universal: { file: '../../../etc/passwd', sha256: 'ab', size: 1 } });
    expect((await describeReleases(dir))?.universal).toBeNull();

    writeFileSync(join(dir, 'SafeFrame-v2.9.0-universal.apk'), Buffer.alloc(900));
    manifest('SafeFrame-v2.9.0.apk', {
      universal: { file: 'SafeFrame-v2.9.0-universal.apk', sha256: 'ab', size: 900 },
    });
    expect((await describeReleases(dir))?.universal).toEqual({ size: 900, sha256: 'ab' });
  });

  it('treats a non-string file as absent, like before', async () => {
    manifest(42);
    const info = await describeReleases(dir);
    expect(info?.size).toBe(1234);
    expect(info?.publishedAt).toBeNull();
  });
});

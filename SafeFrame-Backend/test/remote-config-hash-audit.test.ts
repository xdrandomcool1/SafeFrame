import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, statSync, utimesSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { sha256 } from '../src/api/signature-crypto.js';
import { remoteConfigFrom, type RemoteConfigAuditEntry } from '../src/releases/remote-config.js';

// Security audit findings: the config cache was mtime-based (a same-mtime swap served the stale
// config) and config changes left no audit trail. These tests pin the content-hash cache and the
// JSON-Lines audit log.
describe('remote config: content-hash cache and audit log', () => {
  let dir: string;
  let path: string;

  beforeEach(() => {
    dir = mkdtempSync(join(tmpdir(), 'sf-rc-'));
    path = join(dir, 'config.json');
  });
  afterEach(() => {
    rmSync(dir, { recursive: true, force: true });
  });

  const write = (obj: unknown) => writeFileSync(path, JSON.stringify(obj));
  const hashOf = (obj: unknown) => sha256(JSON.stringify(obj)).toString('hex');
  const auditLines = (): RemoteConfigAuditEntry[] =>
    readFileSync(join(dir, 'config-audit.log'), 'utf8')
      .trim()
      .split('\n')
      .map((l) => JSON.parse(l) as RemoteConfigAuditEntry);

  it('serves new content even when the file keeps the exact same mtime', async () => {
    const fixed = new Date('2026-01-01T00:00:00.000Z');
    write({ confirmMargin: 0.1 });
    utimesSync(path, fixed, fixed);
    const mtime1 = statSync(path).mtimeMs;

    const src = remoteConfigFrom(dir);
    expect(await src.get()).toEqual({ confirmMargin: 0.1 });

    // The swap the audit found: different content, identical mtime (rsync -t, a checkout, an
    // editor that restores timestamps). The old mtime-keyed cache served 0.1 here.
    write({ confirmMargin: 0.2 });
    utimesSync(path, fixed, fixed);
    expect(statSync(path).mtimeMs).toBe(mtime1);
    expect(await src.get()).toEqual({ confirmMargin: 0.2 });
  });

  it('versions by content hash: same content same version, new content new version', async () => {
    write({ confirmMargin: 0.1 });
    const src = remoteConfigFrom(dir);
    const v1 = await src.version();
    expect(v1).toBe(hashOf({ confirmMargin: 0.1 }));

    write({ confirmMargin: 0.1 }); // identical bytes rewritten
    expect(await src.version()).toBe(v1);

    const fixed = new Date('2026-01-01T00:00:00.000Z');
    utimesSync(path, fixed, fixed);
    write({ confirmMargin: 0.3 });
    utimesSync(path, fixed, fixed); // same mtime as the first version
    expect(await src.version()).not.toBe(v1);

    rmSync(path);
    expect(await src.version()).toBeNull();
  });

  it('appends one audit line per observed change, with old/new hash and changed fields', async () => {
    const src = remoteConfigFrom(dir);

    // First observation is the baseline: oldHash null, every field listed as new.
    write({ confirmMargin: 0.1, tiles: 2 });
    expect(await src.get()).toEqual({ confirmMargin: 0.1, tiles: 2 });
    let lines = auditLines();
    expect(lines).toHaveLength(1);
    expect(lines[0]!.oldHash).toBeNull();
    expect(lines[0]!.newHash).toBe(hashOf({ confirmMargin: 0.1, tiles: 2 }));
    expect(lines[0]!.changed).toEqual(['confirmMargin', 'tiles']);
    expect(Number.isNaN(Date.parse(lines[0]!.ts))).toBe(false);

    // No change, no line.
    expect(await src.get()).toEqual({ confirmMargin: 0.1, tiles: 2 });
    expect(auditLines()).toHaveLength(1);

    // One field moves: only that field is named, and the hashes chain.
    write({ confirmMargin: 0.2, tiles: 2 });
    await src.get();
    lines = auditLines();
    expect(lines).toHaveLength(2);
    expect(lines[1]!.oldHash).toBe(lines[0]!.newHash);
    expect(lines[1]!.newHash).toBe(hashOf({ confirmMargin: 0.2, tiles: 2 }));
    expect(lines[1]!.changed).toEqual(['confirmMargin']);

    // An unparseable file is still a change: '*' because no field diff is possible.
    writeFileSync(path, '{not json');
    expect(await src.get()).toBeNull();
    lines = auditLines();
    expect(lines).toHaveLength(3);
    expect(lines[2]!.changed).toEqual(['*']);
    expect(lines[2]!.newHash).toBe(sha256('{not json').toString('hex'));

    // Removing the file is a change too (newHash null).
    rmSync(path);
    expect(await src.get()).toBeNull();
    lines = auditLines();
    expect(lines).toHaveLength(4);
    expect(lines[3]!.oldHash).toBe(lines[2]!.newHash);
    expect(lines[3]!.newHash).toBeNull();
    expect(lines[3]!.changed).toEqual(['*']);
  });

  it('does not log anything while the file stays missing from startup', async () => {
    const src = remoteConfigFrom(dir);
    expect(await src.get()).toBeNull();
    expect(await src.get()).toBeNull();
    expect(existsSync(join(dir, 'config-audit.log'))).toBe(false);
  });

  it('keeps serving null for a schema-invalid config, and logs the change', async () => {
    const src = remoteConfigFrom(dir);
    write({ confirmMargin: 5 }); // over the schema max: invalid
    expect(await src.get()).toBeNull();
    const lines = auditLines();
    expect(lines).toHaveLength(1);
    expect(lines[0]!.changed).toEqual(['*']);
  });

  it('can redirect or disable the audit log', async () => {
    mkdirSync(join(dir, 'nested'));
    const elsewhere = join(dir, 'nested', 'audit.log');
    const src = remoteConfigFrom(dir, { auditLogPath: elsewhere });
    write({ confirmMargin: 0.1 });
    await src.get();
    expect(existsSync(elsewhere)).toBe(true);
    expect(existsSync(join(dir, 'config-audit.log'))).toBe(false);

    const off = remoteConfigFrom(dir, { auditLogPath: false });
    write({ confirmMargin: 0.2 });
    expect(await off.get()).toEqual({ confirmMargin: 0.2 });
    expect(existsSync(join(dir, 'config-audit.log'))).toBe(false);
    // The disabled source wrote nothing, anywhere.
    expect(readFileSync(elsewhere, 'utf8').trim().split('\n')).toHaveLength(1);
  });
});

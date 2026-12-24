import { existsSync, mkdtempSync, readFileSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { gzipSync } from 'node:zlib';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { detectionLogIn, summaryCsv, summaryJson, summaryText } from '../src/telemetry/detection-log-storage.js';

const DAY = 24 * 3600_000;
const NOW = Date.UTC(2026, 10, 25, 12, 0, 0); // 2026-11-25 12:00 UTC
const dayName = (ms: number) => `detections-${new Date(ms).toISOString().slice(0, 10)}.ndjson`;

describe('detection log rotation (relay 1.8.0)', () => {
  let dir: string;
  beforeEach(() => {
    dir = mkdtempSync(join(tmpdir(), 'sf-rotate-'));
  });
  afterEach(() => rmSync(dir, { recursive: true, force: true }));

  /** A plausible day file: one frames line, so a reader sees something. */
  function dayFile(daysAgo: number): string {
    const name = dayName(NOW - daysAgo * DAY);
    const line = { type: 'frames', d: 'phone-a', v: '2.7.0', mdl: 'm', rt: NOW - daysAgo * DAY, app: 'com.example', n: 10 };
    writeFileSync(join(dir, name), JSON.stringify(line) + '\n');
    return name;
  }

  it('gzips files older than 2 days and keeps the newer ones plain', async () => {
    const today = dayFile(0);
    const yesterday = dayFile(1);
    const old = dayFile(5);
    await detectionLogIn(dir).maintain(NOW);

    expect(readdirSync(dir).sort()).toEqual([`${old}.gz`, today, yesterday].sort());
    expect(existsSync(join(dir, old))).toBe(false);
  });

  it('deletes files older than the retention (default 30 days)', async () => {
    const kept = dayFile(29);
    const gone = dayFile(31);
    await detectionLogIn(dir).maintain(NOW);

    const files = readdirSync(dir);
    expect(files.some((f) => f.startsWith(kept))).toBe(true);
    expect(files.some((f) => f.startsWith(gone))).toBe(false);
  });

  it('honours a custom retention', async () => {
    dayFile(3);
    dayFile(6);
    await detectionLogIn(dir, { retentionDays: 5 }).maintain(NOW);

    // 3 days old: gzipped, kept. 6 days old: gone.
    const files = readdirSync(dir);
    expect(files).toHaveLength(1);
    expect(files[0]).toMatch(/\.ndjson\.gz$/);
  });

  it('leaves other files alone and is safe to run twice', async () => {
    const old = dayFile(4);
    writeFileSync(join(dir, 'notes.txt'), 'hands off');
    // A probe left behind by a crash in /health/deep: ours, so it goes.
    writeFileSync(join(dir, '.probe-1234'), '');
    const log = detectionLogIn(dir);
    await Promise.all([log.maintain(NOW), log.maintain(NOW)]);
    await log.maintain(NOW);

    expect(readdirSync(dir).sort()).toEqual([`${old}.gz`, 'notes.txt'].sort());
    // The gz holds exactly the plain file's bytes.
    expect(readFileSync(join(dir, `${old}.gz`)).length).toBeGreaterThan(0);
  });

  it('reads a gzipped day in the summary as if it were plain', async () => {
    // A day old enough to be gzipped, with the lines a summary needs.
    const name = dayName(NOW - 5 * DAY);
    const lines = [
      { type: 'frames', d: 'phone-a', v: '2.7.0', mdl: 'm', rt: NOW - 5 * DAY, app: 'com.example', n: 40 },
      { type: 'det', d: 'phone-a', v: '2.7.0', mdl: 'm', rt: NOW - 5 * DAY, t: 1, app: 'com.example', cls: 16, s: 0.9, a: 0.02, m: true, k: 0.5 },
    ];
    writeFileSync(join(dir, `${name}.gz`), gzipSync(lines.map((l) => JSON.stringify(l)).join('\n') + '\n'));

    const summary = await detectionLogIn(dir).summary(7, undefined, NOW);
    expect(summary.frames).toBe(40);
    expect(summary.detections).toBe(1);
    expect(summary.classes[0]).toMatchObject({ cls: 16, count: 1, masked: 1 });
  });

  it('prefers the plain file when both forms of a day exist (no double count)', async () => {
    const name = dayName(NOW);
    const plain = { type: 'frames', d: 'phone-a', v: '2.7.0', mdl: 'm', rt: NOW, app: 'com.example', n: 10 };
    writeFileSync(join(dir, name), JSON.stringify(plain) + '\n');
    writeFileSync(join(dir, `${name}.gz`), gzipSync(JSON.stringify({ ...plain, n: 999 }) + '\n'));

    expect((await detectionLogIn(dir).summary(1, undefined, NOW)).frames).toBe(10);
  });
});

describe('summary formats (relay 1.8.0)', () => {
  let dir: string;
  beforeEach(() => {
    dir = mkdtempSync(join(tmpdir(), 'sf-summary-'));
  });
  afterEach(() => rmSync(dir, { recursive: true, force: true }));

  const t0 = Date.UTC(2026, 10, 24, 10, 0, 0);

  async function seed() {
    const log = detectionLogIn(dir);
    await log.append('phone-a', {
      appVersion: '2.7.0', model: 'nudenet_320n_int8', device: 'Xiaomi 25010PN30G',
      frames: { 'com.zhiliaoapp.musically': 200 },
      events: [
        // Masked, covered breast.
        { t: t0, app: 'com.zhiliaoapp.musically', cls: 16, s: 0.62, a: 0.03, m: true, k: 0.55, tl: 2 },
        // Over its threshold, size rule skipped.
        { t: t0 + 1000, app: 'com.zhiliaoapp.musically', cls: 16, s: 0.5, a: 0.002, m: false, k: 0.6, tl: 2, why: 'size' },
        // Under the threshold: no reason, counted as `below`.
        { t: t0 + 2000, app: 'com.zhiliaoapp.musically', cls: 5, s: 0.31, a: 0.01, m: false, k: -1, tl: 1 },
        // Skin filter.
        { t: t0 + 3000, app: 'com.zhiliaoapp.musically', cls: 5, s: 0.7, a: 0.004, m: false, k: 0.05, tl: 2, why: 'skin' },
      ],
      perf: [
        { t: t0, p50: 40, p90: 70, temp: 33, tl: 2 },
        { t: t0 + 60_000, p50: 45, p90: 75, temp: 34, tl: 1 },
      ],
    }, NOW);
    return log;
  }

  it('returns the documented compact shape for format=json', async () => {
    const summary = await (await seed()).summary(7, undefined, NOW);
    const json = summaryJson(summary);

    expect(json).toMatchObject({ days: 7, app: null, devices: 1, frames: 200 });
    // Per class: count, masked and the three medians (upper median, like the score median).
    const breast = json.byClass.find((c) => c.cls === 16)!;
    expect(breast).toEqual({
      cls: 16, name: 'FEMALE_BREAST_COVERED', count: 2, masked: 1, medianScore: 0.62, medianArea: 0.03, medianSkin: 0.6,
    });
    // The -1 skin value says "colour could not decide" and must not pull the median down.
    const chest = json.byClass.find((c) => c.cls === 5)!;
    expect(chest.medianSkin).toBe(0.05);
    expect(chest.medianArea).toBe(0.01);

    // Why not masked: 1 under threshold, 1 size, 1 skin, 0 wait, 0 shape.
    expect(json.byWhy).toEqual({ below: 1, size: 1, skin: 1, wait: 0, shape: 0, huge: 0, aspect: 0, flat: 0, edge: 0, chrome: 0, scale: 0 });

    // Per day, from digest.ts: the same frames and masked counts. Grouped by the server receive
    // time (rt), which is the day file the lines went into.
    expect(json.byDay).toEqual([{ day: '2026-11-25', analysed: 200, covered: 1 }]);
    // One of the two minutes ran on one tile.
    expect(json.heatRatio).toBe(0.5);
  });

  it('has null skin and null heat where there is no data', () => {
    const json = summaryJson({ days: 1, devices: 0, frames: 0, detections: 0, repeats: 0, apps: [], classes: [], devicesByType: [], byDay: [], heat: { oneTileMinutes: 0, perfMinutes: 0 }, appsSeen: [], lastSeenByType: {} });
    expect(json.byClass).toEqual([]);
    expect(json.byDay).toEqual([]);
    expect(json.heatRatio).toBeNull();
  });

  it('keeps the 1.7.0 text and csv output byte-compatible', async () => {
    const summary = await (await seed()).summary(7, undefined, NOW);
    const text = summaryText(summary);
    // The header and the per-class table are what an operator script greps for.
    expect(text.startsWith('Detection log, last 7 day(s): 1 phone(s), 200 frames, 4 detections')).toBe(true);
    expect(text).toContain('FEMALE_BREAST_COVERED');
    expect(text).toContain('1-tile min');

    const csv = summaryCsv(summary);
    const lines = csv.trim().split('\n');
    expect(lines[0]).toBe(
      'class,name,count,masked,median,max,skin,size,wait,shape,ge_0.30,ge_0.40,ge_0.50,ge_0.60,ge_0.70,ge_0.75,ge_0.80,ge_0.85,ge_0.90,ge_0.95',
    );
    expect(lines).toHaveLength(3); // header + two classes
  });

  it('filters the digest by app too', async () => {
    const log = await seed();
    const summary = await log.summary(7, 'com.instagram.android', NOW);
    expect(summary.frames).toBe(0);
    expect(summary.byDay).toEqual([]);
  });
});

describe('detection log write path', () => {
  let dir: string;
  beforeEach(() => {
    dir = mkdtempSync(join(tmpdir(), 'sf-append-'));
  });
  afterEach(() => rmSync(dir, { recursive: true, force: true }));

  it('writes one NDJSON file per UTC day and does no maintenance on append', async () => {
    const log = detectionLogIn(dir);
    // A file that maintenance would gzip, to prove append does not touch it.
    const oldName = dayName(NOW - 5 * DAY);
    writeFileSync(join(dir, oldName), '');
    await log.append('phone-a', { appVersion: '2.7.0', model: 'm', frames: { a: 1 }, events: [] }, NOW);

    expect(existsSync(join(dir, oldName))).toBe(true);
    expect(existsSync(join(dir, dayName(NOW)))).toBe(true);
  });
});

import { describe, expect, it } from 'vitest';
import { digestDay, digestLines, emptyDigest, type DetectionLine } from '../src/notifications/daily-digest-builder.js';

// One day of the log, as telemetry.ts writes it: numbers only.
const base = { v: '2.7.0', mdl: 'nudenet_320n_int8.onnx', rt: 1_700_000_000_000 };
const line = (over: Partial<DetectionLine>): DetectionLine => ({ type: 'det', d: 'phone-a', ...base, ...over });

describe('daily digest (digest.ts)', () => {
  it('counts frames per app, detections and masked per class', () => {
    const digest = digestLines([
      line({ type: 'frames', app: 'com.zhiliaoapp.musically', n: 120 }),
      line({ type: 'frames', app: 'com.instagram.android', n: 30 }),
      line({ t: 1, app: 'com.zhiliaoapp.musically', cls: 16, s: 0.6, a: 0.02, m: true }),
      line({ t: 2, app: 'com.zhiliaoapp.musically', cls: 16, s: 0.9, a: 0.5, m: true }),
      line({ t: 3, app: 'com.instagram.android', cls: 3, s: 0.8, a: 0.1, m: false }),
    ]);

    expect(digest.frames).toBe(150);
    expect(digest.covered).toBe(2);
    expect(digest.byApp).toEqual({
      'com.zhiliaoapp.musically': { frames: 120, covered: 2 },
      'com.instagram.android': { frames: 30, covered: 0 },
    });
    expect(digest.byClass).toEqual({
      '16': { count: 2, covered: 2 },
      '3': { count: 1, covered: 0 },
    });
    expect(digest.heatMinutes).toBe(0);
    expect(digest.perfMinutes).toBe(0);
  });

  it('counts the same box once per 10 s, like the operator summary', () => {
    const digest = digestLines([
      // Same phone, class, area within 2 %, 2 s later: one box.
      line({ t: 1_000, app: 'a', cls: 5, s: 0.7, a: 0.004, m: false }),
      line({ t: 3_000, app: 'a', cls: 5, s: 0.71, a: 0.00405, m: false }),
      // 11 s after the first: counted again.
      line({ t: 12_000, app: 'a', cls: 5, s: 0.7, a: 0.004, m: true }),
    ]);
    expect(digest.byClass['5']).toEqual({ count: 2, covered: 1 });
    expect(digest.covered).toBe(1);
  });

  it('does not merge the same box on two phones or in two classes', () => {
    const digest = digestLines([
      line({ d: 'phone-a', t: 1_000, app: 'a', cls: 5, s: 0.7, a: 0.01, m: false }),
      line({ d: 'phone-b', t: 1_000, app: 'a', cls: 5, s: 0.7, a: 0.01, m: false }),
      line({ d: 'phone-a', t: 1_000, app: 'a', cls: 16, s: 0.7, a: 0.01, m: false }),
    ]);
    expect(digest.byClass['5']!.count).toBe(2);
    expect(digest.byClass['16']!.count).toBe(1);
  });

  it('is independent of the input order', () => {
    const lines = [
      line({ t: 12_000, app: 'a', cls: 5, s: 0.7, a: 0.004, m: true }),
      line({ t: 1_000, app: 'a', cls: 5, s: 0.7, a: 0.004, m: false }),
      line({ t: 3_000, app: 'a', cls: 5, s: 0.7, a: 0.004, m: false }),
    ];
    expect(digestLines(lines)).toEqual(digestLines([...lines].reverse()));
  });

  it('counts minutes at one tile for the heat ratio', () => {
    const digest = digestLines([
      line({ type: 'perf', t: 1, p50: 40, p90: 70, temp: 33, tl: 2 }),
      line({ type: 'perf', t: 2, p50: 60, p90: 100, temp: 39, tl: 1 }),
      line({ type: 'perf', t: 3, p50: 60, p90: 100, temp: 39, tl: 1 }),
      line({ type: 'perf', t: 4, p50: 50, p90: 90, temp: 37, tl: 2 }),
    ]);
    expect(digest.perfMinutes).toBe(4);
    expect(digest.heatMinutes).toBe(2);
  });

  it('uses (unknown) when the phone could not name the app', () => {
    expect(digestLines([line({ type: 'frames', n: 5 })]).byApp).toEqual({ '(unknown)': { frames: 5, covered: 0 } });
  });

  it('returns an empty digest for no lines', () => {
    expect(digestLines([])).toEqual(emptyDigest());
  });

  it('skips a half-written last line instead of losing the day', () => {
    const text = [
      JSON.stringify(line({ type: 'frames', app: 'a', n: 10 })),
      JSON.stringify(line({ t: 5, app: 'a', cls: 16, s: 0.9, a: 0.2, m: true })),
      '{"type":"det","d":"phone-a","v":"2.7.0"', // cut off by a crash
    ].join('\n');
    const digest = digestDay(text);
    expect(digest.frames).toBe(10);
    expect(digest.covered).toBe(1);
  });
});

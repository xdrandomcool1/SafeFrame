import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import {
  detectionLogIn,
  SUMMARY_CACHE_TTL_MS,
  type DetectionBatch,
} from '../src/telemetry/detection-log-storage.js';

/**
 * Resource-exhaustion fix tests (docs/BACKEND_UPLOAD_STREAMING.md §2): summary() results are
 * cached with a TTL and invalidated on append; parsed day lines are cached by mtime+size.
 */

const T0 = 1_700_000_000_000; // 2023-11-14T22:13:20Z

function batch(n: number, score = 0.5, t = T0): DetectionBatch {
  return {
    appVersion: '4.0.7',
    model: 'safeframe_vision_320.onnx',
    frames: { 'com.example.app': n },
    events: [{ t, app: 'com.example.app', cls: 3, s: score, a: 0.05, m: true }],
  };
}

describe('detection log summary cache', () => {
  let dir: string;

  beforeEach(() => {
    dir = mkdtempSync(join(tmpdir(), 'sf-detcache-'));
  });
  afterEach(() => {
    rmSync(dir, { recursive: true, force: true });
  });

  it('serves a repeated summary from cache within the TTL (same result, no recompute)', async () => {
    const log = detectionLogIn(dir);
    await log.append('device-1', batch(100), T0);

    const first = await log.summary(1, undefined, T0 + 1000);
    const second = await log.summary(1, undefined, T0 + 2000); // within TTL

    expect(second).toBe(first); // same object identity = cache hit, not recomputed
    expect(first.frames).toBe(100);
    expect(first.detections).toBe(1);
  });

  it('recomputes after the TTL expires', async () => {
    const log = detectionLogIn(dir);
    await log.append('device-1', batch(100), T0);

    const first = await log.summary(1, undefined, T0 + 1000);
    const afterTtl = await log.summary(1, undefined, T0 + 1000 + SUMMARY_CACHE_TTL_MS + 1);

    expect(afterTtl).not.toBe(first); // recomputed, not the cached object
    expect(afterTtl.frames).toBe(100); // same data, fresh computation
  });

  it('invalidates the cache on append: new data is visible immediately', async () => {
    const log = detectionLogIn(dir);
    await log.append('device-1', batch(100, 0.5, T0), T0);

    const before = await log.summary(1, undefined, T0 + 1000);
    expect(before.frames).toBe(100);

    // Append more data at a later phone-time (same day file). The detection uses a different `t`
    // so it is not deduplicated as a same-box repeat of the first one.
    await log.append('device-1', batch(50, 0.6, T0 + 60_000), T0 + 500);

    // Immediately after append, within what would have been the TTL: must reflect new data.
    const after = await log.summary(1, undefined, T0 + 1500);
    expect(after.frames).toBe(150);
    expect(after.detections).toBe(2);
    expect(after).not.toBe(before);
  });

  it('caches per app filter separately', async () => {
    const log = detectionLogIn(dir);
    await log.append('device-1', batch(100), T0);

    const all = await log.summary(1, undefined, T0 + 1000);
    const filtered = await log.summary(1, 'com.example.app', T0 + 1000);
    const otherApp = await log.summary(1, 'com.other.app', T0 + 1000);

    expect(all.frames).toBe(100);
    expect(filtered.frames).toBe(100);
    expect(otherApp.frames).toBe(0); // different filter, different cache entry
    expect(filtered).not.toBe(all);
  });

  it('caches per days window separately', async () => {
    const log = detectionLogIn(dir);
    await log.append('device-1', batch(100), T0);

    const oneDay = await log.summary(1, undefined, T0 + 1000);
    const sevenDays = await log.summary(7, undefined, T0 + 1000);

    expect(oneDay).not.toBe(sevenDays);
    expect(oneDay.days).toBe(1);
    expect(sevenDays.days).toBe(7);
  });

  it('returns correct results on a cold cache (no prior summary call)', async () => {
    const log = detectionLogIn(dir);
    await log.append('device-1', batch(42, 0.9, T0), T0);
    await log.append('device-2', batch(58, 0.3, T0 + 60_000), T0 + 100);

    const s = await log.summary(1, undefined, T0 + 1000);
    expect(s.devices).toBe(2);
    expect(s.frames).toBe(100);
    expect(s.detections).toBe(2);
    const cls = s.classes.find((c) => c.cls === 3);
    expect(cls?.count).toBe(2);
    expect(cls?.masked).toBe(2);
  });

  it('summary on an empty directory works and is cached', async () => {
    const log = detectionLogIn(dir);
    const first = await log.summary(7, undefined, T0);
    const second = await log.summary(7, undefined, T0 + 1000);
    expect(first.devices).toBe(0);
    expect(first.detections).toBe(0);
    expect(second).toBe(first); // cached empty result
  });
});

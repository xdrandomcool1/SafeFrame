import { createReadStream, createWriteStream } from 'node:fs';
import { appendFile, mkdir, readdir, readFile, rename, stat, unlink } from 'node:fs/promises';
import { join } from 'node:path';
import { pipeline } from 'node:stream/promises';
import { promisify } from 'node:util';
import { createGzip, gunzip } from 'node:zlib';
import { z } from 'zod';
import {
  digestLines,
  noSkips,
  SKIP_REASONS,
  REPEAT_AREA_TOLERANCE,
  REPEAT_WINDOW_MS,
  UNKNOWN_APP,
  type DayDigest,
  type DetectionLine,
  type SkipCounts,
} from '../notifications/daily-digest-builder.js';

/**
 * Detection log for tuning the screen protection's threshold (docs/OPERATIONS_AND_DEPLOY_GUIDE.md "Detection log").
 * A child's phone sends it only while the parent switched "Debug: detekciók küldése" on. It holds
 * numbers only: which class, how sure the model was, the box size, whether it was masked and which
 * app was in front. Never pixels or screenshots.
 *
 * 2.5.0 adds (all optional, older apps keep working): the phone type, per detection the skin share
 * in the box (`k`, -1 = colour could not decide), the tiles of that frame (`tl`) and why a detection
 * over its class threshold was not masked (`why`: skin filter, size rule or, from app 2.6.0, waiting for a second frame), and per minute the
 * analysis latency p50/p90, the battery temperature and the tiles the thermal guard allowed.
 *
 * 1.8.0: files older than 2 days are gzipped and files older than the retention (30 days by
 * default) are deleted, both from a timer and never from a request; the summary reads both forms.
 * A day of numbers is a few MB, a month of them on a small container disk is not.
 */
export const detectionBatchSchema = z
  .object({
    appVersion: z.string().max(32),
    model: z.string().max(64),
    /** Build.MANUFACTURER + " " + Build.MODEL, e.g. "Xiaomi 25010PN30G". */
    device: z.string().max(64).optional(),
    /**
     * Frames analysed since the previous batch, per app.
     * 1.19.2: at most 200 apps per batch — an unbounded record let one upload write megabytes
     * of `frames` lines under attacker-chosen keys.
     */
    frames: z
      .record(z.string().max(128), z.number().int().nonnegative())
      .default({})
      .refine((r) => Object.keys(r).length <= 200, 'too many frame keys'),
    events: z
      .array(
        z
          .object({
            t: z.number().int().nonnegative(),
            app: z.string().max(128),
            cls: z.number().int().min(0).max(17),
            s: z.number().min(0).max(1),
            a: z.number().min(0).max(1),
            m: z.boolean(),
            k: z.number().min(-1).max(1).optional(),
            tl: z.number().int().min(1).max(2).optional(),
            why: z.enum(SKIP_REASONS).optional(),
          })
          .strict(),
      )
      .max(2000),
    /** One entry per minute while the protection runs. */
    perf: z
      .array(
        z
          .object({
            t: z.number().int().nonnegative(),
            p50: z.number().int().min(0).max(60_000),
            p90: z.number().int().min(0).max(60_000),
            /** Battery °C; 0 = unknown. */
            temp: z.number().min(-40).max(120),
            /** Tiles the thermal guard allowed at the end of the minute. */
            tl: z.number().int().min(1).max(2),
          })
          .strict(),
      )
      .max(120)
      .optional(),
  })
  .strict();

export type DetectionBatch = z.infer<typeof detectionBatchSchema>;

/** NudeNet 320n class names (safeframe_vision_320.onnx, earlier models/safeframe_vision_320.onnx; older apps: nudenet_320n*.onnx). */
export const CLASS_NAMES = [
  'FEMALE_GENITALIA_COVERED', 'FACE_FEMALE', 'BUTTOCKS_EXPOSED', 'FEMALE_BREAST_EXPOSED',
  'FEMALE_GENITALIA_EXPOSED', 'MALE_BREAST_EXPOSED', 'ANUS_EXPOSED', 'FEET_EXPOSED',
  'BELLY_COVERED', 'FEET_COVERED', 'ARMPITS_COVERED', 'ARMPITS_EXPOSED',
  'FACE_MALE', 'BELLY_EXPOSED', 'MALE_GENITALIA_EXPOSED', 'ANUS_COVERED',
  'FEMALE_BREAST_COVERED', 'BUTTOCKS_COVERED',
];

/** Thresholds the summary evaluates: how many detections each would have masked. */
export const SUMMARY_THRESHOLDS = [0.3, 0.4, 0.5, 0.6, 0.7, 0.75, 0.8, 0.85, 0.9, 0.95];

/** A line of the log; the shape lives next to the digest so both read the same file. */
export type Line = DetectionLine;

// Re-exported for the callers that used them from here before 1.8.0 (digest.ts owns them now).
export { REPEAT_AREA_TOLERANCE, REPEAT_WINDOW_MS, UNKNOWN_APP };

export interface ClassSummary {
  cls: number;
  name: string;
  count: number;
  masked: number;
  /** Detections at or above each of SUMMARY_THRESHOLDS. */
  atOrAbove: Record<string, number>;
  /** Score histogram, 0.05 wide bins from 0.25: key is the bin's lower edge. */
  histogram: Record<string, number>;
  max: number;
  median: number;
  /** 1.8.0: median box area (share of the screen) and median skin share; null skin = no colour data. */
  medianArea: number;
  medianSkin: number | null;
  /** Over the class threshold but not masked, by reason (2.5.0+ apps). */
  skipped: SkipCounts;
}

export interface DeviceTypeSummary {
  device: string;
  phones: number;
  frames: number;
  detections: number;
  masked: number;
  skipped: SkipCounts;
  /** Median of the per-minute p50s and 90th percentile of the per-minute p90s, ms; null = no data. */
  latencyP50: number | null;
  latencyP90: number | null;
  /** Highest battery temperature reported, °C; null = no data. */
  tempMax: number | null;
  /** Minutes in which the thermal guard allowed only one tile. */
  oneTileMinutes: number;
  perfMinutes: number;
}

export interface Summary {
  days: number;
  devices: number;
  frames: number;
  detections: number;
  /** Detection lines dropped as the same box seen again (REPEAT_WINDOW_MS). */
  repeats: number;
  apps: { app: string; frames: number; detections: number; masked: number }[];
  classes: ClassSummary[];
  devicesByType: DeviceTypeSummary[];
  /** 1.8.0: per UTC day (oldest first), from digest.ts; the same numbers a daily push would send. */
  byDay: (DayDigest & { day: string })[];
  /** 1.8.0: minutes at one tile over minutes reported, across all phones (the heat ratio). */
  heat: { oneTileMinutes: number; perfMinutes: number };
  /**
   * 1.12.0, for the telemetry page: every app name in the period whatever the `app` filter (the
   * page's app picker), and per phone type the server time of its newest line (is a measurement
   * coming in?). Phone types and package names only, never device ids.
   */
  appsSeen: string[];
  lastSeenByType: Record<string, number>;
}

export interface DetectionLogOptions {
  /** Days of raw files to keep (env SAFEFRAME_DETECTIONS_RETENTION_DAYS); 30 when unset. */
  retentionDays?: number;
  /**
   * 1.19.2: maximum bytes one device may append per UTC day (env
   * SAFEFRAME_DETECTIONS_DAILY_BYTES_PER_DEVICE); 50 MiB when unset. A phone with a stuck
   * upload loop used to be able to fill the disk (~6 MB/min → 8.6 GB/day); above the quota the
   * append throws DetectionQuotaError, which the HTTP layer answers with 429.
   */
  dailyBytesPerDevice?: number;
}

/** Default daily per-device byte quota for the detection log (50 MiB). */
export const DEFAULT_DAILY_BYTES_PER_DEVICE = 50 * 1024 * 1024;

/**
 * 1.19.2: thrown by DetectionLog.append when a device exceeds its daily byte quota. Carries
 * `statusCode = 429` so Fastify's error handler answers 429 without the route knowing about it.
 */
export class DetectionQuotaError extends Error {
  readonly statusCode = 429;
  readonly code = 'detection_quota_exceeded';
  constructor(
    readonly deviceId: string,
    readonly limitBytes: number,
  ) {
    super(`detection log daily byte quota exceeded for ${deviceId} (${limitBytes} bytes)`);
    this.name = 'DetectionQuotaError';
  }
}

export interface DetectionLog {
  /** Where the files live, for `/health/deep`; set by detectionLogIn. */
  readonly dir?: string;
  append(deviceId: string, batch: DetectionBatch, now: number): Promise<void>;
  summary(days: number, app: string | undefined, now: number): Promise<Summary>;
  /**
   * 1.12.0: when the newest day file was last written (an upload of any phone), ms; null = no file.
   * The file's mtime, so it answers for any day without parsing a line.
   */
  lastWrite(): Promise<number | null>;
  /**
   * Gzips files older than 2 days and deletes those older than the retention. server.ts runs it at
   * startup and once a day; never on a request, so a phone's upload never waits for it.
   */
  maintain(now: number): Promise<void>;
  /** Devices currently tracked in the in-memory daily byte quota map (tests). */
  dailyBytesCount?(): number;
}

const DAY_MS = 24 * 3600_000;
export const DEFAULT_RETENTION_DAYS = 30;
/** Files older than this are gzipped: nothing reads a 2-day-old file on a phone's behalf. */
const GZIP_AFTER_DAYS = 2;
const fileFor = (ms: number) => `detections-${new Date(ms).toISOString().slice(0, 10)}.ndjson`;

/**
 * Resource-exhaustion fix (docs/BACKEND_UPLOAD_STREAMING.md §2): summary() used to re-read and
 * JSON.parse up to 30 days of NDJSON on every request. Results are now cached for this long and
 * the cache is cleared on every append, so repeated polls are served from memory and fresh data
 * is never hidden.
 */
export const SUMMARY_CACHE_TTL_MS = 60_000;

const gunzipAsync = promisify(gunzip);

export function detectionLogIn(dir: string, options: DetectionLogOptions = {}): DetectionLog {
  const retentionDays = options.retentionDays ?? DEFAULT_RETENTION_DAYS;
  const dailyBytesPerDevice = options.dailyBytesPerDevice ?? DEFAULT_DAILY_BYTES_PER_DEVICE;
  let maintenance: Promise<void> | null = null;
  /**
   * 1.19.2: bytes appended per device for the current UTC day, in memory. The per-minute rate
   * limit already bounds the blast radius of a restart (12 uploads × 512 KB ≈ 6 MB); the quota
   * stops a sustained loop from filling the disk over hours.
   */
  const dailyBytes = new Map<string, { day: string; bytes: number }>();
  const dayKey = (ms: number) => new Date(ms).toISOString().slice(0, 10);
  let currentQuotaDay = '';

  function pruneDailyBytes(today: string) {
    for (const [id, entry] of dailyBytes) {
      if (entry.day < today) dailyBytes.delete(id);
    }
  }

  /** Summary results keyed by `${days}|${app ?? ''}`, with their expiry. Cleared on append. */
  const summaryCache = new Map<string, { result: Summary; expiresAt: number }>();
  /** Parsed lines per day file, keyed by file name; validated against mtime+size on read. */
  const lineCache = new Map<string, { lines: Line[]; mtimeMs: number; size: number }>();

  function invalidateCaches() {
    summaryCache.clear();
    lineCache.clear();
  }

  async function gzipFile(name: string) {
    const from = join(dir, name);
    const to = `${from}.gz`;
    const tmp = `${to}.tmp`;
    try {
      // To a temp name first: a half-written .gz must never look like a readable day.
      await pipeline(createReadStream(from), createGzip(), createWriteStream(tmp));
      await rename(tmp, to);
      await unlink(from);
    } catch {
      // Unreadable (or a race with a reader): leave it, the next run tries again.
      await unlink(tmp).catch(() => undefined);
    }
  }

  async function runMaintenance(now: number) {
    pruneDailyBytes(dayKey(now));
    // Keep the file of the oldest kept day; the name starts with the date, so one comparison
    // covers `detections-*.ndjson` and `detections-*.ndjson.gz` alike.
    const keepFrom = fileFor(now - retentionDays * DAY_MS);
    const gzipBefore = fileFor(now - GZIP_AFTER_DAYS * DAY_MS);
    for (const f of await readdir(dir).catch(() => [] as string[])) {
      // A leftover writability probe from `/health/deep` (the process died mid-check): ours, empty.
      if (f.startsWith('.probe-')) {
        await unlink(join(dir, f)).catch(() => undefined);
        continue;
      }
      if (!f.startsWith('detections-')) continue;
      if (f < keepFrom) {
        await unlink(join(dir, f)).catch(() => undefined);
        continue;
      }
      if (f.endsWith('.ndjson') && f < gzipBefore) await gzipFile(f);
    }
  }

  /** One run at a time: the startup call and the daily timer must not gzip the same file twice. */
  function maintain(now: number): Promise<void> {
    maintenance ??= runMaintenance(now)
      .finally(() => {
        maintenance = null;
      })
      .then(() => {
        // Maintenance gzips and deletes files: any cached lines or summaries may be stale.
        invalidateCaches();
      });
    return maintenance;
  }

  /**
   * A day's text, plain or gzipped. A plain file wins when both exist: appends still target it, and
   * the stale .gz of the same content would otherwise be counted twice.
   */
  async function readDay(name: string): Promise<string> {
    const plain = await readFile(join(dir, name), 'utf8').catch(() => null);
    if (plain !== null) return plain;
    const gz = await readFile(join(dir, `${name}.gz`)).catch(() => null);
    if (!gz) return '';
    // A corrupt .gz costs one day of the summary, not the whole summary.
    return await gunzipAsync(gz).then((b) => b.toString('utf8'), () => '');
  }

  /**
   * A day's parsed lines, cached by file name and validated against the file's mtime and size.
   * A day that did not change since it was last read costs one `stat`, not a re-read and
   * re-parse of every line (docs/BACKEND_UPLOAD_STREAMING.md §2).
   */
  async function readDayLines(name: string): Promise<Line[]> {
    const path = join(dir, name);
    const st = await stat(path).catch(() => null);
    const gzPath = `${path}.gz`;
    const gzSt = st ? null : await stat(gzPath).catch(() => null);
    const effective = st ?? gzSt;
    if (!effective) return [];

    const cached = lineCache.get(name);
    if (cached && cached.mtimeMs === effective.mtimeMs && cached.size === effective.size) {
      return cached.lines;
    }

    const text = await readDay(name);
    const lines: Line[] = [];
    for (const raw of text.split('\n')) {
      if (!raw) continue;
      try {
        lines.push(JSON.parse(raw) as Line);
      } catch {
        continue;
      }
    }
    lineCache.set(name, { lines, mtimeMs: effective.mtimeMs, size: effective.size });
    return lines;
  }

  return {
    dir,

    async append(deviceId, batch, now) {
      await mkdir(dir, { recursive: true });
      const base = { d: deviceId, v: batch.appVersion, mdl: batch.model, ...(batch.device ? { dev: batch.device } : {}), rt: now };
      const lines: Line[] = [
        ...Object.entries(batch.frames).map(([app, n]) => ({ type: 'frames' as const, ...base, app, n })),
        ...batch.events.map((e) => ({ type: 'det' as const, ...base, ...e })),
        ...(batch.perf ?? []).map((p) => ({ type: 'perf' as const, ...base, ...p })),
      ];
      if (!lines.length) return;
      const text = lines.map((l) => JSON.stringify(l)).join('\n') + '\n';
      // 1.19.2: daily per-device byte quota. Counted on the UTF-8 wire size, not the line count,
      // because a single huge `app` string costs the same disk as many small lines.
      const bytes = Buffer.byteLength(text, 'utf8');
      const day = dayKey(now);
      if (day > currentQuotaDay) {
        pruneDailyBytes(day);
        currentQuotaDay = day;
      }
      const used = dailyBytes.get(deviceId);
      const soFar = used && used.day === day ? used.bytes : 0;
      if (soFar + bytes > dailyBytesPerDevice) {
        throw new DetectionQuotaError(deviceId, dailyBytesPerDevice);
      }
      dailyBytes.set(deviceId, { day, bytes: soFar + bytes });
      await appendFile(join(dir, fileFor(now)), text);
      // New data invalidates every cached summary and every cached day line.
      invalidateCaches();
    },

    async summary(days, app, now) {
      // Serve a fresh-enough cached result without touching disk (docs/BACKEND_UPLOAD_STREAMING.md §2).
      const cacheKey = `${days}|${app ?? ''}`;
      const cached = summaryCache.get(cacheKey);
      if (cached && cached.expiresAt > now) return cached.result;

      const files = new Set<string>();
      for (let i = 0; i <= days; i++) files.add(fileFor(now - i * DAY_MS));
      const since = now - days * DAY_MS;
      const devices = new Set<string>();
      const apps = new Map<string, { frames: number; detections: number; masked: number }>();
      const classes = new Map<number, ClassSummary>();
      const scores = new Map<number, number[]>();
      const areas = new Map<number, number[]>();
      const skins = new Map<number, number[]>();
      const types = new Map<string, DeviceTypeSummary & { ids: Set<string>; p50s: number[]; p90s: number[] }>();
      // Phone id → its type, learnt from any line that carries it (older apps never send it).
      const typeOf = new Map<string, string>();
      // Phone id + class → boxes counted in the last REPEAT_WINDOW_MS.
      const recent = new Map<string, { t: number; a: number }[]>();
      // 1.8.0: the lines that pass the filters, kept per UTC day for the digest.
      const dayGroups = new Map<string, DetectionLine[]>();
      const appsSeen = new Set<string>();
      const lastSeenByType = new Map<string, number>();
      let frames = 0;
      let detections = 0;
      let repeats = 0;

      const lines: Line[] = [];
      for (const f of [...files].sort()) {
        for (const l of await readDayLines(f)) {
          if (l.dev) typeOf.set(l.d, l.dev);
          lines.push(l);
        }
      }
      // Phone time order per phone, so the repeat window works across batches.
      lines.sort((x, y) => (x.d < y.d ? -1 : x.d > y.d ? 1 : (x.t ?? x.rt) - (y.t ?? y.rt)));

      const typeEntry = (d: string) => {
        const name = typeOf.get(d) ?? UNKNOWN_APP;
        let e = types.get(name);
        if (!e) {
          e = {
            device: name, phones: 0, frames: 0, detections: 0, masked: 0, skipped: noSkips(),
            latencyP50: null, latencyP90: null, tempMax: null, oneTileMinutes: 0, perfMinutes: 0,
            ids: new Set(), p50s: [], p90s: [],
          };
          types.set(name, e);
        }
        e.ids.add(d);
        return e;
      };

      /** Keeps the line for its day's digest (the filters of this call already applied). */
      const keepForDigest = (l: Line) => {
        const day = new Date(l.rt).toISOString().slice(0, 10);
        const group = dayGroups.get(day);
        if (group) group.push(l);
        else dayGroups.set(day, [l]);
      };

      for (const l of lines) {
        if (l.rt < since) continue;
        // Before the app filter: the picker and the freshness line describe the whole period.
        const typeName = typeOf.get(l.d) ?? UNKNOWN_APP;
        lastSeenByType.set(typeName, Math.max(lastSeenByType.get(typeName) ?? 0, l.rt));
        if (l.type !== 'perf') appsSeen.add(l.app || UNKNOWN_APP);
        if (l.type === 'perf') {
          // Not per app: the thermal state is the phone's.
          if (app) continue;
          keepForDigest(l);
          devices.add(l.d);
          const e = typeEntry(l.d);
          e.perfMinutes++;
          if (typeof l.p50 === 'number') e.p50s.push(l.p50);
          if (typeof l.p90 === 'number') e.p90s.push(l.p90);
          if (typeof l.temp === 'number' && l.temp > 0) e.tempMax = Math.max(e.tempMax ?? l.temp, l.temp);
          if (l.tl === 1) e.oneTileMinutes++;
          continue;
        }
        // Empty = the phone could not tell (no usage access, or nothing switched yet).
        const appName = l.app || UNKNOWN_APP;
        if (app && appName !== app) continue;
        keepForDigest(l);
        devices.add(l.d);
        const dt = typeEntry(l.d);
        const a = apps.get(appName) ?? { frames: 0, detections: 0, masked: 0 };
        apps.set(appName, a);
        if (l.type === 'frames') {
          a.frames += l.n ?? 0;
          dt.frames += l.n ?? 0;
          frames += l.n ?? 0;
          continue;
        }
        const cls = l.cls ?? 0;
        const s = l.s ?? 0;
        const area = l.a ?? 0;
        const t = l.t ?? l.rt;
        const key = `${l.d}|${cls}`;
        const seen = (recent.get(key) ?? []).filter((r) => t - r.t < REPEAT_WINDOW_MS);
        if (seen.some((r) => Math.abs(r.a - area) <= REPEAT_AREA_TOLERANCE * Math.max(r.a, area))) {
          recent.set(key, seen);
          repeats++;
          continue;
        }
        seen.push({ t, a: area });
        recent.set(key, seen);

        detections++;
        a.detections++;
        dt.detections++;
        if (l.m) {
          a.masked++;
          dt.masked++;
        }
        let c = classes.get(cls);
        if (!c) {
          c = {
            cls,
            name: CLASS_NAMES[cls] ?? String(cls),
            count: 0,
            masked: 0,
            atOrAbove: Object.fromEntries(SUMMARY_THRESHOLDS.map((th) => [th.toFixed(2), 0])),
            histogram: {},
            max: 0,
            median: 0,
            medianArea: 0,
            medianSkin: null,
            skipped: noSkips(),
          };
          classes.set(cls, c);
          scores.set(cls, []);
          areas.set(cls, []);
          skins.set(cls, []);
        }
        scores.get(cls)!.push(s);
        areas.get(cls)!.push(area);
        // -1 = the colour rule could not decide (gray box); it says nothing about the skin share.
        if (typeof l.k === 'number' && l.k >= 0) skins.get(cls)!.push(l.k);
        if (s > c.max) c.max = s;
        c.count++;
        if (l.m) c.masked++;
        if (l.why) {
          c.skipped[l.why]++;
          dt.skipped[l.why]++;
        }
        for (const th of SUMMARY_THRESHOLDS) if (s >= th) c.atOrAbove[th.toFixed(2)] = (c.atOrAbove[th.toFixed(2)] ?? 0) + 1;
        const bin = (Math.floor(Math.max(s, 0.25) * 20) / 20).toFixed(2);
        c.histogram[bin] = (c.histogram[bin] ?? 0) + 1;
      }

      for (const c of classes.values()) {
        const list = scores.get(c.cls)!.sort((x, y) => x - y);
        c.median = list.length ? list[Math.floor(list.length / 2)]! : 0;
        c.max = Math.round(c.max * 1000) / 1000;
        c.median = Math.round(c.median * 1000) / 1000;
        c.medianArea = Math.round((median(areas.get(c.cls)!) ?? 0) * 1000) / 1000;
        const skin = median(skins.get(c.cls)!);
        c.medianSkin = skin === null ? null : Math.round(skin * 1000) / 1000;
      }

      const devicesByType = [...types.values()]
        .map(({ ids, p50s, p90s, ...e }) => ({
          ...e,
          phones: ids.size,
          latencyP50: percentile(p50s, 0.5),
          latencyP90: percentile(p90s, 0.9),
        }))
        .sort((x, y) => y.detections - x.detections || x.device.localeCompare(y.device));

      const result: Summary = {
        days,
        devices: devices.size,
        frames,
        detections,
        repeats,
        apps: [...apps.entries()]
          .map(([name, v]) => ({ app: name, ...v }))
          .sort((x, y) => y.detections - x.detections || y.frames - x.frames),
        classes: [...classes.values()].sort((x, y) => x.cls - y.cls),
        devicesByType,
        byDay: [...dayGroups.entries()]
          .sort(([x], [y]) => x.localeCompare(y))
          .map(([day, group]) => ({ day, ...digestLines(group) })),
        heat: {
          oneTileMinutes: devicesByType.reduce((n, d) => n + d.oneTileMinutes, 0),
          perfMinutes: devicesByType.reduce((n, d) => n + d.perfMinutes, 0),
        },
        appsSeen: [...appsSeen].sort(),
        lastSeenByType: Object.fromEntries([...lastSeenByType.entries()].sort(([x], [y]) => x.localeCompare(y))),
      };
      summaryCache.set(cacheKey, { result, expiresAt: now + SUMMARY_CACHE_TTL_MS });
      return result;
    },

    async lastWrite() {
      // Plain files only: a .gz gets its mtime from the gzip run, not from an upload. Files are
      // gzipped after 2 days, so "no plain file" means nothing arrived in the last two days.
      const names = (await readdir(dir).catch(() => [] as string[]))
        .filter((f) => f.startsWith('detections-') && f.endsWith('.ndjson'))
        .sort();
      for (const f of names.reverse()) {
        const st = await stat(join(dir, f)).catch(() => null);
        if (st) return st.mtimeMs;
      }
      return null;
    },

    maintain,
    dailyBytesCount: () => dailyBytes.size,
  };
}

/** Upper median, like the score median above; null for an empty list. */
function median(values: number[]): number | null {
  if (!values.length) return null;
  const sorted = [...values].sort((x, y) => x - y);
  return sorted[Math.floor(sorted.length / 2)]!;
}

/** Nearest-rank percentile (q in 0..1), null for an empty list. */
export function percentile(values: number[], q: number): number | null {
  if (!values.length) return null;
  const sorted = [...values].sort((x, y) => x - y);
  return sorted[Math.min(sorted.length - 1, Math.max(0, Math.ceil(q * sorted.length) - 1))]!;
}

/**
 * 1.8.0: the compact JSON view (`?format=json`), a shape the app can render without knowing the log
 * format. Everything is a number or a class name; no ids, no package names in the per-class rows.
 * `byDay` and `heatRatio` come from digest.ts (raw per-day counts), the class medians from the same
 * pass as `format=full`.
 */
export interface JsonSummary {
  days: number;
  /** The `app` filter this answer was made with; null = all apps. */
  app: string | null;
  devices: number;
  frames: number;
  byClass: {
    cls: number;
    name: string;
    count: number;
    masked: number;
    medianScore: number;
    medianArea: number;
    /** Median skin share in the box; null when no detection carried colour data. */
    medianSkin: number | null;
  }[];
  /** Why a detection was not masked: `below` = under its class threshold, the rest are the app's reasons. */
  byWhy: { below: number } & SkipCounts;
  /** Per UTC day: frames analysed and detections masked. */
  byDay: { day: string; analysed: number; covered: number }[];
  /** Share (0..1) of reported minutes that ran on one tile (the thermal guard); null = no data. */
  heatRatio: number | null;
}

export function summaryJson(s: Summary, app?: string): JsonSummary {
  const skipped = (c: ClassSummary) => SKIP_REASONS.reduce((n, r) => n + c.skipped[r], 0);
  const total = (pick: (c: ClassSummary) => number) => s.classes.reduce((n, c) => n + pick(c), 0);
  return {
    days: s.days,
    app: app ?? null,
    devices: s.devices,
    frames: s.frames,
    byClass: s.classes.map((c) => ({
      cls: c.cls,
      name: c.name,
      count: c.count,
      masked: c.masked,
      medianScore: c.median,
      medianArea: c.medianArea,
      medianSkin: c.medianSkin,
    })),
    byWhy: {
      // Not masked and no reason given. For 2.5.0+ apps that means the score stayed under the
      // class threshold; a 2.4.0 app never sends `why`, so its over-threshold skips land here too
      // (they are a rounding error next to the under-threshold majority).
      below: total((c) => Math.max(0, c.count - c.masked - skipped(c))),
      ...(Object.fromEntries(SKIP_REASONS.map((r) => [r, total((c) => c.skipped[r])])) as SkipCounts),
    },
    byDay: s.byDay.map((d) => ({ day: d.day, analysed: d.frames, covered: d.covered })),
    heatRatio: s.heat.perfMinutes ? Math.round((s.heat.oneTileMinutes / s.heat.perfMinutes) * 1000) / 1000 : null,
  };
}

/**
 * The reason columns of the text and CSV tables: the four of 1.7.0 always, the 2.8.0 ones only when
 * the data holds one, so output without them stays byte-compatible.
 */
function reasonColumns(s: Summary) {
  const extra = SKIP_REASONS.slice(4).filter((r) => s.classes.some((c) => c.skipped[r]));
  return { shown: [...SKIP_REASONS.slice(0, 4), ...extra], extra };
}

// --- 1.19.2: injection safety for device-controlled strings in text and CSV output ---

/** Strips ANSI escape sequences and control characters from a device-controlled string. */
export function sanitizeTerminal(text: string): string {
  // CSI sequences (ESC [ … letter), OSC sequences (ESC ] … BEL/ST), and lone control chars.
  // eslint-disable-next-line no-control-regex
  return text.replace(/\x1b\[[0-9;?]*[a-zA-Z]|\x1b\][^\x07\x1b]*(?:\x07|\x1b\\)|[\x00-\x08\x0b-\x1f\x7f]/g, '');
}

/**
 * One CSV field, safe for spreadsheet programs: wrapped in quotes when it contains a separator,
 * quote or newline (inner quotes doubled), and prefixed with a single quote when it starts with
 * a formula trigger (=, +, -, @, tab, CR) so Excel/Sheets never evaluate a device-sent string.
 */
export function csvField(value: string | number): string {
  const s = String(value);
  let out = s;
  if (/^[=+\-@\t\r]/.test(out)) out = `'${out}`;
  if (/[",\n\r]/.test(out)) out = `"${out.replace(/"/g, '""')}"`;
  return out;
}

/** Plain-text table for `?format=text`: readable in a terminal on the server. */
export function summaryText(s: Summary): string {
  const out: string[] = [];
  out.push(
    `Detection log, last ${s.days} day(s): ${s.devices} phone(s), ${s.frames} frames, ${s.detections} detections` +
      ` (${s.repeats} repeats of the same box within ${REPEAT_WINDOW_MS / 1000} s not counted)`,
  );
  out.push('');
  out.push('App                                     frames   detections   masked');
  // 1.19.2: app and device names come from the phones; strip ANSI/control chars before printing.
  for (const a of s.apps)
    out.push(`${sanitizeTerminal(a.app).padEnd(38)} ${String(a.frames).padStart(8)} ${String(a.detections).padStart(12)} ${String(a.masked).padStart(8)}`);
  out.push('');
  out.push('Per class: detections, masked by the phone, median and max score, and how many each threshold would mask:');
  out.push(`${'Class'.padEnd(26)} ${'all'.padStart(6)} ${'masked'.padStart(7)} ${'median'.padStart(7)} ${'max'.padStart(6)}  ${SUMMARY_THRESHOLDS.map((t) => t.toFixed(2).padStart(6)).join(' ')}`);
  for (const c of s.classes) {
    out.push(
      `${c.name.padEnd(26)} ${String(c.count).padStart(6)} ${String(c.masked).padStart(7)} ${c.median.toFixed(2).padStart(7)} ${c.max.toFixed(2).padStart(6)}  ` +
        SUMMARY_THRESHOLDS.map((t) => String(c.atOrAbove[t.toFixed(2)]).padStart(6)).join(' '),
    );
  }
  out.push('');
  out.push('Over the class threshold but not masked (2.5.0+): skin filter / size rule / waiting for a 2nd frame (2.6.0+) / long thin box (2.7.0+)');
  const { shown } = reasonColumns(s);
  out.push(`${'Class'.padEnd(26)} ${shown.map((r) => r.padStart(6)).join(' ')}`);
  for (const c of s.classes) {
    if (shown.some((r) => c.skipped[r]))
      out.push(`${c.name.padEnd(26)} ${shown.map((r) => String(c.skipped[r]).padStart(6)).join(' ')}`);
  }
  out.push('');
  out.push('Phone type                       phones  frames  detections  masked  skin  size  p50ms  p90ms  max°C  1-tile min');
  const n = (v: number | null) => (v === null ? '-' : String(v));
  for (const d of s.devicesByType) {
    out.push(
      `${sanitizeTerminal(d.device).slice(0, 32).padEnd(32)} ${String(d.phones).padStart(6)} ${String(d.frames).padStart(7)} ${String(d.detections).padStart(11)} ` +
        `${String(d.masked).padStart(7)} ${String(d.skipped.skin).padStart(5)} ${String(d.skipped.size).padStart(5)} ` +
        `${n(d.latencyP50).padStart(6)} ${n(d.latencyP90).padStart(6)} ${n(d.tempMax).padStart(6)} ${`${d.oneTileMinutes}/${d.perfMinutes}`.padStart(11)}`,
    );
  }
  return out.join('\n') + '\n';
}

/**
 * 2.7.0: `?format=csv`, one row per class (counts and skip reasons), for a spreadsheet. Numbers
 * and class names only, like the rest of the summary.
 * 1.19.2: every field goes through csvField — quoted when needed, formula-prefix neutralised —
 * because a class name or skip reason could otherwise be a device-controlled string.
 */
export function summaryCsv(s: Summary): string {
  const { extra } = reasonColumns(s);
  const head = ['class', 'name', 'count', 'masked', 'median', 'max', 'skin', 'size', 'wait', 'shape', ...SUMMARY_THRESHOLDS.map((t) => `ge_${t.toFixed(2)}`), ...extra];
  const rows = s.classes.map((c) =>
    [c.cls, c.name, c.count, c.masked, c.median, c.max, c.skipped.skin, c.skipped.size, c.skipped.wait, c.skipped.shape,
      ...SUMMARY_THRESHOLDS.map((t) => c.atOrAbove[t.toFixed(2)] ?? 0),
      ...extra.map((r) => c.skipped[r])].map(csvField).join(','),
  );
  return [head.map(csvField).join(','), ...rows].join('\n') + '\n';
}

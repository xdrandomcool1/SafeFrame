import { appendFile, mkdir, readdir, readFile, unlink } from 'node:fs/promises';
import { join } from 'node:path';
import { z } from 'zod';

/**
 * Detection log for tuning the screen protection's threshold (docs/RUNBOOK.md "Detection log").
 * A child's phone sends it only while the parent switched "Debug: detekciók küldése" on. It holds
 * numbers only: which class, how sure the model was, the box size, whether it was masked and which
 * app was in front. Never pixels or screenshots.
 *
 * 2.5.0 adds (all optional, older apps keep working): the phone type, per detection the skin share
 * in the box (`k`, -1 = colour could not decide), the tiles of that frame (`tl`) and why a detection
 * over its class threshold was not masked (`why`: skin filter or size rule), and per minute the
 * analysis latency p50/p90, the battery temperature and the tiles the thermal guard allowed.
 *
 * 2.6.0 adds `reports` (optional): the child long-pressed a plate to say "this was a mistake".
 * Same numbers as a detection (class, score, box area, skin share, app), nothing else.
 */
export const detectionBatchSchema = z
  .object({
    appVersion: z.string().max(32),
    model: z.string().max(64),
    /** Build.MANUFACTURER + " " + Build.MODEL, e.g. "Xiaomi 25010PN30G". */
    device: z.string().max(64).optional(),
    /** Frames analysed since the previous batch, per app. */
    frames: z.record(z.string().max(128), z.number().int().nonnegative()).default({}),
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
            why: z.enum(['skin', 'size']).optional(),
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
    /** Plates the child marked as a mistake (2.6.0). */
    reports: z
      .array(
        z
          .object({
            t: z.number().int().nonnegative(),
            app: z.string().max(128),
            cls: z.number().int().min(-1).max(17),
            s: z.number().min(0).max(1),
            a: z.number().min(0).max(1),
            k: z.number().min(-1).max(1).optional(),
          })
          .strict(),
      )
      .max(100)
      .optional(),
  })
  .strict();

export type DetectionBatch = z.infer<typeof detectionBatchSchema>;

/** NudeNet 320n class names (models/nudenet_320n*.onnx). */
export const CLASS_NAMES = [
  'FEMALE_GENITALIA_COVERED', 'FACE_FEMALE', 'BUTTOCKS_EXPOSED', 'FEMALE_BREAST_EXPOSED',
  'FEMALE_GENITALIA_EXPOSED', 'MALE_BREAST_EXPOSED', 'ANUS_EXPOSED', 'FEET_EXPOSED',
  'BELLY_COVERED', 'FEET_COVERED', 'ARMPITS_COVERED', 'ARMPITS_EXPOSED',
  'FACE_MALE', 'BELLY_EXPOSED', 'MALE_GENITALIA_EXPOSED', 'ANUS_COVERED',
  'FEMALE_BREAST_COVERED', 'BUTTOCKS_COVERED',
];

/** Thresholds the summary evaluates: how many detections each would have masked. */
export const SUMMARY_THRESHOLDS = [0.3, 0.4, 0.5, 0.6, 0.7, 0.75, 0.8, 0.85, 0.9, 0.95];

interface Line {
  type: 'det' | 'frames' | 'perf' | 'report';
  d: string;
  v: string;
  mdl: string;
  /** Phone type (2.5.0+). */
  dev?: string;
  rt: number;
  t?: number;
  app?: string;
  cls?: number;
  s?: number;
  a?: number;
  m?: boolean;
  k?: number;
  tl?: number;
  why?: 'skin' | 'size';
  n?: number;
  p50?: number;
  p90?: number;
  temp?: number;
}

/** The same box seen again: same phone and class, area within ±2%, inside 10 s → counted once. */
export const REPEAT_WINDOW_MS = 10_000;
export const REPEAT_AREA_TOLERANCE = 0.02;
export const UNKNOWN_DEVICE = '(unknown)';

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
  /** Over the class threshold but not masked, by reason (2.5.0+ apps). */
  skipped: { skin: number; size: number };
  /** Plates of this class the child marked as a mistake (2.6.0+ apps). */
  reported: number;
}

export interface DeviceTypeSummary {
  device: string;
  phones: number;
  frames: number;
  detections: number;
  masked: number;
  skipped: { skin: number; size: number };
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
  apps: { app: string; frames: number; detections: number; masked: number; reported: number }[];
  classes: ClassSummary[];
  /** Plates marked as a mistake on the child's phone (2.6.0+ apps). */
  reports: number;
  devicesByType: DeviceTypeSummary[];
}

export interface DetectionLog {
  append(deviceId: string, batch: DetectionBatch, now: number): Promise<void>;
  summary(days: number, app: string | undefined, now: number): Promise<Summary>;
}

const DAY_MS = 24 * 3600_000;
export const UNKNOWN_APP = '(unknown)';
const RETENTION_DAYS = 30;
const fileFor = (ms: number) => `detections-${new Date(ms).toISOString().slice(0, 10)}.ndjson`;

export function detectionLogIn(dir: string): DetectionLog {
  let lastCleanup = 0;

  async function cleanup(now: number) {
    if (now - lastCleanup < 3600_000) return;
    lastCleanup = now;
    const oldest = fileFor(now - RETENTION_DAYS * DAY_MS);
    for (const f of await readdir(dir).catch(() => [] as string[])) {
      if (f.startsWith('detections-') && f < oldest) await unlink(join(dir, f)).catch(() => undefined);
    }
  }

  return {
    async append(deviceId, batch, now) {
      await mkdir(dir, { recursive: true });
      const base = { d: deviceId, v: batch.appVersion, mdl: batch.model, ...(batch.device ? { dev: batch.device } : {}), rt: now };
      const lines: Line[] = [
        ...Object.entries(batch.frames).map(([app, n]) => ({ type: 'frames' as const, ...base, app, n })),
        ...batch.events.map((e) => ({ type: 'det' as const, ...base, ...e })),
        ...(batch.perf ?? []).map((p) => ({ type: 'perf' as const, ...base, ...p })),
        ...(batch.reports ?? []).map((r) => ({ type: 'report' as const, ...base, ...r })),
      ];
      if (lines.length) await appendFile(join(dir, fileFor(now)), lines.map((l) => JSON.stringify(l)).join('\n') + '\n');
      await cleanup(now);
    },

    async summary(days, app, now) {
      const files = new Set<string>();
      for (let i = 0; i < days; i++) files.add(fileFor(now - i * DAY_MS));
      const since = now - days * DAY_MS;
      const devices = new Set<string>();
      const apps = new Map<string, { frames: number; detections: number; masked: number; reported: number }>();
      const classes = new Map<number, ClassSummary>();
      const scores = new Map<number, number[]>();
      const types = new Map<string, DeviceTypeSummary & { ids: Set<string>; p50s: number[]; p90s: number[] }>();
      // Phone id → its type, learnt from any line that carries it (older apps never send it).
      const typeOf = new Map<string, string>();
      // Phone id + class → boxes counted in the last REPEAT_WINDOW_MS.
      const recent = new Map<string, { t: number; a: number }[]>();
      let frames = 0;
      let detections = 0;
      let repeats = 0;
      let reports = 0;

      const lines: Line[] = [];
      for (const f of [...files].sort()) {
        const text = await readFile(join(dir, f), 'utf8').catch(() => '');
        for (const raw of text.split('\n')) {
          if (!raw) continue;
          try {
            const l = JSON.parse(raw) as Line;
            if (l.dev) typeOf.set(l.d, l.dev);
            lines.push(l);
          } catch {
            continue;
          }
        }
      }
      // Phone time order per phone, so the repeat window works across batches.
      lines.sort((x, y) => (x.d < y.d ? -1 : x.d > y.d ? 1 : (x.t ?? x.rt) - (y.t ?? y.rt)));

      const typeEntry = (d: string) => {
        const name = typeOf.get(d) ?? UNKNOWN_DEVICE;
        let e = types.get(name);
        if (!e) {
          e = {
            device: name, phones: 0, frames: 0, detections: 0, masked: 0, skipped: { skin: 0, size: 0 },
            latencyP50: null, latencyP90: null, tempMax: null, oneTileMinutes: 0, perfMinutes: 0,
            ids: new Set(), p50s: [], p90s: [],
          };
          types.set(name, e);
        }
        e.ids.add(d);
        return e;
      };

      const classEntry = (cls: number): ClassSummary => {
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
            skipped: { skin: 0, size: 0 },
            reported: 0,
          };
          classes.set(cls, c);
          scores.set(cls, []);
        }
        return c;
      };

      for (const l of lines) {
        if (l.rt < since) continue;
        if (l.type === 'perf') {
          // Not per app: the thermal state is the phone's.
          if (app) continue;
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
        devices.add(l.d);
        const dt = typeEntry(l.d);
        const a = apps.get(appName) ?? { frames: 0, detections: 0, masked: 0, reported: 0 };
        apps.set(appName, a);
        if (l.type === 'frames') {
          a.frames += l.n ?? 0;
          dt.frames += l.n ?? 0;
          frames += l.n ?? 0;
          continue;
        }
        const cls = l.cls ?? 0;
        if (l.type === 'report') {
          reports++;
          a.reported++;
          const c = classEntry(cls);
          c.reported++;
          continue;
        }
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
        const c = classEntry(cls);
        scores.get(cls)!.push(s);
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
      }

      return {
        days,
        devices: devices.size,
        frames,
        detections,
        repeats,
        reports,
        apps: [...apps.entries()]
          .map(([name, v]) => ({ app: name, ...v }))
          .sort((x, y) => y.detections - x.detections || y.frames - x.frames),
        classes: [...classes.values()].sort((x, y) => x.cls - y.cls),
        devicesByType: [...types.values()]
          .map(({ ids, p50s, p90s, ...e }) => ({
            ...e,
            phones: ids.size,
            latencyP50: percentile(p50s, 0.5),
            latencyP90: percentile(p90s, 0.9),
          }))
          .sort((x, y) => y.detections - x.detections || x.device.localeCompare(y.device)),
      };
    },
  };
}

/** Nearest-rank percentile (q in 0..1), null for an empty list. */
export function percentile(values: number[], q: number): number | null {
  if (!values.length) return null;
  const sorted = [...values].sort((x, y) => x - y);
  return sorted[Math.min(sorted.length - 1, Math.max(0, Math.ceil(q * sorted.length) - 1))]!;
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
  for (const a of s.apps) out.push(`${a.app.padEnd(38)} ${String(a.frames).padStart(8)} ${String(a.detections).padStart(12)} ${String(a.masked).padStart(8)}`);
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
  out.push('Over the class threshold but not masked (2.5.0+): skin filter / size rule');
  out.push(`${'Class'.padEnd(26)} ${'skin'.padStart(6)} ${'size'.padStart(6)}`);
  for (const c of s.classes) {
    if (c.skipped.skin || c.skipped.size) out.push(`${c.name.padEnd(26)} ${String(c.skipped.skin).padStart(6)} ${String(c.skipped.size).padStart(6)}`);
  }
  if (s.reports) {
    out.push('');
    out.push(`Plates the child marked as a mistake (2.6.0+): ${s.reports}`);
    for (const c of s.classes) if (c.reported) out.push(`${c.name.padEnd(26)} ${String(c.reported).padStart(6)}`);
    for (const a of s.apps) if (a.reported) out.push(`  in ${a.app}: ${a.reported}`);
  }
  out.push('');
  out.push('Phone type                       phones  frames  detections  masked  skin  size  p50ms  p90ms  max°C  1-tile min');
  const n = (v: number | null) => (v === null ? '-' : String(v));
  for (const d of s.devicesByType) {
    out.push(
      `${d.device.slice(0, 32).padEnd(32)} ${String(d.phones).padStart(6)} ${String(d.frames).padStart(7)} ${String(d.detections).padStart(11)} ` +
        `${String(d.masked).padStart(7)} ${String(d.skipped.skin).padStart(5)} ${String(d.skipped.size).padStart(5)} ` +
        `${n(d.latencyP50).padStart(6)} ${n(d.latencyP90).padStart(6)} ${n(d.tempMax).padStart(6)} ${`${d.oneTileMinutes}/${d.perfMinutes}`.padStart(11)}`,
    );
  }
  return out.join('\n') + '\n';
}

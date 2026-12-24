/**
 * One day of the detection log, boiled down to a few numbers (relay 1.8.0, idea 116/118).
 *
 * The parent's daily push needs a compact digest, not the raw NDJSON, and the app-facing JSON
 * summary needs per-day numbers. This module is a pure function over the lines the phone uploaded:
 * no file access, no clock, no storage, so the same code can serve the summary endpoint today and
 * a scheduled job later. Numbers only, like the log itself: which class, how many, how many were
 * masked. Never pixels.
 *
 * The same-box rule of the operator summary (telemetry.ts) is applied here too, so a digest and the
 * per-class table of `format=full` agree on what one detection is. The rule needs the time order, so
 * the lines are sorted per phone first; a box that spans midnight is counted once in each day's
 * digest (the window cannot look into the previous file), which is the only difference.
 */

/** A box seen again within this window, with an area within ±2 %, is the same box. */
export const REPEAT_WINDOW_MS = 10_000;
export const REPEAT_AREA_TOLERANCE = 0.02;
/** The phone could not tell which app was in front (no usage access, or nothing switched yet). */
export const UNKNOWN_APP = '(unknown)';

/**
 * Why a detection over its class threshold was not masked. Every reason the app can send must be
 * listed here: the upload schema is strict, so one unknown value refuses the whole batch and the
 * phone keeps resending it (the five app 2.8.0 reasons were missing until relay 1.11.2).
 * The app's list is in DetectionLog.flush.
 */
export const SKIP_REASONS = ['skin', 'size', 'wait', 'shape', 'huge', 'aspect', 'flat', 'edge', 'chrome', 'scale'] as const;
export type SkipReason = (typeof SKIP_REASONS)[number];
export type SkipCounts = Record<SkipReason, number>;
export const noSkips = (): SkipCounts => Object.fromEntries(SKIP_REASONS.map((r) => [r, 0])) as SkipCounts;

/** One line of `detections-YYYY-MM-DD.ndjson`, as telemetry.ts writes it. */
export interface DetectionLine {
  type: 'det' | 'frames' | 'perf';
  /** Device id. */
  d: string;
  /** App version. */
  v: string;
  /** Model file name. */
  mdl: string;
  /** Phone type (app 2.5.0+). */
  dev?: string;
  /** Server receive time, ms. */
  rt: number;
  /** Phone time of the detection / minute, ms. */
  t?: number;
  app?: string;
  cls?: number;
  s?: number;
  a?: number;
  m?: boolean;
  k?: number;
  tl?: number;
  why?: SkipReason;
  /** Frames analysed in this batch, for a `frames` line. */
  n?: number;
  p50?: number;
  p90?: number;
  temp?: number;
}

/**
 * The compact, stable shape of one day. Field names are what the JSON summary and a future push
 * show; keep them stable once a client reads them.
 */
export interface DayDigest {
  /** Detections the phone masked. */
  covered: number;
  /** Frames the model analysed (sum of the per-app counters). */
  frames: number;
  /** Per app (package name): frames analysed and detections masked. */
  byApp: Record<string, { frames: number; covered: number }>;
  /** Per NudeNet class ("0".."17"): detections counted and how many were masked. */
  byClass: Record<string, { count: number; covered: number }>;
  /** Minutes the thermal guard allowed only one tile: the numerator of the heat ratio. */
  heatMinutes: number;
  /** Minutes the phone reported at all: the denominator of the heat ratio. 0 = no perf data. */
  perfMinutes: number;
}

/** An empty digest, for a day without any line. */
export function emptyDigest(): DayDigest {
  return { covered: 0, frames: 0, byApp: {}, byClass: {}, heatMinutes: 0, perfMinutes: 0 };
}

/**
 * Folds one day of lines into a digest. Pure: the input array is not modified, and the order of
 * the input does not matter (the repeat rule sorts by phone and phone time itself).
 */
export function digestLines(lines: readonly DetectionLine[]): DayDigest {
  const out = emptyDigest();
  // Phone id + class → the boxes counted in the last REPEAT_WINDOW_MS, per phone.
  const recent = new Map<string, { t: number; a: number }[]>();
  const ordered = [...lines].sort((x, y) => (x.d < y.d ? -1 : x.d > y.d ? 1 : (x.t ?? x.rt) - (y.t ?? y.rt)));

  for (const l of ordered) {
    if (l.type === 'perf') {
      out.perfMinutes++;
      if (l.tl === 1) out.heatMinutes++;
      continue;
    }
    const app = l.app || UNKNOWN_APP;
    const perApp = (out.byApp[app] ??= { frames: 0, covered: 0 });
    if (l.type === 'frames') {
      const n = l.n ?? 0;
      perApp.frames += n;
      out.frames += n;
      continue;
    }

    const cls = l.cls ?? 0;
    const area = l.a ?? 0;
    const t = l.t ?? l.rt;
    const key = `${l.d}|${cls}`;
    const seen = (recent.get(key) ?? []).filter((r) => t - r.t < REPEAT_WINDOW_MS);
    if (seen.some((r) => Math.abs(r.a - area) <= REPEAT_AREA_TOLERANCE * Math.max(r.a, area))) {
      recent.set(key, seen);
      continue;
    }
    seen.push({ t, a: area });
    recent.set(key, seen);

    const perClass = (out.byClass[String(cls)] ??= { count: 0, covered: 0 });
    perClass.count++;
    if (l.m) {
      perClass.covered++;
      perApp.covered++;
      out.covered++;
    }
  }
  return out;
}

/**
 * The same digest straight from a file's text. Bad lines are skipped: a crash can leave half a
 * line at the end of the newest file, and that must not lose the rest of the day.
 */
export function digestDay(ndjson: string): DayDigest {
  const lines: DetectionLine[] = [];
  for (const raw of ndjson.split('\n')) {
    if (!raw) continue;
    try {
      lines.push(JSON.parse(raw) as DetectionLine);
    } catch {
      continue;
    }
  }
  return digestLines(lines);
}

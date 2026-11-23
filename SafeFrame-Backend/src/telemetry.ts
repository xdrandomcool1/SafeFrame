import { appendFile, mkdir, readdir, readFile, unlink } from 'node:fs/promises';
import { join } from 'node:path';
import { z } from 'zod';

/**
 * Detection log for tuning the screen protection's threshold (docs/RUNBOOK.md "Detection log").
 * A child's phone sends it only while the parent switched "Debug: detekciók küldése" on. It holds
 * numbers only: which class, how sure the model was, the box size, whether it was masked and which
 * app was in front. Never pixels or screenshots.
 */
export const detectionBatchSchema = z
  .object({
    appVersion: z.string().max(32),
    model: z.string().max(64),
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
          })
          .strict(),
      )
      .max(2000),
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
  type: 'det' | 'frames';
  d: string;
  v: string;
  mdl: string;
  rt: number;
  t?: number;
  app: string;
  cls?: number;
  s?: number;
  a?: number;
  m?: boolean;
  n?: number;
}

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
}

export interface Summary {
  days: number;
  devices: number;
  frames: number;
  detections: number;
  apps: { app: string; frames: number; detections: number; masked: number }[];
  classes: ClassSummary[];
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
      const base = { d: deviceId, v: batch.appVersion, mdl: batch.model, rt: now };
      const lines: Line[] = [
        ...Object.entries(batch.frames).map(([app, n]) => ({ type: 'frames' as const, ...base, app, n })),
        ...batch.events.map((e) => ({ type: 'det' as const, ...base, ...e })),
      ];
      if (lines.length) await appendFile(join(dir, fileFor(now)), lines.map((l) => JSON.stringify(l)).join('\n') + '\n');
      await cleanup(now);
    },

    async summary(days, app, now) {
      const files = new Set<string>();
      for (let i = 0; i < days; i++) files.add(fileFor(now - i * DAY_MS));
      const since = now - days * DAY_MS;
      const devices = new Set<string>();
      const apps = new Map<string, { frames: number; detections: number; masked: number }>();
      const classes = new Map<number, ClassSummary>();
      const scores = new Map<number, number[]>();
      let frames = 0;
      let detections = 0;

      for (const f of files) {
        const text = await readFile(join(dir, f), 'utf8').catch(() => '');
        for (const raw of text.split('\n')) {
          if (!raw) continue;
          let l: Line;
          try {
            l = JSON.parse(raw) as Line;
          } catch {
            continue;
          }
          // Empty = the phone could not tell (no usage access, or nothing switched yet).
          const appName = l.app || UNKNOWN_APP;
          if (l.rt < since || (app && appName !== app)) continue;
          devices.add(l.d);
          const a = apps.get(appName) ?? { frames: 0, detections: 0, masked: 0 };
          apps.set(appName, a);
          if (l.type === 'frames') {
            a.frames += l.n ?? 0;
            frames += l.n ?? 0;
            continue;
          }
          const cls = l.cls ?? 0;
          const s = l.s ?? 0;
          detections++;
          a.detections++;
          if (l.m) a.masked++;
          let c = classes.get(cls);
          if (!c) {
            c = {
              cls,
              name: CLASS_NAMES[cls] ?? String(cls),
              count: 0,
              masked: 0,
              atOrAbove: Object.fromEntries(SUMMARY_THRESHOLDS.map((t) => [t.toFixed(2), 0])),
              histogram: {},
              max: 0,
              median: 0,
            };
            classes.set(cls, c);
            scores.set(cls, []);
          }
          scores.get(cls)!.push(s);
          if (s > c.max) c.max = s;
          c.count++;
          if (l.m) c.masked++;
          for (const t of SUMMARY_THRESHOLDS) if (s >= t) c.atOrAbove[t.toFixed(2)] = (c.atOrAbove[t.toFixed(2)] ?? 0) + 1;
          const bin = (Math.floor(Math.max(s, 0.25) * 20) / 20).toFixed(2);
          c.histogram[bin] = (c.histogram[bin] ?? 0) + 1;
        }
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
        apps: [...apps.entries()]
          .map(([name, v]) => ({ app: name, ...v }))
          .sort((x, y) => y.detections - x.detections || y.frames - x.frames),
        classes: [...classes.values()].sort((x, y) => x.cls - y.cls),
      };
    },
  };
}

/** Plain-text table for `?format=text`: readable in a terminal on the server. */
export function summaryText(s: Summary): string {
  const out: string[] = [];
  out.push(`Detection log, last ${s.days} day(s): ${s.devices} phone(s), ${s.frames} frames, ${s.detections} detections`);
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
  return out.join('\n') + '\n';
}

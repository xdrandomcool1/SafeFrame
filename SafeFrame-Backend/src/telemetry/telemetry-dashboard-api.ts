/**
 * Relay 1.12.0: the telemetry page (`web/telemetria.html`, served on the telemetry host, by default
 * telemetria.csg.technology). The page reads one JSON document, built here from the detection
 * log's summary (telemetry.ts). This module is pure apart from the clock it is handed: no files, no
 * requests.
 *
 * What it may show is deliberately narrow (docs/PRIVACY.md "Detection log"): aggregates per day,
 * class, app (package name), skip reason and phone type (manufacturer + model). Never a device id,
 * never a single raw line, never a file to download.
 */
import { createHmac, timingSafeEqual } from 'node:crypto';
import { SKIP_REASONS, type SkipCounts } from '../notifications/daily-digest-builder.js';
import { SUMMARY_THRESHOLDS, type Summary } from './detection-log-storage.js';

/**
 * The app's per-class mask thresholds (PreciseSpatialDetector.getPerClassThreshold, app 2.17.0).
 * Classes missing here have no safety category and are never masked (faces, feet, armpits).
 * Shown next to the measured scores; the page labels them as the app's built-in values, because
 * the remote config can raise them per app.
 */
export const APP_THRESHOLDS: Record<number, number> = {
  4: 0.3, 14: 0.3, 6: 0.3,
  3: 0.32, 2: 0.32,
  0: 0.35, 15: 0.35,
  16: 0.38, 17: 0.38,
  5: 0.5,
  13: 0.55,
};

export interface TelemetryView {
  generatedAt: number;
  days: number;
  /** The app filter of this answer; null = every app. */
  app: string | null;
  /** Newest upload of any phone (the newest day file's write time), ms; null = none in 2 days. */
  lastUpload: number | null;
  /** Every app seen in the period, for the picker (independent of the filter). */
  apps: string[];
  totals: { phones: number; frames: number; detections: number; masked: number; repeats: number };
  thresholds: string[];
  byDay: { day: string; frames: number; detections: number; masked: number }[];
  byApp: { app: string; frames: number; detections: number; masked: number }[];
  byClass: {
    cls: number;
    name: string;
    appThreshold: number | null;
    count: number;
    masked: number;
    median: number;
    max: number;
    medianArea: number;
    medianSkin: number | null;
    atOrAbove: Record<string, number>;
    histogram: Record<string, number>;
    skipped: SkipCounts;
  }[];
  /** Not masked, by reason: `below` = under the class threshold (or an app older than 2.5.0). */
  byWhy: { below: number } & SkipCounts;
  byPhoneType: {
    device: string;
    phones: number;
    frames: number;
    detections: number;
    masked: number;
    latencyP50: number | null;
    latencyP90: number | null;
    tempMax: number | null;
    oneTileMinutes: number;
    perfMinutes: number;
    lastSeen: number | null;
  }[];
}

export function telemetryView(s: Summary, opts: { app?: string; lastUpload: number | null; now: number }): TelemetryView {
  const skippedOf = (c: Summary['classes'][number]) => SKIP_REASONS.reduce((n, r) => n + c.skipped[r], 0);
  const masked = s.classes.reduce((n, c) => n + c.masked, 0);
  // Without a fresh file (2+ days of silence) the newest line in the period still tells when.
  const seen = Object.values(s.lastSeenByType);
  const lastUpload = opts.lastUpload ?? (seen.length ? Math.max(...seen) : null);
  return {
    generatedAt: opts.now,
    days: s.days,
    app: opts.app ?? null,
    lastUpload,
    apps: s.appsSeen,
    totals: { phones: s.devices, frames: s.frames, detections: s.detections, masked, repeats: s.repeats },
    thresholds: SUMMARY_THRESHOLDS.map((t) => t.toFixed(2)),
    byDay: s.byDay.map((d) => ({
      day: d.day,
      frames: d.frames,
      detections: Object.values(d.byClass).reduce((n, c) => n + c.count, 0),
      masked: d.covered,
    })),
    byApp: s.apps.map((a) => ({ app: a.app, frames: a.frames, detections: a.detections, masked: a.masked })),
    byClass: s.classes.map((c) => ({
      cls: c.cls,
      name: c.name,
      appThreshold: APP_THRESHOLDS[c.cls] ?? null,
      count: c.count,
      masked: c.masked,
      median: c.median,
      max: c.max,
      medianArea: c.medianArea,
      medianSkin: c.medianSkin,
      atOrAbove: c.atOrAbove,
      histogram: c.histogram,
      skipped: c.skipped,
    })),
    byWhy: {
      below: s.classes.reduce((n, c) => n + Math.max(0, c.count - c.masked - skippedOf(c)), 0),
      ...(Object.fromEntries(SKIP_REASONS.map((r) => [r, s.classes.reduce((n, c) => n + c.skipped[r], 0)])) as SkipCounts),
    },
    byPhoneType: s.devicesByType.map((d) => ({
      device: d.device,
      phones: d.phones,
      frames: d.frames,
      detections: d.detections,
      masked: d.masked,
      latencyP50: d.latencyP50,
      latencyP90: d.latencyP90,
      tempMax: d.tempMax,
      oneTileMinutes: d.oneTileMinutes,
      perfMinutes: d.perfMinutes,
      lastSeen: s.lastSeenByType[d.device] ?? null,
    })),
  };
}

/**
 * Failed operator-token attempts per client (relay 1.12.0). The token is long and random, so this
 * is not what keeps it secret; it keeps a guessing script from running at the global request
 * budget. Keyed by the address Cloudflare saw (`cf-connecting-ip`, which a visitor cannot set
 * through Cloudflare), else the socket address: `req.ip` follows X-Forwarded-For, which a visitor
 * can fill with anything.
 */
export class FailedLoginLimiter {
  private readonly failures = new Map<string, { count: number; since: number }>();

  constructor(
    private readonly maxFailures = 10,
    private readonly windowMs = 15 * 60_000,
    /** Clients tracked at most; the oldest entry goes first, so memory stays bounded. */
    private readonly maxClients = 10_000,
  ) {}

  /** Ms until this client may try again; 0 = it may. */
  blockedFor(key: string, now: number): number {
    const f = this.failures.get(key);
    if (!f) return 0;
    if (now - f.since >= this.windowMs) {
      this.failures.delete(key);
      return 0;
    }
    return f.count >= this.maxFailures ? f.since + this.windowMs - now : 0;
  }

  fail(key: string, now: number) {
    const f = this.failures.get(key);
    if (f && now - f.since < this.windowMs) {
      f.count++;
      return;
    }
    this.failures.delete(key);
    if (this.failures.size >= this.maxClients) {
      const oldest = this.failures.keys().next().value;
      if (oldest !== undefined) this.failures.delete(oldest);
    }
    this.failures.set(key, { count: 1, since: now });
  }

  succeed(key: string) {
    this.failures.delete(key);
  }
}

/**
 * Relay 1.12.0: the telemetry page's login. The operator types a password once; the server hands
 * back a signed, HttpOnly session cookie, so the password itself is never stored in the browser and
 * never rides on every request. The signature is an HMAC keyed from the password, so a restart does
 * not log everyone out and there is no second secret to keep. A cookie is `<expiryMs>.<sig>`; the
 * expiry is inside the signed text, so it cannot be pushed out by editing the value.
 */
export class SessionSigner {
  private readonly key: Buffer;

  constructor(
    password: string,
    private readonly ttlMs = 12 * 3600_000,
  ) {
    // A fixed, versioned label keeps these signatures from colliding with any other use of the
    // password as a key.
    this.key = createHmac('sha256', 'safeframe-telemetry-session-v1').update(password).digest();
  }

  /** A fresh cookie value for a login at `now`. */
  issue(now: number): string {
    const exp = now + this.ttlMs;
    return `${exp}.${this.sign(String(exp))}`;
  }

  /** True when the value is one we issued and it has not expired. */
  verify(value: unknown, now: number): boolean {
    if (typeof value !== 'string') return false;
    const dot = value.indexOf('.');
    if (dot <= 0) return false;
    const exp = Number(value.slice(0, dot));
    if (!Number.isFinite(exp) || exp <= now) return false;
    const expected = Buffer.from(this.sign(value.slice(0, dot)));
    const given = Buffer.from(value.slice(dot + 1));
    return expected.length === given.length && timingSafeEqual(expected, given);
  }

  private sign(text: string): string {
    return createHmac('sha256', this.key).update(text).digest('base64url');
  }
}

/** The Host header without a port, lower case. The raw header: X-Forwarded-Host is the visitor's to set. */
export function hostOf(header: unknown): string {
  if (typeof header !== 'string') return '';
  return header.trim().toLowerCase().replace(/:\d+$/, '');
}

/**
 * The scheme the visitor used on Cloudflare's edge: `cf-visitor` (`{"scheme":"https"}`), else
 * `x-forwarded-proto`. Only meaningful on a request that came through Cloudflare.
 */
export function visitorScheme(headers: Record<string, unknown>): string {
  const visitor = headers['cf-visitor'];
  if (typeof visitor === 'string') {
    try {
      const scheme = (JSON.parse(visitor) as { scheme?: unknown }).scheme;
      if (typeof scheme === 'string') return scheme.toLowerCase();
    } catch {
      // fall through to x-forwarded-proto
    }
  }
  const proto = headers['x-forwarded-proto'];
  return typeof proto === 'string' ? proto.split(',')[0]!.trim().toLowerCase() : '';
}

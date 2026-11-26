import { randomBytes } from 'node:crypto';
import { open, readFile, rename } from 'node:fs/promises';
import { join } from 'node:path';
import { z } from 'zod';

/**
 * The download page's one measured number: how many APKs this relay has actually served, not an
 * estimate. Two counters, because the page and the self-update hand out two different builds
 * (`/app/android/universal/:versionCode` and `/app/android/apk/:versionCode`).
 *
 * The hot path never touches the disk: a download increments two integers in memory and the file
 * is written later, by a timer (FLUSH_MS) or when the app closes. A hard kill can lose the last
 * few seconds of counts; that is the trade for never making a parent wait on an fsync.
 *
 * The file sits next to `latest.json` in the releases directory (`downloads.json`), so the count
 * survives a restart and travels with the volume. It holds three counters and two timestamps: no
 * address, no device id, nothing that could be tied to a person. `publish.ts` prunes only `*.apk`
 * and `*.part-*` names, so the counter file itself is never deleted by a publish; the (millisecond
 * wide) temp file of a write is, and that write is simply retried.
 */
export const DOWNLOADS_FILE = 'downloads.json';

/** How long a count may sit in memory before it is on disk. */
const FLUSH_MS = 15_000;

const fileSchema = z
  .object({
    version: z.literal(1),
    total: z.number().int().nonnegative(),
    release: z.number().int().nonnegative(),
    universal: z.number().int().nonnegative(),
    /** Epoch ms of the first counted download; null before the first one. */
    since: z.number().int().nonnegative().nullable(),
    updatedAt: z.number().int().nonnegative(),
  })
  .strict();

export type DownloadChannel = 'release' | 'universal';

export interface DownloadTotals {
  /** True when the counts are on disk (a releases directory); false = in-memory only. */
  persistent: boolean;
  total: number;
  release: number;
  universal: number;
  /** ISO time of the first counted download, or null before the first one. */
  since: string | null;
}

/**
 * Writes `data` to `target` so a reader never sees a partial file: a temp file in the same
 * directory, fsynced, then renamed over. The same pattern as the manifest write in `publish.ts`,
 * which is not exported (a counter file is not worth a shared module).
 */
async function writeAtomic(target: string, data: string): Promise<void> {
  const tmp = `${target}.part-${randomBytes(6).toString('hex')}`;
  const handle = await open(tmp, 'w');
  try {
    await handle.writeFile(data);
    await handle.sync();
  } finally {
    await handle.close();
  }
  await rename(tmp, target);
}

export class DownloadCounter {
  private readonly file: string | null;
  private total = 0;
  private release = 0;
  private universal = 0;
  private firstAt: number | null = null;
  private dirty = false;
  private timer: NodeJS.Timeout | null = null;
  /** Set by `close()`: no new timer, so a failed last write cannot outlive the app. */
  private closed = false;
  /** The write in flight (writes never overlap). `flush()` and `close()` wait on it. */
  private writing: Promise<void> = Promise.resolve();
  /** Resolves when the file has been read. `record` never waits for it; `/status` does. */
  private readonly loaded: Promise<void>;

  constructor(
    dir: string | null,
    private readonly now: () => number = Date.now,
  ) {
    this.file = dir ? join(dir, DOWNLOADS_FILE) : null;
    this.loaded = this.load();
  }

  private async load(): Promise<void> {
    const file = this.file;
    if (!file) return;
    try {
      const parsed = fileSchema.safeParse(JSON.parse(await readFile(file, 'utf8')));
      // A corrupt file (or one from a shape we no longer write) starts the count again at zero
      // rather than failing the relay: a wrong number is not worth a broken download page.
      if (!parsed.success) return;
      // Added, not assigned: a download that arrived while the file was being read is kept.
      this.total += parsed.data.total;
      this.release += parsed.data.release;
      this.universal += parsed.data.universal;
      const since = parsed.data.since;
      if (since !== null) this.firstAt = this.firstAt === null ? since : Math.min(this.firstAt, since);
    } catch {
      // No file yet on a fresh deploy: the normal case, not an error.
    }
  }

  /**
   * One APK served. Synchronous and cheap on purpose: it runs on the download path. It touches no
   * file; the only work is three integers and (at most) one timer.
   */
  record(channel: DownloadChannel): void {
    this.total += 1;
    if (channel === 'universal') this.universal += 1;
    else this.release += 1;
    if (this.firstAt === null) this.firstAt = this.now();
    this.dirty = true;
    this.scheduleFlush();
  }

  totals(): DownloadTotals {
    return {
      persistent: this.file !== null,
      total: this.total,
      release: this.release,
      universal: this.universal,
      since: this.firstAt === null ? null : new Date(this.firstAt).toISOString(),
    };
  }

  /** Resolves once the counts that were on disk have been read. Only `/status` waits for this. */
  ready(): Promise<void> {
    return this.loaded;
  }

  /**
   * Queues a write of the counts and resolves once it is on disk (immediately when there is nothing
   * to write, or when there is no directory to write to). Two calls never write at the same time,
   * and the second one resolves only after the first has finished.
   */
  flush(): Promise<void> {
    // A failure must not poison the queue: `writeOnce` handles its own errors, and the catch here
    // keeps one unexpected throw from stopping every later write.
    this.writing = this.writing.then(() => this.writeOnce()).catch(() => {});
    return this.writing;
  }

  private async writeOnce(): Promise<void> {
    await this.loaded;
    const file = this.file;
    if (!file || !this.dirty) return;
    this.dirty = false;
    // `persistent` is a property of where the counter lives, not of the file: it is not written.
    const body = {
      version: 1,
      total: this.total,
      release: this.release,
      universal: this.universal,
      since: this.firstAt,
      updatedAt: this.now(),
    };
    try {
      await writeAtomic(file, JSON.stringify(body) + '\n');
    } catch {
      // Disk full, read-only mount, or a publish pruned our temp file: keep the counts in memory
      // and try again on the next tick.
      this.dirty = true;
      this.scheduleFlush();
    }
  }

  /** Stops the timer and writes what is left. Called from the app's `onClose` hook. */
  async close(): Promise<void> {
    this.closed = true;
    if (this.timer) {
      clearTimeout(this.timer);
      this.timer = null;
    }
    await this.flush();
  }

  private scheduleFlush(): void {
    if (this.closed || !this.file || this.timer) return;
    // `unref()`: a pending flush must not hold the process open at shutdown.
    this.timer = setTimeout(() => {
      this.timer = null;
      void this.flush();
    }, FLUSH_MS);
    this.timer.unref();
  }
}

/**
 * `dir` is the releases directory (`latest.json` lives there); null when the relay has none, which
 * leaves a working in-memory counter (`persistent: false` on `/status`).
 */
export function downloadCounterIn(dir: string | null, now: () => number = Date.now): DownloadCounter {
  return new DownloadCounter(dir, now);
}

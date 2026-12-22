/**
 * Photo files of the public witness upload (dispatcher demo). Anyone can post one, so the directory
 * has a total size cap and a free-space floor, and old reports are purged with their files.
 */
import { mkdir, readdir, stat, statfs, unlink, writeFile } from 'node:fs/promises';
import { dirname, join, resolve } from 'node:path';
import type { Store } from '../database/store-interface.js';

/** Uploaded reports have a UUID id; the committed demo photos (demo-1.jpg) and seed rows do not. */
const UUID = '[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}';
const UPLOAD_ID = new RegExp(`^${UUID}$`);
const UPLOAD_FILE = new RegExp(`^(${UUID})\\.(?:jpg|png)$`);
/** A file takes at least one block, so tiny files cannot slip under the cap. */
const BLOCK = 4096;
const onDisk = (size: number) => Math.ceil(Math.max(size, 1) / BLOCK) * BLOCK;

export class WitnessStorageFullError extends Error {}

async function removeFile(path: string) {
  await unlink(path).catch((e: NodeJS.ErrnoException) => {
    if (e.code !== 'ENOENT') throw e;
  });
}

export class WitnessPhotos {
  /** Bytes in the directory; null = scan it before the next check. */
  private used: number | null = null;
  /** One operation at a time, so parallel uploads cannot pass the check together. */
  private queue: Promise<unknown> = Promise.resolve();

  constructor(
    private readonly dir: string,
    private readonly limits: { maxBytes: number; minFreeBytes: number },
  ) {}

  private exclusive<T>(fn: () => Promise<T>): Promise<T> {
    const run = this.queue.then(fn);
    this.queue = run.catch(() => {});
    return run;
  }

  private async check(incoming: number) {
    await mkdir(this.dir, { recursive: true });
    if (this.used === null) {
      let sum = 0;
      for (const name of await readdir(this.dir)) sum += onDisk((await stat(join(this.dir, name))).size);
      this.used = sum;
    }
    if (this.used + incoming > this.limits.maxBytes) throw new WitnessStorageFullError('size cap');
    const fs = await statfs(this.dir);
    if (fs.bavail * fs.bsize - incoming < this.limits.minFreeBytes) throw new WitnessStorageFullError('low disk space');
  }

  /** Throws WitnessStorageFullError when not even the smallest photo fits. */
  assertRoom(): Promise<void> {
    return this.exclusive(() => this.check(BLOCK));
  }

  /** Writes the photo and returns its path, or throws WitnessStorageFullError. */
  save(name: string, bytes: Buffer): Promise<string> {
    return this.exclusive(async () => {
      const size = onDisk(bytes.length);
      await this.check(size);
      const path = join(this.dir, name);
      try {
        await writeFile(path, bytes);
      } catch (e) {
        this.used = null;
        await removeFile(path).catch(() => {});
        throw e;
      }
      this.used = (this.used ?? 0) + size;
      return path;
    });
  }

  /**
   * Deletes uploaded reports created before `before`: the file first, so a failed unlink keeps the
   * row for the next run. Also removes files as old as that without a row (a crash mid-upload).
   * Returns the number of deleted reports.
   */
  purge(store: Store, before: number): Promise<number> {
    return this.exclusive(async () => {
      this.used = null;
      const reports = (await store.listWitnessReports()).filter((r) => UPLOAD_ID.test(r.id));
      const gone: string[] = [];
      let failure: unknown;
      for (const r of reports) {
        if (r.createdAt >= before) continue;
        try {
          // Never follow a stored path out of the photo directory.
          if (resolve(dirname(r.photoPath)) === resolve(this.dir)) await removeFile(r.photoPath);
          gone.push(r.id);
        } catch (e) {
          failure = e;
        }
      }
      await store.deleteWitnessReports(gone);

      const known = new Set(reports.map((r) => r.id));
      const names = await readdir(this.dir).catch((e: NodeJS.ErrnoException) => {
        if (e.code === 'ENOENT') return [];
        throw e;
      });
      for (const name of names) {
        const id = UPLOAD_FILE.exec(name)?.[1];
        if (!id || known.has(id)) continue;
        const path = join(this.dir, name);
        if ((await stat(path)).mtimeMs < before) await removeFile(path);
      }
      if (failure) throw failure;
      return gone.length;
    });
  }
}

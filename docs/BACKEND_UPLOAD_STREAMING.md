# Backend upload streaming — resource-exhaustion fix

Security audit finding (medium): the relay's release-upload endpoint buffered the entire APK in
memory, and the detection-log summary re-parsed up to 30 days of NDJSON on every request. Both
allowed resource exhaustion. This document describes what was changed and what remains for the
HTTP layer.

## 1. APK upload: `part.toBuffer()` → streaming

### The problem

`SafeFrame-Backend/src/api/http-routes.ts` (~line 788) read the whole multipart file part into
memory:

```ts
bytes = await part.toBuffer();   // 300 MB bodyLimit → 300 MB heap per concurrent upload
```

With `LIMITS.uploadBytes = 300 MB` and a route rate limit of 6/min, six concurrent uploads could
pin ~1.8 GB of heap and OOM the relay.

### What changed in this branch

- **`src/releases/admin-release-publisher.ts`** gained `publishReleaseStream(dir, input)` and
  `PublishStreamInput`. It pipes a `Readable` (the multipart part's `part.file`) to a temp file in
  the releases directory through a `Transform` that computes SHA-256 incrementally and enforces a
  `maxBytes` cap — constant memory regardless of APK size. The temp file is then validated
  (`readApk`), renamed into place atomically, and `latest.json` is updated, exactly like the
  buffered `publishRelease` path. A rejected upload unlinks the temp file and leaves no trace.
- The buffered `publishRelease(dir, { bytes })` is unchanged and still works; existing callers and
  tests are unaffected.

### What the HTTP-layer session must do in `http-routes.ts`

1. **Replace the buffer read** at ~line 788. Instead of:

   ```ts
   bytes = await part.toBuffer();
   ```

   pipe the file part to disk and call the streaming publisher:

   ```ts
   // inside `for await (const part of req.parts())`, when `part.type === 'file'`
   // and `part.fieldname === 'apk'`:
   const published = await publishReleaseStream(dir, {
     channel,
     stream: part.file,
     fileName: part.filename,
     notes: channel === 'release' ? notes : undefined,
     maxBytes: LIMITS.uploadBytes,
   });
   ```

   (Collect the `notes` field first, or buffer only the small non-file fields; only the `apk`
   file part must be streamed.)

2. **Lower `LIMITS.uploadBytes`** (http-routes.ts line ~48) from `300 * 1024 * 1024` to
   `150 * 1024 * 1024`. The universal APK is ~100–155 MB; 150 MB is enough headroom and halves
   the worst-case memory/disk pressure per upload. This one-line change was intentionally left
   for the http-routes session because another session owns that file.

3. **Keep the `bodyLimit: LIMITS.uploadBytes`** route option so Fastify rejects over-size
   requests before they reach the handler, and keep the 6/min route rate limit.

### Why streaming to disk first is safe here

The original code comment justified buffering with "writing it to disk first would leave a
half-written release behind on any later error". The streaming path keeps that guarantee: bytes
go to a **temp file** (`.upload-<random>.part`), and only a fully written, validated APK is
`rename()`d over the final name. The manifest (`latest.json`) is still written last, so phones
never see a release whose file is missing or partial. A crash mid-upload leaves at worst an
orphan `.part` file, which `prune()` already cleans up (it matches `.part-`).

## 2. Detection summary: TTL cache + append invalidation

### The problem

`src/telemetry/detection-log-storage.ts` `summary()` re-read and `JSON.parse`d up to 30 days of
NDJSON (plain + gzip) on **every** request — line-by-line parse, array collection, sort — with no
cache. Repeated polling of the telemetry page burned CPU and I/O continuously.

### What changed

- **TTL cache**: `summary()` results are cached in memory keyed by `days|app`, with a 60 s TTL
  (`SUMMARY_CACHE_TTL_MS`). A cache hit returns the stored result without touching disk.
- **Append invalidation**: `append()` clears the whole summary cache (and the per-day line cache)
  after writing, so fresh detection data is never hidden by a stale cache entry.
- **Per-day line cache**: parsed lines of each day file are cached keyed by file name + mtime +
  size, so even a cache miss (first request after an append or TTL expiry) does not re-parse
  unchanged days.

### Note on digest pre-aggregation

The audit suggested pre-aggregating per-day digests via `daily-digest-builder.ts` on append so
`summary()` would only merge digests. `DayDigest` intentionally carries only a compact subset
(covered, frames, byApp, byClass, heatMinutes, perfMinutes); the full summary also needs score
histograms, medians, skin shares, skip reasons, latency percentiles and per-device repeat
windows, which the digest does not hold. The TTL + line cache therefore caches the **full**
summary result rather than only digests. A future change could extend `DayDigest` (or add a
second pre-aggregated structure) to move more of the computation to append time; that is
out of scope for this fix.

## 3. MemoryStore / PgStore parity

### The problem

- `insertDevice`: `MemoryStore` overwrote an existing row (`Map.set`); `PgStore` used
  `onConflictDoNothing()` (keeps the existing row). Divergent behaviour.
- `insertPairing`: `PgStore` threw on a duplicate `sid` (unique constraint → 500); `MemoryStore`
  silently overwrote. Divergent behaviour.

### What changed

`PgStore` is the reference. `MemoryStore` now matches it:

- `insertDevice` is a no-op when the id already exists (first write wins), like
  `onConflictDoNothing()`.
- `insertPairing` throws on a duplicate `sid` instead of overwriting.

A differential test (`test/store-parity.test.ts`) runs the same operation sequence against both
stores and asserts identical outcomes (returned values, thrown errors, and resulting state).

## Files changed in this branch

| File | Change |
| --- | --- |
| `SafeFrame-Backend/src/releases/admin-release-publisher.ts` | Added `publishReleaseStream`, `PublishStreamInput`, `streamToTempFile` |
| `SafeFrame-Backend/src/telemetry/detection-log-storage.ts` | TTL summary cache, per-day line cache, append invalidation |
| `SafeFrame-Backend/src/database/in-memory-store.ts` | `insertDevice` no-op on conflict; `insertPairing` throws on duplicate |
| `SafeFrame-Backend/test/store-parity.test.ts` | New differential test (MemoryStore vs PgStore semantics) |
| `SafeFrame-Backend/test/detection-log-cache.test.ts` | New cache behaviour tests |
| `SafeFrame-Backend/test/admin-publish-stream.test.ts` | New streaming publish tests |
| `docs/BACKEND_UPLOAD_STREAMING.md` | This document |

## Left for the http-routes.ts session (not touched here)

- `http-routes.ts` ~line 788: replace `part.toBuffer()` with `publishReleaseStream` (see §1).
- `http-routes.ts` line ~48: lower `LIMITS.uploadBytes` from 300 MB to 150 MB.

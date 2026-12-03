# Relay 1.11.2: the detection log accepts every skip reason

Deployed 2026-12-03. Relay only; no app release.

## Fixed

Since app 2.8.0 the detection log sends the `why` values `huge`, `aspect`, `flat`, `edge` and
`chrome`, but the relay's upload schema listed only `skin`, `size`, `wait` and `shape`. The schema
is strict, so one such detection refused the whole batch with 400. The phone keeps unsent entries
and retries the same batch every 30 seconds, so nothing after it arrived either. Seen on
2026-12-03: one batch of frame counts stored, the next 11 uploads answered 400.

All nine reasons are now in `SKIP_REASONS` (`src/digest.ts`). The summary counts them: `byWhy` in
`format=json` has the five new keys; the text and CSV tables add the new columns (at the end in
CSV) only when the data holds one.

## Not recovered, not changed

- Entries live only in the phone's memory. A measurement whose app process has since ended is lost.
- The app still retries a refused batch forever. An app change (drop or split a batch on 400) is
  not part of this release.

## Verification

`npm test` 136 passed, 1 skipped (Postgres integration); lint and build clean. After deployment
`scripts/verify-deploy.sh` passed, `/health/deep` ok, and the running container's schema accepts the
five new reasons. No real phone upload has been seen yet.

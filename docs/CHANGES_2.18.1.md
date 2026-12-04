# SafeFrame 2.18.1 (versionCode 72)

Android only. No relay change (1.14.0 stays), no iOS change.

## Why

After 2.18.0 was published, a phone did not offer the update. The relay was fine
(`/app/android/latest` gave 71, the APK downloaded with the right size, no canary or rollout).
The cause was on the phone:

- The self-update only checked when MainActivity resumed, and at most every 30 minutes. The
  30 minutes live in the memory of the process, and SafeFrame's process keeps running (protection
  service), so they did not reset.
- A failed check counted as "up to date": `fetchLatest` returned `null` for any non-2xx answer
  (also a 502 while the relay restarted during the deploy) and for network errors.
- There was no check without opening the app.

## What changed

- `update/UpdateWorker.kt` (new): a WorkManager periodic job every 6 hours, unique name
  `SafeFrameUpdate`, `KEEP`, constraints: unmetered network, battery not low. It runs the same
  check as an opening and waits for it, so the download finishes inside the job. A dialog the user
  still has to answer (permission, cancelled install, mobile-data download) is left alone.
- `AppUpdater.schedule` is called from `ChildSafetyApplication`'s startup thread.
- `fetchLatest`: only 404 means "nothing published"; any other failure throws. `check` then
  resets the 30-minute window, so the next opening asks again.
- `AppUpdater.checkNow` and a "Frissítés keresése" link under the version in both settings
  screens (parent `SettingsScreen`, child-phone `ChildAdminScreen`). A manual check shows
  "A SafeFrame naprakész" or "Nem érem el a SafeFrame szerverét"; the automatic checks stay silent.
- Install itself is unchanged: on Android 12+ with SafeFrame as installer of record it installs
  without a dialog (also from the background job); otherwise Android's dialog comes up, or a
  notification when the app is not on screen.

## Note for phones on 2.18.0 or older

They do not have the background job yet. They pick up 2.18.1 the old way: open SafeFrame once
(if it was opened in the last 30 minutes, force-stop it first). From 2.18.1 on, updates arrive
in the background.

## Tests

See the PR for what was run.

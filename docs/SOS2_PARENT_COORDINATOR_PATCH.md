# SOS 2.0 Parent — coordinator cleanup (applied)

Status: **integrated; no further patch is required.** The calls below are present in the current
`4.0` worktree. This document records the integration rather than asking another owner to apply it.

## `FamilySyncManager.forgetFamily(familyId)` — per-family unpair cleanup

File: `SafeFrame-Android/app/family-and-protection/server-sync/FamilySyncManager.kt`.

At the end of `forgetFamily` the integrated code calls:

```kotlin
com.childsafety.engine.sync.Sos2ParentDedupe.clearFamily(app, familyId)
com.childsafety.engine.sync.Sos2ParentLocationSharing.clearFamily(app, familyId)
com.childsafety.engine.sync.Sos2NotificationSlotAllocator.clearFamily(app, familyId)
```

`Sos2ParentLocationSharing.clearFamily` also stops the listener when the removed family owns the
active share. The other families' opt-in state is left untouched.

## `FamilySyncManager.eraseEverywhere()` — full wipe cleanup

At the end of `eraseEverywhere` the integrated code calls:

```kotlin
com.childsafety.engine.sync.Sos2ParentLocationSharing.stopAll(app)
com.childsafety.engine.sync.Sos2ParentLocationSharing.clearAll(app)
com.childsafety.engine.sync.Sos2ParentDedupe.clear(app)
com.childsafety.engine.sync.Sos2NotificationSlotAllocator.clearAll(app)
```

`MainActivity.wipeAllData()` repeats the stop/clear calls before invoking `eraseEverywhere`; the
operations are idempotent, so both the UI path and other erase callers are covered.

## Additional lifecycle hardening in the integrated tree

- Resolve/cancel reads `Sos2NotificationSlotAllocator.existingNotificationId()` **before**
  `free()`. It never allocates a fresh ID just to cancel a resolved incident's old notification.
- `recordOptOut()` stops the matching family/incident listener itself; queued fixes re-check the
  active session, family, role, opt-in and active incident immediately before sending.
- A failed/no-provider location registration tears down the session and cannot send a last-known
  fix. A late system callback after `removeUpdates()` is ignored.
- Parent incident location UI carries an explicit family id and shows only the parent's own
  parent→child share. Other parents' precise fixes are not rendered on Android or iOS parent
  surfaces.

## Verification

The integrated Android/Wear/core compile passed with versionCode 107. The final centralized test
counts and the test APK result are recorded in `README-4.0.md`; real-device unpair/wipe, permission
and notification behavior still requires an on-device canary.

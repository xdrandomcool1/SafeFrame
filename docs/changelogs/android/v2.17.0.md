# SafeFrame 2.17.0 and SafeFrame Szülő (iOS) 1.3.0: the parent's phone manages the child's phone

2.17.0 (versionCode 70) moves everything the child phone's "parent mode" used to set to the
parent apps: the Android parent role and the iPhone app SafeFrame Szülő 1.3.0, which also gets the
forest redesign. The child's phone keeps a small PIN-protected area with only what is bound to that
phone. Wear and the relay are unchanged (relay 1.11.x; all new data travels inside the existing
end-to-end encrypted envelopes). Detection, thresholds, the model and logging are unchanged.

Wire details: docs/PAIRING_PROTOCOL.md §8. Vectors: docs/test-vectors/remote-control.json.

## 1. Inventory: the child's parent mode (2.16) and where each function lives now

| Function in the 2.16 child parent mode | Parent apps before (Android 2.16 / iOS 1.2) | 2.17.0 / iOS 1.3.0 | On the child's phone (PIN area) |
| --- | --- | --- | --- |
| Daily and weekend limit, downtime, school time, blocked categories, age presets | yes / yes | unchanged, plus an applied / pending line | removed |
| Always-allowed apps | Android: picked from the **parent's** apps (wrong list) / iOS: no | picked from the **child's** app list, sent as `allowedApps` (only to a 2.17 child), with status | removed; a local picker remains only while the parent app is older |
| AI protection on/off, watched apps, scan frequency | yes / yes | unchanged, plus an applied / pending line | the screen-capture permission (Android dialog) stays |
| Family DNS filter choice | no / yes (iOS only) | chooser on the parent's AI protection page (Android too) | VPN consent and status stay; chooser only while the parent app is older |
| "Ask before sending" (keyboard nudges) | no / no | `child_settings` toggle | removed (fallback while the parent app is older) |
| Vibration on the child's phone | no / no | `child_settings` toggle | removed (fallback) |
| Debug: confidence on the plates | no / no | `child_settings` toggle | removed (fallback) |
| Debug: detection log to the relay | no / no | `child_settings` toggle, with upload status (failing / last upload, 15-min resolution) | removed (fallback) |
| Child's name | Android: local only / iOS: sent in limits | sent in `limits_update` from both | — |
| Permission status: usage access, overlay, notifications, keyboard, location, battery, uninstall protection, screen capture, DNS | partial (usage access, protection running) | read-only checklist "A gyerek telefonja", from the heartbeat; Settings row shows how many need attention | **stays**: each needs Android's own dialog on that phone |
| Uninstall protection on/off | no | status only | **stays**: device-admin dialog on that phone |
| Typing settings (keyboard look, number row, suggestions, glide, height) | no | — | **stays**: the child's own preferences, local |
| +15 minutes | quick action already remote | — | **stays** as "Ha nincs kapcsolat": works offline, the parent sees it at the next sync |
| Today's time per app | no | not sent (privacy) | **stays** local ("Ma ezen a telefonon") |
| Pairing, PIN change, delete all data | own pairing / PIN on each phone | — | **stays**: bound to the phone, must work when the parent's phone is lost; the PIN change still syncs as `pin_update` |
| Diagnostics: connection, sync now, copy report, share log | no | — | **stays**: device-local logs, shared only by hand |
| Proof room, decision ledger, measurement and fingerprint | no | — | **stays**: they show on-device images and decisions that never leave the phone |
| Privacy / "what does SafeFrame see" / "what does the relay store" | partly | — | **stays** (transparency for the child) |

The PIN stays required wherever it was: the child's PIN area, pairing (family PIN, relay 1.11.0)
and the parent apps' own lock. Remote commands are authenticated exactly as before (signed
requests, family-key envelopes); there is no new command path.

## 2. Honest state on the parent

Every remote area (limits, AI protection, child settings) shows one line once something was sent:
"Alkalmazva a gyerek telefonján", "Elküldve, vár a gyerek telefonjára (utoljára jelentkezett: …)",
"… 2.17-nél régebbi, ezért nem tudja visszaigazolni" or "… ehhez túl régi". The parent never adopts
the child's reported values for an area whose own edit is still pending, so an edit made while the
child is offline survives. The checklist shows "Nincs adat" for anything not reported, never "Ki".

The child's PIN area says who manages it and "Utolsó üzenet a szülő telefonjáról: …" (any message
from a parent; the parent has no heartbeat).

## 3. Privacy

New on the wire, all inside the envelopes: `child_settings` (four switches + edit time),
`parent_hello` (feature list, platform, version) and heartbeat additions (applied revisions, the
values the child runs, the device checklist as booleans/enums, always-allowed package names). No
message content, images, typed text or per-app usage is sent. docs/PRIVACY.md lists every field.

## 4. Compatibility

- Published 2.16.0/2.16.1 children: limits and protection work as before ("cannot confirm");
  child settings and the allowed-apps picker are disabled with "update the child". Nothing new is
  sent that they could misread (`allowedApps` and `child_settings` only after the child's caps).
- 2.17 child with a 2.16 Android parent or iOS 1.2.0: no `parent_hello`, so the child keeps the
  local fallback switches and its own always-allowed list. A 2.16 parent's `alwaysAllowed` is not
  read (it named the parent's apps).
- Unknown keys and types are ignored on every side (tests: `parentIgnoresHelloAndUnknownTypes`,
  iOS 1.2.0 state-file decode in `RemoteControlTests`).
- Relay: unchanged.

## 5. iOS SafeFrame Szülő 1.3.0

- **Redesign** in the website's forest style (docs/DESIGN_SYSTEM.md, SafeFrame-iOS-Parent/README.md):
  forest background with branch shadow and grain, sand paper cards, terracotta accent, sage
  switches, Inter + Anton (+ JetBrains Mono for codes), SF Symbols. "Ma" stands the day ring on a
  sand disc in the sandstone arch with a minute count-up; the welcome screen has the Anton wordmark
  in the arch. Instrument Serif is removed.
- **Motion**, one-shot only: staggered entrances, ring sweep, count-up, spring tab indicator
  (matched geometry), header parallax, haptics, a success mark after pairing. Reduce Motion and Low
  Power Mode reduce it to fades or nothing. Liquid Glass behind `#available(iOS 26.0, *)` with a
  material fallback.
- **New**: "A gyerek telefonja" (Settings), "Mindig engedélyezett" (Korlátok), applied / pending
  lines, `parent_hello`.
- Build: `xtool/` builds an unsigned IPA on Linux/WSL (`xtool/build.sh`).

## 6. Fixes found while testing on emulators

- "utoljára jelentkezett: 0 perce" now reads "épp most" under a minute.
- The child's PIN area showed when the last `parent_hello` arrived (up to a day old); it now shows
  the last message of any kind from a parent (`anyParentMessageCountsAsSeenButNotAChildOne`).
- The plate-debug switch on the parent no longer says "Csak ezen a telefonon".

## 7. Verification

- Android: app unit tests 210, core 62 (3 live-relay tests skipped as always); lint: the 5 known
  errors, none new.
- iOS: `swift test` on Linux 47/47; `xtool dev build -c release --ipa` builds (unsigned).
- End to end on two emulators (API 33) through a local in-memory relay 1.11.1: onboarding, pairing
  with the family PIN, child settings (pending → applied, verified in the child's storage), limits
  (+15 min, applied), always-allowed apps from the child's list (applied, verified on the child),
  family DNS from the parent (child shows "waiting for permission"), the device checklist, and the
  child's PIN area. Screenshots: docs/screenshots/2.17.0/.
- Not verified: the iOS app on a device or simulator (no macOS here); a real phone; mixed-version
  pairs on devices (covered by unit tests only).

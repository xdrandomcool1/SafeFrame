# SafeFrame — Funkció- és frissítési napló

> SafeFrame (xdrandomcool1/SafeFrame, origin/main)  
> Osszes commit: 399 (merge-ek nelkul: 345) | 2026-09-29 - 2026-12-20

## ANDROID - AI & FELISMERO MOTOR (63)

```text
2026-10-01 18:36 | a0167bd | perf: boost scroll tracking to 10 FPS, anisotropic matching, and enlarged vertical margins
2026-10-01 18:43 | 1fd5fa9 | chore: bump version to v0.0.9 (10 FPS scroll tracking, anisotropic plates, UI & docs update)
2026-10-01 21:30 | d56785e | feat: SafeFrame branding & logo, 320x320 INT8 inference, 5 FPS motion target, false positive tuning
2026-10-01 22:02 | 28055d6 | fix: restore 288x640 native resolution, fix thumbnail noise filter, lower bikini/lingerie thresholds to 0.28 (v0.1.1)
2026-10-02 06:33 | fbc7524 | feat: settled deep scan latch, 120ms cpu idle cooldown floor, simd bulk buffer transfer (v0.1.3)
2026-10-02 09:35 | 4005f25 | feat: hyper-optimized 35ms direct-GPU pipeline, 8 FPS motion, WakeLock and battery optimization anti-kill (v0.1.4)
2026-10-02 16:10 | 2ce16a4 | fix: restore v0.0.2 half-res capture, multi-box plate separation, and settled frame scanning (v0.1.5)
2026-10-02 16:26 | b514e98 | fix: restore live AI scanning on all frames, fix ONNX tensor size mismatch, anti-flicker latch (v0.1.6)
2026-10-02 16:39 | cb9fee2 | fix: enforce 5 FPS floor, 8 FPS motion, eliminate plate jitter with 24px deadband and tight IoU matching (v0.1.7)
2026-10-02 16:58 | f522e52 | feat: lock INT8 model execution, expose active model telemetry, preserve v0.1.7 rock-solid detection stability (v0.1.8)
2026-10-12 21:17 | a39254e | feat(safety): fail-closed detection hardening, watchdog persistence (v0.1.12)
2026-10-31 14:28 | 2ae5b1e | perf: INT8 320x320 allocation-free inference path, faster startup, smaller APK (v0.3.0)
2026-11-23 21:33 | ce03c9c | feat(android): analyse tall screens as two overlapping tiles (2.4.0)
2026-11-23 21:37 | 78ad921 | docs: skin filter, size rule, canary, remote config, thermal guard (2.5.0)
2026-11-24 15:41 | f29902f | feat(android): 2.6.0 detector and onboarding fixes
2026-11-24 21:22 | cf01ecf | fix(android): tile cache after a skipped frame, DNS start from the guard, no empty weekly summary
2026-11-25 15:13 | f935e57 | feat(android): 2.7.0 detector refinements and family features
2026-11-25 19:49 | 4293757 | feat(android): model runtime, 1/3 capture, stage timing, extra mask rules
2026-11-27 21:12 | ef91289 | feat(2.11.0): one detector model on every phone (FP32)
2026-11-27 21:23 | e6165f2 | feat(2.12.0): demo build — thermal guard and dead telemetry removed
2026-11-27 22:17 | 6853e12 | feat(2.13.0): parallel tile inference on two ONNX lanes
2026-11-27 21:56 | 97461ef | fix(2.13.1): parallel-tile path — no thread leak, bounded join, locked invalidate
2026-11-28 09:32 | f53c401 | feat(ui): one-shot feedback motion for quick tiles, PIN and copy
2026-11-28 15:13 | e8e4b82 | chore: untrack research model scratch (327 MB of ONNX experiments)
2026-11-29 11:42 | 1a6abca | chore(model): rename detector to SafeFrame Vision and add license notice
2026-12-07 14:10 | 858addc | perf(model): pin the input's free dimensions in the ONNX session
2026-12-07 14:10 | 717cc06 | perf(detection): keep a still tile's candidates when only the other tile moved
2026-12-07 14:43 | 672a52f | feat(3.3.0): bounded single-tile runs, fail-closed cover on prolonged failure, left-aligned name; version 3.3.0 (79)
2026-12-07 14:46 | f40d038 | fix(3.3.0): nothing thrown on the capture path kills the process; remind at once after a kill
2026-12-07 20:27 | e1dccfb | fix(3.4.0): analyse the last frame the FPS throttle drops (#3)
2026-12-07 20:46 | 73d2356 | perf(3.4.0): ONNX Runtime 1.23.2, model memory-mapped (#4)
2026-12-07 20:49 | c73d2c8 | docs(int8): static QDQ INT8 evaluation and decision note, FP32 stays (#8)
2026-12-07 20:50 | 1835e8b | docs(int8): state the measured speed range of the INT8 candidate (#8)
2026-12-07 21:01 | 5f452aa | perf(3.4.0): XNNPACK switchable for a test build, stays off (#5)
2026-12-07 21:10 | e62443d | perf(3.4.0): row-bulk tile pack, bit-identical tensor (#6)
2026-12-08 09:43 | d5fbcc7 | feat(core): grid search + hot-zone tracking scheduler (3.5.0)
2026-12-08 09:43 | d1b486b | feat(3.5.0): wire the grid scheduler into the detector, remote switch, default OFF
2026-12-08 11:04 | 497fb68 | Revert "Merge pull request #30 from xdrandomcool1/feat/3.5.0-scheduler"
2026-12-13 20:37 | 0b1d451 | refactor(android/ai): group SafeFrame Vision model, detector, capture, overlay, rules and metrics under app/ai
2026-12-13 20:37 | e0e9a67 | refactor(android/core): flatten core packages into feature folders and update Gradle sourceSets
2026-12-13 20:56 | bc9aca9 | docs: point references at the renamed files and folders
2026-12-15 17:00 | 5feab9f | perf(android): add native Rust SIMD engine for AI pipeline, crypto, text risk, keyboard and DNS
2026-12-15 17:54 | 5b81259 | build: make the Rust toolchain optional, stop failing tests without cargo
2026-12-15 17:55 | fb4126f | fix(overlay): stop one-frame plate flashes (refine != scene cut, make-before-break)
2026-12-15 17:55 | 206075f | fix(native): catch panics and pending JNI exceptions in every export
2026-12-15 17:55 | 65b9906 | fix(crypto): keep BouncyCastle semantics on every native crypto edge case
2026-12-15 17:55 | 701ff87 | ci: check the Rust engine, run native and fallback tests, backend tests
2026-12-15 17:58 | 11d86ff | style(native): make the engine clean under clippy -D warnings
2026-12-15 18:37 | 53b1479 | docs(readme): Kotlin vs Rust speed table, median of three runs
2026-12-15 18:44 | 376be17 | docs(readme): describe the native Rust engine, badge, folder tree and test command
2026-12-16 11:08 | 59604bd | feat(android): 3.6.1 native crash breaker and grid confirm-window floor
2026-12-16 13:19 | 23af408 | docs: bring frame rate and scheduler rules up to date
2026-12-16 14:14 | 260d6c5 | feat: 3.6.2 plates follow scrolls and videos, unaccented swear warning
2026-12-16 14:24 | 7cfd0be | feat: swearing alone only warns, aimed insults still signal
2026-12-16 20:24 | 843c2ad | feat(v3.6.3): faster video big shields with 2.5s settle, anti-flicker, single OK keyboard nudge & green bottom bar
2026-12-17 09:34 | ce69692 | fix(3.6.3): local motion keeps the small squares, precise pass after 0.32 s
2026-12-17 10:21 | eae76cd | feat(v3.6.4): hold the plate while a video plays around it, never on a scroll
2026-12-18 18:11 | 669902d | refactor(android): move widgets, sos, notifications, quick-tiles, and watch into dedicated folders
2026-12-18 22:45 | 292e230 | docs: restore full architecture tree and Rust benchmark table in README, remove build/test sections
2026-12-19 08:14 | 7ed467c | docs(privacy): map tiles in the parent's 4x2 location widget
2026-12-20 15:45 | cbc7ca5 | feat(android): 3.7.12 recognition and overlay performance
2026-12-20 19:39 | 3f1b2d5 | fix(android): tighten SOS map place saving and 4.0.2 capture
2026-12-20 21:28 | 0b02bd5 | feat(android,ios): SafeFrame 4.0.5 - child crash fixes, big scroll shields, SOS cleanup
```

## ANDROID - CENZURA, TAKAROLAPOK & SZUROSZABALYOK (60)

```text
2026-09-29 15:15 | 4cb6e6a | Uploading files
2026-09-29 15:28 | 3759a3a | deleted more photos
2026-09-29 18:33 | 296540c | azt csa
2026-09-29 18:46 | b289747 | final_09__29
2026-09-30 14:53 | e05f939 | SafeFrame 0.0.2
2026-09-30 15:33 | 66db08c | feat: SafeFrame v0.0.3 - 100% opaque black mask, full subject coverage, single strict policy
2026-09-30 15:44 | 4700941 | fix: eliminate overlay opacity by removing FLAG_NOT_TOUCHABLE and using FLAG_NOT_TOUCH_MODAL (v0.0.4)
2026-10-01 18:24 | dc2baab | feat: SafeFrame v0.0.8 - aggressive AI censorship, unlimited plates, screen-off battery pause & PIN stop
2026-10-01 18:36 | a0167bd | perf: boost scroll tracking to 10 FPS, anisotropic matching, and enlarged vertical margins
2026-10-01 18:43 | 1fd5fa9 | chore: bump version to v0.0.9 (10 FPS scroll tracking, anisotropic plates, UI & docs update)
2026-10-02 16:10 | 2ce16a4 | fix: restore v0.0.2 half-res capture, multi-box plate separation, and settled frame scanning (v0.1.5)
2026-10-02 16:26 | b514e98 | fix: restore live AI scanning on all frames, fix ONNX tensor size mismatch, anti-flicker latch (v0.1.6)
2026-10-02 16:39 | cb9fee2 | fix: enforce 5 FPS floor, 8 FPS motion, eliminate plate jitter with 24px deadband and tight IoU matching (v0.1.7)
2026-10-02 17:19 | 82957d1 | fix: eliminate mask plate vibration with EMA smoothing, 1000ms latch persistence, and remove redundant invalidations
2026-10-12 21:44 | 81988db | perf+fix: dynamic BuildConfig version display, frame pipeline speedup, crash-safe teardown (v0.1.13)
2026-10-31 14:28 | 2ae5b1e | perf: INT8 320x320 allocation-free inference path, faster startup, smaller APK (v0.3.0)
2026-10-31 18:47 | 16b7766 | refactor: move Android app into SafeFrame-Android/ (history kept)
2026-11-20 17:10 | 0075812 | feat: parent-chosen apps and scan frequency for the AI screen protection (2.0.0)
2026-11-20 17:55 | 620a565 | feat(android): "Evening at home" redesign, parent usage-access fix
2026-11-23 21:23 | a918735 | feat: self-update, detection log and debug labels (app 2.3.1, relay 1.4.1)
2026-11-23 21:18 | ea01fbb | feat(android): skin-tone filter and size rule for masks
2026-11-23 21:37 | 78ad921 | docs: skin filter, size rule, canary, remote config, thermal guard (2.5.0)
2026-11-24 20:51 | da63e37 | feat(android): faster, cooler engine and plates that hold and follow the content (2.6.0)
2026-11-24 21:04 | 1c99245 | feat(android): SOS, places, school time, age presets, weekly summary (2.6.0)
2026-11-25 15:13 | f935e57 | feat(android): 2.7.0 detector refinements and family features
2026-11-25 19:49 | 4293757 | feat(android): model runtime, 1/3 capture, stage timing, extra mask rules
2026-11-25 19:49 | 4174d9e | feat(overlay): merged plates, one region matcher, plate bubble with false-mask report
2026-11-26 19:59 | d02d648 | feat(2.10.0): provable protection — Proof Room, Decision Ledger, Integrity screen
2026-11-29 12:41 | c21e26e | fix(2.14.1): robustness — sync wedge, enforcement window, temporal gap, wipe scope
2026-12-03 09:29 | 078b870 | feat(2.16.0): redesign the Android app in the website's style
2026-12-03 11:16 | 35e740e | fix(2.16.1): stop the welcome preview crash and harden device-dependent paths
2026-12-04 09:00 | ed24741 | Android 2.18.3 + relay 1.14.1: the plate stays put on a still screen
2026-12-04 14:47 | 97174b6 | feat(3.0.0): unprotected-use signal, nudge and cover choices, parent signal guide (iOS parent 1.7.0)
2026-12-04 15:30 | d224494 | feat(3.1.0): fairer skin filter and "2 of the last 3" confirmation (relay 1.16.0)
2026-12-06 18:37 | 15a2d3b | feat(3.2.0): mask only boxes over 70 % skin-coloured, never under a 0.60 score
2026-12-06 19:56 | 946ef24 | feat(3.2.0): covered body-part classes are no longer masked (owner's decision)
2026-12-07 13:52 | 907c7ee | fix(detection): plates on the real display, a turned screen analysed on its own band
2026-12-07 14:46 | f40d038 | fix(3.3.0): nothing thrown on the capture path kills the process; remind at once after a kill
2026-12-07 20:26 | d2cbf14 | perf(3.4.0): per-stage frame timing in [PerfMetrics] (#2)
2026-12-07 21:25 | 9dfdbbd | fix(3.4.0): keep Monk Skin Tone 1-2 and 9-10 under sensor noise (#9)
2026-12-08 11:04 | 93999ee | Revert "Merge pull request #28 from xdrandomcool1/release/3.4.0"
2026-12-08 11:05 | 22d60b4 | Revert "Merge pull request #27: 3.3.0 gyorsabb, pontosabb felismerés, a modell nem áll le csendben (benne a #26: 3.2.0)"
2026-12-13 18:58 | bc85ffe | SafeFrame 3.5.9 (versionCode 87)
2026-12-13 20:37 | 0b1d451 | refactor(android/ai): group SafeFrame Vision model, detector, capture, overlay, rules and metrics under app/ai
2026-12-13 20:37 | f0600c5 | refactor(android/screens): group child, parent, setup, components and theme under app/screens
2026-12-13 20:37 | 7391545 | test(android): organize unit tests by feature and rename benchmark tests
2026-12-15 17:00 | 5feab9f | perf(android): add native Rust SIMD engine for AI pipeline, crypto, text risk, keyboard and DNS
2026-12-15 17:55 | fb4126f | fix(overlay): stop one-frame plate flashes (refine != scene cut, make-before-break)
2026-12-16 11:08 | 59604bd | feat(android): 3.6.1 native crash breaker and grid confirm-window floor
2026-12-16 14:14 | 260d6c5 | feat: 3.6.2 plates follow scrolls and videos, unaccented swear warning
2026-12-16 20:24 | 843c2ad | feat(v3.6.3): faster video big shields with 2.5s settle, anti-flicker, single OK keyboard nudge & green bottom bar
2026-12-17 09:16 | 3a201c1 | ci: run 3.6.3 on an Android emulator with an overlay plate device test
2026-12-17 10:21 | eae76cd | feat(v3.6.4): hold the plate while a video plays around it, never on a scroll
2026-12-18 22:35 | 475c88d | feat(widgets): 2-tap SOS confirm with cooldown, persistent time-request waiting, and full inline parent widget
2026-12-20 14:53 | 6ed77ff | feat(android): rename child pause button to Leállítás, require parent PIN, stop censorship + keyboard nudges + limits (3.7.11)
2026-12-20 15:45 | cbc7ca5 | feat(android): 3.7.12 recognition and overlay performance
2026-12-20 18:11 | 9f218e5 | release: SafeFrame 3.7.13 precise plates and resume fixes
2026-12-20 19:26 | 45458b2 | checkpoint: preserve steady friendly plates work
2026-12-20 19:40 | ff909ce | feat(android): gate steady friendly plates behind default-off flags
2026-12-20 21:28 | 0b02bd5 | feat(android,ios): SafeFrame 4.0.5 - child crash fixes, big scroll shields, SOS cleanup
```

## ANDROID - BILLENTYUZET & SZOVEGBIZTONSAG (27)

```text
2026-10-31 19:10 | 1d88b17 | feat(android): calm parental-control app, limits, agreement and SafeFrame keyboard (v0.9.0)
2026-10-31 19:46 | a869ab4 | docs: 1.0 architecture, pairing/wire protocol and shared text-risk vectors
2026-10-31 20:38 | 832d3df | feat(android): Liquid Glass UI from Figma (v0.10.0)
2026-11-01 19:37 | 92df361 | fix: one parent PIN for the family, iOS location to the parent, a working iOS keyboard
2026-11-01 20:15 | ff323ba | fix: keyboard detects in every app, shared storage on sideloaded iPhones, check screens
2026-11-20 17:55 | 620a565 | feat(android): "Evening at home" redesign, parent usage-access fix
2026-11-23 21:23 | a918735 | feat: self-update, detection log and debug labels (app 2.3.1, relay 1.4.1)
2026-11-29 12:41 | c21e26e | fix(2.14.1): robustness — sync wedge, enforcement window, temporal gap, wipe scope
2026-12-02 18:41 | 5ac9e7f | feat(2.15.0): Gboard-style keyboard and one family PIN verified by the relay (relay 1.11.0, iOS 1.2.0)
2026-12-03 09:29 | 078b870 | feat(2.16.0): redesign the Android app in the website's style
2026-12-04 08:00 | a649140 | Billentyűzet: a küldés előtti figyelmeztetésen csak egy OK gomb
2026-12-04 14:47 | 97174b6 | feat(3.0.0): unprotected-use signal, nudge and cover choices, parent signal guide (iOS parent 1.7.0)
2026-12-13 20:37 | 352eb15 | refactor(android/keyboard): group keyboard modules and dictionaries under app/keyboard
2026-12-13 20:37 | 60efe7b | refactor(android/resources): move manifest, assets and feature-named string resources to app/android-resources
2026-12-13 20:37 | 7391545 | test(android): organize unit tests by feature and rename benchmark tests
2026-12-13 20:37 | e0e9a67 | refactor(android/core): flatten core packages into feature folders and update Gradle sourceSets
2026-12-15 17:00 | 5feab9f | perf(android): add native Rust SIMD engine for AI pipeline, crypto, text risk, keyboard and DNS
2026-12-15 17:55 | 206075f | fix(native): catch panics and pending JNI exceptions in every export
2026-12-15 17:55 | 81ccc01 | fix(text): hand the native classifier the same 500-char tail as Kotlin
2026-12-16 14:14 | 260d6c5 | feat: 3.6.2 plates follow scrolls and videos, unaccented swear warning
2026-12-16 14:24 | 7cfd0be | feat: swearing alone only warns, aimed insults still signal
2026-12-16 20:24 | 843c2ad | feat(v3.6.3): faster video big shields with 2.5s settle, anti-flicker, single OK keyboard nudge & green bottom bar
2026-12-19 15:46 | 751d41d | feat(text-safety): comprehensive safety lexicon for addresses, threats, self-harm, sexuality, and illegal activities
2026-12-19 17:44 | 0aa4974 | fix(keyboard,text-safety): trigger classification on every keystroke, fix URI password bug, add stem & co-occurrence rules
2026-12-19 17:46 | 3897b9a | fix(text-safety): include 'venni' infinitive in drug and weapon co-occurrence rules
2026-12-19 22:05 | 64b93db | feat(v3.7.7): 3332-phrase safety lexicon catalog, child-facing grooming nudge, bump versionCode 100
2026-12-20 06:45 | f2cd285 | chore(release): 3.7.8 / versionCode 101 for the commits after the published 3.7.7
2026-12-20 09:17 | 4458960 | chore(build): Kotlin 2.0.21 (K2) + org.jetbrains.kotlin.plugin.compose
2026-12-20 09:19 | b7b3ce7 | chore(build): routine dependency updates (compileSdk 34 compatible set)
2026-12-20 09:23 | 33350a8 | chore(build): AGP 8.3.2 -> 8.7.3, Gradle 8.7 -> 8.9
2026-12-20 09:30 | 6271622 | chore(release): 3.7.9 / versionCode 102 (Wear 1102) — toolchain & dependency release
2026-12-20 10:31 | 3c97909 | feat(android): persistent background services, boot auto-start, and remove keyboard IME switching (3.7.10)
2026-12-20 10:54 | 07139da | feat(android): keyboard finalization step, QR preview fix, and parent avatar child menu (3.7.11)
2026-12-20 11:31 | 35d00af | feat(android,ios): corner-only child switcher and remove Agreement everywhere (3.7.11)
2026-12-20 11:56 | bfc0a31 | fix(android): prevent mid-word text wrapping on buttons and quick tiles (3.7.11)
2026-12-20 14:28 | 6dc547f | feat(android,ios): remove home helpline card, parent diagnostics/proof sections, and blocked categories (3.7.11)
2026-12-20 14:53 | 6ed77ff | feat(android): rename child pause button to Leállítás, require parent PIN, stop censorship + keyboard nudges + limits (3.7.11)
```

## ANDROID - WIDGETEK, QUICK TILES & APP SHORTCUTS (17)

```text
2026-11-01 13:19 | cf10d2b | feat: SafeFrame 1.0.0 – Android parity with iOS, mandatory pairing, faster sync
2026-11-28 09:32 | f53c401 | feat(ui): one-shot feedback motion for quick tiles, PIN and copy
2026-12-13 20:37 | ea60717 | refactor(android/family): group sync, limits, dns, location, security and watch bridge under app/family-and-protection
2026-12-13 20:56 | bc9aca9 | docs: point references at the renamed files and folders
2026-12-18 16:32 | 22d5181 | feat(android): make Szunet request turn protection off and warn parent
2026-12-18 18:01 | dbed7f9 | feat(widgets): add child SOS, child time-request, and interactive parent alerts widgets
2026-12-18 18:11 | 669902d | refactor(android): move widgets, sos, notifications, quick-tiles, and watch into dedicated folders
2026-12-18 18:27 | 3499604 | fix(widgets): hide parent widget on child phones and refresh widgets immediately
2026-12-18 18:43 | c84aa8e | fix(widgets): also hide child SOS and time-request widgets on parent phones
2026-12-18 22:35 | 475c88d | feat(widgets): 2-tap SOS confirm with cooldown, persistent time-request waiting, and full inline parent widget
2026-12-19 07:17 | 8eefcda | feat(child-widgets): streak and rest-time widgets, time-left tones, two-step heads-up
2026-12-19 07:22 | 0327ae4 | feat(parent-widgets): location and week widgets, per-widget child choice
2026-12-19 07:23 | 17701e1 | feat(shortcuts-digest): launcher shortcuts per role, quiet-hours morning summary, evening digest
2026-12-19 07:31 | 7e18742 | feat(android): check-in widget, answer notes UI, request templates, quiet-hours check-ins
2026-12-19 08:06 | f0a4545 | fix(widgets): all seven streak dots; 3.7.6 / 1.7.2 changelogs: what was verified
2026-12-19 22:29 | 3b52b5a | fix(widgets,ui): 5s SOS widget cooldown and light text contrast in SignalGuideDialog
2026-12-19 22:47 | a371916 | fix(widgets): restore plain +15 p, +30 p, +60 p buttons on child time-request widget
```

## ANDROID - GYEREK: IDOKORLAT (4)

```text
2026-10-31 19:10 | 1d88b17 | feat(android): calm parental-control app, limits, agreement and SafeFrame keyboard (v0.9.0)
2026-11-24 21:04 | 1c99245 | feat(android): SOS, places, school time, age presets, weekly summary (2.6.0)
2026-12-13 20:37 | ea60717 | refactor(android/family): group sync, limits, dns, location, security and watch bridge under app/family-and-protection
2026-12-19 07:17 | 8eefcda | feat(child-widgets): streak and rest-time widgets, time-left tones, two-step heads-up
```

## ANDROID - GYEREK: KEREK (IDO & SZUNET) (10)

```text
2026-10-31 19:31 | 1173b36 | feat(android): child picks any request amount, parent can grant a different one (v0.9.1)
2026-12-18 16:32 | 47ab28f | feat(core): add distinct protection-pause request protocol (pause_request / pause_answer)
2026-12-18 16:32 | 22d5181 | feat(android): make Szunet request turn protection off and warn parent
2026-12-18 18:01 | dbed7f9 | feat(widgets): add child SOS, child time-request, and interactive parent alerts widgets
2026-12-18 18:43 | c84aa8e | fix(widgets): also hide child SOS and time-request widgets on parent phones
2026-12-18 22:35 | 475c88d | feat(widgets): 2-tap SOS confirm with cooldown, persistent time-request waiting, and full inline parent widget
2026-12-19 07:31 | 7e18742 | feat(android): check-in widget, answer notes UI, request templates, quiet-hours check-ins
2026-12-19 22:47 | a371916 | fix(widgets): restore plain +15 p, +30 p, +60 p buttons on child time-request widget
2026-12-20 14:53 | 6ed77ff | feat(android): rename child pause button to Leállítás, require parent PIN, stop censorship + keyboard nudges + limits (3.7.11)
2026-12-20 14:55 | 0236646 | fix(android): use onOpen callback in RequestCard for Leállítás PIN sheet
```

## ANDROID - GYEREK: SOS (12)

```text
2026-11-24 21:04 | 1c99245 | feat(android): SOS, places, school time, age presets, weekly summary (2.6.0)
2026-12-18 16:35 | 7d7f01b | feat(sos): 5-second loud multi-stream SOS buzz alert and background parent sync
2026-12-18 17:20 | f34544c | fix(sos): play loud custom SOS alarm across Alarm, Media, and Notification streams
2026-12-18 18:01 | 26a9020 | feat(sos): add instant stop button and interactive map preview to SOS notification
2026-12-18 18:01 | dbed7f9 | feat(widgets): add child SOS, child time-request, and interactive parent alerts widgets
2026-12-18 18:11 | 669902d | refactor(android): move widgets, sos, notifications, quick-tiles, and watch into dedicated folders
2026-12-18 18:43 | c84aa8e | fix(widgets): also hide child SOS and time-request widgets on parent phones
2026-12-18 22:35 | 475c88d | feat(widgets): 2-tap SOS confirm with cooldown, persistent time-request waiting, and full inline parent widget
2026-12-19 15:30 | c7b89d5 | feat(sos): softer deeper sustained SOS chime and rear flashlight blink
2026-12-19 22:29 | 3b52b5a | fix(widgets,ui): 5s SOS widget cooldown and light text contrast in SignalGuideDialog
2026-12-20 18:18 | 54c5a96 | checkpoint: SafeFrame 4.0 SOS 2.0 integration
2026-12-20 21:28 | 0b02bd5 | feat(android,ios): SafeFrame 4.0.5 - child crash fixes, big scroll shields, SOS cleanup
```

## ANDROID - GYEREK: CHECK-IN & HELYMEGJELOLES (3)

```text
2026-11-24 21:04 | 1c99245 | feat(android): SOS, places, school time, age presets, weekly summary (2.6.0)
2026-12-13 20:37 | ea60717 | refactor(android/family): group sync, limits, dns, location, security and watch bridge under app/family-and-protection
2026-12-19 07:31 | 7e18742 | feat(android): check-in widget, answer notes UI, request templates, quiet-hours check-ins
```

## ANDROID - GYEREK: DNS SZURO (4)

```text
2026-11-24 21:08 | c5e1dd1 | feat(android): family DNS filter as a DNS-only VPN, off by default (2.6.0)
2026-11-24 21:22 | cf01ecf | fix(android): tile cache after a skipped frame, DNS start from the guard, no empty weekly summary
2026-12-13 20:37 | ea60717 | refactor(android/family): group sync, limits, dns, location, security and watch bridge under app/family-and-protection
2026-12-15 17:00 | 5feab9f | perf(android): add native Rust SIMD engine for AI pipeline, crypto, text risk, keyboard and DNS
```

## ANDROID - GYEREK: PROOF ROOM & BIZONYITHATO VEDELEM (6)

```text
2026-11-26 19:59 | d02d648 | feat(2.10.0): provable protection — Proof Room, Decision Ledger, Integrity screen
2026-11-27 21:12 | ef91289 | feat(2.11.0): one detector model on every phone (FP32)
2026-11-29 11:42 | 1a6abca | chore(model): rename detector to SafeFrame Vision and add license notice
2026-12-04 14:47 | 97174b6 | feat(3.0.0): unprotected-use signal, nudge and cover choices, parent signal guide (iOS parent 1.7.0)
2026-12-13 20:37 | 0b1d451 | refactor(android/ai): group SafeFrame Vision model, detector, capture, overlay, rules and metrics under app/ai
2026-12-15 17:00 | 5feab9f | perf(android): add native Rust SIMD engine for AI pipeline, crypto, text risk, keyboard and DNS
```

## ANDROID - GYEREK: EGYEB (BEALLITAS, UI, SZERVEZES) (7)

```text
2026-11-01 13:19 | cf10d2b | feat: SafeFrame 1.0.0 – Android parity with iOS, mandatory pairing, faster sync
2026-11-01 16:07 | 2128d9e | feat: new setup flow, two app icons, haptics, uninstall protection (Android 1.2.0, iOS 1.1.0)
2026-11-28 09:32 | f53c401 | feat(ui): one-shot feedback motion for quick tiles, PIN and copy
2026-12-04 13:21 | cc8bbfb | feat(parent): Mai összefoglaló (day summary) card and page, animated sub-pages, offline row
2026-12-13 20:37 | f0600c5 | refactor(android/screens): group child, parent, setup, components and theme under app/screens
2026-12-13 20:37 | 60efe7b | refactor(android/resources): move manifest, assets and feature-named string resources to app/android-resources
2026-12-18 18:27 | 3499604 | fix(widgets): hide parent widget on child phones and refresh widgets immediately
```

## ANDROID - SZULO: PAROSITAS & PIN (11)

```text
2026-10-31 19:10 | 60eac3e | privacy: remove remote log shipping and benchmark upload
2026-10-31 19:46 | a869ab4 | docs: 1.0 architecture, pairing/wire protocol and shared text-risk vectors
2026-11-01 08:32 | 6bd72b0 | feat(android): E2E-encrypted family sync and QR pairing (v0.11.0)
2026-11-01 13:19 | cf10d2b | feat: SafeFrame 1.0.0 – Android parity with iOS, mandatory pairing, faster sync
2026-11-01 19:37 | 92df361 | fix: one parent PIN for the family, iOS location to the parent, a working iOS keyboard
2026-11-01 20:34 | 42cf39c | feat(ios): one app for child and parent; the child's phone goes straight to the QR code
2026-11-28 09:32 | f53c401 | feat(ui): one-shot feedback motion for quick tiles, PIN and copy
2026-12-02 18:41 | 5ac9e7f | feat(2.15.0): Gboard-style keyboard and one family PIN verified by the relay (relay 1.11.0, iOS 1.2.0)
2026-12-07 14:10 | 858addc | perf(model): pin the input's free dimensions in the ONNX session
2026-12-13 20:37 | f0600c5 | refactor(android/screens): group child, parent, setup, components and theme under app/screens
2026-12-19 21:50 | 8e044fd | fix(pairing): 3.7.7 / iOS parent 1.7.3: QR pairing that scans
2026-12-20 11:31 | 35d00af | feat(android,ios): corner-only child switcher and remove Agreement everywhere (3.7.11)
2026-12-20 14:28 | 6dc547f | feat(android,ios): remove home helpline card, parent diagnostics/proof sections, and blocked categories (3.7.11)
```

## ANDROID - SZULO: SZINKRON & ERTESITESEK (23)

```text
2026-10-31 19:10 | 60eac3e | privacy: remove remote log shipping and benchmark upload
2026-10-31 19:46 | a869ab4 | docs: 1.0 architecture, pairing/wire protocol and shared text-risk vectors
2026-10-31 20:14 | 03c90d3 | feat: Figma exports (iOS, Android, design system) and :core sync client
2026-11-01 08:32 | 6bd72b0 | feat(android): E2E-encrypted family sync and QR pairing (v0.11.0)
2026-11-01 13:19 | cf10d2b | feat: SafeFrame 1.0.0 – Android parity with iOS, mandatory pairing, faster sync
2026-11-01 13:54 | 78b5de5 | feat(android): Wear OS app, optional FCM push, 1.1.0
2026-11-23 21:25 | 7ab9c7e | feat(android): canary-aware updater, remote tuning, richer detection log (2.5.0)
2026-11-29 12:41 | c21e26e | fix(2.14.1): robustness — sync wedge, enforcement window, temporal gap, wipe scope
2026-12-02 18:41 | 5ac9e7f | feat(2.15.0): Gboard-style keyboard and one family PIN verified by the relay (relay 1.11.0, iOS 1.2.0)
2026-12-04 13:21 | cc8bbfb | feat(parent): Mai összefoglaló (day summary) card and page, animated sub-pages, offline row
2026-12-04 13:23 | 95a4f01 | feat(ios-parent 1.6.0): Mai összefoglaló, offline row, motion gated by Reduce Motion
2026-12-08 09:43 | d1b486b | feat(3.5.0): wire the grid scheduler into the detector, remote switch, default OFF
2026-12-13 20:37 | ea60717 | refactor(android/family): group sync, limits, dns, location, security and watch bridge under app/family-and-protection
2026-12-13 20:37 | d26f3e6 | refactor(backend/telemetry): group telemetry, dashboard and notifications modules
2026-12-18 16:35 | 7d7f01b | feat(sos): 5-second loud multi-stream SOS buzz alert and background parent sync
2026-12-18 17:20 | f34544c | fix(sos): play loud custom SOS alarm across Alarm, Media, and Notification streams
2026-12-18 18:01 | 26a9020 | feat(sos): add instant stop button and interactive map preview to SOS notification
2026-12-18 18:11 | 669902d | refactor(android): move widgets, sos, notifications, quick-tiles, and watch into dedicated folders
2026-12-18 20:39 | 4588429 | feat: premium redesign (Android 3.7.4, iOS parent 1.7.1), built-in relay
2026-12-19 07:23 | 17701e1 | feat(shortcuts-digest): launcher shortcuts per role, quiet-hours morning summary, evening digest
2026-12-19 07:27 | a696561 | feat(wire): answer notes and check-ins, Android core (work in progress)
2026-12-19 07:31 | 7e18742 | feat(android): check-in widget, answer notes UI, request templates, quiet-hours check-ins
2026-12-19 21:48 | 1e0bc2d | fix(build): default SAFEFRAME_API_BASE_URL to production relay when unset
```

## ANDROID - SZULO: TAVKEZELES & SZABALYOK (19)

```text
2026-10-31 19:10 | 60eac3e | privacy: remove remote log shipping and benchmark upload
2026-10-31 19:31 | 1173b36 | feat(android): child picks any request amount, parent can grant a different one (v0.9.1)
2026-11-20 17:10 | 0075812 | feat: parent-chosen apps and scan frequency for the AI screen protection (2.0.0)
2026-11-23 21:25 | 7ab9c7e | feat(android): canary-aware updater, remote tuning, richer detection log (2.5.0)
2026-11-24 21:04 | 1c99245 | feat(android): SOS, places, school time, age presets, weekly summary (2.6.0)
2026-12-03 14:17 | 514c6e1 | feat(2.17.0): manage the child's phone from both parent apps, redesign iOS (1.3.0)
2026-12-08 09:43 | d1b486b | feat(3.5.0): wire the grid scheduler into the detector, remote switch, default OFF
2026-12-18 16:32 | 47ab28f | feat(core): add distinct protection-pause request protocol (pause_request / pause_answer)
2026-12-18 16:32 | 22d5181 | feat(android): make Szunet request turn protection off and warn parent
2026-12-18 18:01 | dbed7f9 | feat(widgets): add child SOS, child time-request, and interactive parent alerts widgets
2026-12-18 18:11 | 669902d | refactor(android): move widgets, sos, notifications, quick-tiles, and watch into dedicated folders
2026-12-18 18:27 | 3499604 | fix(widgets): hide parent widget on child phones and refresh widgets immediately
2026-12-18 18:43 | c84aa8e | fix(widgets): also hide child SOS and time-request widgets on parent phones
2026-12-18 22:35 | 475c88d | feat(widgets): 2-tap SOS confirm with cooldown, persistent time-request waiting, and full inline parent widget
2026-12-19 07:22 | 0327ae4 | feat(parent-widgets): location and week widgets, per-widget child choice
2026-12-19 07:27 | a696561 | feat(wire): answer notes and check-ins, Android core (work in progress)
2026-12-19 07:31 | 7e18742 | feat(android): check-in widget, answer notes UI, request templates, quiet-hours check-ins
2026-12-19 07:38 | 05dfe53 | feat: 3.7.6 / iOS parent 1.7.2: check-ins and answer notes on both platforms, watch tile and complication, docs
2026-12-20 19:36 | c3e3693 | feat(android): integrate parent UX + SOS2 protocol fixes for 4.0.2
```

## ANDROID - SZULO: TOBB GYEREK & GOOGLE MENTES (4)

```text
2026-11-01 16:40 | e5b5157 | feat: optional Google sign-in to restore a family on a new parent phone
2026-12-04 06:22 | b51301b | feat(android 2.18.0): several children on one parent phone, one family each
2026-12-04 08:02 | 8febe4d | Android 2.18.2: release build with Google sign-in (family restore)
2026-12-19 07:22 | 0327ae4 | feat(parent-widgets): location and week widgets, per-widget child choice
```

## ANDROID - SZULO: OSSZEFOGLALOK & JELZESEK (13)

```text
2026-11-01 19:37 | 92df361 | fix: one parent PIN for the family, iOS location to the parent, a working iOS keyboard
2026-11-24 21:04 | 1c99245 | feat(android): SOS, places, school time, age presets, weekly summary (2.6.0)
2026-11-24 21:22 | cf01ecf | fix(android): tile cache after a skipped frame, DNS start from the guard, no empty weekly summary
2026-12-04 13:21 | cc8bbfb | feat(parent): Mai összefoglaló (day summary) card and page, animated sub-pages, offline row
2026-12-04 13:23 | 95a4f01 | feat(ios-parent 1.6.0): Mai összefoglaló, offline row, motion gated by Reduce Motion
2026-12-04 14:47 | 97174b6 | feat(3.0.0): unprotected-use signal, nudge and cover choices, parent signal guide (iOS parent 1.7.0)
2026-12-13 20:37 | ea60717 | refactor(android/family): group sync, limits, dns, location, security and watch bridge under app/family-and-protection
2026-12-19 07:22 | 0327ae4 | feat(parent-widgets): location and week widgets, per-widget child choice
2026-12-19 07:23 | 17701e1 | feat(shortcuts-digest): launcher shortcuts per role, quiet-hours morning summary, evening digest
2026-12-19 07:27 | a696561 | feat(wire): answer notes and check-ins, Android core (work in progress)
2026-12-19 07:31 | 7e18742 | feat(android): check-in widget, answer notes UI, request templates, quiet-hours check-ins
2026-12-19 07:38 | 05dfe53 | feat: 3.7.6 / iOS parent 1.7.2: check-ins and answer notes on both platforms, watch tile and complication, docs
2026-12-19 22:29 | 3b52b5a | fix(widgets,ui): 5s SOS widget cooldown and light text contrast in SignalGuideDialog
2026-12-20 18:18 | 54c5a96 | checkpoint: SafeFrame 4.0 SOS 2.0 integration
2026-12-20 21:28 | 0b02bd5 | feat(android,ios): SafeFrame 4.0.5 - child crash fixes, big scroll shields, SOS cleanup
```

## ANDROID - SZULO: SOS RIASZTAS & TERKEP (13)

```text
2026-11-24 21:04 | 1c99245 | feat(android): SOS, places, school time, age presets, weekly summary (2.6.0)
2026-12-18 16:35 | 7d7f01b | feat(sos): 5-second loud multi-stream SOS buzz alert and background parent sync
2026-12-18 17:20 | f34544c | fix(sos): play loud custom SOS alarm across Alarm, Media, and Notification streams
2026-12-18 18:01 | 26a9020 | feat(sos): add instant stop button and interactive map preview to SOS notification
2026-12-18 18:01 | dbed7f9 | feat(widgets): add child SOS, child time-request, and interactive parent alerts widgets
2026-12-18 18:11 | 669902d | refactor(android): move widgets, sos, notifications, quick-tiles, and watch into dedicated folders
2026-12-18 18:43 | c84aa8e | fix(widgets): also hide child SOS and time-request widgets on parent phones
2026-12-18 22:35 | 475c88d | feat(widgets): 2-tap SOS confirm with cooldown, persistent time-request waiting, and full inline parent widget
2026-12-19 15:30 | c7b89d5 | feat(sos): softer deeper sustained SOS chime and rear flashlight blink
2026-12-20 18:18 | 54c5a96 | checkpoint: SafeFrame 4.0 SOS 2.0 integration
2026-12-20 19:36 | c3e3693 | feat(android): integrate parent UX + SOS2 protocol fixes for 4.0.2
2026-12-20 19:39 | 3f1b2d5 | fix(android): tighten SOS map place saving and 4.0.2 capture
2026-12-20 21:28 | 0b02bd5 | feat(android,ios): SafeFrame 4.0.5 - child crash fixes, big scroll shields, SOS cleanup
```

## ANDROID - SZULO: EGYEB (DESIGN, REFAKTOR, KIADAS) (3)

```text
2026-11-20 17:55 | 620a565 | feat(android): "Evening at home" redesign, parent usage-access fix
2026-12-13 20:56 | bc9aca9 | docs: point references at the renamed files and folders
2026-12-18 21:18 | 2acc373 | docs: bring agent docs and READMEs up to Android 3.7.4 / iOS parent 1.7.1
```

## ANDROID - UI / DESIGN, ONFRISSITES, TELEMETRIA & ALAIRAS / BUILD (67)

```text
2026-09-30 15:52 | 9148323 | feat: unified single-file session logging per launch with async queue and export (v0.0.5)
2026-09-30 16:23 | 68b9366 | feat: complete UI redesign inspired by Gorgeous design system (v0.0.6)
2026-09-30 17:06 | d49f647 | feat: minimalist Quiet Dark redesign, remote Proxmox log shipping, versioned APK output (v0.0.7)
2026-10-01 18:28 | ddab15e | fix(ui): update version badge and footer text to v0.0.8 in MainScreen
2026-10-01 18:43 | 1fd5fa9 | chore: bump version to v0.0.9 (10 FPS scroll tracking, anisotropic plates, UI & docs update)
2026-10-01 20:35 | 97cffb2 | feat: log only METRIC lines in the required format with device label
2026-10-01 21:10 | 5497d58 | chore: release v0.0.9v2 with dedicated metric-only logging format
2026-10-01 21:15 | 9da1743 | Remove APK translation and installation instructions
2026-10-01 21:30 | d56785e | feat: SafeFrame branding & logo, 320x320 INT8 inference, 5 FPS motion target, false positive tuning
2026-10-01 21:38 | 5e5db4c | docs: add GEMINI.md & AGENTS.md project context, automate APK copy to Z:\APKs
2026-10-01 21:44 | e6ae21e | feat: release v0.1.0 with dedicated cryptographic release keystore and signing
2026-10-31 14:28 | 2ae5b1e | perf: INT8 320x320 allocation-free inference path, faster startup, smaller APK (v0.3.0)
2026-10-31 15:08 | ee1ef9f | feat(ui): IMPSBL/LAB redesign with draw-phase-only decor (v0.4.0)
2026-10-31 20:14 | 03c90d3 | feat: Figma exports (iOS, Android, design system) and :core sync client
2026-10-31 20:38 | 832d3df | feat(android): Liquid Glass UI from Figma (v0.10.0)
2026-11-01 07:42 | cf25117 | feat(android): exact Figma values and icon set (via Figma MCP)
2026-11-20 17:55 | 620a565 | feat(android): "Evening at home" redesign, parent usage-access fix
2026-11-23 21:23 | a918735 | feat: self-update, detection log and debug labels (app 2.3.1, relay 1.4.1)
2026-11-23 21:25 | 7ab9c7e | feat(android): canary-aware updater, remote tuning, richer detection log (2.5.0)
2026-11-24 15:41 | 0518ea6 | security: rotate the release key (APK Signature Scheme v3) and drop it from the repo
2026-11-25 19:49 | 21b0a00 | feat(ui): protection health, tuning sheet, child guide and degraded banner
2026-11-25 19:49 | c22b4a3 | build: 2.8.0 (versionCode 57), arm-only release APK, incremental Kotlin
2026-11-25 21:35 | 23a955b | build(android): 2.9.0 universal APK, copy-out after signing
2026-11-25 21:36 | acbd5ec | docs: 2.9.0 / relay 1.9.0 change list, universal APK, web publishing
2026-11-28 09:32 | f53c401 | feat(ui): one-shot feedback motion for quick tiles, PIN and copy
2026-11-28 15:12 | 6b54c8a | feat(2.14.0): version bump 65 and change list
2026-12-03 09:29 | 078b870 | feat(2.16.0): redesign the Android app in the website's style
2026-12-03 14:17 | 514c6e1 | feat(2.17.0): manage the child's phone from both parent apps, redesign iOS (1.3.0)
2026-12-04 07:47 | f664f99 | Android 2.18.1: self-update in the background, failed checks no longer count as up to date
2026-12-07 20:26 | d2cbf14 | perf(3.4.0): per-stage frame timing in [PerfMetrics] (#2)
2026-12-13 18:58 | bc85ffe | SafeFrame 3.5.9 (versionCode 87)
2026-12-13 20:37 | 0b1d451 | refactor(android/ai): group SafeFrame Vision model, detector, capture, overlay, rules and metrics under app/ai
2026-12-13 20:37 | 352eb15 | refactor(android/keyboard): group keyboard modules and dictionaries under app/keyboard
2026-12-13 20:37 | f0600c5 | refactor(android/screens): group child, parent, setup, components and theme under app/screens
2026-12-13 20:37 | ea60717 | refactor(android/family): group sync, limits, dns, location, security and watch bridge under app/family-and-protection
2026-12-13 20:37 | 60efe7b | refactor(android/resources): move manifest, assets and feature-named string resources to app/android-resources
2026-12-13 20:37 | e0e9a67 | refactor(android/core): flatten core packages into feature folders and update Gradle sourceSets
2026-12-13 20:37 | 91263ac | refactor(android/wear): flatten wear sources and resources and update Gradle sourceSets
2026-12-13 20:37 | dbe1e63 | refactor(android/tools): rename helper tools and update drawable output path
2026-12-13 20:56 | bc9aca9 | docs: point references at the renamed files and folders
2026-12-15 17:55 | f4199c9 | chore: version 3.6.0 (versionCode 88, Wear 1088), device benchmark tooling
2026-12-18 16:35 | 7d7f01b | feat(sos): 5-second loud multi-stream SOS buzz alert and background parent sync
2026-12-18 16:35 | 42ace6c | chore(release): set version to v3.7.0 (versionCode 93) and update docs
2026-12-18 17:20 | 38a2902 | chore(release): set version to v3.7.1 (versionCode 94) and update docs
2026-12-18 18:01 | 86ef787 | chore(release): set version to v3.7.2 (versionCode 95) and update docs
2026-12-18 18:11 | 669902d | refactor(android): move widgets, sos, notifications, quick-tiles, and watch into dedicated folders
2026-12-18 18:27 | 3499604 | fix(widgets): hide parent widget on child phones and refresh widgets immediately
2026-12-18 18:27 | db29823 | chore(release): set version to v3.7.3 (versionCode 96) and update docs
2026-12-18 20:39 | 4588429 | feat: premium redesign (Android 3.7.4, iOS parent 1.7.1), built-in relay
2026-12-18 20:44 | 6d82769 | docs: new release signing key set from 3.7.4
2026-12-19 07:31 | 7e18742 | feat(android): check-in widget, answer notes UI, request templates, quiet-hours check-ins
2026-12-19 07:44 | 62ddb17 | fix(wear): hand out the Wear release APK signed with the rotated key
2026-12-19 21:48 | 1e0bc2d | fix(build): default SAFEFRAME_API_BASE_URL to production relay when unset
2026-12-19 22:05 | 64b93db | feat(v3.7.7): 3332-phrase safety lexicon catalog, child-facing grooming nudge, bump versionCode 100
2026-12-20 06:45 | f2cd285 | chore(release): 3.7.8 / versionCode 101 for the commits after the published 3.7.7
2026-12-20 09:17 | 4458960 | chore(build): Kotlin 2.0.21 (K2) + org.jetbrains.kotlin.plugin.compose
2026-12-20 09:19 | b7b3ce7 | chore(build): routine dependency updates (compileSdk 34 compatible set)
2026-12-20 09:23 | 33350a8 | chore(build): AGP 8.3.2 -> 8.7.3, Gradle 8.7 -> 8.9
2026-12-20 09:30 | 6271622 | chore(release): 3.7.9 / versionCode 102 (Wear 1102) — toolchain & dependency release
2026-12-20 10:31 | 3c97909 | feat(android): persistent background services, boot auto-start, and remove keyboard IME switching (3.7.10)
2026-12-20 10:54 | 07139da | feat(android): keyboard finalization step, QR preview fix, and parent avatar child menu (3.7.11)
2026-12-20 11:31 | 35d00af | feat(android,ios): corner-only child switcher and remove Agreement everywhere (3.7.11)
2026-12-20 11:56 | bfc0a31 | fix(android): prevent mid-word text wrapping on buttons and quick tiles (3.7.11)
2026-12-20 14:28 | 6dc547f | feat(android,ios): remove home helpline card, parent diagnostics/proof sections, and blocked categories (3.7.11)
2026-12-20 18:11 | 9f218e5 | release: SafeFrame 3.7.13 precise plates and resume fixes
2026-12-20 18:28 | 8d0900d | fix: finalize SafeFrame 4.0 integration
2026-12-20 21:28 | 0b02bd5 | feat(android,ios): SafeFrame 4.0.5 - child crash fixes, big scroll shields, SOS cleanup
```

## WEAR OS (OKOSORA) (14)

```text
2026-11-01 13:54 | 78b5de5 | feat(android): Wear OS app, optional FCM push, 1.1.0
2026-11-01 16:07 | 2128d9e | feat: new setup flow, two app icons, haptics, uninstall protection (Android 1.2.0, iOS 1.1.0)
2026-11-24 15:41 | 0518ea6 | security: rotate the release key (APK Signature Scheme v3) and drop it from the repo
2026-11-25 21:35 | 23a955b | build(android): 2.9.0 universal APK, copy-out after signing
2026-12-08 11:09 | c7c5e42 | chore(3.1.1): bump to 3.1.1 (82 / Wear 1082), changelog, CONTRIBUTING, docs
2026-12-13 20:37 | e0e9a67 | refactor(android/core): flatten core packages into feature folders and update Gradle sourceSets
2026-12-13 20:37 | 91263ac | refactor(android/wear): flatten wear sources and resources and update Gradle sourceSets
2026-12-13 20:56 | bc9aca9 | docs: point references at the renamed files and folders
2026-12-15 17:55 | f4199c9 | chore: version 3.6.0 (versionCode 88, Wear 1088), device benchmark tooling
2026-12-18 16:32 | 47ab28f | feat(core): add distinct protection-pause request protocol (pause_request / pause_answer)
2026-12-18 16:32 | 22d5181 | feat(android): make Szunet request turn protection off and warn parent
2026-12-18 18:11 | 669902d | refactor(android): move widgets, sos, notifications, quick-tiles, and watch into dedicated folders
2026-12-19 07:38 | 05dfe53 | feat: 3.7.6 / iOS parent 1.7.2: check-ins and answer notes on both platforms, watch tile and complication, docs
2026-12-19 07:44 | 62ddb17 | fix(wear): hand out the Wear release APK signed with the rotated key
```

## IOS SZULOI APP (SafeFrame-iOS-Parent) (32)

```text
2026-11-01 16:07 | 2128d9e | feat: new setup flow, two app icons, haptics, uninstall protection (Android 1.2.0, iOS 1.1.0)
2026-11-27 13:33 | c98f00c | feat(ios-parent): SafeFrame Szülő, a separate iPhone parent app for the Android child
2026-11-27 14:38 | db627bc | build: Z:\APKs copy no longer breaks Android builds off Windows
2026-11-27 14:43 | b18cd5a | feat(ios-parent): 1.1.0, the Android app's look on the iPhone
2026-11-27 16:00 | f55aad8 | ci(ios-parent): unsigned IPA on a GitHub macOS runner
2026-12-02 18:41 | 5ac9e7f | feat(2.15.0): Gboard-style keyboard and one family PIN verified by the relay (relay 1.11.0, iOS 1.2.0)
2026-12-03 14:17 | 514c6e1 | feat(2.17.0): manage the child's phone from both parent apps, redesign iOS (1.3.0)
2026-12-03 16:27 | 88cb124 | feat(ios-parent 1.4.0): rebuild the UI with native navigation, add simulator screenshots
2026-12-03 18:12 | 13e0c18 | fix(ios-parent 1.4.0 build 4): layout defects found in the first screenshot run, hide the tabs behind the lock
2026-12-04 06:37 | e7db53d | feat(ios-parent 1.5.0): several children, one family each, and Google restore
2026-12-04 06:38 | 592df18 | fix(ios-parent 1.5.0): account error text is callable outside the main actor
2026-12-04 06:38 | 1965b81 | docs: several children and Google restore (2.18.0, iOS parent 1.5.0, relay 1.14.0)
2026-12-04 13:21 | cc8bbfb | feat(parent): Mai összefoglaló (day summary) card and page, animated sub-pages, offline row
2026-12-04 13:23 | 95a4f01 | feat(ios-parent 1.6.0): Mai összefoglaló, offline row, motion gated by Reduce Motion
2026-12-04 13:24 | 3fece69 | docs: 2.19.0 / iOS parent 1.6.0 (day summary, state-change motion, offline rows)
2026-12-04 14:56 | dcf3b2d | fix(ios-parent 1.6.1): day summary figures aligned, SOS chip, status rows, protection state on the summary page (#21)
2026-12-04 14:47 | 97174b6 | feat(3.0.0): unprotected-use signal, nudge and cover choices, parent signal guide (iOS parent 1.7.0)
2026-12-13 20:37 | 433b54f | docs(changelogs): group backend and ios-parent changelogs by component
2026-12-13 20:37 | 9e641cd | refactor(ios-parent): rename App screens and services and flatten SafeFrameParentKit layout
2026-12-13 20:56 | e99cf22 | fix: repair three breakages from the folder reorganisation
2026-12-13 20:56 | bc9aca9 | docs: point references at the renamed files and folders
2026-12-18 16:32 | 901fd63 | feat(ios-parent): support protection-pause (Szunet) requests and warn parent
2026-12-18 20:39 | 4588429 | feat: premium redesign (Android 3.7.4, iOS parent 1.7.1), built-in relay
2026-12-18 21:18 | 2acc373 | docs: bring agent docs and READMEs up to Android 3.7.4 / iOS parent 1.7.1
2026-12-19 07:31 | 36058f4 | feat(ios-parent): widgets, Live Activities and App Intents (1.7.2)
2026-12-19 07:38 | 05dfe53 | feat: 3.7.6 / iOS parent 1.7.2: check-ins and answer notes on both platforms, watch tile and complication, docs
2026-12-19 21:50 | 8e044fd | fix(pairing): 3.7.7 / iOS parent 1.7.3: QR pairing that scans
2026-12-20 11:31 | 35d00af | feat(android,ios): corner-only child switcher and remove Agreement everywhere (3.7.11)
2026-12-20 14:28 | 6dc547f | feat(android,ios): remove home helpline card, parent diagnostics/proof sections, and blocked categories (3.7.11)
2026-12-20 19:34 | b5a9ef4 | feat(ios): integrate SOS 2.0 baseline with the simplified 4.0 UX (4.0.2/20)
2026-12-20 19:55 | 0b5c0fd | docs(ios): record 4.0.2 device build and iPhone verification
2026-12-20 21:28 | 0b02bd5 | feat(android,ios): SafeFrame 4.0.5 - child crash fixes, big scroll shields, SOS cleanup
```

## IOS & WATCHOS - KORABBI GYEREK+SZULO APP (SafeFrame-iOS, eltavolitva) (18)

```text
2026-10-31 20:48 | 034ecb4 | wip(ios): SafeFrameKit Swift package (models, classifier, LimitPolicy, wire crypto, sync)
2026-11-01 07:42 | 7f93fba | fix(ios): Sendable JSON wrapper for relay responses (Swift 6)
2026-11-01 08:09 | ddcc3c4 | feat(ios): SafeFrame iOS + watchOS app from the Figma frames (XcodeGen)
2026-11-01 08:40 | 05eff5f | fix(ios): Swift 6 concurrency errors in SafeFrameSync tests
2026-11-01 08:43 | 3af4a7b | fix(ios): SeverityLevel in Shared/Model (watch target), link packages into app tests
2026-11-01 08:54 | 754ea54 | ci(ios): ad-hoc sign simulator builds so App Group + Keychain work in tests
2026-11-01 09:06 | 3dede99 | feat(ios): separate child and parent apps, push-free alerts, sideload IPAs
2026-11-01 10:15 | 3b883e8 | fix(ios): working pairing, pairing gate, child location for the parent
2026-11-01 13:19 | cf10d2b | feat: SafeFrame 1.0.0 – Android parity with iOS, mandatory pairing, faster sync
2026-11-01 16:07 | 2128d9e | feat: new setup flow, two app icons, haptics, uninstall protection (Android 1.2.0, iOS 1.1.0)
2026-11-01 16:10 | bab29b7 | fix(ios): pairing haptics in a modifier (type-checker time limit)
2026-11-01 16:40 | e5b5157 | feat: optional Google sign-in to restore a family on a new parent phone
2026-11-01 16:44 | 7e9413a | fix(ios): PBKDF2 loop on byte arrays (ambiguous withUnsafeBytes)
2026-11-01 18:56 | b267ed0 | fix(ios): a reinstalled app no longer skips pairing (1.2.1)
2026-11-01 19:37 | 92df361 | fix: one parent PIN for the family, iOS location to the parent, a working iOS keyboard
2026-11-01 20:15 | ff323ba | fix: keyboard detects in every app, shared storage on sideloaded iPhones, check screens
2026-11-01 20:34 | 42cf39c | feat(ios): one app for child and parent; the child's phone goes straight to the QR code
2026-11-20 17:10 | 4dcf4a0 | chore: remove the iOS app
```

## BACKEND / RELAY SZERVER & WEBOLDAL (SafeFrame-Backend) (55)

```text
2026-10-31 19:58 | 1d9a99d | feat(backend): E2E-encrypted blind relay v1.0.0
2026-11-01 07:42 | 7f93fba | fix(ios): Sendable JSON wrapper for relay responses (Swift 6)
2026-11-01 09:11 | d17479e | chore(backend): one-command relay setup behind a Cloudflare Tunnel
2026-11-01 09:26 | 0bbd6f1 | fix(backend): secrets readable by the non-root api and cloudflared containers
2026-11-01 09:32 | 65cbc91 | fix(backend): keep /metrics off the public tunnel
2026-11-01 09:45 | 402ea57 | chore(android): 0.12.0 (37), release build against the production relay
2026-11-01 10:15 | 3b883e8 | fix(ios): working pairing, pairing gate, child location for the parent
2026-11-01 16:40 | e5b5157 | feat: optional Google sign-in to restore a family on a new parent phone
2026-11-23 21:23 | a918735 | feat: self-update, detection log and debug labels (app 2.3.1, relay 1.4.1)
2026-11-23 21:20 | fed5ec9 | feat(relay): canary rollout and remote detector config (relay 1.5.0)
2026-11-23 21:22 | cf0470a | feat(relay): detection log learns phone type, skin, tiles, skip reason, perf
2026-11-23 21:36 | 623f96b | feat(relay): deploy-relay.sh with backup and automatic rollback
2026-11-24 15:30 | 311437f | feat(relay): 1.6.0 accepts the 2.6.0 remote config and the "wait" reason
2026-11-24 21:04 | cd155b3 | feat(relay): mistake reports from the plates and the 2.6.0 tuning fields (relay 1.6.0)
2026-11-25 15:13 | 558a884 | feat(relay): 1.7.0 readiness, caching and hardening
2026-11-25 15:13 | 9660e7e | docs: 2.7.0 / relay 1.7.0 change list, README, GEMINI §13, runbook
2026-11-25 19:49 | 8202526 | feat(relay): 1.8.0 rollout percentage, deep health, detection rotation, JSON summary
2026-11-25 19:52 | e279dd3 | docs(runbook): percentage rollout, verify-deploy, retention, relay 1.8.0 order
2026-11-25 21:36 | 81a1da9 | feat(relay): download page and publishing a release from the web (1.9.0)
2026-11-25 21:36 | acbd5ec | docs: 2.9.0 / relay 1.9.0 change list, universal APK, web publishing
2026-11-26 19:59 | d02d648 | feat(2.10.0): provable protection — Proof Room, Decision Ledger, Integrity screen
2026-11-26 20:08 | 434abf8 | refactor(relay): status document reuses DownloadTotals, comment tidy
2026-11-29 11:42 | 1a6abca | chore(model): rename detector to SafeFrame Vision and add license notice
2026-12-02 18:41 | 5ac9e7f | feat(2.15.0): Gboard-style keyboard and one family PIN verified by the relay (relay 1.11.0, iOS 1.2.0)
2026-12-02 20:54 | 151f8be | feat(web): redesign the landing page (relay 1.11.1)
2026-12-03 17:26 | 6f22361 | fix(relay 1.11.2): accept every skip reason the app sends
2026-12-03 17:26 | d0ce763 | feat(relay 1.12.0): password-protected telemetry page
2026-12-03 17:40 | d436ec4 | feat(relay 1.12.0): telemetria.csg.technology as the public hostname
2026-12-04 05:28 | f8872c5 | fix(relay 1.13.0): website fixes — admin login, upload guard, no-release state, nothing loops, icons, one look
2026-12-04 05:28 | 7f39062 | feat(web): honest iPhone parent app card on the download page
2026-12-04 06:08 | db2dc8e | feat(relay 1.14.0): one family per child, a parent device in several families
2026-12-04 06:17 | 9a130aa | feat(relay 1.14.0): drop one family's backup when a parent removes that child
2026-12-04 06:38 | 1965b81 | docs: several children and Google restore (2.18.0, iOS parent 1.5.0, relay 1.14.0)
2026-12-04 09:00 | ed24741 | Android 2.18.3 + relay 1.14.1: the plate stays put on a still screen
2026-12-04 13:19 | dfe4018 | feat(relay 1.14.2): website FAQ, shorter phone hero, "Próbáld ki" demo button
2026-12-04 13:29 | 4247bbd | Relay 1.15.0: /demo, an interactive SafeFrame emulator in the browser
2026-12-04 15:30 | d224494 | feat(3.1.0): fairer skin filter and "2 of the last 3" confirmation (relay 1.16.0)
2026-12-05 08:42 | 617d549 | feat(relay 1.17.1): promo film at the top of the landing page
2026-12-05 11:24 | 01f6257 | feat(relay 1.17.2): the landing page film in 1080p
2026-12-08 09:43 | e239f2f | feat(relay 1.18.0): serve the optional "scheduler" config field (0 or 1)
2026-12-08 11:04 | 497fb68 | Revert "Merge pull request #30 from xdrandomcool1/feat/3.5.0-scheduler"
2026-12-11 06:03 | 83311f4 | docs(readme): branches and versions section matches the real state (main 3.1.1, develop 3.5.0, 3.2.1 line, open PRs, live relay 1.18.0)
2026-12-13 20:37 | 433b54f | docs(changelogs): group backend and ios-parent changelogs by component
2026-12-13 20:37 | 61a4365 | refactor(backend/api): group HTTP routes, crypto, Google auth and health status under src/api
2026-12-13 20:37 | 435702d | refactor(backend/database): group stores, schema and migrations under src/database
2026-12-13 20:37 | 1db3ac1 | refactor(backend/releases): group releases, publishing, APK reader, downloads and remote config under src/releases
2026-12-13 20:37 | d26f3e6 | refactor(backend/telemetry): group telemetry, dashboard and notifications modules
2026-12-13 20:37 | 0cf14d2 | refactor(backend): update server entrypoints, scripts, Docker and Drizzle config
2026-12-13 20:37 | 518a271 | test(backend): rename test suites and update module imports
2026-12-13 20:37 | aa15b36 | docs(readme): add 3.5.9 version overview and module reference maps
2026-12-13 20:56 | bc9aca9 | docs: point references at the renamed files and folders
2026-12-15 17:55 | 701ff87 | ci: check the Rust engine, run native and fallback tests, backend tests
2026-12-16 14:14 | 260d6c5 | feat: 3.6.2 plates follow scrolls and videos, unaccented swear warning
2026-12-18 20:39 | 4588429 | feat: premium redesign (Android 3.7.4, iOS parent 1.7.1), built-in relay
2026-12-18 22:16 | a1113ff | fix(relay-deploy): default to node pve, stop early on the wrong node
```

## ESZKOZOK, KIERTEKELES, CI & DOKUMENTACIO (114)

```text
2026-09-29 14:59 | 0e4c2c8 | Initial commit
2026-09-29 15:20 | a7f6c4f | Create workspace.xml
2026-09-29 15:23 | 5a313de | Update README.md
2026-09-29 15:24 | 6497a8c | Update README.md
2026-09-29 15:27 | cc2182a | Megirtam a readme-t
2026-09-29 15:27 | 7eab666 | deleted files
2026-10-01 22:16 | 4d592e7 | feat: dual-tier dynamic scan (320x704 fast / 480x1056 deep), body-level torso clustering, tuned 0.18-0.22 thresholds (v0.1.2)
2026-10-02 17:04 | f7dbd90 | fix: restore exact v0.1.7 2-thread core to eliminate lag and box dropping, remove rules tab (v0.1.8)
2026-10-23 08:16 | b99d144 | asd
2026-10-31 18:44 | 1a4bf5d | chore: ignore _backup/ (full pre-rebuild backup, tag pre-rebuild-backup)
2026-10-31 18:47 | 1dfd1bf | chore: remove what the new product no longer needs (listed in docs/CLEANUP.md)
2026-10-31 19:35 | ab3b0e8 | docs(design): note iOS and Android widget designs in FIGMA.md
2026-10-31 19:37 | b6d29e8 | docs(design): list Android screens still to be drawn in Figma (MCP limit reached)
2026-10-31 20:01 | 51f6f53 | feat(android): :core module with wire crypto; classifier, models and LimitPolicy moved in
2026-11-01 08:09 | ddcc3c4 | feat(ios): SafeFrame iOS + watchOS app from the Figma frames (XcodeGen)
2026-11-01 08:54 | ac60a21 | ci(ios): ad-hoc sign the simulator test build (entitlements for App Group + Keychain)
2026-11-01 09:06 | 3dede99 | feat(ios): separate child and parent apps, push-free alerts, sideload IPAs
2026-11-01 09:11 | d17479e | chore(backend): one-command relay setup behind a Cloudflare Tunnel
2026-11-01 09:40 | ff407eb | chore: ignore downloaded CI builds in dist/
2026-11-01 13:54 | 78b5de5 | feat(android): Wear OS app, optional FCM push, 1.1.0
2026-11-01 16:40 | e5b5157 | feat: optional Google sign-in to restore a family on a new parent phone
2026-11-01 18:20 | a2eca8d | asd
2026-11-01 20:15 | ff323ba | fix: keyboard detects in every app, shared storage on sideloaded iPhones, check screens
2026-11-01 20:34 | 42cf39c | feat(ios): one app for child and parent; the child's phone goes straight to the QR code
2026-11-20 17:10 | 4dcf4a0 | chore: remove the iOS app
2026-11-23 21:34 | 3e70d6f | feat(tools): detection-log replay and harmless-screen eval
2026-11-23 21:38 | 1552a3a | docs: night report for 2.5.0
2026-11-24 05:35 | cdb181e | chore: drop committed __pycache__ from tools/eval
2026-11-24 14:10 | 02b64b4 | docs: README for 2.5.0 on main (remote config, canary, detection log, branches)
2026-11-24 15:41 | 69a7125 | ci: harmless-screen gate and PR checks into main
2026-11-24 21:14 | 58f05ae | docs: 2.6.0 engine and family features, report with the 50 ideas; build copies to Z: only on Windows
2026-11-25 04:51 | 1fb9d31 | docs: README branches section for 2.6.0 on main
2026-11-25 19:50 | e17efd6 | docs: 2.8.0 change list, GEMINI §14, README
2026-11-26 21:06 | be9236d | feat(2.10.1): port the family features onto the 2.10.0 engine
2026-11-26 21:07 | e13f9cf | chore: drop _tmp_scripts (agent scratch, not part of 2.10.1)
2026-11-27 13:33 | c98f00c | feat(ios-parent): SafeFrame Szülő, a separate iPhone parent app for the Android child
2026-11-27 14:30 | 960b91b | ci: android-screens workflow (parent screens in demo state, design reference)
2026-11-27 14:30 | 3249049 | ci: android-screens on mac_mini_m2
2026-11-27 14:43 | b18cd5a | feat(ios-parent): 1.1.0, the Android app's look on the iPhone
2026-11-27 16:00 | f55aad8 | ci(ios-parent): unsigned IPA on a GitHub macOS runner
2026-11-27 15:39 | d529d3d | ci(android-screens): create an arm64 AVD when none exists, bounded boot wait
2026-11-27 16:10 | e1f1494 | ci(android-screens): call sdkmanager/avdmanager from the SDK directory
2026-11-27 16:29 | 0f48631 | ci: drop android-screens (Codemagic macOS cannot run the Android emulator)
2026-11-27 21:12 | ef91289 | feat(2.11.0): one detector model on every phone (FP32)
2026-11-27 21:56 | fc45528 | docs: README to 2.13.1, GEMINI target-OS wording, AGENTS numbering, ignore scratch
2026-11-28 15:13 | 60baea4 | docs: move the Oct 31 production prompt and night prompt into docs/archive
2026-11-28 15:25 | 65b7532 | docs: sync GEMINI/README/AGENTS to 2.14.0 and drop dead-class references
2026-11-29 11:42 | 1a6abca | chore(model): rename detector to SafeFrame Vision and add license notice
2026-11-29 12:43 | 809280f | docs: GEMINI section 21 for 2.14.1 and version counter example
2026-11-29 21:08 | 4d76b4d | Update README.md
2026-11-30 21:48 | 55595cd | Update README.md
2026-12-03 16:27 | 88cb124 | feat(ios-parent 1.4.0): rebuild the UI with native navigation, add simulator screenshots
2026-12-04 06:37 | e7db53d | feat(ios-parent 1.5.0): several children, one family each, and Google restore
2026-12-04 08:17 | ec548f7 | RUNBOOK: Google Android OAuth client needs the current signer's SHA-1, not the first key's
2026-12-04 13:21 | cc8bbfb | feat(parent): Mai összefoglaló (day summary) card and page, animated sub-pages, offline row
2026-12-04 15:30 | d224494 | feat(3.1.0): fairer skin filter and "2 of the last 3" confirmation (relay 1.16.0)
2026-12-05 11:00 | 2a0e137 | docs: README frissítése (app 3.1.0, relé 1.17.1) [skip ci]
2026-12-06 18:37 | 15a2d3b | feat(3.2.0): mask only boxes over 70 % skin-coloured, never under a 0.60 score
2026-12-06 19:56 | 946ef24 | feat(3.2.0): covered body-part classes are no longer masked (owner's decision)
2026-12-07 13:52 | 152c31f | tools(eval): benign_eval --capture-scale and --tile-geometry
2026-12-07 14:10 | 858addc | perf(model): pin the input's free dimensions in the ONNX session
2026-12-07 14:10 | 717cc06 | perf(detection): keep a still tile's candidates when only the other tile moved
2026-12-07 14:12 | e517590 | tools(eval): geometry_eval.py - plate placement, turned screen, tall-tile stretch
2026-12-07 20:24 | 6f8b892 | feat(eval): accuracy diff tool, old vs new rules or model per class (#7)
2026-12-07 20:27 | 2b98649 | docs(3.4.0): trailing frame section in CHANGES_3.4.0.md (#3)
2026-12-07 20:46 | 73d2356 | perf(3.4.0): ONNX Runtime 1.23.2, model memory-mapped (#4)
2026-12-07 20:49 | c73d2c8 | docs(int8): static QDQ INT8 evaluation and decision note, FP32 stays (#8)
2026-12-07 21:25 | 9dfdbbd | fix(3.4.0): keep Monk Skin Tone 1-2 and 9-10 under sensor noise (#9)
2026-12-07 21:30 | 15460f8 | chore(3.4.0): version 3.4.0 (80), changelog header, AGENTS.md summary
2026-12-08 06:39 | 2cdc0bb | chore: ignore AgentsRoom handoff files and .mcp.json
2026-12-08 09:43 | d1b486b | feat(3.5.0): wire the grid scheduler into the detector, remote switch, default OFF
2026-12-08 09:52 | b2d8e3b | chore(3.5.0): version 3.5.0 (81), changelog, AGENTS/GEMINI/README
2026-12-08 11:04 | 497fb68 | Revert "Merge pull request #30 from xdrandomcool1/feat/3.5.0-scheduler"
2026-12-08 11:04 | 93999ee | Revert "Merge pull request #28 from xdrandomcool1/release/3.4.0"
2026-12-08 11:05 | 22d60b4 | Revert "Merge pull request #27: 3.3.0 gyorsabb, pontosabb felismerés, a modell nem áll le csendben (benne a #26: 3.2.0)"
2026-12-13 18:58 | bc85ffe | SafeFrame 3.5.9 (versionCode 87)
2026-12-13 19:18 | b35e990 | release(3.5.9): merge develop into main, undoing the 3.1.1 reverts
2026-12-13 20:08 | 7bcf61c | docs(readme): rewrite for a public audience and competition judges
2026-12-13 20:37 | 51a9e42 | docs(changelogs): group android changelogs under docs/changelogs/android
2026-12-13 20:37 | 40b5aa5 | docs(archive): organize historical notes and legacy prompts
2026-12-13 20:37 | 0ce880f | docs: rename operational guides and move concept page to docs/design
2026-12-13 20:37 | 5c93615 | refactor(tools): use descriptive names for evaluation and screenshot scripts
2026-12-13 20:37 | d265839 | ci: update workflow and codemagic script paths
2026-12-13 20:37 | 1ae67a9 | build(android): configure feature-based Gradle sourceSets for app
2026-12-13 20:53 | 8d3a8dd | Vizualizácio hozzaadasa
2026-12-13 20:56 | e99cf22 | fix: repair three breakages from the folder reorganisation
2026-12-13 20:56 | c0d9096 | docs(readme): describe the feature-grouped folder layout
2026-12-13 20:56 | bc9aca9 | docs: point references at the renamed files and folders
2026-12-15 17:55 | 701ff87 | ci: check the Rust engine, run native and fallback tests, backend tests
2026-12-15 18:06 | 651ddec | docs: 3.6.0 changelog with the CI measurements
2026-12-16 13:17 | 8066459 | docs: update README and agent rules to match 3.6.1 code
2026-12-16 14:25 | b2c10e9 | docs: note that swearing alone does not signal
2026-12-16 14:36 | f9c1423 | docs: record the green CI run for 3.6.2
2026-12-17 09:16 | 3a201c1 | ci: run 3.6.3 on an Android emulator with an overlay plate device test
2026-12-17 11:16 | fcd1b10 | docs: README links the v3.6.4 GitHub release
2026-12-18 18:11 | 61506a6 | docs: update README, PROJECT_MAP, and Android folder maps for 3.7.2 and new layout
2026-12-18 20:39 | 4588429 | feat: premium redesign (Android 3.7.4, iOS parent 1.7.1), built-in relay
2026-12-18 22:43 | ffd4b39 | docs: shorten README and update requirements to 8 GB RAM / 4-core CPU
2026-12-19 07:31 | 36058f4 | feat(ios-parent): widgets, Live Activities and App Intents (1.7.2)
2026-12-19 16:03 | cda73db | docs: add feature update log as dokumentacio.md
2026-12-19 22:45 | e71ea38 | docs: update dokumentacio.md with all latest v3.7.7 commits
2026-12-20 06:55 | 68d7a2f | fix(text-safety): restore the Rust lexicon parts lost in 64b93db
2026-12-20 09:44 | 7c00e0b | chore(gitignore): never track the private safeframe skill pack (live secrets)
2026-12-20 09:45 | 3afb5fc | chore(gitignore): ignore agent scratch dirs and root simulator screenshots
2026-12-20 11:57 | e8ca998 | docs: update dokumentacio.md, README, and v3.7.11 changelog from latest commits
2026-12-20 14:32 | ae74ba3 | docs: update dokumentacio.md after 6dc547f and v3.7.11 APK build
2026-12-20 16:28 | 406d6c2 | test(android): fix PackBench result formatting
2026-12-20 16:30 | 7a87503 | docs(android): record 3.7.12 VM verification
2026-12-20 19:43 | c753198 | docs: finalize 4.0.2 release notes and safety defaults
2026-12-20 19:44 | b9fcfc9 | chore(gitignore): ignore Kotlin session caches
2026-12-20 19:53 | fd297f3 | docs(android): record 4.0.2 APK and emulator verification
2026-12-20 19:55 | 0b5c0fd | docs(ios): record 4.0.2 device build and iPhone verification
2026-12-20 19:57 | a9db9e4 | docs: add Hungarian SafeFrame 4.0.2 release notes
2026-12-20 20:24 | e8e12ba | docs: expand SafeFrame 4.0.2 release and README
```

# SafeFrame — Agents & Model Context

See [GEMINI.md](file:///c:/Users/3arne/Desktop/OTIO/SafeFrame/GEMINI.md) for full architecture details.

## Quick Summary for AI Assistants:
1. **App Name:** `SafeFrame` (configured in `app/src/main/res/values/strings.xml`).
2. **APK Output Rule:** Whenever compiling the debug or release APK, ALWAYS ensure the resulting APK is copied to **`Z:\APKs`** in addition to the project root and `app/build/outputs/apk/debug/`.
3. **AI Performance & Thermals:**
   - Always load INT8 model `models/nudenet_320n_int8.onnx` first.
   - Use fixed `320x320` letterboxing (never dynamic 288x640) to keep inference ~35-50ms and battery temp cool (~32-35°C, eliminating 42°C overheating).
   - Target frame rate on screen motion: **5 FPS** (`200ms` interval) for minimum consumption.
4. **Sensitivity Tuning:** High thresholds for benign parts (belly: 0.58, male chest: 0.52, covered: 0.48) to avoid false positives on crop tops and normal clothing.
5. **Logging:** Only log `[METRIC] [PerfMetrics]` lines, suppress all other logs.
6. **Versioning Authority:** The AI assistant decides and increments the version numbers (`SemVer` `MAJOR.MINOR.PATCH` and incrementing `versionCode` integer) for the project.
7. **Release Keystore:** All APKs are signed with `keystore/safeframe-release.jks` (alias `safeframe`, pass `safeframe2026`) with v1, v2, v3, v4 schemes.
8. **Parent alerts (v0.2.0+):** Hungarian keyboard (`keyboard/`), text engine (`textguard/`), alert queue/upload (`parent/`), accessibility fallback (`accessibility/`). The lexicon lives ONLY in `shared/lexicon/flagwords_hu.json`; every lexicon change needs positive + negative cases in `shared/lexicon/testcases_hu.json` (run `FlagEngineTest`).
9. **Parent server:** `server/` (FastAPI + SQLite + PWA, `pytest -q`). Device API is platform-neutral (`platform: android|ios`) so the future iOS keyboard extension reuses it. Never send screenshots for visual nudity alerts; never analyze password fields.

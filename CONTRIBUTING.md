# Contributing to SafeFrame

## Branching model

- **`develop`** — target branch for all new feature work and experiments. Open feature PRs
  against `develop`.
- **`main`** — receives **only owner-approved releases** (currently Android `3.7.13`, versionCode 106,
  iOS parent `1.7.3` build 18, relay `1.19.0`). Do not push directly to `main`; open a PR for owner review.

## Architecture & rules

Read [AGENTS.md](AGENTS.md) and [GEMINI.md](GEMINI.md) before changing code. Key invariants:

- Zero per-frame allocation on the capture/inference hot path.
- Single ONNX model (`safeframe_vision_320.onnx`, FP32, SHA-256 pinned, AGPL-3.0 notices intact).
- Do not change detection thresholds or masking rules without owner approval and synthetic
  evaluation (`tools/eval/` — colour swatches and harmless screens only, never explicit images).
- Never commit secrets, keystores, or local scratch/APK files. Release signing uses the key set
  introduced in 3.7.4 (AGENTS.md rule 7, docs/OPERATIONS_AND_DEPLOY_GUIDE.md "Signing keys").
- UI changes go through the shared design layer (`app/screens/theme`, `app/screens/components`,
  `SafeFrame-iOS-Parent/App/Design`) and keep the motion rule: nothing loops (docs/DESIGN_SYSTEM.md).

## Running tests

```bash
# Android (:core and :app unit tests)
cd SafeFrame-Android && ./gradlew testDebugUnitTest :core:test
# on the Mac: sh ./gradlew -Dorg.gradle.java.home="$JAVA_HOME" testDebugUnitTest :core:test

# Relay (TypeScript / Fastify)
cd SafeFrame-Backend && npm test

# iOS Parent (macOS only)
cd SafeFrame-iOS-Parent/SafeFrameParentKit && swift test

# Benign false-positive gate
python tools/eval/false_positive_eval.py -n 150 --max-false-rate 0.13
```

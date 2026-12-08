# Contributing to SafeFrame

## Branching model

- **`develop`** — target branch for all new feature work, experiments, and post-3.1.x changes
  (3.2.0–3.5.0+ and relay 1.18.0+ live here). Open feature PRs against `develop`.
- **`main`** — receives **only owner-approved releases** (currently restored to the `3.1.1` line,
  relay `1.17.2`). Do not push directly to `main`; open a PR for owner review.

## Architecture & rules

Read [AGENTS.md](AGENTS.md) and [GEMINI.md](GEMINI.md) before changing code. Key invariants:

- Zero per-frame allocation on the capture/inference hot path.
- Single ONNX model (`safeframe_vision_320.onnx`, FP32, SHA-256 pinned, AGPL-3.0 notices intact).
- Do not change detection thresholds or masking rules without owner approval and synthetic
  evaluation (`tools/eval/` — colour swatches and harmless screens only, never explicit images).
- Never commit secrets, keystores, or local scratch/APK files.

## Running tests

```bash
# Android (:core and :app unit tests)
cd SafeFrame-Android && ./gradlew testDebugUnitTest :core:test

# Relay (TypeScript / Fastify)
cd SafeFrame-Backend && npm test

# iOS Parent (macOS only)
cd SafeFrame-iOS-Parent/SafeFrameParentKit && swift test

# Benign false-positive gate
python tools/eval/benign_eval.py -n 150 --max-false-rate 0.13
```

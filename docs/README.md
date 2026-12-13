# Documentation (`docs/`)

All guides, specifications, design assets, and release history for SafeFrame.

## Core Guides

| File | What it covers |
| :--- | :--- |
| `ARCHITECTURE.md` | High-level system architecture across Android, iOS, and Backend |
| `DESIGN_SYSTEM.md` | Forest UI visual design tokens, typography, surfaces, and motion rules |
| `PAIRING_PROTOCOL.md` | Encrypted family pairing, PIN proof, sync envelopes, and remote settings protocol |
| `PRIVACY.md` | On-device processing guarantees and zero-pixel telemetry rules |
| `OPERATIONS_AND_DEPLOY_GUIDE.md` | Operations guide: signing keys, publishing updates, canary releases, detection logs |
| `PERFORMANCE_BENCHMARK_GUIDE.md` | How to measure per-stage AI latency and thermal baselines |
| `WHY_FP32_MODEL_NOT_INT8.md` | Why SafeFrame ships one FP32 model (`SafeFrame Vision`) and criteria for INT8 |
| `STORE_LISTING.md` | Store descriptions and app listing copy |

## Subfolders

- `changelogs/` — Version history grouped by component (`android/`, `backend/`, `ios-parent/`)
- `test-vectors/` — Shared JSON fixtures used by Android, iOS, and Backend contract tests. **Do not move** — automated tests load these paths directly.
- `design/` — Figma exports, app icons, and `safeframe-concept.html`.
- `screenshots/` — Side-by-side UI comparison screenshots.
- `archive/` — Historical notes, old prompts, legacy architecture drafts, and old model-training scripts.

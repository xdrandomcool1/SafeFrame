# Cleanup log (rebuild v2, 2026-10-31)

Everything listed here is still in the verified full backup
`_backup/SafeFrame-backup-20261031-1841.zip` (see `_backup/BACKUP_MANIFEST.txt`)
and in git history before tag `pre-rebuild-backup`.

## Deleted

| Item | Reason |
| --- | --- |
| `SafeFrame-v0.0.9v2.apk` … `SafeFrame-v0.4.0.apk` (21 files, root) | Old build copies, ~3.7 GB; every build re-copies the current APK to the root. |
| `app-debug.apk` (root) | Pre-rename debug build from September, superseded. |
| `dataset/` | Only a YOLO `data.yaml` stub; the training data was never in the repo. |
| `safety_distillation_runs/` | Training run artefacts (sample batches, args), not used by the app. |
| `models/weights/nudenet_320n.onnx` | Duplicate of the FP32 model shipped in `app/src/main/assets/models/`. |
| `models/unused_assets/` (`fine_tuned_safety_detector.onnx`, two `.tflite`) | Never loaded by the app since v0.3.0. |
| `screen_cropped.png` | Old emulator screenshot. |
| `index.html`, `fullscreen.html`, `safe_page.html` | Early manual test pages, replaced by `tiktok_sim.html`. |
| `PROMPT_PERF_REDESIGN.md` | Old agent prompt for v0.3.0/v0.4.0, already implemented. |
| `.venv/` (empty), `.gradle/` (root cache) | Empty / regenerated caches. |
| `ui/theme` IMPSBL/LAB theme, bundled fonts (Unbounded, Instrument Serif, Space Mono) and their OFL licences | Replaced by the calm system-font design system (`docs/DESIGN_SYSTEM.md`). |
| `AppLogger` remote log shipping, OkHttp crash upload, `INTERNET` permission, OkHttp dependency | Nothing may leave the device (`docs/PRIVACY.md`). |

## Moved

| From | To | Reason |
| --- | --- | --- |
| `app/`, Gradle files, wrapper | `SafeFrame-Android/` | Two native codebases side by side. |
| `tiktok_sim.html` | `SafeFrame-Android/tools/` | Still used to test screen masking. |
| `models/*.py` | `docs/archive/model-training/` | Documents how the NudeNet model was exported and quantized. |
| `CHILD_SAFETY_ENGINE_ARCHITECTURE.md`, `docs/aosp_surfaceflinger_design.md` | `docs/archive/legacy/` | Historical design notes for the screen-masking engine. |
| `PROMPT_SAFEFRAME_REBUILD.md` | `docs/archive/legacy/` | The brief this rebuild follows. |

## Kept

- `keystore/` (never delete), `_backup/` (gitignored), `docs/SafeFrame-koncepcio.html` (concept page; its palette seeded the design system).

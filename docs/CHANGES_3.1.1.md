# 3.1.1 — restore 3.1.0 behaviour (versionCode 82)

`versionCode` 82 (Wear `1082`, `versionName` `"3.1.1"`).

Restores the exact 3.1.0 app and detection behaviour on `main` after the owner judged v3.1.0
(tag `v3.1.0`, merge `9959e7c`) the best build. Newer work (3.2.0–3.5.0, including the 70 % skin /
0.60 score floor rules, covered-class changes, 3.3.0/3.4.0 changes, 3.5.0 grid scheduler, and
relay 1.18.0) lives on branch `develop`.

## Why versionCode 82?

Phones that installed 3.5.0 (`versionCode` 81) refuse an APK downgrade. Bumping the restored build
to `versionCode` 82 (and Wear to `1082`) lets every device update cleanly without uninstalling.

## What is in 3.1.1

- **Android app & eval tools:** identical to `v3.1.0` (`SkinTone.ratioFair` + `isDarkSkin`,
  "2 of the last 3" `TemporalConfirm`, 3.1.0 per-class thresholds, covered classes kept,
  single FP32 model `safeframe_vision_320.onnx`, two parallel tiles, no thermal guard).
- **Relay (`1.17.2`):** keeps all website work on `main` (landing page 1080p promo film, `/demo`
  interactive emulator, FAQ, README/RUNBOOK updates) and serves the 1.16.0 remote config fields
  (`skinRule`, `confirmWindow`, etc.) without the 1.18.0 `scheduler` field.
- **Branching:** new feature work targets `develop`; `main` only receives owner-approved releases
  (see `CONTRIBUTING.md`).

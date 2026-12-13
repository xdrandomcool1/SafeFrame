# 3.2.0 — 70 % skin, no box under 60 % (owner's request)

versionCode 78 (Wear unchanged). Owner's request (2026-12-06): clothing must not be masked; mask
only when more than 70 % of the area is skin-coloured (dark to light), as in the earlier versions
that worked better; and never show a box the model is less than 60 % sure of.

Unchanged: the per-class threshold table (the covered rows are simply unused now), the size/shape/huge/flat/edge/chrome rules,
`confirmMargin`, "2 of the last 3", the single model (`safeframe_vision_320.onnx`, FP32, SHA-256
pinned, licence files), 320x320 letterbox, two tiles, `setIntraOpNumThreads(2)`, no thermal guard,
lane lock order, plate memory. No wire, relay or iOS change.

## 1. No box under 0.60 (`MaskRules.MIN_MASK_SCORE`)

`MaskRules.decide` raises the class threshold to at least 0.60 (`floorThreshold`), and
`PreciseSpatialDetector.finish()` does the same before the size rule, the temporal check, the
Decision Ledger and the Proof Room see it, so they all show the same number. A covered breast at
0.38 or a bare breast at 0.45 is no longer masked; small boxes now need 0.80 (0.60 + the size
rule's 0.20). Bare genitalia/anus at 0.80+ is still masked at once, whatever the colour or size.
Not remote-tunable (a hard floor, as asked).

## 2. Skin-coloured share over 70 % (`SkinTone.ratioSkin`, default `skinRule` 3)

The earlier rule the owner preferred (3.0.0 `SkinTone.ratio`) counted only skin samples, so a shirt
counted against the box. 3.1.0's fair share counted everything that was not clearly non-skin, so
black, white, gray and other muted shirts counted *for* the box and were masked. 3.2.0 goes back
to counting skin only, at the owner's 70 % (was 0.20, torso 0.30), with every skin tone: the
YCbCr skin box (`isSkin`), the 3.1.0 dark path (`isDarkSkin`) and a new light path
(`isLightSkin`: bright, warm, spread 8–23, the band `isSkin` refuses, where Monk Skin Tone 1–2
sit). Dark and light are tested before the gray test, because those tones have little spread. A
mostly gray box (> 70 % gray samples, a black-and-white image) still answers -1 and keeps its mask.

`DetectionTuning.MAX_MIN_SKIN` is now 0.70 so the built-in value survives `clamped()`; the relay
schema (1.16.0) still accepts `minSkin` 0 … 0.40 and `skinRule` 1 | 2, so a remote config can only
lower the minimum (more masks) or switch back to the 3.1.0 / 3.0.0 share.
Full revert to 3.1.0 skin behaviour: `{"skinRule": 2, "minSkin": 0.20, "minSkinTorso": 0.30}`. The
0.60 floor has no switch.

## 3. Covered classes are not masked (`MaskRules.MASKED_CLASSES`)

Owner's decision on the decision card (2026-12-06, "Ne takarja a fedett részeket"): the detector no
longer looks at the covered classes (0 genitalia, 15 anus, 16 breast, 17 buttocks covered); the
argmax per column runs over `MaskRules.MASKED_CLASSES` = 2, 3, 4, 5, 6, 13, 14 only. This replaces
the 3.1.0 note "covered classes kept". A brown, beige or pink shirt is therefore no longer masked
as a covered breast/buttocks; the cost is that underwear and swimwear are not masked either (their
exposed skin still is, if the model calls it an exposed part over 0.60 and 70 % skin). No switch.

## Measured (synthetic, no image of a person; no phone measurement)

- `tools/eval/benign_eval.py` (150 generated harmless screens, the app's model): images with a
  false mask 16 → 3 (10.7 % → 2.0 %); T-shirt torsos 1 → 0, thumbnails 1 → 0, skin-tone shapes
  14 → 3. Through a gray filter 14 → 5. (`--skin-rule 3.1` reproduces 3.1.0.)
- `tools/eval/skin_fairness.py --rules strict,fair,skin`: clothing boxes with some skin at the
  neck are dropped for every colour, also black, white and gray (3.1.0 kept those). Skin-coloured
  fabric (brown, dark brown, tan, beige, pink) is masked by **every** rule: by colour it is skin.
- Cost, stated plainly: at 70 % the colour test must recognise most of the box. Plain Monk swatches
  (unit test) all pass, but with the script's sensor-like noise (σ 7 per channel) a box that is
  90 % skin is dropped for MST 1–2 and 9–10 most of the time (3.1.0: about 0–40 %). Those are
  missed masks on the lightest and darkest skin; bare genitalia/anus ≥ 0.80 is unaffected.
- Not measured: real phone frames (p90, battery temperature, real clothing). Check with the
  detection log / Proof Room on a phone before release.

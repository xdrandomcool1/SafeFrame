# Megvalósító prompt (Opus): egyetlen detektor modell minden telefonon

Dolgozz a `D:\OTIO\SafeFrame` repóban. Előbb olvasd el: `AGENTS.md`, `GEMINI.md` §3, §12, §15, `docs/RUNBOOK.md`.

## Cél

Minden telefonon pontosan ugyanaz a modellfájl fusson. Ma a `ModelRuntime.race()` telefononként választ a `nudenet_320n_int8.onnx` (3,2 MB, dinamikus INT8) és a `nudenet_320n.onnx` (12,1 MB, FP32) között, ezért a detektálás eredménye és a sebesség készülékenként eltérhet.

**Döntés: az egyetlen modell a `models/nudenet_320n.onnx` (FP32).** Az INT8 modellt vedd ki az APK-ból. Ezzel a tulajdonos felülírja az „INT8 first" szabályt (`AGENTS.md` 3. pont, `GEMINI.md` §3A).

## Ami már ismert (2026-11-27, PC-n mérve, telefonon NEM)

- A mostani INT8 modellben 64 `ConvInteger` node van. ONNX Runtime 1.22.0 (x86 CPU) be sem tölti: `NOT_IMPLEMENTED : Could not find an implementation for ConvInteger(10)`. ONNX Runtime 1.31.0 betölti. Az app 1.17.0-t használ (`app/build.gradle.kts`); ARM-on a viselkedése nincs ellenőrizve.
- FP32: ONNX Runtime 1.22.0-val betöltődik, 2 szálon kb. 14 ms egy futás ezen a PC-n. Kimenet `1x22x2100`.
- A CI (`codemagic.yaml`) már FP32-vel futtatja a `tools/eval/benign_eval.py`-t.
- Egy próba statikus QDQ INT8 (véletlen kalibráció, teljes gráf): 3,4 MB, kb. 11 ms, de a legnagyobb osztály-score 0,024-ről 0,0-ra esett véletlen bemeneten. Ez nem használható modell.

## Feladat

1. `ai/ModelRuntime.kt`:
   - Töröld a kétmodelles race-t, az `INT8_SLOW_THRESHOLD_MS`-t és a fallback útvonalat.
   - Maradjon meg: 1 vs 2 szál mérése ugyanazon a modellen, memo (kulcs: `Build.MODEL`, `versionCode`, egyetlen SHA-256), SHA-256 ellenőrzés, process-szintű session, `inferenceLock`, pinned output, a hot path allokációmentessége.
   - A `ModelChoice` enumot egyszerűsítsd vagy töröld, minden hivatkozásával együtt.
2. `ai/PreciseSpatialDetector.kt`: egy asset path, nincs primary/fallback pár. Az 5 hibás futás utáni self-heal ugyanazt a modellt töltse újra.
3. `app/build.gradle.kts`: egy `MODEL_SHA256` BuildConfig mező. Ha a modellfájl hiányzik, a build álljon le hibával (egyetlen modellnél a hiány néma védelemkiesés).
4. Töröld a `app/src/main/assets/models/nudenet_320n_int8.onnx` fájlt.
5. Hivatkozások: `ai/DetectorLab.kt`, `ui/parent/IntegrityScreen.kt`, `ui/parent/ScreenProtectionScreen.kt`, `metrics/PerformanceMonitor.kt`, `ai/SafetyCascadeEngine.kt`, `strings*.xml` (hu és en), `FramePolicyTest.kt`. A használaton kívüli INT8/fallback stringeket töröld. Grep-pel ellenőrizd, hogy nem maradt `int8`, `INT8`, `fallback` modellhivatkozás.
6. `tools/eval/benign_eval.py`: csak FP32; a `codemagic.yaml` hívása maradjon működőképes.
7. Dokumentáció: `AGENTS.md` 3. pont, `GEMINI.md` §3A és §13 környéke, `docs/RUNBOOK.md`, új `docs/CHANGES_2.11.0.md`.
8. Verzió: 2.11.0, `versionCode` +1.

## Amit nem szabad módosítani

Osztályküszöbök, méret- és bőrszabály, `TemporalConfirm`, `FrameTiling`, 320x320 letterbox, FPS-célok, `ThermalGuard` küszöbök. A modell súlyait ne konvertáld és ne tanítsd újra.

## Ellenőrzés

- `gradlew :app:testDebugUnitTest`
- `python tools/eval/benign_eval.py -n 150 --seed 2026 --max-false-rate 0.13`
- `gradlew :app:assembleRelease` és `:app:assembleUniversal`. Az APK-k a repó gyökerébe és `Z:\APKs`-be kerülnek az aláírás után (`gradle/rotate-signing.gradle`). Ellenőrizd, hogy az APK-ban csak egy `.onnx` van.
- Emulátoron: a modell betölt, a Proof Room és az Integrity képernyő működik.

## Kockázat, amit a tulajdonosnak jelentened kell

Ahol eddig az INT8 futott, ott az FP32 lassabb vagy melegebb lehet, főleg gyenge és armv7 telefonon. Valódi telefonon mérni kell: `[METRIC] [PerfMetrics]` latency és p90, akkumulátor-hőmérséklet, aktív csempeszám (a `ThermalGuard` 38 °C vagy 170 ms p90 felett egy csempére vált). Ezért először canary (`gradlew publishUpdate`, `docs/RUNBOOK.md`), nem teljes publikálás.

Ne commitolj, ne pushelj és ne publikálj a tulajdonos kifejezett kérése nélkül.

## Későbbi, külön feladat (most ne csináld)

Statikus QDQ INT8 mint egyetlen modell: valós képernyőképes kalibráció, a detekciós fej kizárása a kvantálásból, osztályonkénti score- és box-egyezés az FP32-vel, ARM-os mérés ONNX Runtime 1.17.0-n.

# On-Device AI Content Safety Engine: Architecture & Roadmap

## 1. Rendszerarchitektúra áttekintés

A projekt célja egy teljesen lokális, minimális energiafogyasztású, képernyőtartalom-független gyermekvédelmi motor kifejlesztése. A rendszer nem hálózati szinten (DNS / URL / VPN) blokkol, hanem a megjelenített pixelek valós idejű vizuális elemzésével azonosítja és takarja el a problémás tartalmakat.

A megvalósítás két fázisra tagozódik:
1. **FÁZIS 1 (Prototípus & Validáció):** Szabványos Android alkalmazásként `MediaProjection API` + `LiteRT (C++ NDK / HardwareBuffer)` + `WindowManager Application Overlay` segítségével.
2. **FÁZIS 2 (AOSP Rendszerszintű Integráció):** Egyedi AOSP ROM / OEM szintű beépülés a `SurfaceFlinger` és `CompositionEngine` rétegbe, hardveres zero-copy képelemzéssel és hardveres maszkolással.

```mermaid
flowchart TD
    subgraph PHASE1["FÁZIS 1: Normál Android App (Prototípus)"]
        MP[MediaProjection API] --> IR[ImageReader / AHardwareBuffer]
        IR --> CD1[Tier 0: Fast Change Detector]
        CD1 -- Nincs változás --> SLEEP1[Skip / Sleep]
        CD1 -- Változás történt --> TC1[Tier 1: Tiny Classifier INT8]
        TC1 -- Safe --> SLEEP1
        TC1 -- Gyanús --> OD1[Tier 2: Precise Spatial Detector]
        OD1 --> POL1[Policy Engine & Coord Mapper]
        POL1 --> OVL[Window Overlay Service: Blur / Mask]
    end

    subgraph PHASE2["FÁZIS 2: AOSP / System-Level (Végleges)"]
        APP[Alkalmazások] --> SF[SurfaceFlinger / Layer Composition]
        SF --> ZC[Zero-Copy GraphicBuffer Hook]
        ZC --> HWE[Hardware ML Runtime: LiteRT / NPU]
        HWE --> PE2[System Safety Policy Service]
        PE2 --> SFM[SurfaceFlinger Shader / HWComposer Masking]
        SFM --> DISP[GPU / Panel Display]
    end
```

---

## 2. A 3-Lépcsős AI Modell Kaszkád (Cascade Architecture)

A folyamatos 10 FPS objektumdetektálás a telefon akkumulátorát perceken belül lemerítené és túlmelegedést (thermal throttling) okozna. Emiatt a rendszer egy szigorúan szűrt, **aszimmetrikus feldolgozási kaszkádot** alkalmaz:

```mermaid
flowchart LR
    F[Frame Arrival] --> T0{Tier 0: Change Detector}
    T0 -- "< Δ Threshold" --> S[Sleep / Skip AI]
    T0 -- ">= Δ Threshold" --> T1{Tier 1: Tiny Classifier}
    T1 -- "Safe (> 95%)" --> S
    T1 -- "Suspicious" --> T2[Tier 2: Spatial Object Detector]
    T2 --> M[BBox Scaling & Masking]
```

### Tier 0: Temporal Change Detector (TCD)
* **Feladat:** Megállapítani, hogy történt-e érdemi változás a képernyőn (pl. statikus szöveg olvasása vs. görgetés / videó).
* **Bemenet:** $64 \times 36$ vagy $96 \times 54$ képpont, 1 csatornás Luminance (Y).
* **Számítási igény:** $< 0.15\text{ ms}$, CPU SIMD / ARM NEON instrukciókkal.
* **Módszer:** 
  $$\Delta = \frac{1}{N} \sum |Y_t(x,y) - Y_{t-1}(x,y)|$$
  Ha $\Delta < \tau_{diff}$, a képkockát elvetjük, semmilyen neurális hálózat nem fut le.
* **Fogyasztás:** Gyakorlatilag mérhetetlen ($< 5\text{ mW}$).

### Tier 1: Tiny Safety Classifier (TSC)
* **Feladat:** Gyors, globális szűrés: tartalmaz-e a képernyő bármilyen tiltott kategóriát.
* **Architektúra:** Erősen metszett (pruned) MobileNetV4-Conv-Small vagy ShuffleNetV2 0.5x gerincháló, INT8 kvantálva.
* **Méret:** $1.2 - 2.5\text{ MB}$.
* **Bemenet:** $128 \times 128 \times 3$ RGB.
* **Kimenet:** 10 független logit (Sigmoid aktiváció, nem Softmax!):
  `[sexual, nudity, gore, violence, self_harm, drugs, weapons, gambling, dangerous_act, safe]`
* **Futási idő:** $2 - 5\text{ ms}$ CPU-n (XNNPACK), $< 1.5\text{ ms}$ GPU/NPU-n.
* **Döntés:** Ha minden veszélyes kategória valószínűsége a trigger-küszöb alatt van (pl. $< 0.15$), a folyamat leáll.

### Tier 2: Precise Spatial Object Detector (PSD)
* **Feladat:** A káros tartalom pontos térbeli behatárolása (Bounding Boxok meghatározása), hogy ne kelljen az egész kijelzőt kitakarni.
* **Architektúra:** NanoDet-Plus vagy YOLOv11-Nano / SSDLite INT8.
* **Méret:** $5.0 - 8.5\text{ MB}$.
* **Bemenet:** $320 \times 320$ vagy $384 \times 384$ RGB.
* **Kimenet:** $N \times [x_1, y_1, x_2, y_2, \text{class\_id}, \text{confidence}]$.
* **Futási idő:** $15 - 28\text{ ms}$ CPU-n, $4 - 10\text{ ms}$ NPU-n (Hexagon, MediaTek APU, Mali GPU).
* **Multi-Scale / Tiling Fallback:** Ha a globális detektor határesetet jelez ($0.35 < \text{conf} < 0.65$), a képernyőt dinamikusan $2 \times 2$ rácsra osztva részletesebb elemzés kérhető a gyanús szektorra.

---

## 3. Dinamikus FPS és Energia-menedzsment

A cél: **átlagosan < 100–200 mW többletfogyasztás**. Ehhez a feldolgozási rátát a felhasználói interakció sebességéhez kell igazítani:

| Képernyő Állapot | Mintavételezési Ráta | AI Kaszkád Állapot | Várható Fogyasztás |
| :--- | :--- | :--- | :--- |
| **Statikus képernyő** (olvasás, passzív nézet) | 0.5 – 1 FPS | Tier 0 aktív, ML modellek alszanak | ~15–30 mW |
| **Normál görgetés** (social media, böngészés) | 3 – 5 FPS | Tier 0 + Tier 1 aktív, ritka Tier 2 | ~90–140 mW |
| **Gyors videó / Játék / Animáció** | 8 – 10 FPS | Teljes kaszkád adaptív frame-skippinggel | ~180–260 mW |
| **Alacsony akkumulátor (< 20%) / Hőkorlát** | Max 2 – 3 FPS | Tiling tiltva, csak Tier 1 + durva bbox | < 80 mW |

### Latency-vezérelt FPS fojtás (Dynamic Backoff)
A motor minden lépésben méri az `inference_latency_ms` értékét:
```text
max_allowed_fps = min(TARGET_FPS, 1000 / (inference_latency_ms * 2.5))
```
Ez garantálja, hogy gyengébb chipkészleten (pl. Unisoc T606, Exynos 850) a CPU kihasználtság soha ne érje el a 100%-ot, megelőzve az akkumulátormerülést és a telefon akadozását.

---

## 4. Policy Engine és Koordináta Transzformáció

### Koordináta visszaskálázás
Az AI bemenete ($W_{ai} \times H_{ai}$, pl. $320 \times 320$) képarány-megőrző letterbox transzformációval jön létre a kijelzőből ($W_{screen} \times H_{screen}$, pl. $1080 \times 2400$). A nyers koordinátákat vissza kell vetíteni az overlay rétegre:

$$x_{screen} = \frac{x_{ai} - pad_x}{scale}, \quad y_{screen} = \frac{y_{ai} - pad_y}{scale}$$

### Szülői Profilok és Szabályrendszer
Az AI modell tisztán objektív felismerő (pl. `sexual: 0.88`, `gore: 0.12`). A beavatkozást a szülő által beállított profil dönti el:

```json
{
  "profile": "CHILD_UNDER_10",
  "rules": {
    "sexual": { "threshold": 0.35, "action": "BLUR_AND_SHIELD", "padding_px": 30 },
    "nudity": { "threshold": 0.40, "action": "BLUR_AND_SHIELD", "padding_px": 20 },
    "gore": { "threshold": 0.30, "action": "BLACK_OUT_IMMEDIATE" },
    "violence": { "threshold": 0.60, "action": "BLUR" },
    "weapons": { "threshold": 0.70, "action": "WARNING_BORDER" },
    "gambling": { "threshold": 0.65, "action": "BLUR" },
    "drugs": { "threshold": 0.50, "action": "BLUR" }
  },
  "temporal_debounce_ms": 350
}
```

* **Temporal Debounce (Villódzásvédelem):** A maszk nem tűnik el azonnal, amint egyetlen képkockán a detektor nem látja a tartalmat. Legalább $300 - 500\text{ ms}$ hiszterézissel simítjuk az eltakaró felületeket, hogy görgetéskor a kép ne vibráljon.

---

## 5. Fázis 1: Normál Android Prototípus Implementációs Terv

A prototípus azonnal telepíthető bármely Android 11+ készülékre rootolás nélkül.

### Komponensek
1. **Foreground Service:** `ContentSafetyCaptureService`
   - `MediaProjection` indítása felhasználói jóváhagyással.
   - `VirtualDisplay` létrehozása `ImageReader` felülettel.
2. **Zero-Copy Frame Processing (NDK / C++):**
   - Java `ImageReader` helyett `AImageReader` (NDK) közvetlen hozzáféréssel `AHardwareBuffer`-hez.
   - CPU memóriamásolások elkerülése: GPU textúra vagy közvetlen SIMD pointer címzés.
3. **LiteRT Runtime C++ API:**
   - XNNPACK CPU Delegate (többszálas INT8 gyorsítás).
   - Opcionális GPU Delegate (OpenCL/Vulkan).
4. **Overlay View (`WindowManager`):**
   - `TYPE_APPLICATION_OVERLAY` ablak `FLAG_NOT_TOUCHABLE`, `FLAG_NOT_FOCUSABLE` flagekkel (az érintéseket nem nyeli el, nem akadályozza a telefon használatát).
   - Custom View Jetpack Compose / Canvas rajzolással (RenderEffect blur vagy sötétített lekerekített téglalapok a detektált koordinátákra).

---

## 6. Fázis 2: AOSP / System-Level Architektúra

A prototípus korlátja a MediaProjection engedélykérése, az értesítési sávos ikon és a buffer-duplikáció. Az AOSP verzió ezt megszünteti.

```mermaid
sequenceDiagram
    participant App as Android Apps (Chrome, TikTok, etc.)
    participant SF as SurfaceFlinger (libsurfaceflinger)
    participant CSE as ContentSafetyService (System Server)
    participant HWC as Hardware Composer (HWC2/3) / Display

    App->>SF: QueueBuffer(GraphicBuffer)
    SF->>SF: LatchBuffer & Compute Visible Layers
    SF->>CSE: Zero-Copy Shared GraphicBuffer Pointer
    CSE->>CSE: LiteRT Inference (NPU / GPU)
    CSE-->>SF: BoundingBoxes / SafetyMask Regions
    SF->>SF: Inject Mask Layer / Fragment Shader Blur
    SF->>HWC: ValidateDisplay & PresentOrDisplay
    HWC->>Display: Screen Output (Masked)
```

### Rendszerszintű integrációs pontok
1. **`frameworks/native/services/surfaceflinger/SurfaceFlinger.cpp`:**
   - A `postComposition()` vagy `composite()` pipeline-ban a végső kompozitálás előtt hozzáférés a `GraphicBuffer`-hez.
   - **Hardveres maszkolás:** Nem overlay ablak készül! A SurfaceFlinger közvetlenül a kijelző renderelési listájába illeszt egy takaró réteget vagy módosítja a layer alpha/stencil maszkját.
2. **`frameworks/base/services/core/java/com/android/server/`:**
   - `ContentSafetyManagerService.aidl` rendszerszolgáltatás, amely kezeli a szülői PIN-kódot, a házirendeket és a statisztikákat.
3. **SELinux Policies (`/system/sepolicy`):**
   - Új domain létrehozása: `contentsafety.te`, engedélyezve a grafikus bufferek olvasását és a hardveres NPU driverek elérését (`/dev/kgsl-3d0`, `/dev/galcore`, `/dev/mali0`).

---

## 7. Modell Tréning és Adat Pipeline

* **Közös modell-alap:** PyTorch környezetben tanítva, ONNX exportálással, majd:
  - Android: `ai_edge_quantizer` / `LiteRT` INT8 TFLite modell.
  - iOS: `coremltools` INT8 Core ML modell (`MLProgram`).
* **Adatbázis források:**
  - Nudity / Explicit: Open-source Safety Datasets, NudeNet v2 / v3 bounding box annotációk.
  - Fegyverek, erőszak: COCO / LVIS fegyver kategóriák, UCF-Crime annotációk.
  - Védelmi kategóriák: Belső szintetikus és kurált datasetek.
* **Kvantálás:** Quantization-Aware Training (QAT) vagy Full Integer Post-Training Quantization per-channel kalibrációs adathalmazzal.

---

## 8. Benchmark és Mérési Protokoll

A validációhoz az alábbi automatizált mérési mátrixot hozzuk létre:

1. **Inference Latency & Jitter:** 10 000 képkocka mérése Snapdragon (Adreno), MediaTek (Mali), Exynos (Xclipse/Mali) chipkészleteken.
2. **False Positive Rate (FPR):** Ártalmatlan tartalmak (pl. orvosi ábrák, művészeti szobrok, strandfotók, rajzfilmek) téves blokkolásának mérése (< 0.5% cél).
3. **Fogyasztásmérés (Power Profiling):** Batterystats, Monsoon Power Monitor vagy Snapdragon Profiler segítségével aktív és készenléti állapotban.

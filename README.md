# SafeFrame - On-Device AI Gyermekvédelmi Rendszer Androidra

[![Platform](https://img.shields.io/badge/Platform-Android%2010%2B%20(API%2029--34)-3DDC84.svg?style=flat&logo=android)](https://developer.android.com)
[![Privacy](https://img.shields.io/badge/Adatvedelem-100%25%20Offline%20%2F%20RAM-0052CC.svg?style=flat)](README.md#adatvedelem-es-biztonsag)
[![Runtime](https://img.shields.io/badge/AI%20Runtime-ONNX%20Runtime%20%7C%20YOLOv8-FF6F00.svg?style=flat)](README.md#ai-architektura)
[![Build](https://img.shields.io/badge/Build-Gradle%20Kotlin%20DSL-02303A.svg?style=flat&logo=gradle)](README.md#forditas-es-telepites)

A SafeFrame egy hardveresen optimalizalt, szuloi felugyeletet biztosito hatterben futo vedelmi rendszer Android eszkozokre (tesztelve: Samsung Galaxy A33 5G, Android 14 / One UI 6). A rendszer valos idoben, kozvetlenul a keszulek processzoran es memoriajaban elemzi a kepernyo vizualis tartalmat, felismeri a felnott, szexualis vagy veszelyes tartalmakat, es azonnal, villodzasmentesen kitakarja az erintett teruleteket anelkul, hogy a felhasznaloi erinteseket blokkolna.

---

## Fobb Kepessegek

1. **Valos Ideju Melytanulasi Detektor (NudeNet YOLOv8):**
   - 320x320 felbontasra optimalizalt ONNX modell, amely kepes 18 kulonbozo anatomiai es biztonsagi osztalyt azonositani valos idoben.
   - Pontos teglalap-alapu kitakaras (MaskPlateView) vagy szukseg eseten teljes kepernyos zarolas (FullScreenBlockView).

2. **Akkumulator- es Erororras-optimalizacio (Samsung Galaxy A33 es ARM64 eszkozok):**
   - **Tier 0 Mozgaserzekelo (ChangeDetector):** 64x36-os grayscale luminancia-osszehasonlitas (<0.1 ms futasi ido). Statikus tartalom (olvasas, cikkek) soran a melytanulasi modell nem fut le, a processzor terhelese gyakorlatilag 0%.
   - **Adaptiv FPS Szabalyozas:** Statikus kepernyonel 1-2 FPS, lassu gorgetesnel 3 FPS, folyamatos mozgaskor vagy videolejatszaskor szigoruan 4 FPS keretkorlat (250 ms valaszido mellett tobb mint 65%-os akkumulator-megtakaritas).
   - **Exynos Heterogen Magkezeles:** 2 szalra korlatozott ONNX futtatas (setIntraOpNumThreads(2)), amely a 2 darab Cortex-A78 nagymagra illeszkedik, elkerulve a szalutemezesi kesleltetest es a tulmelegedest.
   - **Zero Memoria-szemetes (GC Free):** Elore lefoglalt pufferkeszlet (FrameBufferPool), ujrafelhasznalt Canvas es normalizacios keresotabla az allando memoriafoglalasok elkerulesere.

3. **Villodzasmentes Inkognito es Privat Bongeszes Tiltas:**
   - A Chrome es mas bongeszok privat lapjai vedett tartalomkent (FLAG_SECURE) fekete kepernyokent jelennek meg a kepernyorogzito szamara.
   - A rendszer beepitett 5-frame hiszterezissel es mintavetelezesi logikaval azonositja a fekete ablakokat, es azonnal aktivalja a teljes kepernyos blokkolast.
   - A kitakaro nezet maga is megkapja a FLAG_SECURE jelzot, megszuntetve a visszacsatolasi hurkot es a villodzast.

4. **Szuloi PIN es Zarlat (Glassmorphic UI):**
   - Matt uveghatasu (Glassmorphism) vezerlopult es numerikus PIN billentyuzet.
   - A vedelmi szolgaltatas leallitasahoz es a szuloi profilok modositasahoz szuloi PIN szukseges.
   - 3 hibas probalkozas utan 30 masodperces idozarlat lep eletbe, valamint beepitett biztonsagi kerdeses helyreallitas erheto el.

5. **100% Adatvedelem es Offline Mukodes:**
   - Nincs felho-kommunikacio, nincs analitika, egyetlen kepkocka sem mentodik a hattertarra. Minden muvelet kizarolag a RAM-ban tortenik.

---

## Rendszerarchitektura

```mermaid
flowchart TD
    A["Kepernyo Tartalom (Android Display)"] --> B["MediaProjectionService (VirtualDisplay)"]
    B --> C["ImageReader (4 Puffer / RGBA_8888)"]
    C --> D["ScreenFrameProcessor (FrameBufferPool)"]
    
    D --> E{"Inkognito Fekete Kepernyo?"}
    E -- "Igen" --> F["FullScreenBlockView (Kezdokepernyo Gomb)"]
    
    E -- "Nem" --> G["Tier 0: ChangeDetector (64x36 Grayscale)"]
    G -- "Nincs valtozas (< 1.2f)" --> H["Alvas / Kepkocka eldobasa (0% CPU)"]
    
    G -- "Valtozas tortent" --> I["Tier 2: PreciseSpatialDetector (ONNX NudeNet)"]
    I --> J["Detekciok es Koordinatak"]
    
    J --> K["PolicyEngine (Szuloi Szabalyok es Profilok)"]
    K --> L["DebounceFilter (Idobeli Simitas)"]
    L --> M["SafetyOverlayManager (WindowManager)"]
    M --> N["Szilard Maszk Lapok (MaskPlateView)"]
```

---

## Projekt Felepitese

```text
SafeFrame/
├── app/
│   ├── src/main/
│   │   ├── AndroidManifest.xml              # API 34 jogosultsagok es MediaProjection service
│   │   ├── assets/models/
│   │   │   ├── nudenet_320n.onnx            # FP32 NudeNet YOLOv8 AI modell
│   │   │   ├── nudenet_320n_int8.onnx       # INT8 kvantalt modell
│   │   │   └── precise_spatial_detector_int8.tflite # Tartalek TFLite modell
│   │   ├── java/com/childsafety/engine/
│   │   │   ├── MainActivity.kt              # Foablak es jogosultsag-vezerles
│   │   │   ├── ChildSafetyApplication.kt    # Ertesitesi csatorna es app inicializacio
│   │   │   ├── capture/
│   │   │   │   ├── MediaProjectionService.kt # Eloterben futo kijelzorogzito szolgaltatas
│   │   │   │   ├── ScreenFrameProcessor.kt  # Kepkocka-feldolgozo es inkognito logikai modul
│   │   │   │   └── FrameBufferPool.kt       # GC-mentes Bitmap-puffer kezelo
│   │   │   ├── ai/
│   │   │   │   ├── SafetyCascadeEngine.kt   # Adaptiv FPS vezerlo es AI koordinator
│   │   │   │   ├── ChangeDetector.kt        # Tier 0 mozgaserzekelo
│   │   │   │   ├── PreciseSpatialDetector.kt# ONNX NudeNet detektor motor
│   │   │   │   ├── CoordinateTransformer.kt # Keparany- es kepernyo-koordinata transzformacio
│   │   │   │   └── ModelInferenceResult.kt  # Detekcios adatmodellek
│   │   │   ├── overlay/
│   │   │   │   ├── SafetyOverlayManager.kt  # WindowManager ablakkezelo
│   │   │   │   ├── MaskPlateView.kt         # Szilard kitakaro pajzs nezet
│   │   │   │   ├── FullScreenBlockView.kt   # Teljes kepernyos zarolo nezet
│   │   │   │   └── DebounceFilter.kt        # Idobeli remegesszuro
│   │   │   ├── policy/
│   │   │   │   ├── SafetyCategory.kt        # 10 biztonsagi kategoria
│   │   │   │   ├── ParentalProfile.kt       # Kisgyermek, Iskolas, Tinedzser profilok
│   │   │   │   └── PolicyEngine.kt          # Szabalyertekeles
│   │   │   ├── security/
│   │   │   │   └── PinSecurityManager.kt    # SHA-256 PIN titkositas, lockout, recovery
│   │   │   ├── metrics/
│   │   │   │   └── PerformanceMonitor.kt    # Valos ideju telemetria (FPS, kesleltetes, RAM)
│   │   │   └── ui/
│   │   │       ├── MainScreen.kt            # Fokepernyo
│   │   │       ├── PinPadDialog.kt          # Numerikus PIN felulet
│   │   │       ├── MetricsDashboard.kt      # Telemetriai panel
│   │   │       └── ProfileSelector.kt       # Profilvalaszto kartyak
├── models/                                  # Modelltanito es konvertalo eszkozok
│   ├── large_scale_pipeline.py              # Adathalmaz es tanito csovezetek
│   ├── train_and_finetune.py                # YOLOv8 finomhangolo szkript
│   └── export_models.py                     # ONNX/TFLite exportalas
├── build.gradle.kts                         # Projekt szintu Gradle konfiguracio
├── settings.gradle.kts                      # Modul definiciok
├── gradle.properties                        # JVM es fordito beallitasok
├── .gitignore                               # Git kizarasi szabalyok
└── README.md
```

---

## Rendszerkovetelmenyek es Forditas

### Kovetelmenyek:
- Android Studio Ladybug / Koala vagy ujabb
- Android SDK (API 34)
- Java Development Kit (JDK 17)
- Csatlakoztatott Android eszkoz vagy emulator (Android 10 - 14+)

### Forditas (Gradle):
A projekt letoltese utan az alkalmazas csomag (APK) a terminalbol egyszeruen felepitheto:

```powershell
# Debug APK forditas
.\gradlew assembleDebug

# Egysegtesztek futtatasa
.\gradlew test
```

A sikeres forditas utan a friss `.apk` fajl az alabbi mappaban keletkezik:
`app/build/outputs/apk/debug/app-debug.apk`

### Telepites ADB-n Keresztul:
Csatlakoztatott USB-hibakeresos telefonra a frissen forditott APK azonnal telepitheto:
```powershell
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### GitHub Releases (Binaris disztribucio):
A szoftverfejlesztesi iranyelveknek megfeleloen a nagyméretű, 100 MB feletti lefordított `.apk` csomagok nem a forraszkoddal egyutt szerepelnek a Git taroloban, hanem a GitHub tarolo **Releases** fulere tolthetok fel kiadaskent.

---

## Hasznalati Utmutato

1. **Elso Inditas:**
   - Nyisd meg a SafeFrame alkalmazast.
   - Allitsd be a szuloi 4-jegyu PIN kodot es valaszolj a biztonsagi kerdesre.
   - Add meg a kert "Megjelenites mas alkalmazasok felett" (Overlay) jogosultsagot.

2. **Vedelem Bekapcsolasa:**
   - Valaszd ki a megfelelo szuloi profilt:
     - **Young Child (3-7 ev):** Maximalis szigorusag, azonnali kitakaras fehernemure, furdoruhara es eroszakra is.
     - **Child (8-12 ev):** Kiegyensulyozott szures (durva meztelenseg, explicit tartalmak).
     - **Teenager (13-17 ev):** Engedekenyebb szures (kizarolag explicit felnott tartalmak blokkolasa).
   - Nyomj a **Vedelem bekapcsolasa** gombra, majd hagyd jovahagyva a rendszer kepernyomegosztasi engedelykereset.

3. **Vedelem Leallitasa:**
   - A vedelmi szolgaltatas leallitasahoz meg kell adni a korabban beallitott szuloi PIN kodot. PIN nelkul a szolgaltatas nem allithato le.

---

## Adatvedelem es Biztonsag

- **Zero Halozati Forgalom:** Az alkalmazas semmilyen halozati kommunikaciot nem folytat, nem tartalmaz kulso kovetokodot vagy analitikat.
- **Helyi Memoriahasznalat:** A kepernyofelvetelek soha nem irodnak lemezre, kizarolag a keszulek memoriajaban leteznek nehany milliszekundumig a vizsgalat idejere.
- **PIN Titkositas:** A szuloi PIN kod biztonsagos SHA-256 hash formaban tarolodik a keszulek privat konfiguraciojaban.

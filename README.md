# 🛡️ Child Safety Engine (OTIO)
### Valós idejű, Eszközön Futó (On-Device) AI Gyermekvédelmi Rendszer Androidra

[![Platform](https://img.shields.io/badge/Platform-Android%2010%2B%20(API%2029--34)-3DDC84.svg?style=flat&logo=android)](https://developer.android.com)
[![Privacy](https://img.shields.io/badge/Adatvédelem-100%25%20Offline%20%2F%20RAM-0052CC.svg?style=flat)](README.md#adatvédelem-és-biztonság)
[![Runtime](https://img.shields.io/badge/AI%20Runtime-ONNX%20Runtime%20%7C%20YOLOv8-FF6F00.svg?style=flat)](README.md#ai-architektúra)
[![Design](https://img.shields.io/badge/UI-Jetpack%20Compose%20%7C%20Glassmorphism-9945FF.svg?style=flat)](README.md#felhasználói-felület)

A **Child Safety Engine** egy hardveresen optimalizált, szülői felügyeletet biztosító háttérszolgáltatás Android eszközökre (tesztelve: Samsung Galaxy A33 5G, Android 14 / One UI 6). A rendszer valós időben, közvetlenül az eszköz processzorán és memóriájában elemzi a képernyő tartalmát, felismeri a nem kívánt felnőtt/szexuális tartalmakat, és azonnal, villódzásmentesen kitakarja a veszélyes területeket vagy teljes zárolást aktivál anélkül, hogy a felhasználói érintéseket blokkolná.

---
sss
## 🌟 Főbb Képességek és Funkciók

1. **🧠 Valós Idejű Mesterséges Intelligencia (NudeNet YOLOv8):**
   - Valódi mélytanulási modell (320x320 NudeNet ONNX), amely 18 anatómiai és biztonsági osztályt képes detektálni valós időben.
   - Sebészi pontosságú téglalap-alapú kitakarás (`MaskPlateView`) vagy vészhelyzeti teljes képernyős zárolás (`FullScreenBlockView`).

2. **🔋 Fejlett Akkumulátor- és Erőforrás-gazdálkodás (Galaxy A33 optimalizáció):**
   - **Tier 0 Változásérzékelő (`ChangeDetector`):** Grayscale luminancia-differencia ellenőrzés 64x36-os felbontáson (<0.1 ms). Statikus tartalom olvasása során a mesterséges intelligencia 0% terheléssel alszik.
   - **Adaptív FPS szabályozás:** Olvasáskor 1–2 FPS, lassú görgetéskor 3 FPS, folyamatos mozgás/TikTok videózás során szigorúan 4 FPS keretkorlát (250 ms válaszidővel és 65%-os akkumulátor-megtakarítással).
   - **Exynos Heterogén Magkezelés:** 2 szálra korlátozott ONNX futtatás (`setIntraOpNumThreads(2)`), ami kizárólag a 2 darab Cortex-A78 nagymagot hajtja meg szálütemezési késleltetés és túlmelegedés nélkül.
   - **Zéró Memória-szemetelés (GC Free):** Újrahasznosított képpufferek (`FrameBufferPool`), előre lefoglalt tömbök és normalizációs keresőtáblák.

3. **🕵️ Villódzásmentes Inkognitó / Privát Böngészés Tiltás:**
   - Chrome és más böngészők inkognitó ablakai (`FLAG_SECURE`) fekete képernyőként jelennek meg a képrögzítő számára.
   - A rendszer beépített 5-frame hiszterézissel és intelligens képernyő-mintavételezéssel azonosítja a fekete privát ablakokat, és azonnal egy 100%-os biztonsági zárolást helyez a képernyőre interaktív kezdőképernyő gombbal.
   - A kitakaró nézet maga is `FLAG_SECURE`-t kap, megszakítva a végtelen visszacsatolási hurkot és teljesen megszüntetve a képernyővillogást.

4. **🔒 Biztonságos Szülői PIN és Zárolás (Glassmorphic UI):**
   - Prémium, matt üveghatású (Apple Glassmorphism) vezérlőpult és számgombos PIN billentyűzet.
   - A védelem leállításához és a szülői profilok módosításához szülői PIN szükséges.
   - **Biztonsági funkciók:** 3 sikertelen kísérlet után 30 másodperces időzárolás (lockout), valamint biztonsági kérdéses visszaállítás (Security Question Recovery).

5. **🛡️ 100% Adatvédelem és Offline Működés:**
   - Egyetlen képkocka vagy képernyőmentés sem kerül mentésre a háttértárra, és semmilyen adat nem hagyja el az eszközt (nincs felhő, nincs hálózati kommunikáció). Minden művelet a RAM-ban fut le.

---

## 🏗️ Architektúra és Működési Folyamat

```mermaid
flowchart TD
    A["Képernyő Tartalom (Android Display)"] --> B["MediaProjectionService (VirtualDisplay)"]
    B --> C["ImageReader (Fél Felbontás / 4 Puffer)"]
    C --> D["ScreenFrameProcessor (FrameBufferPool)"]
    
    D --> E{"Inkognitó Feketülés?"}
    E -- "Igen" --> F["FullScreenBlockView (Vissza a kezdőképernyőre)"]
    
    E -- "Nem" --> G["Tier 0: ChangeDetector (64x36 Luminancia)"]
    G -- "Nincs változás (< 1.2f)" --> H["Alvás / Képkocka eldobása (0% CPU)"]
    
    G -- "Változás történt" --> I["Tier 2: PreciseSpatialDetector (ONNX NudeNet)"]
    I --> J["Bounding Boxok és Konfidencia Értékek"]
    
    J --> K["PolicyEngine (Szülői Szabályok és Profilok)"]
    K --> L["DebounceFilter (Időbeli Simítás & Villódzásgátló)"]
    L --> M["SafetyOverlayManager (WindowManager)"]
    M --> N["100% Szilárd Maszk Lapok (MaskPlateView)"]
```

---

## 📂 Projekt Felépítése

```text
SafeFrame/
├── app-debug.apk                            # Legfrissebb, azonnal telepíthető APK
├── app/
│   ├── src/main/
│   │   ├── AndroidManifest.xml              # API 34 jogosultságok és előtérszolgáltatás
│   │   ├── assets/models/
│   │   │   ├── nudenet_320n.onnx            # FP32 NudeNet YOLOv8 AI modell (~12 MB)
│   │   │   ├── nudenet_320n_int8.onnx       # INT8 kvantált modell (~3.2 MB)
│   │   │   └── precise_spatial_detector_int8.tflite # TFLite tartalék modell
│   │   ├── java/com/childsafety/engine/
│   │   │   ├── MainActivity.kt              # Főablak, életciklus, jogosultságkezelés
│   │   │   ├── ChildSafetyApplication.kt    # Értesítési csatornák, hibakezelés
│   │   │   ├── capture/
│   │   │   │   ├── MediaProjectionService.kt # Előtérszolgáltatás és kijelzőrögzítés
│   │   │   │   ├── ScreenFrameProcessor.kt  # Képfeldolgozó, inkognitó-detektor
│   │   │   │   └── FrameBufferPool.kt       # GC-mentes Bitmappuffer tároló
│   │   │   ├── ai/
│   │   │   │   ├── SafetyCascadeEngine.kt   # Adaptív FPS szabályozó és AI vezérlő
│   │   │   │   ├── ChangeDetector.kt        # Tier 0 mozgás- és változásérzékelő
│   │   │   │   ├── PreciseSpatialDetector.kt# ONNX YOLOv8 NudeNet detektor motor
│   │   │   │   ├── CoordinateTransformer.kt # Képarány és képernyő-koordináta leképezés
│   │   │   │   └── ModelInferenceResult.kt  # Detekciós adatstruktúrák
│   │   │   ├── overlay/
│   │   │   │   ├── SafetyOverlayManager.kt  # WindowManager ablakkezelő
│   │   │   │   ├── MaskPlateView.kt         # Szilárd kitakaró pajzs nézet
│   │   │   │   ├── FullScreenBlockView.kt   # Teljes képernyős inkognitó zároló nézet
│   │   │   │   └── DebounceFilter.kt        # Időbeli lebegésszűrő
│   │   │   ├── policy/
│   │   │   │   ├── SafetyCategory.kt        # Biztonsági kategóriák (10 kategória)
│   │   │   │   ├── ParentalProfile.kt       # Kisgyermek, Iskolás, Tini profilok
│   │   │   │   └── PolicyEngine.kt          # Döntési és szabályrendszer
│   │   │   ├── security/
│   │   │   │   └── PinSecurityManager.kt    # SHA-256 PIN titkosítás, lockout, recovery
│   │   │   ├── metrics/
│   │   │   │   └── PerformanceMonitor.kt    # Valós idejű telemetria (FPS, késleltetés, RAM)
│   │   │   └── ui/
│   │   │       ├── MainScreen.kt            # Főképernyő üveg dizájnnal
│   │   │       ├── PinPadDialog.kt          # Glassmorphic számbillentyűzet
│   │   │       ├── MetricsDashboard.kt      # Rendszerteljesítmény mérő felület
│   │   │       └── ProfileSelector.kt       # Profilválasztó kártyák
├── models/                                  # Modellképzési és finomhangolási scriptek
│   ├── large_scale_pipeline.py              # Automatikus adathalmaz és tanító csővezeték
│   ├── train_and_finetune.py                # YOLOv8 transzfer tanulás és kvantálás
│   └── export_models.py                     # ONNX és TFLite exportáló eszközök
└── README.md
```

---

## ⚙️ Rendszerkövetelmények és Telepítés

### Követelmények:
- **Operációs rendszer:** Android 10 (API 29) – Android 14+ (API 34)
- **Hardver:** ARM64 processzor (ajánlott: 6-8 magos architektúra, pl. Exynos 1280, Snapdragon 7/8 széria)
- **Szükséges engedélyek:**
  1. *Képernyő feletti megjelenítés* (Overlay permission / Draw over other apps)
  2. *Képernyőtartalom rögzítése* (MediaProjection engedély – rendszerdialógus)
  3. *Értesítések engedélyezése* (Android 13+ értesítési sáv jelenlét)

### 📲 Gyors Telepítés ADB-n Keresztül:
Csatlakoztasd a telefont USB-n (bekapcsolt USB-hibakereséssel), majd futtasd:
```powershell
adb install -r app-debug.apk
```

### 🔨 Fordítás Forráskódból (Gradle):
```powershell
# Debug APK fordítása
.\gradlew assembleDebug

# Egységtesztek futtatása
.\gradlew test
```
A frissen lefordított APK a következő helyen érhető el:
`app/build/outputs/apk/debug/app-debug.apk`

---

## 🧭 Használati Útmutató

1. **Első Indítás:**
   - Nyisd meg a **Child Safety** alkalmazást.
   - Állítsd be a szülői 4-számjegyű PIN kódot és válaszolj a biztonsági kérdésre (PIN elfelejtése esetére).
   - Add meg a kért "Képernyő feletti megjelenítés" jogosultságot a telefon Beállításaiban.
2. **Védelem Bekapcsolása:**
   - Válaszd ki a szülői profilt:
     - 🧸 **Young Child (3-7 év):** Maximális szigorúság, azonnali kitakarás fehérneműre, fürdőruhára és erőszakra is.
     - 🎒 **Child (8-12 év):** Kiegyensúlyozott védelem (felnőtt tartalmak, durva meztelenség szűrése).
     - 🎧 **Teenager (13-17 év):** Engedékenyebb mód (kizárólag explicit felnőtt tartalmak szűrése).
   - Koppints a **🛡️ Védelem bekapcsolása** gombra, és hagyd jóvá a rendszer felugró képernyőmegosztási figyelmeztetését.
3. **Védelem Leállítása:**
   - A védelem leállításához a képernyőn meg kell adni a korábban beállított szülői PIN kódot. PIN nélkül a gyermek nem tudja kikapcsolni a felügyeletet.

---

## 🔒 Adatvédelem és Biztonság

- **Zéró Adatgyűjtés:** Az alkalmazás nem tartalmaz analitikai modult, hálózati kommunikációs kódot vagy külső SDK-t.
- **Kizárólag Helyi Feldolgozás:** A képernyőképek kizárólag a telefon RAM memóriájában léteznek a feldolgozás idejére (néhány ezredmásodpercig), soha nem íródnak fájlba a belső tárhelyre.
- **Kriptográfiai PIN Védelem:** A szülői PIN kód SHA-256 hash formájában, sózva (salt) tárolódik az Android privát SharedPreferences tárhelyén.

---

## 📜 Licenc és Fejlesztés

Ez a projekt a **Child Safety Engine** kutatási és fejlesztési keretrendszerének része. Oktatási és szülői felügyeleti célokat szolgál, kifejezetten az eszközön futó (Edge AI) képfeldolgozás hatékonyságának maximalizálására.

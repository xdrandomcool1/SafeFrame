# SafeFrame

Helyben futó, valós idejű tartalomszűrő és szülői felügyelet Androidra.

[![Platform](https://img.shields.io/badge/Platform-Android%2010%2B%20(API%2029--34)-green.svg?style=flat)](https://developer.android.com)
[![Verzió](https://img.shields.io/badge/Verzi%C3%B3-v0.2.0-blue.svg?style=flat)](https://github.com/xdrandomcool1/SafeFrame/releases/tag/v0.2.0)
[![Nyelv](https://img.shields.io/badge/Nyelv-Kotlin%20%7C%20Jetpack%20Compose-purple.svg?style=flat)](https://kotlinlang.org)
[![AI](https://img.shields.io/badge/AI%20Motor-ONNX%20Runtime%20(YOLOv8)-orange.svg?style=flat)](https://onnxruntime.ai)
[![Adatvédelem](https://img.shields.io/badge/Adatv%C3%A9delem-100%25%20Offline-blue.svg?style=flat)](#adatvédelem)

A SafeFrame egy Androidos szülői felügyeleti háttérszolgáltatás, amit kifejezetten arra terveztünk, hogy felhő és adatgyűjtés nélkül, közvetlenül a telefonon szűrje a nem kívánt tartalmakat. A képernyőt valós időben pásztázza, és ha meztelenséget, felnőtt vagy veszélyes tartalmat lát, azonnal kitakarja a kényes részeket anélkül, hogy megakasztaná az érintéseket vagy a telefon működését.

Tesztelve: Samsung Galaxy A33 5G (Android 14, One UI 6, Exynos 1280 processzor).

---

## Mit tud a rendszer?

### 1. Valós idejű képfelismerés (NudeNet YOLOv8)
A háttérben egy 320x320 felbontásra optimalizált NudeNet modell dolgozik ONNX Runtime alatt. Képes felismerni a meztelenséget, fehérneműt, fürdőruhát és egyéb nem gyerekeknek való tartalmakat. Ha talál valamit, a képernyőre helyezett fedőréteggel (MaskPlateView) pontosan kitakarja a problémás részeket, vagy durvább esetben zárolja a képernyőt.

### 2. Nem meríti feleslegesen az akkumulátort
A folyamatos képernyőfigyelés általában hamar lemerítené a telefont, ezért több lépcsős optimalizálást kapott:
- **Változásérzékelő (ChangeDetector):** Egy nagyon gyors (0.1 ms alatti), kis felbontású összehasonlító fut le először. Ha a képernyőn nem mozdul semmi (például olvasás vagy fotónézegetés közben), az AI modell egyáltalán el sem indul. A processzorhasználat ilyenkor szinte 0%.
- **Adaptív képkockaszám:** Olvasás közben 2 FPS-re lassít, lassú mozgásnál 4 FPS-re vált, aktív görgetésnél és videózásnál pedig azonnal 10 FPS-re (100 ms-os képintervallumra) kapcsol a valós idejű követés érdekében.
- **2 szálra optimalizálva:** Az ONNX futtató fixen 2 szálra van korlátozva, hogy pontosan a telefon két erős Cortex-A78 processzormagján fusson. Nem ugrál a magok között és nem forrósítja fel a telefont.
- **Nincs memóriaszemét:** Az előre lefoglalt képpuffereknek (FrameBufferPool) köszönhetően a rendszer nem gyárt folyamatosan felesleges memóriaszemetet, így a Java szemétgyűjtője (GC) nem szaggatja be a telefont.

### 3. Inkognitó és privát mód tiltása
A böngészők inkognitó ablakai biztonsági okból (FLAG_SECURE) fekete képként jelennek meg a képernyőrögzítőnek. A SafeFrame felismeri, ha a böngésző ablaka megfeketedik, és azonnal kitesz egy zároló képernyőt egy "Vissza a kezdőképernyőre" gombbal, így a gyerek nem tudja a felügyeletet privát lapokkal megkerülni. A zárolás nem villog és nem akad össze a rendszerrel.

### 4. Szülői PIN-kód és védelem
A kezelőfelület matt üveg stílusú (glassmorphic), beépített számbillentyűzettel.
- A védelmet a gyerek nem tudja kikapcsolni; a leállításhoz kötelező megadni a 4 jegyű szülői PIN-kódot.
- Ha valaki 3-szor rossz kódot ír be, 30 másodpercre zárol a felület.
- Elfelejtett kód esetére biztonsági kérdéssel lehet feloldani a zárolást.

### 5. A képfelismerés teljesen a telefonon fut
- Egyetlen képkocka sem mentődik a telefon háttértárára, és a képszűrő semmilyen képet nem küld ki.
- Az internetre csak a párosított szülőnek szóló riasztások (lásd 10. pont), valamint a diagnosztikai naplók és crash-jelentések mennek.

### 6. Nagy sebességű görgetéskövetés és anizotróp maszkolás (v0.0.9)
- **10 FPS aktív görgetés:** Mozgás és görgetés közben a feldolgozás azonnal 10 FPS-re ugrik (100 ms-os képintervallum), ami 2,5-szer gyorsabb reakciót ad a korábbi változathoz képest.
- **Anizotróp függőleges követés:** Függőleges görgetéskor a rendszer külön toleranciával követi le a mozgást (dy < 500 px), így a fekete lap folyamatosan csúszik a kényes tartalommal együtt anélkül, hogy beragadna.
- **Megnövelt függőleges védelmi margó (55 px):** Megakadályozza a cenzúrázott részek kibukkanását gyors ujjmozdulat vagy flick-scrolling közben.
- **Gyorsított takarítás (600 ms):** Ha elgörgetsz a képről, a levett fekete maszk már 600 ms alatt eltűnik a képernyőről.
- **Finomított holtsáv (8 px):** Álló képnél teljesen rezgésmentes, mozgásra azonnal reagál.
- **Teljes crash- és leállásvédelem:** Az Android 16 felületváltási hibái, valamint a képernyőzáráskori leállások elhárítva; a leállítást szigorúan a szülői PIN-kód védi.

### 8. Visszatérés a v0.0.2 villámgyors, soklapos működéséhez & Biztonsági Képernyőfelbontás (v0.1.5)
- **Kompatibilis MediaProjection Tükrözés:** Visszaállítva a biztonságos, hardverkompatibilis képernyőméretezés (`screenWidth / 2, screenHeight / 2`). Megszűnt az Android 16 / Xiaomi HyperOS fekete képernyő és a 100%-os mozgáskihagyási bug, a virtuális kijelző újra valós időben adja át a képkockákat.
- **Azonnali és Bőséges Maszkolás (mint a v0.0.2-ben):** Eltávolítva a lassító törzs-összevonás; minden érzékeny elem (mell, fenék, fürdőruha, fehérnemű) azonnal saját, határozott fekete téglalapot kap ("nagyon sok" maszk jelenik meg villámgyorsan).
- **Megbízható Állókép-Szkennelés:** A görgetés megállásakor a rendszer azonnal leellenőrzi az első éles megállt képkockát, így a mozdulatlan képek sem kerülhetik el a szűrést.
- **Megtartott Golyóálló Háttérvédelem:** A v0.1.4-ben implementált WakeLock, `START_STICKY`, `PRIORITY_MAX` értesítés és akkukímélő-mentességi felület továbbra is védi a szolgáltatást a háttérbeli leállástól.

### 9. Rögzített INT8 AI Modell & Rezgésmentes Stabilitás Megőrzése (v0.1.8)
- **Hivatalos INT8 Modellrögzítés:** A rendszer garantáltan a 3.2 MB-os `nudenet_320n_int8.onnx` modellt futtatja optimális többmagos szálkezeléssel, amely a telemetria felületen és a fejlesztői naplókban is transzparensen nyomon követhető.
- **Érintetlen, Stabil Detektálás:** A v0.1.7-ben bizonyított és megkedvelt 24 px-es mozgásholtsáv, az IoU téglalap-követés, a determinisztikus maszkrendezés és az 5 FPS alapjárat 100%-ban megőrizve, nulla ugrálással vagy rángatózással.

---

### 10. Szülői riasztások és magyar billentyűzet (v0.2.0)
- **SafeFrame billentyűzet:** saját magyar QWERTZ billentyűzet (`ö ü ó ő ú é á ű í`). Minden befejezett szónál (szóköz, írásjel, Enter, mező elhagyása) egy magyar szövegelemző megnézi az utolsó szavakat.
- **Magyar ragozás kezelése:** szótő-illesztés (`öngyilkos` → `öngyilkosságot`), igekötő-leválasztás (`megöllek`), kifejezések szóközökkel (`meg akarok halni`, `ne mondd el senkinek`), kivétellisták (`szar` ≠ `szarvas`, `öl` ≠ `ölel`), és az álcázás kezelése (`0ngyilk0s`, `h.ü.l.y.e`, `kuuuurva`). A szótár és a tesztesetek: `shared/lexicon/`.
- **Kategóriák:** önsértés, zaklatás, erőszak/fenyegetés, grooming (képkérés, titoktartás, lakcím), szexuális tartalom, drog, trágárság. Súlyosság 1–3; a szülő dönti el, melyik szinttől kér értesítést.
- **Riasztás képernyőképpel:** találatkor képernyőkép készül (akadálymentesítési szolgáltatással, vagy a futó képernyővédelemből), és a riasztás a jelölt szöveggel, a környezetével és az app nevével együtt a szülőhöz kerül.
- **Biztos kézbesítés:** a riasztás előbb a telefonon tárolódik, és addig próbálkozik, amíg a szerver nem nyugtázza (offline, újraindítás és kilőtt app után is). A szerver push értesítést (ntfy, Android + iOS) és e-mailt küld, ezeket is újrapróbálja.
- **Kijátszás elleni védelem:** ha a gyerek másik billentyűzetre vált, az akadálymentesítési szolgáltatás tovább figyeli a beírt szöveget, és a szülő azonnal riasztást kap a váltásról. Ha a telefon 60 percig nem jelentkezik, a szerver erről is szól.
- **A képszűrő is jelez:** ha a képfelismerés meztelen tartalmat takart ki, a szülő szöveges riasztást kap (képet ilyenkor szándékosan nem küldünk).
- **Szülői felület:** webapp (PWA) a riasztásokkal, képernyőképekkel, eszközállapottal és párosítással; telefonon a kezdőképernyőre tehető. Leírás: `server/README.md`.
- **Jelszómezőket soha nem elemez**, és csak a találat körüli kb. 200 karakter kerül a szülőhöz, nem a teljes beírt szöveg.

---

## Projekt felépítése

```text
SafeFrame/
├── app/
│   ├── src/main/
│   │   ├── AndroidManifest.xml              # Jogosultságok és háttérszolgáltatás leírása
│   │   ├── assets/models/
│   │   │   ├── nudenet_320n.onnx            # A valódi NudeNet YOLOv8 modell
│   │   │   ├── nudenet_320n_int8.onnx       # INT8 kvantált változat
│   │   │   └── precise_spatial_detector_int8.tflite # Tartalék modell
│   │   └── java/com/childsafety/engine/
│   │       ├── MainActivity.kt              # Főablak, engedélykérések és állapotkezelés
│   │       ├── ChildSafetyApplication.kt    # Alkalmazás inicializálása és értesítési sáv
│   │       ├── capture/                     # Képernyőrögzítés és képfeldolgozó puffer
│   │       ├── ai/                          # Változásérzékelő és az ONNX modell futtatója
│   │       ├── overlay/                     # A képernyőre rajzolt kitakarások és zárolások
│   │       ├── policy/                      # Szülői szabályok (korcsoportos profilok)
│   │       ├── security/                    # SHA-256 PIN-kód titkosítás és biztonsági kérdés
│   │       ├── metrics/                     # Teljesítmény- és késleltetésmérő
│   │       ├── keyboard/                    # SafeFrame magyar billentyűzet (InputMethodService)
│   │       ├── textguard/                   # Magyar szövegnormalizáló és veszélyfelismerő motor
│   │       ├── accessibility/               # Képernyőkép + tartalék szövegfigyelés
│   │       ├── parent/                      # Párosítás, riasztási sor, feltöltés, heartbeat
│   │       └── ui/                          # Jetpack Compose kezelőfelület
├── shared/lexicon/                          # Közös magyar szótár + tesztesetek (Android, iOS)
├── server/                                  # Szülői szerver (FastAPI) + szülői webapp (PWA)
├── models/                                  # Modellképző és konvertáló szkriptek
├── build.gradle.kts                         # Projekt szintű Gradle konfiguráció
├── settings.gradle.kts                      # Gradle modulok
├── gradle.properties                        # Memória- és fordítási beállítások
├── .gitignore                               # Verziókövetésből kizárt fájlok
└── README.md
```

---

## Rendszerkövetelmények

- **Telefon:** Android 10 (API 29) vagy újabb, ARM64 processzorral.
- **Fejlesztéshez:** Android Studio, JDK 17, Android SDK API 34.
- **Szükséges engedélyek a telefonon:**
  1. *Megjelenítés más alkalmazások felett* (a kitakaráshoz szükséges).
  2. *Képernyőfelvétel engedélyezése* (MediaProjection rendszerüzenet indításkor).
  3. *Értesítések engedélyezése* (hogy a rendszer ne lője le a háttérszolgáltatást).
  4. *SafeFrame billentyűzet* engedélyezése és kiválasztása (szülői riasztásokhoz).
  5. *Akadálymentesítés → SafeFrame szülői felügyelet* (képernyőkép a riasztásokhoz; Android 13+ esetén előbb: Alkalmazásinfó → ⋮ → „Korlátozott beállítások engedélyezése”).
- **Szülői szerver:** a `server/` mappa (Docker vagy Python 3.10+), lásd `server/README.md`.

---

## Milyen eszközökön érdemes használni?

A SafeFrame közvetlenül a telefon processzorán futtatja a neurális hálót, így az akkumulátor és a sebesség szempontjából fontos a megfelelő hardver:

### Kifejezetten ajánlott (ideális választás):
- **Modern közép- és felsőkategóriás telefonok:** Olyan 8 magos ARM64 processzorral szerelt készülékek, amelyekben legalább 2 darab erős mag (Cortex-A76, A77, A78 vagy újabb) dolgozik.
  - **Samsung:** Galaxy A33 5G, A34, A35, A53, A54, A55, valamint az összes Galaxy S szériás modell (S20-tól felfelé).
  - **Xiaomi / Redmi / POCO:** Redmi Note 11 Pro, 12 Pro, 13 Pro, POCO X5, X6 széria vagy erősebb.
  - **Google Pixel:** Pixel 6, 7, 8 vagy újabb készülékek (a Tensor chipek kifejezetten gyorsak).
  - **Gyakori processzorok:** Samsung Exynos 1280/1380/1480, Snapdragon 778G, 7-es és 8-as széria, MediaTek Dimensity 7050 és újabbak.
- **Memória (RAM):** Legalább 4 GB (ajánlott: 6 GB vagy 8 GB), hogy az Android memóriakezelője ne állítsa le a háttérszolgáltatást nagyobb alkalmazások futtatásakor sem.

### Nem ajánlott (nagyon olcsó, belépőszintű telefonok):
- **2-3 GB RAM-mal szerelt alapmodellek:** Például Galaxy A03, A04, A05, vagy régebbi MediaTek Helio A22 / G25 / G35 chipes eszközök, amelyekben kizárólag gyengébb kis magok (Cortex-A53 / A55) találhatók.
- **Miért?** Ezeken a gyenge chipeken a képfelismerő modell futása képkockánként 120-180 ms-ig is eltart, ami érezhető lassulást okozhat a használatban, ráadásul az Android szigorú memóriatisztítója (Low Memory Killer) hamar bezárhatja a háttérszolgáltatást.


## Használat

1. **Első indításkor:**
   - Nyisd meg a SafeFrame appot.
   - Állíts be egy 4 jegyű szülői PIN-kódot és mentsd el a helyreállító kódot.
   - Add meg a "Megjelenítés más alkalmazások felett" engedélyt, amikor a telefon kéri.

2. **Védelem indítása:**
   - A rendszer **egységes Szigorú védelem** beállítással működik: minden kényes, felnőtt és meztelenségi tartalmat 100%-os átlátszatlan tömör fekete ablakkal fed le (zéró átlátszóság), bőséges ráhagyással a teljes téma blokkolására.
   - Nyomj a **Védelem bekapcsolása** gombra, majd a felugró rendszerablakban hagyd jóvá a képernyőmegosztást.

3. **Védelem leállítása:**
   - Nyisd meg az appot és nyomj a leállításra. A felugró számbillentyűzeten írd be a szülői PIN-kódot. Enélkül a felügyelet aktív marad.

4. **Szülői riasztások beállítása:**
   - Szülő: a szülői webappban regisztrál, majd *Eszközök → Új eszköz párosítása* → kap egy 8 jegyű kódot.
   - Gyermek telefonján: SafeFrame → lakat fül → *Szülői értesítések* → szervercím + kód → **Párosítás**.
   - Ugyanitt a lista végigvezet: billentyűzet engedélyezése és kiválasztása, akadálymentesítés bekapcsolása.
   - Szülő: *Értesítések* fül → ntfy app feliratkozás és/vagy e-mail, majd **Teszt értesítés küldése**.
   - A leválasztáshoz szülői PIN kell.

---

## Adatvédelem

- **Szülői riasztások:** csak párosítás után, és csak a szülő saját szerverére mennek: a jelölt kifejezés, kb. 200 karakteres környezete, az app neve és egy képernyőkép. Jelszómezőket a billentyűzet és az akadálymentesítési szolgáltatás sem olvas. A push értesítés csak a kategóriát tartalmazza; a részletek bejelentkezés után láthatók, és 30 nap után törlődnek.
- **Képszűrő:** a rögzített képkockák csak addig léteznek a telefon memóriájában, amíg a modell átnézi őket. Meztelen tartalomról a szülő csak szöveges jelzést kap, képet nem.
- **Diagnosztika:** a `[METRIC]` naplósorok és a crash-jelentések a fejlesztői naplószerverre (`safeframe.xdrandom.me`) kerülnek.
- **Átláthatóság:** a billentyűzet felső sávja mindig jelzi, hogy SafeFrame védett billentyűzet fut.
- **Biztonságos PIN:** A szülői PIN-kód nem szövegként, hanem sózott SHA-256 hash formájában van eltárolva az Android védett tárolójában.

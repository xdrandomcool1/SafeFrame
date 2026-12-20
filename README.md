# SafeFrame

**Szülői felügyelet, amely megvédi a gyereket – nem kémkedik utáána.**

[![Aktuális kiadás](https://img.shields.io/badge/Release-4.0.2-2E7D32.svg?style=flat)](https://github.com/xdrandomcool1/SafeFrame/releases/tag/v4.0.2)
[![Android](https://img.shields.io/badge/Android-4.0.2%20%2F%20109-3DDC84.svg?style=flat)](#aktuális-verziók-és-letöltés)
[![iOS](https://img.shields.io/badge/iPhone%20szülő-4.0.2%20%2F%2020-007AFF.svg?style=flat)](#aktuális-verziók-és-letöltés)
[![Ellenőrzések](https://img.shields.io/badge/Tesztek%20%2B%20route%20check-1387-brightgreen.svg?style=flat)](#ellenőrzési-mátrix)
[![Adatvédelem](https://img.shields.io/badge/Képernyő%20%2B%20gépelés-helyben%20feldolgozva-6A3DAA.svg?style=flat)](#adatvédelem-és-biztonság)
[![Natív motor](https://img.shields.io/badge/Natív%20motor-Rust-B7410E.svg?style=flat)](#natív-rust-motor-és-korábbi-mikrobenchmark)

A SafeFrame a **gyerek telefonján futó mesterséges intelligenciával** ismeri fel és takarja el valós időben a felnőtt tartalmat. Emellett képernyőidő-keretet, idő- és szünetkéréseket, tartalommentes biztonsági jelzéseket, többcsatornás Android SOS-riasztást és kifejezetten engedélyezett helymegosztást ad.

A szülői felület **Androidon és iPhone-on is ugyanazt a három fület** használja: **Ma · Térkép · Beállítások**. Wear OS kísérőapp, kezdőképernyős widgetek és értesítési műveletek egészítik ki.

> **Adatvédelmi alapelv:** a képernyő képe és a billentyűzet által elemzett begépelt szöveg helyben marad. A szülő a billentyűzetes kockázatoknál csak kategóriát, időpontot és súlyosságot kap. A családi kérések, beállítások és jelzések végponttól végpontig titkosítva utaznak; a helymegosztás külön, explicit funkció.

## A 4.0.2 számokban

| Mutató | Érték |
|---|---:|
| Egységes szülői navigáció Androidon és iOS-en | **3 fül** |
| Android / Wear OS / iOS build | **109 / 1109 / 20** |
| Automatizált tesztek + statikus route-ellenőrzések | **1 387** |
| Ebből sikeres / skip / hiba | **1 384 / 3 / 0** |
| Android app + core tesztek | **704 + 275** |
| SafeFrameParentKit iOS-tesztek | **231/231** |
| Rust / Python / iOS route-ellenőrzések | **7 / 78 / 92** |
| Nyilvános Android-csomagok | **3 APK + 1 SHA256SUMS** |
| A `v4.0.2` tag változásai a 3.7.13-hoz (`9f218e5`) képest | **180 fájl, +26 569 / −1 074 sor** |
| 4.0.2-ben módosított modell, detektálási küszöb vagy maszkolási szabály | **0** |
| Alapértelmezetten bekapcsolt kísérleti Protection2 / steady plate / PlateArt funkció | **0** |

**Mit jelent a 1 387?** A lenti mátrixban felsorolt unit-, integrációs és statikus route-ellenőrzések összege. Nem fizikai telefonos canary és nem valós SOS-kézbesítési mérés; ezeket a korlátokat külön, őszintén felsoroljuk.

## Miért más a SafeFrame?

| Terület | SafeFrame-megközelítés | Konkrét szám / garancia |
|---|---|---|
| Képernyővédelem | On-device ONNX-modell és natív Rust/Kotlin feldolgozás | **320×320**, FP32, **11 régió**, **2 lane** |
| Képkocka-ütemezés | Mozgáshoz és álló képernyőhöz igazodó analiza | **15 / 10 / 4 FPS** |
| Adatvédelem | A képernyőkép és a gépelés elemzése helyben történik | **0 képernyőkép a relén** |
| Családi üzenetek | Végponttól végpontig titkosított protokoll, vak relé | **X25519 · Ed25519 · ChaCha20-Poly1305** |
| Android SOS | Többcsatornás riasztás Ne zavarjanak módban is, azonnali stop | **5 mp · 3 audio-stream** |
| Több gyerek | Külön család és titkosítási kulcs gyerekenként | legfeljebb **8 gyerek/szülői telefon** |
| Használhatóság | Figyelemre rendezett Ma oldal és térkép-központú SOS | **3 fül**, régi deep linkek megőrizve |
| Platformok | Gyerek és szülő Androidon, szülő iPhone-on, kísérő Wear OS-en | **Android 10+ · iOS 26 · Wear OS 3+** |

## Aktuális verziók és letöltés

| Komponens | Verzió | Build / versionCode | Részletek |
|---|---:|---:|---|
| Android gyerek + szülő | **4.0.2** | **109** | [Changelog](docs/changelogs/android/v4.0.2.md) |
| Wear OS | **4.0.2** | **1109** | `1000 + 109` |
| SafeFrame Szülő iPhone | **4.0.2** | **20** | [Changelog](docs/changelogs/ios-parent/v4.0.2.md) |
| Vak relé forráskódja | **1.19.0** | – | A telepített relay SOS2-szerepkörét valós üzenettel még ellenőrizni kell |

### Nyilvános 4.0.2-csomagok

| Fájl | Méret | Mire való |
|---|---:|---|
| [**SafeFrame-v4.0.2-universal.apk**](https://github.com/xdrandomcool1/SafeFrame/releases/download/v4.0.2/SafeFrame-v4.0.2-universal.apk) | 101 889 006 byte · 101,89 MB · 97,17 MiB | Általános letöltés: arm64 + armv7 + x86_64 |
| [**SafeFrame-v4.0.2.apk**](https://github.com/xdrandomcool1/SafeFrame/releases/download/v4.0.2/SafeFrame-v4.0.2.apk) | 69 631 640 byte · 69,63 MB · 66,41 MiB | Arm-only csomag a telefonos önfrissítéshez |
| [**SafeFrame-Wear-v4.0.2.apk**](https://github.com/xdrandomcool1/SafeFrame/releases/download/v4.0.2/SafeFrame-Wear-v4.0.2.apk) | 4 002 490 byte · 4,00 MB · 3,82 MiB | Wear OS-kísérőapp |
| [**SafeFrame-v4.0.2-SHA256SUMS.txt**](https://github.com/xdrandomcool1/SafeFrame/releases/download/v4.0.2/SafeFrame-v4.0.2-SHA256SUMS.txt) | 276 byte | A fenti fájlok ellenőrzőösszegei |

```text
ef9cb4dc884210893415ecaac29a09ff1c389bb18a81fe6f722e81d0acfa31b5  SafeFrame-v4.0.2.apk
88f37125164ea75591517edb615d7faae5ec9b5c5f90678bb5d7a1b9674d0739  SafeFrame-v4.0.2-universal.apk
7fc78330aec01a448b8b9fc991153ffab88d38a159d2bae4d04837abc2b6b724  SafeFrame-Wear-v4.0.2.apk
```

A GitHub által a feltöltött assetekre számolt SHA-256 értékek is egyeznek a fenti értékekkel. A debug APK és a nyilvános iOS IPA szándékosan nem része a release-nek.

**Frissítés és aláírás:** a 4.0.2 release/universal/Wear csomagjai ugyanazzal a **SafeFrame 2, v3 + lineage** aláírással készültek, mint a 3.7.13. A 3.7.4 óta új kulcskészlet érvényes; ennél régebbi telepítésről újratelepítés és újrapárosítás szükséges. A [safeframe.csg.technology](https://safeframe.csg.technology) weboldal és demó elérhető, de **ezt a GitHub-release-t admin-paneles weboldal-publikálás vagy relay-deploy nem kísérte**.

## Mit hoz a 4.0.2?

### 1. Három fül, kevesebb keresgélés

- A szülői Android és iOS felület pontosan **Ma · Térkép · Beállítások** felépítésű.
- A Korlátok, az AI-képernyővédelem és a Mindig engedélyezett alkalmazások a **Beállítások → Szabályok** alatt érhetők el.
- A korábbi widget-, értesítési, gyorsparancs- és deep-link útvonalak továbbra is érvényesek; a SOS2-útvonalak ehhez additívan csatlakoznak.
- Az Android Beállítások oldala **5 tematikus csoportra + 1 összecsukható Haladó csoportra** rendeződik; a meglévő műveletek megmaradtak.

### 2. A Ma oldal először a fontosat mutatja

1. Aktív SOS és nyitott kérések.
2. Védelem-, offline- és gyerekoldali figyelmeztetések.
3. Egy napi összefoglaló hős, legfeljebb **2 chip**pel.
4. **3 legfrissebb jelzés**, egy teljes lista útvonallal.
5. Egy kompakt gyorsművelet-sor.

A heti jelentés, a check-in előzmények és a leghasználtabb alkalmazások részletei a napi összefoglaló oldalra kerültek; nem veszett el adat. A kérés-jóváhagyás, a szünet és a szülői PIN útja változatlan.

### 3. Térkép-központú hely és SOS

- Androidon **380 dp** magas térképes hős; név, mozgás és sebesség egy overlay pillben.
- Egy kompakt alsó kártya: őszinte frissesség, elavult adat figyelmeztetése, pontosság és aktuális mentett hely.
- Egy elsődleges **Útvonal** művelet; a mentett helyek egy összecsukható sor mögött.
- SOS-nél a térkép a jelzés **saját, validált és perzisztált pozícióját** részesíti előnyben; egy régi SOS-pont nem írja felül csendben az újabb aktuális helyet.
- **Androidon** az SOS **30 percig** marad figyelmi és map-focus elem. **iOS-en az SOS-kártya 60 percig** látszik; a már megnyitott térkép-fókusz ezután is megmarad, amíg a felhasználó vagy egy navigációs út törli.
- SOS-fókusz alatt új geofence nem menthető. Máskor a helymentés azt a pontot rögzíti, amelyet a felhasználó a dialógus megnyitásakor látott.
- Az Android SOS-értesítésen a felesleges külön Térkép akció megszűnt: **Leállítás + Útvonal** maradt, a tartalom érintése továbbra is a térképre visz.

### 4. SOS 2.0 és protokoll-megerősítés

A SOS 2.0 **7 additív wire-típust** használ: `sos_incident`, `sos_response`, `sos_primary`, `sos_location`, `sos_chat`, `sos_resolve`, `sos_primary_accept`. Közös esemény, válaszok, elsődleges segítő jelentkezése, quick reply és incidensenkénti, lejáró helymegosztás érhető el.

A helymegosztási **TTL fixenkénti érvényesség, nem a teljes megosztási munkamenet hossza**: Android minden új fixet **10 perces** TTL-lel küldhet aktív incidens és fennálló opt-in mellett, iOS egy foreground fixet küld **30 perces** TTL-lel, automatikus frissítés nélkül; a protokollmaximum fixenként **1 óra**.

Az Android **SOS2 flow foreground helyengedélyt kér, háttérengedélyt nem**. Háttérmegosztás csak meglévő felhasználói háttérengedéllyel működik; az app külön gyerek-helyfunkciója kérhet ilyen engedélyt. Resolve vagy opt-out után új fix nem megy ki.

A 4.0.2 a meglévő legacy wire body-kat nem változtatja meg, viszont szigorítja az ellenőrzést:

- a `sos_resolve` csak akkor fogadható el, ha a hitelesített feladó megegyezik az incidens létrehozójával;
- a szabad szöveges SOS-chat **childCaps-only**, alapértelmezetten kikapcsolt; a gyorsválaszok mindig működnek;
- engedélyezett szabad szöveg esetén a limit **280 karakter**, egy sorra tisztítva;
- a `sos_incident` adoptionje szülői fogadóhoz kötött, a CHILD-role `sos_chat` feladója pedig csak a saját incidenséhez csatlakozhat;
- a régi `location` + `signal` dual-send és az **5 másodperces** Android-riasztás megmarad.

> **Éles SOS2 előtt:** a telepített relay member soraiban valós üzeneten ellenőrizni kell a **PARENT/CHILD** szerepköröket. Ismeretlen szerepkörnél az új típusok szándékosan fail-closed módon eldobódnak. Ezt a GitHub-release önmagában nem igazolja.

### 5. Kísérleti funkciók kikapcsolva

A **Protection 2.0**, a **steady plate** és a **PlateArt** lokális/teszt-only flag mögött van, alapértelmezetten **OFF**, és távolról nem kapcsolható be. Élesben a korábbi plate-viselkedés érvényes: szigorú **1,5 mp** shifted-box lejárat, **6 mp** videoOk-hoz kötött videó-hold és fekete takarólapok. A `DebounceFilter` mutable `data class` okozta hash-set hibájának javítása aktív marad.

## Adatvédelem és biztonság

| Adat / művelet | Hol történik? | Mit kap a szülő vagy a relé? |
|---|---|---|
| Képernyőkép és AI-elemzés | A gyerek telefonján | A képernyőkép nem kerül a relére |
| Billentyűzetes kockázatelemzés | Helyben, a SafeFrame billentyűzetben | Kategória, időpont, súlyosság; a begépelt szöveg nem |
| Családi beállítások, kérések, jelzések | Titkosított kliens–kliens üzenet | E2E-titkosított metaadat és művelet; a relé kulcsot nem kap |
| Helyadat | Csak a helyfunkció és az explicit SOS-helymegosztás során | Titkosított, latest-only pozíció. SOS2: incidensenkénti opt-in; Android SOS2 háttérmód meglévő felhasználói háttérengedéllyel, iOS egyszeri foreground fix |
| Android gyerek diagnosztika | Mindig bekapcsolt, metadata-only telemetria | Nincs pixel, screenshot, begépelt szöveg vagy képernyőtartalom |
| Harmadik féltől származó reklám/követés | Nincs | Nincs hirdetési vagy harmadik féltől származó analitikai SDK |

A protokoll **X25519**, **Ed25519**, **ChaCha20-Poly1305**, HKDF és PBKDF2 alapműveleteket használ. A párosítás QR- és családi PIN-alapú; a Google-fiók opcionális, szülői oldali mentési lehetőség. Részletek: [docs/PRIVACY.md](docs/PRIVACY.md), [docs/PAIRING_PROTOCOL.md](docs/PAIRING_PROTOCOL.md).

## SOS- és családi limitek számokban

| Funkció | Aktuális érték |
|---|---:|
| Android szülői SOS-riasztás | **5 mp** |
| Egyidejű audio-streamek Androidon | **3** (`USAGE_ALARM`, `USAGE_MEDIA`, `USAGE_NOTIFICATION`) |
| SOS widget újraküldési cooldown | **5 mp** |
| Gyerek SOS-hez használt last-known pozíció maximális kora | **15 perc** |
| Térkép stale jelzése Androidon és iOS-en | **15 perc** |
| Android SOS-értesítés térképének maximális hely-kora | **30 perc** |
| Android SOS figyelmi/map-focus ablaka | **30 perc** |
| iOS SOS-kártya ablaka | **60 perc** |
| iOS megnyitott SOS map focus | kézi vagy navigációs törlésig megmarad |
| SOS2 szülői helymegosztás fixenkénti TTL | **Android 10 perc/új fix · iOS 30 perc/egyszeri foreground fix** · protokollmaximum **1 óra** |
| Android SOS2 fixküldés | **30 mp** fixkérés · legfeljebb **1 / 20 mp** · SOS2 háttér meglévő felhasználói engedéllyel |
| Check-in küldési gyakoriság | legfeljebb **1 / 60 mp** |
| Megőrzött check-in elemek | **20** |
| Válasz-megjegyzés | legfeljebb **80 karakter** |
| SOS szabad szöveg, ha egyszer engedélyezik | legfeljebb **280 karakter**, default OFF |
| Gyerekek szülői telefononként | legfeljebb **8**, külön kulccsal |

**Platformkülönbség:** az 5 mp-es, háromstream-es, DND-átütő riasztás és az azonnali Leállítás **Android szülői** funkció. Az iPhone-os szülőapp helyi értesítést és app-beli térképes SOS-nézetet ad; nem ígér Android-szintű kritikus riasztást. Az iOS Live Activities push nélkül, foregroundból indul; a jelenlegi App Group-megoldás miatt a widgetek az app megnyitását kérhetik.

## Az AI-feldolgozás számai

| Elem | Aktuális beállítás |
|---|---|
| Modell | **SafeFrame Vision**, a NudeNet 320n változatlan, átnevezett ONNX-fájlja |
| Modellformátum / méret | FP32 · **12 150 158 byte** (kb. 12,1 MB) |
| Modellbemenet | fix **320×320** |
| ONNX intra-op szálak | **2** |
| Grid scheduler | **11 régió = 3 nagy + 8 kis** |
| Párhuzamos feldolgozási lane | **2** |
| Frame rate | **10 FPS** alap · **15 FPS** mozgásnál · **4 FPS** álló képernyőn |
| Időbeli megerősítés | **2 az utolsó 3** elemzett képkockából |
| Minimális maszkolási score | **0,45** |
| Exposed class bőrszín-minimum | **70%** |
| Legacy shifted-box lejárat | **1,5 mp** |
| Legacy videó-hold | **6 mp**, videoOk-kapuzva |

A 4.0.2 **nem változtat modellt, detektálási küszöböt vagy maszkolási szabályt**. Nincs új, same-phone teljesítmény-, akku- vagy hőmérsékleti győzelem állítva. A korábbi 35–50 ms/os inference-mérések nem helyettesítik a 4.0.2 fizikai canary-jét.

## Ellenőrzési mátrix

| Ellenőrzés | Eredmény |
|---|---:|
| Android app unit tesztek – végső integrációs fa, 75 XML | **704/704**, 0 hiba |
| Android core unit tesztek – 31 XML | **275 összesen: 272 sikeres, 3 skip**, 0 hiba |
| SafeFrameParentKit `swift test` | **231/231** |
| Rust `cargo test` | **7/7** |
| Protection2 Python unit tesztek | **54/54** |
| Device-perf Python unit tesztek | **24/24** |
| iOS statikus route- és deep-link ellenőrzések | **92/92** |
| **Összesen** | **1 387: 1 384 sikeres, 3 skip, 0 hiba** |

A 4.0.2-höz kapcsolódó kiemelt Android-suite-ok: `Sos2ProtocolFixesTest` **14**, `ParentNavMappingTest` **7**, `LocationFocusLogicTest` **9**, `TodayHomeModelTest` **6**, `SteadyPlateFlagTest` **9**, `SteadyPlateTest` **14**. Az iOS `SosHardeningTests` **19** új tesztet ad.

### Build- és eszközellenőrzés

- Android APK-build: **BUILD SUCCESSFUL in 3m55s**, **187 actionable task** (87 executed, 15 from cache, 85 up-to-date).
- Release/universal/Wear: versionCode **109/109/1109**, SafeFrame 2 v3 + lineage aláírás; minden app-APK pontosan **1 ONNX-modellt** tartalmaz.
- iOS: unsigned Simulator Debug és signed Release device build is **BUILD SUCCEEDED**.
- Az univerzális APK települt és elindult `sf34` emulátoron, meglévő családi adatokkal; a Ma/Térkép/Beállítások, a Szabályok-oldalak és a SOS/hely deep linkek működtek.
- A **4.0.2 (20)** iOS-app települt a tulajdonos fizikai iPhone-jára; a telepített verzió és az appfolyamat indulása ellenőrizve.

### Még nem bizonyított – canary-szükséglet

- Valódi SOS- és SOS2-kézbesítés, relay PARENT/CHILD szerepkörök éles üzenettel.
- Valódi helymegosztás, Android-értesítések, iOS-értesítések és Live Activities.
- Fizikai Android- és Wear-mérés: akkumulátor, hőmérséklet, késleltetés.
- A target nélküli `Sos2UiTests` nem futott.
- A korábbi, analizált képkocka hiányát nem számláló fail-closed watchdog-rés továbbra is nyitott; a 4.0.2 nem állítja, hogy javította.

## Natív Rust motor és korábbi mikrobenchmark

A sebességkritikus részek a `SafeFrame-Android/rust-core` könyvtárban (`libsafeframe_native.so`) futnak JNI-n át, arm64-v8a, armeabi-v7a és x86_64 célra. Rustban van a csempecsomagolás, képváltozás- és bőrszínmérés, modellkimenet-feldolgozás, takarólap-összevonás, kripto, szövegkockázat, billentyűzet- és DNS-feldolgozás. A modell futtatása továbbra is ONNX Runtime; hiba esetén Kotlin-tartalék van.

Az alábbi **korábbi asztali mikrobenchmark** nem 4.0.2-es telefonos mérés. AMD Ryzen 5 5500, Windows 11, JDK 17, JNI-költséggel együtt, három futás mediánja:

| Művelet | Kotlin | Rust | Gyorsulás |
|---|---:|---:|---:|
| Csempe csomagolása 320×320-ra | 224,4 µs | 26,3 µs | 8,5× |
| YOLOv8 kimenet, 2100×11 | 157,5 µs | 44,9 µs | 3,5× |
| Képváltozás-érzékelő | 13,1 µs | 6,6 µs | 2,0× |
| 120 jelölt szűrése | 16,1 µs | 5,4 µs | 3,0× |
| 40 doboz összevonása | 18,0 µs | 4,3 µs | 4,2× |
| Szövegkockázat, 4 üzenet | 168,1 µs | 24,1 µs | 7,0× |
| Szótávolság | 4,9 µs | 0,89 µs | 5,5× |
| Húzásos gépelés mintavételezése | 4,1 µs | 0,94 µs | 4,4× |
| PBKDF2, 600 000 kör | 410 ms | 54 ms | 7,5× |
| ChaCha20-Poly1305 | 10,3 µs | 3,0 µs | 3,4× |
| X25519 közös titok | 133,8 µs | 83,2 µs | 1,6× |
| Ed25519 aláírás | 45,2 µs | 32,0 µs | 1,4× |
| DNS-csomag | 0,81 µs | 0,68 µs | 1,2× |

Az öt képernyőelemzési művelet együtt **429 µs Kotlin versus 88 µs Rust**, kb. **4,9×**. Ez nem teljes képkocka-idő. A gyorsulási arányok a kerekítés előtti nyers mediánokból származnak, ezért a kiírt, kerekített értékekből újraszámolva eltérés lehet – a PBKDF2 sor például **7,5×**. A kis műveletek Kotlin-oldali szórása nagy volt; a 4× alatti arányokat nagyságrendként kell kezelni. Telefonos mérési útmutató: [docs/PERFORMANCE_BENCHMARK_GUIDE.md](docs/PERFORMANCE_BENCHMARK_GUIDE.md).

## Technikai felépítés

```text
SafeFrame/
├── SafeFrame-Android/                  Kotlin + Compose + Glance + Rust JNI
│   ├── app/
│   │   ├── ai/                         Modell, detector, capture, overlay, safety rules, PerfMetrics
│   │   ├── keyboard/                   Offline billentyűzet és szövegkockázat
│   │   ├── screens/                    Gyerek/szülő UI, 3 füles navigáció, deep linkek
│   │   ├── widgets/                    SOS, időkérés, check-in és szülői feed widgetek
│   │   ├── family-and-protection/      Család, sync, SOS, értesítések, limitek, hely, PIN
│   │   ├── android-resources/          Manifest, erőforrások, SOS WAV, licencek
│   │   └── tests/                      App unit- és device-tesztek
│   ├── core/                           Közös Kotlin: AI-grid, crypto/sync, family rules, text safety
│   ├── rust-core/                      Natív Rust motor és paritástesztek
│   ├── wear/                           Wear OS-kísérőapp
│   └── gradle/                         Build és kulcsforgatásos aláírás
├── SafeFrame-Backend/                  Vak relé: Fastify + PostgreSQL + web/admin
├── SafeFrame-iOS-Parent/               SwiftUI szülőapp + SafeFrameParentKit + WidgetKit
├── tools/                              Offline eval és screenshot-eszközök
├── docs/                               Architektúra, protokollok, changelogok, test-vectorok
└── .github/                            CI workflow-k
```

További térképek: [PROJECT_MAP.md](PROJECT_MAP.md), [SafeFrame-Android/README.md](SafeFrame-Android/README.md), [SafeFrame-Backend/README.md](SafeFrame-Backend/README.md), [SafeFrame-iOS-Parent/README.md](SafeFrame-iOS-Parent/README.md), [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

## Rendszerkövetelmények

- **Android:** Android 10 vagy újabb; az AI-képernyővédelemhez legalább **8 GB RAM** és **4 magos** korszerű ARM64 processzor szükséges.
- **Wear OS:** Wear OS 3 vagy újabb, párosított telefonnal.
- **iPhone szülőapp:** **iOS 26**.

## Verseny-bemutató rövid forgatókönyve

Demó adatokkal és tesztcsaláddal, éles SOS-riasztás nélkül:

1. **Ma:** mutasd meg, hogy a figyelmet igénylő elemek kerülnek előre, utána jön egyetlen napi hős.
2. **Térkép:** egy nézetben a frissesség, pontosság, mentett hely és Útvonal; SOS-nél a jelzés saját pontja.
3. **Beállítások → Szabályok:** három fül alatt is megmarad minden korábbi beállítás és deep link.
4. **Adatvédelem:** a képernyőkép és a gépelés helyben marad; a családi üzenetek E2E-titkosítottak.
5. **Zárás számokkal:** **3 platform · 3 fül · 11 AI-régió · 5 mp Android SOS · 1 387 automatizált ellenőrzés · 0 ismert teszthiba**.

A valós SOS-t csak előre egyeztetett fizikai canary-vel szabad bemutatni; a relay szerepkör-ellenőrzése előfeltétel.

## Dokumentáció és licencek

- [4.0.2 release](https://github.com/xdrandomcool1/SafeFrame/releases/tag/v4.0.2) · [Részletes release-szöveg](docs/changelogs/v4.0.2.md)
- [Adatvédelem](docs/PRIVACY.md) · [Párosítási protokoll](docs/PAIRING_PROTOCOL.md) · [Üzemeltetés és kiadás](docs/OPERATIONS_AND_DEPLOY_GUIDE.md)
- [AI/Protection2 értékelés](docs/PROTECTION_2_EVAL.md) · [Teljesítménymérés](docs/PERFORMANCE_BENCHMARK_GUIDE.md)

A SafeFrame Vision modell a [NudeNet](https://github.com/notAI-tech/NudeNet) 320n változatlan, átnevezett példánya, **AGPL-3.0** alatt; a modellhez tartozó notice az alkalmazásban és az `assets/licenses/MODEL-NOTICE.txt` fájlban megmarad. Az Inter, Anton és JetBrains Mono betűtípusok **SIL Open Font License** alatt állnak.

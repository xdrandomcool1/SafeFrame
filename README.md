# SafeFrame

**Szülői felügyelet Androidra, amely megvédi a gyereket, de nem kémkedik utána.**

[![Verzió](https://img.shields.io/badge/Verzi%C3%B3-3.7.13-blue.svg?style=flat)](docs/changelogs/android/v3.7.13.md)
[![Platform](https://img.shields.io/badge/Platform-Android%2010%2B%20%7C%20Wear%20OS%20%7C%20iPhone%20(sz%C3%BCl%C5%91)-green.svg?style=flat)](#rendszerkövetelmények)
[![Adatvédelem](https://img.shields.io/badge/Adatv%C3%A9delem-E2E%20titkos%C3%ADtva-purple.svg?style=flat)](docs/PRIVACY.md)
[![AI](https://img.shields.io/badge/AI-a%20telefonon%20fut-orange.svg?style=flat)](#fő-funkciók)
[![Natív motor](https://img.shields.io/badge/N%C3%A1t%C3%ADv%20motor-Rust-b7410e.svg?style=flat)](#natív-rust-motor)

A SafeFrame teljes egészében a telefonon futó mesterséges intelligenciával ismeri fel és fedi el valós időben a felnőtt tartalmat a gyerek képernyőjén — böngészőben, közösségi médiában és üzenetküldőkben egyaránt. Emellett képernyőidő-keretet, idő- és szünetkéréseket, tartalommentes biztonsági jelzéseket, SOS vészjelzést és opcionális helymegosztást nyújt.

> A képernyő tartalma, az üzenetek és a begépelt szöveg soha nem hagyják el a gyerek telefonját. A szülői és a gyerek eszköz között kizárólag végponttól végpontig titkosított (ChaCha20-Poly1305) kérések, beállítások és jelzések utaznak.

## Fő funkciók

- **On-device AI képernyővédelem:** A **SafeFrame Vision** (NudeNet 320n, ONNX Runtime) és a natív Rust képfeldolgozó motor (Kotlin tartalékkal) valós időben (10–15 FPS) fekete takarólapokkal fedi el a nem megfelelő tartalmat. A bőrszín-, méret-, alak- és időbeli szűrők megelőzik a téves takarásokat; hiba esetén biztonságos irányba zár.
- **Időkeret, kérések és widgetek:** Napi és hétvégi keret, alvásidő, iskolai idő, tiltott alkalmazáskategóriák. A gyerek kezdőképernyős widgetről is kérhet plusz időt (`+15 / +30 / +60 p`) vagy küldhet SOS-t (2 koppintás → piros „Biztos?” megerősítés → 60 mp cooldown), a szülő pedig a saját görgethető widgetéből az app megnyitása nélkül kezelheti az összes kérést, riasztást és gyorsparancsot.
- **Kíméletes billentyűzet és SOS:** A SafeFrame billentyűzet helyben felismeri a zaklatást, gyanús közeledést, személyes adat kiadását, önbántást és káromkodást; a szülő csak a témát, időpontot és súlyosságot kapja meg, beszélgetési útmutatóval. SOS esetén a szülő telefonja Ne zavarjanak módban is hangosan jelez és térképes értesítést mutat.
- **Több gyerek, több platform:** Egy szülői telefonon akár 8 gyerek kezelhető külön titkosítási kulccsal. Elérhető Androidra (gyerek + szülő), iPhone-ra (`SafeFrame Szülő`, SwiftUI) és Wear OS 3+ órára is.
- **Adatvédelem alapból:** X25519 + Ed25519 + ChaCha20-Poly1305 titkosítás, fiók nélküli működés, vak relé szerver, nincs reklám, harmadik féltől származó követés vagy analitika; az Android gyerekapp saját diagnosztikai telemetriája mindig bekapcsolt, és kizárólag metaadatokat küld. Részletek: [docs/PRIVACY.md](docs/PRIVACY.md), [docs/PAIRING_PROTOCOL.md](docs/PAIRING_PROTOCOL.md).

## Aktuális verziók

- **Android:** `3.7.13` ([changelog](docs/changelogs/android/v3.7.13.md)) — a 3.7.4-től új aláírókulcs, korábbi verziókról újratelepítés és újrapárosítás szükséges.
- **iPhone (SafeFrame Szülő):** `1.7.2` ([changelog](docs/changelogs/ios-parent/v1.7.2.md))
- **Vak relé szerver:** `1.18.0` · **Wear OS:** Wear OS 3+

Letöltés és böngészős kipróbálás: [safeframe.csg.technology](https://safeframe.csg.technology) · [demó](https://safeframe.csg.technology/demo) · [GitHub Releases](https://github.com/xdrandomcool1/SafeFrame/releases)

## Natív Rust motor

A SafeFrame sebességkritikus részei a 3.5.9-es verzió óta egy natív Rust könyvtárban (`SafeFrame-Android/rust-core`, `libsafeframe_native.so`) futnak, JNI-n át hívva, arm64-v8a, armeabi-v7a és x86_64 célra fordítva. Rustban van:

- a képernyőkép csempékre bontása és a modell bemenetének csomagolása,
- a képváltozás-érzékelés és a bőrszín- és élmérés,
- a modell kimenetének feldolgozása: az átfedő jelöltek szűrése és a takarólapok összevonása,
- a titkosítás alapműveletei: X25519, Ed25519 aláírás, ChaCha20-Poly1305, HKDF és PBKDF2,
- a billentyűzet szótávolság- és húzásos gépelés számítása és a szövegkockázat-osztályozó,
- a DNS-csomagok értelmezése.

A modell futtatása továbbra is az ONNX Runtime feladata. A natív motor mindenhol opcionális és biztonságos: ha a könyvtár nem tölthető be, vagy egy hívás hibát jelez, ugyanaz a Kotlin kód fut, mint korábban. A 3.6.0 óta minden JNI belépő `catch_unwind` alatt fut, így egy Rust-hiba nem viszi le az alkalmazást. A 3.6.1 azt az esetet is kezeli, amikor mégis natív összeomlás történik: két egymás utáni ilyen összeomlás után az alkalmazás 24 órára (vagy a következő frissítésig) a natív motor nélkül, Kotlinban fut tovább. A CI minden módosításnál lefuttatja a `cargo test`-et és a `clippy -D warnings`-ot, mindhárom Android célra lefordítja a könyvtárat, és a Kotlin és a Rust kimenetét paritástesztek vetik össze (`RustParityAndSpeedBenchmarkTest`), a kriptográfiát a BouncyCastle-lel bájtra egyezően (`NativeCryptoDifferentialTest`).

### Sebesség: Kotlin és Rust

A táblázat a két utat hasonlítja össze ugyanazon a bemeneten, a JNI-hívás költségével együtt.

| Művelet | Előtte (Kotlin) | Utána (Rust) | Gyorsulás |
|---|---|---|---|
| Csempe csomagolása a modell bemenetére (320×320) | 224,4 µs | 26,3 µs | 8,5× |
| YOLOv8 kimenet feldolgozása (2100×11, bőr- és élmérés) | 157,5 µs | 44,9 µs | 3,5× |
| Képváltozás-érzékelő (képkockánként) | 13,1 µs | 6,6 µs | 2,0× |
| Átfedő jelöltek szűrése (120 jelölt) | 16,1 µs | 5,4 µs | 3,0× |
| Takarólapok összevonása (40 doboz) | 18,0 µs | 4,3 µs | 4,2× |
| Szövegkockázat-osztályozó (4 üzenet) | 168,1 µs | 24,1 µs | 7,0× |
| Billentyűzet: szótávolság | 4,9 µs | 0,89 µs | 5,5× |
| Billentyűzet: húzásos gépelés mintavételezése | 4,1 µs | 0,94 µs | 4,4× |
| Családi kulcsmentés (PBKDF2, 600 000 kör) | 410 ms | 54 ms | 7,5× |
| ChaCha20-Poly1305 titkosítás | 10,3 µs | 3,0 µs | 3,4× |
| X25519 közös titok | 133,8 µs | 83,2 µs | 1,6× |
| Ed25519 aláírás | 45,2 µs | 32,0 µs | 1,4× |
| DNS-csomag felépítése és értelmezése | 0,81 µs | 0,68 µs | 1,2× |

A képernyőelemzés öt lépésének egy-egy hívása együtt (csempe, YOLOv8 kimenet, képváltozás, szűrés, összevonás) 429 µs Kotlinban és 88 µs Rustban, vagyis kb. 4,9× gyorsabb. Ez nem teljes képkocka-idő: egy képkockán több csempe fut.

Így mértük: AMD Ryzen 5 5500, Windows 11, JDK 17, a Rust könyvtár a gépre fordítva, a JNI-hívás költségével együtt. Három külön futás mediánja. A kis műveleteknél a Kotlin-értékek futásonként akár a kétszeresére is ingadoztak (a képváltozás-érzékelő 5,7 és 13,9 µs, a jelölt-szűrés 9,6 és 18,5 µs között), ezért a 4× alatti sorokat nagyságrendnek tekintsd. A Rust-értékek többnyire stabilabbak voltak. Az Ed25519 ellenőrzés a 3.6.0 óta szándékosan a BouncyCastle-en fut (a két könyvtár szélsőséges kulcsoknál eltérhet), ezért nincs a táblázatban. A számok egy asztali x86_64 processzoron készültek, telefonon az arányok eltérhetnek. A telefonos mérés menete: [docs/PERFORMANCE_BENCHMARK_GUIDE.md](docs/PERFORMANCE_BENCHMARK_GUIDE.md).

## Technikai felépítés

A kód funkciók szerint van csoportosítva: ami egy feladathoz tartozik (például a modell, a felismerő, a képernyőrögzítés és a fekete takarás), az egy mappában van, mély csomagútvonalak nélkül.

```text
SafeFrame/
├── SafeFrame-Android/                  Kotlin + Jetpack Compose + Glance + Rust JNI
│   ├── app/
│   │   ├── ai/                         AI képernyővédelem egy helyen
│   │   │   ├── model/                  safeframe_vision_320.onnx (SafeFrame Vision ONNX modell)
│   │   │   ├── detector/               ONNX futtatókörnyezet, felismerő, csempézés, bőrszín-szűrő, takarás-memória
│   │   │   ├── screen-capture/         MediaProjection rögzítés, képkocka-puffer és ütemezés
│   │   │   ├── black-overlay/          fekete takarólapok, teljes képernyős fedés, villogásgátló
│   │   │   ├── safety-rules/           takarási döntési motor, kategóriák, távoli konfiguráció
│   │   │   └── performance/            FPS/akku mérés, szakaszidők, metrika naplózó, észlelési napló
│   │   ├── keyboard/                   SafeFrame billentyűzet és offline szótárak
│   │   │   ├── dictionaries/           hu.txt, en.txt
│   │   │   ├── emoji/                  emoji lista
│   │   │   ├── keys-and-layouts/       billentyűmodellek, találati mezők, HU/EN kiosztás
│   │   │   ├── swipe-typing/           húzásos gépelés dekóder
│   │   │   ├── typing-rules/           nagybetű, vágólap-előzmény, automatikus szóköz
│   │   │   ├── word-suggestions/       offline szóajánló és szótár-értelmező
│   │   │   └── ui/                     billentyűzet rajzolás, színek, ikonok, felugrók
│   │   ├── screens/                    Android alkalmazás képernyői és mélylink-navigáció
│   │   │   ├── child/                  gyerek „Ma” képernyő, állapotsáv, időkérés ablakok
│   │   │   ├── parent/                 szülő „Ma”, időkeretek, térkép, jelzések, döntés-főkönyv, beállítások
│   │   │   ├── setup-and-pairing/      első indítás és QR/PIN párosítás
│   │   │   ├── components/             közös UI gombok, PIN-billentyűzet, animációk
│   │   │   └── theme/                  erdős színpaletta, betűtípusok, ikonok, háttérképek
│   │   ├── widgets/                    kezdőképernyős Glance widgetek (saját mappa)
│   │   │   ├── WidgetStateAndFeed.kt   reaktív frissítés, SOS állapotgép és szülői widget-lista
│   │   │   ├── SafeFrameWidget.kt      fő 2×2 / 4×1 / 4×2 áttekintő widget és közös frissítő
│   │   │   ├── ChildSosWidget.kt       gyerek: SafeFrame – SOS (2 koppintás → „Biztos?” → 60 mp cooldown)
│   │   │   ├── ChildTimeRequestWidget.kt  gyerek: SafeFrame – Időkérés (+15 / +30 / +60 p)
│   │   │   └── ParentAlertsWidget.kt   szülő: SafeFrame Szülő – Kérések és riasztások (teljes inline kezelés)
│   │   ├── family-and-protection/      családi logika, védelem, szinkron, SOS és értesítések
│   │   │   ├── sos/                    SOS küldő, 5 mp többcsatornás lejátszó, FGS, OSM térkép-előnézet rajzoló
│   │   │   ├── notifications/          interaktív értesítések (sos_v3, kérések, jelzések), FCM push fogadó
│   │   │   ├── server-sync/            titkosított szinkron, Keystore tároló, Google mentés, szülői háttérfigyelő
│   │   │   ├── family-data/            helyi családi adatbázis, aktív gyerek választó, alkalmazáshasználat
│   │   │   ├── screen-time-limits/     időkeret-őr szolgáltatás és „Mára ennyi volt” képernyő
│   │   │   ├── dns-filter/             helyi DNS-alapú családi VPN szűrő
│   │   │   ├── location/               opcionális gyerek helyzetjelentő
│   │   │   ├── security-and-updates/   szülői PIN, eltávolításvédelem, boot/watchdog, önfrissítő
│   │   │   ├── quick-tiles/            Android gyorsbeállítási csempék (Szünet, Alvásidő, +15, SOS)
│   │   │   └── watch/                  Wear OS telefon–óra adatkapcsolati híd
│   │   ├── android-resources/          erőforrások és manifest
│   │   │   ├── AndroidManifest.xml     engedélyek, szolgáltatások, widget- és broadcast-fogadók
│   │   │   ├── assets/                 licencek (MODEL-NOTICE.txt, AGPL-3.0.txt)
│   │   │   ├── baseline-profile/       gyorsabb hidegindítási profil
│   │   │   ├── debug-res/              fejlesztői erőforrások
│   │   │   └── res/                    drawable/, drawable-nodpi/, font/, mipmap-anydpi-v26/,
│   │   │                               raw/ (sf_sos_alert.wav), values/, values-en/, xml/ (widget definíciók)
│   │   └── tests/                      egységtesztek (unit/: ai, family-and-sync, keyboard, ui) és device-benchmarks/
│   ├── core/                           közös, tiszta Kotlin modul: ai-grid/, crypto-and-sync/, family-rules/,
│   │                                   native-bridge/, text-safety/, watch-contract/, tests/
│   ├── rust-core/                      natív Rust motor (src/, tests/, examples/): képfeldolgozás, kripto,
│   │                                   szövegkockázat, billentyűzet, DNS, JNI híd
│   ├── wear/                           Wear OS kísérő alkalmazás (code/, android-resources/)
│   ├── gradle/                         Gradle wrapper, kulcsforgatásos aláírás (rotate-signing.gradle) és Rust build
│   └── tools/                          helyi fejlesztői eszközök (scroll teszt, SVG→Vector konvertáló)
├── SafeFrame-Backend/                  vak relé: TypeScript, Fastify, PostgreSQL, Docker + Cloudflare Tunnel
│   ├── src/                            api/, database/, releases/, telemetry/, notifications/
│   ├── web/                            weboldal, interaktív demó, admin kiadásfeltöltő és telemetria oldal
│   ├── drizzle/                        SQL adatbázis-migrációk
│   ├── scripts/                        szerver telepítő, deploy és tesztvektor szkriptek
│   └── test/                           backend Vitest tesztek
├── SafeFrame-iOS-Parent/               szülői iPhone alkalmazás (SwiftUI)
│   ├── App/                            Design/, Screens/, Services/
│   ├── Resources/                      betűtípusok, képek, alkalmazásikon
│   ├── SafeFrameParentKit/             közös Swift protokoll-könyvtár (code/, tests/)
│   └── xtool/                          Linux/WSL build wrapper
├── tools/                              offline AI értékelő szkriptek (eval/) és képernyőkép-eszközök (screens/)
├── docs/                               útmutatók, changelogs/ (android, backend, ios-parent), design/,
│                                       screenshots/, test-vectors/, archive/
└── .github/                            CI munkafolyamatok (workflows/) és emulátor füstteszt (scripts/)
```

Minden mappáról bővebben: [PROJECT_MAP.md](PROJECT_MAP.md), [SafeFrame-Android/README.md](SafeFrame-Android/README.md), [SafeFrame-Backend/README.md](SafeFrame-Backend/README.md), [SafeFrame-iOS-Parent/README.md](SafeFrame-iOS-Parent/README.md), [tools/README.md](tools/README.md) és [docs/README.md](docs/README.md). Részletes leírás: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md), üzemeltetés és kiadás: [docs/OPERATIONS_AND_DEPLOY_GUIDE.md](docs/OPERATIONS_AND_DEPLOY_GUIDE.md).

## Rendszerkövetelmények

- **Android:** Android 10 vagy újabb. Az AI képernyővédelemhez **legalább 8 GB RAM** és **minimum 4 magos** korszerű ARM64 processzor szükséges.
- **Wear OS:** Wear OS 3 vagy újabb, telefonnal párosítva.
- **iPhone (szülői app):** iOS 26.

## Licencek

A SafeFrame Vision modell a [NudeNet](https://github.com/notAI-tech/NudeNet) 320n modell változatlan, átnevezett példánya (**AGPL-3.0**). Az Inter, az Anton és a JetBrains Mono betűtípusok **SIL Open Font License** alatt állnak.

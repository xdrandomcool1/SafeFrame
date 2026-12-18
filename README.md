# SafeFrame

**Szülői felügyelet Androidra, amely megvédi a gyereket, de nem kémkedik utána.**

[![Verzió](https://img.shields.io/badge/Verzi%C3%B3-3.7.5-blue.svg?style=flat)](docs/changelogs/android/v3.7.5.md)
[![Platform](https://img.shields.io/badge/Platform-Android%2010%2B%20%7C%20Wear%20OS%20%7C%20iPhone%20(sz%C3%BCl%C5%91)-green.svg?style=flat)](#rendszerkövetelmények)
[![Adatvédelem](https://img.shields.io/badge/Adatv%C3%A9delem-E2E%20titkos%C3%ADtva-purple.svg?style=flat)](docs/PRIVACY.md)
[![AI](https://img.shields.io/badge/AI-a%20telefonon%20fut-orange.svg?style=flat)](#fő-funkciók)
[![Natív motor](https://img.shields.io/badge/N%C3%A1t%C3%ADv%20motor-Rust-b7410e.svg?style=flat)](#felépítés-és-tesztek)

A SafeFrame teljes egészében a telefonon futó mesterséges intelligenciával ismeri fel és fedi el valós időben a felnőtt tartalmat a gyerek képernyőjén — böngészőben, közösségi médiában és üzenetküldőkben egyaránt. Emellett képernyőidő-keretet, idő- és szünetkéréseket, tartalommentes biztonsági jelzéseket, SOS vészjelzést, közös szabályokat és opcionális helymegosztást nyújt.

> A képernyő tartalma, az üzenetek és a begépelt szöveg soha nem hagyják el a gyerek telefonját. A szülői és a gyerek eszköz között kizárólag végponttól végpontig titkosított (ChaCha20-Poly1305) kérések, beállítások és jelzések utaznak.

## Fő funkciók

- **On-device AI képernyővédelem:** A **SafeFrame Vision** (NudeNet 320n, ONNX Runtime) és a natív Rust képfeldolgozó motor (Kotlin tartalékkal) valós időben (10–15 FPS) fekete takarólapokkal fedi el a nem megfelelő tartalmat. A bőrszín-, méret-, alak- és időbeli szűrők megelőzik a téves takarásokat; hiba esetén biztonságos irányba zár.
- **Időkeret, kérések és widgetek:** Napi és hétvégi keret, alvásidő, iskolai idő, tiltott alkalmazáskategóriák. A gyerek kezdőképernyős widgetről is kérhet plusz időt (`+15 / +30 / +60 p`) vagy küldhet SOS-t (2 koppintás → piros „Biztos?” megerősítés → 60 mp cooldown), a szülő pedig a saját görgethető widgetéből az app megnyitása nélkül kezelheti az összes kérést, riasztást és gyorsparancsot.
- **Kíméletes billentyűzet és SOS:** A SafeFrame billentyűzet helyben felismeri a zaklatást, gyanús közeledést, személyes adat kiadását, önbántást és káromkodást; a szülő csak a témát, időpontot és súlyosságot kapja meg, beszélgetési útmutatóval. SOS esetén a szülő telefonja Ne zavarjanak módban is hangosan jelez és térképes értesítést mutat.
- **Több gyerek, több platform:** Egy szülői telefonon akár 8 gyerek kezelhető külön titkosítási kulccsal. Elérhető Androidra (gyerek + szülő), iPhone-ra (`SafeFrame Szülő`, SwiftUI) és Wear OS 3+ órára is.
- **Adatvédelem alapból:** X25519 + Ed25519 + ChaCha20-Poly1305 titkosítás, fiók nélküli működés, vak relé szerver, nincs reklám vagy analitika. Részletek: [docs/PRIVACY.md](docs/PRIVACY.md), [docs/PAIRING_PROTOCOL.md](docs/PAIRING_PROTOCOL.md).

## Aktuális verziók

- **Android:** `3.7.5` ([changelog](docs/changelogs/android/v3.7.5.md)) — a 3.7.4-től új aláírókulcs, korábbi verziókról újratelepítés és újrapárosítás szükséges.
- **iPhone (SafeFrame Szülő):** `1.7.1` ([changelog](docs/changelogs/ios-parent/v1.7.1.md))
- **Vak relé szerver:** `1.18.0` · **Wear OS:** Wear OS 3+

Letöltés és böngészős kipróbálás: [safeframe.csg.technology](https://safeframe.csg.technology) · [demó](https://safeframe.csg.technology/demo) · [GitHub Releases](https://github.com/xdrandomcool1/SafeFrame/releases)

## Felépítés és tesztek

```text
SafeFrame/
├── SafeFrame-Android/     Kotlin + Jetpack Compose + Glance + Rust JNI (app/, core/, rust-core/, wear/)
├── SafeFrame-Backend/     Vak relé: TypeScript, Fastify, PostgreSQL, web/
├── SafeFrame-iOS-Parent/  Szülői iPhone alkalmazás (SwiftUI + SafeFrameParentKit)
├── tools/                 Offline AI értékelő és képernyőkép szkriptek
└── docs/                  Architektúra, üzemeltetés, dizájnrendszer és changelogok
```

Bővebben: [PROJECT_MAP.md](PROJECT_MAP.md), [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md), [docs/OPERATIONS_AND_DEPLOY_GUIDE.md](docs/OPERATIONS_AND_DEPLOY_GUIDE.md).

```bash
# Tesztek
SafeFrame-Android/                        ./gradlew :core:test :app:testDebugUnitTest
SafeFrame-Android/rust-core/              cargo test --release
SafeFrame-Backend/                        npm ci && npm test
SafeFrame-iOS-Parent/SafeFrameParentKit/  swift test
```

## Fordítás forrásból

Androidhoz **JDK 17**, **Android SDK (API 34, build-tools 34.0.0)**, **NDK 26.3.11579264** és Rust kell (`aarch64-linux-android`, `armv7-linux-androideabi`, `x86_64-linux-android` célokkal):

```bash
cd SafeFrame-Android
./gradlew :app:assembleDebug -PrequireRust=true
```

A `SafeFrame-Android/local.properties` fájlban add meg az SDK útvonalát (`sdk.dir`) és opcionálisan a relé címét (`SAFEFRAME_API_BASE_URL`). `-PrequireRust=true` nélkül a natív motor helyett a Kotlin tartalék épül be. Mac build részletek: [GEMINI.md](GEMINI.md) (§2), iOS: [SafeFrame-iOS-Parent/README.md](SafeFrame-iOS-Parent/README.md).

## Rendszerkövetelmények

- **Android:** Android 10 vagy újabb. Az AI képernyővédelemhez **legalább 8 GB RAM** és **minimum 4 magos** korszerű ARM64 processzor szükséges.
- **Wear OS:** Wear OS 3 vagy újabb, telefonnal párosítva.
- **iPhone (szülői app):** iOS 26.

## Licencek

A SafeFrame Vision modell a [NudeNet](https://github.com/notAI-tech/NudeNet) 320n modell változatlan, átnevezett példánya (**AGPL-3.0**). Az Inter, az Anton és a JetBrains Mono betűtípusok **SIL Open Font License** alatt állnak.

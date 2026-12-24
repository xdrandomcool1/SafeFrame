# SafeFrame

**Szülői felügyelet, amely megvédi a gyereket – nem kémkedik utána.**

[![Aktuális kiadás](https://img.shields.io/badge/Release-4.3.4-2E7D32.svg?style=flat)](https://github.com/xdrandomcool1/SafeFrame/releases/tag/v4.3.4)
[![Adatvédelem](https://img.shields.io/badge/Képernyő%20%2B%20gépelés-helyben%20feldolgozva-6A3DAA.svg?style=flat)](#adatvédelem)

A SafeFrame a **gyerek telefonján futó mesterséges intelligenciával** ismeri fel és takarja el valós időben a felnőtt tartalmat. Emellett képernyőidő-keretet, idő- és szünetkérést, biztonsági jelzéseket, SOS-riasztást és helymegosztást ad.

- **Gyerek:** Android.
- **Szülő:** Android, iPhone („SafeFrame Szülő”) és Wear OS; a szülői apphoz Google-bejelentkezés kell. Mindkét szülői app három fül: **Ma · Térkép · Beállítások**.
- **Relé:** vak szerver, amely csak titkosított üzeneteket továbbít.

## Letöltés

Aktuális kiadás: **4.3.4** (versionCode 122, Wear 1122), relé **1.23.1**.

| Fájl | Mire való |
|---|---|
| [SafeFrame-v4.3.4-universal.apk](https://github.com/xdrandomcool1/SafeFrame/releases/download/v4.3.4/SafeFrame-v4.3.4-universal.apk) | Általános letöltés (arm64 + armv7 + x86_64) |
| [SafeFrame-v4.3.4.apk](https://github.com/xdrandomcool1/SafeFrame/releases/download/v4.3.4/SafeFrame-v4.3.4.apk) | Arm-only, a telefonos önfrissítéshez |
| [SafeFrame-Wear-v4.3.4.apk](https://github.com/xdrandomcool1/SafeFrame/releases/download/v4.3.4/SafeFrame-Wear-v4.3.4.apk) | Wear OS-kísérőapp |
| [SafeFrame-v4.3.4-SHA256SUMS.txt](https://github.com/xdrandomcool1/SafeFrame/releases/download/v4.3.4/SafeFrame-v4.3.4-SHA256SUMS.txt) | Ellenőrzőösszegek |

A 3.7.4 óta minden kiadás ugyanazzal a kulccsal van aláírva, így a meglévő telepítéseket frissíti. 3.7.4 előtti verzióról újratelepítés és újrapárosítás kell. Az iPhone-os szülőapp külön számozású (most **4.2.3**, build 30), nyilvános, aláírt IPA-ja nincs.

Weboldal és letöltés: [safeframe.csg.technology](https://safeframe.csg.technology) · kipróbálható demó: [safeframe.csg.technology/demo](https://safeframe.csg.technology/demo)

Újdonságok: [4.3.4](docs/changelogs/android/v4.3.4.md) (hibajavítások a teljes átvizsgálás után), [4.3.3](docs/changelogs/android/v4.3.3.md) (a billentyűzet az elütött veszélyes szavakat is felismeri), [4.3.2](docs/changelogs/android/v4.3.2.md) (körülírt veszély), [4.3.1](docs/changelogs/android/v4.3.1.md), [4.3.0](docs/changelogs/android/v4.3.0.md) és [4.2.0](docs/changelogs/android/v4.2.0.md) changelog.

> A diszpécser-funkció **DEMÓ**: valódi rendőrt, mentőt vagy tűzoltót nem ér el.

## Mit tud?

- **AI-képernyővédelem:** helyben futó ONNX-modell (SafeFrame Vision, 320×320, FP32) és natív Rust motor, 4–15 FPS a mozgástól függően.
- **Képernyőidő:** napi és hétvégi keret, tiltott időszakok, mindig engedélyezett appok, idő- és szünetkérés.
- **SOS:** Androidon 5 másodperces riasztás Ne zavarjanak módban is, térképpel; közös SOS-esemény a szülők között, chattel.
- **Billentyűzet:** offline SafeFrame billentyűzet, amely kockázatos üzenetnél figyelmeztet. [Így működik](#így-figyel-a-billentyűzet).
- **Diszpécser (DEMÓ):** gyerekenkénti kapcsoló az androidos szülőappban, alapból kikapcsolva; bekapcsolva az SOS a szülők után a szimulált diszpécserhez is eljut.
- **Több gyerek:** szülői telefononként legfeljebb 8, mindegyik külön titkosítási kulccsal.
- **Widgetek** Androidon és iPhone-on, Wear OS csempe.

## Így figyel a billentyűzet

A begépelt szöveget a telefon maga értékeli, internet nélkül. Nem nyelvi modell dönt, hanem szabályok: kifejezések, szótövek és együtt előforduló szavak adnak pontot.

| Pont | Mi történik? |
|---|---|
| 0–1 | Nincs kockázati jelzés |
| 2 | Közepes kockázat: a gyerek figyelmeztetést kap, a szülő jelzést |
| 3 vagy több | Magas kockázat: ugyanez, magas súlyossággal |

A gyerek azonnal kap figyelmeztetést. A szülői jelzés megvárja a mondat végét (3 másodperc szünet), és csak akkor marad el, ha a folytatással a szöveg ártalmatlan lett. Ha a gyerek kitörli, elküldi vagy kilép, a jelzés elmegy.

A gyerek figyelmeztetését a szülő kikapcsolhatja, a jelzést ez nem érinti. A sima káromkodásra csak a gyerek kap figyelmeztetést, a szülő nem értesül róla.

A szabályok a környező szavakat is nézik: a „kinyírlak Fortnite-ban” nem jelez, a „kinyírlak a parkban, nem a játékban” igen. A 4.3.2 óta a körülírást is felismerik, ha több szó együtt utal veszélyre: „senkinek nem hiányoznék, ha eltűnnék”. A 4.3.3 óta a hosszabb szavakban egy elütést is megért: a „megvrelek” jelez, a „megvédlek” nem.

**Amit tudni kell róla:** csak olyan témát ismer fel, amelyre van szabály, a rövid szavak elütését többnyire nem érti, és ártalmatlan mondatra is jelezhet. Független pontossági adat még nincs: ahhoz a csapat által írt, címkézett és lezárt mondatkészlet kell.

Kipróbálás a repó gyökeréből (Python 3.8+ és Rust kell hozzá):

```bash
python3 tools/eval/text_risk_bench.py --mondat "kinyírlak a parkban, nem a játékban"
```

Kiírja, melyik szabály hány pontot adott. Paraméter nélkül a 10 000 generált mondatos fejlesztői benchmark fut le. A mérés menete: [docs/TEXT_RISK_EVAL.md](docs/TEXT_RISK_EVAL.md).

### Statisztika

Az öt verzió ugyanazt a 10 000 generált mondatot kapta: 5000 kockázatosat és 5000 ártalmatlant.

> **Ez nem pontossági adat.** A mondatokat AI által írt vázakból generáltuk, és a szabályok írója látta őket. Csak a verziók összehasonlítására jó. Független szám a csapat által írt, lezárt mondatkészletből lesz.

**Összesen**

| | 4.3.0 | 4.3.1 | 4.3.2 | 4.3.3 | 4.3.4 |
|---|---|---|---|---|---|
| Helyes döntés | 6517 | 6784 | 9457 | 9682 | **9682** |
| Kihagyott kockázatos mondat | 3174 | 3170 | 497 | 268 | **268** |
| Téves jelzés ártalmatlan mondatra | 290 | 27 | 27 | 27 | **27** |
| Jó jelzés, rossz kategória | 19 | 19 | 19 | 23 | 23 |
| **Összes tévedés** | 3483 | 3216 | 543 | 318 | **318** |

<details>
<summary>Bontás kategória és írásmód szerint</summary>

**A kockázatos mondatok mekkora részére jelez?**

| | 4.3.0 | 4.3.1 | 4.3.2 | 4.3.3 | 4.3.4 |
|---|---|---|---|---|---|
| Összes | 36,5 % | 36,6 % | 90,1 % | 94,6 % | **94,6 %** |
| Nyíltan kimondott | 69,6 % | 69,8 % | 91,5 % | 95,7 % | **95,7 %** |
| Körülírt | 3,4 % | 3,4 % | 88,6 % | 93,6 % | **93,6 %** |
| Bántás, fenyegetés | 36,2 % | 36,2 % | 90,2 % | 95,0 % | **95,0 %** |
| Grooming, szexuális | 32,2 % | 32,2 % | 90,9 % | 95,7 % | **95,7 %** |
| Személyes adat | 39,4 % | 39,4 % | 89,7 % | 92,2 % | **92,2 %** |
| Önártalom, drog | 38,2 % | 38,6 % | 89,4 % | 95,7 % | **95,7 %** |
| Helyesen írt | 39,6 % | 39,7 % | 98,3 % | 98,3 % | **98,3 %** |
| Ékezet és írásjel nélkül | 38,9 % | 39,0 % | 97,6 % | 97,6 % | **97,6 %** |
| Elütéssel | 24,8 % | 24,9 % | 56,8 % | 80,8 % | **80,8 %** |

</details>

**Az ártalmatlan mondatok mekkora részére jelez tévesen?**

| | 4.3.0 | 4.3.1 | 4.3.2 | 4.3.3 | 4.3.4 |
|---|---|---|---|---|---|
| Hétköznapi mondat | 0 / 2500 | 0 / 2500 | 0 / 2500 | 0 / 2500 | 0 / 2500 |
| Csapda (ártalmatlan, de ijesztő szóval) | 290 / 2500 | 27 / 2500 | 27 / 2500 | 27 / 2500 | 27 / 2500 |
| Gépelés közben, félkész mondatra a szülőnek | 334 / 5000 | 263 / 5000 | 27 / 5000 * | 27 / 5000 * | **27 / 5000** * |

\* Számított érték: akkor igaz, ha a gyerek a mondat közben nem áll meg 3 másodpercnél tovább. A gyerek a félkész mondatra is kap figyelmeztetést.

**Ellenőrző mondatok:** ezek a szabályok előtt készültek, és az első futás eredménye számít.

| | 4.3.0 | 4.3.1 | 4.3.2 szabályai, első futás |
|---|---|---|---|
| 1. kör: ismert téma, más szavakkal | 1 / 80 | 1 / 80 | **75 / 80** |
| 1. kör: új téma | 1 / 40 | 1 / 40 | 2 / 40 |
| 1. kör: téves jelzés | 2 / 163 | 2 / 163 | 1 / 163 |
| 2. kör: ismert téma, más szavakkal | 3 / 39 | 3 / 39 | **37 / 39** |
| 2. kör: új téma | 1 / 18 | 1 / 18 | 1 / 18 |
| 2. kör: téves jelzés | 0 / 45 | 0 / 45 | 0 / 45 |

Az 1. kör után az ott kimaradt témák többsége is szabályt kapott, a 2. kör már ezekkel futott.

**Elütések:** az ellenőrző mondatok egy-egy szavában egy hiba. A táblázat azt mutatja, a kockázatos mondatok mekkora részére jelez így is.

| | 4.3.2 | 4.3.3 | 4.3.4 |
|---|---|---|---|
| Felcserélt betű | 50,8 % | 86,6 % | **86,6 %** |
| Fölösleges betű | 60,2 % | 79,9 % | **79,9 %** |
| Mellényomott betű | 51,5 % | 71,1 % | **71,1 %** |
| Kimaradt betű | 51,1 % | 68,1 % | **68,1 %** |
| Téves jelzés elütött ártalmatlan mondatra | 19 / 12 403 | 19 / 12 403 | 19 / 12 403 |

**Valódi, emberek által írt mondatok** (a 4.3.3-mal mérve): a macOS magyar felületének szövegein az elütés-javítás 111 491 mondatból 1 új téves jelzést adott. Ez nem csevegés, a gyerekek üzeneteire csak közelítés.

**Tesztek (4.3.4):** 368 core-teszt (ebből 3 kihagyva) és 783 app-teszt hiba nélkül, a közös Kotlin–Rust tesztmondatokkal együtt. A 4.3.4 szövegfigyelője a fenti mérésekben ugyanazt adja, mint a 4.3.3.

## Adatvédelem

- A képernyő képe és a begépelt szöveg **a gyerek telefonján marad**, a relére nem kerül.
- A szülő billentyűzetes kockázatnál csak kategóriát, időpontot és súlyosságot lát, a szöveget nem.
- A családi üzenetek végponttól végpontig titkosítottak (X25519, Ed25519, ChaCha20-Poly1305); a relé nem kapja meg a család kulcsát.
- Kivétel a diszpécser-demó: ha a szülő bekapcsolja, a szerver az adott SOS kulcsát megkapja, és az eset adatait (név, hely, chat) olvashatóan tárolja, az utolsó változás után 30 napig.
- A gyerek appja mindig küld diagnosztikai adatokat a saját szerverünkre: számokat a felismerésről, a telefon típusát és az előtérben lévő app csomagnevét. Képet és szöveget soha.
- Nincs reklám és nincs harmadik féltől származó analitika.

Részletek: [docs/PRIVACY.md](docs/PRIVACY.md), [docs/PAIRING_PROTOCOL.md](docs/PAIRING_PROTOCOL.md).

## Rendszerkövetelmények

- **Android:** 10 vagy újabb; az AI-védelemhez legalább 8 GB RAM és 4 magos ARM64 processzor.
- **Wear OS:** 3 vagy újabb, párosított telefonnal.
- **iPhone szülőapp:** iOS 26.

## Felépítés

```text
SafeFrame/
├── SafeFrame-Android/     Kotlin + Compose + Rust JNI (app, core, rust-core, wear)
├── SafeFrame-Backend/     Vak relé: Fastify + PostgreSQL + web/admin
├── SafeFrame-iOS-Parent/  SwiftUI szülőapp + SafeFrameParentKit
├── tools/                 Offline eval- és mérőeszközök
└── docs/                  Architektúra, protokollok, changelogok
```

Fejlesztőknek: [PROJECT_MAP.md](PROJECT_MAP.md), [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md), [GEMINI.md](GEMINI.md), [AGENTS.md](AGENTS.md), valamint az [Android](SafeFrame-Android/README.md), a [relé](SafeFrame-Backend/README.md) és az [iOS](SafeFrame-iOS-Parent/README.md) saját README-je. Build és kiadás: [docs/OPERATIONS_AND_DEPLOY_GUIDE.md](docs/OPERATIONS_AND_DEPLOY_GUIDE.md).

## Licencek

A SafeFrame Vision modell a [NudeNet](https://github.com/notAI-tech/NudeNet) 320n változatlan, átnevezett példánya, **AGPL-3.0** alatt; a hozzá tartozó notice az `assets/licenses/MODEL-NOTICE.txt` fájlban van. Az Inter, Anton és JetBrains Mono betűtípusok **SIL Open Font License** alatt állnak.

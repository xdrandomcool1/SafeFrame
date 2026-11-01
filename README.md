# SafeFrame

Szülői felügyelet, ami nem kémkedik: időkeret, családi megállapodás, időkérések, jelzések és a gyerek helyzete. Mindez Androidon és iPhone-on, két telefon között végponttól végpontig titkosítva.

[![Verzió](https://img.shields.io/badge/Verzi%C3%B3-1.1.0-blue.svg?style=flat)](#kiadás)
[![Platform](https://img.shields.io/badge/Platform-Android%2010%2B%20%7C%20iOS%2017%2B-green.svg?style=flat)](#rendszerkövetelmények)
[![Adatvédelem](https://img.shields.io/badge/Adatv%C3%A9delem-E2E%20titkos%C3%ADtva-purple.svg?style=flat)](docs/PRIVACY.md)

> **A tartalom soha nem hagyja el a gyerek telefonját. A családi telefonok között csak végponttól végpontig titkosított jelzések és kérések mennek.**

---

## Mit tud?

| | Gyerek telefonja | Szülő telefonja |
| --- | --- | --- |
| **Időkeret** | Napi keret, alvásidő, appkategóriák tiltása; a „Mára ennyi volt” képernyő Androidon | Beállítja a keretet, és a gyerek telefonja be is tartatja |
| **Időkérés** | „Több időt kérek”: 5–120 perc, opcionális indokkal | Értesítés „Mehet / +15 / Most nem” gombokkal; más mennyiséget is adhat |
| **Gyors gombok** | – | Szünet most, Alvásidő, +15 perc: appból, Android csempéből vagy widgetről |
| **Jelzések** | A SafeFrame billentyűzet a telefonon ismeri fel a bántást, a titkolózást, a személyes adatok kiadását és az önbántást | Csak téma, időpont és súlyosság látszik („Zaklatás · 21:40 · magas”), az üzenet szövege soha |
| **Hol van?** | A helyzet és a sebesség megosztása, ha a gyerek engedélyezte | Térkép (iOS) vagy megnyitás a térkép appban (Android), sebesség, mozgás típusa |
| **Óra** | Időgyűrű, „Több időt kérek” a forgatható koronával (Apple Watch, Wear OS) | Kérések jóváhagyása és gyors gombok az óráról; csempe és komplikáció |
| **Megállapodás** | A családi szabályok, amiket mindketten elfogadtatok | Szerkeszti és jóváhagyja |
| **Képernyővédelem** | Opcionális, csak Androidon: a NudeNet modell a telefonon fut, és kitakarja a felnőtt tartalmat | – |

A „Mit lát a SafeFrame?” oldalon a gyerek mindig megnézheti, mit lát a szülő, és mit nem.

## Felépítés

```text
SafeFrame/
├── SafeFrame-Android/   Kotlin + Compose; :app (telefon), :wear (Wear OS óra), :core (modellek, titkosítás, szinkron)
├── SafeFrame-iOS/       XcodeGen project.yml; gyerek app („SafeFrame”) és szülő app („SafeFrame Szülő”),
│                        bővítmények, watchOS, SafeFrameKit Swift csomag
├── SafeFrame-Backend/   vak relé (TypeScript, Fastify, PostgreSQL), Docker Compose + Cloudflare Tunnel
├── codemagic.yaml       ios-simulator, ios-sideload, ios-testflight, android, backend
└── docs/                ARCHITECTURE, PRIVACY, PAIRING_PROTOCOL, RUNBOOK, STORE_LISTING, DESIGN_SYSTEM
```

A relé csak titkosított borítékokat továbbít (7 nap után törli őket), és tárolja az eszközök nyilvános kulcsait. A tartalmat nem tudja elolvasni. Részletek: [ARCHITECTURE.md](docs/ARCHITECTURE.md), [PAIRING_PROTOCOL.md](docs/PAIRING_PROTOCOL.md).

## Párosítás

1. A gyerek telefonján az első beállítás végén megjelenik egy QR-kód és egy 6 jegyű kód (10 percig érvényes, egyszer használható).
2. A szülő telefonja beolvassa a kódot. Kamera nélkül a gyerek telefonján a „Link küldése/másolása”, a szülőén a „Link beillesztése” gomb is működik.
3. Mindkét telefonon ugyanaz a 4 emoji jelenik meg. Ha egyeznek, a gyerek telefonján a szülő megadja a PIN-kódját.

Párosítás nélkül egyik app sem enged tovább a párosító képernyőnél. Android és iPhone vegyesen is párosítható, mert ugyanazt a protokollt használják.

## Rendszerkövetelmények

- **Android:** 10 (API 29) vagy újabb. Képernyővédelemhez legalább 4 GB RAM és erős ARM64 magok ajánlottak (pl. Galaxy A33/A54, Pixel 6+).
- **iOS:** 17 vagy újabb. Ingyenes Apple-fiókkal sideloadolva az appzárolás (Screen Time / FamilyControls) nem érhető el, és az aláírás 7 naponta lejár.
- **Relé:** Docker-képes Linux gép (pl. Proxmox LXC) és egy Cloudflare-domain. Telepítés: [RUNBOOK.md](docs/RUNBOOK.md).

## Kiadás

| Platform | Hogyan készül | Kimenet |
| --- | --- | --- |
| Android | `cd SafeFrame-Android && ./gradlew assembleRelease` (kulcs: `keystore/`, jelszavak a `local.properties`-ben) | `SafeFrame-v1.1.0.apk` és `SafeFrame-Wear-v1.1.0.apk` a repó gyökerében és a `Z:\APKs` mappában |
| iOS (ingyenes Apple ID) | Codemagic `ios-sideload` workflow | `SafeFrame-Gyerek.ipa`, `SafeFrame-Szulo.ipa` → Sideloadly |
| iOS (fizetős fiók) | Codemagic `ios-testflight` workflow | TestFlight |
| Relé | `SafeFrame-Backend/scripts/setup-server.sh <URL>` | `https://<domain>/health` |

Androidos azonnali értesítéshez (FCM) lásd a [RUNBOOK.md](docs/RUNBOOK.md) „Enable Android push” részét; nélküle az app rendszeresen lekérdez. A relé címe build-időben kerül az appokba (`SAFEFRAME_API_BASE_URL`). Androidon a `local.properties`, Codemagicen a `safeframe_ios` változócsoport adja.

## Fejlesztés

```bash
cd SafeFrame-Android && ./gradlew testDebugUnitTest :core:test
```

```bash
cd SafeFrame-Backend && npm test
```

Az iOS tesztek a Codemagic `ios-simulator` workflow-jában futnak. A Kotlin, a Swift és a TypeScript ugyanazokat a tesztvektorokat használja (`docs/test-vectors/`).

## Adatvédelem

- Az üzenetek, a begépelt szöveg, a képernyőképek és a fotók soha nem hagyják el a gyerek telefonját.
- A családi telefonok között mozgó adatok (kérések, válaszok, jelzések, korlátok, a legutolsó helyzet) ChaCha20-Poly1305-tel vannak titkosítva, olyan kulccsal, ami csak a párosított telefonokon van meg.
- Nincs analitika, reklám vagy követő kód.
- A „Minden adat törlése” a telefonon és a relén is töröl.

Részletek: [docs/PRIVACY.md](docs/PRIVACY.md).

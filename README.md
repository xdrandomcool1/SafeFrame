# SafeFrame

Szülői felügyelet Androidra, ami nem kémkedik: **AI képernyővédelem**, ami a telefonon fut és fekete négyzettel takarja el a felnőtt tartalmat bármelyik app felett, időkeret, családi megállapodás, időkérések, jelzések és a gyerek helyzete. Egy app két szereppel: a gyerek telefonja és a szülő telefonja, végponttól végpontig titkosítva.

[![Verzió](https://img.shields.io/badge/Verzi%C3%B3-2.6.0-blue.svg?style=flat)](#kiadás)
[![Relé](https://img.shields.io/badge/Rel%C3%A9-1.5.0-blue.svg?style=flat)](#kiadás)
[![Platform](https://img.shields.io/badge/Platform-Android%2010%2B%20%7C%20Wear%20OS-green.svg?style=flat)](#rendszerkövetelmények)
[![Adatvédelem](https://img.shields.io/badge/Adatv%C3%A9delem-E2E%20titkos%C3%ADtva-purple.svg?style=flat)](docs/PRIVACY.md)

> **A tartalom soha nem hagyja el a gyerek telefonját. A családi telefonok között csak végponttól végpontig titkosított jelzések és kérések mennek.**

---

## Mit tud?

| | Gyerek telefonja | Szülő telefonja |
| --- | --- | --- |
| **AI képernyővédelem** | A NudeNet modell a telefonon nézi a képernyőt, és a felnőtt tartalmat egy átlátszatlan fekete négyzettel takarja el, más appok felett is. Kép soha nem megy ki a telefonról | Be- és kikapcsolja, kiválasztja, **mely appokat** nézze az AI (vagy mindet), és **milyen gyakran** (folyamatos, kiegyensúlyozott, takarékos, ritka). Látja, fut-e a védelem |
| **Időkeret** | Napi keret, alvásidő, appkategóriák tiltása; „Mára ennyi volt” képernyő | Beállítja a keretet, és a gyerek telefonja be is tartatja |
| **Időkérés** | „Több időt kérek”: 5–120 perc, opcionális indokkal | Értesítés „Mehet / +15 / Most nem” gombokkal; más mennyiséget is adhat |
| **Gyors gombok** | – | Szünet most, Alvásidő, +15 perc: appból, gyorsbeállítás-csempéből vagy widgetről |
| **Jelzések** | A SafeFrame billentyűzet a telefonon ismeri fel a bántást, a titkolózást, a személyes adatok kiadását és az önbántást | Csak téma, időpont és súlyosság látszik („Zaklatás · 21:40 · magas”, „Felnőtt tartalom a képernyőn · 18:05”), a tartalom soha |
| **Hol van?** | A helyzet és a sebesség megosztása, ha a gyerek engedélyezte | Térkép az appban, sebesség, mozgás típusa |
| **Óra (Wear OS)** | Időgyűrű, „Több időt kérek” a forgatható koronával | Kérések jóváhagyása és gyors gombok az óráról; csempe és komplikáció |
| **Megállapodás** | A családi szabályok, amiket mindketten elfogadtatok | Szerkeszti és jóváhagyja |

A „Mit lát a SafeFrame?” oldalon a gyerek mindig megnézheti, mit lát a szülő, és mit nem.

## AI képernyővédelem

1. A szülő telefonján: **Korlátok → AI képernyővédelem**. Bekapcsolás, gyakoriság, appok.
2. A gyerek telefonja ehhez elküldi az appjai listáját (csak a nevüket). A választás titkosítva megy vissza.
3. Az Android csak a gyerek telefonján engedi a képernyő elemzését: ott értesítés és egy kártya a „Ma” oldalon nyitja meg a rendszer ablakát („Indítás most”). Újraindítás után újra kéri.
4. A kiválasztott appokban a modell (NudeNet 320n, INT8, 320×320) a beállított gyakorisággal nézi a képernyőt, és ha felnőtt tartalmat lát, fekete négyzetet tesz rá. Más appokban semmit nem néz, és a takarás azonnal eltűnik.
5. 2.5.0-tól a takarás előtt két ellenőrzés fut: ahol a dobozban alig van bőr (póló, felső, ruha), ott nem takar; a képernyő 1%-ánál kisebb dobozra (szöveg, ikon, bélyegkép) magasabb pontszám kell. Melegedéskor (akku 38 °C fölött) a telefon két csempe helyett egyet elemez.
6. Ha a védelem használat közben leáll, a szülő jelzést kap, a gyerek telefonja pedig újra kéri az engedélyt.
7. 2.6.0-tól a takarás nem villan ki: a képernyőfelvételen a saját fekete lapunk is látszik, ezért a telefon megjegyzi a letakart dobozt, amíg a lap rajta van, és görgetéskor a lap együtt mozog a tartalommal. Kevesebb munka is jut az akkura: kisebb felvétel, a fekete sávok és a bőr nélküli (játék) képek kihagyása, változatlan csempe újrahasználása, XNNPACK, akkukímélő módban legfeljebb 1 kép/mp.

| Gyakoriság | Mit jelent |
| --- | --- |
| Folyamatos | 5 kép/mp, mozgásnál 8 (ha az akku hűvös), állóképnél 2 |
| Kiegyensúlyozott | legfeljebb 2 kép/mp |
| Takarékos | 1 kép/mp |
| Ritka | 2 másodpercenként |

Részletek: [GEMINI.md](GEMINI.md) §3 és §11, [ARCHITECTURE.md](docs/ARCHITECTURE.md).

### Hangolás és kiadás APK nélkül (2.5.0, relé 1.5.0)

- **Távoli beállítás:** a méretszabály és a bőrszűrő minimumai a relén lévő `releases/config.json`-ból jönnek (óránként, szigorú korlátok között). Az osztályküszöbök nem állíthatók távolról.
- **Canary kiadás:** egy új verzió először csak a megadott tesztelőtelefonokra megy ki, a többi telefon a stabil verzión marad.
- **Detekciós napló:** a gyerek telefonja (ha a szülő bekapcsolja) csak számokat küld a relének: osztály, pontszám, dobozméret, bőrarány, miért nem takart. Kép soha. Kiértékelés: `tools/eval/replay.py`.
- **Önfrissítés:** a telefon a reléről frissíti magát, aláírt `latest.json` alapján.

Lépésenként: [RUNBOOK.md](docs/RUNBOOK.md) („Canary release”, „Remote config”, „Detection log”).

### Újdonságok a 2.6.0-ban (relé 1.6.0, ág: `claude/festive-shannon-wlp5po`)

- **SOS** a gyerek telefonján (gomb a „Ma” oldalon és gyorsbeállítás-csempe), a szülő hangos értesítést kap a hellyel.
- **Helyek** (Otthon, Iskola): értesítés érkezéskor és távozáskor; a helyek csak a szülő telefonján vannak.
- **Iskolaidő** hétköznap, **korcsoport-presetek**, **időzített szünet** (30 perc / 1 óra), **„Még 10 / 5 perc”** figyelmeztetés.
- A szülő látja a gyerek **akkuját**, a **védelem lefedettségét** és **az elmúlt 7 napot**; vasárnap este heti összefoglaló.
- **Családbarát DNS-szűrő** (alapból ki): csak DNS-t vivő VPN, CleanBrowsing / AdGuard / Cloudflare.
- **„Tévedés volt”**: hosszú nyomás a fekete lapon (a lap marad), a detekciós naplóba kerül.
- Távoli hangolás: `confirmFrames`, `blockAreaShare` (mindkettő alapból ki).

Részletek: [GEMINI.md](GEMINI.md) §12, [docs/NIGHT_REPORT.md](docs/NIGHT_REPORT.md).

## Felépítés

```text
SafeFrame/
├── SafeFrame-Android/   Kotlin + Compose; :app (telefon, gyerek és szülő szerep), :wear (Wear OS óra),
│                        :core (modellek, titkosítás, szinkron)
├── SafeFrame-Backend/   vak relé (TypeScript, Fastify, PostgreSQL), Docker Compose + Cloudflare Tunnel
├── codemagic.yaml       android, backend
└── docs/                ARCHITECTURE, PRIVACY, PAIRING_PROTOCOL, RUNBOOK, STORE_LISTING, DESIGN_SYSTEM
```

A relé csak titkosított borítékokat továbbít (7 nap után törli őket), és tárolja az eszközök nyilvános kulcsait. A tartalmat nem tudja elolvasni. Részletek: [ARCHITECTURE.md](docs/ARCHITECTURE.md), [PAIRING_PROTOCOL.md](docs/PAIRING_PROTOCOL.md).

## Párosítás

1. A gyerek telefonján az első beállítás végén megjelenik egy QR-kód és egy 6 jegyű kód (10 percig érvényes, egyszer használható).
2. A szülő telefonja beolvassa a kódot. Kamera nélkül a gyerek telefonján a „Link küldése/másolása”, a szülőén a „Link beillesztése” gomb is működik.
3. Mindkét telefonon ugyanaz a 4 emoji jelenik meg. Ha egyeznek, a gyerek telefonján a szülő megadja a PIN-kódját.

Párosítás nélkül egyik szerep sem enged tovább a párosító képernyőnél.

## Rendszerkövetelmények

- **Android:** 10 (API 29) vagy újabb. Az AI képernyővédelemhez legalább 4 GB RAM és erős ARM64 magok ajánlottak (pl. Galaxy A33/A54, Pixel 6+).
- **Wear OS:** 3 vagy újabb, a telefonnal párosítva.
- **Relé:** Docker-képes Linux gép (pl. Proxmox LXC) és egy Cloudflare-domain. Telepítés: [RUNBOOK.md](docs/RUNBOOK.md).

## Kiadás

| Mi | Hogyan készül | Kimenet |
| --- | --- | --- |
| Android | `cd SafeFrame-Android && ./gradlew assembleRelease` (kulcs: `keystore/`, jelszavak a `local.properties`-ben) | `SafeFrame-v2.6.0.apk` és `SafeFrame-Wear-v2.0.0.apk` a repó gyökerében és (Windowson) a `Z:\APKs` mappában |
| Relé (első telepítés) | `SafeFrame-Backend/scripts/setup-server.sh <URL>` | `https://<domain>/health` |
| Relé (frissítés) | `SafeFrame-Backend/scripts/deploy-relay.sh` (mentés, health check, hiba esetén automatikus visszaállás) | `https://<domain>/health` |
| Frissítés a telefonokra | `cd SafeFrame-Android && ./gradlew publishUpdate -PupdateNotes="..."` (canary: `-Pcanary=true -PcanaryDevices=...`) | `dist/update/` → a relé `releases/` mappája |

Azonnali értesítéshez (FCM) lásd a [RUNBOOK.md](docs/RUNBOOK.md) „Enable Android push” részét; nélküle az app rendszeresen lekérdez. A relé címe build-időben kerül az appba (`SAFEFRAME_API_BASE_URL`): helyben a `local.properties`, Codemagicen a `safeframe_ios` változócsoport adja.

## Ágak és verziók

- **`main`**: a stabil állapot. Jelenleg app **2.6.0** (versionCode 54) és relé **1.6.0**. A 2.6.0 a tulajdonos jóváhagyásával került ide, telefonos próba előtt; a `v2.6.0` tag a canary-próba és a kiadás után jön. Az utolsó kiadott verzió: `v2.5.0`.
- Új munka külön ágon készül (`feature/...`, `fix/...`), és pull requesttel kerül a `main`-re, ha a telefonon is bevált.
- Minden kiadott verzió kap egy `vX.Y.Z` taget.

## Fejlesztés

```bash
cd SafeFrame-Android && ./gradlew testDebugUnitTest :core:test
```

```bash
cd SafeFrame-Backend && npm test
```

A Kotlin és a TypeScript ugyanazokat a tesztvektorokat használja (`docs/test-vectors/`).

## Adatvédelem

- Az üzenetek, a begépelt szöveg, a képernyőképek és a fotók soha nem hagyják el a gyerek telefonját. Az AI a képkockákat csak a memóriában nézi meg.
- A családi telefonok között mozgó adatok (kérések, válaszok, jelzések, korlátok, a képernyővédelem beállítása, az appok neve, a legutolsó helyzet) ChaCha20-Poly1305-tel vannak titkosítva, olyan kulccsal, ami csak a párosított telefonokon van meg.
- Nincs analitika, reklám vagy követő kód.
- A „Minden adat törlése” a telefonon és a relén is töröl.

Részletek: [docs/PRIVACY.md](docs/PRIVACY.md).

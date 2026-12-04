# SafeFrame

Szülői felügyelet Androidra, ami nem kémkedik: **AI képernyővédelem**, ami a telefonon fut és fekete négyzettel takarja el a felnőtt tartalmat bármelyik app felett, időkeret, családi megállapodás, időkérések, jelzések és a gyerek helyzete. Egy Android app két szereppel (a gyerek telefonja és a szülő telefonja), mellette egy külön iPhone-os szülői app (SafeFrame Szülő), végponttól végpontig titkosítva. A gyerek appja csak Androidon fut.

[![Verzió](https://img.shields.io/badge/Verzi%C3%B3-3.1.0-blue.svg?style=flat)](#ágak-és-verziók)
[![iOS szülő](https://img.shields.io/badge/iOS%20sz%C3%BCl%C5%91-1.7.0-blue.svg?style=flat)](SafeFrame-iOS-Parent/README.md)
[![Relé](https://img.shields.io/badge/Rel%C3%A9-1.16.0-blue.svg?style=flat)](#ágak-és-verziók)
[![Platform](https://img.shields.io/badge/Platform-Android%2010%2B%20%7C%20Wear%20OS%20%7C%20iPhone%20(sz%C3%BCl%C5%91)-green.svg?style=flat)](#rendszerkövetelmények)
[![Adatvédelem](https://img.shields.io/badge/Adatv%C3%A9delem-E2E%20titkos%C3%ADtva-purple.svg?style=flat)](docs/PRIVACY.md)

> **A tartalom soha nem hagyja el a gyerek telefonját. A családi telefonok között csak végponttól végpontig titkosított jelzések és kérések mennek.**

**Próbáld ki telepítés nélkül:** a [safeframe.csg.technology/demo](https://safeframe.csg.technology/demo) oldalon a gyerek és a szülő telefonja a böngészőben fut, kitalált adatokkal. Ez szimuláció: a billentyűzet-ellenőrzés benne egy egyszerű szólista, nem a telefonos felismerő, és képet nem elemez. (A demó kódja a PR #19-ben van, a `main`-re még nem került be.)

---

## Mit tud?

| | Gyerek telefonja (Android) | Szülő telefonja (Android vagy iPhone) |
| --- | --- | --- |
| **AI képernyővédelem** | A SafeFrame Vision modell (NudeNet 320n alapú) a telefonon nézi a képernyőt, és a felnőtt tartalmat egy átlátszatlan fekete négyzettel takarja el, más appok felett is. Kép soha nem megy ki a telefonról | Be- és kikapcsolja, kiválasztja, **mely appokat** nézze az AI (vagy mindet), és **milyen gyakran** (folyamatos, kiegyensúlyozott, takarékos, ritka). Látja, fut-e a védelem |
| **Időkeret** | Napi keret, alvásidő, appkategóriák tiltása; „Mára ennyi volt” képernyő | Beállítja a keretet, és a gyerek telefonja be is tartatja |
| **Időkérés** | „Több időt kérek”: 5–120 perc, opcionális indokkal | Értesítés „Mehet / +15 / Most nem” gombokkal; más mennyiséget is adhat |
| **Gyors gombok** | – | Szünet most, Alvásidő, +15 perc: appból, gyorsbeállítás-csempéből vagy widgetről |
| **Jelzések** | A SafeFrame billentyűzet a telefonon, hálózat nélkül, szólistával és szabályokkal (nem AI-modellel) ismeri fel a bántást, a titkolózást (grooming), a személyes adatok kiadását és az önbántást. Küldés előtt figyelmeztet: „Átírom” vagy „Mégis elküldöm”; önbántásnál a Kék Vonal (116-111) hívása is ott van. Jelszómezőben nem néz semmit | Csak téma, időpont és súlyosság látszik („Zaklatás · 21:40 · magas”, „Felnőtt tartalom a képernyőn · 18:05”), a tartalom soha. Minden jelzésre koppintva egy rövid útmutató jön: mit jelent, mit érdemes tenni, hogyan kezdd a beszélgetést |
| **Ha nincs védelem** | – | Ha a gyerek telefonját 2 percig védelem nélkül használják (például zárolás után nem engedélyezte újra a képernyő elemzését), egy jelzés jön |
| **Hol van?** | A helyzet és a sebesség megosztása, ha a gyerek engedélyezte | Térkép az appban, sebesség, mozgás típusa |
| **Óra (Wear OS)** | Időgyűrű, „Több időt kérek” a forgatható koronával | Kérések jóváhagyása és gyors gombok az óráról; csempe és komplikáció |
| **Megállapodás** | A családi szabályok, amiket mindketten elfogadtatok | Szerkeszti és jóváhagyja |
| **Mai összefoglaló** | – | A „Ma” oldalon egy kártya: takarások, időkérések, maradék percek; amit a gyerek telefonja nem jelent, az üres marad, nem 0 |
| **Több gyerek** | Minden gyerek külön családban, saját kulccsal; a testvérek nem látják egymást | Egy szülő telefonján legfeljebb 8 gyerek, a képernyő tetején lehet váltani |
| **Mentés Google-lel** | – | Opcionális, csak a szülőé: egy visszaállító kóddal új telefonon minden gyerek visszajön |
| **Frissítés** | Az app 6 óránként, Wi-Fi-n magától frissül a reléről | Androidon ugyanígy; az iPhone-os appot kézzel kell újratelepíteni (lásd lent) |

A „Mit lát a SafeFrame?” oldalon a gyerek mindig megnézheti, mit lát a szülő, és mit nem.

## AI képernyővédelem

1. A szülő telefonján: **Korlátok → AI képernyővédelem**. Bekapcsolás, gyakoriság, appok.
2. A gyerek telefonja ehhez elküldi az appjai listáját (csak a nevüket). A választás titkosítva megy vissza.
3. Az Android csak a gyerek telefonján engedi a képernyő elemzését: ott értesítés és egy kártya a „Ma” oldalon nyitja meg a rendszer ablakát („Indítás most”). Újraindítás után újra kéri.
4. A kiválasztott appokban a modell (SafeFrame Vision: NudeNet 320n alapú, AGPL-3.0; FP32, 320×320, 2.11.0-tól minden telefonon ugyanaz) a beállított gyakorisággal nézi a képernyőt, és ha felnőtt tartalmat lát, fekete négyzetet tesz rá. Más appokban semmit nem néz, és a takarás azonnal eltűnik.
5. 2.5.0-tól a takarás előtt két ellenőrzés fut: ahol a dobozban alig van bőr (póló, felső, ruha), ott nem takar; a képernyő 1%-ánál kisebb dobozra (szöveg, ikon, bélyegkép) magasabb pontszám kell. A magas (vagy széles) képernyőt két átfedő csempében elemzi; 2.13.0-tól a két csempe párhuzamosan fut, két modell-példányon. 2.12.0 óta nincs hőmérséklet-kapu: mindig mindkét csempe fut (csak a távoli beállítás korlátozhatja egyre), az akku hőmérsékletét a „Ma” oldal és a teljesítménynapló mutatja.
6. 2.6.0-tól a gyenge találatot csak akkor takarja, ha egy korábbi képkockán is ott volt (3.1.0-tól az előző kettő közül bármelyiken, „3 kockából 2”), így egy képkockás téves riasztás nem villan fel; az erős találatot azonnal. A szülő a gyerek telefonján hiányzó használati hozzáférésről figyelmeztetést kap.
7. Ha a védelem használat közben leáll, a szülő jelzést kap, a gyerek telefonja pedig újra kéri az engedélyt.
8. 2.7.0-tól a takarásról testrészenként dönt (egy erős „has” doboz nem nyelhet el egy átfedő csupasz nemi szervet), a hosszú, vékony doboz (szövegsor, banner) nem takar, a görgetett kép is megerősíti a gyenge találatot, és ha a képernyő nagy része takarva lenne, egy teljes takarás jön. Energiatakarékos módban és alacsony akkunál nincs mozgás közbeni gyorsítás.
9. 2.8.0-tól gyorsabban indul (a modell a telefon memóriájában marad a védelem újraindításakor), kevesebbet másol (a képernyő harmadán dolgozik), a takarások összevonva legfeljebb három ablakot nyitnak, és a fekete négyzet hosszú nyomására a gyerek megnézheti, mit takart el — és jelezheti, ha tévedés volt. A szülő a „Ma” oldalon látja, hogy a védelem valóban fut-e, milyen melegen és milyen gyorsan.
10. 2.18.3-tól álló képen a fekete lap a helyén marad (a képernyőfelvétel a saját lapunkat is látja, ezért eddig lekerült és újra felvillant). 3.0.0-tól a nagy lapon hosszú nyomásra „Bezárom” és „Szólok valakinek” gomb is van, a teljes takaráson pedig a Kék Vonal száma.
11. 3.1.0-tól a bőrszűrő igazságosabb: csak az egyértelműen nem bőr színű rész számít a doboz ellen, mert a régi szűrő a legvilágosabb és a legsötétebb bőrszínen eldobta a helyes találatok egy részét (szintetikus színmintákon 29% → 2,7% téves eldobás). Mindkét 3.1.0-s változás csak több takarást adhat; a relé `config.json`-jában `{"skinRule": 1, "confirmWindow": 1}` visszaállítja a 3.0.0-s döntéseket. Valódi telefonon és valódi képeken ez még nincs mérve.

| Gyakoriság | Mit jelent |
| --- | --- |
| Folyamatos | 5 kép/mp, mozgásnál 8 (energiatakarékos módban és alacsony akkunál nem), állóképnél 2 |
| Kiegyensúlyozott | legfeljebb 2 kép/mp |
| Takarékos | 1 kép/mp |
| Ritka | 2 másodpercenként |

Részletek: [GEMINI.md](GEMINI.md) §3 és §11, [ARCHITECTURE.md](docs/ARCHITECTURE.md).

### Hangolás és kiadás APK nélkül (2.5.0, relé 1.5.0)

- **Távoli beállítás:** a méretszabály, a bőrszűrő minimumai és (2.6.0-tól) az időbeli megerősítés a relén lévő `releases/config.json`-ból jönnek (óránként, szigorú korlátok között). Appra szabva egy osztály küszöbe emelhető (pl. TikTokon a fedett mellnél), de csak felfelé, legfeljebb +0,30-cal, és a csupasz nemi szervnél soha.
- **Canary kiadás:** egy új verzió először csak a megadott tesztelőtelefonokra megy ki, a többi telefon a stabil verzión marad.
- **Detekciós napló:** a gyerek telefonja (ha a szülő bekapcsolja) csak számokat küld a relének: osztály, pontszám, dobozméret, bőrarány, miért nem takart. Kép soha. Kiértékelés: `tools/eval/replay.py`.
- **Önfrissítés:** a telefon a reléről frissíti magát, aláírt `latest.json` alapján.

Lépésenként: [RUNBOOK.md](docs/RUNBOOK.md) („Canary release”, „Remote config”, „Detection log”).

## Újdonságok a 3.1.0-ban (relé 1.16.0)

- **Igazságosabb bőrszűrő:** a takarás előtti bőrellenőrzés eddig a legvilágosabb és a legsötétebb bőrszínen (Monk-skála 1–2 és 9–10) a helyes találatok egy részét eldobta. Mostantól csak az egyértelműen nem bőr színű rész (például kék póló, ég, fű) számít a doboz ellen, és van külön teszt az árnyékban lévő sötét bőrre. Szintetikus színmintákon a téves eldobás 29%-ról 2,7%-ra csökkent, ártalmatlan képernyőkön 1200-ból 1 téves takarással több lett.
- **3 kockából 2:** a gyenge találatot az előző két elemzett képkocka bármelyike megerősítheti, így egy „van–nincs–van” határeset is takarva lesz. Egymás utáni találatnál ugyanolyan gyors, mint eddig.
- Küszöbök, modell, méret- és alakszabály változatlan. Vészkapcsoló a relén: `{"skinRule": 1, "confirmWindow": 1}` = 3.0.0. **Előbb a relé 1.16.0**, csak utána szabad ezeket a mezőket a `config.json`-ba írni. Mérés csak színmintákon és ártalmatlan képernyőkön történt, telefonon nem. Részletek: [docs/CHANGES_3.1.0.md](docs/CHANGES_3.1.0.md), [docs/CHANGES_relay_1.16.0.md](docs/CHANGES_relay_1.16.0.md)

## Újdonságok a 3.0.0-ban (iOS szülő 1.7.0)

- **Jelzés védelem nélküli használatról:** Android 15 QPR1-től a képernyőfelvétel zároláskor leáll, és csak a telefont tartó ember engedélyezheti újra. Ha a gyerek telefonját 2 percig bekapcsolt képernyővel, a kért védelem nélkül használják, a szülő egy közepes jelzést kap (leállásonként egyet), a gyerek pedig emlékeztetőt. Ehhez használati hozzáférés kell.
- **Billentyűzet:** az „OK” helyett „Átírom” és „Mégis elküldöm”; önbántásnál „Kék Vonal hívása: 116-111” (a tárcsázó nyílik meg, magától nem hív).
- **Takarás:** a nagy lapon hosszú nyomásra „Bezárom” és „Szólok valakinek”, a teljes takaráson második gomb és a Kék Vonal sora.
- **Útmutató a szülőnek:** minden jelzésre koppintva: mit jelent, 2–3 lépés, egy mondat a beszélgetés kezdéséhez. Csak a jelzés témájából készül, a tartalmat a szülő most sem látja (Android és iPhone ugyanazzal a szöveggel).
- Relé-változás nincs. A gombokat és az útmutatót valódi telefonon még nem nézték meg. Részletek: [docs/CHANGES_3.0.0.md](docs/CHANGES_3.0.0.md)

## Újdonságok a 2.19.0-ban (iOS szülő 1.6.0 és 1.6.1)

- **Mai összefoglaló** a szülő appokban: a mai jelzések súlyosság szerint, az időkérések kimenete, a megadott és a maradék percek. Amit a gyerek telefonja nem jelent, az üres marad, nem 0; a csendes nap „Nyugodt nap”.
- Állapotváltásnál egyszer lefutó mozgás, „Animációk eltávolítása” mellett 150 ms-os áttűnés; sor arról, ha a szülő telefonja épp nem éri el a relét.
- Az iOS 1.6.1 javítás: az összefoglaló számai egy vonalban, SOS-jelölés, a védelem állapota az összefoglaló oldalon. Relé-változás nincs. Részletek: [docs/CHANGES_2.19.0.md](docs/CHANGES_2.19.0.md)

## Újdonságok a 2.18.3-ban (relé 1.14.1)

- **Álló képen a fekete lap a helyén marad.** A képernyőfelvétel a saját lapunkat is látja, ezért eddig a modell a következő elemzésnél csak feketét talált, és kb. 2 másodperc múlva a lap lekerült, a tartalom egy pillanatra kilátszott, majd újra takarás jött (álló képen percenként kb. 28-szor). Mostantól a lap fent marad, amíg körülötte nem változik a kép, legfeljebb 30 másodpercig. Görgetésnél, lapozásnál és képernyőváltásnál a rendes észlelés dönt, ugyanúgy, mint eddig.
- A megerősítésre váró gyenge észlelés a következő képkockán kap második pillantást, nem 4 másodperc múlva.
- Valódi telefonon még nem volt kipróbálva. A tartás a relé `config.json`-jában a `"holdMaxMs": 0` beállítással APK nélkül kikapcsolható. Részletek: [docs/CHANGES_2.18.3.md](docs/CHANGES_2.18.3.md)

## Újdonságok a 2.18.2-ben

- **Belépés Google-lel** bekapcsolva a kiadott Android appban: a szülő a beállításokban összekötheti a családot a Google-fiókjával, és egy új telefonon a 12 karakteres visszaállító kóddal visszakapja az összes gyereket. A relé `GOOGLE_CLIENT_IDS` listája a webes és az iOS klienst is tartalmazza.
- Kódváltozás nincs a 2.18.1-hez képest, csak a build kapja meg a Google webes kliens azonosítóját. Részletek: [docs/CHANGES_2.18.2.md](docs/CHANGES_2.18.2.md)

## Újdonságok a 2.18.1-ben

- **Önfrissítés a háttérben is:** a telefon 6 óránként, Wi-Fi-n (nem mért hálózaton) és nem lemerült akkumulátorral magától megnézi a relét, és letölti, telepíti az új verziót. Nem kell hozzá megnyitni az appot.
- Ha a keresés nem sikerül (például a relé épp újraindul), az már nem számít „naprakész” válasznak: a következő megnyitáskor újra kérdez.
- A beállítások alján **Frissítés keresése** link: azonnal ellenőriz, és megmondja, ha nincs újabb.
- Relé-változás nincs. Részletek: [docs/CHANGES_2.18.1.md](docs/CHANGES_2.18.1.md)

## Újdonságok a 2.18.0-ban (iOS szülő 1.5.0, relé 1.14.0)

- Egy szülő telefonján több gyerek (legfeljebb 8): Beállítások → Gyerekek → „Gyerek hozzáadása”, a szokásos QR-kód + családi PIN + emoji párosítással. Minden gyerek külön családban van, saját kulccsal: a korlátok, a hely és a kérések csak hozzá tartoznak, a testvérek nem látják egymást. A gyerekek között a képernyő tetején lehet váltani (Androidon chipek, iPhone-on a gyerek ikonja mögötti menü). A már párosított telefon az első gyerek lesz, újrapárosítás nélkül.
- Az értesítés megmondja, melyik gyerekről szól, és a „Mehet / +15 / Most nem” annál a gyereknél válaszol.
- Google-fiókos mentés az iPhone-on is (Google SDK nélkül, csak egy azonosítót kérünk a Google-től): egy visszaállító kód minden gyereket ment, új telefonon mindegyik visszajön. A Google-belépés továbbra is opcionális, csak a szülőé.
- **A relét (1.14.0) kell előbb kitenni**; a régi relé mellett az új appok nem tesznek második gyereket az első családjába. Részletek: [docs/CHANGES_2.18.0.md](docs/CHANGES_2.18.0.md)

## Korábbi kiadások

Röviden; a részletek a `docs/CHANGES_*.md` fájlokban vannak.

- **2.17.0** (iOS szülő 1.3.0): a gyerek telefonjának szülői módjából minden szabály és beállítás átkerült a szülő appokba; a szülő látja, mit alkalmazott a gyerek telefonja, és mi vár még. [CHANGES_2.17.0.md](docs/CHANGES_2.17.0.md)
- **2.16.0 / 2.16.1:** új megjelenés a weboldal erdős stílusában, egyszer lefutó animációk (semmi nem ismétlődik, „Animációk eltávolítása” mellett a végállapot látszik); 2.16.1 egy Xiaomi-összeomlást javít. [CHANGES_2.16.0.md](docs/CHANGES_2.16.0.md), [CHANGES_2.16.1.md](docs/CHANGES_2.16.1.md)
- **2.15.0** (relé 1.11.0, iOS szülő 1.2.0): Gboard-szerű magyar billentyűzet (hálózat nélkül, a vágólap csak memóriában, a tanulás alapból ki), és egy családi PIN, amit a relé a párosításkor ellenőriz. [CHANGES_2.15.0.md](docs/CHANGES_2.15.0.md), [PAIRING_PROTOCOL.md](docs/PAIRING_PROTOCOL.md) §3a
- **2.14.0 / 2.14.1:** visszajelző mozgás (gyorscsempe, rossz PIN, másolás) és robusztussági javítások. [CHANGES_2.14.0.md](docs/CHANGES_2.14.0.md), [CHANGES_2.14.1.md](docs/CHANGES_2.14.1.md)
- **2.13.0 / 2.13.1:** a két csempe párhuzamosan fut két ONNX-sessionön (PC-n 31,5 → 17,2 ms; telefonon nincs mérve); a beragadt futás 2 s után takarva hagyva hibára fut. [CHANGES_2.13.0.md](docs/CHANGES_2.13.0.md), [CHANGES_2.13.1.md](docs/CHANGES_2.13.1.md)
- **2.12.0:** a hővédő (`ThermalGuard`) megszűnt, mindkét csempe mindig fut. [CHANGES_2.12.0.md](docs/CHANGES_2.12.0.md)
- **2.11.0:** egyetlen modell minden telefonon, a mai neve `safeframe_vision_320.onnx` (FP32, 12,1 MB, SHA-256-tal rögzítve). [CHANGES_2.11.0.md](docs/CHANGES_2.11.0.md)
- **2.10.0 / 2.10.1:** bizonyítható védelem, a családi ág beolvasztása. [CHANGES_2.10.0.md](docs/CHANGES_2.10.0.md), [CHANGES_2.10.1.md](docs/CHANGES_2.10.1.md)
- **2.9.0** (relé 1.9.0): universal APK a letöltő oldalra, és kiadás feltöltése a weboldal `/admin` oldalán. [CHANGES_2.9.0.md](docs/CHANGES_2.9.0.md)
- **2.8.0** (relé 1.8.0) és **2.7.0** (relé 1.7.0): gyorsabb indulás, összevont takarások, „mit takartam el?”, heti riport; heti képernyőidő, hétvégi keret, pihenőidő. [CHANGES_2.8.0.md](docs/CHANGES_2.8.0.md), [CHANGES_2.7.0.md](docs/CHANGES_2.7.0.md)

## Felépítés

```text
SafeFrame/
├── SafeFrame-Android/   Kotlin + Compose; :app (telefon, gyerek és szülő szerep), :wear (Wear OS óra),
│                        :core (modellek, titkosítás, szinkron)
├── SafeFrame-iOS-Parent/ SafeFrame Szülő: külön, csak szülői iPhone-app (SwiftUI) + SafeFrameParentKit
│                        (Swift csomag, ugyanaz a protokoll, mint az Android szülő szerepé)
├── SafeFrame-Backend/   vak relé (TypeScript, Fastify, PostgreSQL) és a weboldal (web/), Docker Compose
│                        + Cloudflare Tunnel
├── tools/eval/          detekciós kiértékelők (ártalmatlan képernyők, bőrszín-méltányosság, megerősítés)
├── .github/workflows/   android-check (fordítás + unit tesztek), ios-parent-ipa, ios-parent-screens
├── codemagic.yaml       android, android-checks, ios-parent, backend
└── docs/                ARCHITECTURE, PRIVACY, PAIRING_PROTOCOL, RUNBOOK, STORE_LISTING, DESIGN_SYSTEM, CHANGES_*
```

A relé csak titkosított borítékokat továbbít (7 nap után törli őket), és tárolja az eszközök nyilvános kulcsait. A tartalmat nem tudja elolvasni. Részletek: [ARCHITECTURE.md](docs/ARCHITECTURE.md), [PAIRING_PROTOCOL.md](docs/PAIRING_PROTOCOL.md).

## Párosítás

1. A gyerek telefonján a beállítás közben a szülő megadja a családi PIN-kódot (kétszer). A beállítás végén megjelenik egy QR-kód és egy 6 jegyű kód (10 percig érvényes, egyszer használható).
2. A szülő telefonja (Android vagy iPhone) beolvassa a kódot, és a szülő **ugyanazt a PIN-kódot** írja be. A relé ellenőrzi; rossz PIN-nél kiírja, hány próbálkozás maradt, 5 után a gyerek telefonja egy ideig nem kérhet új kódot. Kamera nélkül a gyerek telefonján a „Link küldése”, a szülőén a „Link beillesztése” gomb is működik.
3. Mindkét telefonon ugyanaz a 4 emoji jelenik meg. Ha egyeznek, a szülő a gyerek telefonján az „Egyezik” gombra koppint. Ezután mindkét telefonon ugyanaz a PIN van, és a későbbi PIN-csere is átmegy.
4. Elfelejtett PIN: a gyerek telefonján a párosító képernyőn „PIN-kód módosítása vagy elfelejtett PIN” → helyreállító kód → új PIN.

Párosítás nélkül egyik szerep sem enged tovább a párosító képernyőnél.

**Második gyerek:** a szülő telefonján Beállítások → Gyerekek → „Gyerek hozzáadása”, ugyanezekkel a lépésekkel a másik gyerek telefonján. Minden gyerek külön családba kerül, saját kulccsal (legfeljebb 8). Ehhez relé 1.14.0 vagy újabb kell.

**Google-mentés (opcionális, csak a szülőé):** a szülő appban a fiók összeköthető egy Google-fiókkal; új telefonon a 12 karakteres visszaállító kóddal minden gyerek visszajön. A Google csak egy azonosítót ad, a családi kulcsot a visszaállító kód zárja. A gomb csak akkor látszik, ha a build tartalmazza a kliensazonosítót, és a relé `GOOGLE_CLIENT_IDS` listája is ismeri; Androidon ehhez a Google Cloudban egy Android OAuth-kliens is kell ([RUNBOOK.md](docs/RUNBOOK.md) „Enable Google sign-in”).

## Rendszerkövetelmények

- **Android:** 10 (API 29) vagy újabb. Az AI képernyővédelemhez legalább 4 GB RAM és erős ARM64 magok ajánlottak (pl. Galaxy A33/A54, Pixel 6+).
- **Wear OS:** 3 vagy újabb, a telefonnal párosítva. Az óra app 2.15.0-n maradt (versionCode 1067).
- **iPhone (csak szülő):** iOS 26 vagy újabb. Az App Store-ban nincs: a GitHub release `SafeFrame-Parent-iOS-v<verzió>.ipa` fájlját [Sideloadly](https://sideloadly.io)-vel (vagy AltStore-ral) kell feltenni a saját Apple ID-vel. Ingyenes Apple ID-vel az aláírás 7 napig érvényes, utána újra kell telepíteni (az adatok megmaradnak). Lépésenként: [SafeFrame-iOS-Parent/README.md](SafeFrame-iOS-Parent/README.md#telepítés-ingyenes-apple-id-vel).
- **Relé:** Docker-képes Linux gép (pl. Proxmox LXC) és egy Cloudflare-domain. Telepítés: [RUNBOOK.md](docs/RUNBOOK.md).

## Kiadás

| Mi | Hogyan készül | Kimenet |
| --- | --- | --- |
| Android (önfrissítés) | `cd SafeFrame-Android && ./gradlew assembleRelease` (a kulcsok a repón kívül, utak és jelszavak a `local.properties`-ben; 2.6.0-tól kulcsrotáció, lásd [RUNBOOK.md](docs/RUNBOOK.md) „Signing keys”) | `SafeFrame-v<verzió>.apk` (csak ARM) és `SafeFrame-Wear-v<verzió>.apk` a repó gyökerében és a `Z:\APKs` mappában |
| Android (letöltő oldal) | `cd SafeFrame-Android && ./gradlew :app:assembleUniversal` | `SafeFrame-v<verzió>-universal.apk` (arm64 + armv7 + x86_64), ugyanott |
| iPhone szülő app | GitHub Actions `ios-parent-ipa.yml` (`claude/**` ágakon a `SafeFrame-iOS-Parent/` változásakor, vagy kézzel), illetve Codemagic `ios-parent`; aláíratlan IPA | artifakt: `SafeFrame-Szulo-v<verzió>.ipa`; a GitHub release-be `SafeFrame-Parent-iOS-v<verzió>.ipa` néven kerül |
| Relé (első telepítés) | `SafeFrame-Backend/scripts/setup-server.sh <URL>` | `https://<domain>/health` |
| Relé (frissítés) | `SafeFrame-Backend/scripts/deploy-relay.sh` (mentés, health check, hiba esetén automatikus visszaállás) | `https://<domain>/health` |
| Frissítés a telefonokra | [safeframe.csg.technology/admin](https://safeframe.csg.technology/admin): release APK, majd universal APK; vagy `cd SafeFrame-Android && ./gradlew publishUpdate -PupdateNotes="..."` (canary: `-Pcanary=true -PcanaryDevices=...`) | a relé `releases/` mappája (`dist/update/` a parancssori úton) |

Azonnali értesítéshez (FCM) lásd a [RUNBOOK.md](docs/RUNBOOK.md) „Enable Android push” részét; nélküle az app rendszeresen lekérdez. A relé címe build-időben kerül az appba (`SAFEFRAME_API_BASE_URL`): helyben a `local.properties`, Codemagicen a `safeframe_ios` változócsoport adja.

## Ágak és verziók

- **`main`**: app **3.1.0** (versionCode 77; a Wear 2.15.0 / 1067 maradt), iOS szülő **1.7.0** (build 10), relé **1.16.0**. A következő versionCode a 78.
- **Nyitott PR-ek a reléhez:** #18 (weboldal: GYIK, „Próbáld ki” gomb, relé 1.16.1) és #19 (a `/demo` oldal, relé 1.17.0). Élesben már egy olyan relé fut, ami a demót is tartalmazza; ezért relé-deploy csak olyan ágról menjen, amiben a `/demo` benne van, különben eltűnik a weboldalról.
- **Amit a telefonok kapnak:** a relé `latest.json`-ja dönt; az aktuális verziót, méretet és SHA-256-ot a [letöltő oldal](https://safeframe.csg.technology) mutatja. Új verzió mehet előbb canaryként a tesztelőtelefonra ([RUNBOOK.md](docs/RUNBOOK.md) „Canary release”).
- **Telefonon nem mért:** a 2.13 párhuzamos csempéinek `p90`-e, a hőmérséklet, a 2.18.3 álló képes tartása és a 3.x változások valódi telefonon. Az emulátoros vagy PC-s szám nem bizonyítja a telefonos teljesítményt.
- Új munka külön ágon készül (`feature/...`, `fix/...`), és pull requesttel kerül a `main`-re, ha a telefonon is bevált.
- Minden kiadott verzió kap egy `vX.Y.Z` taget.

## Fejlesztés

```bash
cd SafeFrame-Android && ./gradlew testDebugUnitTest :core:test
```

```bash
cd SafeFrame-Backend && npm test
```

```bash
cd SafeFrame-iOS-Parent/SafeFrameParentKit && swift test   # macOS vagy Linux, Swift 6
```

A Kotlin, a Swift és a TypeScript ugyanazokat a tesztvektorokat használja (`docs/test-vectors/`). Ha a `sync/FamilyActions.kt` egy üzenettörzse változik, a SafeFrameParentKit `WireCodec`-jét, `ParentReducer`-ét és tesztjeit is módosítani kell. A `claude/**` ágakat a GitHub Actions `android-check.yml` fordítja és unit-teszteli helyi Android SDK nélkül.

Téves takarások ártalmatlan képernyőkön (a `main`-re menő PR-eken a Codemagic is futtatja):

```bash
python tools/eval/benign_eval.py -n 150 --max-false-rate 0.13
python tools/eval/benign_eval.py --dir tools/eval/screens -n 0   # valódi képernyőképek, nem kerülnek a repóba
python tools/eval/benign_eval.py -n 150 --transform gray          # gray, sepia, warm, cool, invert, rot90, dim
python tools/eval/skin_fairness.py                                 # bőrszűrő Monk-színmintákon (3.1.0)
python tools/eval/confirm_sim.py                                   # „3 kockából 2” görgetett ártalmatlan képernyőkön
```

Ezek csak színmintákkal és ártalmatlan képernyőkkel dolgoznak; explicit képet a projekt nem gyűjt, nem tölt le és nem generál.

## Adatvédelem

- Az üzenetek, a begépelt szöveg, a képernyőképek és a fotók soha nem hagyják el a gyerek telefonját. Az AI a képkockákat csak a memóriában nézi meg.
- A családi telefonok között mozgó adatok (kérések, válaszok, jelzések, korlátok, a képernyővédelem beállítása, az appok neve, a legutolsó helyzet) ChaCha20-Poly1305-tel vannak titkosítva, olyan kulccsal, ami csak a párosított telefonokon van meg.
- A billentyűzet nem használ hálózatot, jelszómezőben nem elemez, a vágólap csak a memóriában él, a tanulás alapból ki van kapcsolva. A szülőhöz csak a jelzés témája és súlyossága megy.
- A Google-belépés opcionális és csak a szülőé: a relé a Google azonosító tokenjét csak ellenőrzi, nem tárolja; a fiókhoz csak egy belőle képzett fiókazonosítót és a visszaállító kóddal lezárt mentést őriz.
- Nincs analitika, reklám vagy követő kód.
- A „Minden adat törlése” a telefonon és a relén is töröl.

Részletek: [docs/PRIVACY.md](docs/PRIVACY.md).



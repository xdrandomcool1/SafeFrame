# SafeFrame

**Szülői felügyelet Androidra, amely megvédi a gyereket, de nem kémkedik utána.**

[![Verzió](https://img.shields.io/badge/Verzi%C3%B3-3.7.0-blue.svg?style=flat)](docs/changelogs/android/v3.7.0.md)
[![Platform](https://img.shields.io/badge/Platform-Android%2010%2B%20%7C%20Wear%20OS%20%7C%20iPhone%20(sz%C3%BCl%C5%91)-green.svg?style=flat)](#rendszerkövetelmények)
[![Adatvédelem](https://img.shields.io/badge/Adatv%C3%A9delem-E2E%20titkos%C3%ADtva-purple.svg?style=flat)](docs/PRIVACY.md)
[![AI](https://img.shields.io/badge/AI-a%20telefonon%20fut-orange.svg?style=flat)](#ai-képernyővédelem)
[![Natív motor](https://img.shields.io/badge/N%C3%A1t%C3%ADv%20motor-Rust-b7410e.svg?style=flat)](#natív-rust-motor)

A SafeFrame családi biztonsági alkalmazás, amelynek középpontjában egy a telefonon futó mesterséges intelligencia áll. Valós időben felismeri a felnőtt tartalmat a gyerek képernyőjén, és bármelyik alkalmazás felett átlátszatlan fekete takarással fedi el, legyen szó böngészőről, közösségi oldalról vagy üzenetküldőről. Mellette időkeretet, időkéréseket, biztonsági jelzéseket, családi megállapodást és helymegosztást ad. Egyetlen Android alkalmazás fut a gyerek és a szülő telefonján is, két szereppel; a szülő iPhone-ról is használhatja, külön szülői alkalmazással, és az órán is elérhető a legfontosabb. A sebességkritikus részek (a képernyőkép előkészítése, a felismerés utófeldolgozása, a titkosítás alapműveletei, a szövegosztályozó és a billentyűzet számításai) egy natív Rust motorban futnak, amely hiba esetén a korábbi Kotlin kódra tér vissza.

> A képernyő tartalma, az üzenetek és a begépelt szöveg soha nem hagyják el a gyerek telefonját. A családi telefonok között csak végponttól végpontig titkosított kérések, beállítások és jelzések utaznak.

## Milyen problémára ad választ?

A legtöbb szülői felügyeleti megoldás két véglet közül választ. Az egyik csak weboldalakat és alkalmazásokat tilt le, ez azonban nem segít ott, ahol a káros tartalom a hasznos mellett, ugyanabban a hírfolyamban vagy böngészőben jelenik meg. A másik elolvassa a gyerek üzeneteit, képernyőképeket tölt fel egy szerverre, és ezzel a gyerek bizalmát és a család adatait is kockára teszi.

A SafeFrame harmadik utat választ: a döntés a gyerek telefonján, az adott pillanatban születik meg, a szülő pedig pontosan annyit tud meg, amennyi a cselekvéshez kell. A gyerek nem látja a káros képet, a szülő nem látja a gyerek beszélgetéseit, és a szerver egyiket sem tudja elolvasni.

## AI képernyővédelem

A felismerést a **SafeFrame Vision** modell végzi (a NudeNet 320n modellre épül), teljes egészében a telefonon, ONNX Runtime segítségével. A képkockák csak a memóriában léteznek, nem kerülnek mentésre és nem hagyják el a készüléket. A képernyő elemzését az Android rendszerengedélye teszi lehetővé, amelyet csak a gyerek telefonján lehet megadni, így a védelem működése mindig látható és átlátható. A modell futtatása az ONNX Runtime dolga, a körülötte lévő sebességkritikus munka (a képernyő csempékre bontása és a modell bemenetének csomagolása, a képváltozás-érzékelés, a bőrszín- és élmérés, a jelöltek szűrése és a takarólapok összevonása) a [natív Rust motorban](#natív-rust-motor) fut.

A modell a képernyőt három nagy, egymást átfedő négyzetben és nyolc kisebb, nagy felbontású négyzetben vizsgálja, és ahol takarandót talált, oda gyakrabban tér vissza. Egy képernyőn akár 28 külön, pontosan illeszkedő takarás is lehet. Videónézés, görgetés vagy akár kisebb elmozdulások közben a rendszer azonnal nagyobb, összevont fekete takarásokkal fedi a tartalmat a minél gyorsabb védelemért, majd 2,5 másodperc teljes mozdulatlanság után finomít vissza villogásmentesen a nyolc kis négyzet pontos, illeszkedő takarásaira. Alapesetben másodpercenként 10 képet elemez, mozgásnál 15-öt, álló képernyőnél 4-et; energiatakarékos módban és alacsony akkumulátornál nem gyorsít.

A téves takarás ugyanolyan fontos kérdés, mint a kihagyott tartalom, mert egy folyton villogó fekete négyzet használhatatlanná teszi a telefont. Ezért a takarás előtt több ellenőrzés is lefut. Fedetlen testrésznél a dobozt csak akkor takarja el, ha több mint 70%-a bőrszínű, és ezt a sötéttől a világos bőrtónusig egyformán méltányosan méri (fekete-fehér képnél, ahol a szín nem dönt, a takarás megmarad, az egyértelmű meztelenséget pedig magas pontszámnál mindig takarja). A felöltözött testet (póló, nadrág, ruha) úgy szűri ki, hogy a fedett testrészeket csak akkor takarja, ha a doboz körül csupasz bőr látszik, ahogy a kétrészes fürdőruhánál vagy a fehérneműnél. A gyenge találatnak az előző két elemzett képkocka valamelyikén is meg kell jelennie, az erős találatot azonnal takarja. A nagyon kicsi dobozokhoz (szöveg, ikon, bélyegkép) magasabb pontszám kell, a hosszú, vékony dobozok (szövegsor, reklámcsík) pedig nem takarnak.

A védelem biztonságos irányba hibázik. Ha az elemzés 8 másodpercig bármilyen okból nem fut le, az egész képernyő takarást kap. Ha a védelem használat közben leáll, vagy a telefont feloldás után védelem nélkül használják, a szülő jelzést kap, a gyerek telefonja pedig azonnal kéri az újraindítást.

A gyereket a rendszer nem bünteti, hanem kíséri. Egy takarásra hosszan nyomva megnézheti, milyen kategóriát takart el a SafeFrame (képet soha nem mutat), és egy gombbal jelezheti, ha tévedés volt. A takarásokon a „Bezárom” és a „Szólok valakinek” lehetőség is ott van, ez utóbbi a Kék Vonal ingyenes gyermekkrízis-vonalát (116-111) kínálja fel. A szülő kiválasztja, mely alkalmazásokban fusson a védelem, és milyen gyakorisággal: folyamatosan, kiegyensúlyozottan, takarékosan vagy ritkán.

## Időkeret és időkérések

A szülő napi képernyőidő-keretet, külön hétvégi keretet, alvásidőt és tiltott alkalmazáskategóriákat állíthat be, a gyerek telefonja pedig ezeket be is tartatja; a keret végén a „Mára ennyi volt” képernyő jelenik meg, előtte figyelmeztetés érkezik. Ha a gyereknek több időre van szüksége, a „Több időt kérek” gombbal 5 és 120 perc között kérhet, akár indoklással. A szülő értesítést kap, és a „Mehet”, „+15” vagy „Most nem” gombbal egy érintéssel válaszol, közvetlenül az értesítésből. A „Szünet most”, az „Alvásidő” és a „+15 perc” az alkalmazásból, a gyorsbeállítások csempéjéből és a kezdőképernyő widgetjéből is elérhető.

## Jelzések, amelyek nem árulják el a tartalmat

A SafeFrame saját billentyűzete a telefonon ismeri fel a zaklatást, a gyanús közeledést (amikor valaki titkolózást vagy képet kér), a személyes adatok kiadását és az önbántás jeleit, valamint a sima káromkodást is. Küldés előtt szelíd, egyetlen „OK” gombbal zárható figyelmeztetést mutat a gyereknek, aki ezután eldöntheti, hogy átírja-e vagy elküldi az üzenetet; önbántás esetén a Kék Vonal hívását is felajánlja. A billentyűzet alulról felfelé egységes zöld hátterű, fehér alsó sáv nélkül; jelszómezőben semmit nem figyel, a gépelés tanulása alapból ki van kapcsolva.

A szülő csak a jelzés témáját, időpontját és súlyosságát látja, például „Zaklatás · 21:40 · magas”, a beszélgetés tartalmát soha. Minden jelzéshez útmutató tartozik: mit jelenthet, mit lehet tenni, és hogyan lehet elkezdeni a beszélgetést a gyerekkel. A gyerek vészhelyzetben SOS jelzést is küldhet a szülőnek, a pillanatnyi helyzetével együtt.

## Átláthatóság és közös szabályok

A „Mit lát a SafeFrame?” oldalon a gyerek bármikor megnézheti, mit lát a szülő, és mit nem. A családi szabályokat közös megállapodásban rögzítik, amelyet mindkét fél elfogad. A helyzet megosztása csak akkor működik, ha a gyerek engedélyezte; ilyenkor a szülő a térképen látja a legutolsó helyzetet, a sebességet és a mozgás típusát.

A szülő „Ma” oldala egyetlen kártyán foglalja össze a napot: a takarásokat, a jelzéseket, az időkéréseket és a hátralévő perceket. Amit a rendszer nem tud biztosan, azt nem mutatja nullaként.

## Több gyerek, több eszköz

Egy szülő telefonján legfeljebb 8 gyerek kezelhető. Minden gyerek külön családi körben van, saját titkosítási kulccsal, így a testvérek nem látják egymás adatait. A szülői **iPhone alkalmazás** („SafeFrame Szülő”, SwiftUI) ugyanazt a protokollt beszéli, mint az Android szülői szerep, ezért a gyerek telefonja nem is tudja megkülönböztetni őket. A **Wear OS órán** a gyerek látja a hátralévő idejét, és a forgatható koronával kérhet több időt; a szülő az óráról hagyhatja jóvá a kéréseket. Az opcionális Google-fiókos mentéssel egy új szülői telefonon egyetlen 12 karakteres visszaállító kóddal minden gyerek visszaállítható.

## Adatvédelem és biztonság

Az adatvédelem nem utólag került a rendszerbe, hanem az architektúra alapja.

Minden eszköz első indításkor saját kulcspárt hoz létre (X25519 a kulcsegyeztetéshez, Ed25519 a kérések aláírásához). A családi telefonok között mozgó adatokat ChaCha20-Poly1305 titkosítja, olyan kulccsal, amely csak a párosított telefonokon van meg. A kriptográfiai alapműveletek natív Rust kódban futnak, és a korábbi BouncyCastle megvalósítással bájtra egyezően vannak ellenőrizve (RFC 8032 és RFC 7748 vektorok, véletlenszerű esetek, kis rendű és nem kanonikus bemenetek). A szerver, amelyet „vak relének” nevezünk, csak titkosított borítékokat továbbít, és törli őket, amint minden címzett letöltötte, legkésőbb 7 nap után. Felhasználói fiók nem kell, a kéréseket az eszköz aláírása hitelesíti.

A párosítás három lépésben véd a megtévesztés ellen: a gyerek telefonja QR-kódot mutat, a szülő beírja a gyerek telefonján beállított családi PIN-kódot (a relé öt hibás próbálkozás után zárol, a PIN-t magát nem ismeri), végül mindkét telefonon ugyanaz a négy emoji jelenik meg, amelyet a szülő a gyerek telefonján hagy jóvá.

Egy kivétel van, és alapból ki van kapcsolva: a felismerés küszöbeinek hangolásához a szülő a gyerek telefonján, PIN-kód mögött bekapcsolhatja az észlelési naplót. Ilyenkor a telefon számokat küld a saját relénknek (időpont, kategória, pontszám, dobozméret és bőrarány, az előtérben lévő alkalmazás, telefontípus, elemzési idő, akkumulátor-hőmérséklet); ezeket a relé üzemeltetője olvasni tudja, képet, szöveget vagy begépelt adatot viszont soha nem küld. A gyerek a „Mit lát?” oldalon látja, hogy be van-e kapcsolva.

Az alkalmazásban nincs reklám, követő kód vagy külső analitikai szolgáltatás. A „Minden adat törlése” a telefonon és a relén is töröl mindent. Részletek: [docs/PRIVACY.md](docs/PRIVACY.md), [docs/PAIRING_PROTOCOL.md](docs/PAIRING_PROTOCOL.md).

## Dizájn és akadálymentesség

A felület egységes, erdős vizuális nyelvet követ az Android alkalmazásban, az iPhone alkalmazásban és a weboldalon. Az animációk soha nem ismétlődnek: minden mozgás néhány másodpercen belül megáll, vagy csak az ujjat és a görgetést követi. Az „Animációk eltávolítása” beállítás és az energiatakarékos mód mellett csak a végállapot látszik. Ennek technikai oka is van: a folyamatos mozgás feleslegesen terhelné a képernyőt elemző modellt és az akkumulátort. A billentyűzet TalkBackkel is használható. Részletek: [docs/DESIGN_SYSTEM.md](docs/DESIGN_SYSTEM.md).

## Aktuális verzió

- **Android alkalmazás:** `3.7.0` (`versionCode 93`). Részletek: [docs/changelogs/android/v3.7.0.md](docs/changelogs/android/v3.7.0.md).
  - 3.7.0: a „Szünetet kérek” gomb külön szünetkérést küld a képernyővédelem kikapcsolására (nem 5 perces időkérést), a szülőnél pedig egyértelműen jelzi, hogy a szünetnél kikapcsolódik a védelem; az SOS jelzés a szülő telefonján 5 másodpercig maximális hangerővel, folyamatos rezgéshanggal szól az értesítés, a média és az ébresztő hangcsatornán egyszerre + folyamatos rezgéssel, akár nyitva van az alkalmazás, akár nincs.
  - [3.6.4](docs/changelogs/android/v3.6.4.md) ([GitHub release v3.6.4](https://github.com/xdrandomcool1/SafeFrame/releases/tag/v3.6.4)): ha a takarás körül videó megy, a fekete takarás nem villog, hanem legfeljebb 6 másodpercig a helyén marad; görgetésnél, lapozásnál vagy egész képernyős váltásnál nem tart tovább, ott a takarás a korábbiak szerint azonnal követi vagy elengedi a tartalmat.
  - [3.6.3](docs/changelogs/android/v3.6.3.md) (külön kiadás nélkül, a 3.6.4 tartalmazza): görgetésnél és lapozásnál azonnal nagyobb fekete takarások védenek, egy videó vagy animáció pedig csak a saját környékét takarja nagyobb margóval, a kép többi részén a pontos kis takarások maradnak; mozgás után 0,3 másodperccel újra a nyolc kis négyzet keres, a takarások 2,5 másodperc mozdulatlanság után szűkülnek a pontos méretre; megszűnt az álló képen a kis takarások elhelyezése utáni egyszeri villanás és a téves helyen maradó fekete kockák oka; a billentyűzet minden figyelmeztetése egyetlen jobb oldali „OK” gombot kapott (az „Átírom” bal gomb kikerült), alul pedig eltűnt a fehér sáv, minden egységes zöld lett.
  - [3.6.2](docs/changelogs/android/v3.6.2.md): görgetésnél a takarás együtt mozog a tartalommal és előre nő a görgetés irányába; pörgős videónál a takarás nem villog ki képkockánként; a billentyűzet ékezet nélkül, elválasztva vagy számokkal írt csúnya szavakat is felismer, és egyetlen „OK” gombos figyelmeztetést mutat (nem megy szülői jelzés).
  - 3.6.1: natív összeomlás-kapcsoló; a rács-ütemező megerősítési ablaka lassabb szkennelési gyakoriságnál is elég hosszú.
  - [3.6.0](docs/changelogs/android/v3.6.0.md): villogásmentes takarólapok, összeomlásbiztos natív Rust motor Kotlin tartalékkal, BouncyCastle-lel bájtra egyezően ellenőrzött natív kriptográfia, Rust a CI-ban.
  - [3.5.9](docs/changelogs/android/v3.5.9.md): háromnégyzetes ütemező, görgetési mód, akár 28 takarólap.
- **Szülői iPhone alkalmazás (SafeFrame Szülő):** `1.7.0` — natív SwiftUI felület, több gyerek kezelése, napi összefoglaló és jelzés-útmutatók.
- **Vak relé szerver:** `1.18.0` — végponttól végpontig titkosított borítéktovábbítás, önfrissítési kiadások és távoli konfiguráció.
- **Wear OS kísérő alkalmazás:** Wear OS 3+, órás időkeret-követés, időkérés és szülői jóváhagyás.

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
├── SafeFrame-Android/        Kotlin + Jetpack Compose
│   ├── app/
│   │   ├── ai/               SafeFrame Vision modell (model/), felismerő, képernyőrögzítés, fekete takarás, szabályok, mérések
│   │   ├── keyboard/         SafeFrame billentyűzet és szótárak
│   │   ├── screens/          gyerek, szülő, beállítás és párosítás képernyői, közös elemek, téma
│   │   ├── family-and-protection/  szinkron, időkeret, DNS-szűrő, helyzet, védelem és frissítés, óra és widget
│   │   ├── android-resources/      AndroidManifest.xml, szövegek, ikonok, betűtípusok, licencek
│   │   └── tests/            egységtesztek (unit/) és készüléken futó mérések (device-benchmarks/)
│   ├── core/                 közös, tiszta Kotlin logika: rácsütemező, titkosítás és szinkron, családi szabályok, szövegbiztonság, óra-protokoll
│   ├── rust-core/            natív Rust motor: képfeldolgozás, titkosítás, szövegkockázat, billentyűzet, DNS, JNI híd
│   └── wear/                 Wear OS óra (code/, android-resources/)
├── SafeFrame-Backend/        vak relé: TypeScript, Fastify, PostgreSQL, Docker + Cloudflare Tunnel
│   ├── src/                  api/, database/, releases/, telemetry/, notifications/
│   └── web/                  weboldal, demó, kiadásfeltöltő és telemetria oldal
├── SafeFrame-iOS-Parent/     szülői iPhone app: SwiftUI (App/), protokoll-könyvtár (SafeFrameParentKit/code, tests)
├── tools/                    a felismerés mérése (eval/) és képernyőkép-eszközök (screens/)
└── docs/                     architektúra, adatvédelem, párosítási protokoll, üzemeltetés, dizájnrendszer, változásnaplók
```

Minden mappáról bővebben: [PROJECT_MAP.md](PROJECT_MAP.md), [SafeFrame-Android/README.md](SafeFrame-Android/README.md), [SafeFrame-Backend/README.md](SafeFrame-Backend/README.md), [SafeFrame-iOS-Parent/README.md](SafeFrame-iOS-Parent/README.md), [tools/README.md](tools/README.md) és [docs/README.md](docs/README.md).

A három platform (Kotlin, TypeScript és Swift) ugyanazokat a közös tesztvektorokat használja, így a titkosítás és az üzenetformátum minden oldalon bizonyíthatóan egyezik. A felismerés minőségét automatizált mérések ellenőrzik: ártalmatlan képernyőkön a téves takarások arányát, a bőrtónus-skála (Monk Skin Tone) minden árnyalatán a helyes takarások megmaradását, valamint az időbeli megerősítés hatását. A méréshez kizárólag színmintákat és ártalmatlan képernyőket használunk, explicit képet soha.

A tesztek komponensenként futtathatók:

```text
SafeFrame-Android/                      ./gradlew :core:test :app:testDebugUnitTest
SafeFrame-Android/rust-core/            cargo test --release
SafeFrame-Backend/                      npm ci && npm test
SafeFrame-iOS-Parent/SafeFrameParentKit/  swift test
```

Részletes leírás: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md), üzemeltetés és kiadás: [docs/OPERATIONS_AND_DEPLOY_GUIDE.md](docs/OPERATIONS_AND_DEPLOY_GUIDE.md).

## Fordítás forrásból

Az Android alkalmazáshoz JDK 17, Android SDK (platform 34, build-tools 34.0.0), NDK 26.3.11579264 és stabil Rust kell a három Android célplatformmal:

```bash
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android
```

A `SafeFrame-Android/local.properties` fájlban add meg az SDK helyét (`sdk.dir`), és ha saját relét használsz, annak címét (`SAFEFRAME_API_BASE_URL`). A `gradle.properties` a JDK-t a `C:/Program Files/Java/jdk-17` útvonalon keresi; ha nálad máshol van, add át a `-Dorg.gradle.java.home=...` kapcsolót. A hibakereső (debug) változat:

```bash
./gradlew :app:assembleDebug -PrequireRust=true
```

A `-PrequireRust=true` nélkül, hiányzó Rust-eszközök esetén az alkalmazás a natív motor nélkül, a Kotlin tartalékkal épül meg. Aláírt kiadáshoz saját aláírókulcsok kellenek, lásd az [üzemeltetési útmutató](docs/OPERATIONS_AND_DEPLOY_GUIDE.md) „Signing keys” részét.

## Kipróbálás

A [safeframe.csg.technology](https://safeframe.csg.technology) oldalon letölthető a relén mindenkinek kiadott Android alkalmazás, a legújabb verzió APK-i (a még ki nem adottak is) a [GitHub Releases](https://github.com/xdrandomcool1/SafeFrame/releases) oldalon vannak, a [safeframe.csg.technology/demo](https://safeframe.csg.technology/demo) oldalon pedig a gyerek és a szülő telefonja böngészőben, telepítés nélkül kipróbálható. A demó szimuláció: nem fut benne modell, és nem küld hálózati kérést.

## Rendszerkövetelmények

Az alkalmazáshoz Android 10 vagy újabb szükséges. Az AI képernyővédelemhez legalább 4 GB RAM és korszerű ARM64 processzor ajánlott (például Galaxy A33/A54 vagy Pixel 6 és újabb). Az órás alkalmazás Wear OS 3 vagy újabb rendszeren, a telefonnal párosítva fut. A szülői iPhone alkalmazás iOS 26-ot igényel.

## Licencek és köszönetnyilvánítás

A SafeFrame Vision modell a [NudeNet](https://github.com/notAI-tech/NudeNet) 320n modell változatlan, átnevezett példánya, amely az AGPL-3.0 licenc alatt érhető el; a licenc és a forrásmegjelölés az alkalmazásban is megtalálható. Az Inter, az Anton és a JetBrains Mono betűtípus az SIL Open Font License alatt áll.

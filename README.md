# SafeFrame

Szülői felügyelet Androidra, ami nem kémkedik: **AI képernyővédelem**, ami a telefonon fut és fekete négyzettel takarja el a felnőtt tartalmat bármelyik app felett, időkeret, családi megállapodás, időkérések, jelzések és a gyerek helyzete. Egy Android app két szereppel: a gyerek telefonja és a szülő telefonja, végponttól végpontig titkosítva. A szülőnek [iPhone app](SafeFrame-iOS-Parent/README.md) is van.

[![Verzió](https://img.shields.io/badge/Verzi%C3%B3-3.5.9-blue.svg?style=flat)](#kiadás)
[![Relé](https://img.shields.io/badge/Rel%C3%A9-1.18.0-blue.svg?style=flat)](#kiadás)
[![Platform](https://img.shields.io/badge/Platform-Android%2010%2B%20%7C%20Wear%20OS-green.svg?style=flat)](#rendszerkövetelmények)
[![Adatvédelem](https://img.shields.io/badge/Adatv%C3%A9delem-E2E%20titkos%C3%ADtva-purple.svg?style=flat)](docs/PRIVACY.md)

> **A tartalom soha nem hagyja el a gyerek telefonját. A családi telefonok között csak végponttól végpontig titkosított jelzések és kérések mennek.**

---

## Mit tud?

| | Gyerek telefonja | Szülő telefonja |
| --- | --- | --- |
| **AI képernyővédelem** | A SafeFrame Vision modell (NudeNet 320n alapú) a telefonon nézi a képernyőt, és a felnőtt tartalmat egy átlátszatlan fekete négyzettel takarja el, más appok felett is. Kép soha nem megy ki a telefonról | Be- és kikapcsolja, kiválasztja, **mely appokat** nézze az AI (vagy mindet), és **milyen gyakran** (folyamatos, kiegyensúlyozott, takarékos, ritka). Látja, fut-e a védelem |
| **Időkeret** | Napi keret, alvásidő, appkategóriák tiltása; „Mára ennyi volt” képernyő | Beállítja a keretet, és a gyerek telefonja be is tartatja |
| **Időkérés** | „Több időt kérek”: 5–120 perc, opcionális indokkal | Értesítés „Mehet / +15 / Most nem” gombokkal; más mennyiséget is adhat |
| **Gyors gombok** | – | Szünet most, Alvásidő, +15 perc: appból, gyorsbeállítás-csempéből vagy widgetről |
| **Jelzések** | A SafeFrame billentyűzet a telefonon ismeri fel a bántást, a titkolózást, a személyes adatok kiadását és az önbántást | Csak téma, időpont és súlyosság látszik („Zaklatás · 21:40 · magas”, „Felnőtt tartalom a képernyőn · 18:05”), a tartalom soha |
| **Hol van?** | A helyzet és a sebesség megosztása, ha a gyerek engedélyezte | Térkép az appban, sebesség, mozgás típusa |
| **Óra (Wear OS)** | Időgyűrű, „Több időt kérek” a forgatható koronával | Kérések jóváhagyása és gyors gombok az óráról; csempe és komplikáció |
| **Mai összefoglaló** | – | A nap egy kártyán: takarások, időkérések, hátralévő percek; ami nem ismert, nem jelenik meg nullaként |
| **Mit tegyek?** | A billentyűzet figyelmeztetésénél „Átírom” vagy „Mégis elküldöm”, a takarásnál „Bezárom” vagy „Szólok valakinek” (Kék Vonal, 116-111) | Minden jelzéshez útmutató: mit jelent, mit lehet tenni, hogyan lehet elkezdeni a beszélgetést |
| **Megállapodás** | A családi szabályok, amiket mindketten elfogadtatok | Szerkeszti és jóváhagyja |

A „Mit lát a SafeFrame?” oldalon a gyerek mindig megnézheti, mit lát a szülő, és mit nem.

## AI képernyővédelem

1. A szülő telefonján: **Korlátok → AI képernyővédelem**. Bekapcsolás, gyakoriság, appok.
2. A gyerek telefonja ehhez elküldi az appjai listáját (csak a nevüket). A választás titkosítva megy vissza.
3. Az Android csak a gyerek telefonján engedi a képernyő elemzését: ott értesítés és egy kártya a „Ma” oldalon nyitja meg a rendszer ablakát („Indítás most”). Újraindítás után újra kéri.
4. A kiválasztott appokban a modell (SafeFrame Vision: NudeNet 320n alapú, AGPL-3.0; FP32, 320×320, 2.11.0-tól minden telefonon ugyanaz) a beállított gyakorisággal nézi a képernyőt, és ha felnőtt tartalmat lát, fekete négyzetet tesz rá. Más appokban semmit nem néz, és a takarás azonnal eltűnik.
5. 2.5.0-tól a takarás előtt két ellenőrzés fut: ahol a dobozban alig van bőr (póló, felső, ruha), ott nem takar (3.2.0-tól csak a 70%-nál bőrszínűbb doboz takar, 0,60 alatti pontszámnál soha); a képernyő 1%-ánál kisebb dobozra (szöveg, ikon, bélyegkép) magasabb pontszám kell. A magas (vagy széles) képernyőt két átfedő csempében elemzi; 2.13.0-tól a két csempe párhuzamosan fut, két modell-példányon. 2.12.0 óta nincs hőmérséklet-kapu: mindig mindkét csempe fut (csak a távoli beállítás korlátozhatja egyre), az akku hőmérsékletét a „Ma” oldal és a teljesítménynapló mutatja.
6. 2.6.0-tól a gyenge találatot csak megerősítés után takarja (egy képkockás téves riasztás nem villan fel), 3.1.0-tól elég, ha a két előző elemzett képkocka egyikén ott volt ugyanaz a testrész; az erős találatot azonnal. A szülő a gyerek telefonján hiányzó használati hozzáférésről figyelmeztetést kap.
7. Ha a védelem használat közben leáll, a szülő jelzést kap, a gyerek telefonja pedig újra kéri az engedélyt. 3.0.0-tól akkor is szól, ha a telefont feloldás után védelem nélkül használják (2 perc bekapcsolt képernyő után, egy leállásról csak egyszer).
8. 2.7.0-tól a takarásról testrészenként dönt (egy erős „has” doboz nem nyelhet el egy átfedő csupasz nemi szervet), a hosszú, vékony doboz (szövegsor, banner) nem takar, a görgetett kép is megerősíti a gyenge találatot, és ha a képernyő nagy része takarva lenne, egy teljes takarás jön. Energiatakarékos módban és alacsony akkunál nincs mozgás közbeni gyorsítás.
9. 2.8.0-tól gyorsabban indul (a modell a telefon memóriájában marad a védelem újraindításakor), kevesebbet másol (a képernyő harmadán dolgozik), a takarások összevonva legfeljebb három ablakot nyitnak, és a fekete négyzet hosszú nyomására a gyerek megnézheti, mit takart el — és jelezheti, ha tévedés volt. A szülő a „Ma” oldalon látja, hogy a védelem valóban fut-e, milyen melegen és milyen gyorsan.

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

## Újdonságok a 3.5.9-ben (csak app, relé 1.18.0 nem változott)

- **A rácsos ütemező alapból bekapcsolt:** az élő képernyőt 3 nagy, átfedő négyzet és 8 kisebb, nagy felbontású négyzet elemzi. A relé `config.json`-jában `"scheduler": 0` visszakapcsolja a régi, egész képernyős csempézést, új APK nélkül.
- **Görgetéskor kevesebb, nagyobb takarás:** görgetés és mozgás közben legfeljebb 6 összevont, bővebb szélű takarás jön, megálláskor 320 ms után pontos, kicsi takarásokra finomít. Gyors lapozásnál a régi takarások azonnal eltűnnek.
- **Pontosabb takarások:** egy képen legfeljebb 28 külön takarás lehet (eddig 3), szorosabb szélekkel; a kisebb dobozokat is könnyebben takarja.
- **Gyorsabb reagálás, több akku:** 4 / 10 / 15 FPS (eddig 2 / 5 / 8), a rögzítés a teljes kijelzőméretet használja.
- **A `main` ág újra a 3.2.0–3.5.0 vonalon van:** a 3.1.1 visszavonásai megszűntek, minden 3.2.0–3.5.0 fejlesztés benne van. [docs/CHANGES_3.5.9.md](docs/CHANGES_3.5.9.md)

## Újdonságok a 3.5.0-ban (relé 1.18.0)

- **Rácsos ütemező, alapból kikapcsolva (`scheduler: 0`):** bekapcsolva a képernyő 2 × 4 cellára és 3 kétsoros nagy csempére oszlik, és minden elemzés egy régiót néz meg; ahol takarandót talál, oda gyakrabban tér vissza. Kikapcsolva minden telefon pontosan a 3.4.0-s utat használja.
- **Távoli kapcsoló:** a relé `config.json`-jában `"scheduler": 1` kapcsolja be a canary telefonokon, `0` vagy a mező törlése kapcsolja vissza, új APK nélkül. Előbb a relé 1.18.0-t kell telepíteni.
- **Mért ár (szimuláció, telefon nélkül):** görgetéskor feleannyi modellfutás, de egy új tartalom legkésőbb 2,2 mp alatt kerül elemzésre 5 FPS-en (3.4.0: 0,2 mp), követés közben 5,6 mp, nagycsempés módban 6,4 mp. Szélesebb bekapcsolás előtt még javítandó a gyenge találatok megerősítése lassuló képkockasebességnél. [docs/CHANGES_3.5.0.md](docs/CHANGES_3.5.0.md)

## Újdonságok a 3.4.0-ban (csak app, relé nem változott)

- **Gyorsabb elemzés:** az ONNX Runtime 1.17.0-ról 1.23.2-re frissült, a modellfájl memóriába van leképezve. PC-n a kétsávos futás p50 ideje −15%, p90 ideje −18%, a kimenet bitre azonos. A csempe-előkészítés (`TilePack`) 5–9 ms-ról 0,5–0,65 ms-ra gyorsult. Az APK 5,4 MB-tal nagyobb.
- **Az utolsó képkocka nem marad ki:** a `FrameThrottle` a legfrissebb eldobott képkockát is elemzi, amikor az intervallum lejár vagy a sáv felszabadul.
- **Igazságosabb bőrszűrő a legvilágosabb és legsötétebb tónusoknál:** a 90%-ban bőrszínű dobozok téves eldobása zajos képnél 66–97%-ról 0–3%-ra csökkent; a ruha továbbra sem takar.
- **Mérés:** szakaszonkénti idő a `[PerfMetrics]` sorban, `tools/eval/accuracy_diff.py`. Az INT8 modellt kipróbáltuk, FP32 marad ([docs/INT8_DECISION.md](docs/INT8_DECISION.md)). Telefonos mérés még nincs. [docs/CHANGES_3.4.0.md](docs/CHANGES_3.4.0.md)

## Újdonságok a 3.3.0-ban

- **A takarás pontos helyre kerül**, fekvő képernyőn is (a lapok eddig elcsúsztak vagy nem fedtek). A csempe újraelemzése kimarad, ha csak a képernyő másik fele mozog.
- **A modell nem állhat le csendben:** minden futásnak 2 mp a korlátja, 8 mp elemzés nélkül teljes takarás jön, a váratlan hibák nem állítják le az appot, és kilövés után az „engedélyezd újra” értesítés azonnal megjelenik. [docs/CHANGES_3.3.0.md](docs/CHANGES_3.3.0.md)

## Újdonságok a 3.2.0-ban

- Csak akkor takar, ha a doboz több mint 70%-a bőrszínű, és 0,60 alatti pontszámú dobozt soha nem takar; a fedett testrész-osztályok (ruha, fehérnemű, fürdőruha) nem takarnak. [docs/CHANGES_3.2.0.md](docs/CHANGES_3.2.0.md)

## Újdonságok a relé 1.15.0–1.17.2-ben (weboldal)

- **Film a nyitóoldal tetején** (1.17.1, 1080p-ig az 1.17.2-től): a 45 másodperces bemutatófilm némán, egyszer játszódik le; „Animációk eltávolítása”, adattakarékos mód vagy lassú net mellett csak az állókép látszik, lejátszás gombbal. Az MP4 fájlok nincsenek a gitben ([RUNBOOK.md](docs/RUNBOOK.md) „Website film”). [docs/CHANGES_relay_1.17.2.md](docs/CHANGES_relay_1.17.2.md)
- **`/demo`** (1.15.0, 1.17.0): a gyerek és a szülő telefonja kipróbálható a böngészőben. Szimuláció, nem fut benne modell, és az oldal nem indít hálózati kérést. [docs/CHANGES_relay_1.17.0.md](docs/CHANGES_relay_1.17.0.md)
- **Gyakori kérdések** a nyitóoldalon és „Próbáld ki” gomb. [docs/CHANGES_relay_1.16.1.md](docs/CHANGES_relay_1.16.1.md)

## Újdonságok a 3.1.0-ban (relé 1.16.0)

- **Igazságosabb bőrszűrő:** a dobozt csak az egyértelműen nem bőr színű képpontok gyengítik. Szintetikus Monk bőrtónus-mintákon a tévesen eldobott helyes dobozok aránya 29,2%-ról 2,7%-ra csökkent; ártalmatlan képernyőkön a téves takarás gyakorlatilag nem változott.
- **„3 képkockából 2” megerősítés:** a küszöb körül ingadozó gyenge találat is takarást kap.
- Mindkettő csak takarást adhat hozzá, és a relé `config.json`-jában APK nélkül visszaállítható (`{"skinRule": 1, "confirmWindow": 1}`). Telefonos sebesség- és hőmérsékletmérés még nincs. [docs/CHANGES_3.1.0.md](docs/CHANGES_3.1.0.md)

## Újdonságok a 3.0.0-ban (iOS szülő 1.7.0)

- **Védelem nélküli használat:** a szülő jelzést kap, ha a kért képernyővédelem nélkül használják a telefont (pl. Android 15 QPR1+ zárolás után).
- **Nyugodtabb választások a gyereknek:** „Átírom” / „Mégis elküldöm” a billentyűzeten (önbántásnál Kék Vonal hívás), „Bezárom” / „Szólok valakinek” a takarásokon.
- **Jelzéskártya a szülőnek:** mit jelent a jelzés és mit lehet tenni. Csak a témából készül, a tartalom nem megy át. Telefonon még nem volt kipróbálva. [docs/CHANGES_3.0.0.md](docs/CHANGES_3.0.0.md)

## Újdonságok a 2.19.0-ban (iOS szülő 1.6.0)

- **Mai összefoglaló** kártya és oldal a szülő appokban: védelem, mai jelzések, időkérések, képernyőidő.
- Állapotváltáskor lejátszódó animációk, nyugodt üres állapotok, és „nincs kapcsolat” sor, ha a szülő telefonja nem éri el a relét. [docs/CHANGES_2.19.0.md](docs/CHANGES_2.19.0.md)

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

## Újdonságok a 2.17.0-ban (iOS szülő 1.3.0)

- A gyerek telefonjának „szülői módjából” minden, ami szabály vagy beállítás, átkerült a szülő appokba (Android szülő és iPhone): billentyűzet-figyelmeztetés, rezgés, debug kapcsolók, mindig engedélyezett appok (a gyerek saját applistájából), családi DNS. A szülő látja, hogy a gyerek telefonja alkalmazta-e a változást, vagy még vár rá, és egy listán, milyen engedély hiányzik a gyerek telefonján.
- A gyerek telefonján PIN mögött csak az marad, ami ahhoz a telefonhoz kötött: Android-engedélyek, törlés elleni védelem, gépelési beállítások, +15 perc kapcsolat nélkül, párosítás, PIN, törlés, ellenőrzés és bizonyítékok.
- Az iPhone-os szülő app (1.3.0) új, erdős dizájnt kapott, mint a weboldal és az Android app. Részletek: [docs/CHANGES_2.17.0.md](docs/CHANGES_2.17.0.md)

## Újdonságok a 2.16.1-ben

- Javítás: a 2.16.0 egy Xiaomi (HyperOS) telefonon újra és újra leállt. A nyitó lépés előnézete bizonyos képernyőméreteknél kivételt dobott rajzolás közben (javítva); a betűtípusok, az AGSL-fény és a blokkoló réteg betűi hibánál most visszaesnek a rendszerbetűre / egyszerű gradiensre. A Beállítások → Ellenőrzés másolt jelentése tartalmazza az utolsó összeomlást. Részletek: [docs/CHANGES_2.16.1.md](docs/CHANGES_2.16.1.md)

## Újdonságok a 2.16.0-ban

- **Új megjelenés, mint a weboldalon:** sötét erdőzöld, homokszínű „fénypillanat” kártyák, zsálya
  és terrakotta, a homokkő boltív, olajág-árnyék, filmszemcse, Inter címek és az Anton
  SAFEFRAME-felirat. Minden képernyő új (bevezető, párosítás, gyerek- és szülőnézet, PIN, frissítés,
  korlátozó képernyő); a billentyűzet, az eltakaró lap, a widget és az ikonok új színeket kaptak.
- **Sok animáció, ami mindig megáll:** szavanként felúszó címek, lépcsőzetes belépés, rugós
  fülsáv, felrajzolódó idő-gyűrű és felszámoló percek, a védelem-előnézetben végigsöprő lap,
  homokszemcsék a nagy pillanatoknál, siker-jelenet párosításkor, beállítás végén és idő
  jóváhagyásakor, görgetésre parallaxis és összecsukódó fejléc, prediktív vissza-gesztus. Semmi
  nem ismétlődik: minden pár másodperc alatt megáll, vagy csak az ujjat / a görgetést követi;
  „Animációk eltávolítása” vagy akkumulátorkímélő mellett a végállapot látszik.
  [docs/CHANGES_2.16.0.md](docs/CHANGES_2.16.0.md)

## Újdonságok a 2.15.0-ban (relé 1.11.0, iOS szülő 1.2.0)

- **Új billentyűzet, Gboard-szerű:** magyar QWERTZ Gboard-arányokkal, több ujjas gyors gépelés
  (egy betű sem vész el), felugró betű, hosszú nyomásra ékezetek és számok, választható ékezetes sor
  és számsor, egyszeri nagybetű / nagybetűzár dupla koppintással, automatikus nagybetű, dupla szóköz
  után pont, javaslatsor automatikus javítással és ékezet-pótlással (a javítást egy törlés
  visszavonja), angol mint második nyelv, csúsztatásos gépelés, kurzormozgatás a szóközön, szótörlés
  a törlés gombról balra húzva, emoji-panel, vágólap (csak memóriában), egykezes mód, magasság,
  világos/sötét téma, beállítások a billentyűzetről és az appból, TalkBack. A biztonsági jelzés
  és a küldés előtti figyelmeztetés változatlan. A beépített szólista még kicsi (kb. 1300 magyar és
  480 angol szó). [docs/CHANGES_2.15.0.md](docs/CHANGES_2.15.0.md)
- **Egy családi PIN:** a PIN-t a szülő a gyerek telefonján állítja be a telepítéskor; a szülő
  telefonján nincs külön PIN-létrehozás, a QR-kód beolvasása után ugyanazt a PIN-t kell beírni, és a
  relé ellenőrzi (5 próbálkozás, utána zárolás). A relé a PIN-t nem látja és nem tudja kitalálni.
  **Kiadáskor előbb a relé 1.11.0, utána az appok.** [docs/PAIRING_PROTOCOL.md](docs/PAIRING_PROTOCOL.md) §3a

## Újdonságok a 2.11–2.14-ben

- **2.11.0:** egyetlen modell minden telefonon: `nudenet_320n.onnx` (a mai neve `safeframe_vision_320.onnx`; FP32, 12,1 MB, SHA-256-tal rögzítve; a build elhasal, ha hiányzik). Telefononként csak az 1 vagy 2 szál dől el, ami a sebességet változtatja, a pontszámot soha.
- **2.12.0:** a hővédő (`ThermalGuard`) megszűnt: mindkét csempe mindig fut, a 8 kép/mp-es mozgásgyorsítást csak az energiatakarékos mód és az alacsony akku tiltja. A hőmérsékletet kézzel kell figyelni a `[METRIC] [PerfMetrics]` sorban.
- **2.13.0:** a két csempe párhuzamosan fut két ONNX-sessionön (PC-n 31,5 → 17,2 ms); a telefonos `p90` mérése a canary-n még hátravan. [docs/CHANGES_2.13.0.md](docs/CHANGES_2.13.0.md)
- **2.13.1:** javítások a párhuzamos úthoz: nem szivárognak szálak a védelem újraindításakor, a beragadt futás 2 s után biztonságosan (takarva hagyva) hibára fut, a Proof Room nem zárhat le futó sessiont, és a képkockánkénti allokáció megszűnt. [docs/CHANGES_2.13.1.md](docs/CHANGES_2.13.1.md)
- **2.14.0:** visszajelző mozgás — a gyorscsempék ikonja átvált, a rossz PIN egyszer megrázza a pontokat, a másolás pipát és „kimásolva” feliratot mutat. Csak egyszer lejátszódó animáció, a „Mozgás eltávolítása” beállítással 150 ms-os áttűnés. Detektálás, küszöbök, képsebesség változatlan. [docs/CHANGES_2.14.0.md](docs/CHANGES_2.14.0.md)

## Újdonságok a 2.9.0-ban

**Egy APK, ami mindenre jó, és egy weboldal, ahonnan kiadod.** A `SafeFrame-v2.9.0-universal.apk`
mindhárom processzorhoz tartalmazza a natív könyvtárat (arm64, armv7, x86_64), így a letöltő link
nem kérdez rá, milyen telefonod van — és az emulátoron is elindul. A telefonok önfrissítése továbbra
is a kisebb, csak ARM-os APK-t kapja. A `https://safeframe.csg.technology` oldalon a legfrissebb
verzió, a méret és a SHA-256 látszik, a `/admin` oldalon pedig a token megadása után közvetlenül
fel tudod tölteni az új kiadást — a szerver a fájlból olvassa ki a verziót, és elutasítja a
visszalépést vagy a kevert verziót. Relé 1.9.0: `GET /app/android/download`, `POST
/admin/releases/{release,universal}`, atomikus `latest.json`. **Kiadáskor előbb a relé 1.9.0, utána
az app 2.9.0.** Részletek: [RUNBOOK.md](docs/RUNBOOK.md) „Universal APK”, „Download page”,
„Publishing from the website”.

## Újdonságok a 2.8.0-ban

Gyorsabb indulás (a modell a folyamat memóriájában marad, a választott INT8/FP32 modell és a szálszám megjegyződik), kevesebb másolás (harmadfelbontású képernyő, közvetlen tenzor-írás), mérhető bontás (`Capture / Pack / Infer / Post` a naplóban), összevont takarások (legfeljebb 3 ablak 60 helyett), „mit takartam el?” hosszú nyomásra és „Ez téves” visszajelzés, védelem-egészség kártya és heti riport a szülőnek, hangoló lap, csendes órák, naplómegosztás. Relé 1.8.0: százalékos rollout, `/health/deep`, JSON detekciós összesítő, napló-tömörítés és -törlés, `verify-deploy.sh`. A teljes lista: [docs/CHANGES_2.8.0.md](docs/CHANGES_2.8.0.md). **Kiadáskor előbb a relé 1.8.0, utána az app.**

## Újdonságok a 2.7.0-ban

Heti képernyőidő-diagram, a gyerek telefonjának akkuja és verziója, jelzés-előzmények szűréssel, csendes éjszaka, hétvégi keret és pihenőidő, időzített szünet, lejáró kérések, figyelmeztetés a keret és a pihenőidő vége előtt, erősebb szövegfelismerés (hasonmás betűk, betűnként szétírt szavak). Relé: `/ready`, ETag, biztonsági fejlécek, CSV összesítő. A teljes lista (113 tétel): [docs/CHANGES_2.7.0.md](docs/CHANGES_2.7.0.md). **Kiadáskor előbb a relé 1.7.0, utána az app.**

## Felépítés

```text
SafeFrame/
├── SafeFrame-Android/   Kotlin + Compose; :app (telefon, gyerek és szülő szerep), :wear (Wear OS óra),
│                        :core (modellek, titkosítás, szinkron)
├── SafeFrame-Backend/   vak relé (TypeScript, Fastify, PostgreSQL), Docker Compose + Cloudflare Tunnel
├── SafeFrame-iOS-Parent/ csak szülői iPhone app („SafeFrame Szülő”, SwiftUI, SafeFrameParentKit)
├── tools/eval/          téves riasztás, bőrtónus és megerősítés mérése
├── codemagic.yaml       android, android-checks, ios-parent, backend
└── docs/                ARCHITECTURE, PRIVACY, PAIRING_PROTOCOL, RUNBOOK, STORE_LISTING, DESIGN_SYSTEM
```

A relé csak titkosított borítékokat továbbít (7 nap után törli őket), és tárolja az eszközök nyilvános kulcsait. A tartalmat nem tudja elolvasni. Részletek: [ARCHITECTURE.md](docs/ARCHITECTURE.md), [PAIRING_PROTOCOL.md](docs/PAIRING_PROTOCOL.md).

## Párosítás

1. A gyerek telefonján a beállítás közben a szülő megadja a családi PIN-kódot (kétszer). A beállítás végén megjelenik egy QR-kód és egy 6 jegyű kód (10 percig érvényes, egyszer használható).
2. A szülő telefonja (Android vagy iPhone) beolvassa a kódot, és a szülő **ugyanazt a PIN-kódot** írja be. A relé ellenőrzi; rossz PIN-nél kiírja, hány próbálkozás maradt, 5 után a gyerek telefonja egy ideig nem kérhet új kódot. Kamera nélkül a gyerek telefonján a „Link küldése”, a szülőén a „Link beillesztése” gomb is működik.
3. Mindkét telefonon ugyanaz a 4 emoji jelenik meg. Ha egyeznek, a szülő a gyerek telefonján az „Egyezik” gombra koppint. Ezután mindkét telefonon ugyanaz a PIN van, és a későbbi PIN-csere is átmegy.
4. Elfelejtett PIN: a gyerek telefonján a párosító képernyőn „PIN-kód módosítása vagy elfelejtett PIN” → helyreállító kód → új PIN.

Párosítás nélkül egyik szerep sem enged tovább a párosító képernyőnél.

## Rendszerkövetelmények

- **Android:** 10 (API 29) vagy újabb. Az AI képernyővédelemhez legalább 4 GB RAM és erős ARM64 magok ajánlottak (pl. Galaxy A33/A54, Pixel 6+).
- **Wear OS:** 3 vagy újabb, a telefonnal párosítva.
- **Relé:** Docker-képes Linux gép (pl. Proxmox LXC) és egy Cloudflare-domain. Telepítés: [RUNBOOK.md](docs/RUNBOOK.md).

## Kiadás

| Mi | Hogyan készül | Kimenet |
| --- | --- | --- |
| Android (önfrissítés) | `cd SafeFrame-Android && ./gradlew assembleRelease` (a kulcsok a repón kívül, utak és jelszavak a `local.properties`-ben; 2.6.0-tól kulcsrotáció, lásd [RUNBOOK.md](docs/RUNBOOK.md) „Signing keys”) | `SafeFrame-v<verzió>.apk` (csak ARM) és `SafeFrame-Wear-v<verzió>.apk` a repó gyökerében és a `Z:\APKs` mappában |
| Android (letöltő oldal) | `cd SafeFrame-Android && ./gradlew :app:assembleUniversal` | `SafeFrame-v<verzió>-universal.apk` (arm64 + armv7 + x86_64), ugyanott |
| Relé (első telepítés) | `SafeFrame-Backend/scripts/setup-server.sh <URL>` | `https://<domain>/health` |
| Relé (frissítés) | `SafeFrame-Backend/scripts/deploy-relay.sh` (mentés, health check, hiba esetén automatikus visszaállás) | `https://<domain>/health` |
| Frissítés a telefonokra | [safeframe.csg.technology/admin](https://safeframe.csg.technology/admin): release APK, majd universal APK; vagy `cd SafeFrame-Android && ./gradlew publishUpdate -PupdateNotes="..."` (canary: `-Pcanary=true -PcanaryDevices=...`) | a relé `releases/` mappája (`dist/update/` a parancssori úton) |

Azonnali értesítéshez (FCM) lásd a [RUNBOOK.md](docs/RUNBOOK.md) „Enable Android push” részét; nélküle az app rendszeresen lekérdez. A relé címe build-időben kerül az appba (`SAFEFRAME_API_BASE_URL`): helyben a `local.properties`, Codemagicen a `safeframe_ios` változócsoport adja.

## Ágak és verziók

- **`main`**: app **3.5.9** (versionCode 87), relé 1.18.0, iOS szülő 1.7.0. A Wear OS app **3.1.1** (versionCode 1082). Csak a tulajdonos által jóváhagyott kiadások kerülnek ide.
- **`develop`**: az új fejlesztések célága ([CONTRIBUTING.md](CONTRIBUTING.md)).
- **Éles állapot**: a telefonokra a relé admin oldaláról megy ki az app, ezért az éles stabil verziót a [safeframe.csg.technology](https://safeframe.csg.technology) mutatja. Új verzió canaryként is kimehet a tesztelőtelefonokra ([RUNBOOK.md](docs/RUNBOOK.md) „Canary release”).
- Új munka külön ágon készül (`feature/...`, `fix/...`), és pull requesttel kerül a `develop` ágra. A `versionCode` egyetlen közös számláló: a következő szabad szám a 88.
- Minden kiadott verzió kap egy `vX.Y.Z` taget.

## Fejlesztés

```bash
cd SafeFrame-Android && ./gradlew testDebugUnitTest :core:test
```

```bash
cd SafeFrame-Backend && npm test
```

```bash
cd SafeFrame-iOS-Parent/SafeFrameParentKit && swift test
```

A Kotlin és a TypeScript ugyanazokat a tesztvektorokat használja (`docs/test-vectors/`).

Téves takarások ártalmatlan képernyőkön (a `main`-re menő PR-eken a Codemagic is futtatja):

```bash
python tools/eval/benign_eval.py -n 150 --max-false-rate 0.13
python tools/eval/benign_eval.py --dir tools/eval/screens -n 0   # valódi képernyőképek, nem kerülnek a repóba
```

## Adatvédelem

- Az üzenetek, a begépelt szöveg, a képernyőképek és a fotók soha nem hagyják el a gyerek telefonját. Az AI a képkockákat csak a memóriában nézi meg.
- A családi telefonok között mozgó adatok (kérések, válaszok, jelzések, korlátok, a képernyővédelem beállítása, az appok neve, a legutolsó helyzet) ChaCha20-Poly1305-tel vannak titkosítva, olyan kulccsal, ami csak a párosított telefonokon van meg.
- Nincs analitika, reklám vagy követő kód.
- A „Minden adat törlése” a telefonon és a relén is töröl.

Részletek: [docs/PRIVACY.md](docs/PRIVACY.md).

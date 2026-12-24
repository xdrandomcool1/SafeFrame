# SafeFrame

**Szülői felügyelet, amely megvédi a gyereket – nem kémkedik utána.**

[![Aktuális kiadás](https://img.shields.io/badge/Release-4.3.5-2E7D32.svg?style=flat)](https://github.com/xdrandomcool1/SafeFrame/releases/tag/v4.3.5)
[![Adatvédelem](https://img.shields.io/badge/Képernyő%20%2B%20gépelés-helyben%20feldolgozva-6A3DAA.svg?style=flat)](#adatvédelem)

A SafeFrame a **gyerek telefonján futó mesterséges intelligenciával** ismeri fel és takarja el valós időben a felnőtt tartalmat. Emellett képernyőidő-keretet, idő- és szünetkérést, biztonsági jelzéseket, SOS-riasztást és helymegosztást ad.

- **Gyerek:** Android.
- **Szülő:** Android, iPhone („SafeFrame Szülő”) és Wear OS; a szülői apphoz Google-bejelentkezés kell. Mindkét szülői app három fül: **Ma · Térkép · Beállítások**.
- **Relé:** vak szerver, amely csak titkosított üzeneteket továbbít.

## Letöltés

Aktuális kiadás: **4.3.5** (versionCode 123, Wear 1123), relé **1.23.3**.

| Fájl | Mire való |
|---|---|
| [SafeFrame-v4.3.5-universal.apk](https://github.com/xdrandomcool1/SafeFrame/releases/download/v4.3.5/SafeFrame-v4.3.5-universal.apk) | Általános letöltés (arm64 + armv7 + x86_64) |
| [SafeFrame-v4.3.5.apk](https://github.com/xdrandomcool1/SafeFrame/releases/download/v4.3.5/SafeFrame-v4.3.5.apk) | Arm-only, a telefonos önfrissítéshez |
| [SafeFrame-Wear-v4.3.5.apk](https://github.com/xdrandomcool1/SafeFrame/releases/download/v4.3.5/SafeFrame-Wear-v4.3.5.apk) | Wear OS-kísérőapp |
| [SafeFrame-v4.3.5-SHA256SUMS.txt](https://github.com/xdrandomcool1/SafeFrame/releases/download/v4.3.5/SafeFrame-v4.3.5-SHA256SUMS.txt) | Ellenőrzőösszegek |

A 3.7.4 óta minden kiadás ugyanazzal a kulccsal van aláírva, így a meglévő telepítéseket frissíti. 3.7.4 előtti verzióról újratelepítés és újrapárosítás kell. Az iPhone-os szülőapp külön számozású (most **4.2.3**, build 30), nyilvános, aláírt IPA-ja nincs.

Weboldal és letöltés: [safeframe.csg.technology](https://safeframe.csg.technology) · kipróbálható demó: [safeframe.csg.technology/demo](https://safeframe.csg.technology/demo)

Újdonságok: [4.3.5](docs/changelogs/android/v4.3.5.md) (kevesebb téves takarás, az új tartalmat hamarabb megtalálja), [4.3.4](docs/changelogs/android/v4.3.4.md) (hibajavítások a teljes átvizsgálás után), [4.3.3](docs/changelogs/android/v4.3.3.md) (a billentyűzet az elütött veszélyes szavakat is felismeri), [4.3.2](docs/changelogs/android/v4.3.2.md) (körülírt veszély) és [4.3.1](docs/changelogs/android/v4.3.1.md) changelog.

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
| Gépelés közben, félkész mondatra a szülőnek | 334 / 5000 | 263 / 5000 | 27 / 5000 * | 27 / 5000 * | nem mérve |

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

## Mérések

2026. december 24-i mérések, a 4.3.5-ös kódon. Kivétel a valódi telefonok táblázata: azok korábbi verziók naplózott adatai.

| Mit mértünk? | Eredmény |
|---|---|
| Téves takarás csevegésen, menün, szöveges poszton, egyszínű képernyőn és rajzolt, felöltözött figurán | **0 / 510** (95 %-os tartomány: 0–0,7 %) |
| Téves takarás a teljes, szándékosan nehéz készleten | 15,8 % helyett **11,3 %** |
| Új kép a csevegésben: az első lépésben megtalálja | 59 % helyett **90 %** |
| Egy képkocka elemzése Xiaomi 11T-n (4.0.2–4.0.4) | **71 ms**, a lassabb képkockáknál 112 ms |
| Bőrszínű doboz, amelyet a bőrszín-szűrő tévesen eldob | 52,9 % helyett **2,4 %** |
| Egy üzenet szövegének értékelése (szerverprocesszoron) | kb. **0,025 ms** |
| Relé, egyetlen folyamattal | **725 kérés/mp**, hibás válasz nélkül |
| Automatikus tesztek | **2288**, ebből 3 kihagyva, hibás nincs |

### Sebesség valódi telefonon

A telefonok saját, percenkénti naplójából, összesen 106 percnyi használatból. Egy képkocka elemzése a kép előkészítését, a modell futását és a szabályokat jelenti, a takarás kirajzolását nem.

| Telefon | Verzió | Mérés | Tipikus (p50) | Lassabb (p90) | Legmelegebb akku |
|---|---|---|---|---|---|
| Xiaomi 11T | 4.0.2–4.0.4 | 20 perc, 2 970 képkocka | 71 ms | 112 ms | 34,4 °C |
| POCO (2511FPC34G) | 2.5.0–4.0.2 | 75 perc, 14 613 képkocka | 78 ms | 107 ms | 39,1 °C |
| Redmi 13C | 3.5.9–3.6.0 | 11 perc, 1 379 képkocka | 253 ms | 384 ms | 37,0 °C |

A p50 és a p90 a percenkénti értékek mediánja. A POCO sora sok régi verziót fog össze, a 4.0.2-ből csak 1 perc van benne (58 és 72 ms). A Redmi 13C belépő kategóriás telefon: ott másodpercenként legfeljebb 4 képkocka fér bele.

### Téves takarás

1000 programmal rajzolt, ártalmatlan képernyő, olyanok, amelyeket a szabályok írásakor nem láttunk. Itt minden takarás hiba.

| Képernyő | 4.3.4 | 4.3.5 |
|---|---|---|
| Csevegés, menü, szöveges poszt, egyszínű, felöltözött figura | 0 / 510 | **0 / 510** |
| Közeli kép pólós felsőtestről | 22 / 173 (12,7 %) | **10 / 173 (5,8 %)** |
| Képes hírfolyam | 21 / 115 (18,3 %) | **12 / 115 (10,4 %)** |
| Bélyegképes rács | 30 / 90 (33,3 %) | **18 / 90 (20,0 %)** |
| Bőrszínű absztrakt formák | 85 / 112 (75,9 %) | **73 / 112 (65,2 %)** |
| **Összesen** | 158 / 1000 (15,8 %) | **113 / 1000 (11,3 %)** |
| Összesen, az absztrakt formák nélkül | 73 / 888 (8,2 %) | **40 / 888 (4,5 %)** |

**Mi változott?** Az app 11 négyzetben nézi a képernyőt: 3 nagyban és 8 kicsiben. A kicsi felnagyítja a képet, de nem látja, mi van körülötte, ezért egy sima bőrszínű foltot testrésznek vélhet. A 4.3.5 óta a találatot a nagy négyzetnek is látnia kell. Bizonytalan esetben a takarás marad.

**Elveszik-e közben valódi találat?** Egy arcfotóval ellenőriztük, sok méretben, sötéten és elmosva is: 277 ellenőrzött találatból **1** veszett el. Ez csak közelítés, mert arcot a modell könnyebben ismer fel, mint más testrészt.

**Más képeken:** 149, ember nélküli háttérképekből összerakott képernyőn 5 helyett 3 téves takarás volt, 100 emojis csevegésen egy sem.

**Ami megmaradt:** az absztrakt, bőrszínű formákat a modell minden nézetből testnek látja. Ezen már csak jobb modell segít, új szabály nem.

Az igazi app 150 képernyőn, arm64 emulátoron ugyanazt adta, mint a mérőeszköz: 17 helyett 10 téves takarás. Egy lépés 29 helyett 30 ms.

> **Javítás:** itt korábban 17,1 % állt a 4.3.4-re. Azt a mérőeszköz 360 képpont széles képen mérte, az app viszont 640-eset elemez. A fenti számok már a helyes méretből valók.

### Milyen gyorsan találja meg az új tartalmat?

Ha változik a képernyő, a 11 négyzet 6 lépésben kerül sorra, lépésenként kettő. Eddig a sorrend rögzített volt, a 4.3.5 azokkal kezd, ahol a legtöbb a bőrszín. Egyetlen négyzet sem marad ki.

| Új kép ezen a háttéren | | 4.3.4 | 4.3.5 |
|---|---|---|---|
| Emojis csevegés | az első lépésben megvan | 59 % | **90 %** |
| | átlagos lépésszám | 2,1 | **1,2** |
| | ha csak kis négyzetben látszik | 4,0 | **1,5** |
| Vegyes képernyők | az első lépésben megvan | 63 % | **69 %** |
| | átlagos lépésszám | 1,9 | **1,6** |
| | ha csak kis négyzetben látszik | 3,9 | **2,6** |

Szimuláció 214 képpel, telefonon nem mértük.

### Bőrszín szerinti egyenlőség

A szűrő akkor hibázik, ha egy valódi bőrfelületet nem ismer fel, mert akkor a takarás elmarad. Szabályonként 12 000 színminta, a Monk-skála 10 bőrszínén, hatféle fényben és négyféle színárnyalattal:

| Szabály | Tévesen eldobott | Legrosszabb bőrszín |
|---|---|---|
| 3.0.0 | 52,9 % | 91 % |
| 3.1.0 | 11,0 % | 42 % |
| **3.4.0 óta** | **2,4 %** | **5 %** |

A kék, piros, narancs, zöld és lila ruhát mindig kiszűri. A barna, bézs, rózsaszín és krémszínű anyagot viszont bőrnek látja: szín alapján ezek nem választhatók szét.

<details>
<summary>Rust motor, relé, app mérete, tesztek</summary>

**Kotlin és Rust ugyanarra a feladatra** (a két változat eredménye egyezik)

| Feladat | Kotlin | Rust | Gyorsulás |
|---|---|---|---|
| 4 üzenet kockázatának értékelése | 875 µs | 101 µs | 8,6× |
| 320×320-as kép előkészítése a modellnek | 269 µs | 34 µs | 7,9× |
| Kulcs készítése a mentés kódjából (600 000 kör) | 524 ms | 72 ms | 7,2× |
| Átfedő találatok szűrése | 22,7 µs | 6,6 µs | 3,4× |
| Üzenet titkosítása | 14,7 µs | 4,6 µs | 3,2× |
| Modell kimenetének feldolgozása | 146 µs | 63 µs | 2,3× |
| Aláírás ellenőrzése | 111 µs | 97 µs | 1,1× |

**A modell két párhuzamos négyzeten** (ONNX Runtime 1.23.2)

| Gép | p50 | p90 |
|---|---|---|
| arm64 Android-emulátor, Apple M1 Pro | 29,7 ms | 31,5 ms |
| Szerver, AMD EPYC 7B13 | 19,2 ms | 21,4 ms |

**Relé** (1.23.2, helyi PostgreSQL 16; a terhelést ugyanaz a gép adta)

| Terhelés | Kérés/mp | p50 | p95 | p99 |
|---|---|---|---|---|
| 1 kapcsolat | 221 | 4,7 ms | 5,7 ms | 6,5 ms |
| 18 kapcsolat | 726 | 25 ms | 31 ms | 33 ms |
| 66 kapcsolat | 725 | 90 ms | 106 ms | 118 ms |
| 2001 szimulált család üres postaládával (gyerek 15, szülő 5 másodpercenként kérdez) | 546 | 5,2 ms | 12,4 ms | 17,0 ms |

Mind a négy mérésben 0 hibás válasz volt; a relé a kapcsolatos méréseknél legfeljebb 218 MB memóriát használt. Az élő relé (1.23.1) `/health` válasza egy magyar otthoni hálózatról 42 ms (p50), új kapcsolattal 125 ms.

**App**

| | |
|---|---|
| Hidegindítás a kezdőképernyőig (4.3.4, arm64 emulátor, 10 indítás mediánja) | 310 ms |
| Memória a kezdőképernyőn, védelem nélkül (4.3.4) | 41 MB |
| Telepítőfájl: arm / általános / Wear OS | 70,1 / 102,4 / 4,0 MB |
| Ebből a modell | 12,2 MB |

**Tesztek**

| Rész | Teszt |
|---|---|
| Android core | 373 (3 kihagyva) |
| Android app | 803 |
| Rust motor | 12 |
| Relé, valódi PostgreSQL-lel | 668 |
| iPhone szülőapp | 318 |
| Mérőeszközök | 114 |

**Kódméret** (nem üres sorok, tesztekkel): Kotlin 81 000, Swift 21 600, TypeScript (relé) 21 300, Rust 9 800.

**Újramérés** a repó gyökeréből (Rust és `pip install onnxruntime==1.23.2 numpy pillow onnx scikit-image`):

```bash
for s in 301 302 303 304; do python3 tools/eval/grid_eval.py -n 250 --seed $s; done
python3 tools/eval/grid_eval.py --faces -n 330 --seed 313
python3 tools/eval/grid_eval.py --order --emoji -n 120 --seed 413
python3 tools/eval/skin_fairness.py --rules strict,fair,skin --share 0.9 --min 0.70 --reps 5
python3 tools/eval/onnx_benchmark.py --pairs 200 --gap 0.1
```

A Rust-mérés a `SafeFrame-Android/rust-core` mappában `cargo run --release --example bench_kernels`, a relé terhelése a [load-test.ts](SafeFrame-Backend/scripts/load-test.ts) elején leírt módon fut. Telefonos mérés: [docs/PERFORMANCE_BENCHMARK_GUIDE.md](docs/PERFORMANCE_BENCHMARK_GUIDE.md).

</details>

**Amit nem mértünk:**

- A valódi felnőtt tartalom hány százalékát ismeri fel: ilyen képet szándékosan nem használunk.
- A 4.3.5-öt valódi telefonon, sem a sebességét, sem a takarásait.
- Az akkufogyasztást.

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

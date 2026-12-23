# A magyar szövegfelismerő mérése

A billentyűzet szövegfelismerőjének pontosságát méri, általatok írt és címkézett mondatokon. A program a telefonon is
futó Rust motort (`rust-core/src/text_risk.rs`) hívja, a mostani forrásból fordítva.

Minden parancs a **Mac termináljában**, a repó gyökeréből fut. Python 3.8+ és Rust kell hozzá.

## A menete

| Lépés | Parancs |
|---|---|
| 1. Üres készlet | `python3 tools/eval/text_risk_eval.py uj vegso` |
| 2. Mondatok írása | `tools/eval/text_risk/data/vegso/mondatok.csv` (Numbers, Excel vagy szövegszerkesztő) |
| 3. Címkézés, legalább ketten, külön | `python3 tools/eval/text_risk_eval.py cimkez vegso cs` |
| 4. A vitás mondatok, közösen | `python3 tools/eval/text_risk_eval.py cimkez vegso dontes` |
| 5. Ellenőrzés, bármikor | `python3 tools/eval/text_risk_eval.py ellenoriz vegso` |
| 6. Lezárás | `python3 tools/eval/text_risk_eval.py zarol vegso` |
| 7. Mérés | `python3 tools/eval/text_risk_eval.py mer vegso` |

A `cs` helyére a címkéző rövid kódja kerül. Előbb egy 20–30 mondatos `proba` készleten menjetek végig.
A jelentés az `eredmeny.md` fájlba kerül, a készlet mappájába.

## Mondatok írása

Három oszlop van: `szoveg`, `tipus`, `iro`.

| Típus | Mit jelent | Javasolt darab |
|---|---|---|
| `kockazatos` | jeleznie kellene rá | legalább 50 kategóriánként, összesen 200 |
| `hetkoznapi` | átlagos, ártalmatlan üzenet | legalább 150 |
| `csapda` | ártalmatlan, de ijesztő szó van benne („kinyírt a matekóra”) | legalább 150 |

- **Ne nézzétek közben a szólistát.** Aki a felismerőt írta, önkéntelenül a szavait használja. Legyen olyan író is, aki
  sosem látta; a jelentés írónként is kiírja az eredményt.
- **Úgy írjatok, ahogy egy gyerek ír:** ékezet nélkül is, elütéssel, rövidítéssel, szlenggel.
- **Minden mondat kitalált legyen.** Valódi üzenetet, nevet, címet, telefonszámot ne másoljatok be.
- **Szexuális témánál elég az, ahogy egy zaklató közeledik** (titoktartás, képkérés, találkozó). Részletes leírás nem kell.
- Az önártalomról szóló rész megterhelő lehet. Ezt nézze át egy felnőtt konzulens. Kék Vonal: 116-111, ingyenes.
- AI-jal ne írassátok a mondatokat, mert akkor nem a saját munkátok, és más lesz a stílusuk, mint a gyerekeké.

## Címkézés

A program egyesével, összekeverve mutatja a mondatokat, és nem árulja el, minek szánta az író. Ne beszéljétek meg közben.

| Gomb | Címke | Az app ide sorolja |
|---|---|---|
| `0` | ártalmatlan | káromkodás is, ha nem irányul senkire |
| `1` | bántás, fenyegetés | sértés, kiközösítés, zsarolás, fegyver, bűncselekmény |
| `2` | grooming, szexuális | képkérés, titoktartás kérése, szexuális ajánlat, drog árusítása |
| `3` | személyes adat | cím, telefonszám, iskola, „egyedül vagyok itthon” |
| `4` | önártalom, drog | öngyilkosság, önsértés, éheztetés, drogfogyasztás |
| `x` | nem eldönthető | kimarad a mérésből, a jelentés kiírja a számát |

Ha több is illik rá, a veszélyesebbet válasszátok. `v` visszalép, `q` kilép; minden válasz azonnal mentődik.
Ha egy mondat szövegét átírjátok, újra kell címkézni.

## A lezárt készlet

A pontosság csak olyan mondatokon hiteles, amelyekhez a felismerőt nem igazították hozzá.

1. **Lezárás után** a mondatok és a címkék nem módosíthatók, a program ellenőrzi az ujjlenyomatukat.
2. **Commitoljátok** a `tools/eval/text_risk/zarolas/vegso.json` fájlt. Szöveg nincs benne, csak ujjlenyomat és darabszám.
   Ez mutatja, mikor készült el a készlet. Minden mérés is bekerül ide.
3. **A `mer vegso --hibak` elhasználja a készletet.** Kiírja a hibás mondatokat (`hibak.csv`). Ha ezután javítjátok a
   felismerőt, a jelentés „NEM FÜGGETLEN EREDMÉNY” feliratot kap, és a végleges számhoz új készlet kell.

Fejleszteni tehát a `proba` készleten érdemes, a `vegso` hibáit csak a legvégén nézzétek meg.
A mondatok a gitbe nem kerülnek be. Készítsetek róluk mentést.

## Mit jelentenek a számok?

- **Érzékenység:** a kockázatos mondatok mekkora részére jelez.
- **Téves jelzés:** az ártalmatlan mondatok mekkora részére jelez.
- **95 %-os tartomány:** ennyire bizonytalan a szám a mondatok darabszáma miatt. A dolgozatba ezt is írjátok be.
- **Precizitás:** a jelzések mekkora része jogos. Függ attól, hány kockázatos mondat van a készletben, ezért a jelentés
  megbecsüli azt is, mi lenne, ha csak minden 100. vagy 20. üzenet volna kockázatos.
- **Cohen-kappa:** a címkézők egyetértése a véletlenen felül. 0,6 fölött általában jónak számít. Ha alacsony, a kategóriák
  leírásán kell pontosítani.

## Amit ez nem mér

- **Nem a valódi üzenetek aránya:** kitalált mondatok, nem egy gyerek valódi beszélgetései.
- **Mondatokat néz, nem beszélgetést.** A felismerő is csak a szövegmező tartalmát látja.
- A külön káromkodás-figyelmeztetést, a képfelismerőt és a telefon sebességét nem méri.
- A Kotlin tartalék-felismerőt sem, amely akkor fut, ha a Rust könyvtár nem tölthető be a telefonon.

## A 10 000 mondatos fejlesztői benchmark

Ez külön dolog, nem a ti készletetek: AI által írt mondatvázakból generált mondatok, a felismerő fejlesztéséhez.

| Mire jó | Parancs |
|---|---|
| A teljes benchmark | `python3 tools/eval/text_risk_bench.py` |
| Egy mondat magyarázata | `python3 tools/eval/text_risk_bench.py --mondat "Megöllek CS-ben"` |
| Az ellenőrző mondatok | `python3 tools/eval/text_risk_bench.py --friss` |
| Ugyanezek egy-egy elütéssel | `python3 tools/eval/text_risk_bench.py --elutes` |

A `runs/text-risk-bench/` mappába kerül az eredmény. A `teves_jelzesek.txt` és a `kihagyott.txt` minden hibás mondatnál
kiírja, melyik szabály hány ponttal döntött; a `naplo.jsonl` mind a 10 000 mondatot tartalmazza. 2 ponttól jelez az app.

**A dolgozatba ne ez a szám kerüljön.** Az egy vázból készült mondatok hasonlítanak egymásra, a vázak írója pedig látta a
szólistát. Két változat összehasonlítására jó: ugyanaz a mag mindig ugyanazt a 10 000 mondatot adja.

### Az ellenőrző mondatok

A `tools/eval/text_risk_bench_fresh.txt` mondatai előbb készültek, mint a körülírást felismerő szabályok, amelyeket
ellenőriznek. Utólag ne módosítsátok őket. Az első futás eredménye számít, utána a készlet már „látott”.

| Első futás | 4.3.1 | 4.3.2 szabályai |
|---|---|---|
| 1. kör: ismert téma, más szavakkal | 1 / 80 | 75 / 80 |
| 1. kör: új téma | 1 / 40 | 2 / 40 |
| 1. kör: ártalmatlan (téves jelzés) | 2 / 163 | 1 / 163 |
| 2. kör: ismert téma, más szavakkal | 3 / 39 | 37 / 39 |
| 2. kör: új téma | 1 / 18 | 1 / 18 |
| 2. kör: ártalmatlan (téves jelzés) | 0 / 45 | 0 / 45 |

Az 1. kör új témái közül a legtöbb azóta szabályt kapott, ezért ma már többet ismer fel belőlük. A tanulság: a
szabályok más megfogalmazásban is működnek, de csak olyan témára, amely benne van a táblázatban. Ez sem független
eredmény: a mondatokat és a szabályokat ugyanaz az AI írta.

### Elütések

A `--elutes` az ellenőrző mondatok egy-egy hosszabb szavába tesz egy hibát, és megnézi, megmarad-e a jelzés. Csak azokat
a kockázatos mondatokat veszi, amelyeket hibátlanul írva felismer. A hiba bármelyik szóba kerülhet, nem csak a fontosba.

| Elütés | 4.3.2 | 4.3.3 |
|---|---|---|
| felcserélt betű | 50,8 % | 86,6 % |
| kimaradt betű | 51,1 % | 68,1 % |
| fölösleges betű | 60,2 % | 79,9 % |
| mellényomott betű | 51,5 % | 71,1 % |
| ártalmatlan mondat, tévesen jelzett | 19 / 12 403 | 19 / 12 403 |

A téves jelzést valódi, emberek által írt mondatokon is mértük: a macOS magyar felületének 227 418 mondatán. A javítás
egyetlen új téves jelzést sem okozott. Mivel a védett szavak listája részben ebből a szövegből készült, külön próba is
volt: a lista a mondatok egyik feléből készült, a mérés a másik felén futott, és 111 491 mondatból 1 új téves jelzés
lett (a lista nélkül 163). Ez felületszöveg, nem csevegés, ezért a gyerekek üzeneteire csak közelítés.

**Új szó a szólistában?** Ha legalább 7 betűs, nézzétek meg, melyik valódi szó van tőle egy elütésre:
`cd SafeFrame-Android/rust-core && cargo run --release --example typo_collisions < szavak.txt`, ahol a `szavak.txt`
soronként egy helyesen írt magyar szót tartalmaz. A talált szókezdetek a `REAL_WORDS` listába kerülnek, mindkét fájlba.

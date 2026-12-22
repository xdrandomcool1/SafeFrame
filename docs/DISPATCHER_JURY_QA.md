# SafeFrame Diszpécser: a zsűri várható kérdései

> Rövid, vállalható válaszok a kód és a [PRIVACY.md](PRIVACY.md) alapján.
> **[ELLENŐRIZD]**: a tulajdonosnak a verseny előtt utána kell néznie vagy döntenie kell róla.
> Ha valamit nem tudsz: „Ezt nem mértük meg, ezért nem mondok számot.”

### 1. Ez be van kötve a rendőrséghez vagy a 112-höz?

Nem. Szimuláció, minden képernyőn ki van írva. Nem értesít senkit, és egységet sem küld. A térképen lévő intézmények
valósak, de csak tájékoztatnak. Valódi veszélyben a 112-t kell hívni, ezt a szemtanú oldal is kiírja.
Éles használathoz hivatalos partner, jogi megállapodás és folyamatos ügyelet kellene. Ezek közül ma egyik sincs meg.

### 2. Akkor mi működik belőle ténylegesen?

A gyerek SOS-e, a szülő riasztása, a diszpécser meghívása, az eset a térképen, a szemtanú jelentése és a chat valódi,
futó kód. Ami szimulált: a „Demo incidens” gyereke és maga a szolgálat, amely a diszpécser székében ülne.

### 3. Ki látja a gyerek adatait?

Alapesetben csak a család. Az üzenetek végponttól végpontig titkosítottak, a szerverünk nem tudja elolvasni őket.
Ha a szülő **meghívja** a diszpécsert, a diszpécser szervere megkapja annak a családnak a kulcsát. Ettől kezdve
technikailag olvasni tudja a család új üzeneteit. A program csak az SOS-t, a gyerek jelentkezését, a helyzetét és a
diszpécsernek írt üzeneteket használja, a többit eldobja. Ha a szülő eltávolítja, a kulcs törlődik a szerverről.

*Ha tovább kérdeznek:* az eset, a hely, a chat, a szemtanú fotója és szövege **olvasható formában** van a diszpécser
szerverén. A családkulcs egy külön szerveroldali titokkal van lezárva. Eltávolításkor a családkulcsot nem cseréljük le:
ez ismert, leírt korlát ([DISPATCHER_BRIDGE.md](DISPATCHER_BRIDGE.md)).

### 3/b. És ki léphet be a diszpécser felületére?

Csak akit az üzemeltető név szerint, egy szervhez felvett: regisztráció nincs, a belépéshez jelszó és hitelesítő kód
is kell, és naplózzuk, ki melyik esetet nyitotta meg. A helyi demó ettől eltér: ott egy közös, nyilvános token van, mert
minden adata kitalált. Állami szervvel ma nincs megállapodásunk, ezt ne sugalld.

### 4. Nem kémprogram ez? Mit tud róla a gyerek?

A képernyő képe és a begépelt szöveg nem hagyja el a telefont. Kockázatos üzenetnél a szülő kategóriát, súlyosságot és
időpontot kap, szöveget nem. A gyerek a saját telefonján, a „Mit lát?” oldalon bármikor megnézheti, mi látszik belőle.

*Mondjátok ki magatoktól:* a gyerek telefonja diagnosztikai adatot is küld nekünk (app csomagneve, felismerés típusa,
számok; kép és szöveg soha). Ez most nem kapcsolható ki, és a „Mit lát?” oldalon is szerepel.

### 5. A gyerek beleegyezik?

A csendes jelentkezést csak ő indíthatja, és ő fejezi be. Az SOS-t is ő küldi, megerősítés után. A diszpécser
meghívásáról viszont a szülő dönt; a gyerek onnan látja, hogy a „Ma” oldalán megjelenik a diszpécser kártyája.
Külön, a gyerektől kért beleegyezés a meghíváshoz ma nincs. **[ELLENŐRIZD]** Éles indulás előtt a GDPR szerinti jogalapot
és a gyerekekre vonatkozó korhatárt jogásszal kell tisztázni.

### 6. Mi van a téves vagy hamis riasztással?

Az SOS küldése előtt az app rákérdez, a widgeten is több lépés kell hozzá. A szemtanú csak egy adott eset linkjével tud
jelenteni, és egy címről percenként legfeljebb ötször. De **nem ellenőrizzük, ki a szemtanú és igaz-e a fotó**: ezt a
diszpécser dönti el, ezért van chat. Éles rendszerben szűrés és visszaélés-kezelés is kellene.

### 7. A szemtanú link nem veszélyezteti a gyereket?

A linkben nincs név, és a hely körülbelül egy kilométerre van kerekítve. A szemtanú nem látja a családnak írt üzeneteket
és a többi szemtanút sem. A kód az esethez tartozik, és a diszpécser dönti el, kinek mutatja meg. Aki viszont megkapja,
megtudja, hogy a környéken SOS történt. Ezért nem küldjük szét automatikusan senkinek, és az oldal kéri, hogy senki ne
avatkozzon közbe.

### 8. Mi történik, ha nincs internet?

A gyerek SOS-e a telefonon vár, az app kiírja, hogy „Úton van… (offline)”, és kapcsolat után elküldi. SMS-tartalék **nincs**,
ez valós hiányosság. A képernyővédelem internet nélkül is működik, mert a modell a telefonon fut.

### 9. Miben más, mint a Family Link, a Qustodio vagy az Apple Képernyőidő?

A magunkéról beszélünk: nálunk a képernyőt a telefonon futó AI figyeli, a szülő nem kap képet vagy szöveget, és az SOS
után nem csak értesítés jön, hanem közös felület, ahová a szülő és a helyszínen lévő ember is bekapcsolódhat.
Azok kiforrott, széles körben használt termékek, mi versenyprojekt vagyunk.
**[ELLENŐRIZD]** Ha konkrét összehasonlítást akartok mondani, aznap nézzétek meg a hivatalos oldalukat. Ne állítsátok, hogy
„ők ezt nem tudják”.

### 10. Mennyire pontos az AI?

Találati arányt nem mértünk, mert a teszteszközeink szándékosan nem használnak explicit képet. Téves takarást ártalmatlan
képernyőkön vizsgálunk. Hibázhat mindkét irányba, ezért nem váltja ki a szülői figyelmet. A modell a nyílt NudeNet 320n,
nem saját tanítás. A mi munkánk az, ami körülötte van: gyors futtatás telefonon, szűrés, a takarás pontos helye.

### 11. Mennyire meríti az akkumulátort?

A folyamatos képelemzés fogyaszt. A program mozgáskor sűrűbben, álló képnél ritkábban elemez, energiatakarékos módban
visszavesz. Hiteles, azonos telefonon mért fogyasztási számunk még nincs, ezért nem mondunk számot.
**[ELLENŐRIZD]** Ha a versenyig meg tudjátok mérni: [PERFORMANCE_BENCHMARK_GUIDE.md](PERFORMANCE_BENCHMARK_GUIDE.md).

### 12. Miből élne meg?

**[A TULAJDONOS DÖNTÉSE]** A repóban nincs üzleti terv, ezért ne improvizáljatok számot. Vállalható válasz: „Most a
működést bizonyítjuk. Két irányt látunk: családi előfizetés, vagy iskolákkal, gyermekvédelmi szervezetekkel közös szolgáltatás.
Reklámból és adatból nem akarunk élni."
**[ELLENŐRIZD]** A képfelismerő modell AGPL-3.0 licencű. Fizetős, zárt forrású kiadás előtt a licencet tisztázni kell.

### 13. Miért nem hívja fel egyszerűen a gyerek a 112-t?

Ha tudja, hívja, ez az első. Az SOS arra való, amikor nem tud beszélni, vagy a szülőnek kell tudnia róla. Nem a 112 helyett van.

### 14. Bírja ezt több ezer család?

A mostani felépítés nem erre készült. A diszpécser-híd családonként percenként 20–25 kérést küld, így egy relén nagyjából
8–10 meghívott családra elég. Demóhoz jó, élesben át kell tervezni. A családi alkalmazást ez a korlát nem érinti.

### 15. Meddig őrzitek meg a szemtanú fotóját?

Az éles szerveren a jelentés és a fotó 72 óra után törlődik. A böngésző küldés előtt újrarajzolja a képet, így a
fotóba mentett GPS és egyéb rejtett adat nem megy át. A biztonsági mentésben a szöveg még legfeljebb 14 napig megmaradhat. Maga az eset és a családdal váltott üzenet erre a törlésre nem
számít, azt az utolsó változás után 30 nappal töröljük. A mostani helyi demóban minden adat memóriában van, a fotók a leállításkor törlődnek.

---

## A tulajdonos teendői a verseny előtt

- [ ] 5. kérdés: jogalap és korhatár
- [ ] 9. kérdés: a versenytársak hivatalos oldalai, ha szóba hozzátok őket
- [ ] 11. kérdés: akkumulátor-mérés, ha lesz rá idő
- [ ] 12. kérdés: üzleti modell és a modell licence
- [ ] 15. kérdés: a 72 órás törlés kint van-e már az éles szerveren

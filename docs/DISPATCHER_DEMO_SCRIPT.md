# SafeFrame Diszpécser: demó forgatókönyv

> Kattintásról kattintásra, a 4.1.0 / relay 1.20.0 utáni állapot szerint. **Szimuláció:** nincs
> valódi segélyszolgálat, és a rendszer nem küld egységet. A teljes A) rész telefonos app nélkül megy.
> Próbáld el legalább kétszer, egyszer kikapcsolt Wi-Fi-vel is.

## Puska (nyomtasd ki)

| Mi | Érték |
| --- | --- |
| Indítás | `cd SafeFrame-Backend && bash scripts/demo-start.sh` |
| Dashboard | az a cím, amit a script kiír: `http://<a gép IP-je>:8080/dispatcher.html` |
| Tartalék cím, telefon nélkül | `http://localhost:8080/dispatcher.html` |
| Token | `demo-dispatcher-token-2026` |
| Sorrend | Belépés → Demo incidens → **Átveszem az esetet** → Szemtanú bevonása → jelentés → chat → Eset lezárása |
| Alaphelyzet | Ctrl+C, majd újra a script |

---

## 0. Otthon, a verseny előtt

1. `cd SafeFrame-Backend && npm ci` (egyszer, internettel).
2. `bash scripts/demo-start.sh`. A script mindig a nyilvános demó beállításokkal indul, a `.env`-hez nem nyúl.
   A „Fut.” sor után él a szerver.
3. Nyisd meg a dashboardot azon a gépen, amelyik a projektoron lesz, és játszd végig az A) részt.
4. **Telefon:** legyen ugyanazon a Wi-Fi-n, mint a gép. Az iskolai és vendéghálózat gyakran tiltja,
   hogy két eszköz lássa egymást. Biztosabb a saját hotspot: a gép és a telefon is arra csatlakozzon.
   Hálózatváltás után indítsd újra a scriptet, mert megváltozik a cím.
5. Állítsd ki a gépen az alvást és az értesítéseket. A böngésző nagyítása legyen 100%.
   Ellenőrzött felbontások: 1920×1080, 1440×900, 1280×720.

### Mihez kell internet?

| Elem | Internet nélkül |
| --- | --- |
| Szerver, belépés, esetek, chat, fotó, QR-kód | Működik. A gép és a telefon közös hálózata elég. |
| Térkép háttere (`tile.openstreetmap.org`) | Hiányzik. A dashboard kiírja, és városnevekkel, az intézmények pontjaival megy tovább. A szemtanú oldalon egy kör jelzi a környéket, arra is lehet koppintani. |
| Leaflet (térképkód), betűk, QR-készítő | Működik, a repóban van. |
| Intézmények, távolságok | Működik, a repóban lévő fájlból. |
| OSRM útvonaltervező | A dashboard nem használja. |
| Családi meghívó valódi telefonnal (B rész) | Nem működik, internet kell hozzá. |

A korábban megnézett térképrészeket a böngésző rövid ideig megőrzi, erre ne építs.

---

## A) Fő demó, telefonos app nélkül (kb. 2 perc)

### 1. Belépés (a zsűri előtt már legyen kész)

- Írd be a tokent → **Belépés**.
- **Látszik:** a térkép a nyitott esetekre áll. Jobbra a **Nyitott esetek**: Lili (demó) Budapest **SOS**,
  Marci (demó) Debrecen **SOS**, Hanna (demó) Szeged **Jelentkezés**. Alatta a **Lezárt esetek**: Áron (demó), Pécs.
- A „Jelentkezés” nem SOS: a gyerek maga kérte, hogy megjelenjen a térképen. Ezért homokszínű, nem piros.

### 2. Új SOS

- Kattints: **Demo incidens** (fent jobbra).
- **Látszik:** piros SOS jel hullámmal, lent „Új SOS: …”. Körülbelül két másodperc múlva a térkép magától
  ráközelít, és megnyílik az eset. **Ne kattints közben.**
- A gyerek neve és a helye véletlen: nyolc nagyváros egyikének legfeljebb 5 km-es környéke. Lehet, hogy
  mezőre esik, ne olvass fel utcanevet előre betanulva.
- Mutasd meg: a futó idő, a **Legközelebbi intézmények** (kattintásra a térkép is mutatja) és alatta a
  „Légvonalban mért távolság” felirat.

> „Szimulált SOS. Ugyanezen a felületen jelenik meg a valódi alkalmazásból érkező is, ha a szülő
> meghívta a diszpécsert."

### 2/b. Átvétel

- Kattints: **Átveszem az esetet**. E nélkül nem lehet szemtanút bevonni, írni és lezárni.
- **Látszik:** a piros „Új SOS” jelzésből zöld „Nálunk” lesz.

> „Az új esetet minden szerv látja. Aki átveszi, onnantól csak ő látja a részleteit."

### 3. Szemtanú

- Kattints: **Szemtanú bevonása**. Megjelenik a nagy QR-kód.
- **Telefonnal:** olvasd be a kamerával. **Telefon nélkül:** **Megnyitás kis ablakban**, és tedd a dashboard mellé.
- Ha sárga szöveg jelzi, hogy a cím csak ezen a gépen él, `localhost`-on nyitottad meg. Telefonhoz a script által
  kiírt IP-s cím kell.
- A szemtanú oldalon:
  1. **Fotó készítése** vagy **Nincs kamera? Demó fotó használata** → **Tovább**
  2. Koppints a térképre → **Tovább**. Az **A jelenlegi helyem** gomb `http://` címen nem működik (a böngésző
     tiltja), és a valódi helyetek úgyis messze lenne a demó esettől. Ha nincs térkép: **Csak a környék**.
  3. Pár szó, például: „Egy kislány piros kabátban, egyedül áll.” Név nem kell. → **Jelentés küldése**
- **Látszik a dashboardon** 1–3 másodpercen belül: „Új szemtanú-jelentés érkezett.”, a fotó a **Szemtanúk** alatt,
  a távolsága az esettől, és egy kamera jel a térképen. A fotóra kattintva nagyban is megnyílik (kattintásra bezárul).

> „Nem kellett alkalmazás és regisztráció. A linkben nincs benne a gyerek neve, és a helye is csak
> körülbelül egy kilométerre kerekítve."

### 4. Üzenetváltás

- Dashboard, **Üzenetek**: „Köszönjük! Merre indult?” → **Küldés**.
- A telefonon néhány másodpercen belül megjelenik. Válasz: „A park felé, lassan megy.” → küldés gomb.
- Ha több szemtanú van, a gombokkal választod ki, kinek írsz. Új jelentésnél a legfrissebb lesz kijelölve.

### 5. Lezárás

- **Eset lezárása** → válaszd: **A gyerek biztonságban van** → **Lezárom**.
- **Látszik:** „Az eset lezárva.”, a térkép visszaáll az áttekintésre, az eset a **Lezárt esetek** közé kerül.

### Ha a zsűri is kipróbálná

Hagyd kint a QR-kódot (az első új jelentésnél magától bezárul, a gombbal újra megnyitható). Egy IP-címről percenként
legfeljebb 5 jelentés mehet, több telefonnál közös hotspoton ez nem gond, mert mindegyiknek saját címe van.
A feltöltött képek a projektoron látszanak: csak olyan közönségnél add ki a kódot, ahol ez vállalható.
A demó leállításakor a beküldött fotók törlődnek a gépről.

---

## B) Kiegészítés valódi telefonokkal (csak ha előtte végigpróbáltátok)

Ehhez a helyi demó **nem elég**: a szülő app csak `https://` című meghívót fogad el, és a telefonoknak ugyanazt a
relét kell használniuk, mint a dashboardnak. Vagyis a nyilvános relé dashboardja kell, a saját titkos tokenjével.
Azt a tokent ne vetítsd ki, és ne írd ebbe a fájlba.

Kell: Android telefon a gyereknek (iPhone-os gyerekapp nincs), Android vagy iPhone a szülőnek, 4.1.1-es Android /
4.1.0-s iOS app, már összepárosítva, internet mindkettőn, helymeghatározás bekapcsolva a gyereknél.

1. **Meghívó:** dashboard → **Család meghívása** → **Új meghívó link (15 perc, egyszer használható)**. QR-kód jelenik meg.
2. **Szülő:** **Beállítások → Család → Diszpécser (DEMÓ)**.
   - Android: **QR-kód beolvasása** → „Meghívod a diszpécsert?” → **Meghívás**.
   - iPhone: a meghívás gombja nyitja a kamerát, utána **Meghívás**. (Az iPhone-os képernyő szövege most változik,
     a verseny előtt nézzétek meg a telepített buildben.)
   - A dashboardon a **Meghívott családok** között megjelenik a gyerek.
3. **Csendes jelentkezés:** gyerek, **Ma** → **Megjelenés a diszpécser térképén** → **Megjelenek**. A dashboardon homokszínű
   „Jelentkezés”, a gyereknél „A diszpécser látja a helyzetedet”. Ez nem riaszt, a szülő sima értesítést kap.
   Vége: **Befejezés**.
4. **SOS:** gyerek, **Ma** → **SOS a szülőnek** → „Elküldöd az SOS-t?” → **Küldés**. A szülő telefonja **hangosan**
   riaszt, szólj előre. A dashboardon piros SOS. A híd 3 másodpercenként kérdez, ezért pár másodperc késés normális;
   ha nincs friss helyzet, az eset csak a következő helyadattal jelenik meg.
5. **Chat a családdal:** a dashboard **Üzenetek** részén válaszd a **Család** gombot. A válasz a gyerek „Ma” oldalán, illetve a
   szülő „Ma” oldalán, a diszpécser kártyáján írható.
6. **Lezárás:** a család appjaiban „Lezárva”, a gyereknél „A diszpécser lezárta az esetet”.
   A diszpécser lezárása nem zárja le a családon belüli SOS-t: azt a gyerek zárja le a **Lezárom az SOS-t** gombbal.
7. **Utána:** szülő, **Diszpécser eltávolítása**.

---

## Hibaelhárítás

| Tünet | Teendő |
| --- | --- |
| „A 8080-as port foglalt” | Már fut egy példány. Használd azt, állítsd le, vagy: `PORT=8090 bash scripts/demo-start.sh` |
| „Hiányoznak a csomagok” | `npm ci`, ehhez internet kell |
| „Hibás token” | Pontosan: `demo-dispatcher-token-2026`, szóköz nélkül |
| A telefon nem nyitja meg a QR-t | Más hálózat, vagy a hálózat elszigeteli az eszközöket. Saját hotspot, vagy **Megnyitás kis ablakban** |
| Macen a tűzfal rákérdez a bejövő kapcsolatra | Engedélyezd a `node`-nak, különben csak ez a gép éri el |
| „Melyik esethez tartozik?” a szemtanú oldalon | A cím végéről hiányzik az eset. Olvasd be újra a QR-t |
| „Most túl sok jelentés érkezik” | Percenként 5 jelentés mehet egy címről. Várj egy percet |
| „Kapcsolat hiba” fent | Leállt a szerver. Indítsd újra, majd lépj be. A frissen létrehozott esetek elvesznek |
| A meghívó „nem biztonságos (https) címre mutat” | A helyi demóval ez várt. Lásd a B) rész elejét |

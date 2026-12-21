# SafeFrame Diszpécser Rendszer — DEMO FORGATÓKÖNYV

> **Verseny-demo, lépésről-lépésre.** Ez a dokumentum végigvezeti a csapatot (és a zsűrit) a
> diszpécser rendszer minden képességén. A demo **élő adatok nélkül is működik** — minden
> incidens, egység, szemtanú és chat üzenet előre betöltött demo adat.
>
> **Olvasd végig előre, és próbéld el legalább egyszer a verseny előtt!**

---

## Gyors referencia (ezt nyomtasd ki / tedd ki magad mellé)

| Mi | Hol | Érték |
|----|-----|-------|
| Demo indítása | terminál | `cd SafeFrame-Backend && bash scripts/demo-start.sh` |
| Diszpécser dashboard | böngésző | `http://localhost:8080/dispatcher.html` |
| Szemtanú oldal (telefon) | telefon böngésző | `http://<A-GÉP-IP-CÍME>:8080/witness.html` |
| Diszpécser token | login mező | `demo-dispatcher-token-2026` |
| Részletes pitch | docs | `docs/DISPATCHER_PITCH.md` |

> **Telefon a demóhoz:** a telefonnak ugyanarra a Wi-Fi-re kell csatlakoznia, mint a demo gép.
> A gép IP-címét `ipconfig getifaddr en0` (macOS) vagy `hostname -I` (Linux) adja meg.
> Ha nincs telefon, a witness.html egy asztali böngésző szűk (mobil) ablakában is megy.

---

## 0. ELŐKÉSZÜLET (a verseny előtt, otthon)

**Mit kell bekapcsolni / előkészíteni:**

1. **Demo gép** (laptop): töltőn, Wi-Fi-re csatlakozva. Zárd be a felesleges appokat
   (csak a böngésző és a terminál legyen nyitva).
2. **Telefon** (szemtanú szerep): ugyanarra a Wi-Fi-re csatlakozzon. Böngésző legyen rajta nyitva.
3. **Projektor / megosztott képernyő**: a diszpécser dashboard menjen ki rá (teljes képernyő).
4. **Repo letöltve**, a `feature/dispatcher-system` branch-en.

**Indítás (egy parancs):**

```bash
cd SafeFrame-Backend
bash scripts/demo-start.sh
```

Ez a parancs:
- bemásolja a `.env.demo.example`-t `.env`-be (demo tokenek),
- feltölti a demo adatokat (`data/demo-seed.json`: 4 incidens, 3 egység, 3 szemtanú, chat, 12 POI),
- elindítja a szervert a `8080`-as porton,
- kiírja a demo URL-eket és a tokent.

**Ellenőrizd, hogy minden zöld:** a terminálban látnod kell a "Demo szerver indul" üzenetet és az URL-eket.

**Nyisd meg előre (hogy a demón ne kelljen keresgélni):**
- A demo gépen: `http://localhost:8080/dispatcher.html` (ez megy a projektorra)
- A telefonon: `http://<GÉP-IP>:8080/witness.html`

**Mit mondj közben a zsűrinek:**
> „A SafeFrame egy gyermekvédelmi rendszer, ami a gyerek telefonján futó AI-védelem SOS jelzéseit
> fogadja. Most a hozzá tartozó **diszpécser felületet** mutatom be, amivel a segélykéréseket
> valós időben, térképen lehet kezelni. Minden, amit látnak, demo adat — élő gyermek adatai nélkül."

---

## 1. DISZPÉCSER LOGIN

**URL:** `http://localhost:8080/dispatcher.html`

**Mit kell kattintani:**
1. A login mezőbe írd be a tokent: `demo-dispatcher-token-2026`
2. Kattints a **„Belépés"** gombra.

**Mit kell látni:**
- A dashboard betölt: bal oldalon az **incidenslista**, jobb oldalon a **térkép**.
- A térképen már látszanak a demo incidensek (Budapest, Debrecen, Szeged, Pécs) és a
  kórházak / rendőrőrsök ikonjai.

**Mit mondj a zsűrinek:**
> „A diszpécser token-alapú belépéssel azonosítja magát — ez nem jelszó, hanem egy
> gép-gép közötti kulcs, így a felület nem ad ki semmit illetéktelennek. Belépés után
> azonnal látja az összes nyitott segélykérést a térképen."

> **Tipp:** ha a login nem fogadja el a tokent, ellenőrizd, hogy a `demo-start.sh` lefutott-e
> (a `.env` benne van-e az `SF_DISPATCHER_TOKEN`). Újraindítás: Ctrl+C, majd `bash scripts/demo-start.sh`.

---

## 2. TÉRKÉP BEMUTATÁS — valós magyar POI-k

**Mit kell kattintani:** semmit — csak **mutasd a térképet**, és ha lehet, **nagyíts rá**
Budapestre, majd Debrecenre (görgetés / +/- gombok).

**Mit kell látni:**
- **Kórház ikonok** (pl. Semmelweis Klinikák, Péterfy, Kenézy Debrecenben, SZTE Klinikák Szegeden, PTE Klinikák Pécsen).
- **Rendőrőrs ikonok** (pl. BRFK Teve utca, Hajdú-Bihar MRFK, Csongrád MRFK, Baranya MRFK).
- Ezek **valós magyar intézmények valós koordinátákkal** — nem kitalált pontok.

**Mit mondj a zsűrinek:**
> „A térkép nem üres vászon: **valós OpenStreetMap-adatokra** épül. Látják a magyar kórházakat
> és rendőrőrsöket — a diszpécser pontosan tudja, honnan tud egységet küldeni, és hova kell
> a sérültet vinni. Ez a helyismeret éles helyzetben perceket spórol."

---

## 3. DEMO SOS INCIDENS — a „Demo incidens" gomb

**Mit kell kattintani:**
1. A dashboardon kattints a piros **„Demo incidens"** gombra.
2. (Ha felugrik egy város-választó, válaszd **Budapest**-et — vagy hagyd az alapértelmezettet.)

**Mit kell látni:**
- Egy **új, pirosan pulzáló incidens-pont** jelenik meg a térképen (Budapest, Deák Ferenc tér).
- Az incidenslista tetején megjelenik az új incidens: **„Demo Gyerek – Budapest"**, státusz: **aktív**.
- A részletekben látni: alias, cím, időbélyeg, súlyosság.

**Mit mondj a zsűrinek:**
> „Ez a gomb egy beérkező **SOS jelzést** szimulál — pontosan úgy, mintha egy gyerek telefonja
> küldené a SafeFrame appból. A diszpécser a másodperc törtrésze alatt látja a térképen,
> **valós koordinátával**. Nincs szükség élő gyerekre a bemutatóhoz — a rendszer ugyanazt az
> útvonalat járja be, mint élesben."

---

## 4. EGYSÉG KÜLDÉS — rendőrautó + mentő a térképen

**Mit kell kattintani:**
1. Kattints az imént létrehozott **budapesti incidensre** a listában (vagy a térképen a pontra).
2. A részletek panelben kattints a **„Rendőrautó küldése"** gombra.
3. Kattints a **„Mentő küldése"** gombra.

**Mit kell látni:**
- Két **új ikon** jelenik meg a térképen: egy **rendőrautó** és egy **mentő**.
- Az ikonok **mozognak** — a rendőrőrs / kórház felől **az incidens pontja felé** haladnak
  (szimulált, valós idejű mozgás a térképen).
- Az incidens státusza **„egység úton"**-ra vált.

**Mit mondj a zsűrinek:**
> „A diszpécser egy kattintással **rendőrautót és mentőt** rendel a helyszínre. Az egységek
> **élőben mozognak a térképen** — a diszpécser látja, hol járnak, mikor érnek oda.
> A mozgás szimulált, de a logika ugyanaz, mint éles GPS-követésnél."

> **Tipp:** a seed eleve küldött egységeket a **debreceni** incidenshez — ha a budapesti mozgás
> túl gyors lenne, mutasd a debrecenit, ott már úton vannak.

---

## 5. SZEMTANÚ JELENTÉS — witness.html telefonon

**URL (telefonon):** `http://<GÉP-IP>:8080/witness.html`

**Mit kell kattintani (a telefonon):**
1. Nyisd meg a witness.html-t.
2. (Ha kéri) engedélyezd a **helymeghatározást** és a **kamerát** — vagy válaszd a
   **„Demo fotó"** / placeholder opciót, ha nincs kamera.
3. Kattints a **„Fotó készítése"** / fotó-választó gombra → válaszd ki az egyik
   **placeholder fotót** (vagy készíts egyet).
4. Kattints a **„Jelentés küldése"** gombra.

**Mit kell látni:**
- A telefonon: „Köszönjük, a jelentését továbbítottuk a diszpécsernek."
- **A dashboardon (projektoron):** megjelenik az új **szemtanú-jelentés** az incidensnél —
  a **fotóval** és a **helykoordinátával**, egy új pont a térképen.

**Mit mondj a zsűrinek:**
> „Nem csak a gyerek, hanem **bárki a környezetben** — egy szemtanú — is tud jelenteni.
> A telefonjáról **fotót és pontos helyet** küld, ami azonnal megjelenik a diszpécser
> dashboardján. Így a diszpécser **szemeket kap a helyszínre**, mielőtt odaérne az egység."

> **Tipp:** ha nincs telefon, nyisd a witness.html-t a gépen egy **szűk böngészőablakban**
> (mobil nézet), és onnan küldd a jelentést — a dashboardon ugyanúgy megjelenik.

---

## 6. CHAT — diszpécser ↔ szemtanú

**Mit kell kattintani:**
1. A dashboardon nyisd meg az incidens **chat paneljét**.
2. Írj egy üzenetet a szemtanúnak, pl.: *„Látja a férfit? Milyen irányba ment?"* → **Küldés**.
3. **A telefonon** (witness.html) nyisd meg a chatet, és válaszolj:
   *„Igen, látom. A Dohány utca felé ment."* → **Küldés**.

**Mit kell látni:**
- A dashboardon megjelenik a szemtanú **válasza** (szinte azonnal).
- A telefonon megjelenik a diszpécser **kérdése**.
- A chat **kétirányú és valós idejű**.

**Mit mondj a zsűrinek:**
> „A diszpécser **közvetlenül kommunikálhat a szemtanúval** a böngészőből — nem kell telefonálni.
> Kérdezhet, tájékoztathat, és a szemtanú válasza **azonnal** megjelenik. Ez a kétirányú,
> valós idejű csatorna teszi lehetővé a pontos helyzetképet."

---

## 7. STÁTUSZ FRISSÍTÉS — „Egység a helyszínen"

**Mit kell kattintani:**
1. A dashboardon az incidensnél kattints a **„Egység a helyszínen"** státusz-gombra
   (vagy válaszd a státusz-legördülőből az **„A helyszínen"** opciót).

**Mit kell látni:**
- Az incidens státusza **„a helyszínen"**-re vált (színe is változik, pl. sárgára).
- Az egység-ikonok **megállnak** az incidens pontjánál.
- (Ha be van kötve a család app-ja:) a **család / szülő appja értesítést kap** a státuszról.

**Mit mondj a zsűrinek:**
> „Amikor az egység **megérkezik**, a diszpécser egy kattintással frissíti a státuszt.
> Ezt a rendszer **továbbítja a család felé** — a szülő látja, hogy a segítség megérkezett.
> A státusz-váltás minden szereplőnél **szinkronban** történik."

---

## 8. LEZÁRÁS — incidens megoldva

**Mit kell kattintani:**
1. Kattints a **„Incidens megoldva"** / **„Lezárás"** gombra.
2. (Ha megerősítést kér,) erősítsd meg.

**Mit kell látni:**
- Az incidens státusza **„megoldva"**-ra vált (zöldre / szürkére), a pulzálás megszűnik.
- Az incidens **lekerül az aktív listáról** (vagy az „lezárt" fülre kerül).
- A térképen a pont **elhalványul / eltűnik** az aktív rétegből.

**Mit mondj a zsűrinek:**
> „Az incidens **lezárásával** a teljes életciklus bezárul: beérkezett SOS → egység küldése →
> szemtanú bevonása → chat → helyszíni megérkezés → **megoldás**. Minden lépés **naplózott**,
> visszakövethető. Ez a teljes, auditálható folyamat — nem csak egy riasztás, hanem egy
> **végigvitt segélyhívás-kezelés**."

---

## Zárás — mit vigyél el a zsűrinek (30 másodperc)

> „A SafeFrame diszpécser rendszere a gyermekvédelmi SOS jelzéseket **valós idejű,
> térképes segélyhívás-kezeléssé** alakítja: valós magyar POI-adatokkal, szimulált
> egység-követéssel, szemtanú bevonással fotóval és helyadattal, kétirányú chattel és
> auditálható státusz-életciklussal. Mindez **meglévő, E2E-titkosított SafeFrame
> infrastruktúrára** épül — és **élő gyermek adatai nélkül** is teljes körűen bemutatható."

---

## Hibaelhárítás (ha valami nem megy a demón)

| Tünet | Megoldás |
|-------|----------|
| A dashboard nem tölt be | Fut a szerver? `bash scripts/demo-start.sh` újra. |
| A token nem fogadja el | A `.env`-ben legyen `SF_DISPATCHER_TOKEN=demo-dispatcher-token-2026`. |
| A telefon nem éri el a witness.html-t | Ugyanaz a Wi-Fi? Jó az IP-cím? (`ipconfig getifaddr en0`) |
| Nem mozognak az egységek | A seed lefutott? Nézd meg a debreceni incidenst (ott eleve úton vannak). |
| A fotó nem jelenik meg | A `data/witness-photos/demo-*.jpg` fájlok léteznek? (`npx tsx scripts/make-demo-photos.ts` újragenerálja) |
| Minden "üres" | Futtasd a seed-et: `npx tsx scripts/demo-seed.ts`, majd indítsd újra a szervert. |

---

## Fájlok, amik a demóhoz kellenek (a repóban)

```
SafeFrame-Backend/
  .env.demo.example              # demo tokenek (CSAK demóra!)
  scripts/
    demo-start.sh                # egyparancsos indító
    demo-seed.ts                 # demo adatok feltöltése (idempotens)
    make-demo-photos.ts          # placeholder fotók generálása
    lib/
      tiny-jpeg.ts               # függőség-mentes JPEG encoder
      demo-data.ts               # a demo törzsadatok (POI-k, incidensek…)
  data/
    demo-seed.json               # a seed által írt demo adat (generált)
    witness-photos/
      demo-1.jpg … demo-4.jpg    # placeholder szemtanú fotók
docs/
  DISPATCHER_DEMO_SCRIPT.md      # ez a fájl
  DISPATCHER_PITCH.md            # 2 perces pitch vázlat
```

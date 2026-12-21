# SafeFrame Diszpécser — 2 PERCES PITCH VÁZLAT

> **Cél:** 2 percben meggyőzni a zsűrit. Ez a dokumentum a beszéd vázlata —
> a hozzá tartozó élő demo a `docs/DISPATCHER_DEMO_SCRIPT.md` szerint megy.
> **[diasor / élő demo]** jelöli, mikor mit mutass.

---

## 0:00–0:20 — A PROBLÉMA (horog)

**[dia: egy gyerek telefonja, SOS gomb]**

> „Képzeljék el: egy gyereket zaklatnak az utcán. Megnyomja a SafeFrame SOS gombját.
> A riasztás eljut a szülőhöz — de **mi történik ezután?** Ki megy oda? Honnan?
> Hogy tudja a segítő, **hol** van pontosan a gyerek, és **mi** várja ott?
>
> A mai rendszerek itt megállnak: egy riasztás, egy értesítés — és **kész**.
> Mi ezt a szakadékot zárjuk be."

---

## 0:20–0:50 — A MEGOLDÁS (mit csinál a rendszer)

**[élő demo indul: dispatcher.html, térkép]**

> „A SafeFrame **diszpécser rendszere** a SOS jelzést **valós idejű, térképes
> segélyhívás-kezeléssé** alakítja.
>
> Íme az élő felület: a térképen **valós magyar kórházak és rendőrőrsök** —
> OpenStreetMap-adatok, nem kitalált pontok. **[rámutat a POI-kra]**
>
> Egy SOS beérkezik — **[Demo incidens gomb]** — és a diszpécser **egyetlen
> kattintással rendőrautót és mentőt** küld, amelyek **élőben mozognak a térképen**
> a helyszín felé. **[mutasd a mozgó ikonokat]**"

---

## 0:50–1:20 — AMI MEGKÜLÖNBÖZTET (3 újdonság)

**[dia: 3 ikon/pont]**

> „Három dologban mások vagyunk, mint a versenytársak:
>
> **1. Valós helyadataink.** Nem demó-koordináták — **valós magyar intézmények,
> valós OSM-pozíciók**. A diszpécser pontosan tudja, honnan küld egységet.
>
> **2. A meglévő titkosítás megmarad.** A SafeFrame **end-to-end titkosított**
> családi infrastruktúrájára épülünk — a diszpécser réteg **nem gyengíti** a
> meglévő adatvédelmet, hanem **kiegészíti** azt egy operatív felülettel.
>
> **3. Szemtanú-bevonás.** **[telefon felemelése]** Bárki a környezetben
> **fotót és pontos helyet** küldhet — ami **azonnal** megjelenik a dashboardon.
> A diszpécser **szemeket kap a helyszínre**, és **chaten** kérdezhet vissza."

**[élő demo: witness.html fotó küldése → megjelenik a dashboardon; chat oda-vissza]**

---

## 1:20–1:40 — A TELJES ÉLETCIKLUS (auditálhatóság)

**[élő demo: státusz „a helyszínen" → „megoldva"]**

> „A teljes folyamat **végigkövethető és auditálható**: beérkezett SOS →
> egység küldése → szemtanú jelentése → chat → helyszíni megérkezés → **lezárás**.
> Minden státusz-váltás **szinkronban** megy végbe minden szereplőnél — a diszpécsernél,
> a szemtanúnál és a **család appjában** is. Nem egy riasztás, hanem egy
> **végigvitt segélyhívás-kezelés**."

---

## 1:40–2:00 — ZÁRÁS (miért nyerünk)

**[dia: SafeFrame logó + elérhetőség]**

> „A SafeFrame már most **működő gyermekvédelmi termék** — AI-alapú képernyő-védelemmel,
> E2E-titkosított családi szinkronnal, többplatformos appokkal. A diszpécser rendszer
> ezt emeli **operatív, valós idejű segélyhívás-kezelés** szintre.
>
> És a legjobb: **mindezt élő gyermek adatai nélkül is teljes körűen bemutattuk** —
> a demo ugyanazt az útvonalat járja be, mint az éles rendszer.
>
> **Köszönöm a figyelmet — kérdések?**"

---

## Gyors tippek a előadáshoz

- **Ne siess.** A 2 perc szűk — a demóban csak a **fő útvonalat** mutasd
  (incidens → egység → szemtanú fotó → chat → lezárás), a részleteket hagyd a kérdésekre.
- **Ha valami elromlik a demón:** van **seed-elt tartalék** (a debreceni incidensnél
  eleve úton vannak az egységek, a budapestinél eleve van chat) — nyugodtan mutasd azt,
  és mondd: „íme a rendszer működés közben".
- **A zsűri kérdezni fog a adatvédelemről.** Kulcsüzenet: *„A diszpécser réteg a meglévő
  E2E-titkosított infrastruktúrára épül; a demo minden adata szintetikus, demo-* azonosítókkal."*
- **A „miért más" kérdésre** a 3 pont (valós POI, E2E megtartása, szemtanú+chat) a válasz.

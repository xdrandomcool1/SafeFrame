# SafeFrame Diszpécser: 2 perces pitch

> A beszéd és a hozzá tartozó mozdulatok. A kattintások részletesen: [DISPATCHER_DEMO_SCRIPT.md](DISPATCHER_DEMO_SCRIPT.md),
> a várható kérdések: [DISPATCHER_JURY_QA.md](DISPATCHER_JURY_QA.md).
> **Ez szimuláció.** Az első fél percben mondd ki, és ne mondj olyat, ami nincs a képernyőn.

**Indulás előtt a képernyőn:** a dashboard belépve, a „Nyitott esetek” lista látszik. A telefon (vagy a kis ablak) kéznél.

---

## 0:00–0:20 · A helyzet

**[a térkép áll, még ne kattints]**

> „Egy gyerek bajban van, és megnyomja az SOS gombot. A szülő telefonja megszólal.
> Csakhogy a szülő húsz kilométerre van. Aki segíthetne, az ott áll a gyerek mellett
> az utcán, és nem tud semmiről.
>
> Mi ezt a két embert kötjük össze."

## 0:20–0:40 · Megérkezik az SOS

**[„Demo incidens”; várd meg, amíg a térkép magától ráközelít, majd „Átveszem az esetet”]**

> „Ez a SafeFrame diszpécser felülete. Szimuláció: nincs mögötte valódi rendőrség, és
> egységet sem küld. Most érkezett egy SOS. Látjuk, hol van, mióta tart, és mi van a közelben:
> a legközelebbi kórház, rendőrség és mentőállomás, valós OpenStreetMap-adatból, légvonalban mérve."

## 0:40–1:20 · A szemtanú

**[„Szemtanú bevonása”: megjelenik a nagy QR-kód; olvasd be, vagy kérj meg rá egy zsűritagot]**

> „Aki a közelben van, beolvassa ezt a kódot. Nem kell alkalmazás, nem kell regisztráció."

**[telefonon: fotó → Tovább → koppintás a térképre → Tovább → Jelentés küldése]**

> „Fotó, hely, pár szó. És már itt is van."

**[a jelentés megjelenik; írd be: „Merre indult?” → Küldés; a telefonon válaszolj]**

> „A diszpécser visszakérdez, a szemtanú válaszol. A szemtanú nem látja a gyerek nevét, és nem
> látja azt sem, amit a családnak írunk."

## 1:20–1:45 · Ami mögötte van

**[vissza a dashboardra]**

> „A SafeFrame ma is működő alkalmazás: a gyerek telefonján futó AI eltakarja a káros képet, és
> a képernyő tartalma soha nem hagyja el a telefont. A család üzenetei végponttól végpontig
> titkosítottak.
>
> Diszpécsert csak a szülő hívhat be, gyerekenként, és bármikor eltávolíthatja. Amíg bent van,
> látja az SOS helyét és a neki írt üzeneteket. Ez tudatos csere, ezért a szülő dönt róla."

## 1:45–2:00 · Zárás

**[„Eset lezárása” → „A gyerek biztonságban van” → „Lezárom”]**

> „Az eset lezárva. A riasztás eddig egy értesítés volt. Nálunk egy beszélgetés, a helyszínről.
> Köszönjük, kérdezzenek!"

---

## Amit ne mondj, mert nem igaz

| Ne mondd | Mondd helyette |
| --- | --- |
| „Rendőrt / mentőt küldünk” | „A legközelebbi intézmény látszik. Nem értesítjük őket.” |
| „A diszpécser rész is végponttól végpontig titkosított” | „A családi posta titkosított a reléig. A meghívott diszpécser szervere kulcsot kap, és az esetet, a fotót és a chatet olvasható formában tárolja.” |
| „Hitelesített auditnapló” | „Naplózzuk, ki lépett be és ki melyik esetet nyitotta meg.” Külső fél nem ellenőrizte. |
| „Állami szervek használják” | „Úgy készült, hogy csak kijelölt szervek férjenek hozzá. Ma egyik sem használja.” |
| „Az összes magyar kórház rajta van” | „Több mint 800 pont az OpenStreetMapből.” Az adat nem teljes, és nem hivatalos. |
| „Ilyet más nem tud” | Csak azt állítsd, amit a saját rendszerünkről megmutattál. |
| „Az AI x %-os pontosságú” | „Találati arányt nem mértünk, ezért nem mondunk számot.” |

## Ha elakad valami

- **Nem jön a telefon:** ugyanabban a QR-ablakban „Megnyitás kis ablakban”.
- **Nincs internet:** a felület ezt kiírja, és városnevekkel megy tovább. Mondd ki te is.
- **Semmi sem megy:** nyisd meg **Lili (demó)** esetét. Ott már van jelentés, fotó és üzenetváltás.

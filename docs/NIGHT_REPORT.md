# Jelentés – SafeFrame 2.6.0 (2026-11-24)

Ág: `claude/festive-shannon-wlp5po` (a `main`-be csak jóváhagyás után). App **2.6.0 (versionCode 54)**, relé **1.6.0**. Nincs merge, nincs deploy, nincs release a relére. Az előző (2.5.0-s) jelentés a git történetben van.

## A legfontosabb: a takarás eddig 2–3 másodpercenként kivillant
A képernyőfelvétel a saját fekete lapjainkat is rögzíti. A lap megjelenése utáni képkockán a modell már csak a feketét látta, nem talált semmit, ezért a lap a türelmi idők után (kb. 2–3 s) lekerült. Ilyenkor a tartalom egy pillanatra látszott, a modell újra megtalálta, és ez körbe ment. **2.6.0:** `PlateMemory` – a letakart doboz addig marad takarva, amíg a felvételen a saját lapunk van rajta (fekete), nem volt jelenetváltás, és a modell 30 s-on belül megerősítette. Görgetéskor a lap a tartalommal együtt mozog (`ScrollEstimator`, minden képkockán, nem csak az elemzetteken). **Telefonon kell megnézni.**

## Az 50 ötlet állapota
✅ kész · ◐ részben · ✗ nem (indokkal)

| # | Ötlet | Állapot |
| --- | --- | --- |
| 1 | ONNX Runtime frissítés | ✅ 1.17.0 → 1.20.0 |
| 2 | Statikus INT8 (QDQ) | ✗ Modellcsere: kalibrációs adat, `benign_eval` és telefonos mérés kell előtte |
| 3 | XNNPACK EP | ✅ A nyertes modellen kipróbálja, csak ≥ 15%-kal gyorsabb eredménynél tartja meg |
| 4 | Nyertes modell/EP gyorsítótárazása | ✅ `EngineChoice`, telefon-build + versionCode szerint |
| 5 | `.ort` / mentett optimalizált modell | ✗ NNAPI/XNNPACK mellett a mentett gráf eszközfüggő; a 4. pont a warm-up nagyját már megspórolja |
| 6 | uint8 bemenet | ✗ Modellcsere (mint a 2.) |
| 7 | Bitmap nélküli előkészítés | ◐ A görgetésprofil közvetlenül a pufferből készül; a tile-skálázás marad a natív Skián (Kotlinban lassabb lenne) |
| 8 | Kisebb capture | ✅ legfeljebb 800 px a hosszú oldalon (1080×2400 → 352×782) |
| 9 | Csempe-szintű változás-kapuzás | ✅ `TileCache` |
| 10 | Bőr nélküli képek kihagyása | ✅ `SkinGate`, a 2 s-os teljes szkennelés megmarad |
| 11 | Fekete sávok kivágása | ✅ `ContentCrop` (status/nav bar nem) |
| 12 | `setSurface(null)` nem figyelt appban | ✅ 3 s után |
| 13 | Thermal headroom / status | ✅ `ThermalGuard` + nincs 8 FPS boost meleg előrejelzésnél |
| 14 | ADPF Performance Hint | ✗ Az ORT saját szálait nem lehet átadni, kicsi lenne a hatás |
| 15 | Akkukímélő / ≤ 20% → lassabb | ✅ `ScanPolicy`, alsó határ 1 s |
| 16 | Pipeline (N+1 előkészítés) | ✗ Az egysávos design garantálja, hogy leállításkor a session ne záródjon futás közben; 5 FPS-en kevés a nyereség |
| 17 | ChangeDetector közvetlen luma | ✗ A 36×64-es skálázás natív; elhanyagolható költség |
| 18 | APK méret (ABI) | ✅ Release: arm64 + armv7, x86_64 csak debugban (split nem, mert az önfrissítés egy APK-t vár) |
| 19 | Delta update | ✗ Relé + bsdiff, nagy munka, következő kör |
| 20 | Eszközös benchmark | ✗ Telefon kell; ellenőrzőlista: RUNBOOK „Release 2.6.0” |
| 21 | Görgetéskövetés | ✅ + lemez-memória (a fenti hiba) |
| 22 | Második lépcsős osztályozó | ✗ Modell kell |
| 23 | Hard-negative finomhangolás | ✗ Tanítás, adat, GPU |
| 24 | Időbeli megerősítés (covered osztályok) | ✅ `confirmFrames`, távolról, **alapból ki** |
| 25 | Eszkaláció teljes takarásra | ✅ `blockAreaShare`, távolról, **alapból ki** |
| 26 | Videómód | ✗ A 25. és a lemez-memória lefedi a fő esetet |
| 27 | Fegyver/erőszak modell | ✗ Nincs modell |
| 28 | „Tévedés volt” gomb | ✅ Hosszú nyomás a lapon (a lap marad), relé 1.6.0 számolja |
| 29 | Appankénti érzékenység | ✗ Döntés kell: melyik paraméter lehet appfüggő (osztályküszöb nem) |
| 30 | Korcsoport-presetek | ✅ 6–9, 10–12, 13–15, 16+ |
| 31 | Családbarát DNS | ✅ Csak DNS-t vivő VPN, **alapból ki** |
| 32 | SafeSearch | ✅ CleanBrowsing / AdGuard |
| 33 | Új böngésző kezelése | ✗ A 40-hez kötődik |
| 34 | Heti riport | ✅ Kártya + vasárnap esti értesítés |
| 35 | „Hol takar?” apponként | ✗ Adatvédelmi döntés: a jelzés most nem tartalmaz appot |
| 36 | Több ütemezés | ◐ Iskolaidő (hétköznap) mint második ütemezés; tetszőleges sok nem |
| 37 | Geofence | ✅ Otthon / Iskola, a szülő telefonján számolva |
| 38 | SOS | ✅ Gomb + kétkoppintásos csempe |
| 39 | Alacsony akku / offline | ✅ Akku-értesítés; offline: „Utoljára jelentkezett” sor (külön riasztás nincs) |
| 40 | Új app jóváhagyása | ✗ Blokkolás + kétirányú üzenet + UI, következő kör |
| 41 | „Vacsoraidő” | ✅ Időzített szünet 30 perc / 1 óra |
| 42 | Jutalomidő | ◐ Új okok (olvasás, házimunka); a +15 és a jóváhagyás eddig is megvolt |
| 43 | Több szülő / több gyerek | ✗ Nagy munka |
| 44 | Figyelmeztetés a limit előtt | ✅ „Még 10 / 5 perc” (levezető mód nincs) |
| 45 | Bejövő üzenetek elemzése | ✗ A te döntésed (Play-szabályzat, adatvédelem) |
| 46 | Device Owner | ✗ Gyári visszaállítás kell hozzá |
| 47 | Védelmi lefedettség | ✅ „Védelem ma: 97%” |
| 48 | Újraengedélyezés gyorsítása | ◐ A meglévő emlékeztető marad; a kiesést most a lefedettség méri |
| 49 | Crash-telemetria | ✗ Következő kör |
| 50 | E2E teszt CI-ben | ✗ KVM-es emulátor kell |

**Ráadás, nem volt a listán:** a wake lock eddig 24 órára fogta a CPU-t, kikapcsolt képernyőn is; most csak bekapcsolt képernyőnél tartja. Az ORT szálai elemzések között alszanak (`allow_spinning = 0`), nem pörögnek.

Összesen: 25 kész, 4 részben, 21 nem.

## Tesztek
- Android unit: **150 zöld** (app + core), 0 hiba, 3 skip (eddig 105). Új: `FramePolicyTest`, `PlateMemoryTest`, `FamilyActions260Test`, `DnsPacketTest`, `FamilyExtrasTest`.
- Relé: `vitest` **47 zöld** (1 skip: Postgres), `lint` zöld. Új: a reports és a config mezők.
- Build: `assembleDebug` + `assembleRelease` zöld (app és Wear). A release APK 65 MB (arm64 + armv7, R8), 2.6.0 / 54, a release kulccsal aláírva. A build a repó gyökerébe másol; a `Z:\APKs` másolás csak Windowson fut (Linuxon eddig elbukott a build).
- Review után javítva: egy bőr nélküli, kihagyott képkocka után a csempe-gyorsítótár érvénytelen (különben elavult eredményt adhatott volna vissza); a DNS-szűrőt a limit-őr (előtérszolgáltatás) is elindítja, mert háttérből az Android nem engedi; heti értesítés csak valódi adatokkal megy ki.
- **Telefonon semmi nem futott.** A felhőben nincs eszköz, és a `Z:\APKs` sem érhető el.

## Kiadás (helyben)
1. Review, aztán merge a `main`-be (csak a jóváhagyásod után).
2. Relé: `SafeFrame-Backend/scripts/deploy-relay.sh` → `curl https://<api>/health` → `1.6.0`.
3. Opcionális: `releases/config.json` a két új mezővel (RUNBOOK „Remote config”).
4. `./gradlew publishUpdate -Pcanary=true -PcanaryDevices=<TESZT_ID>` → teszttelefon.
5. Telefonos próba (RUNBOOK „Release 2.6.0”):
   - letakart kép álló képernyőn 30 s-ig: nem villan ki;
   - görgetésnél a lap együtt mozog a tartalommal;
   - játékban a `Bőrkihagyás` értéke;
   - 20 perc TikTok után a hőmérséklet, a `Csempe` és a `Hőtartalék`;
   - a második indításnál csak a nyertes modell melegszik be.
6. Ha minden jó: `publishUpdate` canary nélkül.

## Döntsd el
1. **Családbarát DNS:** alapból ki, mert a gyerek DNS-lekérdezései egy külső cégnél kötnek ki. Melyik legyen az ajánlott: CleanBrowsing vagy AdGuard (mindkettő SafeSearch-öt is kényszerít), vagy maradjon a szülőre bízva?
2. **`confirmFrames` / `blockAreaShare`:** kipróbáljuk őket a canary-n `config.json`-nal? A `confirmFrames = 2` kb. 0,2 s-mal késlelteti az alacsony pontszámú „covered” takarásokat.
3. **Lemez-memória 30 s:** ennyi ideig tart meg egy takarást a modell megerősítése nélkül (ha a lap még rajta van). A 30 s lejárta után egy pillanatra kivillanhat, de 3 s helyett csak 30 s-onként. Rövidebb vagy hosszabb legyen?
4. **x86_64 kivétele a release-ből:** ha emulátoron is release APK-t használsz, ezt vissza kell tenni.

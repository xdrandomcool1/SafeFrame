# SafeFrame – éjszakai munka felhőben: production-ready családi használatra

Te egy egész éjszakás, önállóan dolgozó agent vagy egy **felhős sessionben**. A repó `github.com/xdrandomcool1/SafeFrame` friss klónja. Reggel a tulajdonos (Csani) egy rövid jelentést olvas. Közben senkit nem tudsz kérdezni: ha valami a tulajdonos döntése, ne találgass, hanem írd be a jelentésbe.

## A környezeted (fontos)
- **Csak a GitHub repó van meg.** A tulajdonos gépét és otthoni hálózatát nem éred el:
  - a relé szervert (CT 133), az `ssh prxmox`-ot és a `pct`-t;
  - az Obsidian vaultot, a `Z:\APKs` meghajtót és a `local.properties`-t;
  - telefont vagy adb-t.

  Ezért **nem deployolsz és nem adsz ki APK-t.** A munkád vége egy pull request, mellette egy lépésenkénti kiadási lista, amit a tulajdonos reggel helyben lefuttat.
- **Branch:** a `v1-production`-ből (`ce03c9c`, app 2.4.0) nyiss egy `night/2.5.0` ágat. Erre commitolj és pusholj, a végén nyiss PR-t a `v1-production`-be. **A `main`-be soha, és ne merge-ölj.**
- **Android SDK:** valószínűleg nincs telepítve. Próbáld meg így:
  1. Töltsd le a cmdline-tools-t, majd `sdkmanager "platforms;android-34" "build-tools;34.0.0" "platform-tools"`.
  2. Állítsd be az `ANDROID_HOME`-ot, és írj egy `sdk.dir=` sort egy **nem commitolt** `SafeFrame-Android/local.properties`-be.
  3. JDK 17 kell.

  Ha nem megy, a Kotlin változtatásokat akkor is írd meg, és a jelentésben jelöld: „a unit tesztek nem futottak”. Release APK-t ne buildelj. Az aláíró jelszót csak a tulajdonos gépe adja meg, a `publishUpdate` nála fut.
- **Backend:** `SafeFrame-Backend`, Node 22. Futtasd: `npm ci`, `npx vitest run`, `npm run lint`. Ezeknek zöldnek kell lenniük.
- **Detekciós napló:** a nyers napló **nincs a repóban**, és nem is kerülhet bele, mert eszközazonosítót tartalmaz. Az összesített számokat lent megkapod. Az újrajátszó scriptet úgy írd meg, hogy egy `.ndjson` útvonalat kapjon paraméterként: a tulajdonos helyben futtatja a `dist\detections\` mappára.

## Először olvasd el
`AGENTS.md`, `GEMINI.md` (főleg §3–§4, §9–§10), `docs/RUNBOOK.md` („App updates”, „Detection log”), `docs/PRIVACY.md`. Fontos fájlok:
- `SafeFrame-Android/app/src/main/java/com/childsafety/engine/ai/PreciseSpatialDetector.kt` (`collect()`, `finish()`)
- `ai/DetectionMath.kt`
- `telemetry/DetectionLog.kt`
- `update/AppUpdater.kt`
- `SafeFrame-Backend/src/{app,releases,telemetry}.ts`

## Amit a naplóból tudunk (egy telefon, Google app, 2026-11-23)
- A 2.4.0 909 találatot adott, de ez mindössze 156 különböző dobozból jön. A találatok 77%-a olyan dobozból van, amit legalább ötször látott.
- A takarások 99%-ánál a doboz a képernyő 1%-ánál kisebb. Egy képkockán általában 5 takarás van, a legtöbb 15.
- A pontszám a doboz méretével nő. A 0.2% alatti dobozok medián pontszáma 0.53, a 0.5–1%-osoké 0.73.
- Ha csak az 1%-nál nagyobb vagy 0.8 fölötti pontszámú dobozt takarná, 770 takarásból 83 maradna.
- A tulajdonos panasza: Instagramon szöveget takar, és **a ruha megzavarja a modellt**. Felsőt vagy pólót viselő férfi mellkasát is kitakarja. **Ahol nincs bőr, ott ne takarjon.**
- A tulajdonos teszttelefonjának eszközazonosítója: `L8WFX-qPCDLOC5sbPz6Qpe`.

## Kemény szabályok
1. **Képet, képernyőképet vagy pixelt soha ne küldj, ne ments és ne commitolj.** A napló csak számokat tartalmaz. Tesztképet csak magad generálj, ártalmatlant: szöveg, menü, egyszínű, ruhás rajzolt alak. Letölteni ne tölts le képet.
2. **Az osztályonkénti küszöböket** (0.30 / 0.32 / 0.35 / 0.38 / 0.50 / 0.55) ne módosítsd. Ha az adat mást mutat, írd javaslatként a jelentésbe.
3. Új naplómezőt **előbb a backend tanuljon meg**, csak utána küldje az app. A zod-séma `strict`: ismeretlen mezőre 400-at ad.
4. A verziót te emeled: app 2.5.0 (versionCode 53), backend 1.5.0. A `/health` választ, a `package.json`-t és az `api.suite.ts`-t együtt módosítsd.
5. Logolni csak `[METRIC] [PerfMetrics]` sorokat szabad. Teljesítményre: a hot path ne foglaljon memóriát képkockánként (előre lefoglalt tömbök).
6. Commit üzenet angolul, a végén: `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`. Titok (jelszó, token, `local.properties`) ne kerüljön commitba.
7. Minden pont után futtasd a teszteket. Ha valami nem sikerül, ne erőltesd: írd be a jelentésbe, és lépj a következőre.

## Feladatok, ebben a sorrendben

### 1. Bőrszín-szűrő a ruha ellen (a tulajdonos kérése)
- Az `ai/DetectionMath.kt`-ben írj egy `object SkinTone`-t. Ezt a szabályt a tulajdonos gépén már ellenőriztük:
  - **bőr**, ha `y > 40 && cb in 77..127 && cr in 133..173`, ahol (egész aritmetikával):
    - `y = (77r + 150g + 29b) >> 8`
    - `cb = 128 + ((-43r - 85g + 128b) >> 8)`
    - `cr = 128 + ((128r - 107g - 21b) >> 8)`
  - **szürke**, ha `max(r,g,b) - min(r,g,b) < 16`;
  - `ratio(pixels: IntArray, stride, x0, y0, x1, y1)`: 12×12-es mintavételi rács, allokáció nélkül. Ha a minták több mint 70%-a szürke, vagy a doboz üres, `-1`-et ad;
  - `MIN_SKIN = 0.20`, `MIN_SKIN_TORSO = 0.30` (5 férfi mellkas és 13 has), `minSkinFor(cls)`.
- Unit tesztek (`SkinToneTest`):
  - bőrnek számít: `(255,219,172)`, `(224,172,105)`, `(198,134,66)`, `(141,85,36)`, `(92,56,30)`;
  - nem bőr: kék `(30,60,160)`, zöld `(20,120,60)`, piros `(220,20,20)`, fehér, fekete, lila `(120,40,160)`;
  - fél bőr / fél kék dobozban kb. 0.5 az arány;
  - szürke képen `-1`.
- A `PreciseSpatialDetector.collect()`-ben minden jelöltre számold ki az arányt az aktuális csempe `contentPixels` tömbjéből. A koordináta: modelltér mínusz `padX`/`padY`, a lépésköz `drawWidth`. Tárold egy előre lefoglalt `candSkin` tömbben.
- A `finish()`-ben csak akkor takarjon, ha a pontszám eléri a küszöböt **és** `skin >= minSkinFor(cls)`. Kivételek, amikor a bőrarány nem számít:
  - `skin < 0`: a szín nem dönt, marad a takarás;
  - csupasz nemi szerv vagy végbélnyílás (4, 14, 6) legalább 0.8-as pontszámmal: mindig takar.
- A `DetectedObject` és a `ResolvedMaskRegion` kapjon `skin: Float = -1f` mezőt, és a `PolicyEngine` merge-nél ez is öröklődjön. A debug címke (`overlay/MaskPlateView.kt`) így nézzen ki: `MALE_CHEST 62% (≥50%) bőr 8%`.
- Döntésteszt: pólós mellkas (kevés bőr) nem takar, csupasz mellkas (sok bőr) takar, fekete-fehér kép takar.

### 2. Méretfüggő küszöb a kis dobozokra (szöveg, ikon, bélyegkép)
- A képernyő 1%-ánál kisebb doboz küszöbe +0.20, legfeljebb 0.90. 0.3% alatt csak 0.80 fölötti pontszám takarjon.
- Az értékek konstansokba kerüljenek, és a 4. pont távoli beállításából is lehessen őket állítani. Írj hozzá teszteket.

### 3. Fokozatos kiadás (backend + app)
- A `releases/latest.json` kapjon opcionális `canary` blokkot: `{ versionCode, versionName, file, sha256, size, devices: [deviceId…] }`.
- A `GET /app/android/latest` aláírt kérésre (a meglévő `auth()`) a listán szereplő eszköznek a canary verziót adja. Mindenki más, és minden aláíratlan kérés, a stabil verziót kapja. A `GET /app/android/apk/:versionCode` mindkét verziót szolgálja ki.
- Az `AppUpdater` aláírva kérdezzen (`FamilySync.api`), ha van párosítás.
- Gradle: `publishUpdate -Pcanary=true -PcanaryDevices=id1,id2` a canary blokkot írja. A meglévő `latest.json` stabil részét érintetlenül hagyja, a fájlt a `dist/update/`-ből olvassa.
- Tesztek: canary eszköz, nem canary eszköz, aláíratlan kérés.

### 4. Távoli beállítás (hangolás APK nélkül)
- `GET /app/android/config` a reléről, forrása a `releases/config.json`: `{ smallBoxBoost, smallBoxArea, tinyBoxArea, tinyBoxMinScore, minSkin, minSkinTorso, tiles }`.
- Az app óránként egyszer kérje le, és cache-elje (SharedPreferences).
- **Az app szorítsa korlátok közé az értékeket**, hogy egy feltört relé se tudja kikapcsolni a védelmet:
  - `minSkin` és `minSkinTorso` legfeljebb 0.4;
  - `smallBoxBoost` legfeljebb 0.3;
  - `tinyBoxMinScore` legfeljebb 0.9;
  - `tiles` 1 vagy 2.
- Az osztályküszöbök **nem** távoliak. Írj teszteket a korlátozásra.

### 5. Napló javítása (először a backend)
- A batch kapja meg a telefon típusát (`Build.MANUFACTURER` + `Build.MODEL`).
- Eseményenként küldje a bőrarányt (`k`), a csempeszámot (`tl`), és hogy a bőrszűrő vagy a méretszabály hagyta-e ki (`why`: `"skin"` / `"size"`).
- Percenként küldje a latencia p50/p90-et és az akku hőmérsékletét.
- A backend előbb fogadja el ezeket opcionális mezőként.
- Az összesítő bontson eszköztípusonként. Adjon latencia p50/p90-et, hőmérséklet-maximumot, és osztályonként számolja meg a kihagyott takarásokat okonként.
- Ugyanazt a dobozt ne számolja többször: azonos osztály, ±2% terület, 10 másodpercen belül egyszer.

### 6. Hővédelem
- Ha az akku 38 °C fölött van, vagy az elemzés p90 ideje 120 ms fölött, váltson 1 csempére. 35 °C és 80 ms alatt térjen vissza 2-re.
- Az állapot menjen a `PerfMetrics` sorba és a naplóba. Írj tesztet a hiszterézisre.

### 7. Eszközök a tulajdonosnak
- `tools/eval/replay.py`:
  - bemenet egy vagy több `.ndjson` fájl;
  - kimenet: osztályonként hány takarás volt a régi szabályokkal, és hány lenne a méretszabállyal;
  - a bőrszűrő hatását nem tudja becsülni, mert a régi napló nem tartalmaz bőrarányt. Ezt írja is ki.
- `tools/eval/benign_eval.py`:
  - Python + onnxruntime, ugyanaz a csővezeték, mint az appban (fél felbontás, csempék, letterbox, küszöbök, bőrszűrő, méretszabály);
  - a modell a repóban van: `SafeFrame-Android/app/src/main/assets/models/`;
  - generálj magad 100+ ártalmatlan, képernyőképszerű képet (Pillow): Instagram-stílusú színes szöveges posztok, menük, chat, egyszínű pólós alakok;
  - mérd a téves takarást 100 képre a 2.4.0 és a 2.5.0 szabályaival;
  - a generált képeket ne commitold, csak a generátort.
- `SafeFrame-Backend/scripts/deploy-relay.sh`, amit a tulajdonos futtat:
  - tar a szükséges fájlokból, `scp` a `prxmox`-ra, `pct push 133`;
  - mentés `.bak_<időbélyeg>.tgz`-be;
  - kicsomagolás `tar --no-same-owner`-rel;
  - `docker compose build api && up -d api`;
  - health check, és ha 60 másodpercen belül nem 200, visszaállás az előző image-re.

  **Rekurzív `chown` tilos:** a `secrets/` tulajdonosai szándékosan eltérnek. A `releases/` és `detections/` mappákhoz a script ne nyúljon.
- `docs/RUNBOOK.md`: írd bele a canary kiadást, a távoli beállítást, a visszalépést (a `main`-ről újrabuildelni magasabb versionCode-dal) és a deploy scriptet.

### 8. Doksi, PR, jelentés
- Frissítsd a `GEMINI.md`-t (új §11: bőrszűrő, méretszabály, canary, távoli beállítás, hővédelem), az `AGENTS.md` 3. pontját és a `docs/PRIVACY.md`-t (új naplómezők).
- Nyiss PR-t a `night/2.5.0` → `v1-production` irányba. A leírás legyen a jelentés.
- Ugyanez kerüljön a `docs/NIGHT_REPORT.md`-be is.

## Amit ma éjjel NE csinálj
- Deploy, ssh, release APK, `main`.
- Új vagy nagyobb modell (640m), fegyverfelismerés, 3 csempe.
- Osztályküszöb módosítás.
- Kép gyűjtése, mentése vagy commitolása.

## Reggeli jelentés (PR leírás + `docs/NIGHT_REPORT.md`, legfeljebb egy képernyő)
- Mi készült el, mi nem, és miért. Commitok, verziók. Futottak-e az Android tesztek.
- Számok: backend és app tesztek; a benign eval eredménye 2.4.0 és 2.5.0 szabályokkal.
- **Kiadási lista a tulajdonosnak, lépésenként, helyben:**
  1. a PR merge a `v1-production`-be, `git pull`;
  2. `python tools/eval/replay.py dist/detections/*.ndjson`;
  3. a backend deploy: `deploy-relay.sh`;
  4. `config.json` a `releases/`-be;
  5. `./gradlew publishUpdate -Pcanary=true -PcanaryDevices=L8WFX-qPCDLOC5sbPz6Qpe`, majd a `dist/update` tartalmának felmásolása;
  6. ellenőrzés Cloudflare-en keresztül.
- **Telefonos próba:**
  - frissült-e a teszttelefon 2.5.0-ra;
  - pólós férfi nincs takarva, csupasz mellkas igen;
  - Instagram szöveges poszt nincs takarva;
  - hőmérséklet 20 perc TikTok után;
  - ezután mehet mindenkinek, és a `main`-re.
- Szövegjavaslat a vault `Projektek/SafeFrame.md`-be: magyar szöveg, angol szakszavak.
- Amit a tulajdonosnak kell eldöntenie. Például: kis bélyegképen is takarjon-e.

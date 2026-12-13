# Éjszakai jelentés – SafeFrame 2.5.0 (2026-11-23)

Ág: `night/2.5.0` → PR a `v1-production`-be (nincs merge, nincs deploy, nincs release APK). App **2.5.0 (versionCode 53)**, relay **1.5.0**.

## Elkészült (mind a 8 pont)
| Commit | Mi |
| --- | --- |
| `ea01fbb` | 1–2. `SkinTone` bőrszűrő + `SizeRule` méretszabály, `MaskRules.decide`, debug címke: `MALE_CHEST 62% (≥50%) bőr 8%`; osztályküszöbök változatlanok |
| `fed5ec9` | 3–4. relay: `canary` blokk a `latest.json`-ban, aláírt `GET /app/android/latest`, `GET /app/android/config` |
| `cf0470a` | 5. relay előbb: `device`, `k`, `tl`, `why`, percenkénti `perf`; összesítő telefontípusonként, okonként, 10 s-os duplikátumszűrés |
| `7ab9c7e` | 3–6. app: aláírt update-kérdés, `RemoteConfig` (óránként, SharedPreferences, korlátok), új naplómezők, `ThermalGuard` bekötve, `publishUpdate -Pcanary` |
| `3e70d6f` | 7. `tools/eval/replay.py`, `tools/eval/benign_eval.py` |
| `623f96b` | 7. `deploy-relay.sh` (backup, `--no-same-owner`, health, automatikus rollback, chown nincs) |
| `78ad921` | 8. GEMINI §11, AGENTS 3., RUNBOOK, PRIVACY |

**Tesztek:** backend `vitest` 46 zöld (1 skip: Postgres integráció), `lint` zöld. **Android unit tesztek futottak** (JDK 17 + SDK 34 a felhőben): 105 db (app 69 + core 36), 0 hiba, 3 skip; ebből 35 új (SkinTone 13, SizeRule 5, DetectionTuning 6, ThermalGuard 7, RemoteConfig 4). A `publishUpdate -Pcanary` logikáját egy ál-APK-val ellenőriztem, a `deploy-relay.sh`-t pedig docker/curl stubokkal (siker és rollback). Release APK nem készült.

**Benign eval** (150 generált ártalmatlan kép, a memóriában; téves takarás = legalább egy takarás a képen):

| | 2.4.0 szabályok | 2.5.0 szabályok |
| --- | --- | --- |
| INT8, seed 2026 | 20 kép (13,3%), 26 takarás | 18 kép (12,0%), 23 takarás |
| FP32, seed 2026 | 18 kép (12,0%), 24 takarás | 16 kép (10,7%), 21 takarás |
| INT8, seed 7 | 11 kép (7,3%), 13 takarás | 11 kép (7,3%), 13 takarás |

A bőrszűrő a testhez simuló pólón a `BREAST` téves takarások 3/4-ét levette. A maradék a nagy, bőrszínű, absztrakt foltokon van (`BUTTOCKS`); ezen a bőr- és a méretszabály szándékosan nem segít. **Korlát:** a rajzolt szövegre, menüre és chatre a modell egyik verzióval sem tüzel, így az Instagram-szöveg és a kis dobozok hatását csak a valódi napló mutatja meg (2. lépés lent).

## Nem készült el / eltérés
- A teszttelefon azonosítóját **nem írtam a repóba** (a napló sem kerülhet be ugyanezért). Lent `<TESZT_ID>` áll helyette; az értéke az éjszakai promptban, vagy a telefonon: Beállítások → Adatvédelem.
- Saját döntések: a távoli `smallBoxArea`/`tinyBoxArea` értékét is korlátoztam (≤ 0,02 / ≤ 0,006), különben „minden doboz tiny” beállítással ki lehetne kapcsolni a védelmet. A hővédelem a latenciát kétcsempés egyenértékben méri (idő / csempe × 2), különben 1 csempén mindig gyorsnak látszana, és oda-vissza kapcsolgatna.

## Kiadási lista (helyben)
1. PR merge a `v1-production`-be, `git pull`.
2. `python tools/eval/replay.py dist/detections/*.ndjson`. A te becslésed („csak 1% fölött vagy 0,8 fölött”) 770 → 83 volt. A 2.5.0 enyhébb: 0,3–1% között „küszöb + 0,20” kell, ezért több marad. A bőrszűrő hatását ez nem mutatja.
3. `SafeFrame-Backend/scripts/deploy-relay.sh --dry-run`, majd anélkül. **Az app előtt kell**, mert a régi relé 400-at ad az új naplómezőkre.
4. `releases/config.json` (a RUNBOOK „Remote config” mintája), majd `curl https://<api>/app/android/config`.
5. `cd SafeFrame-Android && ./gradlew publishUpdate -Pcanary=true -PcanaryDevices=<TESZT_ID>` (a `dist/update/latest.json` a jelenlegi stabil legyen). Utána felmásolni: előbb az APK-t, a `latest.json`-t utoljára.
6. Cloudflare-en át: `curl https://<api>/health` → `1.5.0`; `curl https://<api>/app/android/latest` → továbbra is **2.4.0** (aláíratlan kérés).

## Telefonos próba
- A teszttelefon 30 percen belül 2.5.0-ra frissül (appnyitáskor), a többi telefon marad 2.4.0-n.
- Debug címkével: pólós férfi nincs takarva, csupasz mellkas igen (`bőr` ≥ 30%).
- Instagram szöveges poszt nincs takarva.
- 20 perc TikTok után: a hőmérséklet, és a `Csempe: x/y` a PerfMetrics sorban. Ha 38 °C fölött 1-re vált, az rendben van.
- Ha minden jó: `publishUpdate` canary nélkül (mindenkinek), aztán `main`. Visszalépés: RUNBOOK „Going back”.

## Döntsd el
1. **Kis bélyegképen is takarjon?** Most egy 0,3% alatti doboz csak 0,80-tól takar, a csupasz nemi szerv is (0,80 alatt).
2. A **„covered” osztályok** (fedett mell/fenék/nemi szerv) is kapnak ≥ 20% bőr feltételt: egy testhez simuló, de mindent takaró ruha nem lesz takarva. Ez megfelel a „ahol nincs bőr, ne takarjon” kérésnek – így maradjon?
3. Az osztályküszöbökön nem változtattam. A számok szerint a pontszám a dobozmérettől függ, ezért a méretszabály a jobb csavar. Javaslat: egy napnyi 2.5.0-s napló után nézd meg a `why` bontást, és csak utána nyúlj a küszöbökhöz.

## Javaslat a vault `Projektek/SafeFrame.md`-be
> **2.5.0 (2026-11-23, éjszakai PR):** skin filter (YCbCr, 12×12 grid; póló/felső ≈ nincs takarás, fekete-fehér kép marad takarva), size rule (< 1% screen: +0,20; < 0,3%: ≥ 0,80), canary release a relén (`-Pcanary`), remote config óránként, clamp-elve, thermal guard (38/35 °C, p90 120/80 ms → 1/2 tile). Relay 1.5.0: új log mezők, összesítő telefontípusonként, `deploy-relay.sh` automatikus rollbackkel. Teendő: replay a régi naplón, canary a teszttelefonon, aztán mindenkinek.

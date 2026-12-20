# SafeFrame 4.0 — történeti integrációs jegyzetek

> **Ez már nem az aktuális állapot.** A végső, publikált kiadás **SafeFrame 4.0.2** (Android 109,
> Wear 1109, iOS 20). Az alábbi szöveg a korábbi, helyi 4.0.0-s integrációs checkpointot őrzi:
> verziói, „nem pusholt” állításai és akkori nyitott döntései történeti kontextusban értendők.
>
> Aktuális dokumentáció: [README](README.md) · [4.0.2 GitHub-release](https://github.com/xdrandomcool1/SafeFrame/releases/tag/v4.0.2) ·
> [végső release-szöveg](docs/changelogs/v4.0.2.md).

## Eredeti 4.0.0 checkpoint — történeti leírás

Ez a `4.0` branch önálló leírása. A branch a **`9f218e53e3e257598f459cd464154e8a91cec283`**
(`v3.7.13`, Android versionCode 106) kiadásra van rebase-elve; a rebase checkpoint commitja
**`54c5a96`**. A `main` ágon nem történt merge, push, publish vagy PR, és a 4.0 ág sem került
feltöltésre.

> **Akkori állapot:** helyi integrációs tesztbuild, nem éles release. A SOS 2.0 felületek és a protokoll
> implementálva voltak; több másik 4.0-s irány csak alapozó modell/teszt szinten készült el.
> Akkor fizikai telefonos és iPhone-os üzemeltetési teszt nem történt.

## Verziók

| Platform | Verzió | versionCode / build |
|---|---:|---:|
| Android app | `4.0.0` | `107` |
| Wear OS | `4.0.0` | `1107` (`1000 + 107`) |
| SafeFrame Szülő iOS | `1.8.0` | `19` |

A `107` szándékosan nagyobb a külön koordinált, éles 3.7.13 / `106` vonalnál. A rebase előtti,
teljes 4.0-s fa megőrzése helyi checkpointként `7371b6c` commiton is elérhető.

## 1. SOS 2.0 — implementált integráció

- A gyerek SOS gombja továbbra is **először a régi `location` + `signal` (`SOS`/HIGH) üzenetet
  küldi**, így a régi szülői riasztás megmarad. Ezután jön az additív, E2E-titkosított
  `sos_incident`.
- Hét közös wire típus: `sos_incident`, `sos_response`, `sos_primary`, `sos_location`, `sos_chat`,
  `sos_resolve`, `sos_primary_accept`. Android és SafeFrameParentKit modellek, codec-ek, reducerek,
  test-vektorok és kontrakt-tesztek együtt változtak.
- Közös incident UUID; `SEEN` / `CAN_GO` / `CANNOT_GO` / `GOING` válaszok; látható versengő primary
  claim-ek; quick-reply chat; manuális resolve és korlátozott megőrzés.
- A szülői primary claim csak `PENDING`. A `supersedesId` alapú átvétel/takeover elutasított; csak a
  létrehozó gyerek hitelesített eszköze fogadhat el claim-et `sos_primary_accept` üzenettel.
- A feladó szerepkörét a relay member sora adja, nem az üzenet törzse. Az új SOS típusok ismeretlen
  szerepkörnél fail-closed módon eldobódnak; a régi típusoknál a nil-role kompatibilitás megmarad,
  ismert szerepkörnél mindkét irány ellenőrzött.
- A relay a feladónak nem adja vissza a saját üzenetét; a kimenő SOS események ezért ugyanazzal az
  ID-vel és hitelesített device ID-vel helyben is alkalmazódnak.
- Android szülői és gyerek képernyők, értesítési műveletek, Glance widgetek, Wear OS contract/híd,
  valamint iOS szülői incident lista/részletek készültek. Widget/watch felületre nem kerül pontos
  hely vagy chat szöveg; értesítésbe sem kerül chat tartalom vagy koordináta.
- Családonkénti dedupe és collision-safe értesítési slot-allokátor készült. A régi interaktív
  térkép/Útvonal/Leállítás értesítés megmarad; csak a duplikált 5 másodperces riasztás deduplikált.
  A dedupe pontos esemény-időbélyeg egyezésen alapul, így a valódi ismételt SOS nyomások nem
  nyomódnak el egy 90/120 másodperces ablak által.

### Helymegosztás és chat határai

- A szülő helye kifejezett, incidensenkénti opt-in, csak aktív incidensnél, lejáró `expiresAt`-tel,
  latest-only módon, előzmények nélkül. Resolve, opt-out, unpair vagy wipe leállítja/törli.
- Android a foreground engedélyt az opt-in felületen kéri; automatikus background permission kérés
  nincs. A család- és szerepkör-ellenőrzés a listener, a késői fix és a sorba állított küldés
  pillanatában is történik.
- iOS: egy koppintás = egy foreground helyfix; nem folyamatos háttérmegosztás. A permission grant
  utáni függő kérés és a késői fix eldobása külön kezelve van.
- A chat alapértelmezetten fix quick reply-kre korlátozott. A `sos2_free_text` cap default OFF és
  nincs announcelve; szabad szöveg csak későbbi, külön owner-döntéssel engedélyezhető.
- Az aktív incidens manuális gyerek-resolve-ig aktív marad; automatikus 6 órás lejárat nincs. A
  resolved állapot 24 óráig őrződik meg, utána prune.

## 2. Protection 2.0 — alapozó döntési réteg, default OFF

- A meglévő egyetlen FP32 NudeNet modell, fix 320×320 input, küszöbök, skin/mask szabályok,
  fail-closed viselkedés, két lane/lock és allocation-free hot path változatlan.
- Append-only reason code-ok (11–15), preallocated feature buffer, két képkockás uncertain-case
  recheck state machine és IoU/body-part tracker készült.
- Minden új `Protection2Tuning` flag **alapértelmezetten OFF**, lokális/test-only; nem remote config
  és nem kapcsolható be a relay-ből. A recheck egy képkockával késleltetheti a takarást; éles
  bekapcsolás előtt külön safety review és same-phone mérés kell.
- Multi-view/context veto forrás még nincs bekötve. A régi `DetectionLog`/`DecisionLedger` a P2 hook
  előtt naplóz, ezért P2 ON mellett nem a teljes végső P2 döntést rögzíti.
- Stdlib-only eval CLI, verziózott 25-ös harmless/hard-negative starter matrix és dokumentáció
  készült. Nincs explicit kép az eval anyagban.
- **Nincs** INT8/modellcsere/threshold-változtatás, és nincs bemért accuracy/recall/sebesség/akku/
  hőmérséklet állítás.

## 3. Foundation-only részek — nem kész felhasználói funkciók

- `FamilyRoutines` és `PrivacyInsights`: tiszta Kotlin + Swift modellek és tesztek; nincs UI, wire,
  storage vagy limit-guard integráció. A privacy insights jelenleg nem különbözteti meg megbízhatóan
  a valódi nulla eseményt a nem szinkronizált/adathiánytól.
- `DeviceMigrationQrAndRecovery`: migration QR validáció, recovery-code formátum, attempt guard és
  numerikus diagnosztika; **nincs key-transfer protokoll, relay endpoint vagy kész UI**.
- `PlatformContractWireRules`: közös wire registry/irány/body validáció; nem helyettesíti a
  FamilyActions/ParentReducer sender-role ellenőrzését.

## 4. Ténylegesen lefuttatott ellenőrzések

A rebase utáni integrált fán:

| Ellenőrzés | Eredmény |
|---|---|
| Teljes Gradle verification (`:core:test`, `:app:testDebugUnitTest`, app/Wear compile) | **BUILD SUCCESSFUL**, 43 task |
| Android core unit tesztek | **275 teszt, 0 failure/error, 3 skipped** (31 XML) |
| Android app unit tesztek | **645 teszt, 0 failure/error/skip** (69 XML) |
| SafeFrameParentKit `swift test` | **212/212 passed** |
| Rust `cargo test` | **7/7 passed** |
| Protection2 Python eval | **54/54 passed** |
| Device-perf Python tesztek | **24/24 passed** |
| iOS `SosAlertDedupe` standalone Swift harness | **21/21 check passed** |
| iOS app + widget extension, unsigned iOS Simulator Debug build | **BUILD SUCCEEDED** (Xcode 27.3) |
| Android `:app:assembleDebug` | **BUILD SUCCESSFUL**, 41 task |

Az iOS app build egy valódi integrációs hibát talált (`SosStatusHeader`: `inc.createdBy`), amelyet
a build előtt javítottunk és újrafordítottunk. Logok a build gépen:
`/tmp/safeframe-4.0-kotlin-rebased.log`, `/tmp/safeframe-4.0-swift-rebased.log`,
`/tmp/safeframe-4.0-ios-app-build.log`, `/tmp/safeframe-4.0-apk-build.log`.

**Nem lefuttatott / nem bizonyított:** fizikai telefonos SOS delivery, valós értesítési és
permission flow, háttérhely, Wear OS eszközös működés, teljesítmény/thermál mérés, iPhone camera/
location/notification/Live Activity teszt. `Tests/Sos2UiTests.swift`hez nincs unit-test target a
`project.yml`-ben, ezért ezek az app UI tesztek **nem futottak**; a sikeres app build nem helyettesíti
őket.

## 5. Elkészült debug APK

- Relatív hely a branch rootjában: `SafeFrame-v4.0.0-debug.apk`
- A fájl a build gép helyi, gitignored worktree-jában volt; a worktree azóta törlődött.
- Méret: **174 251 146 byte** (kb. 166 MiB)
- SHA-256: `18fd88fe429a05da02b2594f2c654bb4b1b1a4b29d82d58f03c923137bad90a7`
- `aapt` szerint: package `com.childsafety.engine`, versionName `4.0.0`, versionCode `107`.
- `apksigner verify`: **Verifies**, egy signer, **v2 = true**; v1/v3/v3.1/v4 = false.
- Signer DN: `C=US, O=Android, CN=Android Debug`.
- Signer certificate SHA-256:
  `eacb207d3f914c07a923890bac7c3807d5312569d3e9528a55fbd25a469e0488`.

**Telepítési korlát:** ez Android Debug kulcs, nem a production SafeFrame key set. Nem production
frissítés, és egy meglévő éles telepítés fölé valószínűleg nem telepíthető update-ként. Ne
telepítsd az egyetlen használt telefonra owner-döntés és adatmentés nélkül; eltávolítás és
újrapárosítás szükséges lehet. A build nem használt production signing secretet, és a `Z:\APKs`
másolás macOS-en nem érhető el. Az APK-t nem telepítettük és nem publikáltuk.

## 6. Build parancsok

```sh
cd /path/to/SafeFrame-4.0-worktree/SafeFrame-Android
export JAVA_HOME=$HOME/Library/Java/JavaVirtualMachines/jdk-17.0.21.1+2/Contents/Home
export ANDROID_HOME=$HOME/Library/Android/sdk
export ANDROID_NDK_HOME=$ANDROID_HOME/ndk/26.3.11579264
export PATH=$HOME/.cargo/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH
sh ./gradlew --no-daemon --offline -Dorg.gradle.java.home="$JAVA_HOME" \
  -PrequireRust=true :app:assembleDebug
```

Swift csomag: `cd SafeFrame-iOS-Parent/SafeFrameParentKit && swift test`.

iOS app compile (aláírás nélkül, szimulátor):

```sh
cd SafeFrame-iOS-Parent
"$HOME/.local/xcodegen/bin/xcodegen" generate
xcodebuild -project SafeFrameParent.xcodeproj -scheme SafeFrameParent \
  -configuration Debug -destination 'generic/platform=iOS Simulator' \
  CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO build
```

## 7. Nyitott owner/release döntések

1. **Relay szerepkör:** éles SOS 2.0 előtt valós üzeneten ellenőrizni kell, hogy a deployed relay
   pontosan `PARENT`/`CHILD` szerepkört ad a member sorokban. Ezt a review nem igazolta; ismeretlen
   szerepkörnél az új SOS típusok szándékosan fail-closed módon eldobódnak.
2. Protection2 flag-ek éles bekapcsolása, P2 final-decision logging és same-phone canary.
3. Free-text cap: engedélyezés előtt az Android `parentCaps || childCaps` és az iOS `childCaps`
   gate semantikáját össze kell hangolni; jelenleg ez látens paritáseltérés, miközben a cap OFF.
4. Family routines/insights/migration teljes UI/wire/storage/key-transfer integrációja.
5. Aktív incidens automatikus lejáratának és megőrzési policyjának véglegesítése.
6. Fizikai Android/iPhone canary: SOS kézbesítés, location, értesítések, widget/Wear, akku és hő.
7. Production build csak külön engedélyezett signing folyamattal; ez a branch semmit nem publish-elt.

Részletek: `docs/SOS2_CHILD_UI.md`, `docs/SOS2_PARENT_UI.md`, `docs/SOS2_IOS_UI.md`,
`docs/SOS2_WIDGETS_AND_WEAR.md`, `docs/PROTECTION_2_SCHEMA.md`, `docs/PROTECTION_2_EVAL.md`,
`docs/PLATFORM_4_WIRE_CONTRACT.md`, `docs/PLATFORM_4_MIGRATION.md`,
`docs/FAMILY_4_ROUTINES.md`, `docs/FAMILY_4_PRIVACY_INSIGHTS.md`.

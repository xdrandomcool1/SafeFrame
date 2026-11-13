# Magyar szótár (közös szerződés)

`flagwords_hu.json` a SafeFrame szöveges veszélyfelismerésének egyetlen forrása. Az Android app
build közben bemásolja az assetek közé; az iOS billentyűzet ugyanezt a fájlt fogja használni.
`testcases_hu.json` a közös elvárt eredmények listája: minden platform implementációjának ugyanazt
kell adnia (Android: `FlagEngineTest.sharedTestCases`).

## Normalizálás (szavanként)

1. NFC, kisbetű (`hu-HU`).
2. Szavak: betű, számjegy, `@`, `$` sorozatai; minden más elválasztó.
3. Leet-dekódolás, ha a szóban van betű: `0→o 1→i 3→e 4→a 5→s 7→t @→a $→s`.
4. Hibás billentyűzetkiosztás: `ô õ → ő`, `û ũ → ű`.
5. 3+ azonos betű összevonása egyre (`kuuuurva → kurva`).
6. Legalább 3 egymást követő egybetűs szó összeragasztása (`h.ü.l.y.e → hülye`).
7. Minden szónak két alakja van: `norm` (ékezetekkel) és `fold` (ékezet nélkül: á→a, ő→o, ű→u ...).

## Illesztés

| Mező | Jelentés |
|---|---|
| `stems` | A szó (vagy a szó egy igekötő nélkül) a tővel **kezdődik**. Így a ragozás kezelve: `öngyilkos` → `öngyilkosságot`. A tő legalább 4 karakter (ékezet nélkül). |
| `forms` | Teljes szó egyezés (igekötővel vagy anélkül): `öllek` → `megöllek`. Rövid, rendhagyó alakokra. |
| `except` | Ha a szó ezzel kezdődik, az entry tövei/alakjai nem illeszkednek (`szar` ≠ `szarvas`). |
| `phrases` | Szóközzel elválasztott minták, sorrendben, legfeljebb `defaultPhraseGap` (2) közbeékelt szóval. Minden minta szókezdet-illesztés; `=szó` teljes szó egyezés. |
| `verbPrefixes` | Igekötők, amelyeket egy szó elejéről egyszer le lehet választani (`meg-`, `ki-`, `le-` ...). |

**Ékezetkezelés:** az 5+ karakteres (ékezet nélkül számolt) minták ékezetfüggetlenül illeszkednek
(`ongyilkos` = `öngyilkos`), a rövidebbek ékezetesen, mert ott túl sok az ütközés
(`ölöm` ≠ `ólom`, `szar` ≠ `szár`). Ez szándékos kompromisszum: az ékezet nélkül írt rövid
alakokat (pl. `megolom`) a motor nem jelöli.

**Súlyosság:** 1 = enyhe (trágárság, életkor kérdezése), 2 = közepes, 3 = súlyos (önsértés,
grooming, iskolai fenyegetés). A szülő a szerveren állítja be, melyik szinttől kér értesítést.

## Új kifejezés felvétele

1. Vedd fel az entry-t vagy bővíts egy meglévőt (`id` egyedi, `category` a felsoroltak egyike).
2. Adj hozzá **legalább egy pozitív és egy negatív** tesztesetet a `testcases_hu.json`-ba
   (a negatív egy hasonló, ártalmatlan mondat).
3. `./gradlew testDebugUnitTest --tests '*FlagEngineTest*'`

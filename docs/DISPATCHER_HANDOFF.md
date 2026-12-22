# Diszpécser rendszer: átadási dokumentum (TÖRTÉNETI)

> **Ez a fájl a 2026-12-21-i fejlesztési állapotot őrzi, és több ponton már nem igaz. Ne ebből dolgozz.**
>
> Ami azóta más (4.1.0 / relay 1.20.0 és a 2026-12-22-i demó-felújítás):
> - **Nincs egységküldés.** A `/dispatch` és `/units` végpontok, a mozgó rendőrautók és mentők, az ETA és az útvonal
>   kikerült. Státusz csak `received` és `resolved` van. A `simulated-units.ts`-ből csak a „Demo incidens” generátora él;
>   az OSRM-et a dashboard nem hívja.
> - A „KRITIKUS” szakasz és a lenti TODO-lista (`w.lng`, chat-mezők, app UI, 72 órás törlés) lezárult.
> - Az incidens beküldéséhez diszpécser-munkamenet kell; token nélkül a POI és a szemtanú végpont 404.
> - A szemtanú oldal egy esethez kötött QR-kóddal nyílik (`/witness.html#eset=…&k=…`). A diszpécser chat végpontja
>   opcionális `reportId`-t fogad: azzal az üzenet csak annak a szemtanúnak megy, a családnak nem.
> - Relay 1.22.0 óta élesben nincs közös token: névre szóló fiókok vannak ([DISPATCHER_ACCESS.md](DISPATCHER_ACCESS.md)).
> - A Leaflet és a QR-készítő a repóban van (`web/static/vendor/`).
>
> Aktuális: [DISPATCHER_BRIDGE.md](DISPATCHER_BRIDGE.md), [DISPATCHER_DEMO_SCRIPT.md](DISPATCHER_DEMO_SCRIPT.md),
> [DISPATCHER_PITCH.md](DISPATCHER_PITCH.md), [DISPATCHER_JURY_QA.md](DISPATCHER_JURY_QA.md),
> [PAIRING_PROTOCOL.md](PAIRING_PROTOCOL.md) §11.

---

**Branch:** `feature/dispatcher-system`
**Állapot:** 2026-12-21, működő demo
**Következő fejlesztő:** Opus

---

## ⚠️ KRITIKUS: dispatcher-frontend agent commit-ja NEM merge-elhető!

A `dispatcher-frontend` agent elkészítette a munkáját és commit-olta `11c4cd0` néven a `vibe/dispatcher-web-dashboard` branch-re. **EZ A COMMIT HIBÁS — NE MERGE-ELD!**

**Miért hibás:**
- Az agent a saját API-kontraktusa alapján dolgozott (`docs/DISPATCHER_API_CONTRACT.md`), ami ELTÉR a tényleges backend-től
- Az agent verziója `lat/lng` mezőket vár, a backend `lat/lon`-t ad → **11 db hibás `.lng` hivatkozás**
- Az agent verziójában **NINCS GeoJSON parsing** → a POI-k nem jelennének meg (a backend GeoJSON-t ad, nem `{pois:[...]}`-t)
- Az agent `childAlias`/`createdAt` mezőket vár, a backend `childName`/`timestamp`-et ad

**A helyes verzió** a `feature/dispatcher-system` branch-en van commit-olva (`b7c863d`), ami tartalmazza:
- GeoJSON POI parsing (`features[].geometry.coordinates`)
- `lon` (nem `lng`) minden koordinátánál
- `childName`/`timestamp` mezőnevek
- Route polyline megjelenítés
- ETA tooltip-ek

**Teendő:** Ha az agent branch-ét merge-elni akarod, először cherry-pick-eld csak a HTML/CSS fájlokat (azok rendben vannak), de a `dispatcher.js`-t TARTSD MEG a `feature/dispatcher-system` verzióját.

---

## Mi ez?

A SafeFrame szülői felügyeleti apphoz készült **diszpécser web rendszer** verseny/demo célra. Egy webes felület ahol egy diszpécser:
- Látja az SOS incidenseket egy **valós magyar térképen**
- **835 valós POI** (kórház, rendőrőrs, mentőállomás) az OpenStreetMap-ből
- **Szimulált rendőrautókat és mentőket** küldhet, amik **valós utakon** mozognak (OSRM)
- **Szemtanú jelentéseket** fogad (fotó + GPS + leírás) egy publikus weboldalról
- **Chatelhet** a szemtanúkkal és a családokkal

**FONTOS: Ez NEM kötődik be a valódi rendőrségre. Teljesen szimulált demo rendszer.**

---

## Gyorsindítás

```bash
cd SafeFrame-Backend
cp .env.demo.example .env
set -a && . ./.env && set +a
npx tsx src/start-server.ts
```

Vagy egy paranccsal:
```bash
cd SafeFrame-Backend && bash scripts/demo-start.sh
```

**Elérések:**
| URL | Leírás |
|---|---|
| `http://localhost:8080/dispatcher.html` | Diszpécser dashboard (térkép, incidensek, egységek, chat) |
| `http://localhost:8080/witness.html` | Publikus szemtanú jelentő oldal (mobil-optimalizált) |
| `http://localhost:8080/api/pois?type=all` | 835 valós magyar POI GeoJSON-ban |

**Demo token:** `demo-dispatcher-token-2026`

---

## Architektúra

```
SafeFrame-Backend/
├── src/
│   ├── api/
│   │   ├── http-routes.ts          ←Dispatcher route-ok a fájl VÉGÉN (// ===== DISPATCHER SYSTEM =====)
│   │   └── poi-service.ts          ←POI betöltés/szűrés/GeoJSON
│   ├── dispatcher/
│   │   └── simulated-units.ts      ←Mozgás engine + OSRM útvonal-tervezés
│   ├── database/
│   │   ├── store-interface.ts      ←Dispatcher store metódusok
│   │   ├── in-memory-store.ts      ←MemoryStore implementáció
│   │   ├── postgres-store.ts       ←PgStore implementáció
│   │   └── database-tables.ts      ←4 új tábla (dispatcher_incidents, witness_reports, dispatcher_chat, dispatched_units)
│   └── server-config.ts            ←dispatcherToken config
├── web/
│   ├── dispatcher.html             ←Diszpécser dashboard (Leaflet térkép)
│   ├── witness.html                ←Szemtanú jelentő oldal
│   └── static/
│       ├── dispatcher.js           ←Dashboard logika (polling, renderelés)
│       └── dispatcher.css          ←Forest design system
├── data/
│   ├── hu-pois.geojson             ←835 VALÓS magyar POI (Overpass API-ból)
│   └── witness-photos/             ←Szemtanú fotók + demo placeholder-ek
├── scripts/
│   ├── fetch-hu-pois.ts            ←POI letöltő (Overpass API)
│   ├── demo-seed.ts                ←Demo adatok betöltése
│   └── demo-start.sh               ←Egyparancsos indító
└── drizzle/
    └── 0003_dispatcher.sql         ←DB migráció
```

---

## API Végpontok

### Publikus (auth nélkül)
| Method | Útvonal | Leírás |
|---|---|---|
| GET | `/api/pois?type=hospital\|police\|ambulance\|all&bbox=...` | Valós POI-k GeoJSON-ban |
| POST | `/api/witness/report` | Szemtanú jelentés (multipart: fotó + lat/lon + leírás) |
| GET | `/api/witness/chat/:reportId` | Szemtanú chat üzenetek |
| POST | `/api/witness/chat/:reportId` | Szemtanú üzenet küldése |

### Diszpécser (session cookie kell)
| Method | Útvonal | Leírás |
|---|---|---|
| POST | `/api/dispatcher/login` | Token → 8 órás session |
| POST | `/api/dispatcher/logout` | Kijelentkezés |
| GET | `/api/dispatcher/incidents` | Aktív incidensek listája |
| GET | `/api/dispatcher/incidents/:id` | Incidens részletek + chat + szemtanúk |
| POST | `/api/dispatcher/incidents/report` | Incidens beküldése (demo ingestion) |
| POST | `/api/dispatcher/incidents/:id/resolve` | Incidens lezárása |
| POST | `/api/dispatcher/incidents/:id/dispatch` | Egység küldése `{unitType, unitCount}` |
| GET | `/api/dispatcher/incidents/:id/units` | Incidenshez rendelt egységek |
| POST | `/api/dispatcher/incidents/:id/chat` | Diszpécser chat üzenet |
| GET | `/api/dispatcher/incidents/:id/chat` | Chat üzenetek |
| GET | `/api/dispatcher/units` | Összes aktív egység (élő pozíció, route, ETA) |
| GET | `/api/dispatcher/units/:unitId` | Egy egység státusza |
| POST | `/api/dispatcher/demo-incident` | Véletlen demo SOS generálás |

---

## Szimulált Egység Engine (`simulated-units.ts`)

### Hogyan működik a mozgás:
1. **Spawn:** A legközelebbi valós rendőrőrsről/mentőállomásról indul (835 POI-ból)
2. **Útvonal:** Először fallback (zajos légvonal), majd aszinkron **OSRM** valós útvonal érkezik és az egység "rápattan" az utakra
3. **Mozgás:** 2 mp-es tick, 50-90 km/h sebesség, forgalom-szimuláció (piros lámpa, dugó)
4. **Állapotgép:** `en_route` → `on_scene` (30-120 mp) → `returning` → `idle`
5. **ETA:** Hátralévő távolság / sebesség alapján számolva

### Publikus függvények:
```typescript
dispatchUnits(incidentId, lat, lon, unitType, count): SimulatedUnit[]
getActiveUnits(): SimulatedUnit[]           // élő pozíció + route + státusz
getUnitStatus(unitId): SimulatedUnit | undefined
getUnitsForIncident(incidentId): SimulatedUnit[]
createDemoIncident(): DemoIncident          // véletlen magyar város
startSimulatedUnitsEngine()                  // boot-kor
haversineKm(a, b): number
```

### SimulatedUnit mezők:
```typescript
{
  id, type ('police'|'ambulance'), status ('idle'|'en_route'|'on_scene'|'returning'),
  lat, lon,           // aktuális pozíció
  speedKmh, heading,  // sebesség és irány
  baseName, baseLat, baseLon,  // kiindulási bázis
  route: LatLon[],    // tervezett útvonal (OSRM valós utak)
  targetIncidentId, dispatchedAt, statusChangedAt
}
```

---

## Frontend (dispatcher.js)

### Ismert korlátok / TODO:
1. **A `dispatcher-frontend` agent még dolgozik** a saját worktree-jében (`dispatcher-web-dashboard`). Az ő verziója NEM tartalmazza a javításokat amiket én commit-oltam. Ha az agent kész lesz, **NE merge-eld vakon** — hasonlítsd össze a `static/dispatcher.js`-t először.

2. **Witness marker renderelés:** A `w.lng` mezőhivatkozások még javítatlanok a witness renderelésnél (500, 513, 527. sor körül). A witness API válaszformátumát ellenőrizni kell.

3. **Chat `createdAt`:** A chat üzenetek `fmtTime(m.createdAt)`-et használnak (647. sor), de a chat API esetleg `timestamp`-et ad. Ellenőrizendő.

4. **Detail view mezők:** A `d-alias`, `d-time` stb. detail mezők frissítése ellenőrizendő az új API válaszformátummal.

### Mit kell tudnia a frontend-nek:
- POI API → **GeoJSON** (`features[].geometry.coordinates` = [lon, lat], `properties.name`)
- Incidents API → `{ incidents: [{ id, childName, lat, lon, timestamp (number!), status, severity }] }`
- Units API → `{ units: [{ id, type, status, lat, lon, speedKmh, heading, baseName, route: [{lat,lon}], remainingKm, etaMin }] }`
- **FIGYELEM:** Az API `lon`-t használ, NEM `lng`-t!

---

## Wire Protokoll (mobile-wire agent)

3 új additív üzenettípus (Android `FamilyMessageBuilders.kt` + iOS `WireCodec.swift`):
- `dispatcher_chat` — diszpécser ↔ család chat
- `dispatcher_status` — státusz frissítés (received/units_dispatched/on_scene/resolved)
- `witness_report_alert` — szemtanú jelentés értesítés

**Továbbítási modell:** Virtual member with `DISPATCHER` role — a diszpécser a relay-n regisztrál és csatlakozik a family-hez, így a meglévő sync path-et használja.

**Állapot:** Parser + state kész mindkét platformon, **UI nincs** az appokban.

---

## Tesztek

```bash
cd SafeFrame-Backend && npx vitest run
# 441 passed, 1 skipped (Postgres — DATABASE_URL kell)
```

iOS: `cd SafeFrame-iOS-Parent/SafeFrameParentKit && swift test` → 261 passed

---

## Ismert problémák / következő lépések

**2026-12-21 késő este (4.1.0 / 115, iOS 4.1.0 build 25, relay 1.20.0):** a tulajdonos kérésére
kikerült a rendőr- és mentőküldés (route-ok, UI, szimulált egységek a dashboardon), a gyerek kapott
egy „Megjelenés a diszpécser térképén” gombot (§11b `dispatcher_request`, nem SOS), az Android
szülő app meghívja/eltávolítja a diszpécsert és mindkét platform chatel vele. Changelogok:
`docs/changelogs/android/v4.1.0.md`, `ios-parent/v4.1.0.md`, `backend/v1.20.0.md`.

**2026-12-21 este (Claude Code) kész:** a híd be van kötve a szerverbe (`StoreDispatcherPort`,
`src/dispatcher/store-port.ts`; `SF_DISPATCHER_DEMO=true` a `.env.demo.example`-ben), a dashboardon
„Család meghívása” panel van, `SF_DEMO_MODE=true` mellett induláskor betöltődik a
`data/demo-seed.json` (`src/dispatcher/demo-seed-loader.ts`), a dashboard chat a valós API mezőit
küldi/olvassa (`message`, `senderType`, `senderName`), a szemtanú-markerek `lon`-t használnak, a
szemtanú-fotó a `/api/dispatcher/witness/photo/:id` úton jön (a session cookie `Path`-ja miatt a
régi úton 401 volt). Tesztek: `test/dispatcher-store-port.test.ts`. Nyitott: a
`test/dispatcher-api.test.ts` 6 egység-tesztje már ezelőtt is bukott (közös units engine állapot),
és telefonról csak https-en át lehet meghívni (a szülő app http-t csak debugban, localhoston fogad).

1. **Dispatcher frontend agent befejezése:** A `dispatcher-frontend` session még fut. Várj rá vagy állítsd le, aztán nézd át a munkáját.
2. **Witness marker `w.lng` javítás:** A witness renderelésnél még `lng` van `lon` helyett.
3. **App UI a dispatcher üzenetekhez:** Az Android/iOS appokban nincs UI a `dispatcherChat`/`dispatcherStatuses`/`witnessReports` state megjelenítéséhez.
4. **Valós diszpécser auth:** Jelenleg demo token. Production esetén rendes auth flow kell.
5. **Relay verzióbump:** A dispatcher funkciók miatt 1.20.0-s minor bump indokolt (AGENTS.md 6. szabály).
6. **Deploy:** csg.technology subdomain-re (pl. `dispatch.csg.technology`) — Dockerfile és deploy-relay.sh már tartalmazza a `data/` könyvtárat.
7. **72 órás witness fotó törlés:** A witness.html ígéri, de a backend még nem implementálja az automatikus törlést.

---

## Demo forgatókönyv

Részletes demo script: `docs/DISPATCHER_DEMO_SCRIPT.md`
Pitch vázlat: `docs/DISPATCHER_PITCH.md`
API kontraktus: `docs/DISPATCHER_API_CONTRACT.md`

---

## Környezeti változók

| Változó | Demo érték | Leírás |
|---|---|---|
| `SF_DISPATCHER_TOKEN` | `demo-dispatcher-token-2026` | Diszpécser login token (min 16 char) |
| `SF_ADMIN_TOKEN` | `demo-admin-token-2026-safeframe-demo-only` | Admin token (min 32 char!) |
| `SAFEFRAME_TELEMETRY_PASSWORD` | `demo-telemetry-2026` | Telemetria jelszó (min 12 char) |
| `PORT` | `8080` | Szerver port |
| `SAFEFRAME_API_BASE_URL` | `http://localhost:8080` | Publikus URL |

---

*Ez a dokumentum a `feature/dispatcher-system` branch állapotát írja le 2026-12-21-én. Minden kód commit-olve van a branch-en.*

# SafeFrame szülői szerver

FastAPI + SQLite szolgáltatás, amely fogadja a gyermek telefonjáról érkező riasztásokat, eltárolja a
képernyőképeket, és értesíti a szülőt (ntfy push + e-mail). Ugyanez a szerver szolgálja ki a szülői
webappot (PWA), ami Androidon és iPhone-on is a kezdőképernyőre tehető.

## Mit garantál

- **Nem vész el riasztás:** a telefon minden riasztást előbb lemezre ír, és addig küldi újra
  (exponenciális visszalépéssel), amíg a szerver nem nyugtázza. A feltöltés idempotens (UUID), így
  az újraküldésből nem lesz duplikátum.
- **Az értesítés is újrapróbálkozik:** minden riasztás outbox-sort kap csatornánként; sikertelen
  ntfy/SMTP küldésnél 15 mp → 30 perc között növekvő időközönként újrapróbálja, >24 órán át.
- **Kikapcsolás észlelése:** a telefon 15 percenként (és minden beállításváltozáskor azonnal)
  állapotot küld. Ha a SafeFrame billentyűzetet lecserélik vagy kikapcsolják, az akadálymentesítést
  vagy a képernyővédelmet leállítják, **azonnali** riasztás megy. Ha az eszköz
  `SF_OFFLINE_AFTER_MINUTES` percig nem jelentkezik, „offline” riasztás megy.
- **Adatvédelem:** az ntfy push csak a kategóriát tartalmazza (a nyilvános ntfy.sh témák neve a
  titok); a szöveg és a kép csak bejelentkezve látható. Meztelen tartalomról a telefon soha nem küld
  képet, csak szöveges jelzést. A riasztások `SF_RETENTION_DAYS` nap után törlődnek.

## Futtatás Dockerrel (pl. a homelabon egy LXC-ben)

```bash
cd server
cp .env.example .env        # töltsd ki: SF_PUBLIC_BASE_URL, SMTP
docker compose up -d --build
curl -s localhost:8010/api/v1/health
```

Cloudflare Tunnel: vegyél fel egy új hostot (pl. `szulo.xdrandom.me → http://<ct-ip>:8010`).
A meglévő `safeframe.xdrandom.me` (log analyzer) maradjon érintetlen.

Első indulás után regisztráld a szülői fiók(ok)at a webes felületen, majd állítsd
`SF_ALLOW_REGISTRATION=false`-ra és indítsd újra.

### Docker nélkül

```bash
python3 -m venv .venv && . .venv/bin/activate
pip install -r requirements.txt
SF_DATA_DIR=./data SF_COOKIE_SECURE=false SF_PUBLIC_BASE_URL=http://192.168.1.231:8010 \
  uvicorn app.main:create_app --factory --host 0.0.0.0 --port 8010
```

## Értesítések beállítása

- **Push (ntfy):** a szülői felület *Értesítések* fülén látszik a szerver és a téma. Az ntfy appban
  (Android/iOS) erre kell feliratkozni. Saját ntfy szerverhez: `docker compose --profile ntfy up -d`
  és `SF_NTFY_BASE_URL`.
- **E-mail:** SMTP adatok a `.env`-ben (Gmail: `smtp.gmail.com:587`, alkalmazásjelszóval). A levél
  tartalmazza a jelölt szöveget, a környezetét, az appot és a képernyőképet.

## API (eszköz oldal)

| Végpont | Leírás |
|---|---|
| `POST /api/v1/devices/pair` | `{code, device_name, platform: android\|ios, app_version}` → `{device_id, device_token, child_name}` |
| `POST /api/v1/device/alerts` | multipart: `alert` (JSON) + opcionális `screenshot` (JPEG/PNG ≤ 5 MB), `Authorization: Bearer <token>` |
| `POST /api/v1/device/heartbeat` | `{app_version, keyboard_enabled, keyboard_selected, accessibility_enabled, protection_running, pending_alerts}` |

Az iOS billentyűzet ugyanezt az API-t fogja használni (`platform: "ios"`).

## Tesztek

```bash
pip install -r requirements-dev.txt
pytest -q
```

Androidos szerződésteszt a futó szerver ellen (párosító kóddal):

```bash
SF_CONTRACT_SERVER="http://127.0.0.1:8010|1234-5678" ./gradlew testDebugUnitTest --tests '*ParentAlertPipelineTest*'
```

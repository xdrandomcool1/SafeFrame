# SafeFrame relay – runbook

The relay (`SafeFrame-Backend/`) is a blind mailbox: it stores public keys, push tokens, family
membership, 10-minute pairing sessions and 7-day encrypted envelopes. Losing the database loses
no content; devices re-register and re-pair.

## Required secrets (names only)

| Secret | Where | Used for |
| --- | --- | --- |
| `secrets/db_password`, `secrets/pgpass`, `secrets/database_url` | Docker secrets | PostgreSQL |
| `secrets/apns_key.p8` + env `APNS_TEAM_ID`, `APNS_KEY_ID` | Docker secrets / `.env` | APNs token auth |
| `secrets/fcm_service_account.json` | Docker secrets | FCM HTTP v1 |
| `secrets/cloudflare_tunnel_token` | Docker secrets | Cloudflare Tunnel (profile `tunnel`) |
| `SAFEFRAME_API_BASE_URL` | `.env`, app build config | Public URL; never hard-coded |
| `REGISTRY`, `REGISTRY_USER`, `REGISTRY_PASSWORD` | Codemagic env group `backend` | Image push |

`secrets/` and `.env` are gitignored. Never commit them.

## First deploy (Proxmox VM / LXC with Docker)

1. Cloudflare Zero Trust → Networks → Tunnels → Create a tunnel (Cloudflared). Copy the token.
   Public hostname: `api.<your-domain>` → service `HTTP`, URL `api:8080`.
2. On the Docker host:

```bash
git clone -b main https://github.com/xdrandomcool1/SafeFrame.git && cd SafeFrame/SafeFrame-Backend
sh scripts/setup-server.sh https://api.<your-domain>   # asks for the tunnel token
```

The script creates `secrets/` (random DB password, empty push files), writes `.env`, starts
`db`, `api`, `backup` and `tunnel`, and checks `/health` locally and publicly. Push is optional:
empty `apns_key.p8` / `fcm_service_account.json` mean no push, and the apps poll instead. To enable
it later, put the real files into `secrets/`, set `APNS_*` in `.env`, `docker compose up -d api`.

3. Set the same URL as `SAFEFRAME_API_BASE_URL` in the Codemagic environment group
   `safeframe_ios` (historic name; read by the Android workflow) and rebuild the app.

Do **not** expose `/metrics` publicly: add a Cloudflare Access policy or route only `/health`,
`/devices*`, `/pairing*`, `/families*`.

## Enable Android push (FCM, optional)

Without it the Android apps poll (every few seconds while open, every 15 minutes in the
background). With it the relay sends a data-only wake-up and the phone syncs at once.

1. <https://console.firebase.google.com> → Add project (Analytics off) → Add app → Android,
   package `com.childsafety.engine`. Skip downloading `google-services.json`; the app does not use
   the Gradle plugin.
2. Project settings → General → the Android app: copy **App ID**, **Project ID**, **Web API key**
   and (Cloud Messaging tab) **Sender ID** into `SafeFrame-Android/local.properties`:
   `FCM_APP_ID=…`, `FCM_PROJECT_ID=…`, `FCM_API_KEY=…`, `FCM_SENDER_ID=…` (or the same names in
   the Codemagic `android_signing` group). These identify the project; they are not secrets, but
   keep them out of git anyway. Rebuild the APK.
3. Project settings → Service accounts → Generate new private key. Copy the JSON to the relay:
   `secrets/fcm_service_account.json` (owner `1000:1000`), then `docker compose up -d api`.
4. Check: after a time request, `safeframe_push_total{platform="android",result="sent"}` grows on
   `/metrics` (from inside the LAN).

## Enable Google sign-in (family restore, optional)

Parents can sign in with Google so a new phone gets the family back with a 12-character restore
code, without pairing again. Without these ids the button is simply not shown.

1. <https://console.cloud.google.com> → the project (the Firebase one is fine) → **Google Auth
   Platform / OAuth consent screen**: External, app name "SafeFrame", your e-mail; no extra
   scopes (only the subject id is used). Add yourself as a test user while it is in testing.
2. **Clients → Create client**, twice:
   - **Web application** "SafeFrame relay" → its client id is `GOOGLE_WEB_CLIENT_ID`.
   - **Android**, package `com.childsafety.engine`, SHA-1 of the release key
     `90:9E:02:5F:18:93:C0:21:08:F5:B9:70:A0:F3:D6:D7:86:78:94:05`
     (`apksigner verify --print-certs SafeFrame-v*.apk`). Nothing to copy from it.
3. Android: `GOOGLE_WEB_CLIENT_ID=…` in `SafeFrame-Android/local.properties`, rebuild.
4. Relay: `GOOGLE_CLIENT_IDS=<web id>` in `.env`, then `docker compose up -d api`.
   `POST /accounts/google` answers 404 `accounts_disabled` until this is set.

## Upgrade

```bash
git pull && docker compose up -d --build api   # migrations run automatically at container start
```

Or, from the build PC, with backup and automatic rollback: see "Deploy script" below.

## Deploy script (relay 1.5.0+)

`SafeFrame-Backend/scripts/deploy-relay.sh` runs on the build PC (Git Bash on Windows, Linux or
macOS) and needs `ssh prxmox` to work. It deploys the code of the current checkout:

```bash
SafeFrame-Backend/scripts/deploy-relay.sh --dry-run   # what it would ship and do
SafeFrame-Backend/scripts/deploy-relay.sh             # host prxmox, container 133
SafeFrame-Backend/scripts/deploy-relay.sh --host prxmox --ct 133 --dir /path/to/SafeFrame-Backend
```

1. Tars only what the image needs: `src drizzle package.json package-lock.json tsconfig*.json
   drizzle.config.ts Dockerfile .dockerignore docker-compose.yml .env.example scripts`.
   Never `secrets/`, `.env`, `releases/`, `detections/` or `backups/`.
2. `scp` to the node, `pct push 133` into the container. The relay directory is read from the
   running api container's compose labels (`--dir` overrides).
3. In the container: the files it will replace go to `<dir>/.bak_<timestamp>.tgz`, the running
   image is tagged `safeframe-backend:rollback`.
4. Unpacks with `tar --no-same-owner`. It never runs `chown` (the owners in `secrets/` differ on
   purpose: 1000 for the api, 65532 for cloudflared).
5. `docker compose build api && docker compose up -d api`.
6. Waits up to 60 s for `/health` to answer 200 with the new version. If it does not (or the
   build fails), it removes the files the new version added, unpacks the backup and starts
   `safeframe-backend:rollback`; it then exits with 1 and prints where to look
   (`docker compose logs --tail 100 api`).

Old `.bak_*.tgz` files can be deleted by hand once the new version runs well.

Check migrations without applying them: `docker compose run --rm api node dist/migrate.js --dry-run`.

## App updates (Android self-update)

From 2.2.0 the Android app updates itself from this relay. Phones on 2.1.0 or older have no
updater: install 2.2.0 on them by hand once; every later version arrives on its own.

1. Raise `versionCode` / `versionName` in `SafeFrame-Android/app/build.gradle.kts`.
2. On the build PC: `cd SafeFrame-Android && ./gradlew publishUpdate -PupdateNotes="..."`. It builds
   the signed release APK and writes it with `latest.json` (versionCode, SHA-256, size) to
   `dist/update/`.
3. Copy both files into `releases/` next to `docker-compose.yml` on the server. Copy the APK first,
   `latest.json` last (the relay offers a release only once the APK is complete). Old APKs can go.
   No restart is needed; `releases/` is mounted read-only at `/releases` (`SAFEFRAME_RELEASES_DIR`).
4. Check: `curl https://<api>/app/android/latest`.

A stable `publishUpdate` replaces `latest.json` and so ends any canary (below).

## Canary release (app 2.5.0+, relay 1.5.0+)

Ship a version to a few phones first. `latest.json` keeps its stable part and gets a `canary`
block; phones on its `devices` list get the canary version, everyone else stays on stable.

1. Device ids: on each test phone, Settings → Adatvédelem (22 characters, e.g. `AbCd…`).
2. The current stable `latest.json` must be in `dist/update/` (it is, if this PC published the
   last stable; otherwise copy it from the server's `releases/`).
3. Raise `versionCode` / `versionName`, then:
   ```bash
   cd SafeFrame-Android && ./gradlew publishUpdate -Pcanary=true -PcanaryDevices=<id1>,<id2> -PupdateNotes="..."
   ```
   It adds the canary APK to `dist/update/` and rewrites only the `canary` block of `latest.json`
   (the stable part and the stable APK stay as they were). The versionCode must be above stable.
4. Copy the canary APK to the server's `releases/` first, `latest.json` last. The stable APK must
   stay there. No restart.
5. Check: `curl https://<api>/app/android/latest` still shows stable (unsigned request); the test
   phone (paired, so it asks signed) shows the new version within 30 minutes of opening the app.

Rules on the relay: only a request signed by a listed, registered device gets the canary, and
only while the canary's versionCode is above stable's. Unsigned or badly signed requests get
stable. `GET /app/android/apk/<versionCode>` serves both APKs. Unpaired phones always get stable.

Going to everyone: `./gradlew publishUpdate` (without `-Pcanary`) for the same version, or just
make the canary block the stable part of `latest.json` by hand.

## Going back (rollback of an app release)

Android never installs a lower versionCode over a higher one, so a phone that already has the bad
version stays on it until it is offered a higher one.

- Canary only: delete the `canary` block from `releases/latest.json` (or set `devices` to `[]`).
  Phones not yet updated stay on stable. The test phones that already installed it need the next
  step.
- Everyone (or the test phones): build the last good code (`main`, or the commit before the merge)
  with a **higher** versionCode than the bad one, e.g. bad 53 → `versionCode = 54`, same old
  versionName with a suffix if you like (`2.4.1`), then `./gradlew publishUpdate` and copy as
  usual. The phones "update" to the old code.
- Relay: the deploy script rolls back by itself when `/health` fails. By hand:
  `SAFEFRAME_IMAGE=safeframe-backend:rollback docker compose up -d --no-build api`, or unpack the
  newest `.bak_*.tgz` and `docker compose up -d --build api`.

## Remote config (detector tuning without an APK, app 2.5.0+)

`releases/config.json` next to `latest.json`, served as `GET /app/android/config`. The app fetches
it at most once an hour while the screen protection runs and keeps the last one (also across
restarts). All fields are optional; a missing field keeps the built-in default:

```json
{ "smallBoxBoost": 0.20, "smallBoxArea": 0.01, "tinyBoxArea": 0.003, "tinyBoxMinScore": 0.80,
  "minSkin": 0.20, "minSkinTorso": 0.30, "tiles": 2 }
```

| Field | Meaning | Default | Limit (app clamps) |
| --- | --- | --- | --- |
| `smallBoxBoost` | added to the class threshold for boxes under `smallBoxArea` (max 0.90 in total) | 0.20 | 0 … 0.30 |
| `smallBoxArea` | share of the screen under which a box is "small" | 0.01 | 0 … 0.02 |
| `tinyBoxArea` | share under which a box is "tiny" | 0.003 | 0 … 0.006 (≤ smallBoxArea) |
| `tinyBoxMinScore` | least score for a tiny box | 0.80 | 0 … 0.90 |
| `minSkin` | least skin share in the box | 0.20 | 0 … 0.40 |
| `minSkinTorso` | the same for male chest and belly | 0.30 | 0 … 0.40 |
| `tiles` | most tiles per frame (the thermal guard may use fewer) | 2 | 1 or 2 |
| `confirmFrames` | 2.6.0+: 2 = a new covered / torso box under its threshold + 0.25 is masked on its second sighting (about 0.2 s later); bare classes never wait | 1 (off) | 1 or 2 |
| `blockAreaShare` | 2.6.0+: plates covering at least this share of the screen become one full-screen block | 0 (off) | 0, or 0.20 … 0.60 |

Relay 1.6.0 is needed for the two 2.6.0 fields (1.5.0 refuses the whole file as an unknown field).

The relay refuses a file with an out-of-limit value or an unknown field (`no_config`, the phones
keep their last config); the app clamps again, so a compromised relay cannot switch the
protection off. The per-class thresholds are never remote. Deleting `config.json` sends the
phones back to the defaults within an hour. Check: `curl https://<api>/app/android/config`.

Try values on old logs first: `python tools/eval/replay.py --small-box-boost 0.15 dist/detections/*.ndjson`.

On the phone: opening the app asks `GET /app/android/latest` (at most every 30 minutes). A newer
version downloads on Wi-Fi without asking (on mobile data after "Letöltés"), is checked against the
SHA-256 and the installed app's signing key, then installed with PackageInstaller. The first
self-update asks once for "Install unknown apps" and shows Android's "Install" dialog; after that
SafeFrame is its own installer, so on Android 12+ updates install without a dialog. The app closes
during the install; `MY_PACKAGE_REPLACED` restarts the limit guard, sync and location, and the
child's phone gets the "turn on screen protection" reminder (screen capture needs a new consent).

## Detection log (threshold tuning)

Relay 1.4.0+ with `SAFEFRAME_DETECTIONS_DIR=/detections` (set in `docker-compose.yml`). Once, on the
server: `mkdir -p detections && chown 1000:1000 detections`, then `docker compose up -d --build api`.

1. On the child's phone (2.3.0+), parent view: Beállítások → Védelem → "Debug: detekciók küldése a
   szerverre". "Debug: biztonság a takarásokon" shows the same scores on the masks.
2. Use the phone normally (TikTok etc.). Every detection scored 0.25 or more is logged, masked or
   not, and uploaded every 30 seconds (the settings row shows the count and time sent). Only numbers (docs/PRIVACY.md "Detection log").
3. On the server (the summary never answers through Cloudflare):
   ```bash
   curl -s 'http://127.0.0.1:8080/debug/detections/summary?days=1&format=text'
   curl -s 'http://127.0.0.1:8080/debug/detections/summary?days=7&app=com.zhiliaoapp.musically&format=text'
   ```
   The table shows, per NudeNet class, the median and max score, how many the phone masked, and how
   many detections each threshold (0.30 … 0.95) would have masked. Relay 1.5.0 counts the same box
   (same phone and class, area within ±2%, inside 10 s) once, and adds: per class how many the
   skin filter / size rule skipped, and per phone type the latency p50/p90, the highest battery
   temperature and the minutes at one tile (2.5.0+ phones). Raw lines: `detections/detections-YYYY-MM-DD.ndjson` (kept 30 days).
4. Replay old logs with the 2.5.0 size rule on the build PC (copy the files to `dist/detections/`;
   they contain device ids, never commit them):
   ```bash
   python tools/eval/replay.py dist/detections/*.ndjson
   ```
   False masks on generated harmless screens, 2.4.0 vs 2.5.0 rules: `python tools/eval/benign_eval.py`
   (`pip install onnxruntime pillow numpy`; images stay in memory).
5. Pick the threshold per class, set it in `PreciseSpatialDetector.getPerClassThreshold`, release with `publishUpdate`. Switch the log off afterwards.
6. 2.6.0+ phones with relay 1.6.0: a long press on a plate on the child's phone marks it as a mistake.
   The summary then shows "Plates the child marked as a mistake" per class and app (same numbers as a
   detection, nothing else). The parent view on the child's phone shows the count even with the log off.

## Family DNS (app 2.6.0+)

Parent phone: Korlátok → MI képernyővédelem → "Családbarát DNS-szűrő": Kikapcsolva (default),
CleanBrowsing Family, AdGuard Family (both: adult sites blocked, Google / Bing / YouTube forced into
safe mode) or Cloudflare for Families (adult + malware, search not filtered). The choice travels in
`protection_update`. The child's phone shows "Kapcsold be a családbarát szűrőt"; tapping it opens
Android's VPN consent once. After that it starts by itself after boot and on every change.

- Only DNS goes through the tunnel (virtual DNS `10.111.222.2`, the only routed address); all other
  traffic stays on the normal network. Nothing is logged on the phone or on our relay.
- The parent's "Ma"/protection screen shows whether it runs on the child's phone (heartbeat).
- Revoking the VPN (Settings or another VPN app) records a "protection off" signal for the parent.
- Not covered: browsers with their own DNS-over-HTTPS ("secure DNS" in Chrome/Firefox: switch it off
  on the child's phone), Private DNS in "strict" mode (Settings → Network → Private DNS: set it to
  "Automatic" or "Off"), and another VPN (only one runs at a time). For a filter the child cannot
  turn off, set "Always-on VPN" + "Block connections without VPN" for SafeFrame in Android's VPN
  settings.

## Release 2.6.0 (relay 1.6.0)

Order: relay first (`deploy-relay.sh`, health `1.6.0`), then `config.json` if wanted, then the app
canary (`publishUpdate -Pcanary=true -PcanaryDevices=<id>`), then stable. The 2.6.0 app also works
against relay 1.5.0 except the mistake reports (the detection-log batch with `reports` gets 400 until
the relay is updated, so switch the detection log on only after the relay).

Phone checks: `PerfMetrics` latency and `Bőrkihagyás` in a game, temperature after 20 min of TikTok,
`Csempe` with `Hőtartalék`; a covered image stays covered on a still screen for 30 s (no flash every
2–3 s); while scrolling the plate moves with the content; the first start benchmarks (INT8, maybe
FP32, XNNPACK), the second warms up only the winner (Metrics screen: model name, "· XNNPACK" when chosen).

## Rotate APNs key

1. Create a new key in Apple Developer → Keys (APNs). Note the new Key ID.
2. Replace `secrets/apns_key.p8`, set `APNS_KEY_ID` in `.env`.
3. `docker compose up -d api`. Revoke the old key after one day.

## Rotate FCM service account

1. Firebase console → Project settings → Service accounts → Generate new private key.
2. Replace `secrets/fcm_service_account.json`, `docker compose up -d api`.
3. Delete the old key in Google Cloud IAM.

## Backups and restore

The `backup` service writes `backups/safeframe-YYYY-MM-DD.dump` nightly and keeps 14 days.

```bash
docker compose stop api
docker compose exec -T db pg_restore -U safeframe -d safeframe --clean --if-exists < backups/safeframe-2026-11-01.dump
docker compose start api
```

## Monitoring

- `/health` – liveness (Docker `HEALTHCHECK`).
- `/metrics` – Prometheus: `safeframe_http_requests_total{route,status}`,
  `safeframe_push_total{platform,result}`, `safeframe_messages_total`, Node defaults.
- Logs are JSON (pino) with method, route and status only – no bodies, headers or tokens.

## Erasure requests

A device erases itself with `DELETE /devices/:id` ("Minden adat törlése" in the app). For a manual
request, look up the device id shown in the app's Settings → Adatvédelem and run
`DELETE FROM devices WHERE id = '…';` (cascades memberships and pairings; empty families and
their mailbox go with them on the next purge).

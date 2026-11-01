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
git clone -b v1-production https://github.com/xdrandomcool1/SafeFrame.git && cd SafeFrame/SafeFrame-Backend
sh scripts/setup-server.sh https://api.<your-domain>   # asks for the tunnel token
```

The script creates `secrets/` (random DB password, empty push files), writes `.env`, starts
`db`, `api`, `backup` and `tunnel`, and checks `/health` locally and publicly. Push is optional:
empty `apns_key.p8` / `fcm_service_account.json` mean no push, and the apps poll instead. To enable
it later, put the real files into `secrets/`, set `APNS_*` in `.env`, `docker compose up -d api`.

3. Set the same URL as `SAFEFRAME_API_BASE_URL` in the Codemagic environment group
   `safeframe_ios` (used by the iOS and Android workflows) and rebuild the apps.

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
2. **Clients → Create client**, three times:
   - **Web application** "SafeFrame relay" → its client id is `GOOGLE_WEB_CLIENT_ID`.
   - **Android**, package `com.childsafety.engine`, SHA-1 of the release key
     `90:9E:02:5F:18:93:C0:21:08:F5:B9:70:A0:F3:D6:D7:86:78:94:05`
     (`apksigner verify --print-certs SafeFrame-v*.apk`). Nothing to copy from it.
   - **iOS**, bundle id `com.childsafety.parent` → its client id is `SF_GOOGLE_IOS_CLIENT_ID`, and
     the "iOS URL scheme" (`com.googleusercontent.apps.…`) is `SF_GOOGLE_IOS_URL_SCHEME`.
3. Android: `GOOGLE_WEB_CLIENT_ID=…` in `SafeFrame-Android/local.properties`, rebuild.
4. iOS: `SF_GOOGLE_IOS_CLIENT_ID` and `SF_GOOGLE_IOS_URL_SCHEME` in the Codemagic group
   `safeframe_ios`, rebuild the IPAs.
5. Relay: `GOOGLE_CLIENT_IDS=<web id>,<ios id>` in `.env`, then `docker compose up -d api`.
   `POST /accounts/google` answers 404 `accounts_disabled` until this is set.

## Upgrade

```bash
git pull && docker compose up -d --build api   # migrations run automatically at container start
```

Check migrations without applying them: `docker compose run --rm api node dist/migrate.js --dry-run`.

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

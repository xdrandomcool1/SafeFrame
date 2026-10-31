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

```bash
git clone … && cd SafeFrame/SafeFrame-Backend
cp .env.example .env            # fill APNS_* and SAFEFRAME_API_BASE_URL
mkdir -p secrets backups && chmod 700 secrets
openssl rand -base64 32 > secrets/db_password
echo "postgres://safeframe:$(cat secrets/db_password)@db:5432/safeframe" > secrets/database_url
echo "db:5432:safeframe:safeframe:$(cat secrets/db_password)" > secrets/pgpass && chmod 600 secrets/pgpass
# copy apns_key.p8, fcm_service_account.json, cloudflare_tunnel_token into secrets/
docker compose --profile tunnel up -d --build
curl -s http://127.0.0.1:8080/health     # {"ok":true,"version":"1.0.0"}
```

In Cloudflare Zero Trust, point the tunnel's public hostname at `http://api:8080`. Do **not**
expose `/metrics` publicly: add a Cloudflare Access policy or route only `/health`, `/devices*`,
`/pairing*`, `/families*`.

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

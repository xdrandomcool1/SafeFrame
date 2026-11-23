#!/bin/sh
# First-time setup of the relay on a Docker host (Proxmox VM/LXC), behind a Cloudflare Tunnel.
#   ./scripts/setup-server.sh https://api.example.com
# Asks for the tunnel token on stdin (kept out of shell history). Re-running keeps existing secrets.
set -eu
cd "$(dirname "$0")/.."

URL="${1:-}"
case "$URL" in
  https://*) ;;
  *) echo "usage: $0 https://api.your-domain"; exit 1 ;;
esac

mkdir -p secrets backups releases detections
chmod 700 secrets

if [ ! -s secrets/db_password ]; then
  openssl rand -hex 24 > secrets/db_password
fi
PW="$(cat secrets/db_password)"
echo "postgres://safeframe:$PW@db:5432/safeframe" > secrets/database_url
echo "db:5432:safeframe:safeframe:$PW" > secrets/pgpass
chmod 600 secrets/*

# Push is optional: empty files mean "no APNs / FCM" and the apps fall back to polling.
[ -e secrets/apns_key.p8 ] || : > secrets/apns_key.p8
[ -e secrets/fcm_service_account.json ] || : > secrets/fcm_service_account.json

if [ ! -s secrets/cloudflare_tunnel_token ]; then
  printf "Cloudflare tunnel token: "
  stty -echo 2>/dev/null || true
  read -r TOKEN
  stty echo 2>/dev/null || true
  echo
  printf "%s" "$TOKEN" > secrets/cloudflare_tunnel_token
  chmod 600 secrets/cloudflare_tunnel_token
fi

[ -e .env ] || cp .env.example .env
sed -i "s#^SAFEFRAME_API_BASE_URL=.*#SAFEFRAME_API_BASE_URL=$URL#" .env

# Compose bind-mounts file secrets with their host owner: hand each to the container user that
# reads it (api runs as node = 1000, cloudflared as nonroot = 65532; postgres reads as root).
chown 1000:1000 detections
chown 1000:1000 secrets/database_url secrets/apns_key.p8 secrets/fcm_service_account.json
chown 65532:65532 secrets/cloudflare_tunnel_token

docker compose --profile tunnel up -d --build

printf "Waiting for the API"
i=0
until curl -fsS http://127.0.0.1:8080/health >/dev/null 2>&1; do
  i=$((i + 1)); [ $i -gt 60 ] && { echo; docker compose logs --tail 50 api; exit 1; }
  printf "."; sleep 2
done
echo
echo "local:  $(curl -fsS http://127.0.0.1:8080/health)"
echo "public: $(curl -fsS "$URL/health" || echo 'not reachable yet - check the tunnel public hostname')"

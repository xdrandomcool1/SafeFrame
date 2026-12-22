#!/usr/bin/env bash
# =============================================================================
# SafeFrame DISZPÉCSER DEMO — indítás egy paranccsal
# =============================================================================
#   cd SafeFrame-Backend
#   bash scripts/demo-start.sh            # 8080-as port
#   PORT=8090 bash scripts/demo-start.sh  # másik port
#
# Mindig a .env.demo.example nyilvános demo értékeivel fut, memóriában tárolt adatokkal. A .env
# fájlt nem olvassa és nem írja: így egy éles beállítás nem keveredhet a demóba, és minden indítás
# ugyanabból a tiszta állapotból kezd. CSAK DEMÓRA.
# =============================================================================
set -euo pipefail
cd "$(dirname "$0")/.."

RED=$'\033[0;31m'; GREEN=$'\033[0;32m'; YELLOW=$'\033[0;33m'; BOLD=$'\033[1m'; RESET=$'\033[0m'
fail() { printf '%s\n' "${RED}[demo] $*${RESET}" >&2; exit 1; }

command -v node >/dev/null || fail "Nincs Node.js. A demóhoz Node 22 vagy újabb kell."
TSX=node_modules/.bin/tsx
[ -x "$TSX" ] || fail "Hiányoznak a csomagok. Futtasd egyszer, internettel: npm ci"

WANTED_PORT="${PORT:-}"
set -a
# shellcheck disable=SC1091
. ./.env.demo.example
set +a
PORT="${WANTED_PORT:-$PORT}"
export PORT
export SAFEFRAME_API_BASE_URL="http://localhost:${PORT}"
export SF_DISPATCHER_RELAY_URL="http://127.0.0.1:${PORT}"
unset DATABASE_URL REDIS_URL

if command -v lsof >/dev/null && lsof -nP -iTCP:"$PORT" -sTCP:LISTEN >/dev/null 2>&1; then
  fail "A ${PORT}-as port foglalt (talán már fut a demo). Állítsd le, vagy: PORT=8090 bash scripts/demo-start.sh"
fi

"$TSX" scripts/demo-seed.ts

# A gép címe a helyi hálózaton: a telefonok csak ezen érik el, a localhost-ot nem.
LAN_IP=""
if command -v ipconfig >/dev/null; then
  for i in en0 en1 en2 en3 en4 en5; do
    LAN_IP="$(ipconfig getifaddr "$i" 2>/dev/null || true)"
    [ -n "$LAN_IP" ] && break
  done
fi
[ -n "$LAN_IP" ] || LAN_IP="$(hostname -I 2>/dev/null | awk '{print $1}' || true)"

echo
echo "${BOLD}SafeFrame diszpécser — SZIMULÁCIÓ / DEMÓ${RESET}"
if [ -n "$LAN_IP" ]; then
  echo "${GREEN}  Dashboard (ezt nyisd meg, így a QR-kód telefonról is működik):${RESET}"
  echo "    ${BOLD}http://${LAN_IP}:${PORT}/dispatcher.html${RESET}"
  echo "  Ha a telefon nem éri el a gépet (vendég Wi-Fi), ez is jó, telefon nélkül:"
else
  echo "${YELLOW}  Nincs helyi hálózat, telefon most nem tud csatlakozni. Dashboard:${RESET}"
fi
echo "    http://localhost:${PORT}/dispatcher.html"
echo "  Token: ${BOLD}${SF_DISPATCHER_TOKEN}${RESET}"
echo "  Leállítás: Ctrl+C. Újraindításkor minden eset visszaáll az alaphelyzetbe."
echo

# A beküldött fotók ideiglenes mappába mennek, és leállításkor törlődnek.
SF_WITNESS_PHOTOS_DIR="$(mktemp -d "${TMPDIR:-/tmp}/safeframe-demo-photos.XXXXXX")"
export SF_WITNESS_PHOTOS_DIR
SERVER=""
finish() {
  [ -n "$SERVER" ] && kill "$SERVER" 2>/dev/null && wait "$SERVER" 2>/dev/null
  rm -f -- "${SF_WITNESS_PHOTOS_DIR:?}"/*.jpg "${SF_WITNESS_PHOTOS_DIR:?}"/*.png
  rmdir -- "$SF_WITNESS_PHOTOS_DIR" 2>/dev/null || true
}
trap finish EXIT
trap 'exit 0' INT TERM

# A szerver naplója fájlba megy, hogy a cím és a token a képernyőn maradjon.
LOG="${TMPDIR:-/tmp}/safeframe-demo.log"
"$TSX" src/start-server.ts >"$LOG" 2>&1 &
SERVER=$!
for _ in $(seq 1 40); do
  curl -fs -o /dev/null "http://127.0.0.1:${PORT}/dispatcher.html" 2>/dev/null && break
  kill -0 "$SERVER" 2>/dev/null || { tail -20 "$LOG" >&2; fail "A szerver nem indult el. Napló: $LOG"; }
  sleep 0.25
done
echo "${GREEN}  Fut.${RESET} Napló: $LOG"
wait "$SERVER"

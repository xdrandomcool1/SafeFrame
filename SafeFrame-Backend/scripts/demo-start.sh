#!/usr/bin/env bash
# =============================================================================
# SafeFrame DISZPÉCSER DEMO — gyorsindító (egy paranccsal)
# =============================================================================
# Használat:
#   cd SafeFrame-Backend
#   bash scripts/demo-start.sh
#
# Amit csinál:
#   1. Bemásolja a .env.demo.example-t .env-be (ha még nincs .env)
#   2. Betölti a környezeti változókat
#   3. Lefuttatja a demo seed-et (data/demo-seed.json)
#   4. Elindítja a szervert demo módban
#   5. Kiírja a demo URL-eket és a tokent
#
# !!! CSAK DEMÓRA !!! A .env.demo.example nyilvános demo tokeneket tartalmaz.
# =============================================================================
set -euo pipefail

cd "$(dirname "$0")/.."

# --- Színek ----------------------------------------------------------------
BOLD='\033[1m'
DIM='\033[2m'
RED='\033[0;31m'
GREEN='\033[0;32m'
YELLOW='\033[0;33m'
CYAN='\033[0;36m'
MAGENTA='\033[0;35m'
RESET='\033[0m'

info()  { printf "${CYAN}%s${RESET}\n" "$*"; }
ok()    { printf "${GREEN}%s${RESET}\n" "$*"; }
warn()  { printf "${YELLOW}%s${RESET}\n" "$*"; }
title() { printf "${BOLD}${MAGENTA}%s${RESET}\n" "$*"; }

# --- 1) .env ---------------------------------------------------------------
if [ ! -f .env ]; then
  cp .env.demo.example .env
  ok "[demo] .env létrehozva a .env.demo.example alapján."
else
  warn "[demo] Már létezik .env — azt használom (nem írom felül)."
fi

# --- 2) Környezet betöltése (a szerver process.env-ből olvas, nincs dotenv) --
set -a
# shellcheck disable=SC1091
. ./.env
set +a

PORT="${PORT:-8080}"
BASE="http://localhost:${PORT}"

# --- 3) Demo seed ----------------------------------------------------------
title ""
title "  SafeFrame Diszpécser DEMO — indulás..."
title ""
info "[demo] Demo adatok feltöltése (seed)..."
npx tsx scripts/demo-seed.ts
ok "[demo] Seed kész."

# --- 4) Üzenetek a demo felületekről ---------------------------------------
printf ""
title "  ─────────────────────────────────────────────────────────────"
ok "  Demo szerver indul:  ${BASE}"
printf ""
info "  Diszpécser dashboard : ${BOLD}${BASE}/dispatcher.html${RESET}"
info "  Szemtanú jelentés    : ${BOLD}${BASE}/witness.html${RESET}"
info "  Térkép / POI API     : ${BASE}/api/pois"
printf ""
warn "  Diszpécser token     : ${BOLD}demo-dispatcher-token-2026${RESET}"
warn "  (a dispatcher.html login mezőjébe ezt írd be)"
printf ""
info "  Demo incidensek      : Budapest, Debrecen, Szeged, Pécs"
info "  Szemtanú fotók       : data/witness-photos/demo-1..4.jpg"
printf ""
title "  ─────────────────────────────────────────────────────────────"
warn "  FIGYELEM: DEMÓ mód — nyilvános tokenek, élesben NE használd!"
title "  ─────────────────────────────────────────────────────────────"
printf ""

# --- 5) Szerver indul ------------------------------------------------------
info "[demo] Szerver indítása (Ctrl+C a leállításhoz)..."
printf ""
exec npx tsx src/start-server.ts

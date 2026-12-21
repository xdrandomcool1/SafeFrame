#!/usr/bin/env bash
# Checks that a relay deployment actually works (relay 1.8.0, docs/OPERATIONS_AND_DEPLOY_GUIDE.md "Deploy verification").
# Run on the build PC after deploy-relay.sh, or any time from anywhere:
#
#   SafeFrame-Backend/scripts/verify-deploy.sh https://api.<domain>
#   SafeFrame-Backend/scripts/verify-deploy.sh https://api.<domain> --expect-version 1.8.0
#   SafeFrame-Backend/scripts/verify-deploy.sh http://127.0.0.1:8080   # on the server itself
#
# What it checks, and what it prints:
#   1. GET /health         200, and the relay version (--expect-version fails on a different one);
#   2. GET /health/deep    the store, the releases disk and the detections directory; 200 only when
#                          every check passed (503 fails, with the failing check named).
#                          Relay 1.19.2+ requires the operator token here: put SF_OPERATOR_TOKEN
#                          in the environment and it is sent as a Bearer credential.
#   3. GET /app/android/config  200 or 404 (404 = no config.json, which is fine); prints the fields;
#   4. GET /app/android/latest  unsigned, so it must be the stable release: prints the versionCode
#                          and versionName, and fails when the answer is not self-consistent (the
#                          download path must point at that versionCode). A canary in the manifest
#                          never changes the unsigned answer, so this is the stable check.
#
# Exits 0 when everything matches, 1 on a failed check, 2 on a bad command line. No jq needed: the
# fields are pulled out with sed, so it runs on Git Bash with nothing installed.
set -euo pipefail

usage() { sed -n '2,20p' "$0"; }

log()  { printf '%s\n' "$*"; }
fail() { printf 'FAIL: %s\n' "$*" >&2; exit 1; }

BASE=""
EXPECT_VERSION=""
while [ $# -gt 0 ]; do
  case "$1" in
    --expect-version) [ $# -ge 2 ] || { usage >&2; exit 2; }; EXPECT_VERSION="$2"; shift 2 ;;
    -h|--help) usage; exit 0 ;;
    -*) printf 'unknown option: %s\n' "$1" >&2; usage >&2; exit 2 ;;
    *)
      [ -z "$BASE" ] || { printf 'only one base URL is accepted\n' >&2; usage >&2; exit 2; }
      BASE="$1"; shift ;;
  esac
done
[ -n "$BASE" ] || { usage >&2; exit 2; }
# A trailing slash would make every path below `//health`.
BASE="${BASE%/}"

# curl wrapper: the HTTP code on the first line, the body after it. Never exits non-zero on an HTTP
# error status; a transport failure (DNS, refused connection) is a failed check, not a crash.
# The optional second argument is a Bearer credential (the operator token, for /health/deep).
fetch() {
  local url="$1" token="${2:-}" out
  if [ -n "$token" ]; then
    out="$(curl -sS -m 15 -H "Authorization: Bearer $token" -w '\n%{http_code}' "$url" 2>/dev/null)" || fail "cannot reach $url"
  else
    out="$(curl -sS -m 15 -w '\n%{http_code}' "$url" 2>/dev/null)" || fail "cannot reach $url"
  fi
  printf '%s\n%s\n' "${out##*$'\n'}" "${out%$'\n'*}"
}

# The value of a JSON string or number field: `json_field <body> <key>`.
# Matches `"key":<value>`; the answers checked here are flat and single-line, and the greedy match
# takes the last occurrence, which is the outermost one. No jq, no python on the build PC.
json_field() {
  local body="$1" key="$2"
  printf '%s' "$body" | sed -n "s/.*\"$key\":[ ]*\"\{0,1\}\([^\",}]*\)\"\{0,1\}.*/\1/p"
}

log "relay check: $BASE"

# --- 1. /health ---
OUT="$(fetch "$BASE/health")"
CODE="$(printf '%s' "$OUT" | head -1)"
BODY="$(printf '%s' "$OUT" | tail -n +2)"
[ "$CODE" = "200" ] || fail "/health answered $CODE (expected 200): $BODY"
VERSION="$(json_field "$BODY" version)"
[ -n "$VERSION" ] || fail "/health has no version field: $BODY"
if [ -n "$EXPECT_VERSION" ] && [ "$VERSION" != "$EXPECT_VERSION" ]; then
  fail "/health reports relay version $VERSION, expected $EXPECT_VERSION (is the new image running?)"
fi
log "  ok  /health 200, relay $VERSION"

# --- 2. /health/deep ---
# Relay 1.19.2+ answers this only with the operator token (SF_OPERATOR_TOKEN in the environment).
OUT="$(fetch "$BASE/health/deep" "${SF_OPERATOR_TOKEN:-}")"
CODE="$(printf '%s' "$OUT" | head -1)"
BODY="$(printf '%s' "$OUT" | tail -n +2)"
case "$CODE" in
  200)
    FREE="$(json_field "$BODY" releasesFreeBytes)"
    DETECTIONS="$(json_field "$BODY" detections)"
    if [ -n "$FREE" ]; then
      log "  ok  /health/deep 200, $((FREE / 1024 / 1024)) MB free for releases, detections $DETECTIONS"
    else
      log "  ok  /health/deep 200, detections $DETECTIONS"
    fi
    ;;
  404) log "  --  /health/deep 404: the relay predates 1.8.0, this call went through the tunnel, or no SF_OPERATOR_TOKEN is set on the relay" ;;
  401) fail "/health/deep 401: the SF_OPERATOR_TOKEN sent here is not the relay's operator token" ;;
  503) fail "/health/deep 503, a check failed: $BODY" ;;
  *)   fail "/health/deep answered $CODE: $BODY" ;;
esac

# --- 3. /app/android/config ---
OUT="$(fetch "$BASE/app/android/config")"
CODE="$(printf '%s' "$OUT" | head -1)"
BODY="$(printf '%s' "$OUT" | tail -n +2)"
case "$CODE" in
  200)
    # Print the fields the operator cares about; a missing one means "built-in default".
    FIELDS=""
    for key in smallBoxBoost smallBoxArea tinyBoxArea tinyBoxMinScore minSkin minSkinTorso tiles confirmMargin; do
      value="$(json_field "$BODY" "$key")"
      if [ -n "$value" ]; then FIELDS="$FIELDS $key=$value"; fi
    done
    log "  ok  /app/android/config 200:${FIELDS:- (all defaults)}"
    ;;
  404) log "  ok  /app/android/config 404 (no config.json: phones use the built-in defaults)" ;;
  *)   fail "/app/android/config answered $CODE (expected 200 or 404): $BODY" ;;
esac

# --- 4. /app/android/latest, unsigned ---
OUT="$(fetch "$BASE/app/android/latest")"
CODE="$(printf '%s' "$OUT" | head -1)"
BODY="$(printf '%s' "$OUT" | tail -n +2)"
[ "$CODE" = "200" ] || fail "/app/android/latest answered $CODE (expected 200): $BODY"
APP_CODE="$(json_field "$BODY" versionCode)"
APP_NAME="$(json_field "$BODY" versionName)"
[ -n "$APP_CODE" ] && [ -n "$APP_NAME" ] || fail "/app/android/latest has no versionCode/versionName: $BODY"
# A manifest whose path points at another version would offer a phone the wrong APK.
PATH_FIELD="$(json_field "$BODY" path)"
[ "$PATH_FIELD" = "/app/android/apk/$APP_CODE" ] || fail "/app/android/latest path is '$PATH_FIELD', expected /app/android/apk/$APP_CODE"
log "  ok  /app/android/latest 200, stable app $APP_NAME (versionCode $APP_CODE)"

# --- 5. the website (relay 1.9.0) ---
OUT="$(fetch "$BASE/")"
CODE="$(printf '%s' "$OUT" | head -1)"
BODY="$(printf '%s' "$OUT" | tail -n +2)"
case "$CODE" in
  200)
    case "$BODY" in
      *SafeFrame*) log "  ok  / 200, the download page is served" ;;
      *) fail "/ answered 200 but it is not the download page: $(printf '%s' "$BODY" | head -c 120)" ;;
    esac
    ;;
  404) log "  --  / 404: the relay predates 1.9.0 (no website in the image)" ;;
  *)   fail "/ answered $CODE: $(printf '%s' "$BODY" | head -c 200)" ;;
esac

# --- 6. /app/android/download, the page's own JSON ---
OUT="$(fetch "$BASE/app/android/download")"
CODE="$(printf '%s' "$OUT" | head -1)"
BODY="$(printf '%s' "$OUT" | tail -n +2)"
case "$CODE" in
  200)
    DL_CODE="$(json_field "$BODY" versionCode)"
    DL_PATH="$(json_field "$BODY" downloadPath)"
    # The page and the self-update must offer the same version, or two people get two "latest"es.
    [ "$DL_CODE" = "$APP_CODE" ] || fail "/app/android/download says versionCode $DL_CODE, /latest says $APP_CODE"
    case "$DL_PATH" in
      /app/android/universal/*|/app/android/apk/*) ;;
      *) fail "/app/android/download downloadPath is '$DL_PATH'" ;;
    esac
    log "  ok  /app/android/download 200, versionCode $DL_CODE via $DL_PATH"
    ;;
  404) log "  --  /app/android/download 404: nothing published yet, or the relay predates 1.9.0" ;;
  *)   fail "/app/android/download answered $CODE: $BODY" ;;
esac

log "all checks passed"

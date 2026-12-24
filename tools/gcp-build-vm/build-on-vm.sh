#!/usr/bin/env bash
# Builds SafeFrame on the GCE build VM from the Mac's working tree (uncommitted changes included).
#
#   sh tools/gcp-build-vm/build-on-vm.sh            # test:    Rust host lib + core/app unit tests + Wear compile
#   sh tools/gcp-build-vm/build-on-vm.sh debug      # debug:   SafeFrame-v<v>-debug.apk (emulator), copied back
#   SF_ALLOW_KEYS_ON_VM=1 sh tools/gcp-build-vm/build-on-vm.sh release
#                                                   # release: signed SafeFrame-v<v>.apk, -universal.apk and Wear APK, copied back
#
# Starts the VM if it is stopped (it does NOT stop it again: the 23:00 schedule does, or
# `gcloud compute instances stop sf-build --zone us-central1-a`).
#
# Signing keys never live on the VM's disk. Only `release` sends them, and only when
# SF_ALLOW_KEYS_ON_VM=1 is set: the three key files and the passwords from
# SafeFrame-Android/local.properties go into /dev/shm (RAM) on the VM for that one build and
# are deleted afterwards, also when the build fails or is interrupted. A Gradle daemon is not used
# for it, so no process keeps them. Nothing secret is printed.
set -euo pipefail

MODE="${1:-test}"
NAME="${SF_VM_NAME:-sf-build}"
ZONE="${SF_ZONE:-us-central1-a}"
REPO="$(cd "$(dirname "$0")/../.." && pwd)"
PROJECT="$(gcloud config get-value project 2>/dev/null)"
[ -n "$PROJECT" ] || { echo "No gcloud project set" >&2; exit 1; }
HOST="${NAME}.${ZONE}.${PROJECT}"
REMOTE_DIR="SafeFrame"
KEYDIR="/dev/shm/sf-keys"

case "$MODE" in
  test|debug|release) ;;
  *) echo "usage: $0 [test|debug|release]" >&2; exit 2 ;;
esac
if [ "$MODE" = release ] && [ "${SF_ALLOW_KEYS_ON_VM:-0}" != 1 ]; then
  echo "release sends the signing keys to the VM's RAM for one build; set SF_ALLOW_KEYS_ON_VM=1 to allow it." >&2
  exit 2
fi

echo "== VM $NAME ($ZONE)"
status="$(gcloud compute instances describe "$NAME" --zone "$ZONE" --format='value(status)')"
if [ "$status" != RUNNING ]; then
  echo "status $status, starting"
  gcloud compute instances start "$NAME" --zone "$ZONE" >/dev/null
fi
# The ephemeral IP changes on every start: refresh the ssh alias $HOST.
gcloud compute config-ssh --quiet >/dev/null
for i in $(seq 1 30); do
  ssh -o BatchMode=yes -o ConnectTimeout=5 -o StrictHostKeyChecking=accept-new "$HOST" true 2>/dev/null && break
  [ "$i" = 30 ] && { echo "ssh to $HOST does not answer" >&2; exit 1; }
  sleep 5
done

echo "== sync working tree"
rsync -az --delete \
  --exclude '.git/' --exclude '.gradle/' --exclude 'build/' --exclude '.cxx/' --exclude '.kotlin/' \
  --exclude 'rust-core/target/' --exclude 'node_modules/' --exclude '.build/' \
  --exclude 'SafeFrame-iOS-Parent/' --exclude 'SafeFrame-Backend/' --exclude '_backup/' --exclude '_tmp_*' --exclude '.claude/' \
  --exclude 'safeframe.skill*' --exclude 'local.properties' --exclude '*.apk' --exclude '*.ipa' --exclude 'runs/' --exclude 'dist/' \
  "$REPO/" "$HOST:$REMOTE_DIR/"

# The VM's local.properties: its own sdk.dir plus the non-secret build settings from the Mac.
python3 - "$REPO/SafeFrame-Android/local.properties" <<'PY' | ssh "$HOST" "cat > $REMOTE_DIR/SafeFrame-Android/local.properties"
import os, sys
keep = {"SAFEFRAME_API_BASE_URL", "FCM_PROJECT_ID", "FCM_APP_ID", "FCM_API_KEY", "FCM_SENDER_ID", "GOOGLE_WEB_CLIENT_ID"}
print("sdk.dir=__HOME__/android-sdk")  # __HOME__ is replaced on the VM below
path = sys.argv[1]
if os.path.exists(path):
    for line in open(path, encoding="utf-8"):
        k, sep, _ = line.strip().partition("=")
        if sep and k.strip() in keep:
            print(line.rstrip("\n"))
PY
ssh "$HOST" "sed -i \"s|__HOME__|\$HOME|\" $REMOTE_DIR/SafeFrame-Android/local.properties"

cleanup_keys() { ssh -o BatchMode=yes "$HOST" "rm -rf $KEYDIR" 2>/dev/null || true; }

if [ "$MODE" = release ]; then
  echo "== signing keys → VM RAM ($KEYDIR), removed after the build"
  trap cleanup_keys EXIT INT TERM
  # Key paths and passwords from local.properties; paths are rewritten to $KEYDIR/<file>.
  files="$(python3 - "$REPO/SafeFrame-Android/local.properties" "$KEYDIR" <<'PY'
import os, sys
props = {}
for line in open(sys.argv[1], encoding="utf-8"):
    line = line.strip()
    if not line or line[0] in "#!":
        continue
    k, sep, v = line.partition("=")
    if sep:
        props[k.strip()] = v.strip().replace("\\:", ":").replace("\\=", "=").replace("\\\\", "\\")
for k in ("SAFEFRAME_KEYSTORE_PATH", "SAFEFRAME_NEXT_KEYSTORE_PATH", "SAFEFRAME_LINEAGE_PATH"):
    p = os.path.expanduser(props.get(k, ""))
    if not os.path.isfile(p):
        sys.exit(f"{k} missing or not a file in local.properties")
    print(p)
PY
)"
  # shellcheck disable=SC2086
  set -- $files
  tar -cf - -C "$(dirname "$1")" "$(basename "$1")" -C "$(dirname "$2")" "$(basename "$2")" \
      -C "$(dirname "$3")" "$(basename "$3")" \
    | ssh "$HOST" "umask 077 && rm -rf $KEYDIR && mkdir -p $KEYDIR && tar -xf - -C $KEYDIR"
  python3 - "$REPO/SafeFrame-Android/local.properties" "$KEYDIR" <<'PY' | ssh "$HOST" "umask 077 && cat > $KEYDIR/env"
import os, shlex, sys
keydir = sys.argv[2]
for line in open(sys.argv[1], encoding="utf-8"):
    line = line.strip()
    if not line or line[0] in "#!":
        continue
    k, sep, v = line.partition("=")
    k = k.strip()
    if not sep or not k.startswith("SAFEFRAME_") or k == "SAFEFRAME_API_BASE_URL":
        continue
    v = v.strip().replace("\\:", ":").replace("\\=", "=").replace("\\\\", "\\")
    if k.endswith("_PATH"):
        v = keydir + "/" + os.path.basename(os.path.expanduser(v))
    print(f"export {k}={shlex.quote(v)}")
PY
fi

echo "== build ($MODE)"
case "$MODE" in
  test)
    remote='cd ~/SafeFrame/SafeFrame-Android/rust-core && cargo build --release --lib -q && cd .. &&
      sh ./gradlew :core:test :app:testDebugUnitTest :wear:compileDebugKotlin -PrequireNative=true' ;;
  debug)
    remote='cd ~/SafeFrame/SafeFrame-Android && sh ./gradlew :app:assembleDebug -PrequireRust=true' ;;
  release)
    remote="cd ~/SafeFrame/SafeFrame-Android && set -a && . $KEYDIR/env && set +a &&
      sh ./gradlew --no-daemon :app:assembleRelease :app:assembleUniversal :wear:assembleRelease -PrequireRust=true; rc=\$?; rm -rf $KEYDIR; exit \$rc" ;;
esac
start=$(date +%s)
ssh -t "$HOST" "bash -lc '$remote'"
echo "build time: $(( $(date +%s) - start )) s"

if [ "$MODE" != test ]; then
  echo "== APKs → $REPO"
  rsync -av --include 'SafeFrame-*.apk' --exclude '*' "$HOST:$REMOTE_DIR/" "$REPO/"
  [ "$MODE" = release ] && echo "Check the v3 signer before handing it out: apksigner verify --verbose --print-certs <apk>"
fi

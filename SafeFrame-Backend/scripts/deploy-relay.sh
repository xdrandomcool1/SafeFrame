#!/usr/bin/env bash
# Deploys this checkout's relay code to the server (docs/OPERATIONS_AND_DEPLOY_GUIDE.md "Deploy script").
# Run on the build PC (Git Bash / Linux / macOS) from anywhere:
#
#   SafeFrame-Backend/scripts/deploy-relay.sh            # host pve, container 133
#   SafeFrame-Backend/scripts/deploy-relay.sh --dry-run  # only shows what it would do
#
# Options / environment:
#   --host H     SSH host of the Proxmox node that runs the container (env DEPLOY_HOST, default pve;
#                CT 133 moved from prxmox to pve, checked 2026-12-18)
#   --ct N       LXC container id running Docker (env DEPLOY_CT, default 133)
#   --dir D      relay directory inside the container (env DEPLOY_DIR; default: found from the
#                running api container's compose working directory)
#   --allow-behind  deploy even though HEAD does not contain origin/main (puts older code back)
#
# What it does:
#   0. refuses a checkout whose HEAD does not contain origin/main (see --allow-behind);
#   1. tars only the code the image needs (src, drizzle, package files, Dockerfile, compose file,
#      scripts); never secrets/, .env, releases/, detections/, backups/;
#   2. scp to the node, `pct push` into the container;
#   3. in the container: takes an exclusive lock (/run/lock/safeframe-relay-deploy.lock), so a
#      second deploy stops before it changes anything; it is held until the script ends;
#      then saves the files it will replace to <dir>/.bak_<timestamp>.tgz and tags the
#      running image as safeframe-backend:rollback;
#   4. unpacks with `tar --no-same-owner` (no chown anywhere: secrets/ owners differ on purpose);
#   5. `docker compose build api && docker compose up -d api`;
#   6. waits up to 60 s for /health to answer 200 with the new version; otherwise restores the files
#      from the backup and starts the previous image again. If the running version is neither the
#      one before this deploy nor this one, somebody else deployed: nothing is rolled back.
set -euo pipefail

HOST="${DEPLOY_HOST:-pve}"
CT="${DEPLOY_CT:-133}"
DIR="${DEPLOY_DIR:-}"
DRY=0
ALLOW_BEHIND=0
while [ $# -gt 0 ]; do
  case "$1" in
    --host) HOST="$2"; shift 2 ;;
    --ct) CT="$2"; shift 2 ;;
    --dir) DIR="$2"; shift 2 ;;
    --dry-run) DRY=1; shift ;;
    --allow-behind) ALLOW_BEHIND=1; shift ;;
    -h|--help) sed -n '2,/^set /{/^#/p;}' "$0"; exit 0 ;;
    *) echo "unknown option: $1" >&2; exit 2 ;;
  esac
done
case "$CT" in (*[!0-9]*|'') echo "--ct must be a number" >&2; exit 2 ;; esac

cd "$(dirname "$0")/.."
VERSION="$(node -p "require('./package.json').version" 2>/dev/null || sed -n 's/.*"version": *"\([^"]*\)".*/\1/p' package.json | head -1)"
# The random part keeps two runs started in the same second from sharing file names.
STAMP="$(date +%Y%m%d-%H%M%S)-$RANDOM"

# Refuse to put older code back: HEAD has to contain what is on origin/main right now.
BEHIND=""
if ! GIT_TERMINAL_PROMPT=0 git fetch -q origin main 2>/dev/null; then
  BEHIND="cannot fetch origin/main, so this checkout may be older than it"
elif ! git merge-base --is-ancestor FETCH_HEAD HEAD; then
  BEHIND="HEAD does not contain origin/main ($(git rev-list --count HEAD..FETCH_HEAD) commits missing): deploying would put older code back"
fi
if [ -n "$BEHIND" ]; then
  if [ "$ALLOW_BEHIND" = 1 ]; then
    echo "warning: $BEHIND (--allow-behind)" >&2
  elif [ "$DRY" = 1 ]; then
    echo "(dry run) a real run would stop here: $BEHIND" >&2
  else
    echo "$BEHIND." >&2
    echo "Merge or rebase onto origin/main, or pass --allow-behind if this is what you want." >&2
    exit 1
  fi
fi

# Shown to whoever finds the deploy lock taken.
WHO="$(id -un)@$(hostname), $(git rev-parse --abbrev-ref HEAD 2>/dev/null) $(git rev-parse --short HEAD 2>/dev/null)"
WHO="$(printf '%s' "$WHO" | tr -cd 'A-Za-z0-9._@ ,/+-')"

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

# Only these paths are shipped and backed up. Nothing else on the server is touched.
# `web` (relay 1.9.0) is the download page and the upload page the image serves.
# `data` (dispatcher demo) is the committed hu-pois.geojson that GET /api/pois serves.
FILES="src web data drizzle package.json package-lock.json tsconfig.json tsconfig.build.json drizzle.config.ts Dockerfile .dockerignore docker-compose.yml .env.example scripts"
for f in $FILES; do [ -e "$f" ] || { echo "missing $f (run from a full checkout)" >&2; exit 1; }; done

TARBALL="sf-relay-$VERSION-$STAMP.tgz"
REMOTE_SH="sf-relay-remote-$STAMP.sh"
tar -czf "$WORK/$TARBALL" --exclude='*.bak_*' $FILES

cat > "$WORK/$REMOTE_SH" <<'REMOTE'
#!/usr/bin/env bash
set -euo pipefail
TARBALL="$1"; VERSION="$2"; STAMP="$3"; DIR="${4:-}"; FILES="$5"; WHO="${6:-unknown}"
# This run's own two files, removed however the script ends.
trap 'rm -f -- "/tmp/$TARBALL" "/tmp/sf-relay-remote-$STAMP.sh"' EXIT

# 0. Lock: one deploy at a time, taken before anything is read or changed. The kernel drops it
#    when the script (and every command it started) has exited, also after a kill.
LOCK=/run/lock/safeframe-relay-deploy.lock
command -v flock >/dev/null || { echo "flock is missing in the container; nothing was changed" >&2; exit 1; }
exec 9>>"$LOCK"
if ! flock -n 9; then
  echo "another relay deploy is running: $(cat "$LOCK" 2>/dev/null || echo 'no details')" >&2
  echo "Nothing was changed. Wait until it has finished, then run this again." >&2
  exit 1
fi
printf 'relay %s by %s, started %s, pid %s\n' "$VERSION" "$WHO" "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$$" > "$LOCK"
# Left over by runs that were killed. The age limit spares a run that has just copied its files.
find /tmp -maxdepth 1 -type f \( -name 'sf-relay-*.tgz' -o -name 'sf-relay-remote*.sh' \) -mmin +120 -delete || true

if [ -z "$DIR" ]; then
  ID="$(docker ps -q --filter label=com.docker.compose.service=api | head -1)"
  [ -n "$ID" ] || { echo "no running api container; pass --dir" >&2; exit 1; }
  DIR="$(docker inspect --format '{{ index .Config.Labels "com.docker.compose.project.working_dir" }}' "$ID")"
fi
[ -f "$DIR/docker-compose.yml" ] || { echo "$DIR has no docker-compose.yml" >&2; exit 1; }
cd "$DIR"
echo "relay dir: $DIR"

health() { curl -s -o /dev/null -w '%{http_code}' http://127.0.0.1:8080/health || true; }
version() { curl -fsS http://127.0.0.1:8080/health 2>/dev/null | sed -n 's/.*"version":"\([^"]*\)".*/\1/p'; }
OLD_VERSION="$(version || true)"
echo "running now: ${OLD_VERSION:-?}"

# 1. Backup of exactly the paths that will be replaced (never secrets/, releases/, detections/).
BACKUP=".bak_$STAMP.tgz"
EXISTING=""
for f in $FILES; do [ -e "$f" ] && EXISTING="$EXISTING $f"; done
tar -czf "$BACKUP" $EXISTING
echo "backup: $DIR/$BACKUP"

# 2. The image that runs now, kept for the way back.
OLD_ID="$(docker compose ps -q api | head -1)"
OLD_IMAGE=""
if [ -n "$OLD_ID" ]; then
  OLD_IMAGE="$(docker inspect --format '{{.Image}}' "$OLD_ID")"
  docker tag "$OLD_IMAGE" safeframe-backend:rollback
  echo "previous image tagged safeframe-backend:rollback"
fi

rollback() {
  local now
  now="$(version || true)"
  if [ -n "$now" ] && [ "$now" != "$OLD_VERSION" ] && [ "$now" != "$VERSION" ]; then
    echo "!! $1" >&2
    echo "!! NOT rolling back: version $now is running, neither ${OLD_VERSION:-?} (before this deploy)" >&2
    echo "!! nor $VERSION (this one), so somebody else deployed meanwhile. Nothing more is changed." >&2
    echo "Files in $DIR may be a mix: redeploy the newest code. This run's backup: $DIR/$BACKUP" >&2
    exit 1
  fi
  echo "!! $1 - rolling back" >&2
  # Remove what the new version added, then put the old files back.
  tar -tzf "/tmp/$TARBALL" | while read -r p; do
    case "$p" in */) ;; *) tar -tzf "$BACKUP" | grep -qxF "$p" || rm -f -- "$p" ;; esac
  done
  tar --no-same-owner -xzf "$BACKUP"
  if [ -n "$OLD_IMAGE" ]; then
    SAFEFRAME_IMAGE=safeframe-backend:rollback docker compose up -d --no-build api
  fi
  for _ in $(seq 1 30); do [ "$(health)" = 200 ] && break; sleep 2; done
  echo "after rollback: /health $(health), version $(version || echo '?')" >&2
  echo "The previous image runs as safeframe-backend:rollback; the next plain 'docker compose up -d api'" >&2
  echo "builds from the restored files. Logs: docker compose logs --tail 100 api" >&2
  exit 1
}

# 3. Unpack as root-owned files, keep everyone else's ownership (no chown, no -R anything).
tar --no-same-owner -xzf "/tmp/$TARBALL"

# 4. Build and restart only the api service.
docker compose build api || rollback "build failed"
docker compose up -d api || rollback "start failed"

# 5. Health: 200 with the new version within 60 s.
for i in $(seq 1 30); do
  if [ "$(health)" = 200 ] && [ "$(version)" = "$VERSION" ]; then
    echo "ok: /health 200, version $VERSION after $((i * 2)) s"
    exit 0
  fi
  sleep 2
done
rollback "/health did not answer 200 with version $VERSION within 60 s"
REMOTE

echo "relay $VERSION -> $HOST, container $CT${DIR:+, $DIR}"
echo "files: $FILES"
if [ "$DRY" = 1 ]; then
  echo "(dry run) would copy $TARBALL ($(wc -c < "$WORK/$TARBALL") bytes) and run the remote steps:"
  sed -n '/^# 0\./,$p' "$WORK/$REMOTE_SH" | grep '^# [0-9]' || true
  exit 0
fi

# The container must live on this node (pct only sees local guests); name the right one if not.
# shellcheck disable=SC2029
if ! ssh "$HOST" "test -f /etc/pve/lxc/$CT.conf"; then
  WHERE="$(ssh "$HOST" "ls /etc/pve/nodes/*/lxc/$CT.conf 2>/dev/null" | sed -n 's#^/etc/pve/nodes/\([^/]*\)/lxc/.*#\1#p' | head -1)"
  echo "container $CT is not on $HOST${WHERE:+; it runs on node $WHERE (use --host $WHERE or DEPLOY_HOST=$WHERE)}" >&2
  exit 1
fi

scp -q "$WORK/$TARBALL" "$WORK/$REMOTE_SH" "$HOST:/tmp/"
# The node's copies go away either way; after a failed push also whatever reached the container.
# shellcheck disable=SC2029  # the values are expanded here on purpose
ssh "$HOST" "rc=0
  pct push $CT /tmp/$TARBALL /tmp/$TARBALL && pct push $CT /tmp/$REMOTE_SH /tmp/$REMOTE_SH || rc=1
  rm -f /tmp/$TARBALL /tmp/$REMOTE_SH
  [ \$rc = 0 ] || pct exec $CT -- rm -f /tmp/$TARBALL /tmp/$REMOTE_SH
  exit \$rc"
# shellcheck disable=SC2029
ssh "$HOST" "pct exec $CT -- bash /tmp/$REMOTE_SH '$TARBALL' '$VERSION' '$STAMP' '$DIR' '$FILES' '$WHO'"
echo "Public check (through Cloudflare): curl -s https://<api>/health"

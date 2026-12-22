# Relay deploy script — 2026-12-22

`SafeFrame-Backend/scripts/deploy-relay.sh` only. No relay version bump, no API or app change.

On 2026-12-22 two deploys (1.22.1 and 1.23.0) ran 90 seconds apart. The first one's health check saw
1.23.0 instead of its own version and "rolled back" to 1.22.0, undoing the second and leaving a mix of
files on the server.

## Fixed
- **One deploy at a time:** an exclusive `flock` in the container, taken before the backup and held
  until the health check or rollback is over. A second run changes nothing and names the holder.
- **No rollback over another deploy:** only when the running version is the previous one, the one
  being deployed, or nothing answers.
- **Two runs no longer share `/tmp/sf-relay-remote.sh`:** the file names are unique per run, so one
  run cannot overwrite the script the other is executing.
- **Leftovers in `/tmp`** are removed when a run ends, and older than two hours at the next deploy.

## Added
- The script refuses a checkout whose HEAD does not contain `origin/main`; `--allow-behind` overrides.

Checkouts from before this change still have no lock: merge `origin/main` before deploying from them.

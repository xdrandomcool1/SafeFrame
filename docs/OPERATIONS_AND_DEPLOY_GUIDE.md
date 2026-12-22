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
| `SAFEFRAME_ADMIN_TOKEN` | `.env` (relay 1.9.0) | Publishing a release from the website; empty = no `/admin` |
| `REGISTRY`, `REGISTRY_USER`, `REGISTRY_PASSWORD` | Codemagic env group `backend` | Image push |

`secrets/` and `.env` are gitignored. Never commit them.

## First deploy (Proxmox VM / LXC with Docker)

1. Cloudflare Zero Trust → Networks → Tunnels → Create a tunnel (Cloudflared). Copy the token.
   Public hostname: `api.<your-domain>` → service `HTTP`, URL `api:8080`. Since relay 1.9.0 add a
   second public hostname on the same tunnel for the website: `safeframe.csg.technology` →
   `HTTP` → `api:8080` (the download page and `/admin`).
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

Do **not** expose `/metrics` publicly: since relay 1.19.2 it requires the operator token
(`SF_OPERATOR_TOKEN`, sent as `Authorization: Bearer …`) and a request through Cloudflare still
gets 404 — keep it that way, and add a Cloudflare Access policy or route only `/health`,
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
   `/metrics` (from inside the LAN, with the operator token: `curl -H "Authorization: Bearer
   $SF_OPERATOR_TOKEN" http://127.0.0.1:8080/metrics`).

## Enable Google sign-in (mandatory parent app, optional family restore)

Android 4.0.6 and iOS parent 4.0.5 require Google sign-in for the real parent app; the child never
signs in. Family backup/restore with a 12-character code remains a separate optional choice. Without
these ids the parent gate shows an honest configuration error and stays closed; child setup still works.

1. <https://console.cloud.google.com> → the project (the Firebase one is fine) → **Google Auth
   Platform / OAuth consent screen**: External, app name "SafeFrame", your e-mail; no extra
   scopes (only the subject id is used). Add yourself as a test user while it is in testing.
2. **Clients → Create client**, twice:
   - **Web application** "SafeFrame relay" → its client id is `GOOGLE_WEB_CLIENT_ID`.
   - **Android**, package `com.childsafety.engine`, SHA-1 of the **current** release signer
     `10:1B:12:E7:F4:D2:25:CA:8D:1D:52:F2:C7:22:B9:A1:60:4C:D1:40`
     (`apksigner verify --print-certs SafeFrame-v*.apk`, checked on 4.0.7 and 4.1.0; the key set changed in 3.7.4). Nothing to copy from
     it. The APKs are signed with a key lineage (2.6.0+, "Signing key"); `DE:BE:80:A0:…:71:72:83` is
     the first key of the lineage (debug APKs are signed with it); register it as a **second** Android
     client, because Android reports the oldest certificate to callers of the old signature API. Without this client the account
     picker fails on Android with a developer error even though the web id is right.
   - **iOS** (SafeFrame Szülő 1.5.0+), bundle id `com.childsafety.parent`, no App Store id or team
     needed. Its client id (`<number>-<…>.apps.googleusercontent.com`) is `GOOGLE_IOS_CLIENT_ID`.
     The iPhone signs in without the Google SDK (PKCE, `openid` only, no client secret) and is
     redirected to `com.googleusercontent.apps.<number>-<…>:/oauth2redirect`; nothing else to set.
3. Android: `GOOGLE_WEB_CLIENT_ID=…` in `SafeFrame-Android/local.properties`, rebuild.
   iOS: on the build Mac `GOOGLE_IOS_CLIENT_ID = …` in `SafeFrame-iOS-Parent/Config/Local.xcconfig`
   (gitignored; a Release build stops without it); `GOOGLE_IOS_CLIENT_ID` as a GitHub repository secret (`.github/workflows/ios-parent-ipa.yml`)
   and in the Codemagic `safeframe_ios` group, or in the environment of `xtool/build.sh`. Empty =
   the real parent gate stays closed with a configuration error (demo/wipe remain explicit).
   A client id is not a secret, but keep it out of tracked files like the other build settings.
4. Relay: `GOOGLE_CLIENT_IDS=<web id>,<ios id>` in `.env` (comma-separated: the ID token's `aud` is
   the web id on Android and the iOS id on the iPhone), then `docker compose up -d api`.
   `POST /accounts/google` answers 404 `accounts_disabled` until this is set, and 401
   `bad_id_token` for a client id that is not in the list.
5. While the consent screen's publishing status is **Testing**, only the accounts on its list can
   sign in: Google Auth Platform → **Audience** → **Test users** → **Add users** (the parent's Gmail
   address). Others get "access blocked". Publishing the app removes the list; with the `openid`
   scope only, no Google verification is needed.

## Upgrade

```bash
git pull && docker compose up -d --build api   # migrations run automatically at container start
```

Or, from the build PC, with backup and automatic rollback: see "Deploy script" below.

## Deploy script (relay 1.5.0+)

`SafeFrame-Backend/scripts/deploy-relay.sh` runs on the build PC (Git Bash on Windows, Linux or
macOS) and needs `ssh pve` to work (the Proxmox node that runs CT 133; it was `prxmox` until the CT
moved, checked 2026-12-18). If the container is not on the given node, the script stops before copying
anything and names the node it runs on. It deploys the code of the current checkout:

```bash
SafeFrame-Backend/scripts/deploy-relay.sh --dry-run   # what it would ship and do
SafeFrame-Backend/scripts/deploy-relay.sh             # host pve, container 133
SafeFrame-Backend/scripts/deploy-relay.sh --host pve --ct 133 --dir /path/to/SafeFrame-Backend
```

**Only a current checkout deploys.** The script fetches `origin/main` and stops if HEAD does not
contain it (or if the fetch fails), because that would put older code back on the server.
`--allow-behind` deploys anyway, for a deliberate step back. A dry run only warns.

**One deploy at a time.** In the container the script takes an exclusive `flock` on
`/run/lock/safeframe-relay-deploy.lock` before it reads or changes anything, and keeps it until the
health check or the rollback has finished. A second run stops with `another relay deploy is running`
and the holder's version, user, host, branch, commit and start time; wait for it, then run again.
The kernel frees the lock when the processes are gone, so there is nothing to delete by hand. If a
run is killed during `docker compose build`, the lock stays until that build ends. A checkout from
before this change has no lock: merge `origin/main` into it before deploying from it.

1. Tars only what the image needs: `src web drizzle package.json package-lock.json tsconfig*.json
   drizzle.config.ts Dockerfile .dockerignore docker-compose.yml .env.example scripts`
   (`web` is the download page, relay 1.9.0). Never `secrets/`, `.env`, `releases/`, `detections/`
   or `backups/`.
2. `scp` to the node, `pct push 133` into the container. The relay directory is read from the
   running api container's compose labels (`--dir` overrides).
3. In the container, holding the lock: the files it will replace go to `<dir>/.bak_<timestamp>.tgz`, the running
   image is tagged `safeframe-backend:rollback`.
4. Unpacks with `tar --no-same-owner`. It never runs `chown` (the owners in `secrets/` differ on
   purpose: 1000 for the api, 65532 for cloudflared).
5. `docker compose build api && docker compose up -d api`.
6. Waits up to 60 s for `/health` to answer 200 with the new version. If it does not (or the
   build fails), it removes the files the new version added, unpacks the backup and starts
   `safeframe-backend:rollback`; it then exits with 1 and prints where to look
   (`docker compose logs --tail 100 api`).
   **No rollback over somebody else's deploy:** if the running version is neither the one before
   this deploy nor the one being deployed, the script says so, changes nothing more and exits
   with 1. The files may then be a mix: redeploy the newest code.

The run's own files in `/tmp` (node and container) are removed however it ends. If it was killed
hard, the next deploy removes `sf-relay-*` leftovers older than two hours.

Old `.bak_*.tgz` files can be deleted by hand once the new version runs well.

Check migrations without applying them: `docker compose run --rm api node dist/database/run-db-migrations.js --dry-run`.

### Post-deploy verification (relay 1.8.0+)

`SafeFrame-Backend/scripts/verify-deploy.sh <base-url> [--expect-version X]` checks the endpoints a
phone actually uses and exits non-zero with a readable message on the first mismatch:

- `/health` — 200 and the expected version (`--expect-version`, otherwise only reachable).
- `/health/deep` — 200 only when the store, the releases disk and the detections directory all
  pass; a 503 names the failing check. Relay 1.19.2+ requires the operator token here: run the
  script with `SF_OPERATOR_TOKEN` in the environment when checking on the host.
- `/app/android/config` — 200 with the parsed fields, or 404 when no config is published.
- `/app/android/latest` — an unsigned request must still return the stable version.

Run it after `deploy-relay.sh` and before publishing an app release. No `jq` needed.

### Detection log storage (relay 1.8.0+)

The relay gzips day files older than 2 days (`detections-YYYY-MM-DD.ndjson.gz`) and deletes anything
older than `SAFEFRAME_DETECTIONS_RETENTION_DAYS` (default 30, allowed 2–365). Rotation runs once at
startup and then daily on an unref'd timer, never on a request path. The summary endpoint reads both
plain and gzipped files. Watch the disk with `/health/deep` (it reports the free bytes; the
operator token is required since relay 1.19.2).

## Signing keys (app 2.6.0+)

The release keys never live in the repo. On the build Mac they are in `~/.safeframe/keys/`
(on a Windows build PC: `%USERPROFILE%\.safeframe\keys\`):

| File | What |
| --- | --- |
| `safeframe-release.jks` | the first key (alias `safeframe`), signs v1/v2 |
| `safeframe-release-2.jks` | the new key (alias `safeframe2`, RSA 4096), signs v3/v4 |
| `safeframe-lineage.bin` | proof that the first key handed over to the new one |

`SafeFrame-Android/local.properties` (gitignored) holds `SAFEFRAME_KEYSTORE_PATH`,
`SAFEFRAME_KEYSTORE_PASSWORD`, `SAFEFRAME_KEY_ALIAS`, `SAFEFRAME_KEY_PASSWORD`,
`SAFEFRAME_NEXT_KEYSTORE_PATH`, `SAFEFRAME_NEXT_KEYSTORE_PASSWORD`, `SAFEFRAME_NEXT_KEY_ALIAS` and
`SAFEFRAME_LINEAGE_PATH`. CI takes the same names from its environment group.

**New key set from 3.7.4 (2026-12-18, owner's decision).** The earlier key set was not available on
the build Mac, so the owner had a new pair generated; 3.7.4 and later cannot update phones that
installed an earlier SafeFrame (uninstall, install, pair again). The new set lives in
`~/.safeframe/keys/` on the build Mac. Certificate SHA-256: first key `safeframe`
`5E:3C:71:D2:E2:E9:37:E2:F2:AF:CB:C5:61:C1:E4:E2:C1:00:A5:6F:ED:14:55:C9:97:7B:83:D9:B3:C4:C6:95`,
signing key `safeframe2`
`2B:B0:94:58:71:94:0A:C2:6F:FA:1C:3F:EF:F9:1E:5F:F6:4C:49:88:E3:43:4B:29:A4:5A:50:B6:1E:82:92:A4`.
The GitHub repository secrets hold the same set: `SAFEFRAME_KEYSTORE_BASE64`,
`SAFEFRAME_NEXT_KEYSTORE_BASE64`, `SAFEFRAME_LINEAGE_BASE64` (decode to files and pass their paths)
plus the password and alias secrets under the names above. Secrets cannot be read back, so they are
not a backup.

**Back up all three files and both passwords** (password manager plus an offline copy). Without the
new key no update can ever reach phones that installed 2.6.0 or later.

Why: up to 2.5.0 the first key and its password were committed. 2.6.0 rotates to a new key with APK
Signature Scheme v3. Phones on 2.5.0 update to 2.6.0 in place (same data, no re-pairing); once on
2.6.0 they refuse an APK signed only with the first key (the lineage has rollback off), so the
leaked key can no longer take over an updated phone. `assembleRelease` runs `rotateReleaseSigning`
(`SafeFrame-Android/gradle/rotate-signing.gradle`) and fails without the lineage unless
`-PallowOldKeyOnly=true`. Check an APK:

```bash
apksigner verify --verbose --print-certs SafeFrame-v2.6.0.apk   # v3 true, signer = new key
```

## App updates (Android self-update)

From 2.2.0 the Android app updates itself from this relay. Phones on 2.1.0 or older have no
updater: install 2.2.0 on them by hand once; every later version arrives on its own.

When a phone checks: on every opening of SafeFrame (at most every 30 minutes), and from 2.18.1
also in the background every 6 hours on an unmetered network with the battery not low
(`UpdateWorker`), plus "Frissítés keresése" at the bottom of the settings. Before 2.18.1 there was
no background check, and a check that hit the relay while it restarted (a 502) counted as "up to
date" for 30 minutes, kept in memory of the always-running process. So a 2.18.0 or older phone
needs SafeFrame opened (or force-stopped and opened) once to pick up 2.18.1.

Two ways to publish, both ending in the same `releases/` directory on the server:

| | when | how |
| --- | --- | --- |
| Website (relay 1.9.0+) | the normal way, from any machine | `https://safeframe.csg.technology/admin`, see "Publishing from the website" |
| `gradlew publishUpdate` | offline, or a canary | below |

1. Raise `versionCode` / `versionName` in `SafeFrame-Android/app/build.gradle.kts`.
2. On the build PC: `cd SafeFrame-Android && ./gradlew publishUpdate -PupdateNotes="..."`. It builds
   the signed release APK and writes it with `latest.json` (versionCode, SHA-256, size) to
   `dist/update/`.
3. Copy both files into `releases/` next to `docker-compose.yml` on the server. Copy the APK first,
   `latest.json` last (the relay offers a release only once the APK is complete). Old APKs can go.
   No restart is needed.
4. Check: `curl https://<api>/app/android/latest`.

A stable `publishUpdate` replaces `latest.json` and so ends any canary (below).

The APKs are copied to the repository root and `Z:\APKs` **after** signing
(`gradle/rotate-signing.gradle`): before 2.9.0 the copy ran in `assembleRelease`'s `doLast`, which
is *before* `rotateReleaseSigning`, so the root copy was an old-key-only APK that a 2.6.0+ phone
refuses to install. Never hand out an APK from `app/build/outputs/apk/release/` that was not run
through the rotation task.

Every build type has its own file name since 2.9.0, because all three land in the same directories:

| build | file | ABIs | use |
| --- | --- | --- | --- |
| `release` | `SafeFrame-v<version>.apk` | arm64, armv7 | what phones self-update to |
| `universal` | `SafeFrame-v<version>-universal.apk` | arm64, armv7, x86_64 | the download page |
| `debug` | `SafeFrame-v<version>-debug.apk` | arm64, armv7, x86_64 | emulator only, no R8 |

The debug build is signed with the release key too (so it can replace a release install), which is
why it needs its own name: before 2.9.0 `assembleDebug` silently overwrote the release APK in the
repository root.

## Universal APK (app 2.9.0+)

`./gradlew :app:assembleUniversal` builds `SafeFrame-v<version>-universal.apk`: the same app with
`arm64-v8a` + `armeabi-v7a` + `x86_64`, signed with the same key and lineage. It is what the
download page hands out, because someone following a link should not have to know their phone's
CPU — and because the emulator is x86_64.

The self-update keeps getting the arm-only `release` APK (2.8.0's reason: one ONNX Runtime copy per
ABI, ~27 MB each). Both builds share `versionCode`/`versionName`; the relay refuses a universal
upload whose version differs from the published release, so the page and the updater can never
disagree about what a version number means.

## Download page (relay 1.9.0+)

`https://safeframe.csg.technology/` is served by the relay itself (`web/`, in the image). It shows
the current version, the size and the SHA-256, and links to `/app/android/universal/<versionCode>`.
`GET /app/android/download` is the JSON behind it.
Since relay 1.11.1 the page and `/adatvedelem` use their own design and scripts (`web/static/site.css`,
`site.js`, `img/`, fonts Inter and Anton under the OFL); see GEMINI.md §15.

Deploy it like any relay change (`scripts/deploy-relay.sh`), then add a public hostname
`safeframe.csg.technology` → `HTTP` → `api:8080` on the same tunnel. No new container: the site and
the API share one process, so a release and the page offering it cannot drift apart.

The routing lives **Cloudflare-side** (the `cloudflared` container runs with a token, so the tunnel
config is not in `docker-compose.yml`). Edit it with the Cloudflare MCP or the dashboard:
`GET`/`PUT /accounts/{accountId}/cfd_tunnel/{tunnelId}/configurations`, then a proxied CNAME
`safeframe` → `<tunnelId>.cfargotunnel.com` in the zone. Both hostnames share one ingress list; the
final `http_status:404` catch-all must stay last.

### This deployment (2026-11-25)

| | |
| --- | --- |
| Account | `61e2b77f23722f81ead816aa1cc09a79` |
| Zone `csg.technology` | `8862257d3d3b485a6660e88a5c714d93` |
| Tunnel `safeframe` | `d2d7f436-2754-470b-b1d1-d252775d873c` |
| Hosts on it | `safeframe-api.csg.technology`, `safeframe.csg.technology` → `http://api:8080` |
| Relay | Proxmox node `pve` (`192.168.1.32`; was `prxmox`), CT 133, `/opt/safeframe/SafeFrame-Backend` |

### Website film (relay 1.17.1+, 1080p since 1.17.2)

The landing page starts with the promo film, full width, above the hero. The two MP4 files are **not in
git** (`.gitignore`); only the still `web/static/film/poster.webp` is. The master file
(`fafeframe.mp4`, 1920 × 1080, 45 s, H.264 + AAC, 54 MB) stays outside the repository, on the build
PC. Encode it into the web folder (metadata stripped, `faststart` so playback starts before the
whole file is in):

```bash
cd SafeFrame-Backend/web/static/film
ffmpeg -i fafeframe.mp4 -map_metadata -1 -vf "scale=1280:720:flags=lanczos" -c:v libx264 -preset slow -crf 25 \
  -maxrate 1800k -bufsize 3600k -profile:v high -pix_fmt yuv420p -c:a aac -b:a 96k -ac 2 -movflags +faststart safeframe-film-720.mp4
ffmpeg -i fafeframe.mp4 -map_metadata -1 -vf "scale=960:540:flags=lanczos" -c:v libx264 -preset slow -crf 27 \
  -maxrate 1000k -bufsize 2000k -profile:v high -pix_fmt yuv420p -c:a aac -b:a 64k -ac 2 -movflags +faststart safeframe-film-540.mp4
# the still (only when the film changes): 17 s in, the arch and the wordmark
ffmpeg -ss 17 -i fafeframe.mp4 -frames:v 1 -c:v libwebp -quality 74 -map_metadata -1 poster.webp
```

About 16 MB (1080p, SSIM 0.99 against the master), 5.5 MB and 2.9 MB. `scripts/deploy-relay.sh` tars `web/` from the working copy, so the files
ship with it (and land in each `.bak_*.tgz`). A plain `git pull && docker compose up -d --build api`
on the host does not have them: copy them to `<dir>/web/static/film/` first. Without them nothing
breaks: `site.js` shows the section only after `HEAD /static/film/safeframe-film-540.mp4` answers
2xx.

The film starts muted, once (its captions are burned in): no loop, it stops on its last frame,
and "Hang be" plays it from the start with sound. With reduced motion, Save-Data, a 2g/3g link
or a low battery it stays the still with a play button and downloads nothing before the click.
Narrow screens (≤ 820 px), Save-Data and 2g/3g get the 540p file; a film at least 1400 device
pixels wide on a fast link (4g, ≥ 5 Mbit/s where the browser says) gets 1080p (relay 1.17.2),
everything else 720p. The page says the people in it are AI-generated and that requests
and signals reach the parent only when the phone is online; keep both if the film is replaced.

## Publishing from the website (relay 1.9.0+)

Set `SAFEFRAME_ADMIN_TOKEN` (32+ characters, `openssl rand -base64 36`) in the relay's `.env`, then
`docker compose up -d api`. Without it `/admin` answers 404 and nothing else changes.

One-time, on the server: the `releases/` volume is writable since 1.9.0, and the container runs as
uid 1000 —

```bash
chown -R 1000:1000 releases     # otherwise an upload fails with EACCES
```

Then, on `https://safeframe.csg.technology/admin`:

1. Paste the token (kept in the browser's local storage; "Kilépés" forgets it).
2. Upload the **release** APK (`SafeFrame-v<version>.apk` from the rotation task), with a note that
   the download page shows. This is what phones self-update to.
3. Upload the **universal** APK (`SafeFrame-v<version>-universal.apk`) from the same version. The
   download page starts offering it at once.

The relay reads `package`, `versionCode` and `versionName` out of the uploaded APK itself
(`src/releases/apk-reader.ts`), so a typed-in version cannot be wrong, and it refuses: a different package, a
downgrade, a second build under a version number already in use, and a universal upload that does
not match the published release. It does **not** verify the signature — the phone does that
(`AppUpdater.signedLikeMe`) before PackageInstaller ever sees the file; the relay's job is to serve
bytes the right phones will accept.

`latest.json` is replaced atomically (temp file, fsync, rename), so a phone polling mid-publish
gets either the old or the new answer, never half of one. APKs the manifest no longer mentions are
deleted after a successful publish.

Same thing from a script:

```bash
curl -fsS -X POST https://safeframe.csg.technology/admin/releases/release \
  -H "authorization: Bearer $SAFEFRAME_ADMIN_TOKEN" \
  -F "apk=@SafeFrame-Android/app/build/outputs/apk/release/SafeFrame-v2.9.0.apk" \
  -F "notes=2.9.0: univerzális APK, webes feltöltés"
curl -fsS -X POST https://safeframe.csg.technology/admin/releases/universal \
  -H "authorization: Bearer $SAFEFRAME_ADMIN_TOKEN" \
  -F "apk=@SafeFrame-Android/app/build/outputs/apk/universal/SafeFrame-v2.9.0-universal.apk"
```

A canary or a percentage rollout still needs `gradlew publishUpdate` (or editing `latest.json`):
the website publishes to everyone. A stable upload from the website clears any canary, like a
stable `publishUpdate` does.

## Single model (app 2.11.0+)

From 2.11.0 every phone runs one model, `app/ai/model/safeframe_vision_320.onnx` (FP32; named
`nudenet_320n.onnx` up to 2.14.0, same bytes). The INT8 file and the
per-phone model race are gone (GEMINI.md §3A, docs/changelogs/android/v2.11.0.md). The build stops with
`Detector model missing` if the file is not in `app/ai/model/`.

Check after a build that the APK holds exactly one model:

```powershell
tar -tf SafeFrame-v2.11.0.apk | Select-String '\.onnx$'
```

Where INT8 ran before, FP32 can be slower or warmer, mostly on weak and armv7 phones. So 2.11.0
goes out as a **canary first** (below), never straight to everyone. On each canary phone, with the
protection running for 15–30 minutes of normal use (TikTok, Instagram):

1. `[METRIC] [PerfMetrics]` latency and p90 (logcat or the detection log summary), compared with
   the same phone on 2.10.1.
2. Battery temperature (Metrics screen or the log): should stay in the ~32–35 °C band.
3. Tiles: Védelem → Teljesítmény "Csempék". `1 / 1` for long means the remote config allows only
   one tile (since 2.12.0 there is no thermal guard to drop to one): detection quality is lower
   there.
4. Integrity screen: file `safeframe_vision_320.onnx`, SHA-256 "Egyezik".

Only if those look acceptable: `./gradlew publishUpdate` (stable) or the website upload. If a phone
type is clearly too hot or slow, roll back (below) and report the phone model.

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

### Percentage rollout (relay 1.8.0+)

Instead of naming test devices, a canary block can carry a percentage:

```json
"canary": { "versionCode": 57, "versionName": "2.8.0", "file": "…", "sha256": "…", "size": 0,
            "rollout": { "percent": 10, "minVersionCode": 0 } }
```

The relay hashes the requesting device id (`sha256`, first 4 bytes, mod 100) and answers the canary
version when the hash falls under `percent`; everyone else gets stable. A `devices` list still wins
over the percentage, and an unsigned request always gets stable. `minVersionCode` is compared with
the canary's own `versionCode`, because the relay never sees the phone's version. Raising `percent`
in steps (10 → 50 → 100) rolls a version out without touching the APKs again.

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
- Relay: the deploy script rolls back by itself when `/health` fails (not over another deploy, see
  "Deploy script"). By hand:
  `SAFEFRAME_IMAGE=safeframe-backend:rollback docker compose up -d --no-build api`, or unpack the
  newest `.bak_*.tgz` and `docker compose up -d --build api`.

## Remote config (detector tuning without an APK, app 2.5.0+)

`releases/config.json` next to `latest.json`, served as `GET /app/android/config`. The app fetches
it at most once an hour while the screen protection runs and keeps the last one (also across
restarts). All fields are optional; a missing field keeps the built-in default:

```json
{ "smallBoxBoost": 0.20, "smallBoxArea": 0.01, "tinyBoxArea": 0.003, "tinyBoxMinScore": 0.80,
  "minSkin": 0.70, "minSkinTorso": 0.70, "tiles": 2,
  "confirmMargin": 0.15, "maxArea": 0.35,
  "apps": { "com.zhiliaoapp.musically": { "16": 0.25 } } }
```

| Field | Meaning | Default | Limit (app clamps) |
| --- | --- | --- | --- |
| `smallBoxBoost` | added to the class threshold for boxes under `smallBoxArea` (max 0.90 in total) | 0.20 | 0 … 0.30 |
| `smallBoxArea` | share of the screen under which a box is "small" | 0.01 | 0 … 0.02 |
| `tinyBoxArea` | share under which a box is "tiny" | 0.003 | 0 … 0.006 (≤ smallBoxArea) |
| `tinyBoxMinScore` | least score for a tiny box | 0.80 | 0 … 0.90 |
| `minSkin` | least skin share in the box (3.2.0: 0.70; the relay accepts 0 … 0.40, so a sent value only lowers it = more masks) | 0.70 | 0 … 0.70 |
| `minSkinTorso` | the same for male chest and belly | 0.70 | 0 … 0.70 |
| `tiles` | most tiles per frame (2.12.0: the only thing that can lower it) | 2 | 1 or 2 |
| `confirmMargin` | 2.6.0: how far under the effective threshold a detection still needs a confirming previous frame | 0.15 | 0 … 0.30 (0 = off) |
| `maxArea` | 2.8.0: largest share of the screen a box may cover (bare genitalia/anus ≥ 0.80 exempt) | 0.35 | 0.10 … 0.60 |
| `holdMaxMs` | 2.18.3 (relay 1.14.1+): how long a masked box stays under its own plate on a still screen; 0 = off (2.18.2 behaviour, the kill switch) | 30000 | integer 0 … 120000 |
| `ringTolerance` | 2.18.3 (relay 1.14.1+): luma difference around a held plate that ends the hold | 8 | integer 2 … 32 |
| `skinRule` | 3.1.0 (relay 1.16.0+): 2 = fair skin share (only clearly non-skin colour drops a box, every skin tone); 1 = the 3.0.0 share (kill switch) | 2 | 1 or 2 |
| `confirmWindow` | 3.1.0 (relay 1.16.0+): earlier analysed frames that may confirm a weak detection; 2 = "2 of the last 3", 1 = previous frame only (3.0.0, kill switch) | 2 | 1 or 2 |
| `scheduler` | 3.5.0 (relay 1.18.0+): 0 = the 3.4.0 whole-screen tile path; 1 = grid scheduler (one region of the 2 x 4 grid per slot, hot-zone tracking), for canary phones. Anything else on the phone = 0 | 0 | 0 or 1 |
| `apps` | 2.6.0: per package, extra threshold per NudeNet class number; only raises, capped at 0.90, never for 4/14/6 | – | +0 … +0.30 per class |

The relay refuses a file with an out-of-limit value or an unknown field (`no_config`, the phones
keep their last config); the app clamps again, so a compromised relay cannot switch the
protection off. The per-class thresholds are never remote. Deleting `config.json` sends the
phones back to the defaults within an hour. Check: `curl https://<api>/app/android/config`.

Try values on old logs first: `python tools/eval/detection_log_replay.py --small-box-boost 0.15 dist/detections/*.ndjson`.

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

1. On current Android phones diagnostic telemetry is always on; there is no switch to enable.
   "Debug: biztonság a takarásokon" can additionally show the same scores on the masks. The child
   sees the always-on state in "Mit lát?".
2. Use the phone normally (TikTok etc.). Every detection scored 0.25 or more is logged, masked or
   not, and uploaded every 30 seconds (the settings row shows the count and time sent). Diagnostic
   numbers and package names only, never screenshots or text (docs/PRIVACY.md "Detection telemetry").
3. On the server (the summary never answers through Cloudflare, and since relay 1.19.2 it needs
   the operator token):
   ```bash
   curl -s -H "Authorization: Bearer $SF_OPERATOR_TOKEN" 'http://127.0.0.1:8080/debug/detections/summary?days=1&format=text'
   curl -s -H "Authorization: Bearer $SF_OPERATOR_TOKEN" 'http://127.0.0.1:8080/debug/detections/summary?days=7&app=com.zhiliaoapp.musically&format=text'
   ```
   The table shows, per NudeNet class, the median and max score, how many the phone masked, and how
   many detections each threshold (0.30 … 0.95) would have masked. Relay 1.5.0 counts the same box
   (same phone and class, area within ±2%, inside 10 s) once, and adds: per class how many the
   skin filter / size rule skipped, and per phone type the latency p50/p90, the highest battery
   temperature and the minutes at one tile (2.5.0+ phones). Raw lines: `detections/detections-YYYY-MM-DD.ndjson` (kept 30 days).
   Relay 1.8.0 adds `format=json` for the app and for scripts: per class
   `{count, masked, medianScore, medianArea, medianSkin}`, `byWhy` (below/size/skin/wait/shape/
   huge/aspect/flat/edge/chrome), `byDay` and `heatRatio` (the share of minutes that ran on one
   tile). `format=text` and `format=csv` are unchanged; the bare request keeps the full 1.7.0 dump.
4. Replay old logs with the 2.5.0 size rule on the build PC (copy the files to `dist/detections/`;
   they contain device ids, never commit them):
   ```bash
   python tools/eval/detection_log_replay.py dist/detections/*.ndjson
   ```
   False masks on generated harmless screens, 2.4.0 vs 2.5.0 rules: `python tools/eval/false_positive_eval.py`
   (`pip install onnxruntime pillow numpy`; images stay in memory; from 2.11.0 always the app's one
   FP32 model).
5. Pick the threshold per class, set it in `PreciseSpatialDetector.getPerClassThreshold`, release with `publishUpdate`. Telemetry remains on; use the retention and summary controls on the relay for operations.

### Accuracy diff: old vs new rules or model (3.4.0)

Before any detection change ships (a remote config, a rule, the runtime, preprocessing, a new
model file), run one command that shows what it adds and what it drops, per NudeNet class:

```bash
python tools/eval/accuracy_diff.py --old default --new my-config.json --log dist/detections/*.ndjson
python tools/eval/accuracy_diff.py --old 3.1.0 --new default            # app versions
python tools/eval/accuracy_diff.py --old default --new default --model-b candidate.onnx
python tools/eval/test_accuracy_diff.py                                  # the tool's own checks
```

- `--old` / `--new`: a preset (`default` = `3.3.0`, `3.2.0`, `3.1.0`) or a JSON file with the
  remote-config fields above, clamped exactly as the app clamps them (an unknown field is refused,
  as the relay does). Three built-in rules that are never remote can be set for comparing app
  versions: `minMaskScore` (0.60), `coveredClasses` (false) and `tileGeometry` (`letterbox`, or
  `squash` for the 2.13.0–3.2.0 tile bug).
- `--model-b`: a candidate model for the NEW side; the OLD side keeps the shipped
  `safeframe_vision_320.onnx`. Same config on both sides = a pure model comparison: masks
  kept/dropped/added, per-class score drift and time per tile. Latency proper: `onnx_benchmark.py --model`.
- Three parts, all numbers: (1) the detection log, every line decided again with both configs
  (masked / dropped / added per class; lines the phone skipped for wait, shape, aspect, flat, edge
  or chrome are not replayable and keep the phone's verdict; a `skinRule` change is not replayable
  from a log); (2) the 150 harmless generated screens of `false_positive_eval.py`, where every mask is a
  false mask; (3) the skin swatches of `skin_fairness.py` per Monk Skin Tone.
- No log on this PC? The tool says so and runs parts 2 and 3. The newest real log here is
  `dist/detections/` (2026-11-23/24, app 2.3.0–2.5.0); current phones send telemetry automatically,
  so collect a day of files with steps 1–3. Phone ids are never printed; never commit the logs.
- Needs `numpy onnxruntime pillow`. Read "dropped" on a log as "masks the new side gives up" (no
  ground truth there) and on the harmless screens as "false masks removed".

### Telemetry page (relay 1.12.0+)

The same numbers in a browser, on its own hostname, behind a password. It is the easier way to
follow a measurement while tuning; the `curl` summary above stays for scripts and for the host.

**Live:** <https://telemetria.csg.technology/> (or `/telemetria`). Log in with the password set in
`SAFEFRAME_TELEMETRY_PASSWORD`; the browser keeps only a signed, HttpOnly cookie (4 h since the
2026-12-21 hardening).

1. **Server.** Set `SAFEFRAME_TELEMETRY_PASSWORD` (at least 12 chars since the 2026-12-21 security
   audit; shorter is refused at startup) in
   `SafeFrame-Backend/.env` on the server, then restart the api service. Without it the page and its
   data answer 404 — there is no token fallback. The session cookie's signing key is derived from
   the password with PBKDF2-HMAC-SHA256 (100 000 iterations) over a random salt, so a stolen cookie
   does not allow fast offline password guessing. The salt resolves from `SAFEFRAME_TELEMETRY_SESSION_SALT`
   (or `..._SALT_FILE`, Docker-secrets style), else a generated random salt persisted at
   `SAFEFRAME_TELEMETRY_SALT_FILE` (default `~/.safeframe/telemetry-session-salt`, mode 0600) so
   sessions survive a restart. Rotating the password (edit the env var, restart) changes the derived
   key and invalidates every outstanding session — there is no change-password endpoint.
   **Deploying the hardening logs every operator out once** (the key label versioned to v2); that is
   expected on an operator tool.
2. **Hostname.** `SAFEFRAME_TELEMETRY_HOSTS` (default `telemetria.csg.technology`) lists the
   hostnames that serve the page through Cloudflare; any other public host serves 404 there. The
   page answers on the host itself without that setting, for `curl`/an SSH tunnel.
3. **DNS + tunnel.** The hostname needs a proxied CNAME to the relay's tunnel
   (`d2d7f436-2754-470b-b1d1-d252775d873c.cfargotunnel.com`) and a tunnel ingress rule pointing it at
   `http://api:8080`. Both live in the Cloudflare dashboard (Zero Trust → Networks → Tunnels → the
   relay's tunnel → Public Hostnames).
4. **Log in.** Open `https://telemetria.csg.technology/`, type the password. Ten wrong passwords from
   one address lock it for 15 min. The lock-out counters are per-process memory: fine on the intended
   single-replica deployment, but do not run several replicas (each would count on its own). Startup
   logs `WARNING: FailedLoginLimiter is per-process, do not run multiple replicas` as a reminder; a
   Redis-backed shared limiter exists (`RedisFailedLoginLimiter` / `openSharedFailedLoginLimiter()` in
   `src/telemetry/telemetry-dashboard-api.ts`, env `SF_REDIS_URL`) and only needs the one-line wiring
   in `api/http-routes.ts` (owned by that file's session). The cookie itself is `HttpOnly;
   SameSite=Strict; Path=/telemetria`, plus `Secure` whenever the visitor's scheme is HTTPS — the
   flags are set on the login route in `api/http-routes.ts`, and the page refuses plain HTTP through
   Cloudflare anyway.
5. **What it shows.** Time range (1–30 days) and app filter; frames and detections per day; per class
   the count, masked, median/max score, the score histogram and what each threshold would mask; why
   detections were not masked (all nine reasons); latency p50/p90 and battery temperature per phone
   type; and when the last upload arrived. Aggregates only — no device id, no raw line, no download.
6. **Check.**
   ```bash
   curl -s -o /dev/null -w '%{http_code}\n' https://telemetria.csg.technology/          # 200
   curl -s -o /dev/null -w '%{http_code}\n' https://telemetria.csg.technology/telemetria/api/summary  # 401
   curl -s -o /dev/null -w '%{http_code}\n' http://telemetria.csg.technology/telemetria # 403 (HTTPS only)
   ```
   On the host itself the admin token works for scripts:
   `curl -s -H "Authorization: Bearer $TOKEN" http://127.0.0.1:8080/telemetria/api/summary?days=1`.

#### Why the name is second-level

The page was first asked for on `api.safeframe.csg.technology`, which **can never work**: its label
contains underscores, and a hostname may only contain letters, digits and hyphens (RFC 1123). No
certificate may name such a host, and Cloudflare's edge refuses the TLS handshake. Measured
2026-12-03: a hyphenated probe resolved and completed TLS 1.3 on the zone certificate, an underscored
one resolved in DNS but failed TLS. Both probes were deleted.

`telemetria.csg.technology` is **second-level**, so the free Universal SSL certificate
(`csg.technology` + `*.csg.technology`, Let's Encrypt) covers it with no paid product. (A third-level
name would also be free — `*.csg.technology` matches one label — but a second-level name is shorter
and cannot be confused with anything else.)

The relay's code does not depend on the name: it is one env value.

## Rotate APNs key## Rotate APNs key

1. Create a new key in Apple Developer → Keys (APNs). Note the new Key ID.
2. Replace `secrets/apns_key.p8`, set `APNS_KEY_ID` in `.env`.
3. `docker compose up -d api`. Revoke the old key after one day.

## Rotate FCM service account

1. Firebase console → Project settings → Service accounts → Generate new private key.
2. Replace `secrets/fcm_service_account.json`, `docker compose up -d api`.
3. Delete the old key in Google Cloud IAM.

## Witness reports (dispatcher demo): retention and disk limits

The witness upload is public while the dispatcher is on (docs/DISPATCHER_ACCESS.md: accounts,
hostname, going live), so its storage is bounded:

- `SF_WITNESS_RETENTION_HOURS` (default 72, which `web/witness.html` promises: change both
  together): older reports are deleted with their photo, position, text and chat, at startup and
  every 10 minutes, also when the demo is switched off. The seeded demo reports are kept. Database
  dumps (below) still hold the text and position of deleted reports until they expire.
- `SF_WITNESS_PHOTOS_MAX_BYTES` (default 1 GiB): total size of the photo directory.
- `SF_MIN_FREE_BYTES` (default 64 MiB, shared with release publishing): free space that must remain.

Over either limit the upload answers `507 insufficient_storage`; nothing is written.

## Backups and restore

The `backup` service writes `backups/safeframe-YYYY-MM-DD.dump` nightly and keeps 14 days.
A dump is written to `.dump.tmp`, checked with `pg_restore -l` and only then renamed; older dumps are
deleted only after a good new one. A failure is logged (`docker compose logs backup`) and retried
after 10 minutes.

```bash
docker compose stop api
docker compose exec -T db pg_restore -U safeframe -d safeframe --clean --if-exists < backups/safeframe-2026-11-01.dump
docker compose start api
```

## Monitoring

- `/health` – liveness (Docker `HEALTHCHECK`), with `version` and `uptimeSeconds` (1.7.0).
- `/ready` (1.7.0) – 200 when the database answers, 503 otherwise; point Uptime Kuma here.
- `/metrics` – Prometheus: `safeframe_http_requests_total{route,status}`,
  `safeframe_push_total{platform,result}`, `safeframe_messages_total`, Node defaults; from 1.7.0
  also `safeframe_http_request_duration_seconds{route}`, `safeframe_pairing_total{step,result}`
  and `safeframe_purged_total{kind}`. Since 1.19.2 it requires the operator token
  (`SF_OPERATOR_TOKEN`): give the scraper `authorization: credentials: <token>` (Bearer), and keep
  the endpoint off Cloudflare (a request through it gets 404).
- Logs are JSON (pino) with method, route, status and the request id only – no bodies, headers
  or tokens. Every response carries `x-request-id` (1.7.0); a phone's failing call can be found by it.
- Rate limit: `RATE_LIMIT_PER_MINUTE` (default 240 per device/IP since relay 1.19.1, 120 before); pairing has its own 20/min, and
  from 1.8.0 the detection upload has its own too (`SAFEFRAME_DETECTIONS_RATE_PER_MINUTE`,
  default 12 per device), so one misbehaving phone cannot spend the global budget.
- `/health/deep` (1.8.0) – 200 only when the store, the releases disk and the detections directory
  all pass, otherwise 503 naming the failing check. Host-only (a request through Cloudflare gets
  404) and since 1.19.2 it requires the operator token (`SF_OPERATOR_TOKEN`, Bearer) — the missing
  cf-connecting-ip header alone was never authentication. Use it in a monitor that should page
  you; keep Uptime Kuma on `/ready`.

### Relay 1.8.0 / app 2.8.0 order

Deploy the relay first (`deploy-relay.sh`, then `scripts/verify-deploy.sh https://<domain>
--expect-version 1.8.0`), then publish the app. The 2.8.0 detection log sends five new `why` codes
(`huge`, `aspect`, `flat`, `edge`, `chrome`). **Relays before 1.11.2 did not accept them**: the
upload schema is strict, so a batch holding one was answered 400 and the phone kept resending it
(docs/changelogs/backend/v1.11.2.md). A new reason in the app must be added to `SKIP_REASONS` in
`SafeFrame-Backend/src/notifications/daily-digest-builder.ts` and the relay deployed before the app is published. 2.8.0 also asks `/health/deep` nowhere — it is
for operators only — and the app tolerates a missing `rollout` block, so a 1.7.0 relay keeps serving
2.8.0 phones correctly; only the new summary and the percentage rollout need 1.8.0.

### Relay 1.11.0 / app 2.15.0 order (family PIN at pairing)

1. Deploy the relay (`deploy-relay.sh`, then `scripts/verify-deploy.sh https://<domain>
   --expect-version 1.11.0`). Migration `0002_family_pin.sql` runs at container start (new pairing
   columns, `pin_locks` table); it only adds, so a rollback to 1.10.0 keeps working (the new columns
   are ignored).
2. Publish app 2.15.0 (canary first) and the iOS parent 1.2.0.
3. Leave `SAFEFRAME_REQUIRE_PIN_PAIRING` unset while 2.14.x phones may still pair with each other.
   Once the update counters show they are gone, set `SAFEFRAME_REQUIRE_PIN_PAIRING=true` and
   restart: pairing sessions without the PIN check are then refused (`426 app_update_required`).

A 2.15.0 phone never pairs through an older relay (it says the server must be updated), so step 1
must come first. Wrong-PIN lockouts are per child device in `pin_locks`; to lift one by hand:
`DELETE FROM pin_locks WHERE device_id = '…';`. Metric: `safeframe_pairing_total{step="claim",result="wrong_pin"}`.

## Erasure requests

A device erases itself with `DELETE /devices/:id` ("Minden adat törlése" in the app). For a manual
request, look up the device id shown in the app's Settings → Adatvédelem and run
`DELETE FROM devices WHERE id = '…';` (cascades memberships and pairings; empty families and
their mailbox go with them on the next purge).

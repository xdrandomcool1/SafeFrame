# SafeFrame 2.9.0 / relay 1.9.0 — universal APK, download page, publishing from the web

Deploy order: **relay 1.9.0 first, then the app 2.9.0.** The app does not need the new relay to
run, but the download page and the upload endpoint only exist after the relay is updated, and a
2.9.0 universal upload would be refused by a 1.8.0 relay (it does not know the `universal` block).

## Why this release exists

Three separate annoyances, one cause: the app was reachable only by someone who already had it.

1. **No APK installed everywhere.** The release APK is arm-only (2.8.0 dropped x86_64 to shrink the
   self-update), so it does not install on an emulator, and someone with an unusual device had to
   know which file to pick. → the `universal` build type.
2. **No place to send a link.** Publishing meant two files copied by hand onto the server, in a
   specific order, from the build PC. → `https://safeframe.csg.technology`.
3. **A silent signing bug.** The copy of the release APK in the repository root was taken in
   `assembleRelease`'s `doLast`, which runs *before* `rotateReleaseSigning`. So the file handed out
   to parents was signed with the old key only — and a phone that already rotated to 2.6.0+ refuses
   exactly that. The copy now happens inside the rotation script, after signing and verification.

## App 2.9.0 (versionCode 58)

- **`universal` build type**: `initWith(release)` plus `x86_64`. `SafeFrame-v2.9.0-universal.apk`,
  ~86 MB, same R8 rules, same key, same lineage. It installs over the arm-only release and vice
  versa (same versionCode, so an in-place upgrade needs a higher versionCode).
- **`gradle/rotate-signing.gradle`** is now generic: `ext.rotatedUniversalApkName` registers
  `rotateUniversalSigning`, and `ext.apkCopyDirs` copies every rotated APK to the repository root and
  `Z:\APKs` after signing. A missing drive is a warning, not a failed build.
- **The debug APK has its own name**, `SafeFrame-v<version>-debug.apk`. It is signed with the
  release key (so it can replace a release install), which is why it used to overwrite the release
  APK in the repository root on every `assembleDebug`. Debug still copies from `assembleDebug`
  itself: there is nothing to wait for, it is never rotated.
- No detector, threshold or UI change. Battery, thermal and sensitivity behaviour is exactly 2.8.0.

## Relay 1.9.0

- **`GET /app/android/download`** — what the page shows: version, notes, file, SHA-256, size,
  `downloadPath`, ABIs. Never the canary.
- **`GET /app/android/universal/:versionCode`** — the all-ABI APK.
- **`POST /admin/releases/release`** and **`/universal`** — multipart upload, `Authorization: Bearer
  $SAFEFRAME_ADMIN_TOKEN`. Reads `package`/`versionCode`/`versionName` out of the APK itself
  (`src/apk.ts`: zip central directory + binary AndroidManifest.xml), so the version cannot be
  mistyped. Refuses a wrong package, a downgrade, a second build under a used version, and a
  universal build whose version differs from the published release.
- **`GET /admin/releases`** — the operator's view (what is live, is there a universal build, canary,
  rollout).
- **`GET /`** and **`GET /admin`** — the site (`web/`, served by the relay; `/admin` is 404 without
  the token).
- **`latest.json` gains an optional `universal` block**; the schema stays `.strict()`, so an old
  relay would reject a manifest containing it — hence "relay first".
- **Atomic publish**: APK first, manifest last, both temp-file + fsync + rename; APKs the manifest
  no longer mentions are pruned afterwards.
- **`releases/` is writable** (`:ro` removed in `docker-compose.yml`). On the server:
  `chown -R 1000:1000 releases`.
- Dependencies: `@fastify/multipart@9`, `@fastify/static@10`.
- `scripts/deploy-relay.sh` ships `web/`; the Dockerfile copies it into the image.

## Server steps

```bash
cd SafeFrame/SafeFrame-Backend
openssl rand -base64 36                  # the token
printf '\nSAFEFRAME_ADMIN_TOKEN=%s\n' '<token>' >> .env
sudo chown -R 1000:1000 releases
scripts/deploy-relay.sh                  # backs up, deploys, health-checks, rolls back on failure
scripts/verify-deploy.sh https://safeframe-api.csg.technology --expect-version 1.9.0
```

Cloudflare Zero Trust → the tunnel → add a public hostname `safeframe.csg.technology` → `HTTP` →
`api:8080`. The page is then at `https://safeframe.csg.technology/`, the upload form at `/admin`.

## Publishing 2.9.0

```bash
cd SafeFrame-Android
./gradlew :app:assembleRelease :app:assembleUniversal
# then on https://safeframe.csg.technology/admin:
#   1. release APK:   SafeFrame-v2.9.0.apk
#   2. universal APK: SafeFrame-v2.9.0-universal.apk
```

Both files also land in the repository root and `Z:\APKs`, after signing.

## Checks that were run

- `npx tsc --noEmit` and `npx eslint src`: clean.
- `npx vitest run`: 113 passed, 1 skipped (the PostgreSQL integration test, no database here).
- `test/publish.test.ts` (11 tests) builds real zips with a real AXML manifest; `readApk` was
  additionally run against the produced 2.9.0 APKs and reported `versionCode 58`, `2.9.0`, and the
  expected ABI list for each.
- End-to-end with the real files: both uploads answered 201, `/app/android/download` pointed at the
  universal build, the downloaded bytes matched the upload byte for byte, `/` served the page.
- `apksigner verify --min-sdk-version 28` on both APKs: v3 true, one signer, same certificate as
  the 2.8.0 release.
- The universal APK installed on the `SafeFrameTest` emulator (`primaryCpuAbi=x86_64`), which the
  arm-only release APK cannot do.

## Not done on purpose

- **No signature verification on the relay.** A v2/v3 signature block is its own implementation, and
  the check that matters already runs on the phone (`AppUpdater.signedLikeMe` refuses an APK not
  signed with the installed app's key). Documented in `src/publish.ts`.
- **No canary or percentage rollout from the website.** Those still need `gradlew publishUpdate` or
  a hand-edited `latest.json`; the site publishes to everyone.
- **No dark/light switch, no animation** on the site: the app's design system is dark-only and
  static (docs/DESIGN_SYSTEM.md).

# SafeFrame 2.18.2 (versionCode 73)

Android only, built on 2.18.1 (background self-update). No code change: the release build now has
the Google **Web** OAuth client id (`GOOGLE_WEB_CLIENT_ID`, from the build PC's `local.properties`
or environment, never a tracked file), so "Belépés Google-lel" (family restore, 2.17.0/2.18.0)
shows in the parent's settings.

## Relay

No new relay version (1.14.0). Its `.env` gets `GOOGLE_CLIENT_IDS=<web id>,<ios id>` and the `api`
container is recreated; `POST /accounts/google` then accepts ID tokens for either id.

## What must be true for sign-in to work (docs/RUNBOOK.md "Enable Google sign-in")

- An **Android** OAuth client in the same Google Cloud project for `com.childsafety.engine` with
  the SHA-1 of the current release signer.
- While the consent screen is in **Testing**, the parent's Google account is on the **Test users**
  list.

## iPhone

The iOS parent app (1.5.0) shows its Google button only in a build made with
`GOOGLE_IOS_CLIENT_ID` (GitHub secret for `.github/workflows/ios-parent-ipa.yml`). The 1.5.0 IPA
of the 2.18.0 release was built without it.

## Tests

See the PR for what was run.

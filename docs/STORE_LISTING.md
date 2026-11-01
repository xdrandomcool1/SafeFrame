# SafeFrame – Store listing notes

## Short description

- **HU:** Szülői felügyelet, ami nem kémkedik. Időkeret, megállapodás, kérések és jelzések – a tartalom soha nem hagyja el a gyerek telefonját.
- **EN:** Parental control that doesn't spy. Screen-time limits, a family agreement, time requests and safety signals – content never leaves the child's phone.

## Google Play: sensitive permissions (declaration texts)

| Permission | Why SafeFrame needs it | Shown to the user |
| --- | --- | --- |
| `PACKAGE_USAGE_STATS` | To measure how long apps are open today and enforce the daily limit and downtime the family agreed on. Only per-app durations are read; no content. | Onboarding "Használati adatok" step and Settings. |
| `SYSTEM_ALERT_WINDOW` | To show the "Mára ennyi volt" screen over an app when the limit or downtime is reached, and the optional screen-protection masks. | Onboarding "Megjelenítés más appok felett" step. |
| `FOREGROUND_SERVICE_SPECIAL_USE` | `UsageGuardService` keeps the limits active while the child uses other apps (subtype: parental control limit enforcement). A silent notification says the limits are on. | Ongoing notification "A korlátok be vannak kapcsolva". |
| `FOREGROUND_SERVICE_MEDIA_PROJECTION` + MediaProjection | Optional screen protection: frames are analysed in memory on the device by a local model and discarded; adult images are covered. Never recorded, stored or sent. Off by default; the system asks every time. | Settings → Képernyővédelem (explanation before the system prompt). |
| Input method (SafeFrame keyboard) | Optional on-device nudges before sending hurtful, risky or overly personal messages. Text is classified in memory and never stored or sent; only a category + time signal is kept. | Onboarding "SafeFrame billentyűzet" step. |
| `CAMERA` | Parent phone only: scan the child's pairing QR code (ML Kit, on device). | Pairing screen. |
| `INTERNET` | Only for the end-to-end encrypted family sync (requests, answers, limit changes, signals, the child's latest position). | Privacy screen. |
| `ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION` | Child phone only: the parent's "Hol van?" shows the child's latest position and speed, end-to-end encrypted. No history is kept anywhere. | Onboarding "Helymeghatározás" step, Settings → Helyzet megosztása, "Mit lát?". |
| `ACCESS_BACKGROUND_LOCATION` | So "Hol van?" stays current when SafeFrame is closed (the core purpose of the feature for a parent). Requested as a separate step after foreground access, with the explanation first. Play requires the background-location declaration form and a video of the prominent disclosure. | Same steps; the system dialog "Mindig engedélyezés". |
| Wear OS app | Mirrors the phone over the Data Layer; no network permission. Uploaded as a Wear OS release of the same app (own versionCode 1000+). | Watch app, tile, complication. |
| Quick Settings tiles, home-screen widget | Parent phone: "Szünet most", "Alvásidő", "+15 perc" send an encrypted quick action; on a child phone they are unavailable. | System tile picker / widget picker. |

Target SDK: the current Play requirement at release (bump `targetSdk` in
`SafeFrame-Android/app/build.gradle.kts` before submitting).

## Google Play: Data safety form

- **Does your app collect or share any of the required user data types?** Declare **Location →
  Precise location**: collected, not shared, optional, purpose "App functionality", encrypted in
  transit. It is end-to-end encrypted so the developer cannot read it, but it does leave the child's
  phone, so declaring it is the conservative answer. Nothing else.
  - Data processed only on the device (messages typed, screen frames, app usage durations) is not
    "collected" under Play's definition because it never leaves the device.
  - Family sync messages are end-to-end encrypted between the family's own devices; the developer
    (relay operator) cannot read them.
- **Is all of the user data collected by your app encrypted in transit?** Yes (TLS + end-to-end).
- **Do you provide a way for users to request that their data is deleted?** Yes: in-app
  "Beállítások → Minden adat törlése" (deletes on the device and the relay).
- Independent security review: not yet.

## App Store: privacy nutrition label

- **Data Not Collected**, plus, once Google sign-in is enabled for the parent app: **User ID**
  (a hash of the Google account id), linked to the user, used for App Functionality only.
- Reasoning: the child's location and all family messages are end-to-end encrypted; the
  developer cannot access them, which Apple treats as not collected. The relay stores ciphertext and technical identifiers (random device id, push token)
  needed only to deliver messages between the family's own devices; nothing is linked to an
  identity, used for tracking, analytics or advertising.

## App Store review notes

- Family Controls (Screen Time API) is used for limits and shields. Until the distribution
  entitlement is approved the app runs without it and shows "jóváhagyás folyamatban".
- The keyboard requests Full Access only to write a category-only signal to the app's App Group
  container; the keyboard extension has no network code (enforced in CI).
- Screen protection does not exist on iOS; the app explains this and points to Apple's
  Communication Safety.
- Demo: create a child phone in onboarding, set PIN 4071 in the review build notes, pair a second
  device with the QR code in Settings → Párosítás.

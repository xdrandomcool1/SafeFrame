# SafeFrame – Adatvédelem / Privacy

> **A tartalom soha nem hagyja el a gyerek telefonját. A családi telefonok között csak
> végponttól végpontig titkosított jelzések és kérések mennek.**
>
> Content never leaves the child's phone. Only end-to-end encrypted signals and requests travel
> between family devices.

## What stays on the child's phone, always

- Messages and everything typed (the keyboard classifier runs on the device and stores nothing
  but a category, a severity and a time). Since 2.15.0 the keyboard also suggests and corrects
  words and decodes glide typing — all in memory, with word lists inside the app; it has no network
  code. Its clipboard history (the last 10 copies) lives in memory only and is never filled from
  password fields, fields that ask for no personalised learning, or clips Android marks sensitive.
  Learning the child's own words is off by default; when switched on, the words (and the recent
  emoji) stay on the phone and "Saját szavak és emoji-előzmények törlése" removes them.
- Screenshots, screen frames, photos and video (the AI screen protection analyses frames in
  memory on the phone and discards them; nothing is saved or sent).
- Location history (only the latest position is sent, see `location` below; nothing is kept on
  the server, and the parent phone keeps only the newest one).
- Passwords (password fields are skipped by the keyboard: no classification, no suggestions, no
  learning, no clipboard history).
- Per-app usage duration (only today's total minutes go to the parent). The always-on diagnostic
  telemetry described below does send the foreground app's package name and analysed-frame counts.

## What travels between family devices (encrypted)

| Message | Fields |
| --- | --- |
| `time_request` | request id, minutes, optional reason from a fixed list, time |
| `time_answer`, `pause_answer` | request id, approved, granted minutes (`time_answer` only); from 3.7.6 an optional note the parent writes or picks (at most 80 characters) |
| `checkin` (3.7.6) | child to parent, only when the child taps "Megérkeztem" or "Elindultam" on the widget: id, which of the two, time. No position; the parent's phone adds the name of its own saved place |
| `signal` | category (bullying, grooming, personal data, self-harm, explicit image covered, limit reached, uninstall protection off, screen protection stopped), severity, time |
| `limits_update` | daily limit, downtime window, category blocks, always-allowed package names (from 2.17.0 picked on the parent's phone from the child's app list) |
| `agreement_update` | the agreement rules and confirmation times |
| `quick_action` | +15 / pause / bedtime, time |
| `heartbeat` | today's used minutes, last 7 days' totals, limit/bonus, child's first name, whether the AI screen protection is running |
| `heartbeat` additions (2.17.0) | which remote features the child app understands (`caps`); the revisions it has applied (`applied`: three times); the limits, AI-protection settings and child-phone settings it really runs (`limitsNow` with the always-allowed package names, `protectionNow`, `settingsNow`); and `device`: yes/no for overlay, notifications, SafeFrame keyboard, uninstall protection, unrestricted battery, location mode (always / foreground / off), family DNS state (running / consent / off), and whether the always-on diagnostic upload fails plus its last upload time rounded down to 15 minutes. Switches, numbers and package names only: no usage duration per app, no content |
| `child_settings` (2.17.0) | parent to child: keyboard nudges on/off, vibration on/off, plate debug on/off, edit time. The legacy `detectionLog` field remains for wire compatibility; current Android and iOS parents send `true`, and current Android ignores an incoming `false` and keeps diagnostic telemetry on |
| `parent_hello` (2.17.0) | parent to family: which remote features the parent app understands, its platform and version, time. Sent after pairing and once a day |
| `protection_update` | parent to child: AI screen protection on/off, all apps or a list of package names, scan frequency, edit time |
| `app_list` | child to parent: the launcher apps' package names and names (no usage, no content), so the parent can choose what the screen protection watches; sent when the list changes |
| `app_list_request` | parent to child: send the app list again |
| `pin_update` | the parent PIN's salted PBKDF2 hash and time (never the PIN), so every family phone opens the parent view with the same PIN |
| `location` | latitude, longitude, accuracy, speed, time – child phone, only after the child allowed location access; at most every 20–60 s (Android delivers background updates a few times an hour). The child sees it in "Mit lát?" and in Settings |

Each message is sealed with ChaCha20-Poly1305 under a family key that only paired devices hold
(created and exchanged during pairing with X25519 + HKDF, verified by a 4-emoji code and the
family PIN). Since relay 1.11.0 the relay checks the family PIN at pairing without ever receiving
it: it stores, for the 10 minutes a pairing code lives, the PIN record's salt and an HMAC keyed
with a secret that exists only in the QR code, so it cannot work the PIN out (docs/PAIRING_PROTOCOL.md §3a). See [PAIRING_PROTOCOL.md](PAIRING_PROTOCOL.md).

## What the server stores

The relay ([SafeFrame-Backend](../SafeFrame-Backend)) is a blind mailbox:

- device id (hash of a public key), public keys, platform, push token;
- family membership (which device ids belong together, parent/child role). Every child has its
  own family, so with several children the relay also sees that one parent device belongs to
  several families (at most 8); it never learns names or which child is which;
- pairing sessions (hashed 6-digit code, 10-minute lifetime, single use);
- encrypted envelopes (ciphertext + family id, sender id, message id, time), deleted once every
  recipient has fetched them, and at the latest after 7 days.

For the family mailbox it stores no names, no minutes, no categories, no text and no IP addresses
in its database (the one exception is the dispatcher demo below). Logs
contain method, route and status only. There is no SafeFrame password account, no ads and no
third-party trackers or third-party analytics. The first-party, always-on diagnostic telemetry is
documented below; the only external account link is the parent-only Google sign-in, required by the
real parent app since Android 4.0.6 / iOS 4.0.5. Family backup remains optional (see "Parent Google
sign-in and optional backup" below).

## Detection telemetry (always on)

For tuning the screen protection's threshold, current Android phones automatically send diagnostic
metadata, signed with the device key, to our own relay (`POST /debug/detections`) every 30 seconds.
There is no user or remote off switch; a legacy saved or remote `detectionLog=false` is ignored.
The child sees "Telemetria – Mindig be" in "Mit lát?". Each batch contains:

- per detection: time, the app in front (package name), the model's class (e.g. covered breast),
  its score, the box size as a share of the screen, and whether it was masked; from 2.5.0 also the
  share of skin-coloured samples in the box (a number, computed on the phone from the frame in
  memory), how many tiles the frame was analysed in, and why it was not masked (skin filter or
  size rule);
- per app: how many frames were analysed;
- from 2.5.0: the phone type (manufacturer and model, e.g. "Xiaomi 25010PN30G"), and once a minute
  the analysis time (median and 90th percentile), the battery temperature and the tile count.

Never pixels, screenshots, text or anything typed; the relay rejects any other field. The skin
share is one number per box; the pixels it is counted from never leave the phone.

**Who can see it.** The log is not public and is not shown to parents. Two ways to read it, both
operator-only:

- on the server itself (`curl` over SSH, docs/OPERATIONS_AND_DEPLOY_GUIDE.md "Detection log"), where it is host-only;
- since relay 1.12.0, the telemetry page at `telemetria.csg.technology`, which needs a
  password (`SAFEFRAME_TELEMETRY_PASSWORD`, set only on the server) and shows **aggregates only**:
  per day, class, app (package name) and phone type, plus latency and battery temperature. It never
  shows a device id, a single raw line or a file to download. The password is typed once; the browser
  keeps only a signed, HttpOnly session cookie (12 hours), and the page sends `no-store`/`noindex`.
  The host-only summary endpoint stays host-only; the page reads a separate, aggregated document.
  Ten wrong passwords from one address lock that address out for fifteen minutes.


## Update check and detector settings (app 2.5.0+)

- A paired phone asks the relay for updates with a signed request (its device id and signature),
  so the relay can offer a test version to the phones the parent listed. The relay stores nothing
  about the request (logs: method, route, status).
- Once an hour the phone downloads the detector settings (`GET /app/android/config`: a few numbers
  for the size rule and the skin filter). Nothing is sent but the request itself.
- Diagnostic telemetry batches are kept for 30 days (`detections/` on the server), with the always-on
  behavior and operator-only access described above. A legacy `detectionLog=false` does not stop current
  phones or drop their pending batches.

## Map tiles (parent's Android phone)

"Hol van?" on Android shows an OpenStreetMap map inside the app. To draw it, the parent's phone
downloads map tiles from tile.openstreetmap.org for the area around the child's position (that
server sees which area is viewed, not who or why). The child's phone never loads map tiles.

From 3.7.6 the parent's "Hol van?" home-screen widget does the same in its wide (4×2) size, also while
the app is closed: at most once per 10 minutes per child and only after a move of at least 80 m. The
small (2×2) size loads no map.

## Parent Google sign-in and optional backup

Required for the real parent app since Android 4.0.6 / iOS 4.0.5; children never sign in. Family
backup is a separate optional choice in Settings → Fiók és mentés and exists for getting the family
back on a new parent phone. The gate is app-level UX policy, not relay enforcement; SOS/background
sync is not silently stopped.

- The relay stores a hash of the Google account's subject id, the link to the device, and one
  backup per family: the family key sealed with ChaCha20-Poly1305 under a key derived (PBKDF2,
  600 000 rounds) from a 12-character restore code. The code is shown once on the phone and never
  leaves it; the relay cannot open the backup. No e-mail, name or photo is stored by this account
  link. The onboarding parent name stays in the local parent profile and travels only as the
  existing E2E-encrypted SOS `alias`, never as relay plaintext.
- Restoring needs both the Google account and the code: the phone proves it opened the backup
  (a key derived from the family key), and only then does the relay admit it, replacing the
  account's old phone in the family.
- "Kilépés és mentés törlése" and "Minden adat törlése" delete the account link and the backups.

## Push notifications

- Android (optional, only when the build has a Firebase project): FCM data-only wake-ups with the
  family id, a cursor and the ciphertext; the app syncs, decrypts and shows the notification
  itself. Firebase is started by the app only in that case; Analytics is not included and delivery
  metrics export is off. Google sees the push token and the timing of wake-ups, never content.
- Without push the apps poll the relay; nothing goes to Google or Apple.

## Watches

The Apple Watch and Wear OS apps have no network access of their own. The paired phone sends them
what its own screen shows (minutes, the pending request, the latest signal title) over
WatchConnectivity / the Wear Data Layer, and executes their buttons with the same rules as the
phone (a child's watch can only ask for time).
- **Exception, opt-in only:** an ActivityKit Live Activity started by push (push-to-start)
  cannot be end-to-end encrypted. SafeFrame does not use it by default; Live Activities are
  started and updated locally on the phone. If push-to-start is ever enabled it may only carry
  "Kérés vár · +N perc".


## Dispatcher demo (only when a parent invites it)

The dispatcher is simulated; no real emergency service is behind it. When a parent invites it, the
server receives that family's key and can read its mail. It stores **in plaintext**: the child's
name, the SOS (or "show me on the dispatcher map") position and the chat with the dispatcher. These
are deleted 30 days after the case last changed (relay 1.23.0; database backups can keep them for up to 14
more days). Removing the dispatcher deletes the server's copy of the key.

From apps 4.3.0 the server no longer gets the family key: only the key of each SOS, while the parent's switch
is on, and only until the case is closed.

Since relay 1.22.0 only people the operator named can open the dashboard. The server stores their name,
organization, e-mail address, password hash and authenticator secret, and for one year a log of who opened
or handled which case ([DISPATCHER_ACCESS.md](DISPATCHER_ACCESS.md)).

A witness who reports to an open case sends a photo, a position, a description and chat messages.
The dispatcher sees them; the description and position may also reach the child's family. The
relay deletes them after 72 hours (`SF_WITNESS_RETENTION_HOURS`); database backups can keep the
text for up to 14 more days. See [DISPATCHER_BRIDGE.md](DISPATCHER_BRIDGE.md).

## Erasure

"Minden adat törlése" (Settings) deletes the device and its family membership on the server
(`DELETE /devices/:id`), then all local data, keys, the PIN and the pairing. Unpairing removes the
membership on the server and the family key on the phone.

## Store disclosures

- **App Store privacy label:** Data Not Collected (no data is linked to the user or used for
  tracking; the relay holds only ciphertext and technical identifiers needed to deliver it).
- **Google Play Data safety:** no data collected or shared; data is encrypted in transit; users
  can request deletion (in-app "Minden adat törlése"). See [STORE_LISTING.md](STORE_LISTING.md).

# SafeFrame – Adatvédelem / Privacy

> **A tartalom soha nem hagyja el a gyerek telefonját. A családi telefonok között csak
> végponttól végpontig titkosított jelzések és kérések mennek.**
>
> Content never leaves the child's phone. Only end-to-end encrypted signals and requests travel
> between family devices.

## What stays on the child's phone, always

- Messages and everything typed (the keyboard classifier runs on the device and stores nothing
  but a category, a severity and a time).
- Screenshots, screen frames, photos and video (the AI screen protection analyses frames in
  memory on the phone and discards them; nothing is saved or sent).
- Location history (only the latest position is sent, see `location` below; nothing is kept on
  the server, and the parent phone keeps only the newest one).
- Passwords (password fields are skipped by the keyboard).
- Which app is open and for how long, per app (only today's total minutes go to the parent).

## What travels between family devices (encrypted)

| Message | Fields |
| --- | --- |
| `time_request` | request id, minutes, optional reason from a fixed list, time |
| `time_answer` | request id, approved, granted minutes |
| `signal` | category (bullying, grooming, personal data, self-harm, explicit image covered, limit reached, uninstall protection off, screen protection stopped), severity, time |
| `limits_update` | daily limit, downtime window, category blocks, school time window and its category blocks (2.6.0) |
| `agreement_update` | the agreement rules and confirmation times |
| `quick_action` | +15 / pause / timed pause (minutes) / bedtime, time |
| `heartbeat` | today's used minutes, last 7 days' totals, limit/bonus, child's first name, whether the AI screen protection is running; from 2.6.0 the battery level in 5% steps and whether it charges, the share of today's screen-on time the protection ran (a percentage), whether the family DNS filter runs |
| `protection_update` | parent to child: AI screen protection on/off, all apps or a list of package names, scan frequency, family DNS provider (or off), edit time |
| `sos` | child to parent (2.6.0): the time the child pressed SOS, and the last position the phone already had (at most 15 minutes old), if location access was allowed |
| `app_list` | child to parent: the launcher apps' package names and names (no usage, no content), so the parent can choose what the screen protection watches; sent when the list changes |
| `app_list_request` | parent to child: send the app list again |
| `pin_update` | the parent PIN's salted PBKDF2 hash and time (never the PIN), so every family phone opens the parent view with the same PIN |
| `location` | latitude, longitude, accuracy, speed, time – child phone, only after the child allowed location access; at most every 20–60 s (Android delivers background updates a few times an hour). The child sees it in "Mit lát?" and in Settings |

Each message is sealed with ChaCha20-Poly1305 under a family key that only paired devices hold
(created and exchanged during pairing with X25519 + HKDF, verified by a 4-emoji code and the
parent PIN). See [PAIRING_PROTOCOL.md](PAIRING_PROTOCOL.md).

## What the server stores

The relay ([SafeFrame-Backend](../SafeFrame-Backend)) is a blind mailbox:

- device id (hash of a public key), public keys, platform, push token;
- family membership (which device ids belong together, parent/child role);
- pairing sessions (hashed 6-digit code, 10-minute lifetime, single use);
- encrypted envelopes (ciphertext + family id, sender id, message id, time), deleted once every
  recipient has fetched them, and at the latest after 7 days.

It stores no names, no minutes, no categories, no text and no IP addresses in its database. Logs
contain method, route and status only. There are no accounts, no passwords, no analytics, no
ads and no third-party trackers.

## Detection log (debug, off by default)

For tuning the screen protection's threshold, the parent can switch on "Debug: detekciók küldése a
szerverre" in the parent view on the child's phone (behind the PIN). The child sees whether it is on
in "Mit lát?" ("Detekciós napló"). While on, the phone sends, signed with its device
key, to our own relay (`POST /debug/detections`) every 30 seconds:

- per detection: time, the app in front (package name), the model's class (e.g. covered breast),
  its score, the box size as a share of the screen, and whether it was masked; from 2.5.0 also the
  share of skin-coloured samples in the box (a number, computed on the phone from the frame in
  memory), how many tiles the frame was analysed in, and why it was not masked (skin filter or
  size rule);
- per app: how many frames were analysed;
- from 2.5.0: the phone type (manufacturer and model, e.g. "Xiaomi 25010PN30G"), and once a minute
  the analysis time (median and 90th percentile), the battery temperature and whether the phone
  dropped to one tile because it was warm.

Never pixels, screenshots, text or anything typed; the relay rejects any other field. The skin
share is one number per box; the pixels it is counted from never leave the phone.

## Update check and detector settings (app 2.5.0+)

- A paired phone asks the relay for updates with a signed request (its device id and signature),
  so the relay can offer a test version to the phones the parent listed. The relay stores nothing
  about the request (logs: method, route, status).
- Once an hour the phone downloads the detector settings (`GET /app/android/config`: a few numbers
  for the size rule and the skin filter). Nothing is sent but the request itself. The relay
keeps the files for 30 days (`detections/` on the server) and shows the totals only on the server
itself. Switching it off stops sending and drops what was not sent yet.

## Places, mistake reports, family DNS (app 2.6.0+)

- **Places** ("Otthon", "Iskola") are saved on the parent's phone only, from a position the child's
  phone already shared. Arrive / leave notices are worked out there; no place, and no history of
  positions, is sent anywhere.
- **Mistake reports**: a long press on a black plate on the child's phone counts "this was a
  mistake" on that phone. Only while the detection log is on, the same numbers as a detection (class,
  score, box size, skin share, app in front) go to our relay with the next batch.
- **Family DNS filter** (off by default, the parent's choice): the child's phone sends its DNS
  lookups (the names of the sites and apps it connects to, never content) to the chosen provider:
  CleanBrowsing (cleanbrowsing.org), AdGuard (adguard-dns.io) or Cloudflare (1.1.1.1/family). That
  provider's privacy policy applies to those lookups. Without the filter the phone's normal DNS
  (usually the mobile network or Wi-Fi provider) sees them instead. SafeFrame itself logs nothing.

## Map tiles (parent's Android phone)

"Hol van?" on Android shows an OpenStreetMap map inside the app. To draw it, the parent's phone
downloads map tiles from tile.openstreetmap.org for the area around the child's position (that
server sees which area is viewed, not who or why). The child's phone never loads map tiles.

## Optional parent account (Google sign-in)

Off unless the parent turns it on in Settings → Fiók és mentés (parent phone only; children never
sign in). It exists for one thing: getting the family back on a new parent phone.

- The relay stores a hash of the Google account's subject id, the link to the device, and one
  backup per family: the family key sealed with ChaCha20-Poly1305 under a key derived (PBKDF2,
  600 000 rounds) from a 12-character restore code. The code is shown once on the phone and never
  leaves it; the relay cannot open the backup. No e-mail, name or photo is stored.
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


## Erasure

"Minden adat törlése" (Settings) deletes the device and its family membership on the server
(`DELETE /devices/:id`), then all local data, keys, the PIN and the pairing. Unpairing removes the
membership on the server and the family key on the phone.

## Store disclosures

- **App Store privacy label:** Data Not Collected (no data is linked to the user or used for
  tracking; the relay holds only ciphertext and technical identifiers needed to deliver it).
- **Google Play Data safety:** no data collected or shared; data is encrypted in transit; users
  can request deletion (in-app "Minden adat törlése"). See [STORE_LISTING.md](STORE_LISTING.md).

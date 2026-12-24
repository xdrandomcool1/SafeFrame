# SafeFrame pairing & wire protocol (v1; family PIN check from relay 1.11.0)

All binary values on the wire are **base64url without padding**. All hashes are SHA-256.
Shared fixtures for every primitive live in `docs/test-vectors/envelope.json`; the Kotlin,
Swift and TypeScript suites must reproduce them byte for byte.

## 1. Device identity

On first launch each device creates:

- `x25519` key pair – key agreement;
- `ed25519` key pair – request signing.

`deviceId = base64url(SHA-256(ed25519Public))[0..22]` (22 chars). The private keys never leave
Keychain (iOS, `kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly`) or the Keystore-wrapped
store (Android, AES-GCM key in Android Keystore wraps the raw key bytes).

`POST /devices` registers `{ ed25519Public, x25519Public, platform: ios|android, pushToken? }`.
It is signed with the key being registered (proof of possession). The server recomputes
`deviceId` from the public key.

## 2. Signed requests

Every call except `/health` and `/metrics` carries:

| Header | Value |
| --- | --- |
| `x-sf-device` | `deviceId` |
| `x-sf-timestamp` | Unix ms |
| `x-sf-nonce` | 16 random bytes, base64url |
| `x-sf-signature` | Ed25519 over the canonical string, base64url |

Canonical string (UTF-8, `\n` separated, no trailing newline):

```
SF1
<METHOD upper-case>
<path including query string>
<timestamp>
<nonce>
<hex SHA-256 of raw body bytes; empty body = SHA-256 of "">
```

The server rejects timestamps more than **5 minutes** from its clock and any nonce already seen
for that device in the last **10 minutes** (replay protection).

A rejected timestamp answers `401 {"error": "stale", "serverTime": <ms>}`. The client stores
`serverTime - localClock` as an offset, re-signs the same request once with a fresh nonce and
uses the offset for every later call (`RelayApi.clockOffsetMs`), so a phone whose clock is wrong,
or was changed on purpose, keeps syncing (since relay 1.2.0 / app 2.1.0).

## 3. Pairing

```
child phone                          relay                              parent phone
0. setup: the parent sets the family PIN here (with confirmation); the phone keeps only the
   PBKDF2 record (salt, hash, rounds) — the same record `pin_update` carries.
1. POST /pairing {pin:{salt,iter,verifier}} ▶ session {sid, code(6), exp=10 min, pinCheck:true}
   show QR safeframe://pair?sid=…&k=<child x25519>&c=<code>&p=<pinKey>   + the 6 digits
                                                         ◀──────────── 2. scan QR (or paste link)
                                                                          POST /pairing/:sid/pin-params {code}
                                                                          ← {salt, iter, attemptsLeft, childHasFamily,
                                                                             separateFamilies (1.14.0)}
                                                                          parent types the family PIN
                                                                          POST /pairing/:sid/claim
                                                                          {code, wrappedFamilyKey?, pinProof, pinConfirm,
                                                                           newFamily? (1.14.0)}
                                     verifies code (5 tries), PIN proof (5 tries, then lockout),
                                     stores parent keys
3. GET /pairing/:sid (poll / push) ─▶ {parent x25519, parent ed25519, wrappedFamilyKey, pinConfirm}
   child checks pinConfirm itself (§3a)
   both sides: shared = X25519(own, peer)
               pairKey = HKDF(shared, salt=UTF-8(sid), info="safeframe/pair/v1", 32)
               sas     = HKDF(shared, salt=UTF-8(sid), info="safeframe/sas/v1", 3) → 4 emoji
4. parent reads its 4 emoji aloud, child phone shows its 4 emoji → parent taps "Egyezik"
   on the child's phone (no PIN is typed there any more)
5. POST /pairing/:sid/confirm ──────▶ child joins family, session deleted (single use)
   both phones now hold the same family PIN; later changes travel as `pin_update` (newest wins)
```

- **Code**: 6 random digits; the session dies after 5 wrong attempts or 10 minutes. Claimed once.
- **QR key check**: the parent verifies that the `k` in the QR equals the child x25519 key the
  server returned; a mismatch aborts.
- **Family key**: if the parent already belongs to a family it sends that `familyId` and its
  family key wrapped as an envelope (see §4) with `pairKey`; otherwise it generates a new
  32-byte family key and the server creates the family on confirm (so aborted/expired claims never
  leak empty families). A child that already belongs to another family must unpair first.
- **SAS emoji**: the 24 SAS bits are split into four 6-bit indices into the 64-entry list below.
  A man in the middle would have to make two independent X25519 results collide in 24 bits on
  the first try.
- **Multiple parents**: a second parent scans the QR of a child that is already in a family and
  must type the existing family PIN; it receives that family's key from the child.
- **Several children (relay 1.14.0, Android 2.18.0, iOS parent 1.5.0): one family per child.**
  Every child gets its own family and its own family key; the parent's phone is a member of each
  one and shows them as one household. Siblings therefore cannot open each other's envelopes, the
  message bodies stay exactly as they are, and a child's app needs no change (it is in one family,
  as before).
  - A multi-child parent app sends `newFamily: true` at claim. The relay then never adds the child
    to one of the parent's existing families: a child without a family gets a new one (the parent
    sends a fresh key wrapped as usual), a child that already has one (a second parent, or the same
    parent again) is joined with the key the child supplies (`wrappedFamilyKey` must be absent).
  - `pin-params` answers `separateFamilies: true` on a 1.14.0+ relay. A parent app that is already
    in a family refuses to claim without it: an older relay ignores `newFamily` and would put the
    new child into the sibling's family.
  - A parent device may be in at most `LIMITS.familiesPerParent` (8) families;
    the next claim answers `409 too_many_children {max}`.
  - Older parent apps keep the old behaviour while the parent is in one family (the second child
    joins that family). Once the parent is in two or more, a claim without `newFamily` answers
    `409 family_required`. A child device is never a parent (`403 not_parent`).
  - Removing a child: the parent removes the child and then itself from that child's family
    (`DELETE /families/:id/members/:deviceId`); the empty family, its mailbox and its Google backup
    are deleted. The other children are untouched (no key rotation needed).
  - One family PIN for the household: a new child's phone must be set up with the same PIN; the
    parent checks locally that the typed PIN is the one it holds, and `pin_update` goes to every
    family.

## 3a. The family PIN check (relay 1.11.0, Android 2.15.0, iOS parent 1.2.0)

Until 2.14.x each phone set its own PIN during setup and the newest record won after pairing; two
different PINs could be typed. From 2.15.0 there is one family PIN, set once on the child's phone,
and the parent must prove it at pairing. Vectors: `docs/test-vectors/pin.json` (Kotlin
`PairingPinTest`, Swift `PinProofContractTests`, TypeScript `contract.test.ts`).

### Values

| Name | Definition | Who has it |
| --- | --- | --- |
| `hash` | PBKDF2-HMAC-SHA256(PIN, salt, rounds, 32 bytes) — the record the phones already keep (Android 100 000 rounds, 32-byte salt) | both phones |
| `pinKey` | 16 random bytes, new for every session, in the QR code as `p` (base64url) | the child, the QR code, the parent after scanning |
| `verifier` | HMAC-SHA256(pinKey, `"safeframe/pin-verifier/v1\|" + b64u(hash)`) | the relay (stored with the session) |
| `pinProof` | the same formula, computed by the parent from the typed PIN and the relay's `salt`/`iter` | parent → relay |
| `pinConfirm` | HMAC-SHA256(pinKey, `"safeframe/pin-confirm/v1\|" + sid + "\|" + parentX25519 + "\|" + b64u(hash)`) | parent → relay → child |

Only standard primitives (PBKDF2, HMAC-SHA256), no home-made construction and no new library.

### Who checks what

1. **The relay** compares `pinProof` with the stored `verifier` in constant time. A wrong proof
   answers `403 {"error":"wrong_pin","attemptsLeft":n}` and does not claim the session. The fifth
   wrong proof deletes the session and locks the **child's device** out of new sessions:
   `429 {"error":"pin_locked","retryAfter":s,"attemptsLeft":0}` for 15 minutes, doubling with every
   further exhausted session up to 24 hours (`pin_locks` table; cleared by a correct PIN). A fresh
   QR code therefore does not reset the count. A session that has a verifier cannot be claimed
   without `pinProof` + `pinConfirm` (`426 pin_required`): a modified or old parent app cannot skip
   the check, because the relay never moves the session to `claimed` without it.
2. **The child's phone** recomputes `pinConfirm` from its own `pinKey` and `hash` and the parent key
   the relay reports, and refuses to show the emoji unless it matches. A relay that skipped its
   check (bug, old version, compromise) cannot produce `pinConfirm`: it never sees `pinKey`.
   Binding it to the parent's x25519 key means a confirmation cannot be replayed for another
   parent device.
3. **The parent's phone** refuses a QR code without `p` (child app too old), a relay without
   `/pin-params` (too old), and a claim answer without `"pinVerified": true`.

### Why the relay cannot brute-force the PIN

A 4-digit PIN has 10 000 values; a plain PBKDF2 hash on the server would fall in minutes. The relay
stores `salt`, `iter` and `verifier`, but `verifier` is keyed with `pinKey`, 128 random bits that
exist only in the QR code and on the two phones. Without `pinKey` the relay cannot test a single
PIN offline. `pinKey`, `verifier` and `pinConfirm` are per session and die with it (10 minutes).

### Migration and mixed versions

| Child app | Parent app | Relay | Result |
| --- | --- | --- | --- |
| 2.15.0 | 2.15.0 / iOS 1.2.0 | 1.11.0 | PIN checked by relay and child |
| 2.15.0 | any | ≤ 1.10.0 | child refuses to show a QR code: the create answer lacks `pinCheck` ("A SafeFrame szerver régebbi…") |
| any | 2.15.0 / iOS 1.2.0 | ≤ 1.10.0 | parent stops: `/pin-params` is 404 `not_found`, or the claim lacks `pinVerified` |
| 2.14.x | 2.15.0 / iOS 1.2.0 | 1.11.0 | parent stops: no `p` in the QR ("frissítsd a gyerek telefonját") |
| 2.15.0 | 2.14.x / iOS ≤ 1.1 | 1.11.0 | relay refuses the claim (`426 pin_required`); the old app shows its generic failure; the child's QR screen says the parent needs 2.15.0 |
| 2.14.x | 2.14.x | 1.11.0 | legacy session without verifier, PIN typed on the child's phone as before — until `SAFEFRAME_REQUIRE_PIN_PAIRING=true`, which answers `426 app_update_required` |

- **Already paired families** keep working unchanged: pairing happens once; sync, envelopes and
  `pin_update` are the same messages. No wire message in `app/family-and-protection/server-sync/FamilyMessageBuilders.kt` changed.
- **Deploy order**: relay 1.11.0 (with migration `0002_family_pin.sql`) first, then the apps.
  Turn on `SAFEFRAME_REQUIRE_PIN_PAIRING` only when the update counter shows the old apps are gone.
- **Setup interrupted** on the child: the PIN is stored when confirmed; a restart at the recovery
  step goes back to the PIN step (new PIN, new recovery code). A 2.14.x parent that stopped at its
  PIN step resumes at the end of setup (`OnboardingPlan.resume`). A QR session made before a PIN
  change still carries the old verifier; the child's own check then fails and asks for a new code.
- **Forgot the PIN** before pairing: on the child's pairing screen, "PIN-kód módosítása vagy
  elfelejtett PIN" → "Elfelejtettem" → the recovery code from setup → a new PIN → a new QR code.
  After pairing the parent's phone can set a new family PIN in Beállítások → PIN-kód; it reaches
  the child's phone as `pin_update`. Without the recovery code and without a paired parent phone
  the only way is to reinstall SafeFrame on the child's phone (a fresh, unpaired setup).
- **Re-pair** (after unpairing, or a new parent phone): the same flow; the parent types the family
  PIN the child's phone holds.

### Residual risks

- **Whoever sees the QR code** (photo over a shoulder, a forwarded pairing link) gets `pinKey`. To
  use it they need the 6-digit code too (it is in the QR) and still have 5 online guesses per
  session against the relay, with the child-device lockout after each exhausted session (a
  4-digit PIN: 0.05 % per session, and the lockout grows to a day). The pairing link sent through
  a messenger carries `pinKey`: someone holding both that message and a copy of the relay's
  database could brute-force the PIN offline while the session lives (10 minutes). Use the QR code
  where possible.
- **A compromised relay** can refuse or stall pairing (denial of service), but cannot accept a
  wrong PIN without the child's phone noticing (`pinConfirm`), and cannot learn the PIN.
- **Someone holding the unlocked child phone** can start sessions; the lockout is keyed to that
  device, and clearing the app's data wipes the PIN and the family key with it. A rooted child phone
  holds the PBKDF2 record locally and could brute-force it there; that was already true before.
- **4-digit PINs** are short by design (the PIN pad is 4 digits). The online limit is what makes
  them acceptable; the relay's lockout is the control, not the hash.
- **Two parents, two PINs from before 2.15.0**: families paired earlier keep the newest record
  (2.14.x rule), so they already share one PIN.

SAS emoji list (index 0–63):

```
🐶 🐱 🐭 🐹 🐰 🦊 🐻 🐼 🐨 🐯 🦁 🐮 🐷 🐸 🐵 🐔
🐧 🐦 🐤 🦆 🦉 🐴 🦄 🐝 🐛 🦋 🐌 🐞 🐢 🐍 🐙 🦀
🐬 🐳 🐟 🦈 🐊 🦒 🐘 🦔 🌵 🌲 🌴 🍀 🍁 🍄 🌻 🌙
⭐ 🔥 🌈 ⛄ 🍎 🍋 🍉 🍇 🍓 🥕 🌽 🍩 🎈 🎁 ⚽ 🚀
```

## 4. Envelope

```json
{
  "v": 1,
  "id": "6f1c0b2e-…",
  "familyId": "f_…",
  "sender": "<deviceId>",
  "ts": 1761900000000,
  "nonce": "<12 bytes>",
  "ct": "<ciphertext || 16-byte tag>"
}
```

- Cipher: ChaCha20-Poly1305 (RFC 8439), key = family key (or `pairKey` for the wrapped family
  key), 12-byte random nonce.
- AAD (UTF-8): `SF1|<familyId>|<sender>|<id>|<ts>`.
- Plaintext: UTF-8 JSON `{"type":…,"body":…,"sentAt":…}`. Receivers verify that the decrypted
  `sender` matches a known family member before applying it.
- The wrapped family key uses the same format with `familyId = "pairing"` and
  `id = sid`; its plaintext is the raw 32 key bytes.

## 5. Push

- **iOS** – APNs alert with `mutable-content: 1`, alert text `"SafeFrame"` and
  `sf: { familyId, cursor, env: <envelope> }`. The Notification Service Extension decrypts
  `env` and rewrites title/body; if decryption fails the generic text stays.
- **Android** – FCM HTTP v1 **data-only** message `{ familyId, cursor, env }`; the app decrypts and
  posts the notification itself.
- Envelopes larger than 3 KB are not inlined; the push then carries only `{familyId, cursor}` and
  the device fetches.

## 6. Unpairing & erasure

- `DELETE /families/:id/members/:deviceId` (any parent, or the device itself) removes membership.
  Remaining members rotate the family key by sending a fresh key wrapped for each remaining
  member's x25519 key (`key_rotate`, pairwise envelope) and the removed device wipes its local
  family key.
- `DELETE /devices/:id` (the device itself) erases the device row, push token, nonces, its
  membership, its unacked mailbox rows and, if it was the last member, the family.

## Parent Google sign-in and optional restore

Android 4.0.6 and iOS parent 4.0.5 require Google sign-in in the real parent app; the child never
signs in. This is an app-level onboarding gate, not a relay pairing requirement. Backup and restore
remain optional and separate from sign-in.

A parent phone can keep a code-locked copy of the family key on the relay
(`core/crypto-and-sync/EncryptedFamilyKeyBackup.kt`, SafeFrameParentKit `SafeFrameParentKit/code/Crypto/EncryptedFamilyKeyBackup.swift` (iOS parent 1.5.0), vectors in
`docs/test-vectors/backup.json`):

1. `POST /accounts/google {idToken}` (signed device request). The relay verifies the Google ID
   token (RS256, `aud` in `GOOGLE_CLIENT_IDS`) and links the device to account
   `a_` + base64url(SHA-256("google:" + sub))[0..22).
2. Backup: code = 12 Crockford base32 characters (60 bits), shown as `XXXX-XXXX-XXXX`.
   key = PBKDF2-HMAC-SHA256(normalized code, 16-byte salt, 600 000) →
   ChaCha20-Poly1305(nonce 12, AAD `safeframe-backup-v1|<familyId>`) over
   `{"familyId","key"}`. blob = base64url(JSON `{v, iter, salt, nonce, ct}`).
   proof = HKDF-SHA256(familyKey, salt = empty, info `safeframe/restore-proof/v1`, 32);
   `PUT /accounts/backups/:familyId {blob, verifier = base64url(SHA-256(proof))}` (parent members only).
3. Restore on a new phone: sign in, `GET /accounts/backups`, open the newest blob with the code,
   `POST /accounts/restore {familyId, proof}`. The relay checks SHA-256(proof) against the
   verifier, removes the account's other parent devices from the family and adds this one.
4. Several children (relay 1.14.0): one backup per family, all sealed under **one** restore code.
   The parent's phone keeps the PBKDF2-derived key and its salt in its secure store, so a new
   child's family is backed up without asking for the code again (same salt, fresh nonce; the blob
   format is unchanged). Restoring opens every blob with the code (one PBKDF2 per distinct salt)
   and sends `POST /accounts/restore {familyId, proof, addFamily: true}` per family. Without
   `addFamily` a phone already in another family still gets `409 different_families` (older apps);
   a child's phone always does. At most `familiesPerParent` families, else `409 too_many_children`.
   Removing one child on the parent's phone drops its backup: `DELETE /accounts/backups/:familyId`.


## 8. Remote management of the child's phone (2.17.0, iOS parent 1.3.0)

From 2.17.0 everything the child phone's parent mode used to set is set from the parent's phone.
It all travels inside the §4 envelopes; the relay sees nothing new and needs no change (relay
1.11.x). Every key below is optional in both directions: a missing key means "not reported",
never "off", and unknown keys and message types are ignored. Shared vectors:
`docs/test-vectors/remote-control.json` (Kotlin `RemoteControlTest`, Swift `RemoteControlTests`).

**Capabilities (`caps`).** A peer announces the remote features it understands:
`child_settings`, `allowed_apps`, `applied_report`, and from Android 3.7.6 / iOS parent 1.7.2
`checkin` and `answerNote` (§9). Unknown names are ignored.

**`parent_hello`** (parent → family), after pairing and once a day (Android also right after an app update):

```json
{"platform": "ios", "versionCode": 0, "versionName": "1.3.0",
 "caps": ["allowed_apps", "applied_report", "child_settings"], "at": 1764763200000}
```

The child keeps the caps. While no parent has announced `child_settings` + `allowed_apps`
(`Caps.parentManagesChild`), the child's PIN area keeps the old local switches as a fallback. One
managing parent is enough: an older second parent (no hello) never brings the fallback back.

**`child_settings`** (parent → child), newest `revision` (the parent's edit time) wins:

```json
{"settings": {"keyboardNudges": false, "haptics": true, "plateDebug": true, "detectionLog": true,
              "revision": 1764763200000}}
```

A second parent phone mirrors a newer revision so both parents show the same switches. A missing
key keeps the child's current value. The legacy `detectionLog` field remains for wire compatibility:
current Android and iOS parents send `true` in outgoing updates, and current Android also forces it
to `true` on the child. A remote or legacy `false` never disables the always-on diagnostic telemetry.
The shared `outgoingAlwaysOn` vector in `docs/test-vectors/remote-control.json` checks both parents.

**`limits_update`** gains `revision` (body level, the edit time) and, only for a child that
announced `allowed_apps`, `limits.allowedApps`: always-allowed package names picked from the
child's own `app_list`. The 2.16 `alwaysAllowed` key is still written for older readers, but a
2.17 child never reads it (a 2.16 parent's list could name apps the parent never saw). A child
without `allowed_apps` is never sent `allowedApps`; the parent's picker says to update the child.

**`heartbeat` report** (child → parent), added to the existing heartbeat body:

| Key | Meaning |
| --- | --- |
| `caps` | the child app's capabilities |
| `applied` | `{limits, protection, settings}`: the newest revision of each the child has applied |
| `limitsNow` | the limits the child runs, `allowedApps` included |
| `protectionNow` | the AI protection the child runs (watched apps under `apps`) |
| `settingsNow` | the child-phone settings it runs |
| `device` | `overlay`, `notifications`, `keyboard`, `uninstallProtection`, `battery` (booleans); `location` (`always`/`foreground`/`off`); `dns` (`running`/`consent`/`off`); `detLogFailing`, `detLogAt` (15-minute resolution) for the always-on diagnostic telemetry on current Android |

The parent adopts `limitsNow` / `protectionNow` / `settingsNow` only for an area where its own
last edit is not pending, so an edit made while the child is offline is never overwritten by the
child's older values. Child names and `limitMinutes` are not adopted while limits are pending.

**Applied / pending.** The parent keeps the revision it last sent per area. Its screens show:
APPLIED (nothing sent, or `applied ≥ sent`), PENDING (`applied < sent`, with when the child was
last seen), UNCONFIRMED (the child sends heartbeats without `applied`: an app older than 2.17.0),
UNSUPPORTED (child settings to a child that cannot take them). "Child is older" means heartbeats
arrive with a `versionCode` but no `applied`.

**Mixed versions.** 2.16 child + 2.17/1.3 parent: limits and protection work as before and show
"cannot confirm"; child settings and the allowed-apps picker are disabled with "update the child".
2.17 child + 2.16 parent or iOS 1.2: no `parent_hello` arrives, so the child keeps its local
fallback switches and its own always-allowed list; `child_settings` is never sent. Both 2.17: the
child's PIN area shows only what is bound to that phone.

## 9. Answer notes and check-ins (3.7.6, iOS parent 1.7.2)

Both are optional and travel inside the §4 envelopes; the relay needs no change (it never sees or
filters message types). Shared vectors: `answerNote` and `checkin` in
`docs/test-vectors/remote-control.json` (Kotlin `CheckInAndAnswerNoteTest`, Swift
`CheckInAndAnswerNoteTests`).

**`time_answer` / `pause_answer`** (parent → child) may carry `note`, the parent's short text:

```json
{"requestId": 1764763200000, "approved": false, "grantedMinutes": 15, "note": "Holnap több lesz"}
```

One line, single spaces, trimmed, at most 80 characters (cut between grapheme clusters). An empty
note is left out, never sent as `""`. The receiver cleans it again by the same rule. An older child
ignores the key and shows the plain answer.

**`checkin`** (child → parent), one tap on the child's check-in widget:

```json
{"id": 1764763200000, "kind": "ARRIVED", "atMillis": 1764763200000}
```

`kind` is `ARRIVED` or `DEPARTED`; an unknown kind is ignored. `place` (a place's name, at most 40
characters) is optional, and the Android child never sends one: saved places live on the parent's
phone only, which fills the name in from the place it currently sees the child inside. A time more
than 5 minutes ahead of the parent's clock is stored as the time of receipt. The parent keeps the last
20, deduplicated by `id`; the child sends at most one per 60 seconds.

**Features.** `parent_hello` announces `checkin` and `answerNote`. The child's check-in widget shows
its buttons only after a parent announced `checkin`; a feature one parent announced is kept when an
older second parent says hello later (`Caps.mergeParentHello`).

`time_request.reason` gains `MOVIE`. An older parent drops a reason it does not know and shows the
request without one.

## 10. SOS 2.0 shared incidents (4.0)

The legacy child SOS `signal` (category `SOS`, severity `HIGH`, optional location) is preserved
unchanged — every parent app, old or new, still shows and announces it. SOS 2.0 adds **shared
incidents**: additive wire types inside the §4 envelopes that older clients ignore safely (the
relay sees nothing new and needs no change). Shared vectors: `docs/test-vectors/sos2.json`
(Kotlin `SosProtocolTest`, Swift `SosProtocolTests`). Mirrored in Android
`core/family-rules/SosIncidentModels.kt` and SafeFrameParentKit `SosIncidentModels.swift`.

**Capabilities.** `parent_hello` / heartbeat `caps` announce `sos2` (understands the SOS 2.0 wire
types) and `sos2_free_text` (accepts free-text chat). Android 4.0.6 and iOS parent 4.0.5 announce
the free-text cap by default; quick replies always work with `sos2` alone. An older child that does
not announce the cap remains rejected.

**Wire types** (all E2E-encrypted, sender device id from the authenticated envelope, never a body
field):

| Type | Direction | Body |
| --- | --- | --- |
| `sos_incident` | child → family | `{"id": uuid, "createdAt": ms}` |
| `sos_response` | parent → family | `{"id": uuid, "incidentId": uuid, "response": "SEEN"\|"CAN_GO"\|"CANNOT_GO"\|"GOING", "atMillis": ms, "alias"?: string}` |
| `sos_primary` | parent → family | `{"id": uuid, "incidentId": uuid, "claimedAt": ms, "alias"?: string}` — **claim-only** (4.0): any `supersedesId` is rejected |
| `sos_primary_accept` | child → family | `{"incidentId": uuid, "claimId": string, "acceptedAt": ms}` — 4.0: the only way to resolve competing claims |
| `sos_location` | parent → child | `{"id": uuid, "incidentId": uuid, "lat", "lon", "accuracy", "at": ms, "expiresAt": ms}` |
| `sos_chat` | both | `{"id": uuid, "incidentId": uuid, "kind": "QUICK_REPLY"\|"FREE_TEXT", "text": string, "atMillis": ms, "alias"?: string}` |
| `sos_resolve` | child → family | `{"incidentId": uuid, "resolvedAt": ms}` |

**Roles.** The child's phone creates and resolves incidents and accepts primary claims; parents
respond, claim the primary responder role, share their location and chat. Both roles chat inside
their family's incident. All family members receive all SOS 2.0 types — parents receive
`sos_incident`/`sos_resolve`/`sos_primary_accept` (they must, to show the incident lifecycle);
the child receives `sos_response`/`sos_primary`/`sos_location`.

**Sender-role enforcement (4.0).** The sender's role comes from the authenticated relay member row
(`Incoming.senderRole`, exact uppercase `PARENT`/`CHILD` from `GET /families/:id`), never from the
message body. New SOS 2.0 types **fail closed** on a null/unknown role: `sos_incident`/
`sos_resolve`/`sos_primary_accept` require `CHILD`; `sos_response`/`sos_primary`/`sos_location`
require `PARENT`; `sos_chat` accepts both known roles. Legacy types are role-checked in **both
directions** when the role is known (child-direction: `signal`, `location`, `heartbeat`, `checkin`,
`time_request`, `pause_request`, `app_list` require CHILD; parent-direction: `time_answer`,
`pause_answer`, `limits_update`, `agreement_update`, `quick_action`, `protection_update`,
`child_settings`, `app_list_request` require PARENT; bidirectional: `pin_update`, `parent_hello`
allowed from either), but allowed when the role is unknown (older relay compatibility).

**Dual-send (4.0).** The child's SOS entry point (`FamilyActions.sosCreateIncident(location, now)`
on Android) always sends the legacy `location` (when a fresh fix exists) + `signal` (SOS/HIGH)
**first**, exactly as the legacy `sos()` did, then the new `sos_incident`. Older parent apps see
precisely what they always saw; SOS 2.0-aware parents additionally get the shared incident. The
legacy `sos()` remains available unchanged for callers that only want the old behavior.

**Incident id.** A cryptographically random UUID (lowercase, 36 chars, 8-4-4-4-12 hex). Invalid ids
are rejected on parse.

**Responses.** `SEEN`, `CAN_GO`, `CANNOT_GO`, `GOING`. Deduplicated by event `id`; a sender's newer
response replaces their older one (latest per parent). Responses from different parents coexist.

**Primary responder (4.0: child-gated acceptance).** A parent claim is always `PENDING` —
`sos_primary` is **claim-only**; any `supersedesId` handoff/takeover is rejected at parse time and
`applyPrimaryClaim` never marks a parent claim `ACCEPTED`. **Competing claims coexist** — a second
parent's claim never silently overwrites the first. The **only** way to resolve competing claims is
the child's explicit `sos_primary_accept` (`{"incidentId", "claimId", "acceptedAt"}`), which the
receiver applies only when: the incident exists, is active, `incident.createdBy ==
authenticated sender` (another child in a legacy shared-key family cannot accept), and the
referenced claim is `PENDING`. The transition sets the target `ACCEPTED`, any previous `ACCEPTED`
to `SUPERSEDED`, and other `PENDING` claims to `WITHDRAWN`. Idempotent — re-accepting is a no-op.
No new notification/alarm is raised; state update only. At most one claim is `ACCEPTED` at a time.

**Location.** Parent → child only, for an active incident, explicit opt-in per share. Every share
carries `expiresAt` (capped at 1 hour from the fix time); a fix older than 10 minutes on arrival or
already expired is ignored. Latest share per parent wins; at most 8 kept. **No history by
default.** Resolve stops location acceptance. A parent app may show its own optimistic share, but
parent surfaces never render another parent's precise fix; the child is the location recipient.

**Chat.** Incident-scoped, E2E-encrypted. Fixed quick replies first (`ON_MY_WAY`, `CALLING_YOU`,
`STAY_CALM`, `HELP_COMING`, `OK_SEEN`); an unknown quick-reply wire name is rejected. Free text
(max 280 chars, cleaned: one line, single spaces, no control chars) is accepted **only** when the
**incident creator child** announced `sos2_free_text` — a parent's announcement, family-wide
`childCaps`, or another child's cap never enables it, on send or receive. A child evaluates its own
`Caps.ALL` and its authenticated local id must equal `createdBy`. A parent persists local derived
`sosFreeTextChildIds` plus `sosFreeTextHeartbeatAt` high-water timestamps: each authenticated child's
newest raw heartbeat adds/removes only that device id, including absent/capless `caps`. The gate needs
both set membership and a positive timestamp not later than the receive time. Future-dated reports
never grant or advance high-water, and persisted future proofs are denied. Stale reports cannot
resurrect a grant; equal timestamps revoke fail-closed; raw zero/negative `sentAt` revokes without
becoming `now` or erasing high-water.
This is mirrored local state in SafeFrameParentKit, not a new wire field. Free text also requires an
active incident. New builds announce the cap by default; older/unknown children stay blocked. At most
100 messages per incident. No lockscreen preview. Resolve stops chat.

**Resolve.** The child that **created** the incident marks it `RESOLVED` (idempotent): the receiver
requires `incident.createdBy == ` the authenticated envelope sender, exactly like
`sos_primary_accept` (4.0.2) — another child in a legacy shared-key family, or a forged resolve,
cannot end someone's incident. Location and chat stop being accepted, and since 4.0.3 the receiver
and the creator erase the incident's stored chat at once. Resolved incidents are pruned after 24 hours (`SosRules.resolvedRetentionMs`) — short
post-resolution retention, never indefinite location/chat history. At most 20 incidents kept.

**Display names.** The optional `alias` is a cleaned display name (trimmed, single spaces, no
control chars, at most 30 chars; blank → absent). It is never relay plaintext — the relay sees only
the encrypted envelope.

**Ordering.** Events order explicitly by `(atMillis, id)`: a later timestamp wins, ties break by
id. A timestamp more than 5 minutes ahead of the receiver's clock is clamped to the receive time.

**Mixed versions.** An older parent app ignores every `sos_*` type and still shows the legacy SOS
`signal`. A newer parent with an older child sees the legacy signal only. Both new: the full
shared-incident flow works; free text only when the **child** announced `sos2_free_text`. New
builds announce it by default; an older child without the announcement keeps free text disabled.

**4.0.2 receiver guards (no wire-body change).** `sos_incident` is adopted by **parent** receivers
only — a second child in a legacy shared-key family must not adopt another child's incident; the
creating child's own incident is applied on the send path (authenticated local echo), never via
the receive path. A `sos_chat` whose authenticated sender role is CHILD is accepted only into the
incident that sender created (`createdBy == sender`); parent senders are unchanged. The legacy SOS
`signal` body has carried `lat`/`lon`/`accuracy`/`speed`/`locAt` since 2.10.1: since 4.0.2 the
receiver parses and validates them onto the signal itself (never over the current location), so
the SOS map can focus the signal's own persisted fix — an old SOS fix can never overwrite a newer
current location. Out-of-order delivery, backlog, replay/dedup and process restart are covered by
the Android tests (`Sos2ProtocolFixesTest`).

## 11. Dispatcher demo messages (4.1.0)

**DEMO ONLY.** The "dispatcher" is **not a real emergency service** — the system simulates it for
a competition demo. A dispatcher web dashboard sees the family's SOS incidents and can chat with
the family through the app. No real police, ambulance or fire department is involved.

**Relay forwarding decision: virtual member with `DISPATCHER` role.** The dispatcher registers a
device identity on the relay and is added to the family as a member with role `DISPATCHER`
(`POST /families/:id/dispatcher`, callable by any PARENT member; one dispatcher per family). It
then posts E2E-encrypted envelopes through the ordinary `POST /families/:id/messages` endpoint.
The relay forwards them exactly like any other member's mail — it still sees only ciphertext, and
the apps accept the messages because the sender is in the member list and the role row says
`DISPATCHER`. The alternative (a separate `dispatcher_messages` table the apps would poll) was
rejected: it would need a new table, new store methods, a new polling endpoint and app-side sync
changes, while the virtual-member approach reuses the entire existing sync path unchanged. The
`Role` type was extended additively: `'PARENT' | 'CHILD' | 'DISPATCHER'`.

**Wire types** (all E2E-encrypted, additive, older clients ignore them safely; shared vectors:
`docs/test-vectors/dispatcher.json`; mirrored in Android `core/family-rules/DispatcherModels.kt`
and SafeFrameParentKit `DispatcherModels.swift`):

| Type | Direction | Body |
| --- | --- | --- |
| `dispatcher_chat` | both | `{"id": uuid, "incidentId": uuid, "senderName": string (≤40), "senderRole": "DISPATCHER"\|"PARENT"\|"CHILD", "message": string (≤280), "atMillis": ms}` |
| `dispatcher_status` | dispatcher → family | `{"incidentId": uuid, "status": "received"\|"units_dispatched"\|"on_scene"\|"resolved", "message"?: string (≤120), "estimatedArrivalMin"?: 0..180, "atMillis": ms}` |
| `witness_report_alert` | dispatcher → family | `{"incidentId": uuid, "reportId": string, "hasPhoto": bool, "description"?: string (≤200), "lat"?: number, "lon"?: number, "atMillis": ms}` |

**Sender-role enforcement.** The sender's role comes from the authenticated relay member row
(`Incoming.senderRole`), never from the message body. Dispatcher types **fail closed** on a
null/unknown role: `dispatcher_chat` accepts `DISPATCHER`, `PARENT` and `CHILD` (the family
replies); `dispatcher_status` and `witness_report_alert` are `DISPATCHER`-only. Enforced in
`DispatcherRules.senderRoleAllowed` on both platforms.

**State.** Both platforms keep the dispatcher data in their family state: `dispatcherChat`
(message list, deduplicated by id, capped at 100), `dispatcherStatuses` (latest status per
incident id, newest wins), `witnessReports` (deduplicated by reportId, newest first, capped at
50). Since 4.1.0 (Android) / iOS parent 4.1.0 the apps show it: the parent's band on the SOS card
and "Ma", the child's dispatcher card, and the chat composer on both.

**No units (owner's decision 2026-12-21).** The dashboard no longer sends or simulates police or
ambulance units, so a dispatcher sends only `received` and `resolved`. `units_dispatched` and
`on_scene` stay valid on the wire (older relays) and the apps show them as "received"; the apps
show two steps, Beérkezett → Lezárva (`docs/test-vectors/dispatcher.json` `statusDisplay`).

**Family reply.** `FamilyActions.dispatcherChatReply` (Android) / `ParentReducer.dispatcherChatReply`
(iOS) lets the family answer the dispatcher through the ordinary send path — the relay delivers
the reply to every other member including the dispatcher.

## 11a. Inviting the dispatcher into a family (4.1.0, relay 1.20.0)

> Superseded by §12 for apps from 4.3.0; kept for older ones.

**DEMO ONLY.** The dispatcher is a simulated service. A parent invites it explicitly, per child
(= per family), and can remove it at any time; nothing happens automatically.

**Invite.** The dispatcher has its own device identity (§1, x25519 + ed25519, registered on the
relay with `POST /devices` under a platform value the relay accepts, no push token). The dashboard creates a single-use invite (15 min) and shows it
as a QR code and a link:

```
safeframe://dispatcher?u=<b64u(base URL)>&d=<dispatcher deviceId>&k=<dispatcher x25519 public>
                       &i=<inviteId, b64u 16–64 bytes>&s=<inviteSecret, b64u 16–64 bytes>&e=<expiresAt ms>
```

**Parent app (Android parent, iOS parent):**

1. Parse the link; refuse when `e` has passed, `u` is not `https://` (except `http://localhost`,
   `http://127.0.0.1`, `http://10.0.2.2` in debug builds), or any field is missing.
2. With several children, the parent picks one. A confirmation sheet says what the dispatcher will
   see: the SOS location and the dispatcher chat of that child, for as long as it stays invited.
3. `shared = X25519(parent x25519 private, k)`;
   `dispatcherKey = HKDF-SHA256(shared, salt = UTF-8(inviteId), info = "safeframe/dispatcher/v1", 32)`.
4. `wrappedFamilyKey` = a §4 envelope with `familyId = "dispatcher"`, `sender = parent deviceId`,
   `id = inviteId`, `ts = now`, key `dispatcherKey`, plaintext the raw 32 family-key bytes.
5. Relay: `POST /families/:familyId/dispatcher {"deviceId": d}` (signed by the parent). Since relay
   1.20.0 the dispatcher member starts at the family's current cursor (like confirm/restore), so it
   can never fetch mail from before the invite.
   Since relay 1.22.0 only the relay's own approved dispatcher device is accepted
   (`403 dispatcher_not_approved`, `404 dispatcher_disabled` when there is none).
   `409 dispatcher_exists` → the app offers to remove the existing dispatcher first.
6. Dispatcher: `POST <u>/api/dispatcher/bridge/join` (plain JSON, no relay signature):
   `{"inviteId", "inviteSecret", "familyId", "parentDeviceId", "parentX25519", "childName" (≤ 40,
   may be "A gyerek"), "wrappedFamilyKey"}` → `201 {"ok": true, "dispatcherName": string}`.
   On a failure the app removes the dispatcher member again (`DELETE /families/:id/dispatcher`).

**Dispatcher side.** The join is accepted only when the invite exists, is unused and unexpired and
the secret matches (constant-time); the relay lists the dispatcher device as a `DISPATCHER` member
of `familyId` and `parentDeviceId` as a `PARENT` member whose x25519 key equals `parentX25519`.
The bridge then unwraps the family key, keeps it sealed at rest with a server secret, and reads
the family mailbox like any member. `not_member` / `unknown_device` on a later poll → the bridge
deletes the key and stops for that family.

**Removing.** Settings → the child → "Diszpécser eltávolítása" → `DELETE /families/:id/dispatcher`.
The family key is not rotated (demo scope; documented residual risk: a removed dispatcher that kept
the key could still read old ciphertext it already fetched — it cannot fetch new mail).

**What the bridge reads and sends.** It reads only the child's SOS messages (legacy SOS `signal` +
`location`, `sos_incident`, `sos_resolve`) and `dispatcher_chat` replies; everything else is ignored
and never stored. It sends `dispatcher_status` (on every status change, plus an ETA update at most
every 30 s when the ETA moved by at least 1 minute), `dispatcher_chat` and `witness_report_alert`
(§11). The incident id in those messages is the SOS 2.0 incident id when there is one, or the
§11b request id. Since 2026-12-21 it also reads the child's `dispatcher_request` (§11b) and sends no
ETA updates (no units).

**Implementation notes (bridge, docs/DISPATCHER_BRIDGE.md).** Join errors: `400 invalid_request`,
`403 invalid_invite` (unknown id or wrong secret, deliberately the same), `409 invite_used`,
`410 invite_expired`, `403 dispatcher_not_member`, `403 parent_not_member`, `403 parent_key_mismatch`,
`400 bad_wrapped_key` (header not `familyId="dispatcher"`, `id=inviteId`, `sender=parentDeviceId`, or
not 32 bytes), `502 relay_unavailable`, `404 bridge_disabled`. On a successful join the bridge skips
and acks the mailbox history from before the invite (the relay adds the dispatcher with
`ackCursor 0`). The dashboard can also remove the dispatcher: the bridge leaves the family itself
(`DELETE /families/:id/members/<its deviceId>`) and deletes the key. The SOS correlation rule (5-min
window, 10 s hold for a legacy SOS awaiting its `sos_incident`) is in docs/DISPATCHER_BRIDGE.md.

Vectors: `docs/test-vectors/dispatcher-invite.json` (link, shared secret, `dispatcherKey`,
`wrappedFamilyKey`, join body). Android parent implemented §11a from 4.1.0 to 4.2.0
(`core/crypto-and-sync/DispatcherInviteProtocol.kt`, checked against the same vectors).

## 11b. The child appears on the dispatcher's map (4.1.0, relay 1.20.0)

> Removed from the apps in 4.3.0 (§12).

**DEMO ONLY.** A quiet request, **not an SOS**: no alarm on the parents' phones, no `signal`.
The child's app offers "Megjelenés a diszpécser térképén" only when the family has a `DISPATCHER`
member (the relay member list of the last sync), i.e. a parent invited the dispatcher (§11a).

| Type | Direction | Body |
| --- | --- | --- |
| `dispatcher_request` | child → family + dispatcher | `{"id": uuid, "active": true, "at": ms, "lat"?: number, "lon"?: number, "accuracy"?: number, "locAt"?: ms}` opens; `{"id": uuid, "active": false, "at": ms}` ends it |

- **Sender role:** `CHILD` only (relay member row, fail closed). Only the device that opened the
  request may end it (the bridge and both apps compare the authenticated envelope sender).
- **Position:** the freshest fix is embedded and also sent first as an ordinary `location`; the
  dispatcher follows the child's later `location` messages for every open request. An invalid
  position is dropped, never the request.
- **Incident id:** `id` is the dispatcher incident id, so `dispatcher_status` and `dispatcher_chat`
  for it attach to the request on every phone. The bridge never correlates a request with a
  legacy SOS (§11a window); the dashboard stores it with severity `REQUEST`.
- **Retention:** at most 20 requests per family; ended ones are dropped after 24 h.
- **Contract:** `dispatcher_request` is `CHILD_TO_PARENT` in the wire contract
  (`docs/test-vectors/migration4.json`); a child receiver ignores it.

Vectors: `docs/test-vectors/dispatcher.json` (`senderRoleEnforcement`, `dispatcherRequest`).

## 12. Dispatcher cases (relay 1.23.0, apps 4.3.0)

**DEMO ONLY**, like §11. Replaces the invite of §11a and the request of §11b: the parent flips a switch,
nobody scans a QR code, and the family key never leaves the family. Older apps keep using §11 until the
relay stops accepting it.

**The dispatcher's key is built into the apps** (device id + x25519 public key). `GET /families/:id` also
returns `dispatcher: {available, sharing, deviceId, x25519Public}`; an app only *compares* it. If it
differs from the built-in one, the app shows that an update is needed and opens no case. It never uses a
key that came over the network.

**The switch.** `PUT /families/:id/dispatcher/sharing {"enabled": bool}`, signed by a PARENT, per child
(= per family), off by default. The child's phone reads `sharing` on its ordinary sync and shows it.
Turning it on removes a §11a dispatcher member. Turning it off deletes the dispatcher's keys to this
family's open cases at once. A child app that can open cases announces the cap `dispatcher_case`; without
it the parent app must say that the child's phone needs an update, not that the switch works.

**Opening.** On an SOS the child first sends everything of §10 unchanged, then, if `sharing` is on:

1. `caseId` = the `sos_incident` id; `caseKey` = 32 random bytes. The `sos_incident` body gains the optional
   `caseKey` (base64url), so the parents can read and write in the case. Older parents ignore it.
2. `shared = X25519(child x25519 private, dispatcher x25519 public)`,
   `wrapKey = HKDF-SHA256(shared, salt = UTF-8(caseId), info = "safeframe/dispatcher-case/v1", 32)`.
3. `wrappedKey` = a §4 envelope with `familyId = "dispatcher-case"`, `sender` = child device id,
   `id = caseId`, key `wrapKey`, plaintext the raw 32 bytes.
4. `POST /families/:id/dispatcher/cases {"caseId", "dispatcher": <built-in device id>, "wrappedKey",
   "opening"}`, where `opening` is a `case_open` sealed with `caseKey`. `201`, or `200 {"duplicate": true}`
   for a retry. Without a position the case opens anyway; the position follows as `case_location`.

The dispatcher's answer to an SOS must never delay or block the SOS to the parents.

**Messages.** All are §4 envelopes with the real `familyId` and sender, sealed with `caseKey`.
Family → dispatcher goes to `POST /families/:id/dispatcher/cases/:caseId/messages`; dispatcher → family
arrives in the ordinary family mailbox. An app that cannot open an envelope with the family key tries the
keys of its cases; older apps skip it. A message counts as the dispatcher's **only** when the envelope's
`sender` is the built-in dispatcher device id (the relay lets nobody else use it).

| Type | Direction | Body |
| --- | --- | --- |
| `case_open` | child → dispatcher | `{"incidentId", "createdAt": ms, "childName"?: ≤40, "lat"?, "lon"?, "accuracy"?, "locAt"?: ms}` |
| `case_location` | child → dispatcher | `{"incidentId", "lat", "lon", "accuracy"?, "at": ms}` |
| `case_end` | child → dispatcher | `{"incidentId", "at": ms}` |
| `case_chat` | all | `{"id": uuid, "incidentId", "senderName": ≤40, "message": ≤280, "atMillis": ms}`; a family member's message is also put into the family mailbox for the others |
| `case_status` | dispatcher → family | `{"incidentId", "status": "received"\|"taken"\|"closed", "atMillis": ms, "organization"?: ≤40, "reason"?, "note"?: ≤120}` |
| `case_witness` | dispatcher → family | the body of `witness_report_alert` (§11) |

`reason` is `SAFE`, `FALSE_ALARM`, `HANDED_OVER` or `UNREACHABLE`. `received` after `taken` means the
organization handed the case back.

**Ending.** The child's end of its SOS (`sos_resolve`) also sends `case_end`: the position stops, the
dispatcher sees "a gyerek lezárta", and **the case stays open** until the dispatcher closes it, because
someone may have forced the child. The dispatcher's `closed` does not end the family's SOS; the child's
app offers to close it with one tap. After `closed` the relay deletes the case key.

**Errors.** `404 dispatcher_disabled`, `403 sharing_off`, `403 not_child`, `403 not_parent`,
`403 not_case_creator`, `409 dispatcher_changed` (the app is too old), `409 case_conflict`,
`400 bad_case_key`, `400 bad_case_message`, `429 too_many_cases` (10 open per family), `404 unknown_case`,
`409 case_ended` (no position after the child's end), `409 case_closed`. The last two are final: do not retry.

**Not hidden from the dispatcher's server:** the content of the case (name, position, chat), in plaintext,
for 30 days after its last change.

**On the phones** (Android 4.3.0: `core/crypto-and-sync/DispatcherCaseProtocol.kt`,
`core/family-rules/DispatcherCaseModels.kt`). A case key opens `case_chat`, `case_status` and `case_witness` whose
`incidentId` is that case, and nothing else. After the child ended the SOS, the child's phone shows, stores and
announces nothing more about the case; parents still see it. Finished cases and their keys are deleted after a day.

Vectors: `docs/test-vectors/dispatcher-cases.json` (generated by
`SafeFrame-Backend/scripts/generate-dispatcher-case-vectors.ts`).

# PLATFORM 4 — Device migration / recovery foundation

Status: **foundation only** (branch `4.0`). Pure, deterministic validation logic on both platforms,
shared vectors, no UI, no relay changes, no key transfer yet. This document states what exists,
what is deliberately absent, and what remains.

- Android: `SafeFrame-Android/core/crypto-and-sync/DeviceMigrationQrAndRecovery.kt`
  (package `com.childsafety.engine.core.sync`)
- iOS: `SafeFrame-iOS-Parent/SafeFrameParentKit/code/Sync/DeviceMigrationQrAndRecovery.swift`
- Tests: `core/tests/DeviceMigrationTest.kt`, `SafeFrameParentKit/tests/DeviceMigrationTests.swift`
- Vectors: `docs/test-vectors/migration4.json` (both suites read the same file)

## 1. Migration QR — `safeframe://migrate?v=1&fid=…&cid=…&exp=…&tid=…`

A migration QR is a **public ticket**, not a credential. It names who the migration is for and
when the ticket stops being usable; no key material of any kind travels in it.

| Field | Rule |
|---|---|
| `v` | exactly `1`; anything else (missing, non-numeric, other number) → `UNSUPPORTED_VERSION` / `MISSING_FIELD` |
| `fid` | family id, `f_` + 1–32 chars of `[A-Za-z0-9_-]` (the 2.18.0 several-children shape, e.g. `f_anna`) |
| `cid` | child id = the child's device id, 22 base64url chars (the shape `WireCrypto.deviceId` produces) |
| `exp` | ASCII digits, ms epoch; must satisfy `now < exp ≤ now + 24 h` (`MAX_TICKET_TTL_MS`), else `EXPIRED` / `EXPIRY_TOO_FAR` |
| `tid` | random public ticket nonce, 16 bytes base64url (22 chars), `MigrationQr.newTicketId()` |

Validation order (both platforms identical, vector-tested): URI shape → secret-parameter denylist →
version → required fields present → field formats → expiry window → optional scope binding.

- **Unknown extra query parameters are tolerated** (additive senders), *except* secret-shaped names.
- **Secret denylist** (case-insensitive): `k, key, sk, pk, ck, p, pin, pinkey, secret, token, pw,
  password, familykey, ikm, seed` → `SECRET_FIELD_PRESENT`. The pairing QR legitimately carries
  `k`/`p` (docs/PAIRING_PROTOCOL.md §3a); the migrate QR must never carry anything like them, so
  their presence is refused outright instead of silently ignored.
- **Scoping**: `MigrationScope(familyId, childId)` binds a ticket to one family/child;
  `MigrationQr.parse(uri, nowMs, expectedScope)` returns `SCOPE_MISMATCH` for any other scope.
  A ticket for another child in the same family is refused.
- **Parser parity**: the Swift parser enforces Java-`URI`-strict percent-encoding by hand
  (Foundation's `URLComponents` silently repairs `%zz` → `%25zz`; Java rejects it), decodes `+`
  as a space like `URLDecoder`, and rejects query pairs without `=`. Both sides return the same
  error for every vector case.

## 2. Recovery code — format and normalization only

`MigrationRecoveryCode`: **16 Crockford base32 characters (80 bits)**, displayed as
`XXXX-XXXX-XXXX-XXXX`.

- Deliberately a **different length from the 12-character Google-restore code** (`FamilyBackup`),
  so the two can never be typed into each other's flow; a 12-char code does not normalize here.
- Same family typing tolerance as the restore code: lower case, spaces, dashes, `O`→`0`,
  `I`/`L`→`1`. `normalize` returns null (Kotlin) / nil (Swift) for anything else;
  `validate` maps that to `BAD_CODE_FORMAT`.
- `newCode()` uses `WireCrypto.randomBytes(16)`; 256 is a multiple of 32, so the byte→character
  map is uniform. `fromBytes` is the deterministic mapping used by the vectors.
- **No key derivation here.** What the code authorizes is defined with the relay flow later and
  must reuse the existing crypto (pairing `Pairing.wrap` / `FamilyBackup`); this foundation
  invents no new encryption protocol and weakens no pairing/PIN rule.

## 3. Expiry and attempt limits — `MigrationAttemptGuard`

Pure state in, state out (no clocks or threads inside):

| Constant | Value | Meaning |
|---|---|---|
| `CODE_TTL_MS` | 30 min | entry window from issue; after it → `CODE_EXPIRED` |
| `FAILURE_DELAY_MS` | 30 s | lockout after each wrong attempt → `LOCKED` |
| `MAX_ATTEMPTS` | 5 | wrong attempts that burn the code for its window → `TOO_MANY_ATTEMPTS` |

`check(state, nowMs)` evaluates in order: `CODE_EXPIRED` → `LOCKED` → `TOO_MANY_ATTEMPTS` → null
(attempt allowed). `recordFailure(state, nowMs)` increments failures and starts a fresh lockout.
A new code starts a fresh `State`. The order means an expired window beats a lockout, and a
lockout beats a burned code — all vector-tested on both platforms.

## 4. Error states and numeric-only diagnostics

`MigrationError` (12 cases) carries a **stable numeric `code`** (1001–1012, fixed in
`migration4.json`). Logs and diagnostic payloads carry the **number only** — never the QR, the
family/child id, the code, or free text. The same rule applies to the wire contract
(docs/PLATFORM_4_WIRE_CONTRACT.md §5).

## 5. Security notes

- No private keys, family keys, PIN secrets or recovery codes in the QR — enforced by the
  denylist, not just by convention.
- No secrets in logs: diagnostics are numeric codes only.
- Fail-closed: every invalid input maps to one clear error; nothing is partially accepted.
- Existing crypto is untouched; nothing here weakens pairing, PIN or backup rules.
- Server-side rate limiting for any future relay endpoint is **not** in this foundation — the
  attempt guard is client-side pure logic only.

## 6. Remaining work (honest list)

1. **Key transfer protocol** — how a validated ticket + recovery code actually moves the family
   key to the new phone (must reuse `Pairing`/`FamilyBackup` crypto; relay endpoints needed).
2. **Relay support** — ticket issuance/validation endpoints, server-side attempt limiting.
3. **UI integration** — child "migrate to new phone" screen, parent/new-phone scan + code entry
   screens, Hungarian strings, navigation.
4. **Wire messages** for the flow itself (e.g. `migration_request`/`migration_answer`) — must be
   registered per docs/PLATFORM_4_WIRE_CONTRACT.md on both platforms + vectors.
5. **Localization and accessibility** of every new screen.
6. **End-to-end tests** on real phones once the flow exists; no physical-device claims are made here.

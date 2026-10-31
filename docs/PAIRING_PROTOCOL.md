# SafeFrame pairing & wire protocol (v1)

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

## 3. Pairing

```
child phone                          relay                              parent phone
1. POST /pairing ─────────────────▶ session {sid, code(6), exp=10 min}
   show QR safeframe://pair?sid=…&k=<child x25519>&c=<code>   + the 6 digits
                                                         ◀──────────── 2. scan QR (or type code)
                                                                          POST /pairing/:sid/claim
                                                                          {code, wrappedFamilyKey?, familyId?}
                                     verifies code (5 tries max), stores parent keys
3. GET /pairing/:sid (poll / push) ─▶ {parent x25519, parent ed25519, wrappedFamilyKey}
   both sides: shared = X25519(own, peer)
               pairKey = HKDF(shared, salt=UTF-8(sid), info="safeframe/pair/v1", 32)
               sas     = HKDF(shared, salt=UTF-8(sid), info="safeframe/sas/v1", 3) → 4 emoji
4. parent reads its 4 emoji aloud, child phone shows its 4 emoji → parent taps "Egyezik"
   on the child's phone, then enters the **parent PIN** there
5. POST /pairing/:sid/confirm ──────▶ child joins family, session deleted (single use)
```

- **Code**: 6 random digits; the session dies after 5 wrong attempts or 10 minutes. Claimed once.
- **QR key check**: the parent verifies that the `k` in the QR equals the child x25519 key the
  server returned; a mismatch aborts.
- **Family key**: if the parent already belongs to a family it sends that `familyId` and its
  family key wrapped as an envelope (see §4) with `pairKey`; otherwise it generates a new
  32-byte family key and the server creates the family on claim. A child that already belongs to
  another family must unpair first.
- **SAS emoji**: the 24 SAS bits are split into four 6-bit indices into the 64-entry list below.
  A man in the middle would have to make two independent X25519 results collide in 24 bits on
  the first try.
- **Multiple parents / children**: every additional device pairs with any existing parent the
  same way and receives the same family key.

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

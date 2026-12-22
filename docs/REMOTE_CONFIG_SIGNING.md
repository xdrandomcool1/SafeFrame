# Signed remote config — PROPOSAL

> **Status: PROPOSAL.** No code changed for signing itself. What *is* implemented and tested
> (relay, `src/releases/remote-config.ts`): content-hash (SHA-256) cache invalidation instead of
> mtime, and a JSON-Lines audit log (`config-audit.log` next to `config.json`) recording every
> observed change with timestamp, old hash, new hash and the fields that moved. This document
> proposes the follow-up that also **authenticates** the writer.

## Threat model

`config.json` in the releases directory tunes the detector on every phone (`GET /app/android/config`).
Today its only write path is the operator's SSH. That means:

- **A compromised relay can push arbitrary tuning** to every phone within an hour. The app
  re-clamps every value (`DetectionTuning.clamped`) and the per-class thresholds are never remote,
  so the protection cannot be switched off — but an attacker can still degrade it (raise
  `confirmMargin`, lower `minSkin` within clamps, disable the grid scheduler, set
  `"holdMaxMs": 0`).
- **No attribution.** The audit log now records *what* changed and *when the relay saw it*, but
  not *who* changed it — SSH writes bypass the relay entirely.
- **Stale-config serving is fixed** (hash-based cache + ETag), but a same-mtime swap was previously
  invisible to both the cache and any operator review.

## Proposal: operator-signed config

### Format

Keep `config.json` exactly as it is (schema unchanged, older relays and apps keep working) and add
a detached signature sidecar:

```
config.json        # unchanged: the tuning values (+ optional _comment)
config.json.sig    # JSON: { "alg": "ed25519", "keyId": "ops-2027", "sig": "<base64url>" }
```

The signature covers the **exact bytes** of `config.json` (Ed25519 over the raw file, not a
re-serialization — the relay serves the file as-is and the app verifies what it received).

### Relay side

- `GET /app/android/config` serves the config only when `config.json.sig` exists and verifies
  against the configured operator public key(s); otherwise 404 `no_config` (fail closed) — or,
  during a migration window, serves it with a `config-unsigned: 1` header so the rollout can be
  observed before enforcement.
- The relay **never holds the private key**. Verification only needs the public key, configured
  next to the releases directory (env var or a `config-pubkey.json` the operator deploy step
  writes). Multiple `keyId`s allow rotation: the relay trusts a *set* of public keys, the sign
  tool picks one.
- The audit log keeps recording hash transitions; a verified signature adds *who* (keyId) to each
  entry.

### App side (Android; iOS parent does not consume this config)

- Ship the operator public key(s) **pinned in the app** (like the APK signing certificate is
  effectively pinned by `AppUpdater.signedLikeMe`). A compromised relay then cannot substitute
  its own key.
- Verify `config.json.sig` over the received bytes before applying anything; on failure, keep the
  last known-good config (or the built-in defaults) and never apply the unsigned one.
- Keep the existing clamps (`DetectionTuning.clamped`) as defense in depth — signing proves
  *who*, clamps bound *what*.
- Older apps that cannot verify simply ignore the sidecar (they behave as today); enforcement on
  the relay is what protects them during the migration window.

### Operator workflow

```
$EDITOR releases/config.json
safeframe-sign config.json --key ops-2027   # writes config.json.sig, appends an audit line
scp releases/config.json releases/config.json.sig relay:…/releases/
```

The sign tool should refuse to sign a config that fails `remoteConfigSchema` (the same zod schema
the relay uses), so an invalid config never reaches phones signed-and-valid.

### Rollout plan

1. Relay: serve + log signatures, enforce nothing yet (observe `config-unsigned` hits).
2. App: add verification behind the existing hourly fetch; ship in a normal release.
3. Relay: enforce (404 unsigned) once the fleet is mostly on verifying apps; the app-side
   last-known-good fallback covers the rest.
4. Retire SSH editing of `config.json` in favour of the sign tool + an admin API (which would also
   give write-time audit entries with the caller's identity, closing the attribution gap for good).

## Non-goals

- No change to the wire protocol or to any message body.
- No per-phone config: the signature authenticates the operator, not the recipient.
- The app's clamps stay the final word on values; signing does not raise any limit.

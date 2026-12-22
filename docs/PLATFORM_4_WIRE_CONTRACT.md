# PLATFORM 4 — Shared wire contract rules

Status: **foundation only** (branch `4.0`). Pure rules and shared vocabulary for additive wire
messages, implemented identically on both platforms and vector-tested. Not yet wired into the sync
path; changes no existing behaviour.

- Android: `SafeFrame-Android/core/crypto-and-sync/PlatformContractWireRules.kt`
  (`PlatformWireContract`, package `com.childsafety.engine.core.sync`)
- iOS: `SafeFrame-iOS-Parent/SafeFrameParentKit/code/Wire/PlatformContractWireRules.swift`
- Tests: `core/tests/PlatformContractTest.kt`, `SafeFrameParentKit/tests/PlatformContractTests.swift`
- Vectors: `docs/test-vectors/migration4.json` → `"wireContract"` (both suites read the same file)

## 1. Additive-only rule

- A new message type is **added** to `KNOWN_TYPES` / `knownTypes` on **both** platforms with its
  direction, and to the shared vectors — as part of the change that introduces it.
- Senders never rename, remove or repurpose an existing type; receivers never reject a well-formed
  unknown type.
- New body fields are always **optional**. Adding a *required* field to an existing type is a
  breaking change and is not allowed.
- Any body change still goes to both `FamilyMessageBuilders.kt` and SafeFrameParentKit with
  `docs/test-vectors/remote-control.json` (AGENTS.md rule 10) — this contract adds the registry
  and tolerance rules on top, it does not replace that process.

## 2. Unknown-type tolerance

`classifyType(type)` → `KNOWN` / `UNKNOWN_TOLERATED` / `INVALID`:

- `INVALID`: null, empty, over 64 chars, or contains control characters → rejected
  (`REJECT_INVALID_TYPE`).
- `UNKNOWN_TOLERATED`: well-formed but not in the registry (a newer sender) → **ignored, never
  applied, never an error** (`IGNORE_UNKNOWN_TYPE`). A newer sender never breaks an older receiver.
- Type names are case-sensitive (`TIME_REQUEST` is unknown, not `time_request`).

## 3. Role validation

Every known type has one `Direction`: `CHILD_TO_PARENT`, `PARENT_TO_CHILD`, or `BOTH`.
`decide(type, receiverRole)` is **receiver-side**: a `PARENT` receiver applies `CHILD_TO_PARENT`
and `BOTH` types, a `CHILD` receiver applies `PARENT_TO_CHILD` and `BOTH`; anything else →
`IGNORE_WRONG_DIRECTION` (known type, wrong direction) — ignored, never applied. Fail-closed:
null/invalid types are rejected and unknown types ignored; neither is ever `APPLY`.

The registry covers all 27 `WireMessage` types: the 17 legacy ones plus the seven SOS 2.0 types
(docs/PAIRING_PROTOCOL.md §10, vectors `docs/test-vectors/sos2.json`) plus the three dispatcher
demo types (docs/PAIRING_PROTOCOL.md §11, vectors `docs/test-vectors/dispatcher.json`):

| Type | Direction (receiver-side) | Why |
|---|---|---|
| `sos_incident` | `CHILD_TO_PARENT` | child creates; parents receive. A child receiver is unreachable (one child per family; senders child-only) |
| `sos_resolve` | `CHILD_TO_PARENT` | same argument as `sos_incident` |
| `sos_response` | `BOTH` | parent → family: **every** receiver role applies it (shared incident state across parents); senders are parent-only |
| `sos_primary` | `BOTH` | same receiver-side rule as `sos_response`. **Claim-only (4.0 hardening):** the SOS parser rejects any `supersedesId` and a claim never becomes ACCEPTED from `sos_primary` |
| `sos_primary_accept` | `CHILD_TO_PARENT` | the creating child applies its own accept locally; parents receive it on the wire (receiver checks: incident active, `createdBy == sender`, claim PENDING). This is the **only** acceptance path |
| `sos_location` | `PARENT_TO_CHILD` | Kotlin receiver guard is `role == CHILD`; the parent-only iOS app has no `sos_location` case and ignores them |
| `sos_chat` | `BOTH` | both roles send and both roles apply |
| `dispatcher_chat` | `BOTH` | dispatcher demo (§11): dispatcher ↔ family chat; every receiver role applies it; senders are DISPATCHER/PARENT/CHILD per `DispatcherRules.senderRoleAllowed` |
| `dispatcher_status` | `BOTH` | dispatcher demo (§11): dispatcher → family status update; every receiver role applies it; senders are DISPATCHER-only |
| `witness_report_alert` | `BOTH` | dispatcher demo (§11): dispatcher → family witness report alert; every receiver role applies it; senders are DISPATCHER-only |

**Sender-side enforcement is separate and deliberately not modeled here.** The fail-closed sender
checks live in `SosRules.senderRoleAllowedForSosType` (Kotlin `core/family-rules/SosIncidentModels.kt`
= Swift `SosIncidentModels.swift`), enforced in `FamilyMessageBuilders.kt` / `ParentReducer` from
the authenticated relay member row (`Incoming.senderRole`, never the body): `sos_incident`/
`sos_resolve`/`sos_primary_accept` require a CHILD sender, `sos_response`/`sos_primary`/
`sos_location` require PARENT, `sos_chat` accepts both known roles, and a null/unknown role is
rejected for all new SOS types (vectors: `docs/test-vectors/sos2.json` → `senderRoleEnforcement`).
`sos_primary` is claim-only: `SosRules.parsePrimaryClaim` rejects any `supersedesId`, claims stay
PENDING, and only the child's `sos_primary_accept` (`SosRules.acceptClaim`) marks a claim ACCEPTED
— a parent handoff/takeover can never produce ACCEPTED. `BOTH` on `sos_response`/`sos_primary`
therefore describes **receivers only** — it must never be read as "a child may send them". This
contract does not weaken those checks; anyone wiring `decide` into a sync path must keep the
sender check in front of it.

## 4. Additive body validation

`BODY_RULES` / `bodyRules` lists the **required** fields of the types this foundation checks
(`time_request`, `pause_request`, `time_answer`, `pause_answer`, `checkin`, `signal`, and the seven
SOS 2.0 types), as `FamilyMessageBuilders.kt` / `WireCodec` build them today (optional keys like
`note`, `reason`, `place`, and the SOS `alias` are deliberately not required; the SOS `supersedesId`
handoff key is rejected by the SOS parser itself — claim-only hardening — so it is neither required
nor meaningful here). `validateBody(type, body)`:

- unknown or unlisted types → no violations (tolerated, never applied);
- known types → `MISSING_FIELD` / `BAD_FIELD_KIND` per required field;
- **unknown extra keys are always tolerated** — a newer sender never breaks an older receiver.

Field kinds: `STRING`, `NUMBER`, `BOOLEAN`, `OBJECT`, `ARRAY`. Number/boolean discrimination uses
the same `JSONBody` helpers on Swift (NSNumber vs CFBoolean on Apple, native types on Linux) and
org.json types on Kotlin, so both platforms classify identically.

## 5. Numeric-only diagnostics

Logs and diagnostic payloads carry **stable numeric codes only** — never message types, bodies,
family ids, child ids or free text (a type name or body key could leak family vocabulary into
logs):

| Code | Meaning |
|---|---|
| 2001 | invalid type rejected |
| 2002 | unknown type ignored |
| 2003 | wrong direction ignored |
| 2004 | required field missing |
| 2005 | field has wrong kind |

Migration errors use their own range 1001–1012 (`MigrationError.code`, docs/PLATFORM_4_MIGRATION.md
§4). `diagnosticCode(decision)` returns null for `APPLY` (nothing to report).

## 6. Kotlin/Swift parity rules

1. Same names, same semantics, same numeric codes on both platforms; raw value strings
   (`"MALFORMED_QR"`, `"CHILD_TO_PARENT"`, …) are the shared vocabulary the vectors compare.
2. Every rule is vector-tested on **both** sides against `docs/test-vectors/migration4.json`;
   changing a rule means changing the vectors and both implementations together.
3. Parser/validator strictness must match exactly (e.g. the migration QR parser enforces
   Java-`URI`-strict percent-encoding on Swift because Foundation repairs it silently).
4. ASCII-only identifier sets are enforced with explicit scalar sets on Swift
   (`Character.isLetter` would accept non-ASCII letters the Kotlin regexes reject).

## 7. Checklist for adding a new message type

1. Add the constant to `WireMessage` on both platforms (existing process).
2. Add it to `KNOWN_TYPES` / `knownTypes` with its direction, on both platforms.
3. Add it to `"knownTypes"` in `docs/test-vectors/migration4.json` (and role/body cases if it has
   required body fields → `BODY_RULES` on both platforms).
4. Mirror any body builder/parser change in `FamilyMessageBuilders.kt` ↔ SafeFrameParentKit with
   `docs/test-vectors/remote-control.json` (AGENTS.md rule 10).
5. Run both contract suites: `:core:test --tests com.childsafety.engine.PlatformContractTest`
   and `swift test --filter PlatformContractTests`.

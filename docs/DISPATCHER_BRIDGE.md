# Dispatcher bridge (DEMO)

> **Old way, kept for apps before 4.3.0.** Since relay 1.23.0 the child's phone opens a case itself, with a
> key of its own and without the family key: docs/PAIRING_PROTOCOL.md §12, code `src/dispatcher/cases.ts`.
> The bridge's device identity is also the dispatcher's key there.

**DEMO ONLY.** The "dispatcher" is a simulation for a competition demo. No real police, ambulance
or fire service is contacted. Protocol: [PAIRING_PROTOCOL.md](PAIRING_PROTOCOL.md) §11 (wire types)
and §11a (invite). Code: `SafeFrame-Backend/src/dispatcher/bridge/`,
`SafeFrame-Backend/src/api/dispatcher-bridge-routes.ts`.

## What it is

A server-side **dispatcher device** that a parent explicitly invites into one child's family. It
is an ordinary relay member with the role `DISPATCHER`: it reads the family mailbox with signed
requests, decrypts with the family key the parent wrapped for it, and posts its own E2E envelopes
back through `POST /families/:id/messages`. The relay still sees only ciphertext.

```
child phone ──(E2E envelopes)──▶ relay mailbox ──poll every 3 s──▶ DispatcherBridge ──▶ DispatcherSimulationPort
parent phone ◀──(dispatcher_status / dispatcher_chat / witness_report_alert)── DispatcherBridge ◀── port.onEvent
```

| File | Role |
| --- | --- |
| `bridge/identity.ts` | x25519 + ed25519 identity (`deviceId` per §1), created once, sealed at rest (`AtRestSealer`) |
| `bridge/relay-client.ts` | §2 signed requests, `401 stale` → `serverTime` clock offset, one re-sign |
| `bridge/wire.ts` | §11 bodies (key order as Android), §10 parsers, §11a link + key wrap/unwrap, `cleanText` |
| `bridge/bridge.ts` | `DispatcherBridge`: invites, join, polling, correlation, outbox |
| `bridge/start-bridge.ts` | env config, `createDispatcherBridge` / `startDispatcherBridge` |
| `dispatcher/store-port.ts` | `StoreDispatcherPort`: the real port — family SOS/chat/location/resolve → dashboard rows (own-family check), dashboard chat / resolve / witness → events (no units since 2026-12-21) |
| `api/dispatcher-bridge-routes.ts` | `registerDispatcherBridgeRoutes` |

Tables (migration `0005_dispatcher_bridge.sql`): `dispatcher_bridge_identity` (sealed identity),
`dispatcher_bridge_invites` (id, SHA-256 of the secret, expiry, used), `dispatcher_bridge_families`
(familyId, childName, parentDeviceId, sealed family key — null once removed, cursor, joinedAt,
lastSeenAt, state).

## Flow

1. Dashboard: `POST /api/dispatcher/bridge/invite` (dispatcher session) → `{inviteId, link, expiresAt}`.
   16-byte random id and secret, 15 minutes, single use; only `SHA-256(secret)` is stored.
2. Parent app (§11a): parses the link, wraps the family key with
   `HKDF(X25519(parent, k), salt = inviteId, "safeframe/dispatcher/v1")`, adds the dispatcher on the
   relay (`POST /families/:id/dispatcher`), then `POST <u>/api/dispatcher/bridge/join`.
3. Join checks, in order: invite exists and the secret matches (constant time over SHA-256
   digests; unknown id and wrong secret both answer `403 invalid_invite`), unused (`409 invite_used`),
   unexpired (`410 invite_expired`); the relay lists the bridge as `DISPATCHER` of `familyId`
   (`403 dispatcher_not_member`) and `parentDeviceId` as `PARENT` (`403 parent_not_member`) whose
   `x25519Public` equals `parentX25519` (`403 parent_key_mismatch`); the wrapped key's header is
   `familyId="dispatcher"`, `id=inviteId`, `sender=parentDeviceId` and it opens to 32 bytes
   (`400 bad_wrapped_key`). Relay unreachable → `502 relay_unavailable`; malformed body →
   `400 invalid_request`; demo off → `404 bridge_disabled`. Success: the mailbox history before the
   invite is skipped and acked (the relay adds the dispatcher with `ackCursor 0`), the invite is
   marked used atomically, the key is stored sealed → `201 {ok: true, dispatcherName: "SafeFrame Diszpécser (DEMÓ)"}`.
4. Polling (every 3 s): `GET /families/:id/messages?since=<cursor>`, decrypt, act, `POST …/ack` only
   when the cursor advanced. Members (`GET /families/:id`) are refreshed every 60 s and whenever an
   unknown sender appears.
5. Removal: the parent's `DELETE /families/:id/dispatcher` → the next poll gets `403 not_member`
   → state `removed`, key deleted, outbox for that family dropped. The dashboard's
   `DELETE /api/dispatcher/bridge/families/:familyId` makes the bridge leave the family itself
   (`DELETE /families/:id/members/<self>`) and delete the key; the key is deleted even when the
   relay cannot be reached (`relayLeft: false` in the answer).

## What it reads (everything else is ignored and never stored)

| Type | Sender role (relay row) | Effect |
| --- | --- | --- |
| `location` | CHILD | newest fix; updates every open incident (`updateFamilyLocation`) |
| `signal` with `category: "SOS"` | CHILD | legacy SOS (embedded `lat/lon/accuracy/locAt` when present) |
| `sos_incident` | CHILD | SOS 2.0 incident (its id becomes the dispatcher incident id) |
| `sos_resolve` | CHILD, the incident's creator device | `resolveFromFamily` |
| `dispatcher_chat` | PARENT or CHILD | `ingestFamilyChat` (the body's `senderRole` is ignored) |
| `dispatcher_request` (§11b) | CHILD; `active: false` only from the creating device | `ingestFamilySos({kind: 'request'})` (severity `REQUEST`), later `location`s follow it; never correlated with a legacy SOS; close → `resolveFromFamily` |

**Correlation.** A legacy SOS and an `sos_incident` within 5 min (`SOS_DUAL_SEND_WINDOW_MS`) are
one incident with the `sos_incident` id. A legacy SOS without its `sos_incident` is held up to
10 s, then becomes a legacy-only incident with a fresh uuid; an `sos_incident` arriving later than
that supersedes it (the legacy-only one is resolved). Position: the signal's own fix, else the
newest `location` at most 10 min older than the SOS, else the incident waits for the next
`location` before it reaches the port (the port requires coordinates). Timestamps more than
5 min in the future are clamped to the receive time. An `sos_resolve` for an incident the bridge
does not hold in memory (opened before a restart) is still passed on for a CHILD sender; the port
must only resolve an incident that belongs to that `familyId`, and `ingestFamilyChat` must check
the same.

## What it sends

Since 2026-12-21 (owner's decision) the dashboard sends no units: the port emits only `received`
(when an incident is created), `resolved` (the dashboard's "Eset lezárása"), the dispatcher's chat
and witness alerts. A dashboard message addressed to one witness (`reportId` in
`POST /api/dispatcher/incidents/:id/chat`) is not sent to the family, and no witness can read the
family's thread. The ETA rules below still apply if a status ever carries an ETA.

For `port.onEvent` events whose `familyId` is an active bridged family (null/other families are
ignored): `dispatcher_status`, `dispatcher_chat` (`senderRole: "DISPATCHER"`, sender name
defaults to "SafeFrame Diszpécser (DEMÓ)"), `witness_report_alert`, bodies exactly as §11 /
`docs/test-vectors/dispatcher.json`, text cleaned and capped (280 / 40 / 120 / 200), ETA rounded
and clamped to 0..180, events with a non-uuid incident id dropped. A status is sent on every
status change; the same status again only when the ETA moved by ≥ 1 min and 30 s passed.
Plaintext `{type, body, sentAt}`, sealed per §4 with the family key. Outbox: in memory, ≤ 200
items, retry 1 s doubling to 60 s, dropped after 20 attempts or 15 min, on `400`/`413`, or when
the family is removed.

## Configuration

| Env | Meaning |
| --- | --- |
| `SF_DISPATCHER_DEMO` | `true`/`1` turns the bridge on; otherwise `createDispatcherBridge` returns null and the routes answer 404 |
| `SF_DISPATCHER_BRIDGE_SECRET` (`_FILE`) | ≥ 32 characters, required when the demo is on (startup fails otherwise). Changing it makes the stored identity unreadable: reset by deleting the `dispatcher_bridge_*` rows (every family must invite again) |
| `SF_DISPATCHER_RELAY_URL` | relay base URL for the bridge's own calls; default `SAFEFRAME_API_BASE_URL`. Prefer `http://127.0.0.1:<PORT>` on the server |
| `SAFEFRAME_API_BASE_URL` | public URL written into the invite link (`u`); unset → invite answers `503 public_url_missing` |
| `SF_DISPATCHER_BRIDGE_POLL_MS` | poll interval, default 3000, minimum 500 |

Wiring (`src/start-server.ts`, done): with the dispatcher on (docs/DISPATCHER_ACCESS.md) the server builds a
`StoreDispatcherPort` and `createDispatcherBridge({ store, port })` before `buildApp`, passes them
as `dispatcherHooks` / `dispatcherBridge` (buildApp registers the bridge routes with its own
`requireDispatcher`), starts the port, `listen`s, then `bridge.start()`; shutdown stops both.
The dashboard's "Család meghívása" panel creates invites (QR code + link), lists and removes bridged families.

Each poll is one signed request per family (plus a member refresh per minute), all counted
against the bridge device's relay quota (`RATE_LIMIT_PER_MINUTE`, default 240/min): at 3 s that is
about 20–25 requests per family per minute, so roughly 8–10 bridged families per relay.

## Threat model and residual risks (demo scope)

- **The dispatcher sees the child's SOS location and the dispatcher chat** of every family that
  invited it, for as long as it stays invited. Other messages are decrypted only to read their
  type, then dropped; nothing else is stored.
- **No key rotation on removal.** After removal the server deletes its copy of the family key,
  but a compromised bridge that kept the key could decrypt ciphertext it had already fetched. It
  cannot fetch new mail (the relay refuses a non-member).
- **The server holds family keys** (sealed with `SF_DISPATCHER_BRIDGE_SECRET`). Whoever has the
  database and the secret can read bridged families' mail. Keep the secret out of the database
  host's backups.
- **Invite links are bearer secrets** for 15 minutes; the join additionally requires the relay to
  list the bridge as a member, which only a family PARENT can arrange.
- **History before the invite** is skipped by the bridge, and since relay 1.20.0 (`8086838`) the
  relay itself adds the dispatcher member at the family's `maxCursor`, so older mail is never
  served to it.
- **Dashboard data is plaintext.** Once decrypted, the incident (name, position), the chat, and the
  witness reports and photos are ordinary rows and files on the dispatcher's server, not end-to-end
  encrypted. The witness page is public and does not verify who reports.
- **Correlation state is in memory**: after a restart, a held legacy SOS (≤ 10 s) is lost and
  open incidents are re-learned from new messages only.
- Demo only: no SLA, no real emergency routing. Who opened what is logged since 1.22.0
  (docs/DISPATCHER_ACCESS.md).

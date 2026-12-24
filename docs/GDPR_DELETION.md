# GDPR erasure and data export — relay store support and the required route changes

> **Status: PARTIALLY IMPLEMENTED.** The store layer and `DELETE /devices/:id` anonymization
> (`anonymizeDeviceMessages` before `deleteDevice`, plus empty-envelope skipping in
> `GET /families/:id/messages`) are implemented and tested in `src/api/http-routes.ts` and the
> stores. `GET /accounts/export` (§3b) remains a future proposal.

Security audit findings addressed here:

1. **Erasure was incomplete.** `DELETE /devices/:id` removed the device row, memberships, nonces
   and empty families — but `messages.sender` has **no foreign key** (`database-tables.ts`), so
   every message the deleted device ever sent stayed in its families' mailboxes with the sender id
   and ciphertext intact until the TTL purge (up to 7 days). Family id, sender and timestamp are
   personal data under GDPR Art. 17.
2. **No data export.** There was no way to answer a GDPR Art. 20 (data portability) request.

## 1. What the store now provides

### `anonymizeDeviceMessages(deviceId): Promise<number>`

- Rewrites the `sender` of **every message the device sent, in every family**, to
  `deleted_<16 hex chars>` where the suffix is `SHA-256(deviceId)` truncated — see
  `anonymizedSenderFor` in `store-interface.ts`.
- Wipes the payload: `envelope` becomes `''` (the column is `NOT NULL`, so it is emptied, not
  nulled).
- Returns the number of messages anonymized. **Idempotent**: once anonymized, no row matches
  `sender = deviceId` any more, so a retried deletion changes nothing.
- Why a hash and not a constant: the mailbox purge and `messagesSince` compare `sender` against
  member ids; a per-device pseudonym keeps those comparisons well-defined while being unlinkable
  without the erased id (the device id is itself a 132-bit key hash, so the SHA-256 cannot be
  reversed, and `deleteDevice` removes the id from every other table).
- Anonymized messages stay **deliverable** to the remaining members (they were addressed to them)
  and are purged by the ordinary TTL/ack rules.

### `exportFamilyData(familyId): Promise<FamilyDataExport | null>`

Returns every row the relay holds for one family, as plain JSON-able data:

```ts
interface FamilyDataExport {
  family: { id: string; createdAt: number } | null;
  members: MemberRow[];    // familyId, deviceId, role, ackCursor, joinedAt
  messages: MessageRow[];  // cursor, id, familyId, sender, envelope (ciphertext), expiresAt
  backups: BackupRow[];    // accountId, familyId, blob (sealed key), verifier, updatedAt
}
```

`null` when the family does not exist or the id is malformed. The relay holds no plaintext: the
envelopes and backup blobs are E2E ciphertext the relay cannot read, and they are included because
they *are* the requester's stored data.

### familyId format validation (defense in depth)

`isValidFamilyId` (`/^[A-Za-z0-9_-]{1,64}$/`) is now enforced in both stores: reads
(`members`, `messagesSince`, `exportFamilyData`) treat a malformed id as "no such family";
writes that would persist one (`createFamily`, `addMember`, `insertMessage`, `setAckCursor`,
`putBackup`) throw; deletes (`removeMember`, `deleteBackup`) are idempotent no-ops. This backs up
the http-layer validation (owned by the other workstream) — parameterized queries already prevented
injection, this prevents malformed ids from being stored or probed.

## 2. What is deliberately NOT changed

- No wire-protocol message changed. No client app needs a new build for the store methods.
- `messages.sender` keeps its `NOT NULL` text column; no migration is needed for anonymization
  (it is an `UPDATE`, not a schema change).

## 3. Required http-routes.ts changes (for the owning workstream)

### a) `DELETE /devices/:id` (~line 1033) — call anonymization in the same request

```ts
app.delete<{ Params: { id: string } }>('/devices/:id', async (req, reply) => {
  const device = await auth(req);
  if (device.id !== req.params.id) throw new HttpError(403, 'forbidden');
  // Anonymize BEFORE deleting: deleteDevice removes the memberships that tell us which
  // families the device wrote into, and the sender id must be replaceable while it is known.
  await store.anonymizeDeviceMessages(device.id);
  await store.deleteDevice(device.id);
  return reply.status(204).send();
});
```

Order matters: run `anonymizeDeviceMessages` **before** `deleteDevice` (the anonymization keys off
the sender id, which stays valid either way, but doing it first keeps the erasure atomic in
intent — and in `PgStore` both can share one transaction if desired). If anonymization throws, the
deletion should not proceed silently; a 500 here is safer than a half-erasure.

Also consider: `DELETE /families/:id/members/:deviceId` (a parent removing a child) leaves the
removed member's sent messages in the mailbox too. The same call is recommended there when the
removed member is not expected to return.

### b) `GET /accounts/export` (new) — GDPR Art. 20 export

Suggested shape (auth + account required, like the other `/accounts/*` routes):

```ts
app.get('/accounts/export', async (req, reply) => {
  const device = await auth(req);
  const accountId = await requireAccount(device.id);
  const families = await store.familiesOf(device.id);
  const exports = [];
  for (const { familyId } of families) {
    const data = await store.exportFamilyData(familyId);
    if (data) exports.push(data);
  }
  return reply
    .header('content-type', 'application/json')
    .header('content-disposition', 'attachment; filename="safeframe-export.json"')
    .send({ exportedAt: new Date().toISOString(), accountId, families: exports });
});
```

Decisions the route owner must make: whether a device without an account can export its own
families (recommended: yes, auth-only), and a rate limit (the export reads whole mailboxes).

## 4. Residual risks / follow-ups

- **Backups of the database** still contain erased data until they rotate; document the backup
  retention in the privacy policy (operator task, not code).
- The anonymized pseudonym is a plain SHA-256 of the device id: anyone who already knows the
  device id (e.g. the paired parent) can confirm the link. If stronger unlinkability is required,
  key the hash with a server-side secret (HMAC) — a small change in `anonymizedSenderFor`.
- `pinLocks`, `nonces` and `pairings` rows for the device are already removed by `deleteDevice`
  (cascade); no anonymization needed there.

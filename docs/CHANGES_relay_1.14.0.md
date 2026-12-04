# Relay 1.14.0 — several children, one family each

Backwards compatible: every request an older app sends gets the same answer as on 1.13.0, as long
as the parent is in one family. No new environment variable, table or migration (the `members`
primary key is already `(familyId, deviceId)`). **Deploy before Android 2.18.0 and iOS parent
1.5.0** (AGENTS.md rule; the new apps refuse to add a second child on an older relay).

Protocol: docs/PAIRING_PROTOCOL.md §3 "Several children" and "Restore with Google" step 4.

## What changed

- **`POST /pairing/:sid/claim` takes `newFamily: true`** (multi-child parent apps). The child never
  joins one of the parent's existing families: without a family it gets a new one (the parent sends
  a fresh wrapped key), with one (second parent, or the same parent again) the parent joins it with
  the child-supplied key. Over `LIMITS.familiesPerParent` (8): `409 too_many_children {max}`.
- **Older parent apps** keep the old path while the parent is in at most one family. In two or
  more: `409 family_required` (the old app cannot say which family it means).
- **`POST /pairing/:sid/pin-params` answers `separateFamilies: true`**, so a new parent app can
  tell, before it claims, that the relay honours `newFamily` (an older relay would silently put the
  new child next to its sibling).
- **`POST /accounts/restore` takes `addFamily: true`**: a parent phone restores several families
  (one per child). Without the flag a phone already in another family still gets
  `409 different_families`; a child's phone always does.
- **`DELETE /accounts/backups/:familyId`**: a parent that removes one child on its phone drops
  that family's backup (the family itself stays while another parent is in it). Only the
  caller's own account's row; no membership needed.
- `Store.familiesOf(deviceId)` and `Store.deleteBackup(accountId, familyId)` (MemoryStore and
  PgStore).

## What the relay learns that it did not before

That one parent device belongs to several families (it could already be derived from `members`).
No names, no "which child is which", no new stored value.

## Tests

`npm test` (MemoryStore) and `DATABASE_URL=… npx vitest run test/integration.pg.test.ts`
(PostgreSQL 16): new cases in `test/api.suite.ts` ("several children, one family each", restore of
several families, child phone cannot restore) and `test/pin.suite.ts` (`separateFamilies`). The
old-client cases (`pair()` without `newFamily`, the 1.11.0 PIN suite, the second-parent case) are
unchanged and pass.

## Deploy

`scripts/deploy-relay.sh`, then `scripts/verify-deploy.sh … --expect-version 1.14.0`. Rolling back
to 1.13.0 is safe while no parent is in two families; afterwards an older relay would answer a new
app's second-child claim by joining the existing family, which the new apps detect and refuse
(`separateFamilies` missing).

# SafeFrame 2.18.0 and SafeFrame Szülő (iOS) 1.5.0: several children, Google restore on the iPhone

2.18.0 (versionCode 71) lets one parent phone look after several children, each in a family of its
own, and backs every child up under one restore code. The iPhone parent app 1.5.0 gets the same
(see the iOS section). **Relay 1.14.0 must be deployed first** (docs/CHANGES_relay_1.14.0.md).
The child's app, Wear (2.15.0, 1067), detection, thresholds, the model, logging and every message
body are unchanged. Plan: project file `plans/google-auth-es-tobb-gyerek.md` (direction A).

Protocol: docs/PAIRING_PROTOCOL.md §3 "Several children" and "Restore with Google" step 4.

## Owner decisions taken by default (Csani did not answer the plan's five questions)

1. Direction A: every child is its own family (own key); the parent's phone holds them together.
2. Google stays optional and parent-only, for one thing: restoring the keys on a new phone.
3. One family PIN for the whole household.
4. A second parent pairs per child (scans each child's QR); "invite a parent" comes later.
5. At most 8 children per parent phone (`Household.MAX_CHILDREN`, relay `familiesPerParent`).

## Android parent (2.18.0)

- **Storage, no migration.** The first child's family keeps exactly what a 2.17 phone has (vault
  `family`, FamilyStore `state`, `sync/`), so an existing pairing is the household's first child.
  Further children: vault `families_extra`, FamilyStore `state@<familyId>`, `sync@<familyId>/`,
  per-child `child_used` / `hello_*` keys. Removing the first child promotes the next one into the
  original names (`Household.promotedBy`, `FamilyStore.promoteToPrimary`). A child's phone never has
  more than the first family, so nothing changes there.
- **Sync.** `FamilySync.runSync` runs every family in turn inside its `HouseholdScope`
  (thread-local): `FamilyStore.state`/`update` and `FamilySync.family`/`send` follow the scope, so
  what a message changes and every reply lands in that child's family, whichever child the parent is
  looking at. One family failing does not stop the others. `parent_hello` goes to each family;
  `pin_update` goes to all (`sendToAll`).
- **Pairing.** `ParentPairing(..., newFamily = true)` always: a fresh key for the new child's family
  (or the child's own family for a second parent). With a child already on the phone it refuses a
  relay without `separateFamilies` (`PairingProblem.Reason.RELAY_TOO_OLD_FOR_CHILDREN`) and a claim
  answered with the sibling's family. Then `ParentHousehold.addChild`: the first child exactly as in
  2.17, another one gets its own document (the parent's role, onboarding, notification choices,
  haptics and saved places come along; everything about the child starts empty) and is selected.
- **Screens.** A row of chips (`ChildSwitcher`) on Ma, Korlátok, Hol van?, AI védelem and
  Beállítások, hidden with one child. Beállítások → "Gyerekek": "Gyerek hozzáadása" (the usual QR +
  PIN + emoji), "<név> eltávolítása" (the child and this phone leave that family on the relay, or
  only this phone when another parent is in it; the backup row is dropped; the child's phone keeps
  its last limits until it is unpaired there). Notifications carry the child's name, open that child
  and answer a time request in that child's family; ids are offset per child.
- **Shared family warning.** A family that holds two children (paired before 2.18.0) shows a card
  on Ma (`SyncEngine.childMembers` → `FamilyState.familyChildren`): unpair the second child on its
  phone and add it again. There is no automatic split: the second phone needs a new key.
- **Google backup.** One code for every child: `FamilyBackup.sealingKey` derives the key once, the
  phone keeps it (vault `backup_key`) and seals each family with a fresh nonce; a child added later
  is backed up without asking for the code. A 2.17 backup has no kept key: the account row then asks
  for a new code. Restore opens every blob the code opens and calls `/accounts/restore` with
  `addFamily` per family (oldest first, so the first child stays first).

## iPhone parent (SafeFrame Szülő 1.5.0, build 5)

- **Storage, no migration.** As on Android: the first child keeps the 1.4.0 storage (Keychain
  `sf.family`, `parent_state.json`, `sync_state.json`); further children use Keychain
  `sf.families.extra`, `parent_state@<familyId>.json`, `sync_state@<familyId>.json`. Removing the
  first child moves the next one's files and key into the original names. `Household` (in
  SafeFrameParentKit) decides order, selection and names, the same rules as Android core.
- **Sync.** `AppModel.syncOnce` pulls every child's family in turn (one `SyncEngine` and outbox per
  family); the child on screen is `state`, the others are applied to their own state and file
  (`others`). A family the relay no longer has this iPhone in is forgotten alone; with one child it
  is the old "unpaired" path. `parent_hello` goes to each family, `pin_update` to all.
- **Pairing.** `ParentPairing(api:existing:newFamily: true)` always, with the same checks as
  Android (`PairingError.relayTooOldForChildren` before the claim, and for a claim answered with
  the sibling's family). A child added next to another one starts from `ParentState.forNewChild`
  (notification choices and saved places; nothing about the child) and is selected.
- **Screens.** System controls only (GEMINI.md §25): with two or more children the child's avatar
  in the navigation bar is a `Menu` with an inline `Picker` (Ma: inside the existing child menu; Hol
  van?, Védelem, Korlátok, Beállítások: `.childSwitcher(model)`). Beállítások → "Gyerekek": the
  list, "Gyerek hozzáadása" (the pairing screen as a full-screen cover; a `safeframe://pair` link
  opened from the camera does the same), "<név> eltávolítása" with a confirmation. The shared
  family card on Ma as on Android. Notifications carry the child's family (`familyId` in
  `userInfo`, one thread per child); a tap opens that child, the answer buttons answer in that
  child's family without switching.
- **Google sign-in without the SDK.** `GoogleOAuth` (SafeFrameParentKit, unit-tested) builds the
  OAuth 2.0 native-app request: an **iOS** OAuth client (no secret), PKCE S256, `scope=openid`
  only, redirect `com.googleusercontent.apps.<id>:/oauth2redirect`, state checked; the app opens it
  with SwiftUI's `webAuthenticationSession` (ASWebAuthenticationSession), exchanges the code at
  `oauth2.googleapis.com/token` and sends the ID token once to `POST /accounts/google`. No token is
  stored. Off unless the build has `GOOGLE_IOS_CLIENT_ID` (Info.plist `SFGoogleClientId`).
- **Backup and restore.** `FamilyBackup` ported to Swift (byte-identical with Kotlin on
  docs/test-vectors/backup.json, including the blob). Beállítások → Fiók és mentés: sign in,
  "Mentés bekapcsolása" (the code is shown once), "Új visszaállító kód", "Kilépés és mentés
  törlése"; the code-derived key is kept in the Keychain (`sf.backup.key`) so a child added later is
  backed up without the code. Welcome screen → "Visszaállítás Google-fiókból": sign in, type the
  code, every child comes back (`openAll`, `/accounts/restore` with `addFamily`, oldest first). A
  backup made on Android opens on the iPhone and the other way round (same account, same code).
- After a restore the iPhone has no family PIN: the lock stays off until the parent sets a PIN in
  Beállítások, which then goes to every child.

## Not changed

Child app, message bodies (`FamilyActions.kt`, `WireCodec`, `ParentReducer`), Wear, detection,
model, thresholds, frame rate, logging, the relay's blind design (no names, no "which child").

## Tests run

- Relay: `npm test` (181 passed), `npm run lint`, and the PostgreSQL suite against a local
  PostgreSQL 16 (33 passed).
- Android `:core` (JVM): all tests pass, new `HouseholdTest` (order, selection, promotion, cap, one
  code for every child, a kept key, other codes skipped) and `PairingPinTest`
  (`aSecondChildGetsItsOwnFamilyAndAnOldRelayIsRefused`), `SyncEngineRobustnessTest`
  (`countsTheChildrenInTheFamily`).
- Android `:core` + `:app`: `gradlew --no-daemon :core:test :app:compileDebugKotlin
  :app:testDebugUnitTest` on the build PC (separate worktree, no APK): BUILD SUCCESSFUL, `:core` 70
  tests (3 skipped, as before), `:app` 215 tests including the new `HouseholdStoreTest`, 0 failures.
- iOS: `swift test` in SafeFrameParentKit and the unsigned Release archive on the GitHub macOS
  runner (`.github/workflows/ios-parent-ipa.yml`); new `SeveralChildrenTests` (household rules, a
  second child's own family and key, an old relay refused, a child supplying its key, the old claim
  body unchanged, child count, backup vector, one code for every child, PKCE (RFC 7636 vector),
  authorization URL, state check, code exchange). The result is in the pull request.

## What only a real phone can show

Battery and data cost of syncing several families (each round is one `GET /families/:id` + one
fetch per family; 8 children stay far under the relay's 120/min), the notification grouping on
Android 14+/HyperOS and on iOS, the iPhone's Google sign-in page (it needs the iOS OAuth client and
`GOOGLE_CLIENT_IDS` on the relay, docs/RUNBOOK.md), the restore of several children with a real
Google account, and how the new iOS screens look (no simulator screenshots were taken for 1.5.0).

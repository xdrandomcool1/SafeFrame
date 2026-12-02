# SafeFrame 2.15.0: a Gboard-style keyboard, and one family PIN (relay 1.11.0, iOS parent 1.2.0)

Two changes the owner asked for. Detection, thresholds, frame rate and every family wire message
in `sync/FamilyActions.kt` are unchanged. **Deploy relay 1.11.0 before publishing the apps.**

## 1. The keyboard, rebuilt

"Make it like Gboard." Rebuilt from scratch with SafeFrame's own code, glyphs and word lists (no
Google code, icons, fonts, dictionaries or name). The old keyboard was one 380-line class of
`TextView`s with the accents crammed into an extra row and no suggestions.

### Layout and touch
- Hungarian QWERTZ (English QWERTY on the English subtype) with Gboard proportions: 10 units wide,
  home row staggered half a key, shift/delete 1.5, bottom row ?123 1.5 / comma / emoji (or the
  next-keyboard globe when the system asks for it) / space 4 / period / enter 1.5.
- One `KeyboardView` draws every key on a canvas: no per-key views, no allocation per frame or touch.
- **Multi-touch rollover**: a key types when its finger lifts, or at once when another finger lands
  first, so fast two-thumb typing keeps every letter in order.
- **Hit areas with no dead gaps** (`KeyGeometry`): the visual key is inset, the touch area tiles
  the whole keyboard, the row stagger belongs to the edge keys, touches outside clamp to the
  nearest key.
- Key preview balloon above the finger (one per finger), drawn in a layer over the strip so the top
  row's previews fit.
- **Long press**: choices above the key, slide to pick, lift to type. Every Hungarian accent is one
  long press away (á on a, ö ő ó on o, ü ű ú on u, …); top-row keys show their digit hint and offer
  it first; home/bottom rows offer Gboard's symbol hints.
- **Dedicated accent keys** (Beállítások: "Ékezetes betűk külön sorban"): ö ü ó ő ú é á ű í in one
  row. **Number row** option.
- **Shift**: one tap = one capital, double tap = caps lock, tap again = off; shift held while
  typing (a chord) keeps capitals until it lifts. Auto-capitalisation asks the editor
  (`getCursorCapsMode`) and never overrides caps lock.
- **Double space → ". "**, punctuation after a picked suggestion pulls its space in and adds one
  after ("szia ." → "szia. ").
- Symbols page 1 and 2, number pad (number/decimal/signed/date fields), phone pad, e-mail ("@" key)
  and URL ("/" key, ".hu .com …" on the period) bottom rows. The enter key draws the editor's
  action: search, send, go, next, previous, done or a new-line arrow.

### Suggestions
- Strip with three slots (typed word / best / next). Completion while typing; autocorrect on
  space or punctuation; **backspace right after an autocorrection puts back what was typed** and
  that word is not corrected again in the field.
- **Hungarian accent restoration**: matching on accent-folded forms, so "koszonom" becomes
  "köszönöm", "szulinap" "szülinap". A typed word that is itself in the list is never changed
  ("kerek" stays; "kérek" is offered).
- Weighted edit distance with keyboard proximity (a neighbouring key costs less), transpositions,
  a dropped or extra letter. Capitalised unknown words (names) and mixed case ("iPhone") are left
  alone, except for accents.
- **English as a second language** (on by default, switchable), or first on the English subtype.
- **Personal words**: off by default; on this phone only (`sf_keyboard` prefs, at most 500);
  "Saját szavak és emoji-előzmények törlése" clears them. Learnt only from words kept as typed.

**The word list is small and hand-written** (`assets/keyboard/hu.txt`: 1 319 words,
`en.txt`: 482), because no dictionary with a clearly compatible licence was available locally and
nothing was downloaded. The format is a plain frequency list ("word count" per line, or words in
rank order), so a licensed list drops in without code changes. Recommended for real coverage
(check the licence terms before bundling): a Hungarian frequency list such as the Hungarian
Webcorpus / MOKK frequency data or an OpenSubtitles-derived list (CC BY-SA), filtered against the
Magyar Ispell (hu_HU Hunspell, MPL/LGPL/GPL tri-licence) word forms; for English, SCOWL (permissive)
with a frequency ranking.

### Gestures
- **Glide typing** (`GlideDecoder`): shape matching of the finger path against each candidate
  word's ideal path through the key centres (SHARK2-style, own implementation), pruned by start/end
  key and letter distance, frequency as tie-break; decoded off the main thread; alternatives in the
  strip; the next glided or tapped word gets its space automatically; one backspace deletes a
  glided word. Optional trail.
- **Space-bar swipe** moves the cursor; **swipe left from delete** selects whole words and deletes
  them on release; **delete held** repeats with acceleration and switches to whole words after
  ~20 repeats. The 2.14.1 rule stays: no repeat or long press outlives its key (stopped on lift,
  cancel, layout change, hidden input view, detach).

### Panels and options
- **Emoji panel**: 9 categories plus recents (recents on this phone only, never in private fields).
- **Clipboard panel**: the last 10 copied texts, **in memory only**, never captured in password or
  no-learning fields, never when Android marks the clip sensitive (API 33+).
- **Toolbar** over the keys when no word is typed: clipboard, emoji, one-handed, settings, voice,
  hide. **Voice** only hands over to a voice keyboard that is already installed (no microphone
  permission was added); the button is hidden when there is none.
- **One-handed mode** (left/right, 82 % width) and **height** (4 steps).
- **Light and dark theme** following the system (or forced), Gboard-like flat keys, coral action key.
- **Settings screen** (`KeyboardSettingsActivity`): from the keyboard's gear, from Android's
  keyboard settings, and from the app (Beállítások → Gépelés beállításai). Typing preferences only;
  the safety nudges stay the parent's setting.
- **Accessibility**: every key is a virtual accessibility node with a Hungarian name (shift states,
  enter action, delete, space…); TalkBack's explore-by-touch and lift-to-type work; toolbar and
  panel buttons are real labelled views.
- Motion: none on its own. Previews and popups appear with the finger and go with it.

### Unchanged safety behaviour
On-device risk classification, debounced, on its own thread; the nudge before send (Enter does not
send a risky, unacknowledged message); `FamilyStore.recordSignal` with category and severity only;
nothing classified in password fields; the 2.14.1 crash fix (no input view) and the repeat fix.

### Privacy (checked against docs/PRIVACY.md)
Typed text is never logged or sent; suggestions, glide and the clipboard history run in memory;
personal words and emoji recents stay on the phone and can be cleared; private fields (passwords,
`IME_FLAG_NO_PERSONALIZED_LEARNING`) get no suggestions, glide, learning, clipboard capture or
emoji recents. No network code was added to the keyboard.

### Missing compared with Gboard
Next-word prediction (suggestions after a space), editing suggestions for a word the cursor is
moved into, emoji search and emoji-to-word suggestions, stickers/GIFs/translate (no network on
purpose), floating keyboard, split layout, handwriting, per-app language switching, a cursor/text
editing panel, a large dictionary and language model, the clipboard's pinned items, voice typing of
its own.

### Files
`keyboard/SafeFrameKeyboardService.kt` (wiring), `keyboard/model/` (`KeyboardModel`, `Layouts`,
`KeyGeometry`), `keyboard/logic/` (`ShiftState`, `TextRules`, `ClipHistory`), `keyboard/suggest/`
(`WordList`, `Suggester`), `keyboard/glide/GlideDecoder.kt`, `keyboard/emoji/EmojiCatalog.kt`,
`keyboard/ui/` (`KeyboardView`, `PopupLayer`, `KeyIcons`, `Panels`, `KeyboardTheme`),
`keyboard/KeyboardPrefs.kt`, `keyboard/KeyboardSettingsActivity.kt`, `assets/keyboard/*.txt`,
`res/xml/method.xml` (settings activity, language tags). Tests: `KeyboardLayoutTest`,
`KeyboardSuggestTest`.

## 2. One family PIN, set on the child's phone, checked by the relay

"The PIN must be entered first on the child's phone, because the parent configures it. Then when
the parent scans the QR code, they must enter the same PIN. The server should handle this."

- **Child's phone**: the parent sets the PIN (with confirmation) during setup, as before. Pairing
  no longer asks for a PIN on this phone: after the emoji match, "Egyezik" finishes. The pairing
  screen has "PIN-kód módosítása vagy elfelejtett PIN" (current PIN or recovery code → new PIN →
  new QR code).
- **Parent's phone (Android and iOS)**: no "create a PIN" step in setup. After scanning, the parent
  types the family PIN; the relay checks it, the screen says how many attempts are left. The phone
  then keeps that PIN; later changes travel as `pin_update` as before.
- **Relay 1.11.0** enforces it: 5 wrong PINs per session, then the session is deleted and the
  child's phone cannot open a new one for 15 min (doubling per exhausted session, at most 24 h). A
  parent app that sends no proof is refused (`426 pin_required`), never let through.
- **Never the PIN on the server, and nothing brute-forceable**: the relay stores an HMAC of the PIN's
  PBKDF2 hash keyed with 16 random bytes that exist only in the QR code. The child's phone checks a
  second proof itself, bound to the parent's key, so a relay that skipped its check cannot pass.
- **Mixed versions fail clearly**: a 2.15.0 child refuses an old relay (no QR code), a 2.15.0 or
  iOS 1.2.0 parent refuses an old relay and an old child's QR code; old phones paired with each
  other keep the 2.14 flow (PIN typed on the child) until `SAFEFRAME_REQUIRE_PIN_PAIRING=true`.
  Already paired families are not affected.
- A second parent (scanning a child already in the family) and a second child (whose PIN must be
  the family PIN) go through the same check; a parent already in a family is told locally when the
  typed PIN is not the one it holds.

Design, migration table and residual risks: docs/PAIRING_PROTOCOL.md §3a. Vectors:
`docs/test-vectors/pin.json`.

### Files
Relay: `src/app.ts` (`POST /pairing` body, `POST /pairing/:sid/pin-params`, claim check, lockout),
`src/store/*` + `drizzle/0002_family_pin.sql` (pairing columns, `pin_locks`), `src/config.ts`
(`SAFEFRAME_REQUIRE_PIN_PAIRING`), `src/crypto.ts` (reference functions for tests), tests
`test/pin.suite.ts` (MemoryStore and PostgreSQL runs), `test/contract.test.ts`.
Android: `core/sync/Pairing.kt` (`PinProof`, `PairingProblem`, `ChildPairing`/`ParentPairing`),
`core/sync/RelayApi.kt` (attempts left in `RelayException`), `ui/pairing/PairingScreens.kt`,
`ui/onboarding/OnboardingPlan.kt` + `OnboardingFlow.kt` (no PIN step for the parent, resume rules),
`security/ParentalSecurityManager.kt` (`pairingRecord`, `matchesQuietly`), `ui/parent/PinScreens.kt`.
Tests: `core` `PairingPinTest` (vectors, scripted relay), `LiveRelayTest` (real relay), app
`OnboardingPlanTest`.
iOS: `SafeFrameParentKit` `Sync/Pairing.swift`, `Sync/RelayClient.swift`, `Crypto/PinRecord.swift`
(`PinProof`), tests `SyncAndPairingTests`, `PinProofContractTests`; app `PairingView.swift`,
`AppModel.paired(with:familyPin:)`; version 1.2.0.

## Versions
App 2.15.0 (versionCode 67, Wear 1067), relay 1.11.0, iOS parent 1.2.0.

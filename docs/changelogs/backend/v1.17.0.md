# Relay 1.17.0 — `/demo`, the SafeFrame emulator in the browser

One new route, web content only. No API body, stored value or environment variable changed; phones
see the same relay as 1.16.1. Built on 1.16.1 (the landing page's "Próbáld ki" button appears once
`HEAD /demo` answers 200).

- **`GET /demo`** (`web/demo.html`, `static/demo-model.js`, `static/demo.js`, `static/demo.css`): the
  child's phone and the parent's phone side by side (one at a time with a switch below 760 px), a
  test panel and a live log of the envelopes. `/demo.html` itself is not served (one address, one
  policy).
- **Policy:** `default-src 'none'; script-src 'self'; style-src 'self'; font-src 'self'; img-src
  'self' data:; connect-src 'none'; …; frame-ancestors 'none'`. The page cannot make a network
  request, and it keeps nothing in storage or cookies. No inline script or style.
- **What it simulates** (`demo-model.js`, pure state, no DOM or timers), after the app's code: the
  wire types and body keys of `SyncEngine.WireMessage` / `FamilyActions.kt`; the relay as a
  mailbox that only sees family, sender and size; the limit enforced on the child's phone offline
  (warnings at 10 and 5 minutes, `LimitWarnings`), the block screen and one `LIMIT_REACHED`
  signal; time requests (5–120 minutes, reasons, parent's adjusted answer, 2 h expiry); `+15 perc`
  from the parent and from the child's parent mode without network; parent edits "Elküldve…"
  until the child's heartbeat reports the revision applied (`applied`), a newer edit of a group
  replacing the waiting one; the plate on the drawn "18+ minta" picture with the covered count;
  **fail closed**: a failing analysis (the 2 s lane timeout) keeps its plates and clears nothing;
  protection stopped (restart) reported to the parent; the keyboard nudge with only OK, the signal
  recorded once per topic whatever the nudge setting, nothing checked in a password field;
  several children (max 8, own family each), stale after 2 h, end-of-day summary, new day.
- **Honest limits:** the pictures are drawings; the keyboard check is a short word list standing in
  for the app's classifier (the page says so); no model runs in the browser.
- **Motion:** one-shot only (the plate sweeping in, a notification, a screen sliding in, the
  nudge's single shake). The page's "Animációk eltávolítása" button and the system's reduced-motion
  setting show final states. The simulated clock ("Idő fut") is a 1 s timer that stops by itself at
  the block screen, at midnight, in a hidden tab and after 180 ticks.
- **Tests:** `test/demo-page.test.ts` (28): the route, HEAD, the policy, the page's promises
  (no network/storage API, no inline script/style, no `infinite`), and the model's flows.

Deploy with `scripts/deploy-relay.sh`, then `scripts/verify-deploy.sh ... --expect-version 1.17.0`.

# Relay 1.16.1 — website: FAQ, phone hero, demo button

Web content only (`SafeFrame-Backend/web/`). No route, API body, stored value or environment
variable changed; phones see the same relay as 1.16.0.

- **Gyakori kérdések** (`#gyik`, header link "Kérdések"): eight questions between the family
  section and the download (what the parent sees, does it run secretly, can the child switch it
  off, no internet, battery, which phones, several children, what the server knows). Plain
  `<details>`, so every answer opens without JavaScript and by keyboard. Each answer was checked
  against the code (`MediaProjectionService.onCaptureEndedBySystem`, `UninstallProtection`, the
  frame rates in GEMINI.md §3C, `Household` up to 8 children, `adatvedelem.html`); the battery
  answer promises no number, because the phone-side cost is not measured.
- **Phone hero:** below 560 px the title, lede and buttons are tighter and the "Hogyan működik?"
  link is dropped, so the arch and the phone are on the first screen at 390 × 844.
- **"Próbáld ki" button** in the hero, linking to `/demo` (the interactive demo, a separate
  change). It starts `hidden`; `site.js` shows it only after `HEAD /demo` answers 2xx, so on a
  relay without the demo (or offline) it never leads to a 404.
- Motion: nothing new loops. The FAQ "+" turns 45° on open (260 ms, off with reduced motion). In
  Chromium the page requests no animation frame after ~10 s idle (checked at 1440 × 900 and
  390 × 844).
- Tests: `test/web-pages.test.ts` +6 (the demo button on 200 / 404 / 500 / offline, the FAQ markup).

Deploy with `scripts/deploy-relay.sh`, then `scripts/verify-deploy.sh ... --expect-version 1.16.1`.

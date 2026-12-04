# Relay 1.13.0 — website fixes

Only the website (`SafeFrame-Backend/web/`) and the HTML pages the relay builds changed. Nothing a
phone sends or receives changed; no new environment variable, route or stored value. The `web/`
folder is part of the image, so the fixes reach the public site only with a relay deploy
(`scripts/deploy-relay.sh`, then `scripts/verify-deploy.sh ... --expect-version 1.13.0`).

## Fixes

- **`/admin` no longer "logs in" with a wrong token.** `refresh()` swallowed every error, so after
  a 401 `enter()` still stored the token in `localStorage` and showed an empty admin page (and did
  it again on every reload). A 429 or an unreachable server did the same. Now a token is stored and
  the page opened only after `/admin/releases` answered 200; a wrong token, a lock-out, a 5xx or no
  connection keep the login card with a readable message. A saved token the server refuses is
  forgotten; one that fails only because the server cannot be reached is kept for the next visit.
- **`/admin` upload: no double POST, no non-APK upload.** The click handler ignored
  `aria-disabled`. Now one upload per channel runs at a time (`inFlight`), a file not named `.apk`
  is never sent, and the XHR has a 10 minute timeout with `timeout` / `abort` branches, so the
  progress bar cannot hang.
- **Download page without a release.** A 404/5xx from `/app/android/download` left "betöltés…"
  forever and the header chip showed a hard-coded "2.9.0". Now it says "a verzió most nem érhető
  el", and the chip defaults to "Android" (the live version replaces it when it loads).
- **Upload pickers** no longer show `SafeFrame-v2.9.0.apk`; they show `SafeFrame-v<verzió>.apk`
  and, once logged in, the live version the next one must exceed.
- **Nothing loops on the site.** The hero and section 03 sand canvases fade out and stop ~7 s after
  load or the last scroll (no `requestAnimationFrame` while idle; measured 0 frames in 2 s after
  10 s idle in Chromium); scrolling wakes them. The "Görgess" cue pulses three times and rests.
- **Icons and link preview.** `favicon.svg` (the site's brand mark), `apple-touch-icon.png`,
  `og-image.jpg` (1200×630) and `og:` / `twitter:` tags on `/` and `/adatvedelem`; the icon on the
  plain pages. Regenerate the rasters with `node scripts/render-web-images.mjs`.
- **iPhone parent app on the download page.** A card says what is true today: there is a parent app
  for iPhone (iOS 26+), it is not in the App Store and cannot be downloaded from the page, it is
  sideloaded and the free signature lasts 7 days, and the child's phone is always Android.
- **One look.** `/admin`, `/allapot`, the no-release page and the "upload is off" page moved from
  the navy `style.css` to `plain.css` (the landing page's forest tokens, Inter, no motion).
  `style.css` and the Instrument Serif fonts only it used are deleted. The telemetry page keeps
  `telemetria.css`.
- **No public admin link.** The footer's "Kiadás feltöltése" → `/admin` link is gone; the page
  still works from a bookmark.
- **Mobile footer.** Under 760 px the "APK letöltése" text is visible again, on its own full-width
  row, instead of a bare green arrow.

## Tests

`test/web-pages.test.ts` (14) runs the inline `/admin` script and `static/site.js` against a small
fake DOM: wrong token / 429 / offline / 5xx stay on the login card with nothing stored, a good token
opens the page, a refused saved token is forgotten, repeated clicks start one upload, a non-APK is
never sent, a timed-out upload ends with a message, and the download page answers 404 / 500 /
offline with the "not available" line. `publish.test.ts` and `relay-status.test.ts` check the new
stylesheet, the icons and that `style.css` is gone.

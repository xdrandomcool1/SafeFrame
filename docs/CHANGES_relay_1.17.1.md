# Relay 1.17.1 — website: the promo film at the top

Web content only (`SafeFrame-Backend/web/`). No route, API body, stored value or environment
variable changed; phones see the same relay as 1.17.0.

- **Film first** (`#film`, `.vhero`): the 45-second promo film is the top of the landing page, at
  full width (16:9, at most one screen tall), a sage → sand → terracotta line under it, then the
  existing hero ("01 / Védelem") and the rest. On screens up to 900 px it starts below the header.
- **Plays once, muted:** its captions are burned in, so it starts by itself without sound, never
  loops and stops on its last frame. It starts only when nothing speaks against it: no reduced
  motion, no Save-Data, no 2g/3g link, and (where the browser tells) no battery under 20 % that is
  not charging. Otherwise it stays the still (`static/film/poster.webp`, 18 KB) with a play
  button, and nothing of the film is downloaded before the click (`preload="none"`, the source is
  set in script). A refused autoplay (iOS Low Power Mode) leaves the still and the button too.
- **Buttons:** "Szünet / Lejátszás / Újra" and "Hang be" (plays from the start with sound) /
  "Hang ki". Out of view (under 25 % visible) or in a hidden tab it pauses, and resumes only if it
  paused itself. Switching reduced motion on mid-film stops it.
- **Two files:** `safeframe-film-720.mp4` (5.5 MB) for wide screens, `safeframe-film-540.mp4`
  (2.9 MB) for ≤ 820 px, Save-Data and 2g/3g. H.264 + AAC with `faststart`, metadata stripped.
  They are not in git; docs/RUNBOOK.md "Website film" has the encode commands and the deploy note.
  If `HEAD` on the 540p file does not answer 2xx (or the video errors), the section hides itself
  and the page starts at the hero as before.
- **Honest copy under it:** the covering works offline, requests and signals reach the parent when
  the phone is online, and the people in the film are AI-generated. The app screens and texts in
  the film match the app's strings (`onb_welcome_title`, `nudge_personal`, `child10_pass_title`).
- `site.js`: the hero's scroll progress (`--hp`) now counts from the hero's own top, since the
  film sits above it.
- Tests: `test/web-pages.test.ts` (the film: first section, muted, no autoplay/loop/src in the
  markup, hidden on 404 / offline, autoplay with the right file, the still under reduced motion /
  Save-Data / 3g, "Hang be" from the start, pause).

Deploy with `scripts/deploy-relay.sh` from a working copy that has the two MP4 files, then
`scripts/verify-deploy.sh ... --expect-version 1.17.1`.

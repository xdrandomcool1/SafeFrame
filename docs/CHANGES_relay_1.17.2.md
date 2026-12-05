# Relay 1.17.2 — website: the film in 1080p

Web content only (`SafeFrame-Backend/web/`). No route, API body, stored value or environment
variable changed; phones see the same relay as 1.17.1.

- **1080p film:** a third file, `safeframe-film-1080.mp4` (1920 × 1080, H.264 CRF 22, max
  4.5 Mbit/s, AAC 128 kbit/s, `faststart`, 16 MB, SSIM 0.99 against the master). `site.js` picks it
  when the film is at least 1400 device pixels wide (`innerWidth × devicePixelRatio`) and the link
  is fast: 4g, and at least 5 Mbit/s where the browser reports `downlink`, or no Network
  Information API at all (Safari, Firefox). Otherwise the 720p file as before; narrow screens,
  Save-Data and 2g/3g still get 540p. Like the others it is not in git (docs/RUNBOOK.md "Website
  film").
- **Sharper still:** `poster.webp` is now 1920 × 1080 (31 KB instead of 18 KB).
- Tests: `test/web-pages.test.ts` +4 (1080p on 1920 px and on 1280 px at 2x, 720p on a slow 4g
  link and on 1280 px at 1x).

Deploy with `scripts/deploy-relay.sh` from a working copy that has the three MP4 files, then
`scripts/verify-deploy.sh ... --expect-version 1.17.2`.

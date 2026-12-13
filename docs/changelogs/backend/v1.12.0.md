# Relay 1.12.0 — the telemetry page

The detection log (`docs/RUNBOOK.md` "Detection log") is now readable in a browser, on its own
hostname, behind a password: `telemetria.csg.technology`. Nothing a phone sends changed;
this release adds a way to read what is already stored.

## Why

Tuning the thresholds meant `curl` on the server and reading JSON. The page turns the same numbers
into something an operator can look at on a phone: which classes show up, how they score, why a
detection was not masked, and whether a measurement is still arriving.

## What is new

- **`GET /telemetria`** (and `/` on the telemetry hostname) — the page, Hungarian, in the site's
  forest style, usable on a phone. Self-contained: its CSS and JS come from the relay, no CDN.
- **`POST /telemetria/api/login`** — the operator types the password (`SAFEFRAME_TELEMETRY_PASSWORD`)
  once; the relay answers with a signed, HttpOnly session cookie scoped to `/telemetria`
  (`SameSite=Strict`, `Secure` over HTTPS, 12 hours). The password itself is never stored in the
  browser and never rides on later requests. The cookie's signing key is derived from the password,
  so a restart does not log anyone out and there is no second secret to keep.
- **`GET /telemetria/api/summary`** — the page's data: aggregates from the detection log
  (`src/dashboard.ts`), never a device id or a raw line. Filters: `days` (1–30) and `app`. Shows
  per day, per class (count, masked, median/max score, the score histogram and how many detections
  each candidate threshold would mask), per skip reason (all nine), and per phone type (frames,
  latency p50/p90, max battery temperature, one-tile minutes, last seen). On the server itself it
  also accepts the admin token, for `curl`.
- **`POST /telemetria/api/logout`** — clears the session cookie.
- **`SAFEFRAME_TELEMETRY_HOSTS`** — which hostnames serve the page through Cloudflare
  (default `telemetria.csg.technology`; `none` = host-only). Any other public hostname answers
  404 there. A request on the host itself always may, for checks.

## Security and privacy

- **Fail closed.** With no `SAFEFRAME_TELEMETRY_PASSWORD` the page and its data answer 404; the
  admin token does not open the page. There is no fallback that puts a token in the browser.
- **No credential in a URL.** The password goes in a POST body; the session in an HttpOnly cookie.
- **Rate limit.** Wrong passwords are counted per client (the address Cloudflare saw, else the
  socket's — never `X-Forwarded-For`): ten in fifteen minutes locks that address out. This is shared
  with the admin token, so `/admin/*` is covered by the same counter.
- **Headers.** The page and its data send `cache-control: no-store`, `x-robots-tag: noindex,
  nofollow` and a strict CSP (`default-src 'none'`, own assets only, `frame-ancestors 'none'`).
- **Host-only endpoints unchanged.** `/debug/detections/summary`, `/metrics` and `/health/deep` stay
  host-only, on the telemetry hostname too.
- **HTTPS only through Cloudflare.** A request through Cloudflare that arrives over plain HTTP gets
  403 on the page and the data, so the password never crosses in clear text.
- **What the page may show** is deliberately narrow: aggregates and phone types, no device ids, no
  single raw line, no file download.

## Deploying

1. Set `SAFEFRAME_TELEMETRY_PASSWORD` (at least 8 characters) in the server's `.env`. Without it the
   page is off. The floor is 8, not 12, because the owner chose a short password; the lock-out below
   is what keeps it from being guessable.
2. Add the DNS record and the tunnel ingress for the hostname (RUNBOOK, "Telemetry page"). The
   asked-for name cannot work over HTTPS: its label contains underscores, which a hostname may not
   contain. The RUNBOOK has the measured proof and the one-line fix (a hyphenated name).
3. `SafeFrame-Backend/scripts/deploy-relay.sh` (dry-run first), then
   `scripts/verify-deploy.sh https://safeframe-api.csg.technology --expect-version 1.12.0`.

The relay refuses a `package.json` / `VERSION` mismatch (the deploy script rolls back), so both are
`1.12.0`.

## Tests

`test/telemetry-page.test.ts`: the page's headers and host gate, the password login (cookie flags,
wrong-password lock-out, no password in a URL), the session cookie on the data endpoint, the
admin-token path on the host, and the aggregates (never a device id). `SessionSigner` and
`FailedLoginLimiter` unit tests. `npm test` and `npm run lint` pass.

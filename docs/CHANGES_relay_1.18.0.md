# Relay 1.18.0 — the `scheduler` switch in `config.json`

One change: `GET /app/android/config` accepts and serves a new optional field, `"scheduler"`
(`0` or `1`). The schema is strict, so relay 1.17.2 refuses a `config.json` that contains it
(`no_config`: phones keep their last config). No route, API body, stored value or environment
variable changed.

- `"scheduler": 0` (the app's default in 3.5.0, owner's decision 2026-12-08): the 3.4.0
  whole-screen tile path.
- `"scheduler": 1`: the grid scheduler, one region of a 2 x 4 grid per analysis slot with
  hot-zone tracking. For canary phones; `0` (or removing the field) turns it off again, no APK
  needed.
- Anything else (2, -1, 0.5, "0", true) is refused by the relay; the app also clamps any other
  value to 0. Apps before 3.5.0 ignore the field.
- Tests: `test/releases.test.ts` +1 (both values served), +5 refused values.

Deploy the relay before sending `"scheduler"` in `config.json`. A relay change needs the owner
before deploy (AGENTS.md); then `scripts/deploy-relay.sh` and
`scripts/verify-deploy.sh ... --expect-version 1.18.0`.

# Relay 1.16.0 — two detector kill switches for app 3.1.0

`config.json` (docs/RUNBOOK.md "Remote config") accepts two optional fields for app 3.1.0:

| Field | Meaning | Default (app) | Limit |
| --- | --- | --- | --- |
| `skinRule` | 2 = fair skin share (only clearly non-skin colour drops a box); 1 = the 3.0.0 share | 2 | 1 or 2 |
| `confirmWindow` | earlier analysed frames that may confirm a weak detection; 2 = "2 of the last 3", 1 = previous frame only (3.0.0) | 2 | 1 or 2 |

Both exist to switch the 3.1.0 detector changes off without an APK: `{"skinRule": 1, "confirmWindow": 1}`
gives exactly the 3.0.0 decisions. Before 1.16.0 the strict schema refused a file with either
field (`no_config`, phones keep their last config). Nothing else changed: no route, environment
variable or stored value. Older apps ignore both fields; the app clamps them again.

Numbering: 1.14.2 (website, PR #18) and 1.15.0 (/demo, PR #19) are open; this is 1.16.0 so the
three do not collide. If one of them merges after this, keep the higher number on `main`.
Deploy with `scripts/deploy-relay.sh`, then `scripts/verify-deploy.sh ... --expect-version 1.16.0`.
Deploy the relay before sending either field; the app itself needs no relay change to run.

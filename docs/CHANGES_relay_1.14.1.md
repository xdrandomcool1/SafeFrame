# Relay 1.14.1 — two plate-memory tuning fields

`config.json` (docs/RUNBOOK.md "Remote config") accepts two optional fields for app 2.18.3:

| Field | Meaning | Default (app) | Limit |
| --- | --- | --- | --- |
| `holdMaxMs` | how long a masked box stays under its own plate on a still screen without the model seeing it again; 0 = off (2.18.2 behaviour) | 30000 | integer 0 … 120000 |
| `ringTolerance` | mean luma difference (0–255) around a held plate that ends the hold | 8 | integer 2 … 32 |

Before 1.14.1 the strict schema refused a file with either field (`no_config`, phones keep their
last config). Nothing else changed: no route, environment variable or stored value. Older apps
ignore both fields. Deploy with `scripts/deploy-relay.sh`, then
`scripts/verify-deploy.sh ... --expect-version 1.14.1`.

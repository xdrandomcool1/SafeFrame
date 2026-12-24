# SafeFrame Backend (`SafeFrame-Backend/`)

Encrypted family sync relay, self-update release server, telemetry dashboard, and public website.

## Folder Map

```text
SafeFrame-Backend/
├── src/
│   ├── start-server.ts         <-- Server startup entry point
│   ├── server-config.ts        <-- Environment variable config
│   ├── api/                    <-- HTTP routes, signature crypto, Google sign-in, health status
│   ├── database/               <-- PostgreSQL & in-memory stores, tables, DB migrations runner
│   ├── releases/               <-- Self-updates, admin APK publishing, APK reader, downloads, remote config
│   ├── telemetry/              <-- Anonymous numeric detection log storage & dashboard API
│   └── notifications/          <-- Push notifications & daily digest builder
├── web/                        <-- Public website, interactive demo, admin upload page & telemetry UI
├── drizzle/                    <-- PostgreSQL SQL migrations
├── scripts/                    <-- Server setup, deployment & crypto test-vector scripts; `load-test.ts` (local relay only)
└── test/                       <-- Vitest unit, contract & PostgreSQL integration tests
```

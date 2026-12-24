import { buildApp } from './api/http-routes.js';
import { loadConfig } from './server-config.js';
import { googleVerifier } from './api/google-signin-verify.js';
import { createPushSender } from './notifications/push-notifications.js';
import { releasesFrom } from './releases/app-update-releases.js';
import { existsSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { StoreDispatcherPort } from './dispatcher/store-port.js';
import { bridgeConfigFromEnv, createDispatcherBridge } from './dispatcher/bridge/start-bridge.js';
import { AtRestSealer, assertBridgeSecret } from './dispatcher/bridge/identity.js';
import { DispatcherCases } from './dispatcher/cases.js';
import { DISPATCHER_AUDIT_RETENTION_MS, DispatcherAccounts } from './dispatcher/accounts.js';
import type { BridgeLogger } from './dispatcher/bridge/bridge.js';
import { loadDemoSeed } from './dispatcher/demo-seed-loader.js';
import { remoteConfigFrom } from './releases/remote-config.js';
import { detectionLogIn } from './telemetry/detection-log-storage.js';
import { limiterDeploymentWarning } from './telemetry/telemetry-dashboard-api.js';
import { MemoryStore } from './database/in-memory-store.js';
import { PgStore } from './database/postgres-store.js';

const PURGE_INTERVAL_MS = 60_000;
const WITNESS_PURGE_INTERVAL_MS = 10 * 60_000;
/**
 * 1.8.0: gzip detection files older than 2 days and drop expired ones. Once a day is enough (the
 * file names carry the date, so nothing has to be caught at a particular moment), and the startup
 * run below covers a relay that was restarted.
 */
const DETECTIONS_MAINTAIN_MS = 24 * 3600_000;
/** 1.7.0: a shutdown that hangs (a stuck DB connection) is cut off after this. */
const SHUTDOWN_TIMEOUT_MS = 10_000;

const cfg = loadConfig();
// 2026-12-21 security audit: the failed-login limiter's counters are per-process memory unless
// Redis is wired in (api/http-routes.ts, owned by another session). Say so at startup, once.
const limiterWarning = limiterDeploymentWarning();
if (limiterWarning) console.warn(limiterWarning);
if (!cfg.databaseUrl && process.env.NODE_ENV === 'production') {
  throw new Error('DATABASE_URL is required in production');
}
const store = cfg.databaseUrl ? new PgStore(cfg.databaseUrl) : new MemoryStore();
const push = createPushSender(cfg);
const google = cfg.googleClientIds.length ? googleVerifier(cfg.googleClientIds) : undefined;
const releases = cfg.releasesDir ? releasesFrom(cfg.releasesDir) : undefined;
// config.json lives next to latest.json (docs/OPERATIONS_AND_DEPLOY_GUIDE.md "Remote config").
const remoteConfig = cfg.releasesDir ? remoteConfigFrom(cfg.releasesDir) : undefined;
const detections = cfg.detectionsDir
  ? detectionLogIn(cfg.detectionsDir, {
      retentionDays: cfg.detectionsRetentionDays,
      dailyBytesPerDevice: cfg.detectionsDailyBytesPerDevice,
    })
  : undefined;
// Dispatcher demo (docs/DISPATCHER_BRIDGE.md): the port turns dashboard actions into family
// notices and family SOS into dashboard incidents; the bridge (SF_DISPATCHER_DEMO=true) carries
// them over the E2E mailbox. Built before the app so its routes can be registered; the logger is
// bound to the app's once it exists.
const logSink: { log?: BridgeLogger } = {};
const bridgeLog: BridgeLogger = {
  info: (o, m) => logSink.log?.info(o, m),
  warn: (o, m) => logSink.log?.warn(o, m),
};
// 1.22.0 (docs/DISPATCHER_ACCESS.md): the shared token works only in the local demo, which keeps
// everything in memory. Everywhere else the dashboard needs a named account.
const demoMode = /^(true|1)$/i.test(process.env.SF_DEMO_MODE ?? '');
const dispatcherToken = demoMode && !cfg.databaseUrl ? cfg.dispatcherToken : undefined;
if (cfg.dispatcherToken && !dispatcherToken) {
  console.warn('SF_DISPATCHER_TOKEN is ignored: the dispatcher dashboard uses named accounts (docs/DISPATCHER_ACCESS.md)');
}
const bridgeConfig = bridgeConfigFromEnv();
let dispatcherAccounts: DispatcherAccounts | undefined;
if (bridgeConfig.enabled && !dispatcherToken) {
  assertBridgeSecret(bridgeConfig.secret);
  dispatcherAccounts = new DispatcherAccounts({ store, sealer: new AtRestSealer(bridgeConfig.secret) });
}
const dispatcherPort = dispatcherAccounts || dispatcherToken ? new StoreDispatcherPort({ store, log: bridgeLog }) : undefined;
const dispatcherBridge = dispatcherPort
  ? await createDispatcherBridge({ store, port: dispatcherPort, config: bridgeConfig, log: bridgeLog })
  : null;

// 1.23.0: cases opened by the child's phone, with the bridge's device identity as the dispatcher's key.
const dispatcherCases = dispatcherBridge
  ? new DispatcherCases({ store, identity: dispatcherBridge.identity, sealer: new AtRestSealer(bridgeConfig.secret!) })
  : undefined;

const app = await buildApp({
  store, push, google, releases, remoteConfig, detections,
  logger: true, trustProxy: cfg.trustProxy, rateLimitPerMinute: cfg.rateLimitPerMinute,
  detectionsRatePerMinute: cfg.detectionsRatePerMinute,
  // Relay 1.9.0: set, the website can publish a release; unset, it has no admin page at all.
  adminToken: cfg.adminToken,
  // Relay 1.19.2: the host-only ops endpoints (/health/deep, /metrics, /debug/detections/summary)
  // need this Bearer token; unset, they answer 404 (fail closed).
  operatorToken: cfg.operatorToken,
  // Relay 1.11.0: refuse pairing without the family PIN check once every phone runs 2.15.0.
  requirePinPairing: cfg.requirePinPairing,
  // Relay 1.12.0: the hostnames that show the telemetry page, and the password it asks for.
  telemetryHosts: cfg.telemetryHosts,
  telemetryPassword: cfg.telemetryPassword,
  dispatcherAccounts,
  dispatcherCases,
  dispatcherToken,
  dispatcherHosts: cfg.dispatcherHosts,
  approvedDispatcherDeviceId: () => dispatcherBridge?.identity.deviceId,
  dispatcherHooks: dispatcherPort,
  // 1.20.0: a writable volume on the server (docker-compose.yml); default data/witness-photos.
  witnessPhotosDir: process.env.SF_WITNESS_PHOTOS_DIR || undefined,
  witnessPhotosMaxBytes: cfg.witnessPhotosMaxBytes,
  dispatcherBridge,
});
logSink.log = app.log;

// The bridge's device is in no family while it only handles §12 cases; the 90-day device purge
// would delete it, and with it the dispatcher the phones talk to.
const protectedDeviceIds = dispatcherBridge ? [dispatcherBridge.identity.deviceId] : [];
const purge = setInterval(() => {
  store.purge(Date.now(), protectedDeviceIds).then(
    (r) => {
      app.recordPurge(r);
      // 1.7.0: logged only when something went, not once a minute for nothing.
      if (r.pairings + r.nonces + r.messages + r.devices > 0) app.log.info(r, 'purge');
    },
    (e: Error) => app.log.error({ err: e.message }, 'purge failed'),
  );
}, PURGE_INTERVAL_MS);

// 1.8.0 (idea 133): rotation never runs on a request path, so a phone's upload does not wait for a
// gzip. `unref()` keeps the timer from holding the process open during shutdown.
const maintenance = detections
  ? setInterval(() => {
      detections.maintain(Date.now()).catch((e: Error) => app.log.error({ err: e.message }, 'detection maintenance failed'));
    }, DETECTIONS_MAINTAIN_MS)
  : undefined;
maintenance?.unref();
// Once at startup: a relay that was off for a week rotates on the first boot, not an hour later.
detections?.maintain(Date.now()).catch((e: Error) => app.log.error({ err: e.message }, 'detection maintenance failed'));

// Runs with the dispatcher demo off too: reports from an earlier demo must still expire.
const purgeWitness = () => {
  app.purgeWitnessReports(Date.now() - cfg.witnessRetentionHours * 3600_000).then(
    (n) => {
      app.recordPurge({ witnessReports: n });
      if (n > 0) app.log.info({ witnessReports: n }, 'purge');
    },
    (e: Error) => app.log.error({ err: e.message }, 'witness report purge failed'),
  );
};
// Runs with the dispatcher off too, like the witness purge.
const purgeDispatcherAccess = () => {
  const t = Date.now();
  store.purgeDispatcherAccess(t, t - DISPATCHER_AUDIT_RETENTION_MS).catch((e: Error) =>
    app.log.error({ err: e.message }, 'dispatcher access purge failed'),
  );
  store.purgeDispatcherIncidents(t - cfg.dispatcherRetentionDays * 24 * 3600_000).then(
    (n) => n > 0 && app.log.info({ dispatcherIncidents: n }, 'purge'),
    (e: Error) => app.log.error({ err: e.message }, 'dispatcher case purge failed'),
  );
};
const accessPurge = setInterval(purgeDispatcherAccess, WITNESS_PURGE_INTERVAL_MS);
purgeDispatcherAccess();
const witnessPurge = setInterval(purgeWitness, WITNESS_PURGE_INTERVAL_MS);
purgeWitness();

let stopping = false;
async function shutdown() {
  // A second signal while stopping exits at once.
  if (stopping) process.exit(1);
  stopping = true;
  setTimeout(() => process.exit(1), SHUTDOWN_TIMEOUT_MS).unref();
  clearInterval(purge);
  clearInterval(witnessPurge);
  clearInterval(accessPurge);
  if (maintenance) clearInterval(maintenance);
  await dispatcherBridge?.stop();
  await app.close();
  push.close();
  await store.close();
  process.exit(0);
}
process.on('SIGTERM', shutdown);
process.on('SIGINT', shutdown);

// SF_DEMO_MODE=true: the dashboard starts with the incidents of data/demo-seed.json
// (scripts/demo-seed.ts writes it). Idempotent, so a restart adds nothing twice.
if (demoMode) {
  const seedFile = join(dirname(fileURLToPath(import.meta.url)), '..', 'data', 'demo-seed.json');
  if (existsSync(seedFile)) {
    try {
      app.log.info(await loadDemoSeed(store, seedFile), 'demo seed loaded');
    } catch (e) {
      app.log.warn({ err: (e as Error).message }, 'demo seed not loaded');
    }
  } else {
    app.log.warn({ seedFile }, 'SF_DEMO_MODE is on but the demo seed file is missing (npx tsx scripts/demo-seed.ts)');
  }
}

await app.listen({ port: cfg.port, host: cfg.host });
// After listen: the bridge registers its own device on this relay (retries every tick).
dispatcherBridge?.start();
if (dispatcherBridge) app.log.info({}, 'dispatcher bridge started (DEMO)');

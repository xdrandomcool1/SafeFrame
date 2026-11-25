import { buildApp } from './app.js';
import { loadConfig } from './config.js';
import { googleVerifier } from './google.js';
import { createPushSender } from './push.js';
import { releasesFrom } from './releases.js';
import { remoteConfigFrom } from './remoteConfig.js';
import { detectionLogIn } from './telemetry.js';
import { MemoryStore } from './store/memory.js';
import { PgStore } from './store/pg.js';

const PURGE_INTERVAL_MS = 60_000;
/** 1.7.0: a shutdown that hangs (a stuck DB connection) is cut off after this. */
const SHUTDOWN_TIMEOUT_MS = 10_000;

const cfg = loadConfig();
if (!cfg.databaseUrl && process.env.NODE_ENV === 'production') {
  throw new Error('DATABASE_URL is required in production');
}
const store = cfg.databaseUrl ? new PgStore(cfg.databaseUrl) : new MemoryStore();
const push = createPushSender(cfg);
const google = cfg.googleClientIds.length ? googleVerifier(cfg.googleClientIds) : undefined;
const releases = cfg.releasesDir ? releasesFrom(cfg.releasesDir) : undefined;
// config.json lives next to latest.json (docs/RUNBOOK.md "Remote config").
const remoteConfig = cfg.releasesDir ? remoteConfigFrom(cfg.releasesDir) : undefined;
const detections = cfg.detectionsDir ? detectionLogIn(cfg.detectionsDir) : undefined;
const app = await buildApp({
  store, push, google, releases, remoteConfig, detections,
  logger: true, trustProxy: cfg.trustProxy, rateLimitPerMinute: cfg.rateLimitPerMinute,
});

const purge = setInterval(() => {
  store.purge(Date.now()).then(
    (r) => {
      app.recordPurge(r);
      // 1.7.0: logged only when something went, not once a minute for nothing.
      if (r.pairings + r.nonces + r.messages > 0) app.log.info(r, 'purge');
    },
    (e: Error) => app.log.error({ err: e.message }, 'purge failed'),
  );
}, PURGE_INTERVAL_MS);

let stopping = false;
async function shutdown() {
  // A second signal while stopping exits at once.
  if (stopping) process.exit(1);
  stopping = true;
  setTimeout(() => process.exit(1), SHUTDOWN_TIMEOUT_MS).unref();
  clearInterval(purge);
  await app.close();
  push.close();
  await store.close();
  process.exit(0);
}
process.on('SIGTERM', shutdown);
process.on('SIGINT', shutdown);

await app.listen({ port: cfg.port, host: cfg.host });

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
const app = await buildApp({ store, push, google, releases, remoteConfig, detections, logger: true, trustProxy: cfg.trustProxy });

const purge = setInterval(() => {
  store.purge(Date.now()).then(
    (r) => app.log.info(r, 'purge'),
    (e: Error) => app.log.error({ err: e.message }, 'purge failed'),
  );
}, PURGE_INTERVAL_MS);

async function shutdown() {
  clearInterval(purge);
  await app.close();
  push.close();
  await store.close();
  process.exit(0);
}
process.on('SIGTERM', shutdown);
process.on('SIGINT', shutdown);

await app.listen({ port: cfg.port, host: cfg.host });

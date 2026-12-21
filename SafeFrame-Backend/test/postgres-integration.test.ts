// Runs the same behaviour suite against PostgreSQL. Needs DATABASE_URL (CI Postgres service, or
// `docker compose up -d db` locally); skipped otherwise.
import { describe, it } from 'vitest';
import postgres from 'postgres';
import { runMigrations } from '../src/database/run-db-migrations.js';
import { PgStore } from '../src/database/postgres-store.js';
import { apiSuite } from './shared-api-tests.js';
import { pinSuite } from './shared-pin-tests.js';
import { gdprStoreSuite } from './shared-gdpr-store-tests.js';
// Dispatcher bridge (demo) — ADD-ONLY
import { dispatcherBridgeStoreSuite } from './shared-dispatcher-bridge-store-tests.js';

const url = process.env.DATABASE_URL;

if (!url) {
  describe.skip('relay API (PgStore)', () => it('needs DATABASE_URL', () => {}));
} else {
  const fresh = async () => {
    const sql = postgres(url, { onnotice: () => {} });
    await sql`DROP SCHEMA IF EXISTS public CASCADE`;
    await sql`DROP SCHEMA IF EXISTS drizzle CASCADE`;
    await sql`CREATE SCHEMA public`;
    await sql.end();
    await runMigrations(url, true); // dry run must succeed and leave nothing behind
    await runMigrations(url);
    return new PgStore(url);
  };
  apiSuite('relay API (PgStore)', fresh);
  pinSuite('family PIN at pairing (PgStore)', fresh);
  gdprStoreSuite('GDPR store methods (PgStore)', fresh);
  dispatcherBridgeStoreSuite('dispatcher bridge store (PgStore)', fresh);
}

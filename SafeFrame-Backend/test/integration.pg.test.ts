// Runs the same behaviour suite against PostgreSQL. Needs DATABASE_URL (CI Postgres service, or
// `docker compose up -d db` locally); skipped otherwise.
import { describe, it } from 'vitest';
import postgres from 'postgres';
import { runMigrations } from '../src/migrate.js';
import { PgStore } from '../src/store/pg.js';
import { apiSuite } from './api.suite.js';
import { pinSuite } from './pin.suite.js';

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
}

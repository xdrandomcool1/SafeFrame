// Runs the same behaviour suite against PostgreSQL. Needs DATABASE_URL (CI Postgres service, or
// `docker compose up -d db` locally); skipped otherwise.
import { describe, expect, it } from 'vitest';
import postgres from 'postgres';
import { runMigrations } from '../src/database/run-db-migrations.js';
import { PgStore } from '../src/database/postgres-store.js';
import { apiSuite } from './shared-api-tests.js';
import { pinSuite } from './shared-pin-tests.js';
import { gdprStoreSuite } from './shared-gdpr-store-tests.js';
// Dispatcher bridge (demo) — ADD-ONLY
import { dispatcherBridgeStoreSuite } from './shared-dispatcher-bridge-store-tests.js';
import { dispatcherCaseStoreSuite } from './shared-dispatcher-case-store-tests.js';
import { dispatcherAccessStoreSuite } from './shared-dispatcher-access-store-tests.js';

const url = process.env.DATABASE_URL;

// A CI job without a database must fail, not skip: that is how this suite went unrun before.
if (!url && process.env.CI) throw new Error('DATABASE_URL is required in CI');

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
  dispatcherAccessStoreSuite('dispatcher access store (PgStore)', fresh);
  dispatcherCaseStoreSuite('dispatcher case store (PgStore)', fresh);

  describe('mailbox cursor order and witness purge (PgStore)', () => {
    it('an insert waits for the uncommitted one before it in the same family only', async () => {
      const store = await fresh();
      const other = postgres(url, { max: 1, onnotice: () => {} });
      const row = (id: string, familyId: string) => ({ id, familyId, sender: 'devA', envelope: '{}', expiresAt: 9_999_999_999_999 });
      try {
        await store.createFamily('fam1', 1);
        await store.createFamily('fam2', 1);
        let second: Promise<number | null> | undefined;
        const first = await other.begin(async (tx) => {
          // What a concurrent insertMessage holds between its INSERT and its COMMIT.
          await tx`SELECT pg_advisory_xact_lock(hashtext('fam1'))`;
          const [r] = await tx`
            INSERT INTO messages (id, family_id, sender, envelope, expires_at)
            VALUES ('m1', 'fam1', 'devA', '{}', 9999999999999) RETURNING cursor`;
          second = store.insertMessage(row('m2', 'fam1'));
          expect(await store.insertMessage(row('m3', 'fam2'))).not.toBeNull();
          await new Promise((done) => setTimeout(done, 300));
          expect(await store.messagesSince('fam1', 'devB', 0, 10)).toEqual([]);
          return Number(r!.cursor);
        });
        expect(await second).toBeGreaterThan(first);
        expect((await store.messagesSince('fam1', 'devB', 0, 10)).map((m) => m.id)).toEqual(['m1', 'm2']);
      } finally {
        await other.end();
        await store.close();
      }
    });

    it('a repeated id still returns null', async () => {
      const store = await fresh();
      try {
        await store.createFamily('fam1', 1);
        const m = { id: 'm1', familyId: 'fam1', sender: 'devA', envelope: '{}', expiresAt: 9_999_999_999_999 };
        expect(await store.insertMessage(m)).not.toBeNull();
        expect(await store.insertMessage(m)).toBeNull();
      } finally {
        await store.close();
      }
    });

    it('deleting a witness report removes its chat', async () => {
      const store = await fresh();
      try {
        await store.insertWitnessReport({ id: 'r1', incidentId: null, lat: 1, lon: 1, description: null, photoPath: '', photoMime: 'image/jpeg', createdAt: 1 });
        await store.insertDispatcherChat({ id: 'c1', incidentId: null, reportId: 'r1', senderType: 'witness', senderName: 'x', message: 'x', createdAt: 1 });
        await store.deleteWitnessReports(['r1']);
        expect(await store.getWitnessReport('r1')).toBeNull();
        expect(await store.listWitnessChat('r1')).toEqual([]);
      } finally {
        await store.close();
      }
    });
  });
}

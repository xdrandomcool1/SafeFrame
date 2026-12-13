import { randomBytes } from 'node:crypto';
import { fileURLToPath } from 'node:url';
import { migrate } from 'drizzle-orm/postgres-js/migrator';
import postgres from 'postgres';
import { PgStore } from './postgres-store.js';

const migrationsFolder = fileURLToPath(new URL('../../drizzle', import.meta.url));

async function apply(url: string) {
  const store = new PgStore(url);
  try {
    await migrate(store.db, { migrationsFolder });
  } finally {
    await store.close();
  }
}

/**
 * Applies ./drizzle migrations. `dryRun` applies them to a throwaway database on the same server
 * (needs CREATEDB) and drops it, so CI can prove the migrations run without touching real data.
 */
export async function runMigrations(url: string, dryRun = false) {
  if (!dryRun) return apply(url);
  const name = `safeframe_dryrun_${randomBytes(4).toString('hex')}`;
  const admin = postgres(url, { max: 1, onnotice: () => {} });
  await admin.unsafe(`CREATE DATABASE ${name}`);
  try {
    const target = new URL(url);
    target.pathname = `/${name}`;
    await apply(target.toString());
  } finally {
    await admin.unsafe(`DROP DATABASE IF EXISTS ${name} WITH (FORCE)`);
    await admin.end();
  }
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const url = process.env.DATABASE_URL ?? (process.env.DATABASE_URL_FILE && (await import('node:fs')).readFileSync(process.env.DATABASE_URL_FILE, 'utf8').trim());
  if (!url) throw new Error('DATABASE_URL is required');
  const dryRun = process.argv.includes('--dry-run');
  await runMigrations(url, dryRun);
  console.log(dryRun ? 'migrations OK (dry run, throwaway database dropped)' : 'migrations applied');
}

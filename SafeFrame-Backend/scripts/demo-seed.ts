/**
 * demo-seed.ts — kiírja a diszpécser demo adatait a data/demo-seed.json fájlba.
 *
 *   npx tsx scripts/demo-seed.ts
 *
 * A szerver SF_DEMO_MODE=true mellett induláskor tölti be a fájlt. Idempotens: a fájl felülíródik.
 * Az adatok a scripts/lib/demo-data.ts-ben vannak.
 */
import { mkdirSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { buildDemoSeed } from './lib/demo-data.js';

const file = join(dirname(fileURLToPath(import.meta.url)), '..', 'data', 'demo-seed.json');
const seed = buildDemoSeed();
mkdirSync(dirname(file), { recursive: true });
writeFileSync(file, JSON.stringify(seed, null, 2) + '\n', 'utf8');

const open = seed.incidents.filter((i) => i.status === 'active').length;
console.log(`[seed] ${file}`);
console.log(
  `[seed] ${open} nyitott és ${seed.incidents.length - open} lezárt eset, ` +
    `${seed.witnessReports.length} szemtanú-jelentés, ${seed.chatMessages.length} chat üzenet`,
);

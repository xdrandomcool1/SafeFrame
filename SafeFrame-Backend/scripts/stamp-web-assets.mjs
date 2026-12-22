/* global process, console */
// Stamps every "/static/*.css|js" reference in web/*.html with a hash of the file: `?v=1a2b3c4d5e`.
//
// Cloudflare keeps CSS and JS in the browser for 4 hours, while the pages are revalidated at once.
// Without the stamp a browser that visited before a deploy draws the new page with the old
// stylesheet. Run after editing anything under web/static: `npm run stamp:web`.
// test/web-asset-versions.test.ts fails while a stamp is stale.
import { createHash } from 'node:crypto';
import { readFileSync, readdirSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const web = join(dirname(fileURLToPath(import.meta.url)), '..', 'web');
const reference = /((?:href|src)="\/static\/)([^"?]+\.(?:css|js))(?:\?v=[0-9a-f]*)?(")/g;

/** The same hash on every checkout: line endings are not part of it. */
function stamp(file) {
  const text = readFileSync(join(web, 'static', file), 'utf8').replace(/\r\n/g, '\n');
  return createHash('sha256').update(text).digest('hex').slice(0, 10);
}

/** Every page with its stamps brought up to date; `changed` says whether the file differs. */
export function stampedPages() {
  return readdirSync(web)
    .filter((name) => name.endsWith('.html'))
    .map((name) => {
      const before = readFileSync(join(web, name), 'utf8');
      const after = before.replace(reference, (_, head, file, tail) => `${head}${file}?v=${stamp(file)}${tail}`);
      return { name, path: join(web, name), after, changed: after !== before };
    });
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  for (const page of stampedPages()) {
    if (!page.changed) continue;
    writeFileSync(page.path, page.after);
    console.log(`stamped ${page.name}`);
  }
}

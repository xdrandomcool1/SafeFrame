import { describe, expect, it } from 'vitest';
// @ts-expect-error plain JavaScript without types
import { stampedPages } from '../scripts/stamp-web-assets.mjs';

describe('website asset versions', () => {
  it('every page asks for the CSS and JS that are in the repository (npm run stamp:web)', () => {
    const pages = stampedPages() as { name: string; changed: boolean; after: string }[];
    expect(pages.filter((p) => p.changed).map((p) => p.name)).toEqual([]);
    expect(pages.find((p) => p.name === 'index.html')?.after).toMatch(/\/static\/site\.css\?v=[0-9a-f]{10}"/);
  });
});

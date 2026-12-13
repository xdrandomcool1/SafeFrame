/* global document */
// Renders the site's raster icons from vector sources: web/static/apple-touch-icon.png (180x180)
// and web/static/og-image.jpg (1200x630, the link preview in Messenger, Viber, Facebook).
// The fonts and images come from web/static, so the picture matches the page.
//
//   node scripts/render-website-images.mjs      (needs Playwright with Chromium on the machine)
//
// Run it again after changing the mark, the tagline or the palette, and commit the two files.
import { readFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { dirname, extname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const require = createRequire(import.meta.url);
const { chromium } = require('playwright');

const root = join(dirname(fileURLToPath(import.meta.url)), '..', 'web', 'static');
// Inlined as data: URLs: a page made with setContent may not load file:// URLs.
const TYPES = { '.woff': 'font/woff', '.webp': 'image/webp', '.png': 'image/png' };
const asset = (p) => `data:${TYPES[extname(p)]};base64,${readFileSync(join(root, p)).toString('base64')}`;
const shield =
  'M512 196 C624 250 716 268 796 272 L796 516 C796 690 676 800 512 862 C348 800 228 690 228 516 L228 272 C308 268 400 250 512 196 Z';

const fonts = `
@font-face { font-family: Inter; src: url('${asset('fonts/inter-var.woff')}') format('woff'); font-weight: 100 900; }
@font-face { font-family: Anton; src: url('${asset('fonts/anton.woff')}') format('woff'); }
html, body { margin: 0; }`;

// Full-bleed square: iOS rounds the corners itself.
const touchIcon = `<!doctype html><html><head><style>${fonts}
body { width: 180px; height: 180px; background: #f1ede3; display: grid; place-items: center; }
svg { width: 96px; height: 108px; }
</style></head><body><svg viewBox="200 180 624 704"><path d="${shield}" fill="#0e1310"/></svg></body></html>`;

const ogImage = `<!doctype html><html lang="hu"><head><style>${fonts}
body {
  width: 1200px; height: 630px; overflow: hidden; position: relative;
  background: radial-gradient(70% 90% at 78% 30%, #2b3a2c 0%, #18211b 45%, #0e1310 100%);
  color: #f1ede3; font-family: Inter, sans-serif;
}
.arch { position: absolute; right: 30px; bottom: -40px; height: 640px; }
.grain { position: absolute; inset: 0; background: url('${asset('img/grain.png')}'); opacity: .16; mix-blend-mode: overlay; }
.copy { position: absolute; left: 80px; top: 92px; width: 600px; }
.mark { display: flex; align-items: center; gap: 18px; }
.mark i { width: 64px; height: 64px; border-radius: 17px; background: #f1ede3; display: grid; place-items: center; }
.mark svg { width: 32px; height: 36px; }
.mark b { font-family: Anton, sans-serif; font-weight: 400; font-size: 46px; letter-spacing: .02em; text-transform: uppercase; }
h1 { margin: 64px 0 0; font-size: 76px; line-height: .98; font-weight: 650; letter-spacing: -.045em; }
p { margin: 30px 0 0; font-size: 26px; max-width: 560px; line-height: 1.35; color: rgb(241 237 227 / .78); }
.terra { position: absolute; left: 80px; bottom: 70px; width: 72px; height: 6px; border-radius: 3px; background: #c96f4f; }
</style></head><body>
<img class="arch" src="${asset('img/arch-tall.webp')}" alt="">
<div class="grain"></div>
<div class="copy">
  <div class="mark"><i><svg viewBox="200 180 624 704"><path d="${shield}" fill="#0e1310"/></svg></i><b>SafeFrame</b></div>
  <h1>Védett képernyő,<br>nyugodt szülő.</h1>
  <p>Gyermekvédelem Android-telefonra. A képernyőt a telefon maga elemzi, a kép nem hagyja el a készüléket.</p>
</div>
<i class="terra"></i>
</body></html>`;

const browser = await chromium.launch();
try {
  for (const [html, w, h, out] of [
    [touchIcon, 180, 180, 'apple-touch-icon.png'],
    [ogImage, 1200, 630, 'og-image.jpg'],
  ]) {
    const page = await browser.newPage({ viewport: { width: w, height: h }, deviceScaleFactor: 1 });
    await page.setContent(html, { waitUntil: 'load' });
    await page.evaluate(() => document.fonts.ready);
    // The preview photo as JPEG: a PNG of the arch is over 1 MB, too slow on a phone's data plan.
    const jpeg = out.endsWith('.jpg');
    await page.screenshot({ path: join(root, out), type: jpeg ? 'jpeg' : 'png', ...(jpeg ? { quality: 84 } : {}) });
    await page.close();
  }
} finally {
  await browser.close();
}

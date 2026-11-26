import type { DownloadCounter } from './downloads.js';
import type { ReleaseSource } from './releases.js';

/**
 * The relay's public status surface (relay 1.10.0): a JSON document for monitors and the download
 * page, and two small HTML pages built from the same values.
 *
 * Kept out of `app.ts` on purpose: the route file only registers routes, and everything that turns
 * a number into HTML lives here. Nothing in this module reads a store, a secret or a device.
 */

export interface StatusDocument {
  ok: true;
  version: string;
  uptimeSeconds: number;
  app: {
    published: boolean;
    versionCode: number | null;
    versionName: string | null;
    /** A universal (all-ABI) build of the stable version is published. */
    universal: boolean;
    /** A canary build is published and its APK is complete. */
    canary: boolean;
    /** A percentage rollout of the canary is staged. */
    rollout: boolean;
  };
  downloads: {
    /** True when the count is on disk (a releases directory); false = this run only. */
    persistent: boolean;
    total: number;
    /** APKs served to phones self-updating (`/app/android/apk/:versionCode`). */
    release: number;
    /** APKs served from the download page (`/app/android/universal/:versionCode`). */
    universal: number;
    /** ISO time of the first counted download, or null. */
    since: string | null;
  };
}

export interface StatusInput {
  version: string;
  startedAt: number;
  now: () => number;
  releases: ReleaseSource | undefined;
  downloads: DownloadCounter;
}

/**
 * Builds the document `GET /status` answers. Deliberately small — a version, an uptime, what app
 * release is live and the download count. No device, family, token, path or file name.
 */
export async function buildStatusDocument(input: StatusInput): Promise<StatusDocument> {
  const all = await input.releases?.releases();
  const stable = all?.stable ?? null;
  // The counts that were on disk, read once at startup: waiting here keeps the first answer from
  // reporting zero on a relay that has been counting for weeks.
  await input.downloads.ready();
  return {
    ok: true,
    version: input.version,
    uptimeSeconds: Math.floor((input.now() - input.startedAt) / 1000),
    app: {
      published: stable !== null,
      versionCode: stable?.versionCode ?? null,
      versionName: stable?.versionName ?? null,
      universal: all?.universal != null,
      canary: all?.canary != null,
      rollout: all?.rollout != null,
    },
    downloads: input.downloads.totals(),
  };
}

/**
 * The same numbers as a page, so the download page's count is readable with JavaScript switched
 * off. Only validated values are interpolated: numbers, an ISO timestamp, and a `versionName` the
 * manifest schema has already pinned to `[0-9A-Za-z.+-]`.
 */
export function statusPage(doc: StatusDocument): string {
  const downloads = doc.downloads.persistent
    ? doc.downloads.total.toLocaleString('hu-HU')
    : `${doc.downloads.total.toLocaleString('hu-HU')} <span class="meta">(csak ebben a futásban)</span>`;
  const since = doc.downloads.since ? doc.downloads.since.slice(0, 10) : '—';
  const appLine = doc.app.published
    ? `${doc.app.versionName ?? ''} (build ${doc.app.versionCode ?? 0})${doc.app.universal ? ' · univerzális APK kint' : ''}`
    : 'nincs kint';
  return `<!doctype html><html lang="hu"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="robots" content="noindex"><title>SafeFrame — rendszerállapot</title>
<meta name="color-scheme" content="dark"><meta name="theme-color" content="#03050F">
<link rel="stylesheet" href="/static/style.css"></head>
<body><div class="wrap"><main>
<p class="eyebrow">Rendszerállapot</p>
<h1>Ez a szerver <em>ennyit</em> adott ki.</h1>
<p class="lede">Ugyanez az adat gépnek olvashatóan a <code class="mono">/status</code> címen van.</p>
<div class="frame"><div class="inner">
<table><tbody>
<tr><th scope="row">Letöltés indult</th><td class="mono">${downloads}</td></tr>
<tr><th scope="row">Mérés kezdete</th><td class="mono">${since}</td></tr>
<tr><th scope="row">Ebből önfrissítés</th><td class="mono">${doc.downloads.release.toLocaleString('hu-HU')}</td></tr>
<tr><th scope="row">Ebből letöltő oldal</th><td class="mono">${doc.downloads.universal.toLocaleString('hu-HU')}</td></tr>
<tr><th scope="row">Legfrissebb app</th><td class="mono">${appLine}</td></tr>
<tr><th scope="row">Relay verzió</th><td class="mono">${doc.version}</td></tr>
<tr><th scope="row">Üzemidő</th><td class="mono">${Math.floor(doc.uptimeSeconds / 3600)} óra</td></tr>
</tbody></table>
<div class="actions">
<a class="btn ghost" href="/">Vissza a letöltő oldalra</a>
</div>
</div></div>
</main></div></body></html>`;
}

/**
 * `/letoltes` with nothing published. A page, not `{"error":"no_release"}`: the link sits on the
 * download page, so whoever follows it is a person. Same treatment as `/admin` without a token.
 */
export function noReleasePage(): string {
  return `<!doctype html><html lang="hu"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="robots" content="noindex"><title>SafeFrame — nincs kiadás</title>
<meta name="color-scheme" content="dark"><meta name="theme-color" content="#03050F">
<link rel="stylesheet" href="/static/style.css"></head>
<body><div class="wrap"><main>
<p class="eyebrow">Letöltés</p>
<h1>Most <em>nincs</em> kint kiadás.</h1>
<p class="lede">Ezen a szerveren pillanatnyilag nincs közzétett APK. Próbáld újra később, vagy kérdezd
meg azt, akitől a linket kaptad.</p>
<p><a class="btn ghost" href="/">Vissza a letöltő oldalra</a></p>
</main></div></body></html>`;
}

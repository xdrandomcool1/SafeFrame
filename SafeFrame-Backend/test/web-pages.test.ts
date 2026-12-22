import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { runInNewContext } from 'node:vm';
import { describe, expect, it } from 'vitest';

/**
 * Relay 1.13.0: the browser scripts of /admin and the download page, run against a minimal fake
 * DOM (no browser, no extra dependency). Only what these scripts touch is faked: elements by id,
 * class lists, attributes, text, listeners, sessionStorage, fetch and XMLHttpRequest.
 */

const web = join(dirname(fileURLToPath(import.meta.url)), '..', 'web');

class FakeElement {
  textContent = '';
  value = '';
  hidden = false;
  href = '';
  files: unknown[] = [];
  style: Record<string, string> = {};
  private attrs = new Map<string, string>();
  private listeners = new Map<string, ((e: unknown) => void)[]>();
  private classes: Set<string>;
  child: FakeElement | null = null;

  constructor(
    public id: string,
    classes: string[],
    attrs: Record<string, string>,
  ) {
    this.classes = new Set(classes);
    for (const [k, v] of Object.entries(attrs)) this.attrs.set(k, v);
  }
  get className() { return [...this.classes].join(' '); }
  set className(v: string) { this.classes = new Set(v.split(/\s+/).filter(Boolean)); }
  classList = {
    add: (c: string) => { this.classes.add(c); },
    remove: (c: string) => { this.classes.delete(c); },
    contains: (c: string) => this.classes.has(c),
    toggle: (c: string, on?: boolean) => {
      const want = on ?? !this.classes.has(c);
      if (want) this.classes.add(c);
      else this.classes.delete(c);
    },
  };
  getAttribute(k: string) { return this.attrs.has(k) ? this.attrs.get(k)! : null; }
  setAttribute(k: string, v: string) { this.attrs.set(k, v); }
  removeAttribute(k: string) { this.attrs.delete(k); }
  addEventListener(type: string, fn: (e: unknown) => void) {
    this.listeners.set(type, [...(this.listeners.get(type) ?? []), fn]);
  }
  dispatch(type: string, extra: Record<string, unknown> = {}) {
    for (const fn of this.listeners.get(type) ?? []) fn({ preventDefault() {}, ...extra });
  }
  click() { this.dispatch('click'); }
  querySelector() { return (this.child ??= new FakeElement('', [], {})); }
  querySelectorAll() { return []; }
  appendChild(c: FakeElement) { return c; }
}

/** Every element with an id in the page, with its initial classes and aria-disabled. */
function fakeDocument(html: string) {
  const byId = new Map<string, FakeElement>();
  for (const m of html.matchAll(/<[a-z0-9]+\b([^>]*\bid="([^"]+)"[^>]*)>/gi)) {
    const attrs = m[1]!;
    const cls = /\bclass="([^"]*)"/.exec(attrs)?.[1]?.split(/\s+/).filter(Boolean) ?? [];
    const aria = /\baria-disabled="([^"]*)"/.exec(attrs)?.[1];
    const data = Object.fromEntries([...attrs.matchAll(/\b(data-[a-z-]+)="([^"]*)"/g)].map((d) => [d[1]!, d[2]!]));
    const node = new FakeElement(m[2]!, cls, { ...data, ...(aria ? { 'aria-disabled': aria } : {}) });
    node.hidden = /(?:^|\s)hidden(?=[\s=]|$)/.test(attrs);
    byId.set(m[2]!, node);
  }
  return {
    byId,
    document: {
      hidden: false,
      documentElement: new FakeElement('html', [], {}),
      getElementById: (id: string) => byId.get(id) ?? null,
      querySelector: () => null,
      querySelectorAll: () => [],
      createElement: () => new FakeElement('', [], {}),
      addEventListener() {},
    },
  };
}

function memoryStorage(initial: Record<string, string> = {}) {
  const m = new Map(Object.entries(initial));
  return {
    map: m,
    getItem: (k: string) => (m.has(k) ? m.get(k)! : null),
    setItem: (k: string, v: string) => { m.set(k, String(v)); },
    removeItem: (k: string) => { m.delete(k); },
  };
}

type Answer = { status: number; body?: unknown } | 'offline';
const respond = (a: Answer) =>
  a === 'offline'
    ? Promise.reject(new TypeError('Failed to fetch'))
    : Promise.resolve({
        ok: a.status >= 200 && a.status < 300,
        status: a.status,
        json: () => (a.body === undefined ? Promise.reject(new Error('no body')) : Promise.resolve(a.body)),
      });

const settle = async () => { for (let i = 0; i < 10; i++) await new Promise((r) => setTimeout(r, 0)); };

function scriptOf(html: string) {
  const m = /<script>\s*([\s\S]*?)<\/script>\s*<\/body>/.exec(html);
  if (!m) throw new Error('inline script not found');
  return m[1]!;
}

// ------------------------------------------------------------------------------------- /admin

const ADMIN_HTML = readFileSync(join(web, 'admin.html'), 'utf8');
const TOKEN_KEY = 'safeframe.admin.token';
const CURRENT = { admin: true, current: { versionCode: 70, versionName: '2.17.0', size: 30_000_000 } };

function bootAdmin(answer: (path: string) => Answer, saved?: string) {
  const { byId, document } = fakeDocument(ADMIN_HTML);
  // 1.19.2: the admin page keeps its token in sessionStorage, not localStorage.
  const sessionStorage = memoryStorage(saved ? { [TOKEN_KEY]: saved } : {});
  const xhrs: FakeXhr[] = [];
  class FakeXhr {
    headers: Record<string, string> = {};
    timeout = 0;
    upload = { addEventListener() {} };
    listeners: Record<string, () => void> = {};
    sent = false;
    status = 0;
    responseText = '';
    constructor() { xhrs.push(this); }
    open() {}
    setRequestHeader(k: string, v: string) { this.headers[k] = v; }
    addEventListener(type: string, fn: () => void) { this.listeners[type] = fn; }
    send() { this.sent = true; }
  }
  const calls: string[] = [];
  runInNewContext(scriptOf(ADMIN_HTML), {
    document,
    sessionStorage,
    fetch: (path: string) => { calls.push(path); return respond(answer(path)); },
    XMLHttpRequest: FakeXhr,
    FormData: class { append() {} },
    Object,
    Math,
    JSON,
    Error,
  });
  const el = (id: string) => byId.get(id)!;
  const login = async (token: string) => {
    el('token').value = token;
    el('login').click();
    await settle();
  };
  return { el, sessionStorage, xhrs, calls, login };
}

describe('/admin login (relay 1.13.0)', () => {
  const hidden = (e: FakeElement) => e.classList.contains('hidden');

  it.each([
    ['a wrong token', { status: 401, body: { error: 'unauthorized' } }, 'Hibás vagy hiányzó token.'],
    ['a lock-out', { status: 429, body: { error: 'too_many_attempts' } }, 'Túl sok hibás token'],
    ['an unreachable server', 'offline' as const, 'A szerver most nem érhető el'],
    ['a server error', { status: 502 }, 'http_502'],
  ])('stays on the login card and stores nothing after %s', async (_name, answer, text) => {
    const page = bootAdmin(() => answer as Answer);
    await page.login('rossz-token');
    expect(hidden(page.el('login-frame'))).toBe(false);
    expect(hidden(page.el('app'))).toBe(true);
    expect(page.sessionStorage.map.size).toBe(0);
    expect(page.el('login-msg').textContent).toContain(text);
  });

  it('opens the page and keeps the token only after the server accepted it', async () => {
    const page = bootAdmin(() => ({ status: 200, body: CURRENT }));
    await page.login('jo-token');
    expect(hidden(page.el('login-frame'))).toBe(true);
    expect(hidden(page.el('app'))).toBe(false);
    expect(page.sessionStorage.getItem(TOKEN_KEY)).toBe('jo-token');
    expect(page.el('cur-version').textContent).toBe('2.17.0');
    // the picker hints name the live version, not a hard-coded one
    expect(page.el('hint-release').textContent).toContain('2.17.0 (build 70)');
  });

  it('forgets a saved token the server refuses, and keeps it when the server is only unreachable', async () => {
    const refused = bootAdmin(() => ({ status: 401, body: { error: 'unauthorized' } }), 'regi-token');
    await settle();
    expect(refused.sessionStorage.getItem(TOKEN_KEY)).toBeNull();
    expect(refused.el('app').classList.contains('hidden')).toBe(true);

    const offline = bootAdmin(() => 'offline', 'regi-token');
    await settle();
    expect(offline.sessionStorage.getItem(TOKEN_KEY)).toBe('regi-token');
    expect(offline.el('app').classList.contains('hidden')).toBe(true);
    expect(offline.el('login-msg').textContent).toContain('nem érhető el');
  });
});

describe('/admin upload (relay 1.13.0)', () => {
  async function ready() {
    const page = bootAdmin(() => ({ status: 200, body: CURRENT }));
    await page.login('jo-token');
    return page;
  }
  const pick = (page: Awaited<ReturnType<typeof ready>>, name: string) => {
    const input = page.el('file-release');
    input.files = [{ name, size: 1234 }];
    input.dispatch('change');
  };

  it('starts one upload however often the button is clicked while it runs', async () => {
    const page = await ready();
    pick(page, 'SafeFrame-v2.18.0.apk');
    page.el('up-release').click();
    page.el('up-release').click();
    page.el('up-release').click();
    expect(page.xhrs.filter((x) => x.sent)).toHaveLength(1);
    expect(page.xhrs[0]!.timeout).toBeGreaterThan(0);

    // the upload fails on the network: the button works again and a second try is one more POST
    page.xhrs[0]!.listeners.error!();
    expect(page.el('msg-release').textContent).toContain('nem érhető el');
    page.el('up-release').click();
    expect(page.xhrs.filter((x) => x.sent)).toHaveLength(2);
  });

  it('never sends a file that is not an .apk', async () => {
    const page = await ready();
    pick(page, 'notes.txt');
    expect(page.el('up-release').getAttribute('aria-disabled')).toBe('true');
    page.el('up-release').click();
    expect(page.xhrs).toHaveLength(0);
  });

  it('ends a timed-out upload with a message instead of a stuck progress bar', async () => {
    const page = await ready();
    pick(page, 'SafeFrame-v2.18.0.apk');
    page.el('up-release').click();
    page.xhrs[0]!.listeners.timeout!();
    expect(page.el('prog-release').classList.contains('on')).toBe(false);
    expect(page.el('msg-release').textContent).toContain('túl sokáig');
    expect(page.el('up-release').getAttribute('aria-disabled')).toBeNull();
  });
});

// ------------------------------------------------------------------------------ download page

const INDEX_HTML = readFileSync(join(web, 'index.html'), 'utf8');
const SITE_JS = readFileSync(join(web, 'static', 'site.js'), 'utf8');

function bootSite(
  answer: (path: string, init?: { method?: string }) => Answer,
  env: {
    narrow?: boolean;
    reduce?: boolean;
    width?: number;
    dpr?: number;
    connection?: { saveData?: boolean; effectiveType?: string; downlink?: number };
  } = {},
) {
  const { byId, document } = fakeDocument(INDEX_HTML);
  byId.get('build-chip')!.textContent = 'Android';
  // No `html.motion`: the choreography stays off, only the release data loads.
  const window = {
    addEventListener() {},
    navigator: { connection: env.connection },
    innerWidth: env.width ?? 1280,
    devicePixelRatio: env.dpr ?? 1,
    matchMedia: (q: string) => ({
      matches: (!!env.narrow && q.includes('max-width: 820px')) || (!!env.reduce && q.includes('reduce')),
      addEventListener() {},
    }),
  };
  runInNewContext(SITE_JS, {
    window,
    document,
    fetch: (path: string, init?: { method?: string }) => respond(answer(path, init)),
    Math,
    Error,
    String,
  });
  return (id: string) => byId.get(id)!;
}

describe('download page release data (relay 1.13.0)', () => {
  it('shows no version number before the data arrives, even without JavaScript', () => {
    expect(INDEX_HTML).toContain('<span class="chip" id="build-chip">Android</span>');
    expect(INDEX_HTML).not.toMatch(/\b2\.9\.0\b/);
  });

  it.each([
    ['no release (404)', { status: 404, body: { error: 'no_release' } }],
    ['a server error (500)', { status: 500 }],
    ['an unreachable server', 'offline' as const],
  ])('says the version is unavailable on %s instead of loading forever', async (_name, answer) => {
    const el = bootSite((path) => (path === '/status' ? { status: 200, body: {} } : (answer as Answer)));
    await settle();
    expect(el('meta').textContent).toBe('a verzió most nem érhető el');
    expect(el('build-chip').textContent).toBe('Android');
  });

  it('fills in the live release', async () => {
    const info = {
      versionCode: 70, versionName: '2.17.0', size: 31_000_000, notes: '', file: 'SafeFrame-v2.17.0-universal.apk',
      sha256: 'ab'.repeat(32), downloadPath: '/app/android/universal/70', abis: ['arm64-v8a'],
    };
    const el = bootSite((path) => (path === '/status' ? { status: 200, body: {} } : { status: 200, body: info }));
    await settle();
    expect(el('version').textContent).toBe('2.17.0');
    expect(el('build-chip').textContent).toBe('v2.17.0');
    expect(el('meta').textContent).toContain('build 70');
  });
});

describe('the "Próbáld ki" button (relay 1.16.1)', () => {
  const release = (path: string): Answer => (path === '/status' ? { status: 200, body: {} } : { status: 404 });

  it('starts hidden in the page itself, so it never shows without the demo', () => {
    expect(INDEX_HTML).toMatch(/<a class="btn btn--glass" id="try-demo" href="\/demo" hidden/);
  });

  it('shows once /demo answers a HEAD request', async () => {
    const methods: string[] = [];
    const el = bootSite((path, init) => {
      if (path !== '/demo') return release(path);
      methods.push(init?.method ?? 'GET');
      return { status: 200 };
    });
    await settle();
    expect(methods).toEqual(['HEAD']);
    expect(el('try-demo').hidden).toBe(false);
  });

  it.each([
    ['no demo on this relay (404)', { status: 404 } as Answer],
    ['a server error (500)', { status: 500 } as Answer],
    ['an unreachable server', 'offline' as const],
  ])('stays hidden on %s', async (_name, answer) => {
    const el = bootSite((path) => (path === '/demo' ? answer : release(path)));
    await settle();
    expect(el('try-demo').hidden).toBe(true);
  });
});

describe('Gyakori kérdések (relay 1.16.1)', () => {
  it('is reachable from the header and answers without JavaScript', () => {
    expect(INDEX_HTML).toContain('<a href="#gyik">Kérdések</a>');
    expect(INDEX_HTML).toContain('<section class="faq" id="gyik"');
    const questions = INDEX_HTML.match(/<details class="qa"/g) ?? [];
    expect(questions.length).toBeGreaterThanOrEqual(6);
    // Every question has a summary and an answer; nothing in the section needs a script.
    expect((INDEX_HTML.match(/<summary>/g) ?? []).length).toBe(questions.length);
  });
});

describe('the film under the opening (relay 1.17.1)', () => {
  const SMALL = '/static/film/safeframe-film-540.mp4';
  const LARGE = '/static/film/safeframe-film-720.mp4';
  const others = (path: string): Answer => (path === '/status' ? { status: 200, body: {} } : { status: 404 });
  const section = /<section class="vhero"[^>]*>[\s\S]*?<\/section>/.exec(INDEX_HTML)?.[0] ?? '';

  it('follows the opening, muted, and never loops or loads by itself', () => {
    const film = INDEX_HTML.indexOf('<section class="vhero"');
    expect(film).toBeGreaterThan(INDEX_HTML.indexOf('<section class="hero"'));
    expect(film).toBeLessThan(INDEX_HTML.indexOf('<section class="trip"'));
    const video = /<video\b[^>]*>/.exec(section)?.[0] ?? '';
    expect(video).toMatch(/\smuted\s/);
    expect(video).toContain('preload="none"');
    expect(video).not.toMatch(/\s(autoplay|loop)[\s>=]/);
    expect(video).not.toMatch(/\ssrc=/);
    // The people in the film are generated, and the parent's signals need a connection: both said.
    expect(section).toContain('mesterséges intelligenciával');
    expect(section).toContain('amikor a telefonnak van kapcsolata');
  });

  type Env = Parameters<typeof bootSite>[1];
  async function boot(answer: Answer, env: Env = {}) {
    const methods: string[] = [];
    // The video element's media API, as far as site.js uses it.
    const media = { paused: true, ended: false, muted: true, loop: true, currentTime: 12, plays: 0 };
    const el = bootSite((path, init) => {
      if (path !== SMALL) return others(path);
      methods.push(init?.method ?? 'GET');
      return answer;
    }, env);
    const video = el('film-video') as FakeElement & Record<string, unknown>;
    Object.assign(video, media, {
      play() { video.plays = (video.plays as number) + 1; video.paused = false; return Promise.resolve(); },
      pause() { video.paused = true; },
    });
    await settle();
    return { el, video, methods };
  }

  it.each([
    ['no film on this relay (404)', { status: 404 } as Answer],
    ['an unreachable server', 'offline' as const],
  ])('hides itself on %s', async (_name, answer) => {
    const { el, video } = await boot(answer);
    expect(el('film').hidden).toBe(true);
    expect(video.plays).toBe(0);
  });

  it('starts once, muted, without a loop, the 720p file on a wide screen', async () => {
    const { el, video, methods } = await boot({ status: 200 });
    expect(methods).toEqual(['HEAD']);
    expect(el('film').hidden).toBe(false);
    expect(el('film-ui').hidden).toBe(false);
    expect(video.getAttribute('src')).toBe(LARGE);
    expect(video.plays).toBe(1);
    expect(video.muted).toBe(true);
    expect(video.loop).toBe(false);
  });

  it.each([
    ['reduced motion', { reduce: true }],
    ['Save-Data', { connection: { saveData: true } }],
    ['a 3g connection', { connection: { effectiveType: '3g' } }],
  ])('stays the still with %s, and plays the small file only on a click', async (_name, env) => {
    const { el, video } = await boot({ status: 200 }, env);
    expect(el('film-ui').hidden).toBe(false);
    expect(video.plays).toBe(0);
    expect(video.getAttribute('src')).toBeNull();
    el('film-toggle').click();
    expect(video.plays).toBe(1);
    expect(video.getAttribute('src')).toBe((env as { reduce?: boolean }).reduce ? LARGE : SMALL);
  });

  it.each([
    ['a 1920 px screen', { width: 1920 }, '/static/film/safeframe-film-1080.mp4'],
    ['a 1280 px screen at 2x', { width: 1280, dpr: 2 }, '/static/film/safeframe-film-1080.mp4'],
    ['a 1920 px screen on a slow 4g link', { width: 1920, connection: { effectiveType: '4g', downlink: 2 } }, LARGE],
    ['a 1280 px screen at 1x', { width: 1280 }, LARGE],
  ])('picks the right file on %s', async (_name, env, file) => {
    const { video } = await boot({ status: 200 }, env);
    expect(video.getAttribute('src')).toBe(file);
  });

  it('plays the 540p file on a narrow screen', async () => {
    const { video } = await boot({ status: 200 }, { narrow: true });
    expect(video.getAttribute('src')).toBe(SMALL);
  });

  it('"Hang be" plays from the start with sound; the toggle pauses', async () => {
    const { el, video } = await boot({ status: 200 });
    video.currentTime = 20;
    el('film-sound').click();
    expect(video.muted).toBe(false);
    expect(video.currentTime).toBe(0);
    el('film-toggle').click();
    expect(video.paused).toBe(true);
  });
});
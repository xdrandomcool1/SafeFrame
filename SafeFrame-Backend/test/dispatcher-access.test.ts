import type { FastifyInstance } from 'fastify';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { buildApp } from '../src/api/http-routes.js';
import { MemoryStore } from '../src/database/in-memory-store.js';
import {
  base32, DISPATCHER_SESSION_TTL_MS, DISPATCHER_SETUP_TTL_MS, DispatcherAccounts, hashPassword, matchTotp, totpCode, totpStepAt, verifyPassword,
} from '../src/dispatcher/accounts.js';
import { AtRestSealer } from '../src/dispatcher/bridge/identity.js';
import { RecordingPushSender } from '../src/notifications/push-notifications.js';
import { dispatcherAccessStoreSuite } from './shared-dispatcher-access-store-tests.js';
import { unbase32 } from './test-helpers.js';

/** Who gets into the dispatcher dashboard (relay 1.22.0, docs/DISPATCHER_ACCESS.md). */

dispatcherAccessStoreSuite('dispatcher access store (MemoryStore)', async () => new MemoryStore());

const ADMIN = 'test-admin-token-0123456789abcdef0123';
const HOST = 'diszpecser.example.test';
const PASSWORD = 'egy hosszu teszt jelszo';
const PERSON = { organization: 'Teszt Ügyelet', name: 'Teszt Elek', email: 'Elek@Example.test' };

describe('dispatcher credentials', () => {
  it('TOTP matches the RFC 6238 SHA-1 vectors', () => {
    const secret = Buffer.from('12345678901234567890');
    for (const [t, code] of [[59, '287082'], [1111111109, '081804'], [1234567890, '005924'], [20000000000, '353130']] as const) {
      expect(totpCode(secret, totpStepAt(t * 1000))).toBe(code);
    }
    expect(base32(secret)).toBe('GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ');
    expect(matchTotp(secret, '287082', 59_000 + 30_000)).toBe(1);
    expect(matchTotp(secret, '287082', 59_000 + 90_000)).toBeNull();
    expect(matchTotp(secret, 'abcdef', 59_000)).toBeNull();
  });

  it('password hashes are salted and verify', async () => {
    const [a, b] = await Promise.all([hashPassword(PASSWORD), hashPassword(PASSWORD)]);
    expect(a).not.toBe(b);
    expect(await verifyPassword(PASSWORD, a)).toBe(true);
    expect(await verifyPassword(`${PASSWORD}!`, a)).toBe(false);
  });
});

describe('dispatcher access', () => {
  let app: FastifyInstance;
  let store: MemoryStore;
  let clock: number;

  async function build(extra: Partial<Parameters<typeof buildApp>[0]> = {}) {
    await app?.close();
    store = new MemoryStore();
    const now = () => clock;
    app = await buildApp({
      store, now, push: new RecordingPushSender(), rateLimitPerMinute: 10_000, adminToken: ADMIN,
      dispatcherAccounts: new DispatcherAccounts({ store, now, sealer: new AtRestSealer('x'.repeat(32)) }),
      ...extra,
    });
  }

  type Method = 'GET' | 'POST' | 'DELETE';
  let ip = 1;
  const call = (method: Method, url: string, payload?: object, headers: Record<string, string> = {}) =>
    app.inject({ method, url, headers, remoteAddress: `10.0.0.${ip}`, ...(payload ? { payload } : {}) });
  const admin = (method: Method, url: string, payload?: object) => call(method, url, payload, { authorization: `Bearer ${ADMIN}` });
  const cookieOf = (res: { headers: Record<string, unknown> }) => String(res.headers['set-cookie']).split(';')[0]!;

  async function create(person = PERSON) {
    const res = await admin('POST', '/admin/dispatcher/accounts', person);
    expect(res.statusCode).toBe(201);
    const body = res.json() as { account: { id: string }; setupUrl: string };
    return { id: body.account.id, url: body.setupUrl, token: body.setupUrl.split('#beallitas=')[1]! };
  }

  /** Creates and sets up an account; `code()` moves the clock on so every code is a fresh one. */
  async function person() {
    const { id, token } = await create();
    const info = (await call('POST', '/api/dispatcher/setup/start', { setupToken: token })).json();
    const secret = unbase32(info.secret);
    const code = () => {
      clock += 30_000;
      return totpCode(secret, totpStepAt(clock));
    };
    const res = await call('POST', '/api/dispatcher/setup/finish', { setupToken: token, password: PASSWORD, code: code() });
    expect(res.statusCode).toBe(200);
    const login = (over: object = {}) => call('POST', '/api/dispatcher/login', { email: PERSON.email, password: PASSWORD, code: code(), ...over });
    return { id, token, code, login, cookie: cookieOf(res) };
  }

  const actions = async () => (await store.listDispatcherAudit(100)).map((r) => r.action).reverse();

  beforeEach(async () => {
    clock = 1_800_000_000_000;
    ip = 1;
    await build();
  });
  afterEach(() => app.close());

  it('only the operator can create, reset, list and delete accounts or read the log', async () => {
    const { cookie } = await person();
    for (const [m, u] of [['GET', ''], ['POST', ''], ['POST', '/x/reset'], ['DELETE', '/x']] as const) {
      expect((await call(m, `/admin/dispatcher/accounts${u}`, undefined, { cookie })).statusCode).toBe(401);
    }
    expect((await call('GET', '/admin/dispatcher/audit', undefined, { cookie })).statusCode).toBe(401);
  });

  it('setup link → password + authenticator → signed in, and the link is used up', async () => {
    expect((await create({ ...PERSON, email: 'masik@example.test' })).url).toMatch(/^http:\/\/localhost(:80)?\/dispatcher\.html#beallitas=/);
    const { token, cookie } = await person();
    const session = await call('GET', '/api/dispatcher/session', undefined, { cookie });
    expect(session.json()).toEqual({ mode: 'accounts', user: { name: 'Teszt Elek', organization: 'Teszt Ügyelet' } });
    expect((await call('GET', '/api/dispatcher/incidents', undefined, { cookie })).statusCode).toBe(200);
    expect((await call('POST', '/api/dispatcher/setup/start', { setupToken: token })).statusCode).toBe(401);
    const { accounts } = (await admin('GET', '/admin/dispatcher/accounts')).json();
    expect(accounts.map((a: { email: string; state: string }) => [a.email, a.state])).toEqual([['masik@example.test', 'invited'], ['elek@example.test', 'active']]);
    expect(JSON.stringify(accounts)).not.toMatch(/scrypt|sealed|hash/i);
  });

  it('setup refuses a short password, a wrong code and an expired link', async () => {
    const { token } = await create();
    expect((await call('POST', '/api/dispatcher/setup/finish', { setupToken: token, password: 'rovid', code: '000000' })).statusCode).toBe(400);
    expect((await call('POST', '/api/dispatcher/setup/finish', { setupToken: token, password: PASSWORD, code: 'nincs' })).json().error).toBe('bad_code');
    clock += DISPATCHER_SETUP_TTL_MS;
    expect((await call('POST', '/api/dispatcher/setup/start', { setupToken: token })).json().error).toBe('invalid_setup');
    expect((await admin('GET', '/admin/dispatcher/accounts')).json().accounts[0].state).toBe('expired');
  });

  it('one account per e-mail address, whatever the case', async () => {
    await create();
    expect((await admin('POST', '/admin/dispatcher/accounts', { ...PERSON, email: 'ELEK@example.test' })).json().error).toBe('email_exists');
    expect((await admin('POST', '/admin/dispatcher/accounts', { ...PERSON, email: 'nem cim' })).statusCode).toBe(400);
  });

  it('every sign-in failure looks the same, and a code works once', async () => {
    const p = await person();
    const used = p.code();
    expect((await p.login({ code: used })).statusCode).toBe(200);
    const wrong = [
      await p.login({ code: used }),
      await p.login({ code: '000000' }),
      await p.login({ password: 'rossz jelszo rossz' }),
      await p.login({ email: 'senki@example.test' }),
    ];
    for (const res of wrong) expect([res.statusCode, res.json()]).toEqual([401, { error: 'unauthorized' }]);
    expect((await p.login()).statusCode).toBe(200);
  });

  it('a client is stopped after ten failures, others are not', async () => {
    const p = await person();
    for (let i = 0; i < 10; i++) await p.login({ password: 'rossz jelszo rossz' });
    expect((await p.login()).statusCode).toBe(429);
    ip = 2;
    expect((await p.login()).statusCode).toBe(200); // wrong passwords never lock the account itself
  });

  it('code guessing with the right password stops per account, from any address', async () => {
    const p = await person();
    for (let i = 0; i < 5; i++) {
      ip = 10 + i;
      expect((await p.login({ code: '000000' })).statusCode).toBe(401);
    }
    ip = 20;
    expect((await p.login()).statusCode).toBe(401);
    clock += 15 * 60_000;
    expect((await p.login()).statusCode).toBe(200);
  });

  it('asking without a session never counts as a failed sign-in', async () => {
    const p = await person();
    for (let i = 0; i < 15; i++) expect((await call('GET', '/api/dispatcher/incidents')).statusCode).toBe(401);
    expect((await p.login()).statusCode).toBe(200);
  });

  it('logout, reset, delete and time each end a session at once', async () => {
    const open = (cookie: string) => call('GET', '/api/dispatcher/incidents', undefined, { cookie }).then((r) => r.statusCode);
    const p = await person();
    expect(await open(p.cookie)).toBe(200);
    await call('POST', '/api/dispatcher/logout', undefined, { cookie: p.cookie });
    expect(await open(p.cookie)).toBe(401);

    const second = cookieOf(await p.login());
    clock += DISPATCHER_SESSION_TTL_MS;
    expect(await open(second)).toBe(401);

    const third = cookieOf(await p.login());
    expect((await admin('POST', `/admin/dispatcher/accounts/${p.id}/reset`)).statusCode).toBe(200);
    expect(await open(third)).toBe(401);
    expect((await p.login()).statusCode).toBe(401); // the old password is gone too

    await build();
    const q = await person();
    expect((await admin('DELETE', `/admin/dispatcher/accounts/${q.id}`)).statusCode).toBe(204);
    expect(await open(q.cookie)).toBe(401);
  });

  it('the log says who did what, once per opened case and without message texts', async () => {
    const p = await person();
    const h = { cookie: p.cookie };
    const { incident } = (await call('POST', '/api/dispatcher/demo-incident', {}, h)).json();
    for (let i = 0; i < 3; i++) {
      // Both at once, as the page does: still one line.
      await Promise.all([
        call('GET', `/api/dispatcher/incidents/${incident.id}`, undefined, h),
        call('GET', `/api/dispatcher/incidents/${incident.id}/chat`, undefined, h),
      ]);
    }
    await call('POST', `/api/dispatcher/incidents/${incident.id}/take`, {}, h);
    await call('POST', `/api/dispatcher/incidents/${incident.id}/chat`, { message: 'titkos szoveg', senderName: 'Valaki Más' }, h);
    await call('POST', `/api/dispatcher/incidents/${incident.id}/resolve`, { reason: 'SAFE' }, h);
    expect(await actions()).toEqual(['account_created', 'setup_completed', 'incident_created', 'incident_viewed', 'incident_taken', 'chat_sent', 'incident_resolved']);
    const { entries } = (await admin('GET', '/admin/dispatcher/audit')).json();
    expect(entries[0]).toMatchObject({ actor: 'Teszt Elek', organization: 'Teszt Ügyelet', target: incident.id });
    expect(JSON.stringify(entries)).not.toContain('titkos');
    // The family sees the organization, never a name the request made up.
    expect((await store.listDispatcherChat(incident.id))[0]!.senderName).toBe('Teszt Ügyelet');
  });

  it('a second person of the same organization joins it whatever the spelling', async () => {
    await create();
    await create({ organization: 'teszt ügyelet', name: 'Minta Anna', email: 'anna@example.test' });
    const { accounts } = (await admin('GET', '/admin/dispatcher/accounts')).json();
    expect(accounts.map((a: { organization: string }) => a.organization)).toEqual(['Teszt Ügyelet', 'Teszt Ügyelet']);
  });

  it('with accounts the shared token does not sign anyone in', async () => {
    expect((await call('POST', '/api/dispatcher/login', { token: 'demo-dispatcher-token-2026' })).statusCode).toBe(400);
  });

  it('without accounts and demo token everything is off', async () => {
    await build({ dispatcherAccounts: undefined });
    for (const u of ['/api/dispatcher/session', '/api/dispatcher/incidents', '/dispatcher.html']) expect((await call('GET', u)).statusCode).toBe(404);
    expect((await admin('GET', '/admin/dispatcher/accounts')).json().error).toBe('dispatcher_disabled');
  });

  it('answers only on its own hostname, over HTTPS, once one is set', async () => {
    await build({ dispatcherHosts: [HOST] });
    const via = (host: string, scheme = 'https') => ({ host, 'cf-connecting-ip': '203.0.113.7', 'cf-visitor': `{"scheme":"${scheme}"}` });
    const get = async (url: string, headers: Record<string, string>) => (await call('GET', url, undefined, headers)).statusCode;
    for (const url of ['/dispatcher.html', '/api/dispatcher/session']) {
      expect(await get(url, via(HOST))).toBe(200);
      expect(await get(url, via('safeframe.example.test'))).toBe(404);
      expect(await get(url, via(HOST, 'http'))).toBe(403);
      expect(await get(url, { host: HOST })).toBe(404); // around Cloudflare
    }
    expect(await get('/api/dispatcher/incidents', via('safeframe.example.test'))).toBe(404);
    expect((await call('GET', '/', undefined, via(HOST))).body).toContain('Diszpécser');
    expect((await call('GET', '/', undefined, via('safeframe.example.test'))).body).not.toContain('login-email');
    expect((await create()).url).toMatch(new RegExp(`^https://${HOST}/dispatcher.html#beallitas=`));
    const page = await call('GET', '/dispatcher.html', undefined, via(HOST));
    expect(page.headers['content-security-policy']).toContain("frame-ancestors 'none'");
  });
});

/**
 * Who gets into the dispatcher dashboard (relay 1.22.0, docs/DISPATCHER_ACCESS.md).
 *
 * - `GET    /api/dispatcher/session`             who is signed in, and which login form to show
 * - `POST   /api/dispatcher/login`               `{email, password, code}` → session cookie (8 h)
 * - `POST   /api/dispatcher/logout`
 * - `POST   /api/dispatcher/setup/start|finish`  the one-time setup link of a new account
 * - `GET|POST /admin/dispatcher/accounts`, `POST …/:id/reset`, `DELETE …/:id`, `GET /admin/dispatcher/audit`
 *   the operator's side (admin token)
 *
 * `demoToken` replaces the accounts in the local, in-memory competition demo only (start-server.ts).
 * With neither, every dispatcher route answers `404 dispatcher_disabled`.
 */
import { timingSafeEqual } from 'node:crypto';
import type { FastifyInstance, FastifyReply, FastifyRequest } from 'fastify';
import { z } from 'zod';
import type { Store } from '../database/store-interface.js';
import {
  auditDispatcher,
  DISPATCHER_PASSWORD_MAX,
  DISPATCHER_PASSWORD_MIN,
  DISPATCHER_SESSION_TTL_MS,
  type DispatcherAccounts,
  type DispatcherActor,
  type DispatcherAuditAction,
} from '../dispatcher/accounts.js';
import { FailedLoginLimiter, SessionSigner, visitorScheme } from '../telemetry/telemetry-dashboard-api.js';
import { HttpError, parse } from './http-error.js';
import { sha256 } from './signature-crypto.js';

const COOKIE = 'sf_disp';
const DEMO_ACTOR: DispatcherActor = { accountId: null, name: 'Diszpécser', organization: 'Diszpécser' };
/** Views remembered so that a dashboard polling an open case writes one log line, not hundreds. */
const SEEN_VIEWS_MAX = 5000;

export interface DispatcherAccessDeps {
  store: Store;
  now: () => number;
  accounts?: DispatcherAccounts;
  demoToken?: string;
  /** Throws 404/403 when the dispatcher does not answer on this hostname. */
  gate: (req: FastifyRequest) => void;
  requireAdmin: (req: FastifyRequest) => Promise<void>;
  clientKey: (req: FastifyRequest) => string;
  /** Where setup links point; undefined = the host the operator is using. */
  dashboardHost?: string;
  adminCsp: string;
}

export interface DispatcherAccess {
  /** 404 when off or on another hostname, 401 without a valid session. */
  requireDispatcher: (req: FastifyRequest) => Promise<DispatcherActor>;
  audit: (who: DispatcherActor, action: DispatcherAuditAction, target?: string) => Promise<void>;
  /** Once per session and target. */
  auditView: (req: FastifyRequest, who: DispatcherActor, action: 'incident_viewed' | 'photo_viewed', target: string) => Promise<void>;
}

const oneLine = (max: number) => z.string().trim().min(1).max(max).regex(/^[^\p{Cc}]+$/u);
const emailField = z.string().trim().toLowerCase().max(200).pipe(z.email());
const codeField = z.string().transform((s) => s.replace(/\s/g, '')).pipe(z.string().max(12));
const setupToken = z.string().regex(/^[A-Za-z0-9_-]{43}$/);

function cookieOf(req: FastifyRequest): string | undefined {
  for (const part of (req.headers.cookie ?? '').split(';')) {
    const eq = part.indexOf('=');
    if (eq > 0 && part.slice(0, eq).trim() === COOKIE) return part.slice(eq + 1).trim();
  }
  return undefined;
}

export function registerDispatcherAccess(app: FastifyInstance, deps: DispatcherAccessDeps): DispatcherAccess {
  const { store, now, accounts, demoToken, clientKey } = deps;
  const demoSessions = demoToken ? new SessionSigner(`dispatcher:${demoToken}`, DISPATCHER_SESSION_TTL_MS) : null;
  // Its own counters: a dispatcher's typo never blocks the operator behind the same address.
  const failedLogins = new FailedLoginLimiter();
  const seenViews = new Map<string, Promise<void>>();

  function assertOn(req: FastifyRequest) {
    if (!accounts && !demoToken) throw new HttpError(404, 'dispatcher_disabled');
    deps.gate(req);
  }
  function assertNotBlocked(req: FastifyRequest) {
    const wait = failedLogins.blockedFor(clientKey(req), now());
    if (wait > 0) throw new HttpError(429, 'too_many_attempts', { retryAfterSeconds: Math.ceil(wait / 1000) });
  }
  function fail(req: FastifyRequest, code: string): never {
    failedLogins.fail(clientKey(req), now());
    throw new HttpError(401, code);
  }
  function setCookie(req: FastifyRequest, reply: FastifyReply, value: string, maxAgeS: number) {
    reply.header(
      'set-cookie',
      `${COOKIE}=${value}; Path=/api/dispatcher; HttpOnly; SameSite=Strict; Max-Age=${maxAgeS}` +
        (visitorScheme(req.headers) === 'https' ? '; Secure' : ''),
    );
  }
  function signedIn(req: FastifyRequest, reply: FastifyReply, session: string) {
    failedLogins.succeed(clientKey(req));
    setCookie(req, reply, session, DISPATCHER_SESSION_TTL_MS / 1000);
    return { ok: true };
  }
  async function actorOf(req: FastifyRequest): Promise<DispatcherActor | null> {
    const cookie = cookieOf(req);
    if (accounts) return accounts.actorFor(cookie);
    return demoSessions?.verify(cookie, now()) ? DEMO_ACTOR : null;
  }
  const limited = (groupId: string) => ({
    config: { rateLimit: { max: 20, timeWindow: '1 minute', groupId, keyGenerator: clientKey } },
  });

  // Always 200 when the dashboard exists: the page asks this first, and "nobody yet" is no failure.
  app.get('/api/dispatcher/session', async (req) => {
    assertOn(req);
    const who = await actorOf(req);
    return { mode: accounts ? 'accounts' : 'demo', user: who ? { name: who.name, organization: who.organization } : null };
  });

  app.post('/api/dispatcher/login', limited('dispatcher-login'), async (req, reply) => {
    assertOn(req);
    assertNotBlocked(req);
    if (!accounts) {
      const { token } = parse(z.object({ token: z.string() }), req.body);
      if (!timingSafeEqual(sha256(token), sha256(demoToken!))) fail(req, 'unauthorized');
      return signedIn(req, reply, demoSessions!.issue(now()));
    }
    const b = parse(z.object({ email: emailField, password: z.string().min(1).max(DISPATCHER_PASSWORD_MAX), code: codeField }), req.body);
    const result = await accounts.login(b.email, b.password, b.code);
    if (!result) fail(req, 'unauthorized');
    return signedIn(req, reply, result.session);
  });

  app.post('/api/dispatcher/logout', async (req, reply) => {
    const cookie = cookieOf(req);
    if (cookie) await accounts?.logout(cookie);
    setCookie(req, reply, '', 0);
    return { ok: true };
  });

  app.post('/api/dispatcher/setup/start', limited('dispatcher-setup'), async (req) => {
    assertOn(req);
    assertNotBlocked(req);
    const b = parse(z.object({ setupToken }), req.body);
    const info = await accounts?.setupInfo(b.setupToken);
    if (!info) fail(req, 'invalid_setup');
    return info;
  });

  app.post('/api/dispatcher/setup/finish', limited('dispatcher-setup'), async (req, reply) => {
    assertOn(req);
    assertNotBlocked(req);
    const b = parse(
      z.object({ setupToken, password: z.string().min(DISPATCHER_PASSWORD_MIN).max(DISPATCHER_PASSWORD_MAX), code: codeField }),
      req.body,
    );
    const result = accounts ? await accounts.finishSetup(b.setupToken, b.password, b.code) : 'invalid_setup';
    if (typeof result === 'string') fail(req, result);
    return signedIn(req, reply, result.session);
  });

  // --- the operator's side ---

  async function admin(req: FastifyRequest, reply: FastifyReply): Promise<DispatcherAccounts> {
    reply.header('content-security-policy', deps.adminCsp);
    await deps.requireAdmin(req);
    if (!accounts) throw new HttpError(404, 'dispatcher_disabled');
    return accounts;
  }
  const withLink = (req: FastifyRequest, r: { account: unknown; setupToken: string; expiresAt: number }) => {
    const base = deps.dashboardHost ? `https://${deps.dashboardHost}` : `${visitorScheme(req.headers) || req.protocol}://${req.headers.host}`;
    // In the fragment: browsers never send it, so the token stays out of every server log.
    return { account: r.account, setupUrl: `${base}/dispatcher.html#beallitas=${r.setupToken}`, expiresAt: r.expiresAt };
  };

  app.get('/admin/dispatcher/accounts', async (req, reply) => ({ accounts: await (await admin(req, reply)).list() }));

  app.post('/admin/dispatcher/accounts', async (req, reply) => {
    const a = await admin(req, reply);
    // The family sees the organization as the sender of dispatcher messages: the wire allows 40 characters.
    const created = await a.create(parse(z.object({ organization: oneLine(40), name: oneLine(80), email: emailField }), req.body));
    if (!created) throw new HttpError(409, 'email_exists');
    return reply.status(201).send(withLink(req, created));
  });

  app.post<{ Params: { id: string } }>('/admin/dispatcher/accounts/:id/reset', async (req, reply) => {
    const r = await (await admin(req, reply)).reset(req.params.id);
    if (!r) throw new HttpError(404, 'unknown_account');
    return withLink(req, r);
  });

  app.delete<{ Params: { id: string } }>('/admin/dispatcher/accounts/:id', async (req, reply) => {
    if (!(await (await admin(req, reply)).remove(req.params.id))) throw new HttpError(404, 'unknown_account');
    return reply.status(204).send();
  });

  app.get<{ Querystring: { before?: string } }>('/admin/dispatcher/audit', async (req, reply) => {
    await admin(req, reply);
    const { before } = parse(z.object({ before: z.coerce.number().int().positive().optional() }), req.query);
    return { entries: await store.listDispatcherAudit(100, before) };
  });

  // --- for the dashboard routes ---

  const audit: DispatcherAccess['audit'] = (who, action, target) => auditDispatcher(store, now(), who, action, target ?? null);
  return {
    async requireDispatcher(req) {
      assertOn(req);
      const who = await actorOf(req);
      if (!who) throw new HttpError(401, 'unauthorized');
      return who;
    },
    audit,
    async auditView(req, who, action, target) {
      const key = `${sha256(cookieOf(req) ?? '').toString('hex')}|${action}|${target}`;
      let logged = seenViews.get(key);
      if (!logged) {
        if (seenViews.size >= SEEN_VIEWS_MAX) seenViews.clear();
        // The promise is stored at once: the page loads a case and its chat at the same moment.
        logged = audit(who, action, target);
        seenViews.set(key, logged);
        logged.catch(() => seenViews.delete(key));
      }
      // Awaited before the data is sent: no view without a log line.
      await logged;
    },
  };
}

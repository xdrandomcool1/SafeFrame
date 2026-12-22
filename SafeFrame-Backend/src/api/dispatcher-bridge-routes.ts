/**
 * Dispatcher bridge HTTP routes (docs/PAIRING_PROTOCOL.md §11a, docs/DISPATCHER_BRIDGE.md).
 * DEMO ONLY — the dispatcher is simulated.
 *
 * - `POST   /api/dispatcher/bridge/invite`            dashboard session → `{inviteId, link, expiresAt}`
 * - `POST   /api/dispatcher/bridge/join`              public (parent app), rate-limited → `201 {ok, dispatcherName}`
 * - `GET    /api/dispatcher/bridge/families`          dashboard session → `{families: [...]}`
 * - `DELETE /api/dispatcher/bridge/families/:familyId` dashboard session → leaves the family, deletes the key
 *
 * Register on the app returned by buildApp before it is ready (before listen/inject). With
 * `bridge: null` (demo off) every route answers `404 {"error":"bridge_disabled"}`.
 */
import type { FastifyInstance, FastifyReply, FastifyRequest } from 'fastify';
import { z } from 'zod';
import type { Store } from '../database/store-interface.js';
import { FAMILY_ID_PATTERN } from '../database/store-interface.js';
import type { DispatcherActor, DispatcherAuditAction } from '../dispatcher/accounts.js';
import type { DispatcherBridge } from '../dispatcher/bridge/bridge.js';

export interface DispatcherBridgeRouteDeps {
  store: Store;
  /** The dashboard session check (throws 401/404 like http-routes' requireDispatcher). */
  requireDispatcher: (req: FastifyRequest) => Promise<DispatcherActor>;
  audit: (who: DispatcherActor, action: DispatcherAuditAction, target?: string) => Promise<void>;
  bridge: DispatcherBridge | null;
  config?: {
    /** `POST /join` per client per minute (default 10). */
    joinPerMinute?: number;
  };
}

const b64u = (len: number) => z.string().regex(/^[A-Za-z0-9_-]+$/).length(len);

const joinSchema = z.object({
  inviteId: b64u(22),
  inviteSecret: b64u(22),
  familyId: z.string().regex(FAMILY_ID_PATTERN),
  parentDeviceId: b64u(22),
  parentX25519: b64u(43),
  childName: z.string().max(200).nullish(),
  wrappedFamilyKey: z.object({
    v: z.literal(1),
    id: z.string().min(1).max(64),
    familyId: z.string().min(1).max(64),
    sender: z.string().length(22),
    ts: z.number().int().nonnegative(),
    nonce: z.string().regex(/^[A-Za-z0-9_-]{16}$/),
    ct: z.string().regex(/^[A-Za-z0-9_-]+$/).max(256),
  }),
});

/** Same client key as http-routes' pre-auth limiters: Cloudflare's address, else the socket's. */
const clientKey = (req: FastifyRequest) => {
  const cf = req.headers['cf-connecting-ip'];
  return typeof cf === 'string' && cf ? `cf:${cf}` : `ip:${req.ip}`;
};

export function registerDispatcherBridgeRoutes(app: FastifyInstance, deps: DispatcherBridgeRouteDeps): void {
  const { bridge, requireDispatcher, audit } = deps;
  const disabled = (reply: FastifyReply) => reply.status(404).send({ error: 'bridge_disabled' });

  app.post('/api/dispatcher/bridge/invite', async (req, reply) => {
    const who = await requireDispatcher(req);
    if (!bridge) return disabled(reply);
    const invite = await bridge.createInvite();
    if (!invite) return reply.status(503).send({ error: 'public_url_missing' });
    await audit(who, 'invite_created');
    return reply.status(201).send(invite);
  });

  app.post(
    '/api/dispatcher/bridge/join',
    {
      config: {
        rateLimit: { max: deps.config?.joinPerMinute ?? 10, timeWindow: '1 minute', groupId: 'dispatcher-bridge-join', keyGenerator: clientKey },
      },
    },
    async (req, reply) => {
      if (!bridge) return disabled(reply);
      const parsed = joinSchema.safeParse(req.body);
      if (!parsed.success) return reply.status(400).send({ error: 'invalid_request' });
      const result = await bridge.acceptInvite(parsed.data);
      if (!result.ok) return reply.status(result.status).send({ error: result.error });
      return reply.status(201).send({ ok: true, dispatcherName: result.dispatcherName });
    },
  );

  app.get('/api/dispatcher/bridge/families', async (req, reply) => {
    await requireDispatcher(req);
    if (!bridge) return disabled(reply);
    return reply.send({ families: await bridge.listFamilies() });
  });

  app.delete<{ Params: { familyId: string } }>('/api/dispatcher/bridge/families/:familyId', async (req, reply) => {
    const who = await requireDispatcher(req);
    if (!bridge) return disabled(reply);
    if (!FAMILY_ID_PATTERN.test(req.params.familyId)) return reply.status(400).send({ error: 'invalid_request' });
    const r = await bridge.removeFamily(req.params.familyId);
    if (!r.found) return reply.status(404).send({ error: 'unknown_family' });
    await audit(who, 'family_removed', req.params.familyId);
    return reply.send({ ok: true, state: 'removed', relayLeft: r.relayLeft });
  });
}

/**
 * The phones' side of dispatcher cases (docs/PAIRING_PROTOCOL.md §12). Every request is signed by a
 * family member like the other `/families` routes.
 *
 * - `PUT  /families/:id/dispatcher/sharing`                `{enabled}`, PARENT only
 * - `POST /families/:id/dispatcher/cases`                  the child opens a case
 * - `POST /families/:id/dispatcher/cases/:caseId/messages` an envelope sealed with the case key
 */
import type { FastifyInstance, FastifyRequest } from 'fastify';
import { z } from 'zod';
import type { DeviceRow, MemberRow, Store } from '../database/store-interface.js';
import type { DispatcherCases } from '../dispatcher/cases.js';
import { HttpError, parse } from './http-error.js';
import type { Envelope } from './signature-crypto.js';

export interface DispatcherCaseRouteDeps {
  store: Store;
  cases?: DispatcherCases;
  auth: (req: FastifyRequest) => Promise<DeviceRow>;
  requireMember: (familyId: string, deviceId: string) => Promise<{ me: MemberRow; members: MemberRow[] }>;
  envelopeSchema: z.ZodType<Envelope>;
  /** The §4 checks every posted envelope passes: family, sender, timestamp. */
  checkEnvelope: (env: Envelope, familyId: string, deviceId: string) => void;
  /** Stores an envelope in the family's mailbox and pushes the other members. */
  deliver: (familyId: string, senderId: string, envelope: Envelope) => Promise<unknown>;
  /** Removes a §11a dispatcher member (which holds the family key) when the switch is turned on. */
  removeInvitedDispatcher: (familyId: string, deviceId: string) => Promise<void>;
}

const caseId = z.string().regex(/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/);

export function registerDispatcherCaseRoutes(app: FastifyInstance, deps: DispatcherCaseRouteDeps): void {
  const { store, auth, requireMember, checkEnvelope } = deps;
  deps.cases?.bindDelivery(deps.deliver);

  function on(): DispatcherCases {
    if (!deps.cases) throw new HttpError(404, 'dispatcher_disabled');
    return deps.cases;
  }

  app.put<{ Params: { id: string } }>('/families/:id/dispatcher/sharing', async (req) => {
    const device = await auth(req);
    const { me, members } = await requireMember(req.params.id, device.id);
    if (me.role !== 'PARENT') throw new HttpError(403, 'not_parent');
    const cases = on();
    const { enabled } = parse(z.object({ enabled: z.boolean() }), req.body);
    if (enabled) {
      const invited = members.find((m) => m.role === 'DISPATCHER');
      if (invited) await deps.removeInvitedDispatcher(req.params.id, invited.deviceId);
    }
    await store.setDispatcherSharing(req.params.id, enabled);
    if (!enabled) await cases.withdraw(req.params.id);
    return { sharing: enabled };
  });

  app.post<{ Params: { id: string } }>('/families/:id/dispatcher/cases', async (req, reply) => {
    const device = await auth(req);
    const { me } = await requireMember(req.params.id, device.id);
    if (me.role !== 'CHILD') throw new HttpError(403, 'not_child');
    const cases = on();
    if (!(await store.dispatcherSharing(req.params.id))) throw new HttpError(403, 'sharing_off');
    const body = parse(
      z.object({ caseId, dispatcher: z.string().min(1).max(64), wrappedKey: deps.envelopeSchema, opening: deps.envelopeSchema }),
      req.body,
    );
    checkEnvelope(body.opening, req.params.id, device.id);
    const created = await cases.open(req.params.id, device, body);
    return reply.status(created ? 201 : 200).send(created ? { ok: true } : { ok: true, duplicate: true });
  });

  app.post<{ Params: { id: string; caseId: string } }>('/families/:id/dispatcher/cases/:caseId/messages', async (req, reply) => {
    const device = await auth(req);
    const { me } = await requireMember(req.params.id, device.id);
    const cases = on();
    const id = parse(caseId, req.params.caseId);
    const env = parse(deps.envelopeSchema, req.body);
    checkEnvelope(env, req.params.id, device.id);
    const forward = await cases.receive(req.params.id, id, { deviceId: device.id, role: me.role }, env);
    if (forward) await deps.deliver(req.params.id, device.id, env);
    return reply.status(201).send({ ok: true });
  });
}

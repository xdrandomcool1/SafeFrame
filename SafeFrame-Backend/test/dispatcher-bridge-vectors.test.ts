import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { b64u, dispatcherKey, x25519Shared } from '../src/api/signature-crypto.js';
import { AtRestSealer, assertBridgeSecret, familyKeyLabel, generateIdentity, openIdentity, sealIdentity } from '../src/dispatcher/bridge/identity.js';
import {
  buildInviteLink,
  clampEta,
  cleanText,
  isIncidentId,
  outgoingFor,
  parseInviteLink,
  unwrapFamilyKey,
  wrapFamilyKey,
} from '../src/dispatcher/bridge/wire.js';

/** docs/test-vectors/dispatcher-invite.json + dispatcher.json reproduced by the TS bridge. DEMO ONLY. */
const inv = JSON.parse(readFileSync(new URL('../../docs/test-vectors/dispatcher-invite.json', import.meta.url), 'utf8'));
const disp = JSON.parse(readFileSync(new URL('../../docs/test-vectors/dispatcher.json', import.meta.url), 'utf8'));
const d = (s: string) => b64u.decode(s);

describe('dispatcher invite vectors (§11a)', () => {
  it('shared secret and dispatcherKey match from both sides', () => {
    const fromParent = x25519Shared(d(inv.parent.x25519Private), d(inv.parent.x25519Public), d(inv.dispatcher.x25519Public));
    const fromDispatcher = x25519Shared(d(inv.dispatcher.x25519Private), d(inv.dispatcher.x25519Public), d(inv.parent.x25519Public));
    expect(b64u.encode(fromParent)).toBe(inv.sharedSecret);
    expect(b64u.encode(fromDispatcher)).toBe(inv.sharedSecret);
    expect(b64u.encode(dispatcherKey(fromParent, inv.invite.inviteId))).toBe(inv.dispatcherKey);
  });

  it('wraps the family key byte for byte and unwraps it again', () => {
    const wrapped = wrapFamilyKey({
      parentX25519Private: d(inv.parent.x25519Private),
      parentX25519Public: d(inv.parent.x25519Public),
      parentDeviceId: inv.parent.deviceId,
      dispatcherX25519Public: d(inv.dispatcher.x25519Public),
      inviteId: inv.invite.inviteId,
      familyKey: d(inv.familyKey),
      ts: inv.wrappedFamilyKey.ts,
      nonce: d(inv.wrapNonce),
    });
    expect(wrapped).toEqual(inv.wrappedFamilyKey);
    const key = unwrapFamilyKey({
      dispatcherX25519Private: d(inv.dispatcher.x25519Private),
      dispatcherX25519Public: d(inv.dispatcher.x25519Public),
      parentX25519Public: d(inv.joinBody.parentX25519),
      parentDeviceId: inv.joinBody.parentDeviceId,
      inviteId: inv.joinBody.inviteId,
      wrapped: inv.joinBody.wrappedFamilyKey,
    });
    expect(b64u.encode(key)).toBe(inv.familyKey);
  });

  it('refuses a wrapped key bound to another invite or sender', () => {
    const base = {
      dispatcherX25519Private: d(inv.dispatcher.x25519Private),
      dispatcherX25519Public: d(inv.dispatcher.x25519Public),
      parentX25519Public: d(inv.parent.x25519Public),
      parentDeviceId: inv.parent.deviceId,
      inviteId: inv.invite.inviteId,
      wrapped: inv.wrappedFamilyKey,
    };
    expect(() => unwrapFamilyKey({ ...base, inviteId: 'b3RoZXItaW52aXRlLWlkMDE' })).toThrow();
    expect(() => unwrapFamilyKey({ ...base, parentDeviceId: 'AAAAAAAAAAAAAAAAAAAAAA' })).toThrow();
    expect(() => unwrapFamilyKey({ ...base, wrapped: { ...inv.wrappedFamilyKey, ts: inv.wrappedFamilyKey.ts + 1 } })).toThrow();
  });

  it('builds and parses the invite link exactly', () => {
    const i = inv.invite;
    const link = buildInviteLink({ baseUrl: i.baseUrl, deviceId: i.dispatcherDeviceId, x25519Public: i.dispatcherX25519Public, inviteId: i.inviteId, inviteSecret: i.inviteSecret, expiresAt: i.expiresAt });
    expect(link).toBe(i.link);
    expect(parseInviteLink(i.link)).toEqual({ baseUrl: i.baseUrl, deviceId: i.dispatcherDeviceId, x25519Public: i.dispatcherX25519Public, inviteId: i.inviteId, inviteSecret: i.inviteSecret, expiresAt: i.expiresAt });
    expect(parseInviteLink('safeframe://pair?sid=x')).toBeNull();
    expect(parseInviteLink(i.link.replace(/&e=\d+/, ''))).toBeNull();
  });
});

describe('dispatcher wire bodies (§11, dispatcher.json)', () => {
  const w = disp.wireBodies;
  const inc = w.dispatcherStatus.incidentId;

  it('status bodies match, key order included', () => {
    const full = outgoingFor({ kind: 'status', familyId: 'f', incidentId: inc, status: 'units_dispatched', message: w.dispatcherStatus.message, estimatedArrivalMin: 8, atMillis: w.dispatcherStatus.atMillis });
    expect(full).toEqual({ type: 'dispatcher_status', body: w.dispatcherStatus });
    expect(JSON.stringify(full!.body)).toBe(JSON.stringify({ incidentId: inc, status: 'units_dispatched', atMillis: w.dispatcherStatus.atMillis, message: w.dispatcherStatus.message, estimatedArrivalMin: 8 }));
    const min = outgoingFor({ kind: 'status', familyId: 'f', incidentId: inc, status: 'received', atMillis: w.dispatcherStatusMinimal.atMillis });
    expect(min!.body).toEqual(w.dispatcherStatusMinimal);
  });

  it('chat body matches, the role is always DISPATCHER', () => {
    const c = w.dispatcherChat;
    const out = outgoingFor({ kind: 'chat', familyId: 'f', incidentId: c.incidentId, id: c.id, senderName: c.senderName, message: c.message, atMillis: c.atMillis });
    expect(out).toEqual({ type: 'dispatcher_chat', body: c });
    expect(Object.keys(out!.body)).toEqual(Object.keys(c));
  });

  it('witness bodies match', () => {
    const a = w.witnessReportAlert;
    expect(outgoingFor({ kind: 'witness', familyId: 'f', incidentId: a.incidentId, reportId: a.reportId, hasPhoto: true, description: a.description, lat: a.lat, lon: a.lon, atMillis: a.atMillis })).toEqual({ type: 'witness_report_alert', body: a });
    const b = w.witnessReportAlertNoPhoto;
    expect(outgoingFor({ kind: 'witness', familyId: 'f', incidentId: b.incidentId, reportId: b.reportId, hasPhoto: false, atMillis: b.atMillis })!.body).toEqual(b);
  });

  it('cleans text like DispatcherRules.cleanText', () => {
    const cases: [{ raw: string | null; expect: string | null }[], number][] = [
      [disp.chatText.clean, disp.chatText.maxChars],
      [disp.senderName.clean, disp.senderName.maxChars],
      [disp.statusMessage.clean, disp.statusMessage.maxChars],
      [disp.reportDescription.clean, disp.reportDescription.maxChars],
    ];
    for (const [list, max] of cases) for (const c of list) expect(cleanText(c.raw, max)).toBe(c.expect);
  });

  it('ETA stays in 0..180 and bad incident ids never go out', () => {
    for (const v of disp.estimatedArrivalMin.valid) expect(clampEta(v)).toBe(v);
    expect(clampEta(-1)).toBe(0);
    expect(clampEta(999)).toBe(180);
    expect(clampEta(Number.NaN)).toBeNull();
    for (const v of disp.incidentId.valid) expect(isIncidentId(v)).toBe(true);
    for (const v of disp.incidentId.invalid) expect(isIncidentId(v)).toBe(false);
    expect(outgoingFor({ kind: 'status', familyId: 'f', incidentId: 'not-a-uuid', status: 'received', atMillis: 1 })).toBeNull();
    expect(outgoingFor({ kind: 'chat', familyId: 'f', incidentId: disp.incidentId.valid[0], id: 'x', senderName: 'D', message: '   ', atMillis: 1 })).toBeNull();
  });
});

describe('bridge secrets at rest', () => {
  const secret = 'a'.repeat(32);
  it('refuses a missing or short secret', () => {
    expect(() => assertBridgeSecret(undefined)).toThrow();
    expect(() => assertBridgeSecret('x'.repeat(31))).toThrow();
    expect(() => assertBridgeSecret(secret)).not.toThrow();
  });
  it('identity and family keys round-trip only under their own label and secret', () => {
    const sealer = new AtRestSealer(secret);
    const id = generateIdentity();
    const sealed = sealIdentity(sealer, id);
    const back = openIdentity(sealer, sealed);
    expect(back.deviceId).toBe(id.deviceId);
    expect(back.x25519Private.equals(id.x25519Private)).toBe(true);
    expect(() => openIdentity(new AtRestSealer('b'.repeat(32)), sealed)).toThrow();
    const k = sealer.seal(familyKeyLabel('f_a'), Buffer.alloc(32, 7));
    expect(sealer.open(familyKeyLabel('f_a'), k).equals(Buffer.alloc(32, 7))).toBe(true);
    expect(() => sealer.open(familyKeyLabel('f_b'), k)).toThrow();
  });
});

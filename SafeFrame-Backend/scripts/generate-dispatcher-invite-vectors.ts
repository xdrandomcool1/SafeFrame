// Generates docs/test-vectors/dispatcher-invite.json (docs/PAIRING_PROTOCOL.md §11a) from fixed
// inputs. Kotlin (DispatcherInviteTest), Swift (DispatcherInviteTests) and TS must reproduce it.
import { createPrivateKey, createPublicKey } from 'node:crypto';
import { writeFileSync } from 'node:fs';
import { b64u, deviceIdFor, dispatcherKey, open, seal, x25519Shared } from '../src/api/signature-crypto.js';

const bytes = (start: number, n = 32) => Buffer.from(Array.from({ length: n }, (_, i) => (start + i) & 0xff));
function x25519Pub(priv: Buffer): Buffer {
  const k = createPrivateKey({ key: Buffer.concat([Buffer.from('302e020100300506032b656e04220420', 'hex'), priv]), format: 'der', type: 'pkcs8' });
  return Buffer.from(createPublicKey(k).export({ format: 'jwk' }).x!, 'base64url');
}
function ed25519Pub(seed: Buffer): Buffer {
  const k = createPrivateKey({ key: Buffer.concat([Buffer.from('302e020100300506032b657004220420', 'hex'), seed]), format: 'der', type: 'pkcs8' });
  return Buffer.from(createPublicKey(k).export({ format: 'jwk' }).x!, 'base64url');
}

const parentX = bytes(0x40), parentXPub = x25519Pub(parentX);
const parentEdPub = ed25519Pub(bytes(0x70));
const parentDeviceId = deviceIdFor(parentEdPub);
const dispatcherX = bytes(0x20), dispatcherXPub = x25519Pub(dispatcherX);
const dispatcherEdPub = ed25519Pub(bytes(0x90));
const dispatcherDeviceId = deviceIdFor(dispatcherEdPub);
const inviteId = 'aW52aXRlLWZpeHR1cmUtMDE';
const inviteSecret = b64u.encode(bytes(0x55, 16));
const baseUrl = 'https://dispatch.example.test';
const expiresAt = 1761900900000;

const sharedParent = x25519Shared(parentX, parentXPub, dispatcherXPub);
const sharedDispatcher = x25519Shared(dispatcherX, dispatcherXPub, parentXPub);
if (!sharedParent.equals(sharedDispatcher)) throw new Error('shared mismatch');
const key = dispatcherKey(sharedParent, inviteId);
const familyKey = bytes(0xa0);
const familyId = 'f_fixture';
const nonce = bytes(0xe4, 12);
const wrapped = seal(key, nonce, { familyId: 'dispatcher', sender: parentDeviceId, id: inviteId, ts: 1761900000000 }, familyKey);
if (!open(key, wrapped).equals(familyKey)) throw new Error('roundtrip');

const link =
  `safeframe://dispatcher?u=${b64u.encode(Buffer.from(baseUrl, 'utf8'))}&d=${dispatcherDeviceId}` +
  `&k=${b64u.encode(dispatcherXPub)}&i=${inviteId}&s=${inviteSecret}&e=${expiresAt}`;

const joinBody = {
  inviteId, inviteSecret, familyId, parentDeviceId,
  parentX25519: b64u.encode(parentXPub), childName: 'Anna', wrappedFamilyKey: wrapped,
};

const out = {
  version: 1,
  description: 'Dispatcher invite fixtures (docs/PAIRING_PROTOCOL.md §11a). Binary values are base64url without padding. DEMO ONLY.',
  invite: { baseUrl, dispatcherDeviceId, dispatcherX25519Public: b64u.encode(dispatcherXPub), inviteId, inviteSecret, expiresAt, link },
  parent: { x25519Private: b64u.encode(parentX), x25519Public: b64u.encode(parentXPub), deviceId: parentDeviceId },
  dispatcher: { x25519Private: b64u.encode(dispatcherX), x25519Public: b64u.encode(dispatcherXPub), deviceId: dispatcherDeviceId },
  sharedSecret: b64u.encode(sharedParent),
  dispatcherKey: b64u.encode(key),
  familyKey: b64u.encode(familyKey),
  wrapNonce: b64u.encode(nonce),
  wrappedFamilyKey: wrapped,
  joinBody,
};
writeFileSync(new URL('../../docs/test-vectors/dispatcher-invite.json', import.meta.url), JSON.stringify(out, null, 2) + '\n');
console.log('wrote dispatcher-invite.json', dispatcherDeviceId);

// Generates docs/test-vectors/envelope.json from fixed inputs. Run once; the output is committed
// and every platform (Kotlin, Swift, TS) must reproduce it byte for byte.
import { createPrivateKey, createPublicKey } from 'node:crypto';
import { writeFileSync } from 'node:fs';
import {
  b64u, canonicalRequest, deviceIdFor, ed25519PrivateKey, pairKey, sasIndices, SAS_EMOJI, seal, signRequest, x25519Shared,
} from '../src/api/signature-crypto.js';

const bytes = (start: number, n = 32) => Buffer.from(Array.from({ length: n }, (_, i) => (start + i) & 0xff));

function x25519Pub(priv: Buffer): Buffer {
  const k = createPrivateKey({ key: Buffer.concat([Buffer.from('302e020100300506032b656e04220420', 'hex'), priv]), format: 'der', type: 'pkcs8' });
  return Buffer.from(createPublicKey(k).export({ format: 'jwk' }).x!, 'base64url');
}
function ed25519Pub(seed: Buffer): Buffer {
  const k = createPrivateKey({ key: Buffer.concat([Buffer.from('302e020100300506032b657004220420', 'hex'), seed]), format: 'der', type: 'pkcs8' });
  return Buffer.from(createPublicKey(k).export({ format: 'jwk' }).x!, 'base64url');
}

const childX = bytes(0x10), parentX = bytes(0x40);
const childXPub = x25519Pub(childX), parentXPub = x25519Pub(parentX);
const edSeed = bytes(0x70), edPub = ed25519Pub(edSeed);
const deviceId = deviceIdFor(edPub);
const sid = 'c2lkLWZpeHR1cmUtMDAwMQ';

const shared = x25519Shared(childX, childXPub, parentXPub);
const pk = pairKey(shared, sid);
const sas = sasIndices(shared, sid);

const familyKey = bytes(0xa0);
const plaintext = '{"type":"time_request","body":{"id":1761900000000,"minutes":25,"reason":"HOMEWORK"},"sentAt":1761900000000}';
const header = { familyId: 'f_fixture', sender: deviceId, id: '6f1c0b2e-3c4d-4e5f-8a9b-0c1d2e3f4a5b', ts: 1761900000000 };
const nonce = bytes(0xd0, 12);
const envelope = seal(familyKey, nonce, header, Buffer.from(plaintext, 'utf8'));
const wrapped = seal(pk, bytes(0xe0, 12), { familyId: 'pairing', sender: deviceId, id: sid, ts: 1761900000000 }, familyKey);

const body = Buffer.from(JSON.stringify(envelope), 'utf8');
const canonical = canonicalRequest('POST', '/families/f_fixture/messages', '1761900000000', 'bm9uY2UtZml4dHVyZS0wMQ', body);
const signature = signRequest(ed25519PrivateKey(edSeed, edPub), canonical);

const out = {
  version: 1,
  description: 'Cross-language wire fixtures (docs/PAIRING_PROTOCOL.md). Binary values are base64url without padding.',
  identity: { ed25519Seed: b64u.encode(edSeed), ed25519Public: b64u.encode(edPub), deviceId },
  pairing: {
    sid,
    childX25519Private: b64u.encode(childX), childX25519Public: b64u.encode(childXPub),
    parentX25519Private: b64u.encode(parentX), parentX25519Public: b64u.encode(parentXPub),
    sharedSecret: b64u.encode(shared), pairKey: b64u.encode(pk),
    sasIndices: sas, sasEmoji: sas.map((i) => SAS_EMOJI[i]).join(''),
  },
  envelope: { familyKey: b64u.encode(familyKey), nonce: b64u.encode(nonce), header, plaintext, expected: envelope },
  wrappedFamilyKey: { pairKey: b64u.encode(pk), nonce: b64u.encode(bytes(0xe0, 12)), expected: wrapped },
  signedRequest: {
    method: 'POST', path: '/families/f_fixture/messages', timestamp: '1761900000000', nonce: 'bm9uY2UtZml4dHVyZS0wMQ',
    body: body.toString('utf8'), canonical, signature,
  },
};
writeFileSync(new URL('../../docs/test-vectors/envelope.json', import.meta.url), JSON.stringify(out, null, 2) + '\n');
console.log('wrote envelope.json', sas, deviceId);

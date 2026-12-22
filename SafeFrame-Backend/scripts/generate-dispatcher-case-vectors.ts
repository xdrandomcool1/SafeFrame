// Generates docs/test-vectors/dispatcher-cases.json (docs/PAIRING_PROTOCOL.md §12) from fixed inputs.
// Kotlin, Swift and TypeScript must reproduce it. DEMO ONLY.
import { createPrivateKey, createPublicKey } from 'node:crypto';
import { writeFileSync } from 'node:fs';
import { b64u, deviceIdFor, seal, x25519Shared } from '../src/api/signature-crypto.js';
import { encodePlaintext } from '../src/dispatcher/bridge/wire.js';
import { caseStatusBody, caseWrapKey, wrapCaseKey } from '../src/dispatcher/case-wire.js';

const bytes = (start: number, n = 32) => Buffer.from(Array.from({ length: n }, (_, i) => (start + i) & 0xff));
const publicOf = (prefix: string, priv: Buffer) => {
  const k = createPrivateKey({ key: Buffer.concat([Buffer.from(prefix, 'hex'), priv]), format: 'der', type: 'pkcs8' });
  return Buffer.from(createPublicKey(k).export({ format: 'jwk' }).x!, 'base64url');
};
const device = (x: Buffer, edSeed: Buffer) => {
  const xPub = publicOf('302e020100300506032b656e04220420', x);
  return { x25519Private: x, x25519Public: xPub, deviceId: deviceIdFor(publicOf('302e020100300506032b657004220420', edSeed)) };
};
const text = (d: ReturnType<typeof device>) => ({ x25519Private: b64u.encode(d.x25519Private), x25519Public: b64u.encode(d.x25519Public), deviceId: d.deviceId });

const child = device(bytes(0x40), bytes(0x70));
const parent = device(bytes(0x30), bytes(0xb0));
const dispatcher = device(bytes(0x20), bytes(0x90));
const familyId = 'f_fixture';
const caseId = '3f2b8c14-9d5e-4a7b-8c61-0e2f4a6b8c10';
const caseKey = bytes(0xc0);
const at = 1761900000000;

const shared = x25519Shared(child.x25519Private, child.x25519Public, dispatcher.x25519Public);
const wrapNonce = bytes(0xe4, 12);
const wrappedKey = wrapCaseKey({
  childX25519Private: child.x25519Private, childX25519Public: child.x25519Public, childDeviceId: child.deviceId,
  dispatcherX25519Public: dispatcher.x25519Public, caseId, caseKey, ts: at, nonce: wrapNonce,
});

let n = 0;
/** One case message: body, the exact plaintext, and the envelope sealed with the case key. */
const message = (from: string, sender: string, type: string, body: Record<string, unknown>, ts: number) => {
  n++;
  const id = `00000000-0000-4000-8000-${String(n).padStart(12, '0')}`;
  const nonce = bytes(n * 16, 12);
  const plaintext = encodePlaintext(type, body, ts);
  return { from, type, body, plaintext: plaintext.toString('utf8'), envelope: seal(caseKey, nonce, { familyId, sender, id, ts }, plaintext) };
};

const messages = {
  open: message('CHILD', child.deviceId, 'case_open', { incidentId: caseId, createdAt: at, childName: 'Anna', lat: 47.4979, lon: 19.0402, accuracy: 12.5, locAt: at - 5000 }, at),
  openWithoutPosition: message('CHILD', child.deviceId, 'case_open', { incidentId: caseId, createdAt: at }, at),
  location: message('CHILD', child.deviceId, 'case_location', { incidentId: caseId, lat: 47.4985, lon: 19.041, accuracy: 8, at: at + 30000 }, at + 30000),
  familyChat: message('PARENT', parent.deviceId, 'case_chat', { id: '7c9e6679-7425-40de-944b-e07fc1f90ae7', incidentId: caseId, senderName: 'Szülő', message: 'Úton vagyok.', atMillis: at + 40000 }, at + 40000),
  end: message('CHILD', child.deviceId, 'case_end', { incidentId: caseId, at: at + 90000 }, at + 90000),
  statusReceived: message('DISPATCHER', dispatcher.deviceId, 'case_status', caseStatusBody({ incidentId: caseId, status: 'received', atMillis: at + 1000 }), at + 1000),
  statusTaken: message('DISPATCHER', dispatcher.deviceId, 'case_status', caseStatusBody({ incidentId: caseId, status: 'taken', atMillis: at + 20000, organization: 'Teszt Ügyelet' }), at + 20000),
  dispatcherChat: message('DISPATCHER', dispatcher.deviceId, 'case_chat', { id: '16fd2706-8baf-433b-82eb-8c7fada847da', incidentId: caseId, senderName: 'Teszt Ügyelet', message: 'Látjuk, hol vagy.', atMillis: at + 25000 }, at + 25000),
  witness: message('DISPATCHER', dispatcher.deviceId, 'case_witness', { incidentId: caseId, reportId: 'r-1', hasPhoto: true, atMillis: at + 60000, description: 'Piros kabát', lat: 47.4981, lon: 19.0405 }, at + 60000),
  statusClosed: message('DISPATCHER', dispatcher.deviceId, 'case_status', caseStatusBody({ incidentId: caseId, status: 'closed', atMillis: at + 120000, organization: 'Teszt Ügyelet', reason: 'SAFE', note: 'A szülő megérkezett.' }), at + 120000),
};

const out = {
  version: 1,
  description: 'Dispatcher case fixtures (docs/PAIRING_PROTOCOL.md §12). Binary values are base64url without padding. DEMO ONLY.',
  familyId,
  caseId,
  child: text(child),
  parent: text(parent),
  dispatcher: text(dispatcher),
  sharedSecret: b64u.encode(shared),
  wrapKey: b64u.encode(caseWrapKey(shared, caseId)),
  caseKey: b64u.encode(caseKey),
  wrapNonce: b64u.encode(wrapNonce),
  wrappedKey,
  openRequest: { caseId, dispatcher: dispatcher.deviceId, wrappedKey, opening: messages.open.envelope },
  sosIncident: { id: caseId, createdAt: at, caseKey: b64u.encode(caseKey) },
  messages,
  closeReasons: ['SAFE', 'FALSE_ALARM', 'HANDED_OVER', 'UNREACHABLE'],
};
writeFileSync(new URL('../../docs/test-vectors/dispatcher-cases.json', import.meta.url), JSON.stringify(out, null, 2) + '\n');
console.log('wrote dispatcher-cases.json');

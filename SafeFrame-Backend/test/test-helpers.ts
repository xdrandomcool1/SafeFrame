import { generateKeyPairSync, randomBytes, randomUUID, type KeyObject } from 'node:crypto';
import type { FastifyInstance } from 'fastify';
import { b64u, canonicalRequest, deviceIdFor, seal, signRequest } from '../src/api/signature-crypto.js';

export interface TestDevice {
  id: string;
  edPublic: string;
  xPublic: string;
  privateKey: KeyObject;
}

export function newDevice(): TestDevice {
  const ed = generateKeyPairSync('ed25519');
  const x = generateKeyPairSync('x25519');
  const edRaw = Buffer.from(ed.publicKey.export({ format: 'jwk' }).x!, 'base64url');
  return {
    id: deviceIdFor(edRaw),
    edPublic: b64u.encode(edRaw),
    xPublic: x.publicKey.export({ format: 'jwk' }).x!,
    privateKey: ed.privateKey,
  };
}

export function signedHeaders(d: TestDevice, method: string, url: string, body: string, ts = Date.now(), nonce = b64u.encode(randomBytes(16))) {
  const canonical = canonicalRequest(method, url, String(ts), nonce, Buffer.from(body, 'utf8'));
  return {
    'content-type': 'application/json',
    'x-sf-device': d.id,
    'x-sf-timestamp': String(ts),
    'x-sf-nonce': nonce,
    'x-sf-signature': signRequest(d.privateKey, canonical),
  };
}

/** [now] signs with the test's fake clock (a test that moves the relay's clock past the 5-minute skew). */
export function client(app: FastifyInstance, now: () => number = Date.now) {
  return async function call(d: TestDevice, method: 'GET' | 'POST' | 'PUT' | 'DELETE', url: string, payload?: unknown) {
    const body = payload === undefined ? '' : JSON.stringify(payload);
    const headers = signedHeaders(d, method, url, body, now());
    if (!body) delete (headers as Partial<typeof headers>)['content-type'];
    const res = await app.inject({ method, url, headers, payload: body || undefined });
    return { status: res.statusCode, json: res.body ? res.json() : undefined };
  };
}

export async function register(app: FastifyInstance, d: TestDevice, platform: 'ios' | 'android', pushToken = `tok-${d.id}`) {
  const res = await client(app)(d, 'POST', '/devices', { ed25519Public: d.edPublic, x25519Public: d.xPublic, platform, pushToken });
  if (res.status !== 201) throw new Error(`register failed ${res.status} ${JSON.stringify(res.json)}`);
}

export function envelopeFor(familyId: string, sender: string, key = randomBytes(32)) {
  return seal(key, randomBytes(12), { familyId, sender, id: randomUUID(), ts: Date.now() }, Buffer.from('{"type":"heartbeat","body":{},"sentAt":0}'));
}

/**
 * Child creates a session, parent claims with the code, child confirms. Returns the family id.
 * [newFamily] = a 1.14.0+ multi-child parent app (the child gets its own family).
 */
export async function pair(app: FastifyInstance, child: TestDevice, parent: TestDevice, newFamily = false) {
  const call = client(app);
  const session = await call(child, 'POST', '/pairing');
  const claim = await call(parent, 'POST', `/pairing/${session.json.sid}/claim`, {
    code: session.json.code,
    ...(session.json.childFamilyId ? {} : { wrappedFamilyKey: 'd3JhcHBlZA' }),
    ...(newFamily ? { newFamily: true } : {}),
  });
  if (claim.status !== 200) throw new Error(`claim ${claim.status} ${JSON.stringify(claim.json)}`);
  const confirm = await call(child, 'POST', `/pairing/${session.json.sid}/confirm`, claim.json.childSuppliesKey ? { wrappedFamilyKey: 'd3JhcHBlZA' } : {});
  if (confirm.status !== 200) throw new Error(`confirm ${confirm.status}`);
  return confirm.json.familyId as string;
}

/** A device whose x25519 private key the test holds (key agreement). */
export interface KeyedDevice extends TestDevice {
  xPrivate: Buffer;
}

export function keyedDevice(): KeyedDevice {
  const ed = generateKeyPairSync('ed25519');
  const x = generateKeyPairSync('x25519').privateKey.export({ format: 'jwk' });
  const edRaw = Buffer.from(ed.publicKey.export({ format: 'jwk' }).x!, 'base64url');
  return { id: deviceIdFor(edRaw), edPublic: b64u.encode(edRaw), xPublic: x.x!, xPrivate: b64u.decode(x.d!), privateKey: ed.privateKey };
}

/** The bytes behind an authenticator secret (RFC 4648 base32, no padding). */
export const unbase32 = (s: string): Buffer => {
  const bits = [...s].map((c) => 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567'.indexOf(c).toString(2).padStart(5, '0')).join('');
  return Buffer.from(bits.match(/.{8}/g)!.map((b) => parseInt(b, 2)));
};

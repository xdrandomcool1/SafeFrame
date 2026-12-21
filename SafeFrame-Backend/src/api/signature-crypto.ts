// Wire-format primitives from docs/PAIRING_PROTOCOL.md. The server itself only needs
// deviceIdFor / verifyRequest; seal/open/hkdf/sas exist so the cross-language contract test
// can check that Kotlin, Swift and TypeScript produce byte-identical envelopes.
import {
  createHmac,
  pbkdf2Sync,
  createCipheriv,
  createDecipheriv,
  createHash,
  createPrivateKey,
  createPublicKey,
  diffieHellman,
  hkdfSync,
  sign as nodeSign,
  verify as nodeVerify,
  type KeyObject,
} from 'node:crypto';

export const b64u = {
  encode: (bytes: Uint8Array): string => Buffer.from(bytes).toString('base64url'),
  decode: (text: string): Buffer => Buffer.from(text, 'base64url'),
};

export const sha256 = (data: Uint8Array | string): Buffer => createHash('sha256').update(data).digest();

/** First 22 chars of base64url(SHA-256(ed25519 public key)). */
export function deviceIdFor(ed25519Public: Uint8Array): string {
  return b64u.encode(sha256(ed25519Public)).slice(0, 22);
}

export function ed25519PublicKey(raw: Uint8Array): KeyObject {
  if (raw.length !== 32) throw new Error('ed25519 public key must be 32 bytes');
  return createPublicKey({ key: { kty: 'OKP', crv: 'Ed25519', x: b64u.encode(raw) }, format: 'jwk' });
}

export function ed25519PrivateKey(seed: Uint8Array, pub: Uint8Array): KeyObject {
  return createPrivateKey({
    key: { kty: 'OKP', crv: 'Ed25519', d: b64u.encode(seed), x: b64u.encode(pub) },
    format: 'jwk',
  });
}

export function canonicalRequest(
  method: string,
  pathAndQuery: string,
  timestamp: string,
  nonce: string,
  body: Uint8Array,
): string {
  return ['SF1', method.toUpperCase(), pathAndQuery, timestamp, nonce, sha256(body).toString('hex')].join('\n');
}

export function signRequest(privateKey: KeyObject, canonical: string): string {
  return b64u.encode(nodeSign(null, Buffer.from(canonical, 'utf8'), privateKey));
}

export function verifyRequest(ed25519Public: Uint8Array, canonical: string, signature: string): boolean {
  try {
    const sig = b64u.decode(signature);
    if (sig.length !== 64) return false;
    return nodeVerify(null, Buffer.from(canonical, 'utf8'), ed25519PublicKey(ed25519Public), sig);
  } catch {
    return false;
  }
}

// --- Envelope (ChaCha20-Poly1305, RFC 8439) ---

export interface Envelope {
  v: 1;
  id: string;
  familyId: string;
  sender: string;
  ts: number;
  nonce: string;
  ct: string;
}

export function envelopeAad(e: Pick<Envelope, 'familyId' | 'sender' | 'id' | 'ts'>): Buffer {
  return Buffer.from(`SF1|${e.familyId}|${e.sender}|${e.id}|${e.ts}`, 'utf8');
}

export function seal(
  key: Uint8Array,
  nonce: Uint8Array,
  header: Pick<Envelope, 'familyId' | 'sender' | 'id' | 'ts'>,
  plaintext: Uint8Array,
): Envelope {
  if (key.length !== 32 || nonce.length !== 12) throw new Error('bad key or nonce length');
  const cipher = createCipheriv('chacha20-poly1305', key, nonce, { authTagLength: 16 });
  cipher.setAAD(envelopeAad(header), { plaintextLength: plaintext.length });
  const ct = Buffer.concat([cipher.update(plaintext), cipher.final(), cipher.getAuthTag()]);
  return { v: 1, ...header, nonce: b64u.encode(nonce), ct: b64u.encode(ct) };
}

export function open(key: Uint8Array, e: Envelope): Buffer {
  const data = b64u.decode(e.ct);
  if (data.length < 16) throw new Error('ciphertext too short');
  const decipher = createDecipheriv('chacha20-poly1305', key, b64u.decode(e.nonce), { authTagLength: 16 });
  decipher.setAAD(envelopeAad(e), { plaintextLength: data.length - 16 });
  decipher.setAuthTag(data.subarray(data.length - 16));
  return Buffer.concat([decipher.update(data.subarray(0, data.length - 16)), decipher.final()]);
}

// --- Pairing key agreement ---

export function x25519Shared(ownPrivate: Uint8Array, ownPublic: Uint8Array, peerPublic: Uint8Array): Buffer {
  const privateKey = createPrivateKey({
    key: { kty: 'OKP', crv: 'X25519', d: b64u.encode(ownPrivate), x: b64u.encode(ownPublic) },
    format: 'jwk',
  });
  const publicKey = createPublicKey({ key: { kty: 'OKP', crv: 'X25519', x: b64u.encode(peerPublic) }, format: 'jwk' });
  return diffieHellman({ privateKey, publicKey });
}

export function hkdf(ikm: Uint8Array, salt: Uint8Array, info: string, length: number): Buffer {
  return Buffer.from(hkdfSync('sha256', ikm, salt, Buffer.from(info, 'utf8'), length));
}

export const pairKey = (shared: Uint8Array, sid: string): Buffer => hkdf(shared, Buffer.from(sid, 'utf8'), 'safeframe/pair/v1', 32);
/** 4.1.0 dispatcher invite (docs/PAIRING_PROTOCOL.md §11a): wraps the family key for the dispatcher device. */
export const dispatcherKey = (shared: Uint8Array, inviteId: string): Buffer => hkdf(shared, Buffer.from(inviteId, 'utf8'), 'safeframe/dispatcher/v1', 32);

export const SAS_EMOJI = [
  '🐶', '🐱', '🐭', '🐹', '🐰', '🦊', '🐻', '🐼', '🐨', '🐯', '🦁', '🐮', '🐷', '🐸', '🐵', '🐔',
  '🐧', '🐦', '🐤', '🦆', '🦉', '🐴', '🦄', '🐝', '🐛', '🦋', '🐌', '🐞', '🐢', '🐍', '🐙', '🦀',
  '🐬', '🐳', '🐟', '🦈', '🐊', '🦒', '🐘', '🦔', '🌵', '🌲', '🌴', '🍀', '🍁', '🍄', '🌻', '🌙',
  '⭐', '🔥', '🌈', '⛄', '🍎', '🍋', '🍉', '🍇', '🍓', '🥕', '🌽', '🍩', '🎈', '🎁', '⚽', '🚀',
] as const;

/** 24 SAS bits → four 6-bit indices into SAS_EMOJI. */
export function sasIndices(shared: Uint8Array, sid: string): number[] {
  const b = hkdf(shared, Buffer.from(sid, 'utf8'), 'safeframe/sas/v1', 3);
  const bits = (b[0]! << 16) | (b[1]! << 8) | b[2]!;
  return [18, 12, 6, 0].map((shift) => (bits >> shift) & 0x3f);
}

// --- Family PIN proof at pairing (docs/PAIRING_PROTOCOL.md §3a) ---
// The relay never computes these: it only compares the parent's proof with the child's verifier.
// They exist for the cross-language contract test and the API tests.

/** PBKDF2-HMAC-SHA256(pin, salt, iterations) → 32 bytes, the same record the phones keep. */
export const pinHash = (pin: string, salt: Uint8Array, iterations: number): Buffer =>
  pbkdf2Sync(Buffer.from(pin, 'utf8'), salt, iterations, 32, 'sha256');

/** HMAC-SHA256(QR secret, "safeframe/pin-verifier/v1|" + b64u(hash)): stored by the relay. */
export const pinVerifier = (pinKey: Uint8Array, hash: Uint8Array): Buffer =>
  createHmac('sha256', pinKey).update(`safeframe/pin-verifier/v1|${b64u.encode(hash)}`, 'utf8').digest();

/** HMAC-SHA256(QR secret, "safeframe/pin-confirm/v1|sid|parentX25519|" + b64u(hash)): checked by the child. */
export const pinConfirm = (pinKey: Uint8Array, sid: string, parentX25519: string, hash: Uint8Array): Buffer =>
  createHmac('sha256', pinKey).update(`safeframe/pin-confirm/v1|${sid}|${parentX25519}|${b64u.encode(hash)}`, 'utf8').digest();

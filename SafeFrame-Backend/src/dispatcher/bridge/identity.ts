/**
 * The dispatcher bridge's own device identity (docs/PAIRING_PROTOCOL.md §1, §11a) and the
 * at-rest sealing of everything secret it keeps. DEMO ONLY — the dispatcher is simulated.
 *
 * - One identity per server (row id `default`): x25519 (key agreement for the §11a invite) and
 *   ed25519 (relay request signing); `deviceId = b64u(SHA-256(ed25519Public))[0..22]`.
 * - The private keys and every family key are sealed with a key derived from
 *   `SF_DISPATCHER_BRIDGE_SECRET` (≥ 32 chars): HKDF-SHA256 → ChaCha20-Poly1305, random 12-byte
 *   nonce, AAD = a label naming what is sealed (so a family key cannot be swapped for another
 *   family's row or for the identity). Format: `v1.<b64u nonce>.<b64u ct||tag>`.
 */
import { createCipheriv, createDecipheriv, generateKeyPairSync, randomBytes, type KeyObject } from 'node:crypto';
import type { Store } from '../../database/store-interface.js';
import { b64u, deviceIdFor, ed25519PrivateKey, hkdf } from '../../api/signature-crypto.js';

export const MIN_BRIDGE_SECRET_CHARS = 32;
export const BRIDGE_IDENTITY_ROW = 'default';

/** Refuses a missing or short secret: the bridge must never run with a guessable at-rest key. */
export function assertBridgeSecret(secret: string | undefined): asserts secret is string {
  if (!secret || secret.length < MIN_BRIDGE_SECRET_CHARS) {
    throw new Error(`SF_DISPATCHER_BRIDGE_SECRET must be set and at least ${MIN_BRIDGE_SECRET_CHARS} characters`);
  }
}

/** ChaCha20-Poly1305 sealing at rest, keyed from the bridge secret. */
export class AtRestSealer {
  private readonly key: Buffer;

  constructor(secret: string) {
    assertBridgeSecret(secret);
    this.key = hkdf(Buffer.from(secret, 'utf8'), Buffer.from('safeframe/dispatcher-bridge/at-rest', 'utf8'), 'v1', 32);
  }

  seal(label: string, plaintext: Uint8Array): string {
    const nonce = randomBytes(12);
    const cipher = createCipheriv('chacha20-poly1305', this.key, nonce, { authTagLength: 16 });
    cipher.setAAD(Buffer.from(label, 'utf8'), { plaintextLength: plaintext.length });
    const ct = Buffer.concat([cipher.update(plaintext), cipher.final(), cipher.getAuthTag()]);
    return `v1.${b64u.encode(nonce)}.${b64u.encode(ct)}`;
  }

  /** Throws when the blob is malformed, was sealed under another label or with another secret. */
  open(label: string, sealed: string): Buffer {
    const [v, n, c] = sealed.split('.');
    if (v !== 'v1' || !n || !c) throw new Error('bad sealed blob');
    const nonce = b64u.decode(n);
    const data = b64u.decode(c);
    if (nonce.length !== 12 || data.length < 16) throw new Error('bad sealed blob');
    const decipher = createDecipheriv('chacha20-poly1305', this.key, nonce, { authTagLength: 16 });
    decipher.setAAD(Buffer.from(label, 'utf8'), { plaintextLength: data.length - 16 });
    decipher.setAuthTag(data.subarray(data.length - 16));
    return Buffer.concat([decipher.update(data.subarray(0, data.length - 16)), decipher.final()]);
  }
}

export const familyKeyLabel = (familyId: string) => `family-key|${familyId}`;
const IDENTITY_LABEL = 'identity|v1';

export interface BridgeIdentity {
  deviceId: string;
  /** base64url raw keys */
  ed25519Public: string;
  x25519Public: string;
  /** raw 32-byte private keys */
  ed25519Seed: Buffer;
  x25519Private: Buffer;
  signingKey: KeyObject;
}

function fromRaw(raw: { edSeed: string; edPublic: string; xPrivate: string; xPublic: string }): BridgeIdentity {
  const edPub = b64u.decode(raw.edPublic);
  const edSeed = b64u.decode(raw.edSeed);
  return {
    deviceId: deviceIdFor(edPub),
    ed25519Public: raw.edPublic,
    x25519Public: raw.xPublic,
    ed25519Seed: edSeed,
    x25519Private: b64u.decode(raw.xPrivate),
    signingKey: ed25519PrivateKey(edSeed, edPub),
  };
}

export function generateIdentity(): BridgeIdentity {
  const ed = generateKeyPairSync('ed25519').privateKey.export({ format: 'jwk' });
  const x = generateKeyPairSync('x25519').privateKey.export({ format: 'jwk' });
  return fromRaw({ edSeed: ed.d!, edPublic: ed.x!, xPrivate: x.d!, xPublic: x.x! });
}

export function sealIdentity(sealer: AtRestSealer, id: BridgeIdentity): string {
  const json = JSON.stringify({
    edSeed: b64u.encode(id.ed25519Seed),
    edPublic: id.ed25519Public,
    xPrivate: b64u.encode(id.x25519Private),
    xPublic: id.x25519Public,
  });
  return sealer.seal(IDENTITY_LABEL, Buffer.from(json, 'utf8'));
}

export function openIdentity(sealer: AtRestSealer, sealed: string): BridgeIdentity {
  return fromRaw(JSON.parse(sealer.open(IDENTITY_LABEL, sealed).toString('utf8')));
}

/**
 * Loads the identity, creating and persisting it on first start. Two servers racing on an empty
 * table both end up with the first-written row. A secret that does not open the stored row
 * throws: rotating SF_DISPATCHER_BRIDGE_SECRET needs a deliberate reset (docs/DISPATCHER_BRIDGE.md).
 */
export async function loadOrCreateIdentity(store: Store, sealer: AtRestSealer, now: number): Promise<BridgeIdentity> {
  const existing = await store.getDispatcherBridgeIdentity(BRIDGE_IDENTITY_ROW);
  if (existing) return openIdentity(sealer, existing.sealed);
  const fresh = generateIdentity();
  const stored = await store.initDispatcherBridgeIdentity({ id: BRIDGE_IDENTITY_ROW, sealed: sealIdentity(sealer, fresh), createdAt: now });
  return openIdentity(sealer, stored.sealed);
}

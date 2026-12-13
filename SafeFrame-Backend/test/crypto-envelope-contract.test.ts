// Cross-language envelope contract: the Kotlin (SafeFrame-Android/core) and Swift (SafeFrameKit)
// suites load the same file and must produce the same bytes.
import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import {
  b64u, canonicalRequest, deviceIdFor, ed25519PrivateKey, open, pairKey, pinConfirm, pinHash, pinVerifier, sasIndices, SAS_EMOJI, seal, signRequest, verifyRequest, x25519Shared,
} from '../src/api/signature-crypto.js';

const v = JSON.parse(readFileSync(new URL('../../docs/test-vectors/envelope.json', import.meta.url), 'utf8'));
const d = b64u.decode;

describe('envelope contract (docs/test-vectors/envelope.json)', () => {
  it('derives the device id', () => {
    expect(deviceIdFor(d(v.identity.ed25519Public))).toBe(v.identity.deviceId);
  });

  it('agrees on the X25519 secret, pair key and SAS from both sides', () => {
    const p = v.pairing;
    const fromChild = x25519Shared(d(p.childX25519Private), d(p.childX25519Public), d(p.parentX25519Public));
    const fromParent = x25519Shared(d(p.parentX25519Private), d(p.parentX25519Public), d(p.childX25519Public));
    expect(b64u.encode(fromChild)).toBe(p.sharedSecret);
    expect(b64u.encode(fromParent)).toBe(p.sharedSecret);
    expect(b64u.encode(pairKey(fromChild, p.sid))).toBe(p.pairKey);
    const sas = sasIndices(fromChild, p.sid);
    expect(sas).toEqual(p.sasIndices);
    expect(sas.map((i) => SAS_EMOJI[i]).join('')).toBe(p.sasEmoji);
  });

  it('seals the envelope byte-identically and opens it', () => {
    const e = v.envelope;
    const sealed = seal(d(e.familyKey), d(e.nonce), e.header, Buffer.from(e.plaintext, 'utf8'));
    expect(sealed).toEqual(e.expected);
    expect(open(d(e.familyKey), e.expected).toString('utf8')).toBe(e.plaintext);
  });

  it('rejects a tampered header (AAD binding)', () => {
    const e = v.envelope;
    expect(() => open(d(e.familyKey), { ...e.expected, sender: 'AAAAAAAAAAAAAAAAAAAAAA' })).toThrow();
    expect(() => open(d(e.familyKey), { ...e.expected, ts: e.expected.ts + 1 })).toThrow();
  });

  it('wraps the family key under the pair key', () => {
    const w = v.wrappedFamilyKey;
    expect(b64u.encode(open(d(w.pairKey), w.expected))).toBe(v.envelope.familyKey);
  });

  it('builds the canonical request and a deterministic Ed25519 signature', () => {
    const r = v.signedRequest;
    const canonical = canonicalRequest(r.method, r.path, r.timestamp, r.nonce, Buffer.from(r.body, 'utf8'));
    expect(canonical).toBe(r.canonical);
    const key = ed25519PrivateKey(d(v.identity.ed25519Seed), d(v.identity.ed25519Public));
    expect(signRequest(key, canonical)).toBe(r.signature);
    expect(verifyRequest(d(v.identity.ed25519Public), canonical, r.signature)).toBe(true);
  });
});

const pv = JSON.parse(readFileSync(new URL('../../docs/test-vectors/pin.json', import.meta.url), 'utf8'));

describe('family PIN proof contract (docs/test-vectors/pin.json)', () => {
  it('derives the PBKDF2 hash, the verifier and the confirmation byte for byte', () => {
    const hash = pinHash(pv.pin, d(pv.salt), pv.iterations);
    expect(b64u.encode(hash)).toBe(pv.hash);
    expect(b64u.encode(pinVerifier(d(pv.pinKey), hash))).toBe(pv.verifier);
    expect(b64u.encode(pinConfirm(d(pv.pinKey), pv.sid, pv.parentX25519, hash))).toBe(pv.confirm);
    const wrong = pinHash(pv.wrongPin, d(pv.salt), pv.iterations);
    expect(b64u.encode(pinVerifier(d(pv.pinKey), wrong))).toBe(pv.wrongVerifier);
  });
});

import { generateKeyPairSync, createSign } from 'node:crypto';
import { describe, expect, it } from 'vitest';
import { googleVerifier } from '../src/api/google-signin-verify.js';

const { privateKey, publicKey } = generateKeyPairSync('rsa', { modulusLength: 2048 });
const jwk = { ...publicKey.export({ format: 'jwk' }), kid: 'k1', alg: 'RS256', use: 'sig' };
const certs = async () => new Response(JSON.stringify({ keys: [jwk] }), { headers: { 'cache-control': 'public, max-age=600' } });

function token(payload: Record<string, unknown>, kid = 'k1') {
  const enc = (o: unknown) => Buffer.from(JSON.stringify(o)).toString('base64url');
  const head = `${enc({ alg: 'RS256', kid, typ: 'JWT' })}.${enc(payload)}`;
  const sig = createSign('RSA-SHA256').update(head).sign(privateKey).toString('base64url');
  return `${head}.${sig}`;
}

describe('Google ID token verification', () => {
  const now = 1_800_000_000_000;
  const verify = googleVerifier(['web-client', 'ios-client'], certs as typeof fetch, () => now);
  const good = { iss: 'https://accounts.google.com', aud: 'web-client', sub: '1234', exp: now / 1000 + 300, iat: now / 1000 };

  it('accepts a valid token and returns only the subject', async () => {
    expect(await verify(token(good))).toEqual({ sub: '1234' });
    expect(await verify(token({ ...good, aud: 'ios-client', iss: 'accounts.google.com' }))).toEqual({ sub: '1234' });
  });

  it('rejects other audiences, issuers, expired tokens, unknown keys and tampering', async () => {
    await expect(verify(token({ ...good, aud: 'someone-else' }))).rejects.toThrow('aud');
    await expect(verify(token({ ...good, iss: 'https://evil.example' }))).rejects.toThrow('iss');
    await expect(verify(token({ ...good, exp: now / 1000 - 3600 }))).rejects.toThrow('expired');
    await expect(verify(token(good, 'k2'))).rejects.toThrow('unknown_kid');
    const [h, , s] = token(good).split('.');
    const forged = Buffer.from(JSON.stringify({ ...good, sub: 'admin' })).toString('base64url');
    await expect(verify(`${h}.${forged}.${s}`)).rejects.toThrow('signature');
  });

  it('accepts an aud array only when one of our client ids is in it (1.19.2)', async () => {
    // String(['web-client', 'other']) would be "web-client,other" and never match.
    expect(await verify(token({ ...good, aud: ['web-client', 'someone-else'] }))).toEqual({ sub: '1234' });
    await expect(verify(token({ ...good, aud: ['someone-else', 'another-one'] }))).rejects.toThrow('aud');
  });

  it('rejects a token that is not fresh: missing, stale or future iat (1.19.2)', async () => {
    const noIat = { ...good, iat: undefined };
    await expect(verify(token(noIat))).rejects.toThrow('iat');
    // 6 minutes old: still unexpired (exp is an hour out), but too old to accept.
    await expect(verify(token({ ...good, iat: now / 1000 - 360 }))).rejects.toThrow('iat');
    // 4 minutes old is fine.
    expect(await verify(token({ ...good, iat: now / 1000 - 240 }))).toEqual({ sub: '1234' });
    // From the future beyond the 60 s clock skew.
    await expect(verify(token({ ...good, iat: now / 1000 + 120 }))).rejects.toThrow('iat');
    expect(await verify(token({ ...good, iat: now / 1000 + 30 }))).toEqual({ sub: '1234' });
  });

  it('validates a nonce when the token carries one, and hands it back (1.19.2)', async () => {
    expect(await verify(token({ ...good, nonce: 'abcdefgh-1234' }))).toEqual({ sub: '1234', nonce: 'abcdefgh-1234' });
    await expect(verify(token({ ...good, nonce: 42 }))).rejects.toThrow('nonce');
    await expect(verify(token({ ...good, nonce: 'short' }))).rejects.toThrow('nonce');
    await expect(verify(token({ ...good, nonce: 'bad nonce with spaces' }))).rejects.toThrow('nonce');
    // No nonce claim: nothing to validate, nothing handed back.
    expect(await verify(token(good))).toEqual({ sub: '1234' });
  });
});

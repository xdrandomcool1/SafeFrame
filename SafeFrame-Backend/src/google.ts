import { createPublicKey, createVerify, type JsonWebKey } from 'node:crypto';

/** What the relay keeps from a Google ID token: the stable subject, nothing else. */
export interface GoogleIdentity {
  sub: string;
}

export type GoogleVerifier = (idToken: string) => Promise<GoogleIdentity>;

const CERTS_URL = 'https://www.googleapis.com/oauth2/v3/certs';
const ISSUERS = new Set(['accounts.google.com', 'https://accounts.google.com']);

export class GoogleTokenError extends Error {}

function decodePart(part: string): Record<string, unknown> {
  return JSON.parse(Buffer.from(part, 'base64url').toString('utf8'));
}

/**
 * Verifies a Google ID token (RS256) against Google's published keys and our OAuth client ids
 * (`aud`). Keys are cached for the max-age Google sends.
 */
export function googleVerifier(clientIds: string[], fetchFn: typeof fetch = fetch, now: () => number = Date.now): GoogleVerifier {
  let cache: { keys: Map<string, JsonWebKey>; expiresAt: number } | null = null;

  async function keys(): Promise<Map<string, JsonWebKey>> {
    if (cache && cache.expiresAt > now()) return cache.keys;
    const res = await fetchFn(CERTS_URL);
    if (!res.ok) throw new GoogleTokenError(`certs ${res.status}`);
    const body = (await res.json()) as { keys: (JsonWebKey & { kid: string })[] };
    const maxAge = Number(/max-age=(\d+)/.exec(res.headers.get('cache-control') ?? '')?.[1] ?? 3600);
    cache = { keys: new Map(body.keys.map((k) => [k.kid, k])), expiresAt: now() + maxAge * 1000 };
    return cache.keys;
  }

  return async (idToken) => {
    const parts = idToken.split('.');
    if (parts.length !== 3) throw new GoogleTokenError('malformed');
    const header = decodePart(parts[0]!);
    const payload = decodePart(parts[1]!);
    if (header.alg !== 'RS256' || typeof header.kid !== 'string') throw new GoogleTokenError('alg');
    const jwk = (await keys()).get(header.kid);
    if (!jwk) throw new GoogleTokenError('unknown_kid');
    const verify = createVerify('RSA-SHA256');
    verify.update(`${parts[0]}.${parts[1]}`);
    if (!verify.verify(createPublicKey({ key: jwk, format: 'jwk' }), Buffer.from(parts[2]!, 'base64url'))) {
      throw new GoogleTokenError('signature');
    }
    if (!ISSUERS.has(String(payload.iss))) throw new GoogleTokenError('iss');
    if (!clientIds.includes(String(payload.aud))) throw new GoogleTokenError('aud');
    if (typeof payload.exp !== 'number' || payload.exp * 1000 < now() - 60_000) throw new GoogleTokenError('expired');
    if (typeof payload.sub !== 'string' || !payload.sub) throw new GoogleTokenError('sub');
    return { sub: payload.sub };
  };
}

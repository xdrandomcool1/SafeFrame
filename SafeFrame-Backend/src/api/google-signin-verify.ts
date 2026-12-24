import { createPublicKey, createVerify, type JsonWebKey } from 'node:crypto';

/** What the relay keeps from a Google ID token: the stable subject, nothing else. */
export interface GoogleIdentity {
  sub: string;
  /** 1.19.2: the token's nonce, when it carried one (validated here, never stored by the relay). */
  nonce?: string;
}

export type GoogleVerifier = (idToken: string) => Promise<GoogleIdentity>;

const CERTS_URL = 'https://www.googleapis.com/oauth2/v3/certs';
const ISSUERS = new Set(['accounts.google.com', 'https://accounts.google.com']);
const JWKS_FORCE_REFRESH_COOLDOWN_MS = 60_000;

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
  let lastForceRefreshAt = -Infinity;

  async function fetchKeys(): Promise<Map<string, JsonWebKey>> {
    const res = await fetchFn(CERTS_URL);
    if (!res.ok) throw new GoogleTokenError(`certs ${res.status}`);
    const body = (await res.json()) as { keys: (JsonWebKey & { kid: string })[] };
    const maxAge = Number(/max-age=(\d+)/.exec(res.headers.get('cache-control') ?? '')?.[1] ?? 3600);
    cache = { keys: new Map(body.keys.map((k) => [k.kid, k])), expiresAt: now() + maxAge * 1000 };
    return cache.keys;
  }

  async function keyFor(kid: string): Promise<JsonWebKey | undefined> {
    const fromCache = cache !== null && cache.expiresAt > now();
    const current = fromCache ? cache!.keys : await fetchKeys();
    const found = current.get(kid);
    if (found || !fromCache) return found;
    // Key rotation: allow at most one forced JWKS refresh per 60 s on a cached kid miss.
    const t = now();
    if (t - lastForceRefreshAt < JWKS_FORCE_REFRESH_COOLDOWN_MS) return undefined;
    lastForceRefreshAt = t;
    return (await fetchKeys()).get(kid);
  }

  return async (idToken) => {
    const parts = idToken.split('.');
    if (parts.length !== 3) throw new GoogleTokenError('malformed');
    const header = decodePart(parts[0]!);
    const payload = decodePart(parts[1]!);
    if (header.alg !== 'RS256' || typeof header.kid !== 'string') throw new GoogleTokenError('alg');
    const jwk = await keyFor(header.kid);
    if (!jwk) throw new GoogleTokenError('unknown_kid');
    const verify = createVerify('RSA-SHA256');
    verify.update(`${parts[0]}.${parts[1]}`);
    if (!verify.verify(createPublicKey({ key: jwk, format: 'jwk' }), Buffer.from(parts[2]!, 'base64url'))) {
      throw new GoogleTokenError('signature');
    }
    if (!ISSUERS.has(String(payload.iss))) throw new GoogleTokenError('iss');
    // 1.19.2: aud may be a string or an array (JWT) — String(array) joins with commas and never
    // matches a client id, so compare element by element.
    const aud = Array.isArray(payload.aud) ? payload.aud.map(String) : [String(payload.aud)];
    if (!aud.some((a) => clientIds.includes(a))) throw new GoogleTokenError('aud');
    if (typeof payload.exp !== 'number' || payload.exp * 1000 < now() - 60_000) throw new GoogleTokenError('expired');
    // 1.19.2: the token must be fresh — issued at most 5 minutes ago, so a captured token cannot
    // be replayed hours later while still unexpired — and not from the future beyond the same
    // 60 s clock skew the exp check allows.
    if (
      typeof payload.iat !== 'number' ||
      payload.iat * 1000 < now() - 5 * 60_000 ||
      payload.iat * 1000 > now() + 60_000
    ) {
      throw new GoogleTokenError('iat');
    }
    // 1.19.2: a nonce, when the token carries one, must be well formed; it is handed back so the
    // caller can pin it to the sign-in request it made.
    let nonce: string | undefined;
    if (payload.nonce !== undefined) {
      if (typeof payload.nonce !== 'string' || !/^[A-Za-z0-9_-]{8,128}$/.test(payload.nonce)) {
        throw new GoogleTokenError('nonce');
      }
      nonce = payload.nonce;
    }
    if (typeof payload.sub !== 'string' || !payload.sub) throw new GoogleTokenError('sub');
    return nonce === undefined ? { sub: payload.sub } : { sub: payload.sub, nonce };
  };
}

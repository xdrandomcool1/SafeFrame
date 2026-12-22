/**
 * Signed relay calls for the dispatcher bridge (docs/PAIRING_PROTOCOL.md §2), exactly like the
 * apps: `SF1` canonical string, Ed25519 signature, 16-byte nonce, and the `401 stale` serverTime
 * clock-offset retry (the offset is kept for every later call). DEMO ONLY.
 */
import { randomBytes } from 'node:crypto';
import { b64u, canonicalRequest, signRequest, type Envelope } from '../../api/signature-crypto.js';
import type { BridgeIdentity } from './identity.js';

export interface RelayResponse {
  status: number;
  /** Parsed JSON body, or undefined for an empty body. */
  json: unknown;
}

/** One HTTP exchange; the default uses global fetch, tests use Fastify's inject. */
export type RelayTransport = (req: { method: string; url: string; headers: Record<string, string>; body?: string }) => Promise<{ status: number; body: string }>;

export const fetchTransport: RelayTransport = async ({ method, url, headers, body }) => {
  const res = await fetch(url, { method, headers, body, signal: AbortSignal.timeout(15_000) });
  return { status: res.status, body: await res.text() };
};

export class RelayError extends Error {
  constructor(
    readonly status: number,
    readonly code: string,
  ) {
    super(`relay ${status} ${code}`);
  }
  /** The relay says this device is no longer in the family (or no longer exists at all). */
  get accessLost(): boolean {
    return this.code === 'not_member' || this.code === 'unknown_device';
  }
}

export interface RelayMember {
  deviceId: string;
  role: string;
  x25519Public?: string;
  ed25519Public?: string;
}

export interface RelayClientOptions {
  baseUrl: string;
  identity: BridgeIdentity;
  transport?: RelayTransport;
  now?: () => number;
}

export class RelayClient {
  private readonly base: URL;
  private readonly transport: RelayTransport;
  private readonly now: () => number;
  /** serverTime - local clock, learned from a `401 stale` (RelayApi.clockOffsetMs in the apps). */
  clockOffsetMs = 0;

  constructor(private readonly opts: RelayClientOptions) {
    this.base = new URL(opts.baseUrl.endsWith('/') ? opts.baseUrl : `${opts.baseUrl}/`);
    this.transport = opts.transport ?? fetchTransport;
    this.now = opts.now ?? Date.now;
  }

  get deviceId(): string {
    return this.opts.identity.deviceId;
  }

  /** Signs and sends; re-signs once with the server's clock on `401 stale`. Non-2xx throws RelayError. */
  async request(method: 'GET' | 'POST' | 'PUT' | 'DELETE', path: string, payload?: unknown): Promise<RelayResponse> {
    const first = await this.send(method, path, payload);
    if (first.status === 401 && isObj(first.json) && first.json.error === 'stale' && typeof first.json.serverTime === 'number') {
      this.clockOffsetMs = first.json.serverTime - this.now();
      return this.check(await this.send(method, path, payload));
    }
    return this.check(first);
  }

  private check(res: RelayResponse): RelayResponse {
    if (res.status >= 200 && res.status < 300) return res;
    const code = isObj(res.json) && typeof res.json.error === 'string' ? res.json.error : 'error';
    throw new RelayError(res.status, code);
  }

  private async send(method: string, path: string, payload?: unknown): Promise<RelayResponse> {
    // The signed path is what the relay sees as req.url: the base URL's own path (if any) plus the route.
    const url = new URL(path.replace(/^\//, ''), this.base);
    const pathAndQuery = url.pathname + url.search;
    const body = payload === undefined ? '' : JSON.stringify(payload);
    const ts = String(this.now() + this.clockOffsetMs);
    const nonce = b64u.encode(randomBytes(16));
    const canonical = canonicalRequest(method, pathAndQuery, ts, nonce, Buffer.from(body, 'utf8'));
    const headers: Record<string, string> = {
      'x-sf-device': this.opts.identity.deviceId,
      'x-sf-timestamp': ts,
      'x-sf-nonce': nonce,
      'x-sf-signature': signRequest(this.opts.identity.signingKey, canonical),
    };
    if (body) headers['content-type'] = 'application/json';
    const res = await this.transport({ method, url: url.toString(), headers, body: body || undefined });
    let json: unknown;
    try {
      json = res.body ? JSON.parse(res.body) : undefined;
    } catch {
      json = undefined;
    }
    return { status: res.status, json };
  }

  /**
   * `POST /devices` with proof of possession. The relay accepts only `ios` / `android`; the bridge
   * registers as `android` with no push token (it polls, it never gets a push). 200 = already known.
   */
  async registerDevice(): Promise<void> {
    const id = this.opts.identity;
    await this.request('POST', '/devices', { ed25519Public: id.ed25519Public, x25519Public: id.x25519Public, platform: 'android' });
  }

  async members(familyId: string): Promise<RelayMember[]> {
    const res = await this.request('GET', `/families/${encodeURIComponent(familyId)}`);
    const members = isObj(res.json) && Array.isArray(res.json.members) ? res.json.members : [];
    return members.filter(isObj).map((m) => ({
      deviceId: String(m.deviceId),
      role: String(m.role),
      x25519Public: typeof m.x25519Public === 'string' ? m.x25519Public : undefined,
      ed25519Public: typeof m.ed25519Public === 'string' ? m.ed25519Public : undefined,
    }));
  }

  async fetchMessages(familyId: string, since: number, limit = 100): Promise<{ messages: { cursor: number; envelope: unknown }[]; next: number; more: boolean }> {
    const res = await this.request('GET', `/families/${encodeURIComponent(familyId)}/messages?since=${since}&limit=${limit}`);
    const j = isObj(res.json) ? res.json : {};
    const messages = Array.isArray(j.messages)
      ? j.messages.filter(isObj).map((m) => ({ cursor: Number(m.cursor), envelope: m.envelope }))
      : [];
    return { messages, next: typeof j.next === 'number' ? j.next : since, more: j.more === true };
  }

  async ack(familyId: string, cursor: number): Promise<void> {
    await this.request('POST', `/families/${encodeURIComponent(familyId)}/messages/ack`, { cursor });
  }

  async postMessage(familyId: string, envelope: Envelope): Promise<void> {
    await this.request('POST', `/families/${encodeURIComponent(familyId)}/messages`, envelope);
  }

  /** The bridge leaves the family itself (any member may remove its own row). */
  async leaveFamily(familyId: string): Promise<void> {
    await this.request('DELETE', `/families/${encodeURIComponent(familyId)}/members/${encodeURIComponent(this.opts.identity.deviceId)}`);
  }
}

function isObj(v: unknown): v is Record<string, unknown> {
  return typeof v === 'object' && v !== null && !Array.isArray(v);
}

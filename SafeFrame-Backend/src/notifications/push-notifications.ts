// Push trigger. Payloads carry only the opaque envelope (or just a cursor); the alert text the
// user sees is produced on the device after decryption. Tokens are never logged.
import { connect, type ClientHttp2Session } from 'node:http2';
import { createPrivateKey, createSign, sign as nodeSign } from 'node:crypto';
import type { Config } from '../server-config.js';
import type { DeviceRow } from '../database/store-interface.js';

export interface PushPayload {
  familyId: string;
  cursor: number;
  /** Envelope JSON, inlined only when small enough. */
  env?: string;
}

export interface PushSender {
  send(device: DeviceRow, payload: PushPayload): Promise<'sent' | 'skipped' | 'invalid_token' | 'failed'>;
  close(): void;
}

export const INLINE_LIMIT = 3 * 1024;

export function pushPayloadFor(familyId: string, cursor: number, envelopeJson: string): PushPayload {
  return envelopeJson.length <= INLINE_LIMIT ? { familyId, cursor, env: envelopeJson } : { familyId, cursor };
}

const b64u = (b: Buffer | string) => Buffer.from(b).toString('base64url');

const PUSH_TIMEOUT_MS = 10_000;

export class Apns {
  private session: ClientHttp2Session | null = null;
  private jwt = { token: '', issuedAt: 0 };

  constructor(
    private readonly cfg: NonNullable<Config['apns']>,
    private readonly connectFn: typeof connect = connect,
    private readonly timeoutMs = PUSH_TIMEOUT_MS,
  ) {}

  private token(): string {
    const now = Math.floor(Date.now() / 1000);
    // APNs accepts a provider token for up to 60 min; refresh every 50.
    if (now - this.jwt.issuedAt < 50 * 60) return this.jwt.token;
    const header = b64u(JSON.stringify({ alg: 'ES256', kid: this.cfg.keyId }));
    const claims = b64u(JSON.stringify({ iss: this.cfg.teamId, iat: now }));
    const sig = nodeSign('sha256', Buffer.from(`${header}.${claims}`), {
      key: createPrivateKey(this.cfg.privateKeyP8),
      dsaEncoding: 'ieee-p1363',
    });
    this.jwt = { token: `${header}.${claims}.${b64u(sig)}`, issuedAt: now };
    return this.jwt.token;
  }

  private client(): ClientHttp2Session {
    if (!this.session || this.session.closed || this.session.destroyed) {
      const session = this.connectFn(this.cfg.production ? 'https://api.push.apple.com' : 'https://api.sandbox.push.apple.com');
      const clear = () => {
        if (this.session === session) this.session = null;
      };
      session.on('error', clear);
      session.on('goaway', clear);
      session.on('close', clear);
      this.session = session;
    }
    return this.session;
  }

  send(token: string, payload: PushPayload): Promise<number> {
    const body = JSON.stringify({
      // Generic text; the Notification Service Extension rewrites it after decryption.
      aps: { alert: { title: 'SafeFrame', body: 'Új értesítés' }, 'mutable-content': 1, sound: 'default' },
      sf: payload,
    });
    return new Promise((resolve, reject) => {
      let settled = false;
      const ok = (status: number) => {
        if (settled) return;
        settled = true;
        resolve(status);
      };
      const fail = (err: Error) => {
        if (settled) return;
        settled = true;
        reject(err);
      };
      const req = this.client().request({
        ':method': 'POST',
        ':path': `/3/device/${token}`,
        authorization: `bearer ${this.token()}`,
        'apns-topic': this.cfg.topic,
        'apns-push-type': 'alert',
        'apns-priority': '10',
        'content-type': 'application/json',
      });
      req.setTimeout(this.timeoutMs, () => {
        fail(new Error('apns timeout'));
        req.close();
      });
      req.on('response', (h) => {
        req.resume();
        ok(Number(h[':status']));
      });
      req.on('error', fail);
      req.on('close', () => fail(new Error('apns stream closed')));
      req.end(body);
    });
  }

  close() {
    this.session?.close();
    this.session = null;
  }
}

export class Fcm {
  private readonly account: { project_id: string; client_email: string; private_key: string };
  private access = { token: '', expiresAt: 0 };

  constructor(
    cfg: NonNullable<Config['fcm']>,
    private readonly fetchFn: typeof fetch = fetch,
    private readonly timeoutMs = PUSH_TIMEOUT_MS,
  ) {
    this.account = JSON.parse(cfg.serviceAccountJson);
  }

  private async accessToken(): Promise<string> {
    if (Date.now() < this.access.expiresAt - 60_000) return this.access.token;
    const now = Math.floor(Date.now() / 1000);
    const header = b64u(JSON.stringify({ alg: 'RS256', typ: 'JWT' }));
    const claims = b64u(
      JSON.stringify({
        iss: this.account.client_email,
        scope: 'https://www.googleapis.com/auth/firebase.messaging',
        aud: 'https://oauth2.googleapis.com/token',
        iat: now,
        exp: now + 3600,
      }),
    );
    const signer = createSign('RSA-SHA256');
    signer.update(`${header}.${claims}`);
    const assertion = `${header}.${claims}.${b64u(signer.sign(this.account.private_key))}`;
    const res = await this.fetchFn('https://oauth2.googleapis.com/token', {
      method: 'POST',
      headers: { 'content-type': 'application/x-www-form-urlencoded' },
      body: new URLSearchParams({ grant_type: 'urn:ietf:params:oauth:grant-type:jwt-bearer', assertion }),
      signal: AbortSignal.timeout(this.timeoutMs),
    });
    if (!res.ok) {
      await res.body?.cancel().catch(() => undefined);
      throw new Error(`fcm oauth ${res.status}`);
    }
    const json = (await res.json()) as { access_token: string; expires_in: number };
    this.access = { token: json.access_token, expiresAt: Date.now() + json.expires_in * 1000 };
    return this.access.token;
  }

  async send(token: string, payload: PushPayload): Promise<number> {
    const data: Record<string, string> = { familyId: payload.familyId, cursor: String(payload.cursor) };
    if (payload.env) data.env = payload.env;
    const res = await this.fetchFn(`https://fcm.googleapis.com/v1/projects/${this.account.project_id}/messages:send`, {
      method: 'POST',
      headers: { authorization: `Bearer ${await this.accessToken()}`, 'content-type': 'application/json' },
      // Data-only, high priority: the app decrypts and posts the notification itself.
      body: JSON.stringify({ message: { token, data, android: { priority: 'HIGH' } } }),
      signal: AbortSignal.timeout(this.timeoutMs),
    });
    await res.body?.cancel().catch(() => undefined);
    return res.status;
  }
}

export function createPushSender(cfg: Config): PushSender {
  const apns = cfg.apns ? new Apns(cfg.apns) : null;
  const fcm = cfg.fcm ? new Fcm(cfg.fcm) : null;
  return {
    async send(device, payload) {
      if (!device.pushToken) return 'skipped';
      try {
        const status =
          device.platform === 'ios'
            ? apns && (await apns.send(device.pushToken, payload))
            : fcm && (await fcm.send(device.pushToken, payload));
        if (status == null) return 'skipped';
        if (status === 200) return 'sent';
        // 1.19.2: only 404/410 mean the token itself is dead. FCM v1 answers 400 (INVALID_ARGUMENT)
        // for a malformed request too, not just a bad token, so a 400 used to erase perfectly
        // good tokens. A 400 is now a plain failure: the token stays, the send is retried next time.
        if (status === 404 || status === 410) return 'invalid_token';
        return 'failed';
      } catch {
        return 'failed';
      }
    },
    close: () => apns?.close(),
  };
}

/** Records pushes instead of sending them; used in tests. */
export class RecordingPushSender implements PushSender {
  readonly sent: { deviceId: string; payload: PushPayload }[] = [];
  async send(device: DeviceRow, payload: PushPayload) {
    if (!device.pushToken) return 'skipped' as const;
    this.sent.push({ deviceId: device.id, payload });
    return 'sent' as const;
  }
  close() {}
}

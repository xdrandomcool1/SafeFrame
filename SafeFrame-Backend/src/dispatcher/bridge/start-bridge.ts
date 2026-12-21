/**
 * Wiring for the dispatcher bridge (docs/DISPATCHER_BRIDGE.md). DEMO ONLY.
 *
 * Environment (read here, not in server-config.ts, so the bridge stays a separate block):
 * - `SF_DISPATCHER_DEMO` = `true`/`1`: the bridge runs only then.
 * - `SF_DISPATCHER_BRIDGE_SECRET` (or `_FILE`): ≥ 32 characters; seals the bridge identity and
 *   family keys at rest. With the demo on and no valid secret the server refuses to start.
 * - `SF_DISPATCHER_RELAY_URL`: where the bridge talks to the relay (default
 *   `SAFEFRAME_API_BASE_URL`; `http://127.0.0.1:<PORT>` avoids the round trip through the tunnel).
 * - `SAFEFRAME_API_BASE_URL`: the public URL written into invite links (`u`).
 * - `SF_DISPATCHER_BRIDGE_POLL_MS`: poll interval (default 3000, min 500).
 */
import { readFileSync } from 'node:fs';
import type { Store } from '../../database/store-interface.js';
import type { DispatcherSimulationPort } from '../dispatcher-port.js';
import { DispatcherBridge, type BridgeLogger } from './bridge.js';
import { AtRestSealer, assertBridgeSecret, loadOrCreateIdentity } from './identity.js';
import { RelayClient, type RelayTransport } from './relay-client.js';

export interface BridgeEnvConfig {
  enabled: boolean;
  secret?: string;
  relayUrl?: string;
  publicBaseUrl?: string;
  pollIntervalMs?: number;
}

function envSecret(env: NodeJS.ProcessEnv, name: string): string | undefined {
  const file = env[`${name}_FILE`];
  if (file) return readFileSync(file, 'utf8').trim();
  return env[name] || undefined;
}

export function bridgeConfigFromEnv(env: NodeJS.ProcessEnv = process.env): BridgeEnvConfig {
  const on = (env.SF_DISPATCHER_DEMO ?? '').toLowerCase();
  const poll = Number(env.SF_DISPATCHER_BRIDGE_POLL_MS);
  return {
    enabled: on === 'true' || on === '1',
    secret: envSecret(env, 'SF_DISPATCHER_BRIDGE_SECRET'),
    relayUrl: env.SF_DISPATCHER_RELAY_URL || env.SAFEFRAME_API_BASE_URL || undefined,
    publicBaseUrl: env.SAFEFRAME_API_BASE_URL || undefined,
    pollIntervalMs: Number.isFinite(poll) && poll >= 500 ? poll : undefined,
  };
}

export interface CreateBridgeDeps {
  store: Store;
  port: DispatcherSimulationPort;
  config?: BridgeEnvConfig;
  transport?: RelayTransport;
  now?: () => number;
  log?: BridgeLogger;
  legacyHoldMs?: number;
}

/**
 * Builds the bridge (identity loaded or created) without starting it; null when the demo is off.
 * Throws when the demo is on but the secret is missing/short or no relay URL is known.
 */
export async function createDispatcherBridge(deps: CreateBridgeDeps): Promise<DispatcherBridge | null> {
  const cfg = deps.config ?? bridgeConfigFromEnv();
  if (!cfg.enabled) return null;
  assertBridgeSecret(cfg.secret);
  if (!cfg.relayUrl) throw new Error('SF_DISPATCHER_RELAY_URL or SAFEFRAME_API_BASE_URL is required for the dispatcher bridge');
  const now = deps.now ?? Date.now;
  const sealer = new AtRestSealer(cfg.secret);
  const identity = await loadOrCreateIdentity(deps.store, sealer, now());
  const relay = new RelayClient({ baseUrl: cfg.relayUrl, identity, transport: deps.transport, now });
  return new DispatcherBridge({
    store: deps.store,
    port: deps.port,
    relay,
    identity,
    sealer,
    publicBaseUrl: cfg.publicBaseUrl,
    pollIntervalMs: cfg.pollIntervalMs,
    legacyHoldMs: deps.legacyHoldMs,
    now,
    log: deps.log,
  });
}

/** createDispatcherBridge + start(). Call after the relay listens (registration retries anyway). */
export async function startDispatcherBridge(deps: CreateBridgeDeps): Promise<DispatcherBridge | null> {
  const bridge = await createDispatcherBridge(deps);
  bridge?.start();
  return bridge;
}

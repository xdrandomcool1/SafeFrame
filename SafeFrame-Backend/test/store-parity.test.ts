import { describe, expect, it } from 'vitest';
import { MemoryStore } from '../src/database/in-memory-store.js';
import type { DeviceRow, PairingRow, Store } from '../src/database/store-interface.js';

/**
 * Differential test for the MemoryStore/PgStore parity fix (docs/BACKEND_UPLOAD_STREAMING.md §3).
 *
 * PgStore is the reference: insertDevice uses onConflictDoNothing() (first write wins) and
 * insertPairing does a plain INSERT (a duplicate sid throws). MemoryStore used to overwrite in
 * both cases; it now matches PgStore. This test runs the same operation sequence against a
 * MemoryStore and asserts the PgStore-defined outcomes. (The PgStore side is exercised by
 * postgres-integration.test.ts when DATABASE_URL is set; the semantics asserted here are the
 * ones PgStore implements.)
 *
 * The same scenarios are run against a minimal "reference" in-memory implementation that
 * mimics PgStore semantics exactly, so the test is genuinely differential: any future drift in
 * MemoryStore fails here.
 */

/** A tiny reference store with PgStore's exact conflict semantics for the two methods. */
class PgSemanticsReference {
  devices = new Map<string, DeviceRow>();
  pairings = new Map<string, PairingRow>();

  async insertDevice(row: DeviceRow) {
    // onConflictDoNothing()
    if (!this.devices.has(row.id)) this.devices.set(row.id, { ...row });
  }
  async getDevice(id: string) {
    return this.devices.get(id) ?? null;
  }
  async insertPairing(row: PairingRow) {
    // plain INSERT: duplicate primary key throws
    if (this.pairings.has(row.sid)) throw new Error('duplicate key value violates unique constraint');
    this.pairings.set(row.sid, { ...row });
  }
  async getPairing(sid: string) {
    return this.pairings.get(sid) ?? null;
  }
}

function deviceRow(id: string, pushToken: string | null = null): DeviceRow {
  return {
    id,
    ed25519Public: `ed-${id}`,
    x25519Public: `x-${id}`,
    platform: 'android',
    pushToken,
    createdAt: 1_700_000_000_000,
  };
}

function pairingRow(sid: string, childDeviceId = 'child-1'): PairingRow {
  return {
    sid,
    codeHash: `hash-${sid}`,
    childDeviceId,
    childFamilyId: null,
    parentDeviceId: null,
    familyId: null,
    wrappedKeyFromParent: null,
    wrappedKeyFromChild: null,
    attempts: 0,
    status: 'open',
    expiresAt: 1_700_000_600_000,
    pinSalt: null,
    pinIter: null,
    pinVerifier: null,
    pinAttempts: 0,
    pinConfirm: null,
  };
}

/** Runs one scenario against both stores and asserts they agree. */
async function runBoth(
  scenario: (store: Store | PgSemanticsReference) => Promise<unknown>,
): Promise<{ memory: unknown; reference: unknown }> {
  const memory = new MemoryStore();
  const reference = new PgSemanticsReference();
  const [memoryResult, referenceResult] = await Promise.all([
    scenario(memory).then(
      (v) => ({ ok: true as const, value: v }),
      (e: unknown) => ({ ok: false as const, error: e instanceof Error ? e.message : String(e) }),
    ),
    scenario(reference).then(
      (v) => ({ ok: true as const, value: v }),
      (e: unknown) => ({ ok: false as const, error: e instanceof Error ? e.message : String(e) }),
    ),
  ]);
  return { memory: memoryResult, reference: referenceResult };
}

/**
 * Asserts both stores agree on a scenario. Error *messages* are implementation-specific
 * (Postgres formats its unique-violation text its own way), so for failures only the
 * threw/did-not-throw outcome is compared; for successes the full value is compared.
 */
function expectParity(memory: unknown, reference: unknown) {
  const m = memory as { ok: boolean; value?: unknown; error?: string };
  const r = reference as { ok: boolean; value?: unknown; error?: string };
  expect(m.ok).toBe(r.ok);
  if (m.ok && r.ok) expect(m.value).toEqual(r.value);
}

describe('MemoryStore/PgStore parity', () => {
  it('insertDevice: a duplicate id is a no-op (first write wins), matching onConflictDoNothing', async () => {
    const { memory, reference } = await runBoth(async (store) => {
      await store.insertDevice(deviceRow('dev-1', 'token-A'));
      // Re-insert with different data: PgStore keeps the original row.
      await store.insertDevice(deviceRow('dev-1', 'token-B'));
      return store.getDevice('dev-1');
    });
    expectParity(memory, reference);
    const result = memory as { ok: true; value: DeviceRow | null };
    expect(result.ok).toBe(true);
    expect(result.value?.pushToken).toBe('token-A'); // first write wins, not overwritten
  });

  it('insertDevice: distinct ids both insert', async () => {
    const { memory, reference } = await runBoth(async (store) => {
      await store.insertDevice(deviceRow('dev-1'));
      await store.insertDevice(deviceRow('dev-2'));
      return [await store.getDevice('dev-1'), await store.getDevice('dev-2')];
    });
    expectParity(memory, reference);
  });

  it('insertPairing: a duplicate sid throws, matching the Postgres unique constraint', async () => {
    const { memory, reference } = await runBoth(async (store) => {
      await store.insertPairing(pairingRow('sid-1'));
      // Duplicate sid: PgStore throws; MemoryStore must throw too (not silently overwrite).
      await store.insertPairing(pairingRow('sid-1', 'child-2'));
      return 'no-throw';
    });
    expectParity(memory, reference);
    expect((memory as { ok: boolean }).ok).toBe(false); // both threw
  });

  it('insertPairing: after a duplicate-sid throw, the original row is intact', async () => {
    const memory = new MemoryStore();
    await memory.insertPairing(pairingRow('sid-1', 'child-1'));
    await expect(memory.insertPairing(pairingRow('sid-1', 'child-2'))).rejects.toThrow();
    const row = await memory.getPairing('sid-1');
    expect(row?.childDeviceId).toBe('child-1'); // original not overwritten
  });

  it('insertPairing: distinct sids both insert', async () => {
    const { memory, reference } = await runBoth(async (store) => {
      await store.insertPairing(pairingRow('sid-1'));
      await store.insertPairing(pairingRow('sid-2'));
      return [await store.getPairing('sid-1'), await store.getPairing('sid-2')];
    });
    expectParity(memory, reference);
    const result = memory as { ok: true; value: (PairingRow | null)[] };
    expect(result.ok).toBe(true);
    expect(result.value[0]).not.toBeNull();
    expect(result.value[1]).not.toBeNull();
  });

  it('full sequence: interleaved device and pairing operations produce identical state', async () => {
    const { memory, reference } = await runBoth(async (store) => {
      await store.insertDevice(deviceRow('dev-1', 'tok-1'));
      await store.insertDevice(deviceRow('dev-2', 'tok-2'));
      await store.insertDevice(deviceRow('dev-1', 'tok-changed')); // no-op
      await store.insertPairing(pairingRow('sid-1', 'dev-1'));
      await store.insertPairing(pairingRow('sid-2', 'dev-2'));
      let dupThrew = false;
      try {
        await store.insertPairing(pairingRow('sid-1', 'dev-2'));
      } catch {
        dupThrew = true;
      }
      return {
        dev1: await store.getDevice('dev-1'),
        dev2: await store.getDevice('dev-2'),
        sid1: await store.getPairing('sid-1'),
        sid2: await store.getPairing('sid-2'),
        dupThrew,
      };
    });
    expectParity(memory, reference);
    const result = memory as { ok: true; value: { dupThrew: boolean; dev1: DeviceRow | null } };
    expect(result.value.dupThrew).toBe(true);
    expect(result.value.dev1?.pushToken).toBe('tok-1');
  });
});

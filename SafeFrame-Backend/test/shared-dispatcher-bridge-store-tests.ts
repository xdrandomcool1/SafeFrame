import { describe, expect, it } from 'vitest';
import type { Store } from '../src/database/store-interface.js';

/** Dispatcher bridge store methods (demo, migration 0005); run against MemoryStore and PgStore. */
export function dispatcherBridgeStoreSuite(name: string, fresh: () => Promise<Store>) {
  describe(name, () => {
    it('identity: first write wins', async () => {
      const s = await fresh();
      expect(await s.getDispatcherBridgeIdentity('default')).toBeNull();
      const a = await s.initDispatcherBridgeIdentity({ id: 'default', sealed: 'v1.a.b', createdAt: 1 });
      const b = await s.initDispatcherBridgeIdentity({ id: 'default', sealed: 'v1.c.d', createdAt: 2 });
      expect(a.sealed).toBe('v1.a.b');
      expect(b.sealed).toBe('v1.a.b');
      await s.close();
    });

    it('invites are single-use and expire', async () => {
      const s = await fresh();
      await s.insertDispatcherBridgeInvite({ id: 'i1', secretHash: 'h', expiresAt: 1000, usedAt: null, createdAt: 0 });
      await s.insertDispatcherBridgeInvite({ id: 'i2', secretHash: 'h', expiresAt: 1000, usedAt: null, createdAt: 0 });
      expect(await s.useDispatcherBridgeInvite('i1', 500)).toBe(true);
      expect(await s.useDispatcherBridgeInvite('i1', 501)).toBe(false);
      expect(await s.useDispatcherBridgeInvite('i2', 1000)).toBe(false);
      expect(await s.useDispatcherBridgeInvite('nope', 1)).toBe(false);
      expect((await s.getDispatcherBridgeInvite('i1'))!.usedAt).toBe(500);
      expect(await s.deleteExpiredDispatcherBridgeInvites(1001)).toBe(2);
      expect(await s.getDispatcherBridgeInvite('i2')).toBeNull();
      await s.close();
    });

    it('families upsert, update and list in join order', async () => {
      const s = await fresh();
      const row = { familyId: 'f_b', childName: 'B', parentDeviceId: 'p', sealedFamilyKey: 'v1.x.y', cursor: 0, joinedAt: 20, lastSeenAt: null, state: 'active' as const };
      await s.upsertDispatcherBridgeFamily(row);
      await s.upsertDispatcherBridgeFamily({ ...row, familyId: 'f_a', joinedAt: 10 });
      await s.updateDispatcherBridgeFamily('f_b', { cursor: 7, lastSeenAt: 30 });
      expect((await s.listDispatcherBridgeFamilies()).map((r) => r.familyId)).toEqual(['f_a', 'f_b']);
      expect(await s.getDispatcherBridgeFamily('f_b')).toEqual({ ...row, cursor: 7, lastSeenAt: 30 });
      await s.updateDispatcherBridgeFamily('f_b', { state: 'removed', sealedFamilyKey: null });
      await s.upsertDispatcherBridgeFamily({ ...row, childName: 'B2' });
      expect(await s.getDispatcherBridgeFamily('f_b')).toEqual({ ...row, childName: 'B2' });
      await s.close();
    });
  });
}

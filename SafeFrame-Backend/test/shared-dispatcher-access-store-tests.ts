import { describe, expect, it } from 'vitest';
import type { DispatcherAccountRow, Store } from '../src/database/store-interface.js';

/** Dispatcher access store methods (relay 1.22.0, migration 0006); run against MemoryStore and PgStore. */
export function dispatcherAccessStoreSuite(name: string, fresh: () => Promise<Store>) {
  const account = (id: string, email: string, createdAt = 1): DispatcherAccountRow => ({
    id, email, organization: 'Szerv', name: 'Teszt Elek', passwordHash: null, sealedTotpSecret: 'v1.a.b', totpLastStep: 0,
    setupHash: `h-${id}`, setupExpiresAt: 1000, createdAt, lastLoginAt: null,
  });

  describe(name, () => {
    it('accounts: one per e-mail address, found by id, address and setup hash', async () => {
      const s = await fresh();
      expect(await s.insertDispatcherAccount(account('b', 'b@x.hu', 2))).toBe(true);
      expect(await s.insertDispatcherAccount(account('a', 'a@x.hu', 1))).toBe(true);
      expect(await s.insertDispatcherAccount(account('c', 'a@x.hu', 3))).toBe(false);
      expect((await s.listDispatcherAccounts()).map((r) => r.id)).toEqual(['a', 'b']);
      expect(await s.getDispatcherAccount('a')).toEqual(account('a', 'a@x.hu', 1));
      expect((await s.getDispatcherAccountByEmail('b@x.hu'))!.id).toBe('b');
      expect((await s.getDispatcherAccountBySetupHash('h-b'))!.id).toBe('b');
      await s.updateDispatcherAccount('b', { passwordHash: 'p', setupHash: null, setupExpiresAt: null });
      await s.updateDispatcherAccount('a', { setupHash: null });
      expect(await s.getDispatcherAccountBySetupHash('h-b')).toBeNull();
      expect((await s.getDispatcherAccount('b'))!.passwordHash).toBe('p');
      await s.close();
    });

    it('a TOTP step only moves forward', async () => {
      const s = await fresh();
      await s.insertDispatcherAccount(account('a', 'a@x.hu'));
      expect(await s.useDispatcherTotpStep('a', 10)).toBe(true);
      expect(await s.useDispatcherTotpStep('a', 10)).toBe(false);
      expect(await s.useDispatcherTotpStep('a', 9)).toBe(false);
      expect(await s.useDispatcherTotpStep('a', 11)).toBe(true);
      expect(await s.useDispatcherTotpStep('nobody', 99)).toBe(false);
      await s.close();
    });

    it('sessions go with the account, the audit log stays and pages newest first', async () => {
      const s = await fresh();
      await s.insertDispatcherAccount(account('a', 'a@x.hu'));
      await s.insertDispatcherAccount(account('b', 'b@x.hu'));
      await s.insertDispatcherSession({ tokenHash: 't1', accountId: 'a', createdAt: 1, expiresAt: 100 });
      await s.insertDispatcherSession({ tokenHash: 't2', accountId: 'b', createdAt: 1, expiresAt: 100 });
      await s.insertDispatcherSession({ tokenHash: 't3', accountId: 'b', createdAt: 1, expiresAt: 300 });
      const entry = { accountId: 'a', actor: 'Teszt Elek', organization: 'Szerv', action: 'login', target: null };
      for (const at of [10, 20, 30]) await s.insertDispatcherAudit({ ...entry, at });
      await s.deleteDispatcherAccount('a');
      expect(await s.getDispatcherSession('t1')).toBeNull();
      expect((await s.getDispatcherSession('t2'))!.accountId).toBe('b');
      const page = await s.listDispatcherAudit(2);
      expect(page.map((r) => r.at)).toEqual([30, 20]);
      expect((await s.listDispatcherAudit(2, page[1]!.seq)).map((r) => r.at)).toEqual([10]);
      expect(await s.purgeDispatcherAccess(100, 20)).toEqual({ sessions: 1, audit: 1 });
      expect(await s.getDispatcherSession('t3')).not.toBeNull();
      await s.deleteDispatcherSession('t3');
      expect(await s.getDispatcherSession('t3')).toBeNull();
      await s.close();
    });
  });
}

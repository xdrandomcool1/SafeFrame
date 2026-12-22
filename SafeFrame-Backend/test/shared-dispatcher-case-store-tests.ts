import { describe, expect, it } from 'vitest';
import type { Store } from '../src/database/store-interface.js';

/** Dispatcher case store methods (relay 1.23.0, migration 0007); run against MemoryStore and PgStore. */
export function dispatcherCaseStoreSuite(name: string, fresh: () => Promise<Store>) {
  const incident = (id: string, updatedAt = 10) => ({
    id, familyId: 'f_1', childName: 'Anna', lat: null, lon: null, accuracy: null, severity: 'HIGH', status: 'active' as const, createdAt: 1, updatedAt,
  });

  describe(name, () => {
    it('a case without a position is stored, its new fields start empty', async () => {
      const s = await fresh();
      await s.insertDispatcherIncident(incident('a'));
      expect(await s.getDispatcherIncident('a')).toEqual({
        ...incident('a'), locatedAt: null, organization: null, takenAt: null, closeReason: null, closeNote: null, familyEndedAt: null, createdBy: null, sealedCaseKey: null,
      });
      await s.insertDispatcherIncident({ ...incident('a'), childName: 'Más' });
      expect((await s.getDispatcherIncident('a'))!.childName).toBe('Anna');
      await s.close();
    });

    it('only one organization gets a case, and never a closed one', async () => {
      const s = await fresh();
      await s.insertDispatcherIncident(incident('a'));
      await s.insertDispatcherIncident({ ...incident('b'), status: 'resolved' });
      const won = await Promise.all([s.takeDispatcherIncident('a', 'Egyik', 20), s.takeDispatcherIncident('a', 'Másik', 20)]);
      expect(won.filter(Boolean)).toHaveLength(1);
      expect(await s.getDispatcherIncident('a')).toMatchObject({ organization: won[0] ? 'Egyik' : 'Másik', takenAt: 20 });
      expect(await s.takeDispatcherIncident('b', 'Egyik', 20)).toBe(false);
      expect(await s.takeDispatcherIncident('nincs', 'Egyik', 20)).toBe(false);
      await s.close();
    });

    it('old cases go with their chat; witness reports only lose the link', async () => {
      const s = await fresh();
      await s.insertDispatcherIncident(incident('old', 10));
      await s.insertDispatcherIncident(incident('new', 30));
      const chat = { incidentId: 'old', reportId: null, senderType: 'family' as const, senderName: 'Szülő', message: 'x', createdAt: 1 };
      await s.insertDispatcherChat({ ...chat, id: 'c1' });
      await s.insertDispatcherChat({ ...chat, id: 'c1', message: 'ismétlés' });
      expect(await s.listDispatcherChat('old')).toHaveLength(1);
      await s.insertWitnessReport({ id: 'w', incidentId: 'old', lat: 1, lon: 1, description: null, photoPath: '', photoMime: 'image/jpeg', createdAt: 1 });
      expect(await s.purgeDispatcherIncidents(30)).toBe(1);
      expect(await s.getDispatcherIncident('old')).toBeNull();
      expect(await s.listDispatcherChat('old')).toEqual([]);
      expect((await s.getWitnessReport('w'))!.incidentId).toBeNull();
      expect(await s.getDispatcherIncident('new')).not.toBeNull();
      await s.close();
    });

    it('the switch is per family, off by default, and goes with the family', async () => {
      const s = await fresh();
      await s.createFamily('f_1', 1);
      expect(await s.dispatcherSharing('f_1')).toBe(false);
      await s.setDispatcherSharing('f_1', true);
      expect(await s.dispatcherSharing('f_1')).toBe(true);
      expect(await s.dispatcherSharing('f_2')).toBe(false);
      await s.setDispatcherSharing('f_2', true); // no such family: nothing to switch
      expect(await s.dispatcherSharing('f_2')).toBe(false);
      expect((await s.exportFamilyData('f_1'))!.family).toEqual({ id: 'f_1', createdAt: 1 });
      await s.setDispatcherSharing('f_1', false);
      expect(await s.dispatcherSharing('f_1')).toBe(false);
      await s.close();
    });
  });
}

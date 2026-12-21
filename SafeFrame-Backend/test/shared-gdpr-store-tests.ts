// Store-level suite for the GDPR erasure/export methods and the familyId format validation.
// Shared by the unit run (MemoryStore) and the integration run (PgStore), like shared-api-tests.ts.
import { describe, expect, it } from 'vitest';
import type { Store } from '../src/database/store-interface.js';
import { anonymizedSenderFor, isValidFamilyId } from '../src/database/store-interface.js';

const FAMILY = 'f_aaaabbbbccccdddd';
const FAMILY_2 = 'f_eeeeffff00001111';

function device(id: string) {
  return {
    id,
    ed25519Public: 'e'.repeat(43),
    x25519Public: 'x'.repeat(43),
    platform: 'android' as const,
    pushToken: null,
    createdAt: 1,
  };
}

async function seededFamily(store: Store, familyId = FAMILY) {
  await store.createFamily(familyId, 100);
  await store.insertDevice(device('devA'));
  await store.insertDevice(device('devB'));
  await store.addMember({ familyId, deviceId: 'devA', role: 'CHILD', ackCursor: 0, joinedAt: 1 });
  await store.addMember({ familyId, deviceId: 'devB', role: 'PARENT', ackCursor: 0, joinedAt: 2 });
  await store.insertMessage({ id: `${familyId}-m1`, familyId, sender: 'devA', envelope: '{"ct":"secretA1"}', expiresAt: 9_999_999_999_999 });
  await store.insertMessage({ id: `${familyId}-m2`, familyId, sender: 'devA', envelope: '{"ct":"secretA2"}', expiresAt: 9_999_999_999_999 });
  await store.insertMessage({ id: `${familyId}-m3`, familyId, sender: 'devB', envelope: '{"ct":"secretB"}', expiresAt: 9_999_999_999_999 });
}

export function gdprStoreSuite(name: string, makeStore: () => Promise<Store>) {
  describe(name, () => {
    it('anonymizes only the deleted device’s messages and wipes their payloads', async () => {
      const store = await makeStore();
      await seededFamily(store);
      const count = await store.anonymizeDeviceMessages('devA');
      expect(count).toBe(2);

      const export_ = await store.exportFamilyData(FAMILY);
      const byId = new Map(export_!.messages.map((m) => [m.id, m]));
      const anon = anonymizedSenderFor('devA');
      expect(anon.startsWith('deleted_')).toBe(true);
      expect(anon).not.toContain('devA');
      expect(byId.get(`${FAMILY}-m1`)).toMatchObject({ sender: anon, envelope: '' });
      expect(byId.get(`${FAMILY}-m2`)).toMatchObject({ sender: anon, envelope: '' });
      // The other member's messages are untouched.
      expect(byId.get(`${FAMILY}-m3`)).toMatchObject({ sender: 'devB', envelope: '{"ct":"secretB"}' });
      await store.close();
    });

    it('is idempotent and reaches every family the device sent into', async () => {
      const store = await makeStore();
      await seededFamily(store, FAMILY);
      await seededFamily(store, FAMILY_2);
      expect(await store.anonymizeDeviceMessages('devA')).toBe(4);
      // A second pass (a retried deletion) anonymizes nothing and changes nothing.
      expect(await store.anonymizeDeviceMessages('devA')).toBe(0);
      for (const f of [FAMILY, FAMILY_2]) {
        const messages = (await store.exportFamilyData(f))!.messages;
        expect(messages.filter((m) => m.sender === 'devA')).toHaveLength(0);
        expect(messages.filter((m) => m.sender === anonymizedSenderFor('devA'))).toHaveLength(2);
      }
      // Unknown device: nothing to anonymize, not an error.
      expect(await store.anonymizeDeviceMessages('nobody')).toBe(0);
      await store.close();
    });

    it('keeps anonymized messages deliverable to the remaining members', async () => {
      const store = await makeStore();
      await seededFamily(store);
      await store.anonymizeDeviceMessages('devA');
      // devB never sent m1/m2, so they are still in devB's mailbox.
      const inbox = await store.messagesSince(FAMILY, 'devB', 0, 10);
      expect(inbox.map((m) => m.id).sort()).toEqual([`${FAMILY}-m1`, `${FAMILY}-m2`]);
      expect(inbox.every((m) => m.sender === anonymizedSenderFor('devA') && m.envelope === '')).toBe(true);
      await store.close();
    });

    it('exports every row the relay holds for a family, and null for an unknown one', async () => {
      const store = await makeStore();
      await seededFamily(store);
      await store.linkAccount('a_account1', 'devB', 5);
      await store.putBackup({ accountId: 'a_account1', familyId: FAMILY, blob: 'Ymxl', verifier: 'dg', updatedAt: 6 });

      const data = await store.exportFamilyData(FAMILY);
      expect(data).not.toBeNull();
      expect(data!.family).toMatchObject({ id: FAMILY });
      expect(typeof data!.family!.createdAt).toBe('number');
      expect(data!.members.map((m) => m.deviceId).sort()).toEqual(['devA', 'devB']);
      expect(data!.messages).toHaveLength(3);
      expect(data!.backups).toHaveLength(1);
      expect(data!.backups[0]).toMatchObject({ accountId: 'a_account1', familyId: FAMILY });
      // JSON-serializable end to end (the /accounts/export route hands this to the client).
      expect(JSON.parse(JSON.stringify(data))).toEqual(data);

      expect(await store.exportFamilyData('f_ffffffffffffffff')).toBeNull();
      await store.close();
    });

    it('validates the familyId format: reads see nothing, writes refuse, deletes no-op', async () => {
      const store = await makeStore();
      await seededFamily(store);
      const bad = 'bad id!../..';

      expect(isValidFamilyId(FAMILY)).toBe(true);
      expect(isValidFamilyId(bad)).toBe(false);
      expect(isValidFamilyId('')).toBe(false);
      expect(isValidFamilyId('x'.repeat(65))).toBe(false);
      expect(isValidFamilyId('f_' + 'A'.repeat(16))).toBe(true);

      // Reads treat a malformed id exactly like an unknown one.
      expect(await store.members(bad)).toEqual([]);
      expect(await store.messagesSince(bad, 'devB', 0, 10)).toEqual([]);
      expect(await store.exportFamilyData(bad)).toBeNull();

      // Writes that would persist a malformed id refuse it.
      await expect(store.createFamily(bad, 1)).rejects.toThrow('invalid familyId');
      await expect(
        store.addMember({ familyId: bad, deviceId: 'devA', role: 'CHILD', ackCursor: 0, joinedAt: 1 }),
      ).rejects.toThrow('invalid familyId');
      await expect(
        store.insertMessage({ id: 'bad-m', familyId: bad, sender: 'devA', envelope: 'e', expiresAt: 1 }),
      ).rejects.toThrow('invalid familyId');
      await expect(store.setAckCursor(bad, 'devA', 1)).rejects.toThrow('invalid familyId');
      await expect(
        store.putBackup({ accountId: 'a_account1', familyId: bad, blob: 'YQ', verifier: 'dg', updatedAt: 1 }),
      ).rejects.toThrow('invalid familyId');

      // Deletes are idempotent no-ops for an id that cannot exist (unguarded route input).
      await expect(store.removeMember(bad, 'devA')).resolves.toBeUndefined();
      await expect(store.deleteBackup('a_account1', bad)).resolves.toBeUndefined();

      // The real family is untouched by all of the above.
      expect(await store.members(FAMILY)).toHaveLength(2);
      expect(await store.messagesSince(FAMILY, 'devB', 0, 10)).toHaveLength(2);
      await store.close();
    });
  });
}

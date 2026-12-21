import { MemoryStore } from '../src/database/in-memory-store.js';
import { gdprStoreSuite } from './shared-gdpr-store-tests.js';

// PgStore runs the same suite in postgres-integration.test.ts (needs DATABASE_URL).
gdprStoreSuite('GDPR store methods (MemoryStore)', async () => new MemoryStore());

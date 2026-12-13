import { MemoryStore } from '../src/database/in-memory-store.js';
import { apiSuite } from './shared-api-tests.js';
import { pinSuite } from './shared-pin-tests.js';

apiSuite('relay API (MemoryStore)', async () => new MemoryStore());
pinSuite('family PIN at pairing (MemoryStore)', async () => new MemoryStore());

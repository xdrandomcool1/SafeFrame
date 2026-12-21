import { MemoryStore } from '../src/database/in-memory-store.js';
import { dispatcherBridgeStoreSuite } from './shared-dispatcher-bridge-store-tests.js';

dispatcherBridgeStoreSuite('dispatcher bridge store (MemoryStore)', async () => new MemoryStore());

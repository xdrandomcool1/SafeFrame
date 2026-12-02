import { MemoryStore } from '../src/store/memory.js';
import { apiSuite } from './api.suite.js';
import { pinSuite } from './pin.suite.js';

apiSuite('relay API (MemoryStore)', async () => new MemoryStore());
pinSuite('family PIN at pairing (MemoryStore)', async () => new MemoryStore());

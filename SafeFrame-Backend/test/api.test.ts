import { MemoryStore } from '../src/store/memory.js';
import { apiSuite } from './api.suite.js';

apiSuite('relay API (MemoryStore)', async () => new MemoryStore());

/**
 * Load test of a LOCAL relay with real signed requests and sealed envelopes (never the live one:
 * any host but localhost is refused).
 *
 *   createdb sfload
 *   npm run build && NODE_ENV=production PORT=18080 RATE_LIMIT_PER_MINUTE=10000 \
 *     DATABASE_URL=postgres://…/sfload node dist/start-server.js > /tmp/relay.log &
 *   npx tsx scripts/load-test.ts --families 300 --connections 64 --seconds 20
 *   npx tsx scripts/load-test.ts --mode poll --families 2000 --seconds 30
 *
 * --mode max  : every connection sends its next request as soon as the last one is answered: the
 *               child posts an envelope, the parent fetches it and acks it.
 * --mode poll : each family asks as the apps do (child every 15 s, parent every 5 s), spread evenly.
 *
 * RATE_LIMIT_PER_MINUTE is raised only because few test devices stand in for many phones. Each test
 * device sends its own cf-connecting-ip, as if it came through the tunnel from its own address.
 * Client and server share the machine, so the numbers are a lower bound for the server alone.
 */
import { fork } from 'node:child_process';
import { randomBytes, randomUUID } from 'node:crypto';
import { Agent, request } from 'node:http';
import { parseArgs } from 'node:util';
import { seal } from '../src/api/signature-crypto.js';
import { newDevice, signedHeaders, type TestDevice } from '../test/test-helpers.js';

const { values: a } = parseArgs({
  options: {
    url: { type: 'string', default: 'http://127.0.0.1:18080' },
    mode: { type: 'string', default: 'max' },
    families: { type: 'string', default: '300' },
    connections: { type: 'string', default: '64' },
    seconds: { type: 'string', default: '20' },
    procs: { type: 'string', default: '3' },
    child: { type: 'boolean', default: false },
  },
});
const base = new URL(a.url!);
if (!['127.0.0.1', 'localhost', '[::1]'].includes(base.hostname)) throw new Error('local relay only');

type Kind = 'post' | 'fetch' | 'ack';
interface Result { lat: Record<Kind, number[]>; errors: Record<string, number>; seconds: number }
interface Family { id: string; child: TestDevice; parent: TestDevice; cursor: number; key: Buffer }

/** The fields this script reads from the relay's answers. */
interface Answer { sid: string; code: string; childFamilyId?: string; childSuppliesKey?: boolean; familyId: string; next: number }

const agent = new Agent({ keepAlive: true, maxSockets: 256 });
const ipOf = new Map<string, string>();

function call(d: TestDevice, method: string, path: string, payload?: unknown): Promise<{ status: number; json: Answer }> {
  const body = payload === undefined ? '' : JSON.stringify(payload);
  const headers: Record<string, string> = { ...signedHeaders(d, method, path, body), 'cf-connecting-ip': ipOf.get(d.id)! };
  if (body) headers['content-length'] = String(Buffer.byteLength(body));
  else delete headers['content-type'];
  return new Promise((resolve, reject) => {
    const req = request({ host: base.hostname, port: base.port, method, path, headers, agent }, (res) => {
      const parts: Buffer[] = [];
      res.on('data', (c) => parts.push(c));
      res.on('end', () => {
        const text = Buffer.concat(parts).toString();
        resolve({ status: res.statusCode!, json: (text ? JSON.parse(text) : {}) as Answer });
      });
    });
    req.on('error', reject);
    req.end(body || undefined);
  });
}

async function must(d: TestDevice, method: string, path: string, payload?: unknown) {
  const r = await call(d, method, path, payload);
  if (r.status >= 300) throw new Error(`${method} ${path}: ${r.status} ${JSON.stringify(r.json)}`);
  return r.json;
}

async function makeFamily(): Promise<Family> {
  const [child, parent] = [newDevice(), newDevice()];
  for (const d of [child, parent]) {
    ipOf.set(d.id, `10.${[...randomBytes(3)].join('.')}`);
    await must(d, 'POST', '/devices', { ed25519Public: d.edPublic, x25519Public: d.xPublic, platform: 'android', pushToken: `t-${d.id}` });
  }
  const s = await must(child, 'POST', '/pairing');
  const c = await must(parent, 'POST', `/pairing/${s.sid}/claim`, { code: s.code, ...(s.childFamilyId ? {} : { wrappedFamilyKey: 'd3JhcHBlZA' }) });
  const f = await must(child, 'POST', `/pairing/${s.sid}/confirm`, c.childSuppliesKey ? { wrappedFamilyKey: 'd3JhcHBlZA' } : {});
  return { id: f.familyId, child, parent, cursor: 0, key: randomBytes(32) };
}

/** About the size of a child's report: 1 KiB before sealing. */
const report = Buffer.from(JSON.stringify({ type: 'heartbeat', body: { pad: 'x'.repeat(960) }, sentAt: 0 }));

async function childMain() {
  const n = Number(a.families);
  const families: Family[] = [];
  await Promise.all(Array.from({ length: 16 }, async () => { while (families.length < n) families.push(await makeFamily()); }));
  const res: Result = { lat: { post: [], fetch: [], ack: [] }, errors: {}, seconds: 0 };
  let recording = false;
  const timed = async (kind: Kind, d: TestDevice, method: string, path: string, payload?: unknown) => {
    const t0 = performance.now();
    const r = await call(d, method, path, payload);
    if (recording) {
      res.lat[kind].push(performance.now() - t0);
      if (r.status >= 300) res.errors[`${kind} ${r.status}`] = (res.errors[`${kind} ${r.status}`] ?? 0) + 1;
    }
    return r;
  };
  process.send!('ready');
  await new Promise((r) => process.once('message', r));

  const warmup = 3000;
  const start = performance.now();
  const end = start + warmup + Number(a.seconds) * 1000;
  setTimeout(() => { recording = true; }, warmup);
  if (a.mode === 'poll') {
    const poll = async (f: Family, d: TestDevice, every: number) => {
      let at = start + Math.random() * every;
      while (at < end) {
        await new Promise((r) => setTimeout(r, Math.max(0, at - performance.now())));
        await timed('fetch', d, 'GET', `/families/${f.id}/messages?since=0`);
        at += every;
      }
    };
    await Promise.all(families.flatMap((f) => [poll(f, f.child, 15_000), poll(f, f.parent, 5_000)]));
  } else {
    let next = 0;
    await Promise.all(Array.from({ length: Number(a.connections) }, async () => {
      while (performance.now() < end) {
        const f = families[next++ % families.length]!;
        const env = seal(f.key, randomBytes(12), { familyId: f.id, sender: f.child.id, id: randomUUID(), ts: Date.now() }, report);
        await timed('post', f.child, 'POST', `/families/${f.id}/messages`, env);
        const got = await timed('fetch', f.parent, 'GET', `/families/${f.id}/messages?since=${f.cursor}`);
        f.cursor = Math.max(f.cursor, got.json.next ?? 0);
        await timed('ack', f.parent, 'POST', `/families/${f.id}/messages/ack`, { cursor: f.cursor });
      }
    }));
  }
  res.seconds = (performance.now() - start - warmup) / 1000;
  process.send!(res, () => process.exit(0));
}

async function main() {
  const procs = Number(a.procs);
  const share = (v: string) => String(Math.ceil(Number(v) / procs));
  const kids = Array.from({ length: procs }, () =>
    fork(process.argv[1]!, ['--child', '--url', a.url!, '--mode', a.mode!, '--seconds', a.seconds!, '--families', share(a.families!), '--connections', share(a.connections!)]));
  await Promise.all(kids.map((k) => new Promise((ok, bad) => { k.once('message', ok); k.once('exit', () => bad(new Error('client died'))); })));
  const results = Promise.all(kids.map((k) => new Promise<Result>((ok) => k.once('message', (m) => ok(m as Result)))));
  kids.forEach((k) => k.send('go'));
  const all = await results;
  const pct = (xs: number[], p: number) => +(xs[Math.min(xs.length - 1, Math.floor(xs.length * p))] ?? NaN).toFixed(2);
  const row = (xs: number[]) => { xs.sort((x, y) => x - y); return { n: xs.length, p50: pct(xs, 0.5), p95: pct(xs, 0.95), p99: pct(xs, 0.99) }; };
  const kinds: Kind[] = ['post', 'fetch', 'ack'];
  const by = Object.fromEntries(kinds.map((k) => [k, row(all.flatMap((r) => r.lat[k]))]));
  const total = row(all.flatMap((r) => kinds.flatMap((k) => r.lat[k])));
  const seconds = Math.max(...all.map((r) => r.seconds));
  const errors: Record<string, number> = {};
  for (const r of all) for (const [k, v] of Object.entries(r.errors)) errors[k] = (errors[k] ?? 0) + v;
  console.log(JSON.stringify({ mode: a.mode, families: Number(share(a.families!)) * procs, connections: a.mode === 'max' ? Number(share(a.connections!)) * procs : undefined, seconds: +seconds.toFixed(1), requestsPerSecond: Math.round(total.n / seconds), latencyMs: { total, ...by }, errors }));
}

await (a.child ? childMain() : main());

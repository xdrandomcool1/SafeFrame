import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { runInNewContext } from 'node:vm';
import type { FastifyInstance } from 'fastify';
import { afterAll, beforeAll, beforeEach, describe, expect, it } from 'vitest';
import { buildApp } from '../src/api/http-routes.js';
import { RecordingPushSender } from '../src/notifications/push-notifications.js';
import { MemoryStore } from '../src/database/in-memory-store.js';

/**
 * Relay 1.17.0: the /demo page. The route and its policy, the page's promises (no network, no
 * storage, nothing loops, no inline styles), and the simulated family of static/demo-model.js
 * run without a browser.
 */

const web = join(dirname(fileURLToPath(import.meta.url)), '..', 'web');
const read = (p: string) => readFileSync(join(web, p), 'utf8');

/* eslint-disable @typescript-eslint/no-explicit-any */
type Demo = any;
function loadModel(): { create: (o?: unknown) => Demo; classifyText: (t: string) => { category: string; severity: string } | null } {
  const sandbox: Record<string, unknown> = { TextEncoder };
  runInNewContext(read('static/demo-model.js'), sandbox);
  return sandbox.SafeFrameDemo as never;
}

describe('/demo route (relay 1.17.0)', () => {
  let app: FastifyInstance;
  beforeAll(async () => {
    app = await buildApp({ store: new MemoryStore(), push: new RecordingPushSender() });
  });
  afterAll(async () => {
    await app.close();
  });

  it('serves the page with a policy that allows no connection at all', async () => {
    const res = await app.inject({ method: 'GET', url: '/demo' });
    expect(res.statusCode).toBe(200);
    expect(res.headers['content-type']).toContain('text/html');
    const csp = String(res.headers['content-security-policy']);
    expect(csp).toContain("connect-src 'none'");
    expect(csp).toContain("script-src 'self'");
    expect(csp).toContain("style-src 'self'");
    expect(csp).toContain("frame-ancestors 'none'");
    expect(csp).not.toContain('unsafe');
    expect(res.body).toContain('/static/demo-model.js');
    expect(res.body).toContain('/static/demo.js');
  });

  it('answers HEAD with 200, which the landing page checks before it shows its button', async () => {
    const res = await app.inject({ method: 'HEAD', url: '/demo' });
    expect(res.statusCode).toBe(200);
  });

  it('has one address: the file itself is not served without the policy', async () => {
    expect((await app.inject({ method: 'GET', url: '/demo.html' })).statusCode).toBe(404);
  });

  it('serves its assets', async () => {
    for (const url of ['/static/demo.js', '/static/demo-model.js', '/static/demo.css']) {
      expect((await app.inject({ method: 'GET', url })).statusCode).toBe(200);
    }
  });
});

describe('/demo page promises', () => {
  const html = read('demo.html');
  const js = read('static/demo.js') + read('static/demo-model.js');
  // 1.22.1: the light behind the page draws frames, so only the promises about data cover it.
  const light = read('static/aura.js') + read('static/demo-aura.js');
  const css = read('static/demo.css');

  it('sends nothing and stores nothing', () => {
    for (const api of ['fetch(', 'XMLHttpRequest', 'WebSocket', 'sendBeacon', 'EventSource', 'localStorage', 'sessionStorage', 'indexedDB', 'document.cookie', 'import(']) {
      expect(js).not.toContain(api);
      expect(light).not.toContain(api);
    }
    // No third-party anything: every script and stylesheet is our own.
    expect(html).not.toMatch(/<script[^>]+src="https?:/);
    expect(html).not.toMatch(/<link[^>]+rel="stylesheet"[^>]+href="https?:/);
  });

  it('has no inline script or style, which the policy would block', () => {
    expect(html).not.toMatch(/<script(?![^>]*\bsrc=)[^>]*>/);
    expect(html).not.toMatch(/\sstyle="/);
    expect(html).not.toMatch(/\son[a-z]+="/);
    expect(js).not.toMatch(/\sstyle="/);
  });

  it('never loops an animation, and switches them all off on request', () => {
    expect(css).not.toMatch(/infinite/);
    expect(css).not.toMatch(/animation-iteration-count/);
    expect(css).toContain('html.rm *');
    expect(css).toContain('prefers-reduced-motion: reduce');
    expect(js).not.toContain('requestAnimationFrame');
  });

  it('the light rests: it draws again only for a change, a scroll, the pointer or a wave', () => {
    expect(light).toContain('if (energy > 0.012 || pulse) wake(); else last = 0;');
    expect(light).not.toContain('setInterval');
  });

  it('works without JavaScript as far as it can: the diagram is HTML, the demo says it needs JS', () => {
    expect(html).toContain('<noscript>');
    expect(html).toMatch(/id="mi-marad"/);
    expect(html).toMatch(/<section class="demo wrap" id="demo"[^>]*hidden/);
  });
});

describe('demo model: the simulated family', () => {
  const SF = loadModel();
  let d: Demo;
  beforeEach(() => {
    d = SF.create();
  });
  const kid = () => d.child();
  const types = () => d.state.wire.map((w: { hop: string; type: string }) => `${w.hop}:${w.type}`);

  it('a time request reaches the parent only through a sync, and the answer comes back', () => {
    expect(d.askMore(17, 'HOMEWORK')).toBe(true);
    expect(kid().dev.request).toMatchObject({ minutes: 15, status: 'pending', reason: 'HOMEWORK' });
    expect(kid().par.requests).toHaveLength(0);
    d.sync();
    expect(kid().par.requests).toHaveLength(1);
    expect(kid().par.requests[0]).toMatchObject({ minutes: 15, reason: 'HOMEWORK' });
    // A second request while one is open is refused, like the app.
    expect(d.askMore(30)).toBe(false);
    const before = d.allowance(kid());
    d.answer(kid().par.requests[0].id, true, 20);
    expect(kid().dev.bonus).toBe(0);
    d.sync();
    expect(kid().dev.bonus).toBe(20);
    expect(d.allowance(kid())).toBe(before + 20);
    expect(kid().dev.request.status).toBe('approved');
    expect(kid().dev.toast.kind).toBe('approved');
    expect(types()).toEqual(expect.arrayContaining(['child>relay:time_request', 'relay>parent:time_request', 'parent>relay:time_answer', 'relay>child:time_answer']));
  });

  it('a denied request gives no time', () => {
    d.askMore(15);
    d.sync();
    d.answer(kid().par.requests[0].id, false);
    d.sync();
    expect(kid().dev.bonus).toBe(0);
    expect(kid().dev.request.status).toBe('denied');
  });

  it('an unanswered request expires after two hours on both phones', () => {
    d.askMore(15);
    d.sync();
    d.setSetting('limit', 600); // room to spend two hours
    d.sync();
    d.advance(119);
    expect(kid().dev.request.status).toBe('pending');
    d.advance(1);
    expect(kid().dev.request.status).toBe('expired');
    expect(kid().par.requests).toHaveLength(0);
  });

  it('waits while the child is offline and delivers when it is back', () => {
    d.setNet('child', false);
    d.askMore(15);
    expect(d.sync()).toBe(0);
    expect(kid().par.requests).toHaveLength(0);
    expect(d.waiting()).toBeGreaterThan(0);
    d.setNet('child', true);
    d.sync();
    expect(kid().par.requests).toHaveLength(1);
    expect(d.waiting()).toBe(0);
  });

  it('nothing moves while the relay is down, in either direction', () => {
    d.setNet('relay', false);
    d.askMore(15);
    d.plus15();
    expect(d.sync()).toBe(0);
    expect(kid().par.requests).toHaveLength(0);
    expect(kid().dev.bonus).toBe(0);
    d.setNet('relay', true);
    d.sync();
    expect(kid().par.requests).toHaveLength(1);
    expect(kid().dev.bonus).toBe(15);
  });

  it('a parent edit is pending until the child reports it applied', () => {
    d.setNet('child', false);
    d.setSetting('limit', 60);
    expect(d.applyStatus('limit')).toBe('pending');
    d.sync();
    // Delivered to the relay, but the child has not applied it: still pending, child unchanged.
    expect(d.applyStatus('limit')).toBe('pending');
    expect(kid().dev.settings.limit).toBe(120);
    d.setNet('child', true);
    d.sync();
    expect(kid().dev.settings.limit).toBe(60);
    expect(d.applyStatus('limit')).toBe('applied');
    // Other settings were never touched.
    expect(d.applyStatus('nudges')).toBe('applied');
  });

  it('only the newest edit of a group waits on the parent phone', () => {
    d.setNet('parent', false);
    d.setSetting('limit', 135);
    d.setSetting('limit', 150);
    expect(d.state.parentOut.filter((e: { type: string }) => e.type === 'limits_update')).toHaveLength(1);
    d.setNet('parent', true);
    d.sync();
    expect(kid().dev.settings.limit).toBe(150);
    expect(d.applyStatus('limit')).toBe('applied');
  });

  it('enforces the limit on the child phone offline: warnings at 10 and 2, then the block screen', () => {
    d.setNet('child', false);
    const left = d.remaining(kid());
    d.advance(left - 10);
    expect(kid().dev.toast).toMatchObject({ kind: 'warn', minutes: 10 });
    d.advance(8);
    expect(kid().dev.toast).toMatchObject({ kind: 'warn', minutes: 2 });
    d.advance(2);
    expect(d.blocked(kid())).toBe(true);
    expect(kid().dev.screen).toBe('blocked');
    expect(kid().dev.toast).toBeNull();
    // The block holds whatever screen the child opens.
    d.open('feed');
    expect(kid().dev.screen).toBe('blocked');
    // Time no longer counts while blocked.
    const used = kid().dev.used;
    d.advance(10);
    expect(kid().dev.used).toBe(used);
    // The parent hears about it only when the phone is back.
    expect(kid().par.signals).toHaveLength(0);
    d.setNet('child', true);
    d.sync();
    expect(kid().par.signals.map((s: { category: string }) => s.category)).toContain('LIMIT_REACHED');
    // The PIN on the child phone adds time without any network.
    d.setNet('child', false);
    d.localPlus15();
    expect(d.blocked(kid())).toBe(false);
    expect(kid().dev.screen).toBe('today');
  });

  it('covers the sample picture and counts it, numbers only', () => {
    const covered = kid().dev.covered;
    expect(d.adultArrives()).toBe(true);
    const slot = kid().dev.slots.find((s: { kind: string }) => s.kind === 'adult');
    expect(slot.plate).toBe(true);
    expect(kid().dev.covered).toBe(covered + 1);
    d.sync();
    expect(kid().par.report.covered).toBe(covered + 1);
    expect(kid().par.signals[0]).toMatchObject({ category: 'EXPLICIT_IMAGE', severity: 'MEDIUM' });
    d.adultLeaves();
    expect(kid().dev.slots.some((s: { plate: boolean }) => s.plate)).toBe(false);
  });

  it('fails closed: a failing analysis keeps its plates and clears nothing', () => {
    d.adultArrives();
    d.setFailure(true);
    d.adultLeaves();
    expect(kid().dev.slots.filter((s: { plate: boolean }) => s.plate)).toHaveLength(1);
    // A new picture cannot be looked at until the analysis works again; the page says so.
    expect(d.adultArrives()).toBe(false);
    d.setFailure(false);
    expect(kid().dev.slots.some((s: { plate: boolean }) => s.plate)).toBe(false);
  });

  it('a stopped protection is reported to the parent', () => {
    d.stopProtection();
    d.sync();
    expect(kid().par.report.running).toBe(false);
    d.restartProtection();
    d.sync();
    expect(kid().par.report.running).toBe(true);
  });

  it('protection switched off by the parent uncovers only once the child applied it', () => {
    d.adultArrives();
    d.setNet('child', false);
    d.setSetting('protection', false);
    d.sync();
    expect(kid().dev.slots.some((s: { plate: boolean }) => s.plate)).toBe(true);
    d.setNet('child', true);
    d.sync();
    expect(kid().dev.slots.some((s: { plate: boolean }) => s.plate)).toBe(false);
    expect(d.applyStatus('protection')).toBe('applied');
  });

  it('the nudge: Enter does not send a risky message until OK, the parent gets the topic only', () => {
    d.setText('Mindenki utál, ne gyere holnap');
    expect(kid().dev.kb.nudge).toBe(true);
    expect(d.enter()).toBe('nudged');
    expect(kid().dev.chat.some((m: { me: boolean }) => m.me)).toBe(false);
    d.nudgeOk();
    expect(kid().dev.kb.nudge).toBe(false);
    expect(d.enter()).toBe('sent');
    d.sync();
    const signals = kid().par.signals.filter((s: { category: string }) => s.category === 'BULLYING');
    expect(signals).toHaveLength(1);
    expect(signals[0].severity).toBe('MEDIUM');
    // Not a word of the message anywhere the network saw it.
    expect(JSON.stringify(d.state.wire)).not.toMatch(/utál|holnap/i);
  });

  it('every nudge text the app has is reachable from the demo phrases', () => {
    expect(SF.classifyText('Ez maradjon titok, küldj egy képet magadról')).toMatchObject({ category: 'GROOMING', severity: 'HIGH' });
    expect(SF.classifyText('A címem Fő utca 12, gyere át')).toMatchObject({ category: 'PERSONAL_DATA' });
    expect(SF.classifyText('Már semmi értelme semminek')).toMatchObject({ category: 'SELF_HARM', severity: 'HIGH' });
    expect(SF.classifyText('Holnap jövök edzésre!')).toBeNull();
  });

  it('a password field is never checked and never signalled', () => {
    d.setField('password');
    d.setText('Mindenki utál, ne gyere holnap');
    expect(kid().dev.kb.nudge).toBe(false);
    expect(kid().dev.kb.risk).toBeNull();
    expect(d.enter()).toBe('sent');
    d.sync();
    expect(kid().par.signals).toHaveLength(0);
    expect(kid().dev.chat.at(-1).text).not.toContain('utál');
  });

  it('with nudges switched off the message goes at once, the signal is still recorded', () => {
    d.setSetting('nudges', false);
    d.sync();
    expect(kid().dev.settings.nudges).toBe(false);
    d.setText('Ez maradjon titok, küldj egy képet magadról');
    expect(kid().dev.kb.nudge).toBe(false);
    expect(d.enter()).toBe('sent');
    d.sync();
    expect(kid().par.signals[0]).toMatchObject({ category: 'GROOMING', severity: 'HIGH' });
  });

  it('the parent sees a phone that has not reported for two hours as stale', () => {
    d.setNet('child', false);
    d.setSetting('limit', 600);
    d.advance(110);
    expect(d.isStale()).toBe(false);
    d.advance(20);
    expect(d.isStale()).toBe(true);
    d.setNet('child', true);
    d.sync();
    expect(d.isStale()).toBe(false);
  });

  it('holds up to eight children, each its own family', () => {
    for (let i = d.state.children.length; i < 8; i++) expect(d.addChild()).toBe(true);
    expect(d.addChild()).toBe(false);
    expect(d.state.children).toHaveLength(8);
    const families = new Set(d.state.children.map((c: { familyId: string }) => c.familyId));
    expect(families.size).toBe(8);
    // An answer goes to the child it belongs to, not to the one on screen.
    d.selectChild(1);
    d.askMore(15);
    d.sync();
    const id = kid().par.requests[0].id;
    d.answer(id, true);
    d.selectChild(0);
    d.sync();
    expect(d.state.children[1].dev.bonus).toBe(15);
    expect(d.state.children[0].dev.bonus).toBe(0);
  });

  it('SOS: one active case, the parent answers, only the child closes it', () => {
    expect(d.sos()).toBe(true);
    expect(d.sos()).toBe(false);
    d.sync();
    expect(kid().par.sos).toMatchObject({ active: true, answer: null });
    expect(kid().par.signals[0]).toMatchObject({ category: 'SOS', severity: 'HIGH' });
    d.answerSos('GOING');
    d.sync();
    expect(kid().dev.sos.answer).toBe('GOING');
    d.closeSos();
    d.sync();
    expect(kid().par.sos.active).toBe(false);
  });

  it('a stop request switches the protection off with its limits, and the parent brings all of it back', () => {
    const limit = kid().dev.settings.limit;
    expect(d.askPause()).toBe(true);
    expect(d.askPause()).toBe(false);
    d.sync();
    d.answer(kid().par.requests[0].id, true);
    d.sync();
    expect(kid().dev.pause.status).toBe('approved');
    expect(kid().dev.settings).toMatchObject({ protection: false, nudges: false, limit: 0 });
    d.resumeAll();
    d.sync();
    expect(kid().dev.settings).toMatchObject({ protection: true, nudges: true, limit });
  });

  it('the end-of-day summary uses only what the parent phone knows', () => {
    d.adultArrives();
    d.setText('Mindenki utál');
    d.sync();
    d.endOfDay();
    expect(d.state.summary).toMatchObject({ childId: kid().id, covered: kid().par.report.covered, signals: 1 });
    d.newDay();
    expect(kid().dev.used).toBe(0);
    expect(kid().dev.toast).toBeNull();
  });

  it('the relay sees an envelope a little larger than its content, never the content', () => {
    d.askMore(15);
    d.sync();
    for (const w of d.state.wire) {
      expect(w.bytes).toBeGreaterThan(JSON.stringify(w.msg).length);
    }
  });
});

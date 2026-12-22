/* The demo's light (relay 1.22.1). static/aura.js draws it; this file says what it means here:
   one light around both phones while they can reach each other, embers while something is covered,
   ash when the protection has stopped, and a wave for every envelope that leaves a phone.
   demo.js tells it the state; it reads nothing else and sends nothing. Nothing loops: a change
   takes 0.7 s, then no more frames are drawn. */
/* global window, document, requestAnimationFrame, ResizeObserver */
(function () {
  'use strict';
  const root = document.documentElement;
  const $ = (id) => document.getElementById(id);
  const clamp = (v) => Math.min(1, Math.max(0, v));
  const smooth = (t) => { t = clamp(t); return t * t * (3 - 2 * t); };
  const num = (a, b, t) => a + (b - a) * t;
  const A = window.SFAura;
  const light = A && $('aura') ? A.make($('aura'), true) : null;
  const flow = document.querySelector('.flow');
  const boxes = [...document.querySelectorAll('.flow__box')];
  const still = () => root.classList.contains('rm');

  let want = null; // where the light is going: { m, s, i, c, swap }
  let from = null;
  let now = null;
  let t0 = 0;
  let queued = false;
  let was = window.scrollY;
  let timers = [];

  const topOf = (n) => { let y = 0; while (n) { y += n.offsetTop; n = n.offsetParent; } return y; };
  function around(n, round) {
    const r = n.getBoundingClientRect();
    return [r.left + r.width / 2, r.top + r.height / 2, r.width / 2, r.height / 2, Math.min(r.width, r.height) * round];
  }
  const phone = (which) => document.querySelector(`#phone-${which} .phone`);
  const seen = (n) => !!n && n.offsetParent !== null;

  function phones() {
    const k = phone('kid');
    const p = phone('par');
    const first = now.swap ? p : k;
    const second = now.swap ? k : p;
    const unit = Math.min(1.2, Math.max(0.5, window.innerWidth / 1300));
    // On a narrow screen one phone shows at a time: the light sits around that one.
    if (!seen(k) || !seen(p)) {
      const one = around(seen(k) ? k : p, 0.14);
      return { a: one, b: one, m: 0, s: now.s * unit, i: now.i, c: now.c };
    }
    return { a: around(first, 0.14), b: around(second, 0.14), m: now.m, s: now.s * unit, i: now.i, c: now.c };
  }

  // Further down the light visits the three boxes of the diagram, one after another.
  function diagram(sy, vh) {
    const r = flow.getBoundingClientRect();
    const tall = r.height > vh * 0.9;
    const p = clamp(tall ? (vh * 0.55 - r.top) / r.height : (vh * 0.86 - r.top) / (vh * 0.62)) * (boxes.length - 0.01);
    const n = Math.floor(p);
    const C = [A.light.sage, A.light.dusk, A.light.dawn];
    const at = (i) => { const b = around(boxes[i], 0.12); return { a: b, b, m: 0, s: 110, i: 0.85, c: C[i] }; };
    const t = smooth((p - n - 0.7) / 0.3);
    return n < boxes.length - 1 && t > 0 ? A.mix(at(n), at(n + 1), t) : at(n);
  }

  function frame(time) {
    queued = false;
    const sy = window.scrollY;
    const vh = window.innerHeight;
    if (!still()) {
      boxes.forEach((b, i) => {
        const y = 1 - Math.pow(1 - clamp((sy + vh - topOf(b)) / (vh * 0.55) - i * 0.12), 3);
        b.style.setProperty('--in', y.toFixed(3));
        if (i) boxes[i].previousElementSibling.style.setProperty('--in', y.toFixed(3));
      });
    }
    if (!light || !want) return;
    if (!t0) t0 = time;
    const t = still() ? 1 : smooth((time - t0) / 700);
    now = { m: num(from.m, want.m, t), s: num(from.s, want.s, t), i: num(from.i, want.i, t), c: A.mixLight(from.c, want.c, t), swap: want.swap };
    const k = smooth((sy + vh * 0.8 - topOf(flow)) / (vh * 0.3));
    light.show(k <= 0 ? phones() : k >= 1 ? diagram(sy, vh) : A.mix(phones(), diagram(sy, vh), k));
    if (!still()) light.stir(Math.min(0.4, Math.abs(sy - was) / 420));
    was = sy;
    if (t < 1) wake();
  }
  function wake() { if (!queued) { queued = true; requestAnimationFrame(frame); } }

  function wave(which, power) {
    let n = phone(which);
    if (!seen(n)) n = phone(which === 'kid' ? 'par' : 'kid');
    const r = n.getBoundingClientRect();
    if (light && !still() && r.bottom > 0) light.pulse(r.left + r.width / 2, r.top + r.height / 2, power, Math.max(window.innerWidth * 0.8, 700), 1300);
  }

  window.SafeFrameLight = {
    /** What the two phones look like right now. */
    set(s) {
      if (!light) return;
      const L = A.light;
      const both = s.kid && s.parent && s.relay;
      const next = {
        // A phone without a connection keeps no light; with the server down the two stand apart.
        m: (s.kid && s.parent) || !s.relay || (!s.kid && !s.parent) ? 1 : 0,
        swap: !s.kid && s.parent && s.relay,
        s: both ? 185 : 80,
        i: both ? 1 : 0.7,
        c: s.stopped ? L.ash : s.covered ? L.blaze : s.blocked ? L.dusk : both ? L.ember : L.sage,
      };
      if (want && next.m === want.m && next.swap === want.swap && next.s === want.s && next.i === want.i && next.c === want.c) { wake(); return; }
      from = now || Object.assign({}, next, { i: 0 });
      now = now || from;
      want = next;
      t0 = 0;
      wake();
      if (!still()) light.stir(0.6);
    },
    /** Envelopes just went through: the wave leaves the sender, then reaches the other phone. */
    pass(hops) {
      timers.forEach(clearTimeout);
      timers = [];
      const up = hops.includes('child>relay') || hops.includes('relay>parent');
      const down = hops.includes('parent>relay') || hops.includes('relay>child');
      const steps = (up ? ['kid', 'par'] : []).concat(down ? ['par', 'kid'] : []);
      steps.slice(0, 4).forEach((w, i) => timers.push(setTimeout(() => wave(w, i % 2 ? 0.5 : 0.85), i * 420)));
    },
    /** The black plate has just landed on the child's phone. */
    plate() { wave('kid', 0.9); },
  };

  if (!still()) root.classList.add('go');
  window.addEventListener('scroll', wake, { passive: true });
  window.addEventListener('resize', () => { if (light) light.size(); wake(); });
  if ('ResizeObserver' in window) new ResizeObserver(wake).observe(document.body);
  window.addEventListener('pointermove', (e) => { if (light && e.pointerType === 'mouse' && !still()) light.stir(0.03); }, { passive: true });
  wake();
})();

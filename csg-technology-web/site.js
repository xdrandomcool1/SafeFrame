/* csg.technology: the ring behind the letters closes into a phone, driven by the scroll position,
   forwards and backwards. The light itself is aura.js. The page is complete without this file. */
/* global window, document, requestAnimationFrame, ResizeObserver */
(function () {
  'use strict';
  var el = function (id) { return document.getElementById(id); };
  var clamp = function (v, a, b) { return v < a ? a : v > b ? b : v; };
  var smooth = function (t) { t = clamp(t, 0, 1); return t * t * (3 - 2 * t); };
  var num = function (a, b, t) { return a + (b - a) * t; };
  var topOf = function (n) { var y = 0; while (n) { y += n.offsetTop; n = n.offsetParent; } return y; };
  function put(n, name, v) {
    v = Math.round(v * 1000) / 1000;
    var seen = n.sfVars || (n.sfVars = {});
    if (seen[name] !== v) { seen[name] = v; n.style.setProperty(name, String(v)); }
  }

  var motion = document.documentElement.classList.contains('motion'), A = window.SFAura, light = A && A.make(el('aura'), motion);
  var story = el('story'), stage = el('stage'), open = el('open'), phone = el('phone'), ways = el('ways');
  var letters = document.querySelector('.letters'), beats = [].slice.call(document.querySelectorAll('.beat')), rows = [].slice.call(document.querySelectorAll('.way'));
  var vw = 1, vh = 1, g = {}, ticking = false, was = window.scrollY, last = 0, pinned = false, hand = null, dawn = motion ? 0 : 1, t0 = 0;
  var roomy = window.matchMedia('(min-height: 520px)');

  function around(n, round) { var r = n.getBoundingClientRect(); return [r.left + r.width / 2, r.top + r.height / 2, r.width / 2, r.height / 2, Math.min(r.width, r.height) * round]; }
  function mixBox(a, b, t) { return a.map(function (v, i) { return num(v, b[i], t); }); }
  function one(a, s, i, c) { return { a: a, b: a, m: 0, s: s, i: i, c: c }; }

  // The light for this scroll position: ring, phone, then the row the page (or the pointer) is on.
  function glow(sy, p) {
    var L = A.light, unit = clamp(vw / 1300, 0.55, 1.3), lr = letters.getBoundingClientRect(), d = Math.min(vw * 0.31, vh * 0.36);
    var ring = [vw / 2, lr.top + lr.height * 0.5 + (1 - dawn) * vh * 0.5, d, d, d], first;
    if (pinned) {
      var t = smooth((p - 0.06) / 0.2), cover = smooth((p - 0.5) / 0.08), rest = smooth((p - 0.72) / 0.1);
      var c = A.mixLight(A.mixLight(A.mixLight(L.dawn, L.sage, smooth((p - 0.2) / 0.12)), L.blaze, cover), L.dusk, rest);
      first = one(mixBox(ring, around(phone, 0.166), t), (num(230, 175, t) + 60 * cover * (1 - rest)) * unit, 1.1, c);
    } else first = one(ring, 230 * unit, 1.1, L.dawn);
    var k = smooth((sy + vh * 0.75 - g.ways) / (vh * 0.4));
    if (k <= 0) return first;
    var row = hand || rows.reduce(function (best, n) {
      var r = n.getBoundingClientRect(), far = Math.abs(r.top + r.height / 2 - vh * 0.52);
      return !best || far < best.far ? { n: n, far: far } : best;
    }, null).n;
    // It shines in from the right edge, beside the words.
    var b = around(row, 0.5); b[0] = vw + 30; b[2] = 24; b[3] *= 0.8; b[4] = 24;
    return A.mix(first, one(b, 190 * unit, 0.9, row === rows[1] ? L.sage : row === rows[2] ? L.dusk : L.ember), k);
  }

  function measure() {
    vw = window.innerWidth; vh = window.innerHeight;
    pinned = motion && roomy.matches;
    story.classList.toggle('pinned', pinned);
    g.top = topOf(story); g.run = Math.max(1, story.offsetHeight - stage.offsetHeight); g.ways = topOf(ways); g.rows = rows.map(topOf);
    if (light) light.size();
    schedule();
  }
  function frame(now) {
    ticking = false;
    var sy = window.scrollY, p = pinned ? clamp((sy - g.top) / g.run, 0, 1) : 0;
    if (dawn < 1) { if (!t0) t0 = now; var u = clamp((now - t0) / 1900, 0, 1); dawn = 1 - Math.pow(1 - u, 4); if (u >= 1) dawn = 1; }
    if (pinned) {
      put(stage, '--a', smooth(p / 0.24));
      open.classList.toggle('gone', p > 0.24);
      put(phone, '--s', smooth((p - 0.17) / 0.1));
      put(phone, '--sy', clamp((p - 0.3) / 0.2, 0, 1)); put(phone, '--so', smooth((p - 0.29) / 0.03) * (1 - smooth((p - 0.48) / 0.03)));
      put(phone, '--k', smooth((p - 0.52) / 0.05));
      beats.forEach(function (b, i) {
        var at = 0.27 + i * 0.235, into = smooth((p - at) / 0.07), out = i < 2 ? smooth((p - at - 0.19) / 0.06) : 0;
        put(b, '--o', into * (1 - out)); put(b, '--y', 1 - into - out);
      });
      if (light && last < 0.56 && p >= 0.56 && p < 0.72) { var r = phone.getBoundingClientRect(); light.pulse(r.left + r.width / 2, r.top + r.height * 0.67, 0.8, vw, 1500); }
      last = p;
    }
    if (motion) rows.forEach(function (n, i) { put(n, '--in', 1 - Math.pow(1 - clamp((sy + vh - g.rows[i]) / (vh * 0.6), 0, 1), 3)); });
    if (light) { light.stir(Math.min(0.4, Math.abs(sy - was) / 420)); light.show(glow(sy, p)); }
    was = sy;
    if (dawn < 1) schedule();
  }
  function schedule() { if (!ticking) { ticking = true; requestAnimationFrame(frame); } }

  rows.forEach(function (n) {
    function take() { hand = n; if (light) light.stir(0.5); schedule(); }
    function leave() { hand = null; schedule(); }
    n.addEventListener('pointerenter', function (e) { if (e.pointerType === 'mouse') take(); });
    n.addEventListener('pointerleave', leave); n.addEventListener('focus', take); n.addEventListener('blur', leave);
  });
  window.addEventListener('pointermove', function (e) { if (light && e.pointerType === 'mouse') light.stir(0.035); }, { passive: true });
  window.addEventListener('scroll', schedule, { passive: true });
  window.addEventListener('resize', measure);
  if ('ResizeObserver' in window) new ResizeObserver(measure).observe(document.body);
  var reduce = window.matchMedia('(prefers-reduced-motion: reduce)');
  if (reduce.addEventListener) reduce.addEventListener('change', function (e) { if (e.matches) window.location.reload(); });
  measure();
})();

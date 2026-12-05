/* SafeFrame landing page: the live release data, and the choreography.
   The page is complete without this file. Motion runs only when the head script set
   `html.motion` (scripts on, no reduced-motion preference). One requestAnimationFrame loop reads
   window.scrollY and writes a few custom properties; layout is measured only on load and resize.
   Canvases draw only while visible and while the tab is shown, and nothing loops: the sand
   settles a few seconds after the page loads or the visitor last scrolled, and then the page
   asks for no frame at all until the next scroll. */
/* global performance */
/* global window, document, fetch, IntersectionObserver, ResizeObserver, requestAnimationFrame, cancelAnimationFrame */
(function () {
  'use strict';

  var el = function (id) { return document.getElementById(id); };
  var qsa = function (sel, root) { return [].slice.call((root || document).querySelectorAll(sel)); };

  // ================================================================ release data
  // Decimal MB, the way Android and a browser's own download list show a file size.
  var bytes = function (n) {
    if (!n) return '—';
    var mb = n / 1000000;
    return mb >= 10 ? Math.round(mb) + ' MB' : mb.toFixed(1) + ' MB';
  };

  function loadRelease() {
    fetch('/app/android/download', { headers: { accept: 'application/json' } })
      // No release yet (404) or a server error: the same honest line as a network failure, never
      // an endless "betöltés…".
      .then(function (r) { if (!r.ok) throw new Error('http_' + r.status); return r.json(); })
      .then(function (info) {
        if (!info || !info.versionCode) throw new Error('no_release');
        el('version').textContent = info.versionName || ('#' + info.versionCode);
        el('meta').textContent = bytes(info.size) + ' · build ' + info.versionCode;
        el('build-chip').textContent = 'v' + (info.versionName || info.versionCode);

        if (info.notes) {
          el('notes').textContent = info.notes;
          el('notes').hidden = false;
        }

        el('download').href = info.downloadPath;
        el('download-label').textContent = 'APK letöltése · ' + bytes(info.size);

        el('sum-version').textContent = info.versionName + ' (build ' + info.versionCode + ')';
        el('sum-file').textContent = info.file;
        el('sum-sha').textContent = info.sha256;
        el('sum-size').textContent = info.size.toLocaleString('hu-HU') + ' byte';

        var chips = el('chips');
        (info.abis || []).forEach(function (abi) {
          var c = document.createElement('span');
          c.className = 'chip';
          c.textContent = abi;
          chips.appendChild(c);
        });
        var ok = document.createElement('span');
        ok.className = 'chip ok';
        ok.textContent = 'aláírt kiadás';
        chips.appendChild(ok);
      })
      .catch(function () {
        el('version').textContent = '—';
        el('meta').textContent = 'a verzió most nem érhető el';
      });

    // The download count is measured by this relay: one increment per APK actually served
    // (GET /app/android/apk/:versionCode and /app/android/universal/:versionCode). When it cannot
    // be read, say so instead of showing a zero that would look like "nobody downloaded it".
    fetch('/status', { headers: { accept: 'application/json' } })
      .then(function (r) { return r.ok ? r.json() : null; })
      .then(function (status) {
        var d = status && status.downloads;
        if (!d || typeof d.total !== 'number') throw new Error('no counter');
        el('dl-total').textContent = d.total.toLocaleString('hu-HU');
        var note = el('dl-note');
        // A relay without a releases directory counts in memory only; the number is real but it
        // starts again from zero after a restart, so it is not shown as a lifetime figure.
        if (!d.persistent) {
          note.textContent = 'Ez a szerver nem tartja meg a számot újraindítás után.';
          note.hidden = false;
        } else if (d.since) {
          note.textContent = 'a mérés kezdete: ' + d.since.slice(0, 10);
          note.hidden = false;
        }
      })
      .catch(function () {
        el('dl-total').textContent = '—';
        var note = el('dl-note');
        note.textContent = 'a letöltésszámláló most nem érhető el';
        note.hidden = false;
      });
  }

  // ================================================================ helpers
  var clamp = function (v) { return v < 0 ? 0 : v > 1 ? 1 : v; };
  var smooth = function (t) { return t * t * (3 - 2 * t); };
  // Write a custom property only when its value changed, so an idle frame touches no style.
  function put(node, name, value) {
    var v = Math.round(value * 1000) / 1000;
    var seen = node.sfVars || (node.sfVars = {});
    if (seen[name] === v) return;
    seen[name] = v;
    node.style.setProperty(name, String(v));
  }

  // ================================================================ sand on canvas
  // 'beam': dust drifting up through the hero's light. 'orbit': grains circling behind the phone
  // in section 03. Capped DPR and particle count, fewer on small screens; paused offscreen.
  // Settling: each wake() (load, scroll) gives the sand DUST_LIFE_MS to live; it fades in over
  // DUST_FADE_IN_MS and out over the last DUST_FADE_OUT_MS, then the canvas is cleared and no
  // further frame is requested.
  var DUST_LIFE_MS = 7000, DUST_FADE_IN_MS = 600, DUST_FADE_OUT_MS = 1800;
  function Dust(canvas, mode) {
    var ctx = canvas.getContext('2d');
    if (!ctx) return null;
    var small = window.matchMedia('(max-width: 760px)').matches;
    var count = mode === 'beam' ? (small ? 26 : 64) : (small ? 50 : 130);
    var dpr = Math.min(window.devicePixelRatio || 1, 1.5);
    var w = 0, h = 0, parts = [], running = false, visible = false, raf = 0, last = 0;
    var until = 0, born = 0;
    var extra = 0; // scroll-driven phase for the orbit

    function rnd(a, b) { return a + Math.random() * (b - a); }
    function seed(p, fresh) {
      if (mode === 'beam') {
        p.x = w * (0.42 + Math.pow(Math.random(), 0.7) * 0.58);
        p.y = fresh ? rnd(0, h) : h + 10;
        p.vx = rnd(-0.06, 0.1);
        p.vy = rnd(-0.32, -0.08);
        p.r = rnd(0.5, 1.9);
        p.a = rnd(0.12, 0.55);
      } else {
        p.t = rnd(0, Math.PI * 2);
        p.s = rnd(0.00018, 0.00042) * (Math.random() < 0.85 ? 1 : 1.6);
        p.k = rnd(0.62, 1.12);
        p.j = rnd(-1, 1);
        p.r = rnd(0.4, 1.7);
        p.a = rnd(0.18, 0.75);
      }
      p.ph = rnd(0, Math.PI * 2);
      return p;
    }
    function resize() {
      w = canvas.clientWidth; h = canvas.clientHeight;
      if (!w || !h) return;
      canvas.width = Math.round(w * dpr); canvas.height = Math.round(h * dpr);
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
      parts = [];
      for (var i = 0; i < count; i++) parts.push(seed({}, true));
    }
    function frame(t) {
      raf = 0;
      if (!running) return;
      var left = until - t;
      if (left <= 0) {
        // settled: an empty canvas and no next frame until wake()
        ctx.clearRect(0, 0, w, h);
        running = false;
        return;
      }
      if (!born) born = t;
      var fade = Math.min(1, (t - born) / DUST_FADE_IN_MS, left / DUST_FADE_OUT_MS);
      var dt = Math.min(48, last ? t - last : 16);
      last = t;
      ctx.clearRect(0, 0, w, h);
      var cx = w / 2, cy = h / 2, rx = w * 0.4, ry = h * 0.2, tilt = -0.2;
      var ct = Math.cos(tilt), st = Math.sin(tilt);
      for (var i = 0; i < parts.length; i++) {
        var p = parts[i], x, y, a;
        if (mode === 'beam') {
          p.x += p.vx * dt * 0.06; p.y += p.vy * dt * 0.06;
          if (p.y < -10 || p.x > w + 10 || p.x < -10) seed(p, false);
          x = p.x; y = p.y;
          // brighter inside the light pool (upper right), fading towards the edges
          var dx = (x - w * 0.72) / (w * 0.4), dy = (y - h * 0.4) / (h * 0.6);
          a = p.a * Math.max(0, 1 - (dx * dx + dy * dy)) * (0.7 + 0.3 * Math.sin(t * 0.0015 + p.ph));
        } else {
          p.t += p.s * dt;
          var th = p.t + extra;
          var ex = Math.cos(th) * rx * p.k, ey = Math.sin(th) * ry * p.k + p.j * h * 0.05 * Math.sin(th * 2 + p.ph);
          x = cx + ex * ct - ey * st; y = cy + ex * st + ey * ct;
          // the far half of the orbit is dimmer, as if it passed behind the haze
          a = p.a * (0.45 + 0.55 * (0.5 + 0.5 * Math.sin(th))) * (0.75 + 0.25 * Math.sin(t * 0.002 + p.ph));
        }
        a *= fade;
        if (a <= 0.01) continue;
        ctx.globalAlpha = a;
        ctx.fillStyle = p.r > 1.3 ? '#e8cfa2' : '#cfa874';
        ctx.beginPath();
        ctx.arc(x, y, p.r, 0, 6.2832);
        ctx.fill();
      }
      ctx.globalAlpha = 1;
      raf = requestAnimationFrame(frame);
    }
    function sync() {
      var should = visible && !document.hidden && performance.now() < until;
      if (should === running) return;
      running = should;
      if (running) { last = 0; born = 0; if (!raf) raf = requestAnimationFrame(frame); }
      else if (raf) { cancelAnimationFrame(raf); raf = 0; }
    }
    function wake() {
      var now = performance.now();
      // a sleeping canvas fades in again; a running one just lives longer
      until = now + DUST_LIFE_MS;
      sync();
    }
    new IntersectionObserver(function (e) { visible = e[0].isIntersecting; sync(); }, { rootMargin: '120px' }).observe(canvas);
    document.addEventListener('visibilitychange', sync);
    if ('ResizeObserver' in window) new ResizeObserver(resize).observe(canvas);
    resize();
    wake();
    return {
      phase: function (v) { extra = v; },
      wake: wake,
      stop: function () { visible = false; until = 0; sync(); ctx.clearRect(0, 0, w, h); }
    };
  }

  // --- 02 connectors, from the real card boxes ---
  // offsetLeft/Top ignore transforms, so these are the cards' resting boxes. A card that sits to
  // the right of the previous one is joined edge to edge (right middle -> left middle) with a
  // curve that stays inside the gap; a card below is joined bottom -> top. Endpoints and their
  // dots are exactly on the card edges; there is nothing after the last card.
  function connectors() {
    var svg = el('steps3-line'), steps = el('steps3');
    if (!svg || !steps) return;
    var scards = qsa('.scard', steps);
    var W = steps.clientWidth, H = steps.clientHeight;
    if (!W || !H) return;
    svg.setAttribute('viewBox', '0 0 ' + W + ' ' + H);
    var boxes = scards.map(function (c) {
      return { l: c.offsetLeft, t: c.offsetTop, w: c.offsetWidth, h: c.offsetHeight };
    });
    var paths = svg.querySelectorAll('path'), dots = svg.querySelectorAll('circle');
    for (var i = 0; i < 2; i++) {
      var a = boxes[i], b = boxes[i + 1], x1, y1, x2, y2, d;
      if (b.l >= a.l + a.w - 1) {
        x1 = a.l + a.w; y1 = a.t + a.h / 2;
        x2 = b.l; y2 = b.t + b.h / 2;
        var dx = (x2 - x1) * 0.6;
        d = 'M' + x1 + ',' + y1 + ' C' + (x1 + dx) + ',' + y1 + ' ' + (x2 - dx) + ',' + y2 + ' ' + x2 + ',' + y2;
      } else {
        x1 = a.l + a.w / 2; y1 = a.t + a.h;
        x2 = Math.min(Math.max(x1, b.l + 28), b.l + b.w - 28); y2 = b.t;
        var dy = (y2 - y1) * 0.6;
        d = 'M' + x1 + ',' + y1 + ' C' + x1 + ',' + (y1 + dy) + ' ' + x2 + ',' + (y2 - dy) + ' ' + x2 + ',' + y2;
      }
      paths[i].setAttribute('d', d);
      dots[i * 2].setAttribute('cx', x1); dots[i * 2].setAttribute('cy', y1);
      dots[i * 2 + 1].setAttribute('cx', x2); dots[i * 2 + 1].setAttribute('cy', y2);
    }
    svg.classList.add('ready');
  }

  // ================================================================ the demo button
  // "Próbáld ki" links to the interactive demo at /demo. It starts hidden and shows only once
  // /demo answers, so a relay without the demo never sends a visitor to a 404.
  function probeDemo() {
    var link = el('try-demo');
    if (!link) return;
    fetch('/demo', { method: 'HEAD', cache: 'no-store' })
      .then(function (r) { if (r.ok) link.hidden = false; })
      .catch(function () { /* stays hidden */ });
  }

  // ================================================================ the film
  // Relay 1.17.1: the film at the top of the page. Its captions are burned in, so it may start
  // muted, once: never in a loop, and it stops on its last frame. It starts by itself only when
  // nothing speaks against it (reduced motion, Save-Data, a 2g/3g link, a battery under 20% and not
  // charging); otherwise it stays the still with a play button. Nothing of it loads before that.
  // "Hang be" plays it from the start with sound. Out of view or in a hidden tab it pauses, and
  // resumes only if it paused itself. The MP4 files are not in git: if the small one does not
  // answer a HEAD request, the section hides itself.
  function connectionIsLight() {
    var conn = window.navigator && window.navigator.connection;
    return !!(conn && (conn.saveData || /(^|-)2g$|^3g$/.test(conn.effectiveType || '')));
  }

  // 540p: narrow screens, Save-Data, 2g/3g. 1080p: the film is at least 1400 device pixels wide
  // and the link is fast (4g, at least 5 Mbit/s where the browser says). 720p: everything else.
  function filmSource(video) {
    if (connectionIsLight() || window.matchMedia('(max-width: 820px)').matches) return video.getAttribute('data-src-small');
    var conn = window.navigator && window.navigator.connection;
    var fast = !conn || ((!conn.effectiveType || conn.effectiveType === '4g') && !(conn.downlink > 0 && conn.downlink < 5));
    var px = (window.innerWidth || 0) * (window.devicePixelRatio || 1);
    return video.getAttribute(fast && px >= 1400 ? 'data-src-hd' : 'data-src-large');
  }

  function setupFilm() {
    var section = el('film');
    var video = el('film-video');
    var ui = el('film-ui');
    var toggle = el('film-toggle');
    var sound = el('film-sound');
    if (!section || !video || !ui || !toggle || !sound) return;
    var reduce = window.matchMedia('(prefers-reduced-motion: reduce)');
    var autoPaused = false;

    function label(btn, text) { var s = btn.querySelector('span'); if (s) s.textContent = text; }
    function render() {
      var playing = !video.paused && !video.ended;
      toggle.setAttribute('data-state', playing ? 'pause' : 'play');
      label(toggle, playing ? 'Szünet' : video.ended ? 'Újra' : 'Lejátszás');
      label(sound, video.muted ? 'Hang be' : 'Hang ki');
      sound.setAttribute('aria-label', video.muted ? 'Hang be, a film elölről indul' : 'Hang ki');
    }
    function load() {
      if (!video.getAttribute('src')) video.setAttribute('src', filmSource(video));
    }
    function start(fromTop) {
      load();
      video.loop = false;
      if (fromTop || video.ended) video.currentTime = 0;
      autoPaused = false;
      section.classList.add('vhero--on');
      var p = video.play();
      // Refused (iOS Low Power Mode, an autoplay policy): it stays the still with a play button.
      if (p && p.catch) p.catch(function () { render(); });
    }

    toggle.addEventListener('click', function () {
      if (!video.paused && !video.ended) { autoPaused = false; video.pause(); return; }
      start(false);
    });
    sound.addEventListener('click', function () {
      if (!video.muted) { video.muted = true; render(); return; }
      video.muted = false;
      start(true);
    });
    ['play', 'pause', 'ended', 'volumechange'].forEach(function (t) { video.addEventListener(t, render); });
    // A missing file (a relay deployed without it): no broken player, the page starts at the hero.
    video.addEventListener('error', function () { section.hidden = true; });

    function holdWhile(hidden) {
      if (hidden && !video.paused && !video.ended) { autoPaused = true; video.pause(); }
      else if (!hidden && autoPaused) { autoPaused = false; var p = video.play(); if (p && p.catch) p.catch(function () {}); }
    }
    if ('IntersectionObserver' in window) {
      new IntersectionObserver(function (e) { holdWhile(e[0].intersectionRatio < 0.25); }, { threshold: [0, 0.25] }).observe(section);
    }
    document.addEventListener('visibilitychange', function () { holdWhile(document.hidden); });
    // Switching reduced motion on mid-film stops it where it is.
    if (reduce.addEventListener) reduce.addEventListener('change', function (e) { if (e.matches && !video.paused) { autoPaused = false; video.pause(); } });

    function lowBattery() {
      var nav = window.navigator;
      if (!nav || typeof nav.getBattery !== 'function') return Promise.resolve(false);
      return nav.getBattery()
        .then(function (b) { return !b.charging && b.level < 0.2; })
        .catch(function () { return false; });
    }

    render();
    fetch(video.getAttribute('data-src-small'), { method: 'HEAD', cache: 'no-store' })
      .then(function (r) {
        if (!r.ok) { section.hidden = true; return; }
        ui.hidden = false;
        if (reduce.matches || connectionIsLight()) return;
        return lowBattery().then(function (low) { if (!low) start(false); });
      })
      .catch(function () { section.hidden = true; });
  }
  // ================================================================ choreography
  function startMotion() {
    var root = document.documentElement;
    if (!root.classList.contains('motion')) return;
    var reduce = window.matchMedia('(prefers-reduced-motion: reduce)');
    var pinHow = window.matchMedia('(min-width: 1100px) and (min-height: 700px)');
    var pinFam = window.matchMedia('(min-width: 900px) and (min-height: 640px)');
    var fine = window.matchMedia('(hover: hover) and (pointer: fine)');

    var nav = el('nav');
    var hero = el('vedelem');
    var howPin = el('how-pin');
    var steps = el('steps3');
    var stepNow = el('step-now');
    var scards = qsa('.scard');
    var fam = el('csalad');
    var stage = el('fam-stage');
    var fcards = qsa('.fcard');
    var dl = el('letoltes');
    var finale = el('vege');
    var decos = qsa('.deco');
    var themed = qsa('[data-theme]').filter(function (n) { return n !== nav; });

    // --- reveal on entry (once) ---
    var io = new IntersectionObserver(function (entries) {
      entries.forEach(function (e) {
        if (!e.isIntersecting) return;
        var n = e.target;
        n.classList.add(n.classList.contains('scard') || n.classList.contains('fcard') ? 'on' : 'in');
        io.unobserve(n);
      });
    }, { rootMargin: '0px 0px -10% 0px', threshold: 0.12 });
    qsa('.rv, .words').forEach(function (n) { io.observe(n); });

    // --- canvases ---
    var dusts = qsa('canvas[data-dust]').map(function (c) { return Dust(c, c.getAttribute('data-dust')); });
    var orbitDust = dusts[1] || null;

    // --- geometry, read only here ---
    var geo = {};
    function box(n) {
      var r = n.getBoundingClientRect();
      return { top: r.top + window.scrollY, h: r.height };
    }
    var slots = [];
    function measure() {
      geo.vh = window.innerHeight;
      geo.doc = document.documentElement.scrollHeight;
      geo.hero = box(hero);
      geo.howPin = box(howPin);
      geo.steps = box(steps);
      geo.fam = box(fam);
      geo.dl = box(dl);
      geo.finale = box(finale);
      geo.decos = decos.map(function (d) { return box(d.parentElement); });
      geo.themed = themed.map(function (n) { return { n: n, b: box(n) }; });

      // Cards of 03: the vector from each slot to the phone, for the orbit flight.
      var sw = stage.offsetWidth, sh = stage.offsetHeight;
      slots = fcards.map(function (c) {
        return { vx: sw / 2 - (c.offsetLeft + c.offsetWidth / 2), vy: sh / 2 - (c.offsetTop + c.offsetHeight / 2) };
      });
      var orbit = pinFam.matches;
      fam.classList.toggle('orbiting', orbit);
      if (!orbit) {
        fcards.forEach(function (c) { c.style.transform = ''; c.style.opacity = ''; c.style.zIndex = ''; io.observe(c); });
      }
      if (!pinHow.matches) scards.forEach(function (c) { io.observe(c); });
      connectors();
      schedule();
    }

    // Arrival order of the 03 cards: top left, top right, bottom left, bottom right.
    var order = [0, 2, 1, 3];

    var ticking = false, stopped = false;
    function frame() {
      ticking = false;
      if (stopped) return;
      var sy = window.scrollY, vh = geo.vh;

      // header: solid once scrolled, theme of the section under it, reading progress
      nav.classList.toggle('is-scrolled', sy > 12);
      put(nav, '--progress', clamp(sy / Math.max(1, geo.doc - vh)));
      var y = sy + 38, theme = 'dark';
      for (var t = 0; t < geo.themed.length; t++) {
        var b = geo.themed[t].b;
        if (y >= b.top && y < b.top + b.h) theme = geo.themed[t].n.getAttribute('data-theme');
      }
      if (nav.getAttribute('data-theme') !== theme) nav.setAttribute('data-theme', theme);

      // 01: copy lifts away, art sinks a little, the shadows drift
      // 1.17.1: the film sits above the hero, so its progress counts from the hero's own top.
      var hs = sy - geo.hero.top;
      if (hs < geo.hero.h + 100) put(hero, '--hp', clamp(hs / geo.hero.h));

      decos.forEach(function (d, i) {
        var g = geo.decos[i];
        if (!g || sy + vh < g.top - 200 || sy > g.top + g.h + 200) return;
        put(d, '--rel', sy - g.top);
      });

      // 02: a pinned three-step story, or (unpinned) a line that draws with the scroll
      if (pinHow.matches) {
        var p2 = clamp((sy - geo.howPin.top) / Math.max(1, geo.howPin.h - vh));
        var lit = 0;
        scards.forEach(function (c, i) {
          var on = p2 >= [0.02, 0.33, 0.64][i];
          if (on) lit = i + 1;
          c.classList.toggle('on', on);
        });
        put(steps, '--p02', smooth(clamp((p2 - 0.1) / 0.22)));
        put(steps, '--p02b', smooth(clamp((p2 - 0.41) / 0.22)));
        put(steps, '--p02all', p2);
        var label = '0' + Math.max(1, lit);
        if (stepNow.textContent !== label) stepNow.textContent = label;
        steps.classList.toggle('l0', p2 >= 0.1);
        steps.classList.toggle('l1', p2 >= 0.32);
        steps.classList.toggle('l0b', p2 >= 0.41);
        steps.classList.toggle('l2', p2 >= 0.63);
      } else {
        var p = clamp((sy + vh * 0.45 - geo.steps.top) / (vh * 0.5));
        put(steps, '--p02', clamp(p * 2));
        put(steps, '--p02b', clamp(p * 2 - 1));
        steps.classList.toggle('l0', p > 0);
        steps.classList.toggle('l1', p >= 0.49);
        steps.classList.toggle('l0b', p >= 0.5);
        steps.classList.toggle('l2', p >= 0.99);
      }

      // 03: the pinned orbit — each card flies out from behind the phone to its own slot
      if (pinFam.matches) {
        var p3 = clamp((sy - geo.fam.top) / Math.max(1, geo.fam.h - vh));
        put(fam, '--p03', p3);
        if (orbitDust) orbitDust.phase(p3 * 2.4);
        order.forEach(function (ci, k) {
          var c = fcards[ci], s = slots[ci];
          // all four are home by 62% of the pin, then hold still for the rest of it
          var e = smooth(clamp((p3 - (0.04 + k * 0.12)) / 0.22));
          if (e >= 1) {
            // at rest: no transform at all, so the card sits exactly in its slot with crisp text
            if (c.style.transform) { c.style.transform = ''; c.style.opacity = ''; }
            if (c.style.zIndex !== '4') c.style.zIndex = '4';
            return;
          }
          var dir = ci % 2 === 0 ? 1 : -1;
          var arc = Math.sin(Math.PI * e) * 0.3;
          var ox = s.vx * (1 - e);
          var oy = s.vy * (1 - e) + Math.abs(s.vx) * arc * dir;
          c.style.transform = 'translate(' + ox.toFixed(1) + 'px,' + oy.toFixed(1) + 'px) scale(' +
            (0.5 + 0.5 * e).toFixed(3) + ')';
          c.style.opacity = String(Math.min(1, e * 4).toFixed(3));
          // behind the phone for most of the flight; in front only once it is clear of the phone,
          // so a card never passes over the phone's screen
          var z = e < 0.9 ? '2' : '4';
          if (c.style.zIndex !== z) c.style.zIndex = z;
        });
      } else if (geo.fam) {
        put(fam, '--p03', clamp((sy + vh - geo.fam.top) / (geo.fam.h + vh)));
      }

      // download: the arch under the curve rises a little as it comes into view
      put(dl, '--pdl', smooth(clamp((sy + vh - geo.dl.top) / (vh * 0.7))));

      // 04: from the footer's first pixel to the very bottom of the page
      put(finale, '--p04', clamp((sy + vh - geo.finale.top) / Math.max(1, geo.finale.h)));
    }
    function schedule() {
      if (!ticking) { ticking = true; requestAnimationFrame(frame); }
    }
    function onScroll() {
      schedule();
      dusts.forEach(function (d) { if (d) d.wake(); });
    }

    // --- pointer: magnetic buttons and tilting cards (fine pointers only) ---
    function pointerFx() {
      if (!fine.matches) return;
      qsa('[data-magnetic]').forEach(function (b) {
        var r = null;
        b.addEventListener('pointerenter', function () { r = b.getBoundingClientRect(); });
        b.addEventListener('pointermove', function (ev) {
          if (!r) return;
          var dx = ev.clientX - (r.left + r.width / 2), dy = ev.clientY - (r.top + r.height / 2);
          b.style.setProperty('--mx', (dx * 0.18).toFixed(1) + 'px');
          b.style.setProperty('--my', (dy * 0.28).toFixed(1) + 'px');
        });
        b.addEventListener('pointerleave', function () { r = null; b.style.setProperty('--mx', '0px'); b.style.setProperty('--my', '0px'); });
      });
      qsa('[data-tilt]').forEach(function (c) {
        var r = null, pending = null, max = c.hasAttribute('data-tilt-soft') ? 2.5 : 5;
        function apply() {
          var ev = pending; pending = null;
          if (!ev || !r) return;
          var x = (ev.clientX - r.left) / r.width, y = (ev.clientY - r.top) / r.height;
          c.style.setProperty('--ry', ((x - 0.5) * 2 * max).toFixed(2) + 'deg');
          c.style.setProperty('--rx', ((0.5 - y) * 2 * max).toFixed(2) + 'deg');
          c.style.setProperty('--sx', (x * 100).toFixed(1) + '%');
          c.style.setProperty('--sy', (y * 100).toFixed(1) + '%');
        }
        c.addEventListener('pointerenter', function () { r = c.getBoundingClientRect(); c.classList.add('is-hover'); });
        c.addEventListener('pointermove', function (ev) { if (!pending) requestAnimationFrame(apply); pending = ev; });
        c.addEventListener('pointerleave', function () {
          r = null; c.classList.remove('is-hover');
          c.style.setProperty('--rx', '0deg'); c.style.setProperty('--ry', '0deg');
        });
      });
    }

    window.addEventListener('scroll', onScroll, { passive: true });
    window.addEventListener('resize', measure);
    if ('ResizeObserver' in window) new ResizeObserver(measure).observe(document.body);
    pinHow.addEventListener('change', measure);
    pinFam.addEventListener('change', measure);
    // A visitor who switches reduced motion on mid-visit gets the static page at once.
    reduce.addEventListener('change', function (e) {
      if (!e.matches) return;
      stopped = true;
      root.classList.remove('motion');
      window.removeEventListener('scroll', onScroll);
      dusts.forEach(function (d) { if (d) d.stop(); });
      [nav, hero, steps, fam, dl, finale].concat(decos).forEach(function (n) {
        n.sfVars = {};
        ['--progress', '--hp', '--rel', '--p02', '--p02b', '--p02all', '--p03', '--pdl', '--p04'].forEach(function (k) { n.style.removeProperty(k); });
      });
      fcards.forEach(function (c) { c.style.transform = ''; c.style.opacity = ''; c.style.zIndex = ''; });
      qsa('.scard, .fcard').forEach(function (c) { c.classList.add('on'); });
    });

    hero.querySelector('.hero__title').classList.add('in');
    measure();
    pointerFx();
    // Fonts change line heights: measure again once they are in.
    if (document.fonts && document.fonts.ready) document.fonts.ready.then(measure);
  }

  loadRelease();
  probeDemo();
  setupFilm();
  // The connectors are drawn with or without motion; they follow every layout change.
  connectors();
  window.addEventListener('resize', connectors);
  if (document.fonts && document.fonts.ready) document.fonts.ready.then(connectors);
  if ('ResizeObserver' in window && el('steps3')) new ResizeObserver(connectors).observe(el('steps3'));
  startMotion();
})();

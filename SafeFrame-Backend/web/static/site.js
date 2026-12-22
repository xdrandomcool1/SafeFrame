/* SafeFrame landing page: the live release data, the film, and the page's moving parts.
   The page is complete without this file. Scroll and entrance motion runs only when the head
   script set `html.motion` (scripts on, no reduced-motion preference); what the visitor does with
   their own hand (the frame, the tiles, the two phones) works either way.
   Nothing loops: every canvas draws a frame only while something is changing and it is on screen. */
/* global window, document, fetch, Image, IntersectionObserver, ResizeObserver, requestAnimationFrame */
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
  // Relay 1.17.1: the film, right under the opening. Its captions are burned in, so it may start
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
    // The film is the second thing on the page: it waits until it is seen.
    var inView = !('IntersectionObserver' in window), waiting = false;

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
      waiting = false;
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
      new IntersectionObserver(function (e) {
        inView = e[0].intersectionRatio >= 0.25;
        if (inView && waiting) { waiting = false; start(false); return; }
        holdWhile(!inView);
      }, { threshold: [0, 0.25] }).observe(section);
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
        return lowBattery().then(function (low) { if (low) return; if (inView) start(false); else waiting = true; });
      })
      .catch(function () { section.hidden = true; });
  }
  // ================================================================ helpers
  var clamp = function (v, a, b) { a = a === undefined ? 0 : a; b = b === undefined ? 1 : b; return v < a ? a : v > b ? b : v; };
  var smooth = function (t) { t = clamp(t); return t * t * (3 - 2 * t); };
  var backOut = function (t) { t = clamp(t) - 1; return 1 + 2.7 * t * t * t + 1.7 * t * t; };
  // Write a custom property only when its value changed, so an idle frame touches no style.
  function put(node, name, value) {
    var v = Math.round(value * 1000) / 1000;
    var seen = node.sfVars || (node.sfVars = {});
    if (seen[name] === v) return;
    seen[name] = v;
    node.style.setProperty(name, String(v));
  }
  function rr(c, x, y, w, h, r) {
    r = Math.min(r, w / 2, h / 2);
    c.beginPath();
    c.moveTo(x + r, y);
    c.arcTo(x + w, y, x + w, y + h, r); c.arcTo(x + w, y + h, x, y + h, r);
    c.arcTo(x, y + h, x, y, r); c.arcTo(x, y, x + w, y, r);
    c.closePath();
  }
  // The four corners of a frame, in the page's bracket style.
  function brackets(c, x, y, w, h, len, r, color, width) {
    c.strokeStyle = color; c.lineWidth = width; c.lineCap = 'butt'; c.lineJoin = 'round';
    c.beginPath();
    c.moveTo(x, y + len); c.lineTo(x, y + r); c.arcTo(x, y, x + r, y, r); c.lineTo(x + len, y);
    c.moveTo(x + w - len, y); c.lineTo(x + w - r, y); c.arcTo(x + w, y, x + w, y + r, r); c.lineTo(x + w, y + len);
    c.moveTo(x + w, y + h - len); c.lineTo(x + w, y + h - r); c.arcTo(x + w, y + h, x + w - r, y + h, r); c.lineTo(x + w - len, y + h);
    c.moveTo(x + len, y + h); c.lineTo(x + r, y + h); c.arcTo(x, y + h, x, y + h - r, r); c.lineTo(x, y + h - len);
    c.stroke();
  }
  // The app's shield (the launcher icon's path, 624 x 704 around 512, 532), centred on x, y.
  function shield(c, x, y, h, color) {
    var k = h / 704;
    c.save(); c.translate(x - 512 * k, y - 529 * k); c.scale(k, k);
    c.beginPath(); c.moveTo(512, 196); c.bezierCurveTo(624, 250, 716, 268, 796, 272); c.lineTo(796, 516);
    c.bezierCurveTo(796, 690, 676, 800, 512, 862); c.bezierCurveTo(348, 800, 228, 690, 228, 516); c.lineTo(228, 272);
    c.bezierCurveTo(308, 268, 400, 250, 512, 196); c.closePath();
    c.fillStyle = color; c.fill(); c.restore();
  }
  // The protection plate: opaque black, landing from slightly above its size.
  function plate(c, x, y, w, h, r, t) {
    if (t <= 0) return;
    var s = 1 + (1 - backOut(t)) * 0.28;
    c.save();
    c.globalAlpha *= clamp(t * 4);
    c.translate(x + w / 2, y + h / 2); c.scale(s, s);
    c.fillStyle = '#000'; rr(c, -w / 2, -h / 2, w, h, r); c.fill();
    var m = Math.min(w, h);
    shield(c, 0, 0, m * 0.3, '#f1ede3');
    c.restore();
  }

  // ================================================================ the drawn pictures
  // Every picture on the wall is drawn here, in a 100-wide box of any height. S is the stand-in
  // for a sensitive picture: a plain terracotta card with a crossed-out eye, nothing else.
  var P = { night: '#18211b', cream: '#f1ede3', sand: '#e2d3ba', sage: '#a3b58f', moss: '#6b7f5b', deep: '#3c4c38', terra: '#c96f4f', brick: '#8f442f', sun: '#e8b872', sky: '#b9cbc6' };
  function disc(c, x, y, r, f) { c.fillStyle = f; c.beginPath(); c.arc(x, y, r, 0, 7); c.fill(); }
  function poly(c, pts, f) { c.fillStyle = f; c.beginPath(); pts.forEach(function (p, i) { if (i) c.lineTo(p[0], p[1]); else c.moveTo(p[0], p[1]); }); c.closePath(); c.fill(); }
  function hill(c, y, a, h, f) { c.fillStyle = f; c.beginPath(); c.moveTo(0, y); c.bezierCurveTo(30, y - a, 60, y + a, 100, y - a * 0.4); c.lineTo(100, h); c.lineTo(0, h); c.closePath(); c.fill(); }
  function fill(c, h, f) { c.fillStyle = f; c.fillRect(0, 0, 100, h); }
  var ART = [
    function sunset(c, h) { fill(c, h, P.sun); disc(c, 64, h * 0.42, 19, P.cream); hill(c, h * 0.6, 12, h, P.terra); hill(c, h * 0.78, -9, h, P.brick); },
    function hills(c, h) { fill(c, h, P.sky); disc(c, 26, h * 0.26, 9, P.cream); hill(c, h * 0.5, 14, h, P.sage); hill(c, h * 0.66, -12, h, P.moss); hill(c, h * 0.84, 8, h, P.deep); },
    function ball(c, h) { fill(c, h, P.moss); c.strokeStyle = P.cream; c.lineWidth = 2; c.strokeRect(-10, h * 0.16, 120, h); disc(c, 50, h * 0.56, 23, P.cream); c.save(); c.beginPath(); c.arc(50, h * 0.56, 23, 0, 7); c.clip(); for (var i = 0; i < 6; i++) { var a = i * 1.257 - 1.57, q = i === 5 ? 0 : 23; disc(c, 50 + Math.cos(a) * q, h * 0.56 + Math.sin(a) * q, 7.6, P.night); } c.restore(); },
    function moon(c, h) { fill(c, h, '#27352d'); disc(c, 58, h * 0.36, 20, P.cream); disc(c, 66, h * 0.32, 17, '#27352d'); [[18, 0.2], [30, 0.5], [84, 0.62], [14, 0.7], [80, 0.12]].forEach(function (s) { disc(c, s[0], h * s[1], 1.7, P.sun); }); hill(c, h * 0.86, 7, h, P.moss); },
    function book(c, h) { fill(c, h, P.terra); c.save(); c.translate(50, h * 0.5); c.rotate(-0.1); poly(c, [[-34, -22], [0, -16], [0, 25], [-34, 19]], P.cream); poly(c, [[34, -22], [0, -16], [0, 25], [34, 19]], P.sand); c.strokeStyle = P.brick; c.lineWidth = 1.7; for (var i = 0; i < 4; i++) { c.beginPath(); c.moveTo(-28, -12 + i * 7); c.lineTo(-7, -8.4 + i * 7); c.moveTo(28, -12 + i * 7); c.lineTo(7, -8.4 + i * 7); c.stroke(); } c.restore(); },
    function cactus(c, h) { fill(c, h, P.sand); disc(c, 74, h * 0.24, 10, P.terra); c.strokeStyle = P.deep; c.lineCap = 'round'; c.lineJoin = 'round'; c.lineWidth = 13; c.beginPath(); c.moveTo(48, h * 0.8); c.lineTo(48, h * 0.3); c.stroke(); c.lineWidth = 9; c.beginPath(); c.moveTo(48, h * 0.62); c.lineTo(27, h * 0.62); c.lineTo(27, h * 0.45); c.moveTo(48, h * 0.55); c.lineTo(69, h * 0.55); c.lineTo(69, h * 0.42); c.stroke(); c.fillStyle = P.brick; c.fillRect(30, h * 0.77, 36, h * 0.16); },
    function planet(c, h) { fill(c, h, P.night); c.save(); c.translate(50, h * 0.5); c.rotate(-0.4); disc(c, 0, 0, 22, P.sun); c.strokeStyle = P.sage; c.lineWidth = 4.5; c.beginPath(); c.ellipse(0, 0, 38, 10, 0, 0.12, 3.02); c.stroke(); c.restore(); disc(c, 18, h * 0.2, 2, P.cream); disc(c, 82, h * 0.82, 2, P.cream); disc(c, 84, h * 0.2, 4, P.terra); },
    function fish(c, h) { fill(c, h, '#7fa099'); c.fillStyle = P.terra; c.beginPath(); c.ellipse(46, h * 0.48, 25, 15, 0, 0, 7); c.fill(); poly(c, [[66, h * 0.48], [88, h * 0.48 - 15], [88, h * 0.48 + 15]], P.terra); disc(c, 33, h * 0.48 - 4, 3.4, P.cream); disc(c, 33, h * 0.48 - 4, 1.7, P.night); disc(c, 14, h * 0.26, 3, P.cream); disc(c, 20, h * 0.15, 2, P.cream); },
    function cube(c, h) { fill(c, h, P.cream); var y = h * 0.5; poly(c, [[50, y - 31], [79, y - 15], [50, y + 1], [21, y - 15]], P.sun); poly(c, [[21, y - 15], [50, y + 1], [50, y + 33], [21, y + 17]], P.terra); poly(c, [[79, y - 15], [50, y + 1], [50, y + 33], [79, y + 17]], P.moss); },
    function phones(c, h) { fill(c, h, P.sage); c.strokeStyle = P.night; c.lineWidth = 7; c.lineCap = 'round'; c.beginPath(); c.arc(50, h * 0.5, 27, 3.14, 0); c.stroke(); c.fillStyle = P.brick; rr(c, 16, h * 0.5 - 2, 16, 28, 7); c.fill(); rr(c, 68, h * 0.5 - 2, 16, 28, 7); c.fill(); }
  ];
  function SENS(c, h) {
    fill(c, h, P.terra); hill(c, h * 0.62, 15, h, '#b85e41');
    c.strokeStyle = P.cream; c.lineWidth = 3.6; c.lineCap = 'round'; c.lineJoin = 'round';
    var y = h * 0.5;
    c.beginPath(); c.moveTo(25, y); c.quadraticCurveTo(50, y - 29, 75, y); c.quadraticCurveTo(50, y + 29, 25, y); c.stroke();
    c.beginPath(); c.arc(50, y, 7, 0, 7); c.stroke();
    c.beginPath(); c.moveTo(31, y + 20); c.lineTo(69, y - 20); c.stroke();
  }
  function sprite(fn, w, h, k) {
    var s = document.createElement('canvas');
    s.width = Math.max(1, Math.round(w * k)); s.height = Math.max(1, Math.round(h * k));
    var c = s.getContext('2d');
    c.scale(s.width / 100, s.width / 100);
    fn(c, 100 * h / w);
    return s;
  }

  // Upright and narrow screens stack the words and the phone (the same query as in site.css).
  var STACKED = '(max-width: 860px), (max-aspect-ratio: 1/1)';

  // ================================================================ the opening
  function wall(motion) {
    var cv = el('wall'), lens = el('lens'), sect = el('vedelem'), copy = el('hero-copy'), say = el('lens-n');
    var c = cv.getContext('2d');
    if (!c) return null;
    var W = 0, H = 0, k = 1, tiles = [], cols = 0, cw = 0, gap = 12;
    var f = { x: 0, y: 0, w: 0, h: 0 }, to = { x: 0, y: 0 }, area = { x0: 0, x1: 0, y0: 0, y1: 0 };
    var scroll = 0, visible = true, raf = false, last = 0, count = -1, touched = false, script = null, dragging = false;
    var SHAPES = [1.25, 0.8, 1, 1.4, 0.72, 1.1];

    function build() {
      W = sect.clientWidth; H = sect.clientHeight;
      k = Math.min(window.devicePixelRatio || 1, 2);
      cv.width = Math.round(W * k); cv.height = Math.round(H * k);
      // The canvas keeps its own size, so a small height change never stretches the picture.
      cv.style.height = H + 'px';
      var wide = !window.matchMedia(STACKED).matches;
      var sr = sect.getBoundingClientRect(), cr = copy.getBoundingClientRect();
      var words = { right: cr.right - sr.left, top: cr.top - sr.top };
      // The frame takes the room the words leave: beside them, or between them and the header.
      f.h = wide ? Math.min(H * 0.7, 660) : clamp((words.top - 140) * 0.95, 150, 640);
      f.w = f.h * (wide ? 0.53 : 0.62);
      var room = wide ? W - words.right - 105 : W - 90;
      if (f.w > room) { f.w = room; f.h = f.w / (wide ? 0.53 : 0.62); }
      sect.style.setProperty('--ct', words.top.toFixed(0) + 'px');
      gap = wide ? 14 : 9;
      // the frame always spans about two columns of the wall, like a real feed
      cw = f.w / 1.72;
      cols = Math.ceil(W / (cw + gap)) + 1;
      tiles = [];
      var cache = {}, n = 0;
      for (var i = 0; i < cols; i++) {
        var y = -((i * 97) % 160) - H * 0.25, j = 0;
        while (y < H * 1.4) {
          var h = Math.round(cw * SHAPES[(i * 2 + j) % SHAPES.length]);
          var sens = (i * 2 + j) % 4 === 2;
          var a = sens ? 'S' : (n = (n + 3 + (i % 2)) % ART.length);
          var id = a + '/' + h;
          if (!cache[id]) cache[id] = sprite(sens ? SENS : ART[a], cw, h, k);
          tiles.push({ x: i * (cw + gap) - cw * 0.35, y: y, w: cw, h: h, img: cache[id], sens: sens, t: 0, col: i });
          y += h + gap; j++;
        }
      }
      area.x0 = wide ? words.right + 40 + f.w / 2 : f.w / 2 + 34;
      area.x1 = Math.max(area.x0, W - f.w / 2 - (wide ? 40 : 34));
      area.y0 = f.h / 2 + (wide ? 96 : 92);
      area.y1 = Math.max(area.y0, wide ? H - f.h / 2 - 84 : words.top - f.h / 2 - 44);
      lens.style.width = f.w + 'px'; lens.style.height = f.h + 'px';
    }
    function aim(x, y) { to.x = clamp(x, area.x0, area.x1); to.y = clamp(y, area.y0, area.y1); wake(); }
    function rest(u, v) { aim(area.x0 + (area.x1 - area.x0) * u, area.y0 + (area.y1 - area.y0) * v); }
    // The sensitive picture nearest to that spot: where the page itself takes the frame.
    function hunt(u, v) {
      var x = area.x0 + (area.x1 - area.x0) * u, y = area.y0 + (area.y1 - area.y0) * v, best = null, bd = 1e9;
      tiles.forEach(function (t) {
        if (!t.sens) return;
        var cx = t.x + t.w / 2, cy = top(t) + t.h / 2, d = Math.abs(cx - x) + Math.abs(cy - y);
        if (d < bd) { bd = d; best = [cx, cy]; }
      });
      if (best) aim(best[0], best[1]); else aim(x, y);
    }
    function top(t) { return t.y + scroll * (t.col % 2 ? -0.24 : 0.14); }

    function draw(now) {
      raf = false;
      if (!visible) { last = 0; return; }
      var dt = last ? Math.min(50, now - last) : 16;
      last = now;
      if (script) {
        // The page moves the frame itself once, through three stops, then hands it over.
        if (!script.t0) script.t0 = now;
        var s = now - script.t0;
        while (script.stops.length && s >= script.stops[0][0]) { var q = script.stops.shift(); hunt(q[1], q[2]); }
        if (!script.stops.length) script = null;
      }
      var e = motion ? 1 - Math.exp(-dt * (dragging ? 0.024 : 0.0085)) : 1;
      f.x += (to.x - f.x) * e; f.y += (to.y - f.y) * e;
      var busy = Math.abs(to.x - f.x) + Math.abs(to.y - f.y) > 0.3;
      if (!busy) { f.x = to.x; f.y = to.y; }
      var x = f.x - f.w / 2, y = f.y - f.h / 2, r = f.w * 0.13, i, t, ty, on = 0;

      c.setTransform(k, 0, 0, k, 0, 0);
      c.fillStyle = '#0e1310'; c.fillRect(0, 0, W, H);
      for (i = 0; i < tiles.length; i++) {
        t = tiles[i]; ty = top(t);
        if (ty > H || ty + t.h < 0) continue;
        c.save(); rr(c, t.x, ty, t.w, t.h, 14); c.clip(); c.drawImage(t.img, t.x, ty, t.w, t.h); c.restore();
      }
      c.fillStyle = 'rgba(14,19,16,0.73)'; c.fillRect(0, 0, W, H);

      // the phone: a black bezel, then its lit screen
      c.fillStyle = '#050605'; rr(c, x - 9, y - 9, f.w + 18, f.h + 18, r + 9); c.fill();
      c.save();
      rr(c, x, y, f.w, f.h, r); c.clip();
      c.fillStyle = '#f4efe4'; c.fillRect(x, y, f.w, f.h);
      for (i = 0; i < tiles.length; i++) {
        t = tiles[i]; ty = top(t);
        var ix = Math.min(t.x + t.w, x + f.w) - Math.max(t.x, x), iy = Math.min(ty + t.h, y + f.h) - Math.max(ty, y);
        var share = ix > 0 && iy > 0 ? (ix * iy) / (t.w * t.h) : 0;
        if (t.sens) {
          var want = share > 0.14 ? 1 : 0;
          if (want) on++;
          if (t.t !== want) {
            t.t = motion ? clamp(t.t + (want ? dt / 380 : -dt / 200)) : want;
            if (t.t !== want) busy = true;
          }
        }
        if (!share) continue;
        c.save(); rr(c, t.x, ty, t.w, t.h, 14); c.clip(); c.drawImage(t.img, t.x, ty, t.w, t.h); c.restore();
        if (t.sens) {
          var d = clamp(t.t / 0.35);
          if (d < 1 && t.t > 0) brackets(c, t.x + 6 - (1 - d) * 16, ty + 6 - (1 - d) * 16, t.w - 12 + (1 - d) * 32, t.h - 12 + (1 - d) * 32, 20, 8, '#fff', 4);
          plate(c, t.x - 3, ty - 3, t.w + 6, t.h + 6, 16, (t.t - 0.35) / 0.65);
        }
      }
      c.restore();
      brackets(c, x - 25, y - 25, f.w + 50, f.h + 50, Math.min(54, f.w * 0.24), r + 14, '#e2d3ba', 5);

      lens.style.transform = 'translate(' + x.toFixed(1) + 'px,' + y.toFixed(1) + 'px)';
      if (on !== count) { count = on; say.textContent = on ? on + ' kép letakarva' : 'Nincs mit takarni'; }
      if (busy || script) wake(); else last = 0;
    }
    function wake() { if (!raf) { raf = true; requestAnimationFrame(draw); } }

    function local(ev) { var b = sect.getBoundingClientRect(); return { x: ev.clientX - b.left, y: ev.clientY - b.top }; }
    function take() { if (!touched) { touched = true; el('lens-hint').hidden = true; } script = null; }
    // A mouse carries the frame along; a finger drags it (sideways first, so the page still scrolls).
    sect.addEventListener('pointermove', function (ev) {
      if (ev.pointerType !== 'mouse') return;
      var p = local(ev); take(); aim(p.x, p.y);
    });
    var grab = null;
    lens.addEventListener('pointerdown', function (ev) {
      if (ev.pointerType === 'mouse') return;
      var p = local(ev); grab = { dx: f.x - p.x, dy: f.y - p.y }; dragging = true;
      lens.setPointerCapture(ev.pointerId);
    });
    lens.addEventListener('pointermove', function (ev) {
      if (!grab) return;
      var p = local(ev); take(); aim(p.x + grab.dx, p.y + grab.dy);
    });
    ['pointerup', 'pointercancel'].forEach(function (n) { lens.addEventListener(n, function () { grab = null; dragging = false; }); });
    lens.addEventListener('keydown', function (ev) {
      var d = { ArrowLeft: [-1, 0], ArrowRight: [1, 0], ArrowUp: [0, -1], ArrowDown: [0, 1] }[ev.key];
      if (!d) return;
      ev.preventDefault(); take(); aim(to.x + d[0] * 60, to.y + d[1] * 60);
    });

    lens.hidden = false; el('lens-hint').hidden = false;
    build();
    if (motion) {
      rest(1, 0); f.x = W + f.w; f.y = to.y;
      script = { t0: 0, stops: [[0, 0.75, 0.15], [1500, 0.2, 0.9], [2900, 1, 0.6], [4300, 0.55, 0.4]] };
    } else { hunt(0.6, 0.5); f.x = to.x; f.y = to.y; }
    wake();
    new IntersectionObserver(function (e) { visible = e[0].isIntersecting; if (visible) wake(); }).observe(sect);
    var w0 = W, h0 = H, ch0 = copy.offsetHeight, cw0 = copy.offsetWidth;
    function refit() {
      // A phone's address bar changes the height a little on every scroll: not worth a rebuild.
      var tall = Math.abs(sect.clientHeight - h0), slack = window.matchMedia('(pointer: coarse)').matches ? 90 : 1;
      if (sect.clientWidth === w0 && tall < slack && copy.offsetHeight === ch0 && copy.offsetWidth === cw0) return;
      w0 = sect.clientWidth; h0 = sect.clientHeight; ch0 = copy.offsetHeight; cw0 = copy.offsetWidth;
      build();
      if (script) { aim(to.x, to.y); return; }
      // Straight to the new place: a slow glide would cross the words.
      hunt(0.6, 0.5); f.x = to.x; f.y = to.y;
    }
    window.addEventListener('resize', refit);
    if ('ResizeObserver' in window) { var ro = new ResizeObserver(refit); ro.observe(sect); ro.observe(copy); }
    return { scroll: function (v) { if (visible && scroll !== v) { scroll = v; wake(); } } };
  }

  // ================================================================ the journey of a picture
  function journey(motion) {
    var sect = el('hogyan'), stage = el('trip-stage'), cv = el('trip'), c = cv.getContext('2d');
    var pin = sect.querySelector('.trip__sticky'), steps = qsa('.step', sect), bars = qsa('.trip__bar i', sect);
    if (!c) return null;
    var W = 0, H = 0, k = 1, shot = null, cells = [], g = { top: 0, h: 1 }, p = motion ? 0 : 0.5, raf = false, now = -1;
    var photo = new Image();
    // Too low a screen (a phone on its side) gets the plain list instead of the pinned stage.
    var roomy = window.matchMedia('(min-height: 560px)'), pinned = false;
    function setPin() {
      pinned = motion && roomy.matches;
      sect.classList.toggle('pinned', pinned);
      if (!pinned) p = 0.5;
    }
    setPin();

    function feed(c2, w, h) {
      c2.fillStyle = '#f4efe4'; c2.fillRect(0, 0, w, h);
      var m = w * 0.06, iw = w - 2 * m, a = h * 0.36, y = h * 0.075;
      c2.save(); rr(c2, m, y, iw, a, m); c2.clip();
      if (photo.complete && photo.naturalWidth) {
        var s = a / photo.naturalHeight; c2.drawImage(photo, m - (photo.naturalWidth * s - iw) * 0.8, y, photo.naturalWidth * s, a);
      } else { c2.fillStyle = P.moss; c2.fillRect(m, y, iw, a); }
      c2.restore();
      var b = box(w, h);
      c2.save(); rr(c2, b.x, b.y, b.w, b.h, m); c2.clip(); c2.translate(b.x, b.y); c2.scale(b.w / 100, b.w / 100); SENS(c2, 100 * b.h / b.w); c2.restore();
      c2.fillStyle = 'rgba(24,33,27,0.18)';
      [[h * 0.455, 0.52], [h * 0.485, 0.34], [h * 0.905, 0.6], [h * 0.935, 0.42]].forEach(function (l) { rr(c2, m, l[0], iw * l[1], h * 0.014, 9); c2.fill(); });
    }
    function box(w, h) { var m = w * 0.06; return { x: m, y: h * 0.53, w: w - 2 * m, h: h * 0.35 }; }
    function build() {
      setPin();
      W = cv.clientWidth; H = cv.clientHeight;
      if (!W) return;
      k = Math.min(window.devicePixelRatio || 1, 2) * 1.25; // the phone is drawn enlarged
      cv.width = Math.round(W * k); cv.height = Math.round(H * k);
      shot = document.createElement('canvas'); shot.width = cv.width; shot.height = cv.height;
      var s = shot.getContext('2d'); s.scale(k, k); feed(s, W, H);
      cells = [];
      for (var y = 0; y < 20; y++) for (var x = 0; x < 10; x++) {
        var n = Math.sin(x * 12.9898 + y * 78.233) * 43758.5453; n -= Math.floor(n);
        cells.push([x, y, n]);
      }
      var r = pin.getBoundingClientRect(); g.top = r.top + window.scrollY; g.h = r.height;
      now = -1; wake();
    }
    function draw() {
      raf = false;
      if (!shot || now === p) return;
      now = p;
      var q = p * 4, b = box(W, H), i;
      c.setTransform(k, 0, 0, k, 0, 0);
      c.drawImage(shot, 0, 0, W, H);
      // 1. looks: squares light up one after another, a line passes, the frame closes on the find
      if (q < 1.15) {
        var a = clamp((q - 0.08) / 0.62);
        if (a > 0 && a < 1) {
          for (i = 0; i < 8; i++) {
            var d = Math.abs(a * 8.6 - i - 0.5);
            if (d > 1.2) continue;
            c.fillStyle = 'rgba(163,181,143,' + (0.5 * (1 - d / 1.2)).toFixed(3) + ')';
            c.fillRect((i % 2) * W / 2, Math.floor(i / 2) * H / 4, W / 2, H / 4);
          }
          c.fillStyle = '#c96f4f'; c.fillRect(0, a * H - 2, W, 4);
        }
        var l = smooth((q - 0.62) / 0.25);
        if (l > 0) { var o = (1 - l) * W * 0.3 + 3; c.globalAlpha = l; brackets(c, b.x - o, b.y - o, b.w + 2 * o, b.h + 2 * o, W * 0.14, W * 0.07, '#fff', 5); c.globalAlpha = 1; }
      }
      // 2. covers
      plate(c, b.x - 4, b.y - 4, b.w + 8, b.h + 8, W * 0.07, (q - 1.1) / 0.32);
      // 3. forgets: the analysed copy lifts off the screen and falls apart inside the phone
      if (q > 2.05 && q < 3) {
        var up = smooth((q - 2.05) / 0.16), z = 1 - up * 0.16;
        c.fillStyle = 'rgba(14,19,16,' + (0.72 * up * (1 - smooth((q - 2.78) / 0.2))).toFixed(3) + ')'; c.fillRect(0, 0, W, H);
        c.save(); c.translate(W / 2, H / 2); c.scale(z, z); c.translate(-W / 2, -H / 2);
        var cwid = W / 10, chei = H / 20;
        for (i = 0; i < cells.length; i++) {
          var e = cells[i], u = clamp((q - 2.26 - (1 - e[1] / 20) * 0.22 - e[2] * 0.12) / 0.26);
          if (u >= 1) continue;
          var sz = 1 - u, dx = (e[2] - 0.5) * u * W * 0.3, dy = u * u * H * 0.42;
          c.globalAlpha = 1 - u * u;
          c.drawImage(shot, e[0] * cwid * k, e[1] * chei * k, cwid * k, chei * k, e[0] * cwid + dx + cwid * u / 2, e[1] * chei + dy + chei * u / 2, cwid * sz + 0.4, chei * sz + 0.4);
        }
        c.restore(); c.globalAlpha = 1;
      }
    }
    function wake() { if (!raf) { raf = true; requestAnimationFrame(draw); } }
    photo.onload = build;
    photo.src = '/static/img/feed1.webp';
    build();
    if (document.fonts && document.fonts.ready) document.fonts.ready.then(build);
    return {
      measure: build,
      scroll: function (sy, vh) {
        if (!pinned) return;
        var v = clamp((sy - g.top) / Math.max(1, g.h - vh));
        if (sy + vh < g.top || sy > g.top + g.h) { if (p === v) return; }
        p = v;
        var q = p * 4, at = Math.min(3, Math.floor(q));
        if (sect.getAttribute('data-step') !== String(at)) sect.setAttribute('data-step', String(at));
        steps.forEach(function (s, i) { s.classList.toggle('on', i === at); s.classList.toggle('past', i < at); });
        bars.forEach(function (b, i) { put(b, '--f', clamp(q - i)); });
        put(stage, '--s4', smooth((q - 3) / 0.34));
        put(stage, '--s5', clamp((q - 3.3) / 0.1));
        put(stage, '--s6', smooth((q - 3.4) / 0.34));
        wake();
      }
    };
  }

  // ================================================================ the tiles that work
  function say(min) { var h = Math.floor(min / 60), m = min % 60; return (h ? h + ' óra' : '') + (h && m ? ' ' : '') + (m ? m + ' p' : ''); }
  function press(list, on) { list.forEach(function (b) { b.setAttribute('aria-pressed', String(b === on)); }); }
  function kit() {
    // the daily limit
    var range = el('limit'), out = el('limit-out'), arc = el('dial-arc'), week = el('day-week'), end = el('day-end');
    var values = { week: 180, end: 240 }, day = 'week';
    function show() {
      var v = Number(range.value); values[day] = v;
      out.textContent = say(v); range.setAttribute('aria-valuetext', say(v));
      arc.style.strokeDasharray = v + ' 360';
    }
    range.addEventListener('input', show);
    [[week, 'week'], [end, 'end']].forEach(function (d) {
      d[0].addEventListener('click', function () { day = d[1]; press([week, end], d[0]); range.value = String(values[day]); show(); });
    });
    show();

    // the keyboard: the app's own two sentences (strings.xml, nudge_bullying / nudge_personal)
    var MSG = {
      bully: ['Olyan béna vagy, hagyj békén', 'Biztos elküldöd? Így hangzik annak, aki megkapja.'],
      personal: ['A címem: Minta utca 12.', 'Ezt csak olyannak add meg, akit a valóságban is ismersz'],
      ok: ['Persze, ott leszek!', '']
    };
    var picks = qsa('.chat__pick button'), text = el('chat-text'), nudge = el('chat-nudge'), log = el('chat-log');
    function pick(b) {
      var m = MSG[b.getAttribute('data-kind')], sent = log.querySelector('.bub--me');
      press(picks, b);
      if (sent) sent.remove();
      nudge.classList.remove('pop');
      nudge.textContent = m[1];
      if (m[1]) { text.textContent = m[0]; void nudge.offsetWidth; nudge.classList.add('pop'); return; }
      text.textContent = 'Üzenet';
      var s = document.createElement('span'); s.className = 'bub bub--me'; s.textContent = m[0]; log.appendChild(s);
    }
    picks.forEach(function (b) { b.addEventListener('click', function () { pick(b); }); });
    pick(picks[0]);

    // SOS: like the app, it asks once more before anything goes out
    var sos = el('sos'), sosBtn = el('sos-btn'), sosSay = el('sos-say'), back = 0;
    sosBtn.addEventListener('click', function () {
      var s = (Number(sos.getAttribute('data-state')) + 1) % 3;
      sos.setAttribute('data-state', String(s));
      sosBtn.textContent = ['SOS', 'Biztos?', 'Elküldve'][s];
      sosSay.textContent = ['Koppints rá', 'Még egyszer rákérdez, nehogy véletlen legyen', 'A szülők értesítést kaptak. (Ez itt csak minta.)'][s];
      window.clearTimeout(back);
      if (s) back = window.setTimeout(function () { sos.setAttribute('data-state', '0'); sosBtn.textContent = 'SOS'; sosSay.textContent = 'Koppints rá'; }, 7000);
    });

    // the PIN pad: nothing is kept, only how many keys were pressed
    var dots = qsa('#pin-dots i'), n = 0;
    qsa('#pin button').forEach(function (b) {
      b.addEventListener('click', function () {
        if (n >= dots.length) n = 0;
        n++;
        dots.forEach(function (d, i) { d.classList.toggle('on', i < n); });
      });
    });

    qsa('#apps button').forEach(function (b) {
      b.addEventListener('click', function () { b.setAttribute('aria-checked', String(b.getAttribute('aria-checked') !== 'true')); });
    });

    // An illustration of what the relay sees, not the real cipher: the text itself stays here.
    var input = el('e2e-in'), mid = el('e2e-mid'), plain = el('e2e-out'), ABC = 'ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz0123456789+/';
    input.addEventListener('input', function () {
      var s = '', len = input.value ? 24 : 0;
      for (var i = 0; i < len; i++) s += ABC.charAt(Math.floor(Math.random() * ABC.length));
      mid.textContent = s; plain.textContent = input.value;
    });
  }

  // ================================================================ two phones, one decision
  function duo(motion) {
    var yes = el('duo-yes'), no = el('duo-no'), again = el('duo-again'), row = yes.parentElement;
    var min = el('duo-min'), arc = el('duo-arc'), kid = el('duo-kid'), ask = el('duo-ask'), sub = el('duo-sub');
    var shown = 96, run = 0;
    function count(to) {
      var from = shown, id = ++run, t0 = 0;
      arc.style.strokeDasharray = (to / 180 * 100).toFixed(1) + ' 100';
      if (!motion) { shown = to; min.textContent = String(to); return; }
      requestAnimationFrame(function step(t) {
        if (id !== run) return;
        if (!t0) t0 = t;
        var u = clamp((t - t0) / 900);
        shown = Math.round(from + (to - from) * smooth(u)); min.textContent = String(shown);
        if (u < 1) requestAnimationFrame(step);
      });
    }
    function set(state) {
      row.hidden = state !== 'ask'; again.hidden = state === 'ask'; sub.hidden = state !== 'ask';
      ask.textContent = state === 'ask' ? 'Bence +25 percet kér' : state === 'yes' ? 'Bence megkapta: +25 perc' : 'Most nem kapott több időt';
      kid.textContent = state === 'ask' ? 'Kérésed elküldve: 25 perc' : state === 'yes' ? 'Megkaptad: +25 perc' : 'A szülőd most nem adott több időt';
      count(state === 'yes' ? 121 : 96);
    }
    yes.addEventListener('click', function () { set('yes'); again.focus({ preventScroll: true }); });
    no.addEventListener('click', function () { set('no'); again.focus({ preventScroll: true }); });
    again.addEventListener('click', function () { set('ask'); yes.focus({ preventScroll: true }); });
  }

  // ================================================================ scroll
  function start() {
    var root = document.documentElement, motion = root.classList.contains('motion');
    var hero = wall(motion), trip = journey(motion);
    kit(); duo(motion);
    var nav = el('nav'), themed = qsa('main > section, footer'), pair = el('dontes'), end = el('vege');
    var words = qsa('.never__list .big'), covers = words.map(function (w) { return w.querySelector('i'); });
    var geo = {}, ticking = false;
    function box(n) { var r = n.getBoundingClientRect(); return { top: r.top + window.scrollY, h: r.height }; }
    function measure() {
      geo.vh = window.innerHeight;
      geo.themed = themed.map(function (n) { return { b: box(n), t: n.getAttribute('data-theme') }; });
      geo.pair = box(pair); geo.end = box(end); geo.words = words.map(box);
      schedule();
    }
    function frame() {
      ticking = false;
      var sy = window.scrollY, vh = geo.vh, theme = 'dark';
      nav.classList.toggle('is-scrolled', sy > 12);
      geo.themed.forEach(function (s) { if (s.b.h && sy + 36 >= s.b.top && sy + 36 < s.b.top + s.b.h) theme = s.t; });
      if (nav.getAttribute('data-theme') !== theme) nav.setAttribute('data-theme', theme);
      if (trip) trip.scroll(sy, vh);
      if (!motion) return;
      if (hero) hero.scroll(sy);
      put(pair, '--in', 1 - Math.pow(1 - clamp((sy + vh - geo.pair.top) / (vh * 0.95)), 3));
      covers.forEach(function (i, n) { put(i, '--c', smooth((sy + vh * 0.72 - geo.words[n].top) / (vh * 0.3))); });
      put(end, '--p', smooth((sy + vh - geo.end.top) / Math.max(1, geo.end.h)));
    }
    function schedule() { if (!ticking) { ticking = true; requestAnimationFrame(frame); } }

    var io = new IntersectionObserver(function (es) {
      es.forEach(function (e) { if (e.isIntersecting) { e.target.classList.add('in'); io.unobserve(e.target); } });
    }, { threshold: 0.6 });
    qsa('.snap').forEach(function (n) { io.observe(n); });

    window.addEventListener('scroll', schedule, { passive: true });
    window.addEventListener('resize', function () { if (trip) trip.measure(); measure(); });
    if ('ResizeObserver' in window) new ResizeObserver(function () { if (trip) trip.measure(); measure(); }).observe(document.body);
    // A visitor who switches reduced motion on mid-visit gets the still page.
    var reduce = window.matchMedia('(prefers-reduced-motion: reduce)');
    if (reduce.addEventListener) reduce.addEventListener('change', function (e) { if (e.matches) window.location.reload(); });
    measure();
  }

  loadRelease();
  probeDemo();
  setupFilm();
  if ('IntersectionObserver' in window) start();
})();

/* SafeFrame telemetry page (relay 1.12.0). The operator logs in with a password; the relay answers
   with a signed, HttpOnly session cookie (scoped to /telemetria), so the password never lives in the
   browser and never rides on every request. The page then reads GET /telemetria/api/summary with
   that cookie and draws it. Every string from the data (app package names, phone types) comes from
   phones and is put on the page with textContent only. */
/* global document, location, fetch, setInterval, clearInterval, Option */
(function () {
  'use strict';

  var AUTO_MS = 30000;
  var state = { days: 1, app: '', timer: 0, loading: false, data: null, loggedIn: false };

  var CLASS_HU = [
    'Női nemi szerv, fedett', 'Női arc', 'Fenék, fedetlen', 'Női mell, fedetlen',
    'Női nemi szerv, fedetlen', 'Férfi mellkas', 'Végbélnyílás, fedetlen', 'Lábfej, fedetlen',
    'Has, fedett', 'Lábfej, fedett', 'Hónalj, fedett', 'Hónalj, fedetlen',
    'Férfi arc', 'Has, fedetlen', 'Férfi nemi szerv, fedetlen', 'Végbélnyílás, fedett',
    'Női mell, fedett', 'Fenék, fedett'
  ];
  var WHY = [
    ['below', 'küszöb alatt', 'a pontszám az osztály küszöbe alatt maradt (2.5.0 előtti appnál minden kihagyás ide esik)'],
    ['skin', 'kevés bőr', 'bőrszűrő: kevés bőrszínű minta a dobozban'],
    ['size', 'kicsi doboz', 'méretszabály: kis dobozhoz magasabb pontszám kell'],
    ['wait', 'megerősítésre vár', 'gyenge találat, az előző képkockán nem volt ott'],
    ['shape', 'vonal alakú', 'nagyon hosszú, vékony doboz (szövegsor, sáv)'],
    ['huge', 'túl nagy doboz', 'a képernyő túl nagy részét fedné (detektorhiba)'],
    ['aspect', 'túl széles', 'osztályonkénti oldalarány-korlát'],
    ['flat', 'sík felület', 'bőrszínű, de teljesen sík (pl. nyomott póló), és kicsi'],
    ['edge', 'tele élekkel', 'kis doboz tele élekkel: szöveg, ikon, kezelőelem'],
    ['chrome', 'sávban van', 'az állapotsorban, navigációs vagy fülsávban'],
    ['scale', 'csak nagyítva', 'csak a kis négyzet látta, a nagy négyzet ugyanott semmit (4.3.5+)']
  ];
  var ERRORS = {
    unauthorized: 'Hibás jelszó.',
    too_many_attempts: 'Túl sok hibás próbálkozás. Várj negyed órát.',
    rate_limited: 'Túl sok kérés. Várj egy percet.',
    admin_disabled: 'A szerveren nincs beállítva telemetria-jelszó, az oldal ki van kapcsolva.',
    detections_disabled: 'A szerveren nincs bekapcsolva a detekciós napló (SAFEFRAME_DETECTIONS_DIR).',
    https_required: 'Csak HTTPS-en működik.',
    not_found: 'Ezen a címen nincs telemetria.',
    network: 'A szerver nem érhető el.',
    invalid_request: 'Érvénytelen szűrő.'
  };

  function el(id) { return document.getElementById(id); }
  function h(tag, cls, text) {
    var n = document.createElement(tag);
    if (cls) n.className = cls;
    if (text !== undefined && text !== null) n.textContent = String(text);
    return n;
  }
  function clear(n) { while (n.firstChild) n.removeChild(n.firstChild); }
  function fmt(n) { return n === null || n === undefined ? '—' : Number(n).toLocaleString('hu-HU'); }
  function fmt2(n) { return n === null || n === undefined ? '—' : Number(n).toFixed(2); }
  function pct(part, whole) { return whole > 0 ? Math.round((part / whole) * 1000) / 10 + '%' : '—'; }
  function explain(code) { return ERRORS[code] || ('Hiba: ' + code); }
  function msg(id, kind, text) { var m = el(id); m.className = 'msg' + (kind ? ' ' + kind : ''); m.textContent = text || ''; }

  function ago(ms, now) {
    var s = Math.max(0, Math.round((now - ms) / 1000));
    if (s < 60) return s + ' mp-e';
    var m = Math.round(s / 60);
    if (m < 60) return m + ' perce';
    var hrs = Math.round(m / 60);
    if (hrs < 48) return hrs + ' órája';
    return Math.round(hrs / 24) + ' napja';
  }
  function when(ms) {
    var d = new Date(ms);
    return d.toLocaleString('hu-HU', { month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit' });
  }

  /* The password goes only to this origin, and never over plain HTTP outside the host itself. */
  function transportOk() {
    if (location.protocol === 'https:') return true;
    var host = location.hostname;
    return host === 'localhost' || host === '[::1]' || /^127\./.test(host) || /^10\./.test(host) ||
      /^192\.168\./.test(host) || /^172\.(1[6-9]|2\d|3[01])\./.test(host);
  }

  /* Same-origin fetch: the session cookie travels, nothing else. */
  function request(path, opts) {
    var init = {
      method: (opts && opts.method) || 'GET',
      credentials: 'same-origin',
      cache: 'no-store',
      referrerPolicy: 'no-referrer'
    };
    if (opts && opts.body !== undefined) {
      init.headers = { 'content-type': 'application/json' };
      init.body = JSON.stringify(opts.body);
    }
    return fetch(path, init).then(function (r) {
      return r.json().catch(function () { return {}; }).then(function (body) {
        if (!r.ok) {
          var e = new Error(body.error || ('http_' + r.status));
          e.status = r.status;
          throw e;
        }
        return body;
      });
    }, function () { throw new Error('network'); });
  }

  function query() {
    var q = '?days=' + state.days;
    if (state.app) q += '&app=' + encodeURIComponent(state.app);
    return '/telemetria/api/summary' + q;
  }

  /* `quiet` = a startup probe with no session yet: a refusal just shows the form, no error text. */
  function load(first, quiet) {
    if (state.loading) return Promise.resolve();
    state.loading = true;
    el('refresh').disabled = true;
    return request(query()).then(function (data) {
      state.data = data;
      msg('data-msg', '', '');
      render(data);
    }, function (e) {
      if (e.message === 'unauthorized' || e.message === 'too_many_attempts') {
        logout(quiet ? '' : explain(e.message));
        if (first) throw e;
        return;
      }
      if (first && e.message !== 'detections_disabled') throw e;
      msg('data-msg', 'err', explain(e.message));
    }).then(function () {
      state.loading = false;
      el('refresh').disabled = false;
    }, function (e) {
      state.loading = false;
      el('refresh').disabled = false;
      throw e;
    });
  }

  function schedule() {
    clearInterval(state.timer);
    state.timer = 0;
    if (!state.loggedIn || !el('auto').checked) return;
    state.timer = setInterval(function () {
      if (document.visibilityState === 'visible') load(false);
    }, AUTO_MS);
  }

  /* Ask the server for a session, then show the data. The password is used once and dropped. */
  function enter(password) {
    return request('/telemetria/api/login', { method: 'POST', body: { password: password } })
      .then(function () { return load(true); })
      .then(function () {
        state.loggedIn = true;
        el('login-view').classList.add('hidden');
        el('app').classList.remove('hidden');
        el('logout').classList.remove('hidden');
        el('password').value = '';
        schedule();
      }, function (e) {
        state.loggedIn = false;
        throw e;
      });
  }

  function logout(reason) {
    state.loggedIn = false;
    state.data = null;
    clearInterval(state.timer);
    // Best effort: clear the cookie on the server too, then show the form again.
    request('/telemetria/api/logout', { method: 'POST' }).catch(function () {});
    el('app').classList.add('hidden');
    el('logout').classList.add('hidden');
    el('login-view').classList.remove('hidden');
    el('password').value = '';
    msg('login-msg', reason ? 'err' : '', reason || '');
  }

  /* ---------- rendering ---------- */

  function render(d) {
    renderFresh(d);
    renderApps(d);
    renderTiles(d);
    renderDays(d);
    renderClasses(d);
    renderWhy(d);
    renderPhones(d);
    renderAppTable(d);
    el('generated').textContent = 'Lekérve: ' + new Date(d.generatedAt).toLocaleString('hu-HU') + ' (szerveridő).';
    var main = el('app');
    main.classList.remove('fade');
    void main.offsetWidth;
    main.classList.add('fade');
  }

  function renderFresh(d) {
    var dot = el('fresh-dot');
    var title = el('fresh-title');
    var detail = el('fresh-detail');
    if (d.lastUpload === null) {
      dot.className = 'dot';
      title.textContent = 'Nem érkezett feltöltés.';
      detail.textContent = 'Az elmúlt két napban és a választott időszakban egy telefon sem küldött naplót. ' +
        'A szülői nézetben: Beállítások → Védelem → „Debug: detekciók küldése”.';
      return;
    }
    var age = d.generatedAt - d.lastUpload;
    dot.className = 'dot ' + (age < 2 * 60000 ? 'live' : age < 60 * 60000 ? 'recent' : 'stale');
    title.textContent = age < 2 * 60000 ? 'Most is jön adat.' : 'Utolsó feltöltés ' + ago(d.lastUpload, d.generatedAt) + '.';
    detail.textContent = when(d.lastUpload) + '. A telefon 30 másodpercenként küld, amíg a napló be van kapcsolva.';
  }

  function renderApps(d) {
    var sel = el('app-filter');
    var keep = state.app;
    clear(sel);
    sel.appendChild(new Option('Minden app', ''));
    var list = d.apps.slice();
    if (keep && list.indexOf(keep) < 0) list.unshift(keep);
    list.forEach(function (a) { sel.appendChild(new Option(a === '(unknown)' ? 'ismeretlen app' : a, a)); });
    sel.value = keep;
  }

  function tile(parent, n, label, extra) {
    var t = h('div', 'tile');
    t.appendChild(h('div', 'n', n));
    t.appendChild(h('div', 'l', label));
    if (extra) t.appendChild(h('div', 'x', extra));
    parent.appendChild(t);
  }

  function renderTiles(d) {
    var box = el('tiles');
    clear(box);
    var t = d.totals;
    tile(box, fmt(t.phones), 'Telefon', 'az időszakban');
    tile(box, fmt(t.frames), 'Elemzett képkocka');
    tile(box, fmt(t.detections), 'Detekció', fmt(t.repeats) + ' ismétlés nem számolva');
    tile(box, fmt(t.masked), 'Letakarva', pct(t.masked, t.detections) + ' a detekciókból');
    tile(box, t.frames > 0 ? fmt2((t.detections / t.frames) * 100) : '—', 'Detekció / 100 kocka');
  }

  function empty(parent, text) { parent.appendChild(h('div', 'empty', text)); }
  function nothing() {
    return state.app
      ? 'Ebben az időszakban ehhez az apphoz nincs adat.'
      : 'Ebben az időszakban nem érkezett adat.';
  }

  function bar(parent, cls, value, max) {
    var tr = h('div', 'track');
    var i = h('i', cls);
    i.style.width = (max > 0 ? Math.max(value > 0 ? 1.5 : 0, (value / max) * 100) : 0) + '%';
    tr.appendChild(i);
    parent.appendChild(tr);
  }

  function renderDays(d) {
    var box = el('days');
    clear(box);
    if (!d.byDay.length) return empty(box, nothing());
    var legend = h('div', 'legend');
    [['', 'képkocka', 'var(--sage)'], ['', 'detekció', 'var(--sand)'], ['', 'letakarva', 'var(--terra)']].forEach(function (x) {
      var s = h('span', null, x[1]);
      var i = h('i');
      i.style.background = x[2];
      s.insertBefore(i, s.firstChild);
      legend.appendChild(s);
    });
    box.appendChild(legend);
    var rows = h('div', 'rows');
    var maxF = Math.max.apply(null, d.byDay.map(function (x) { return x.frames; }));
    var maxD = Math.max.apply(null, d.byDay.map(function (x) { return x.detections; }));
    d.byDay.forEach(function (x) {
      var r = h('div', 'row');
      r.appendChild(h('span', 'k', x.day));
      var bars = h('div');
      bars.style.display = 'grid';
      bars.style.gap = '3px';
      bar(bars, '', x.frames, maxF);
      bar(bars, 'det', x.detections, maxD);
      bar(bars, 'mask', x.masked, maxD);
      r.appendChild(bars);
      var v = h('span', 'v');
      v.appendChild(document.createTextNode(fmt(x.frames) + ' '));
      v.appendChild(h('small', null, 'kocka'));
      v.appendChild(document.createElement('br'));
      v.appendChild(document.createTextNode(fmt(x.detections) + ' / ' + fmt(x.masked) + ' '));
      v.appendChild(h('small', null, 'det. / takart'));
      r.appendChild(v);
      rows.appendChild(r);
    });
    box.appendChild(rows);
  }

  function cell(tr, text, cls, tag) {
    var c = h(tag || 'td', cls, text);
    tr.appendChild(c);
    return c;
  }

  function classCell(tr, c) {
    var td = h('td');
    td.appendChild(document.createTextNode(CLASS_HU[c.cls] || c.name));
    td.appendChild(h('span', 'code', c.name));
    td.title = c.name;
    tr.appendChild(td);
  }

  function renderClasses(d) {
    var table = el('classes');
    var hist = el('hist');
    clear(table);
    clear(hist);
    table.parentNode.classList.toggle('hidden', !d.byClass.length);
    if (!d.byClass.length) return empty(hist, state.app || d.totals.frames ? 'Ebben az időszakban nem volt detekció.' : nothing());
    var head = h('tr');
    ['Osztály', 'Küszöb', 'Db', 'Takart', 'Medián', 'Max', 'Méret', 'Bőr'].forEach(function (t) { cell(head, t, null, 'th'); });
    d.thresholds.forEach(function (t) { cell(head, '≥' + t, null, 'th'); });
    var thead = h('thead');
    thead.appendChild(head);
    table.appendChild(thead);
    var body = h('tbody');
    d.byClass.forEach(function (c) {
      var tr = h('tr');
      classCell(tr, c);
      cell(tr, c.appThreshold === null ? 'nem takar' : fmt2(c.appThreshold), c.appThreshold === null ? 'zero' : 'thr');
      cell(tr, fmt(c.count));
      cell(tr, fmt(c.masked) + ' (' + pct(c.masked, c.count) + ')');
      cell(tr, fmt2(c.median));
      cell(tr, fmt2(c.max));
      cell(tr, (c.medianArea * 100).toFixed(1) + '%');
      cell(tr, c.medianSkin === null ? '—' : Math.round(c.medianSkin * 100) + '%');
      d.thresholds.forEach(function (t) {
        var v = c.atOrAbove[t] || 0;
        cell(tr, fmt(v), v === 0 ? 'zero' : (c.appThreshold !== null && Number(t) <= c.appThreshold + 1e-9 && Number(t) > c.appThreshold - 0.1 ? 'hi' : null));
      });
      body.appendChild(tr);
    });
    table.appendChild(body);

    var grid = h('div', 'hists');
    d.byClass.forEach(function (c) {
      var card = h('div', 'hist');
      card.appendChild(h('p', null, (CLASS_HU[c.cls] || c.name) + ' — pontszámok (' + fmt(c.count) + ')'));
      var bins = h('div', 'bins');
      var keys = [];
      for (var b = 25; b < 100; b += 5) keys.push((b / 100).toFixed(2));
      var max = Math.max.apply(null, keys.map(function (k) { return c.histogram[k] || 0; }));
      keys.forEach(function (k) {
        var n = c.histogram[k] || 0;
        var i = h('i', c.appThreshold !== null && Number(k) + 0.05 > c.appThreshold ? 'over' : null);
        i.style.height = (max > 0 ? Math.max(n > 0 ? 3 : 0, (n / max) * 100) : 0) + '%';
        i.title = k + '–' + (Number(k) + 0.05).toFixed(2) + ': ' + n;
        bins.appendChild(i);
      });
      card.appendChild(bins);
      var axis = h('div', 'axis');
      axis.appendChild(h('span', null, '0.25'));
      axis.appendChild(h('span', null, c.appThreshold === null ? 'nem takar' : 'küszöb ' + fmt2(c.appThreshold)));
      axis.appendChild(h('span', null, '1.00'));
      card.appendChild(axis);
      grid.appendChild(card);
    });
    hist.appendChild(grid);
  }

  function renderWhy(d) {
    var box = el('why');
    var table = el('why-classes');
    clear(box);
    clear(table);
    var total = WHY.reduce(function (n, w) { return n + (d.byWhy[w[0]] || 0); }, 0);
    table.parentNode.classList.toggle('hidden', total === 0);
    if (total === 0) {
      return empty(box, d.totals.detections ? 'Minden detekciót letakart a telefon.' : nothing());
    }
    var max = Math.max.apply(null, WHY.map(function (w) { return d.byWhy[w[0]] || 0; }));
    var rows = h('div', 'rows');
    WHY.forEach(function (w) {
      var n = d.byWhy[w[0]] || 0;
      var r = h('div', 'row why-row');
      var k = h('span', 'k');
      k.appendChild(h('b', null, w[1]));
      k.appendChild(h('span', null, w[2]));
      r.appendChild(k);
      bar(r, 'why' + (w[0] === 'below' ? ' below' : ''), n, max);
      r.appendChild(h('span', 'v', fmt(n) + ' (' + pct(n, total) + ')'));
      rows.appendChild(r);
    });
    box.appendChild(rows);

    // Per class: the nine rule reasons (below is per class in the table above: count − masked − these).
    var head = h('tr');
    cell(head, 'Osztály', null, 'th');
    cell(head, 'küszöb alatt', null, 'th');
    WHY.slice(1).forEach(function (w) { cell(head, w[1], null, 'th'); });
    var thead = h('thead');
    thead.appendChild(head);
    table.appendChild(thead);
    var body = h('tbody');
    d.byClass.forEach(function (c) {
      var rules = WHY.slice(1).reduce(function (n, w) { return n + (c.skipped[w[0]] || 0); }, 0);
      var below = Math.max(0, c.count - c.masked - rules);
      if (rules + below === 0) return;
      var tr = h('tr');
      classCell(tr, c);
      cell(tr, fmt(below), below ? null : 'zero');
      WHY.slice(1).forEach(function (w) {
        var v = c.skipped[w[0]] || 0;
        cell(tr, fmt(v), v ? null : 'zero');
      });
      body.appendChild(tr);
    });
    table.appendChild(body);
  }

  function renderPhones(d) {
    var box = el('phones');
    clear(box);
    if (!d.byPhoneType.length) return empty(box, nothing());
    d.byPhoneType.forEach(function (p) {
      var c = h('div', 'card');
      c.appendChild(h('h3', null, p.device === '(unknown)' ? 'Ismeretlen típus (2.5.0 előtti app)' : p.device));
      c.appendChild(h('p', 'seen', (p.phones === 1 ? '1 telefon' : p.phones + ' telefon') +
        (p.lastSeen ? ' · utoljára ' + ago(p.lastSeen, d.generatedAt) : '')));
      var dl = h('dl');
      function row(k, v, warn) { dl.appendChild(h('dt', null, k)); dl.appendChild(h('dd', warn ? 'warn' : null, v)); }
      row('Képkocka', fmt(p.frames));
      row('Detekció / takart', fmt(p.detections) + ' / ' + fmt(p.masked));
      row('Elemzés p50', p.latencyP50 === null ? '—' : p.latencyP50 + ' ms');
      row('Elemzés p90', p.latencyP90 === null ? '—' : p.latencyP90 + ' ms', p.latencyP90 !== null && p.latencyP90 > 120);
      row('Max akku', p.tempMax === null ? '—' : p.tempMax + ' °C', p.tempMax !== null && p.tempMax >= 40);
      row('Egy csempén', p.perfMinutes ? p.oneTileMinutes + ' / ' + p.perfMinutes + ' perc' : '—');
      c.appendChild(dl);
      box.appendChild(c);
    });
  }

  function renderAppTable(d) {
    var table = el('apps');
    clear(table);
    table.parentNode.classList.toggle('hidden', !d.byApp.length);
    var wrap = table.parentNode.parentNode;
    var old = wrap.querySelector('.empty');
    if (old) old.parentNode.removeChild(old);
    if (!d.byApp.length) return empty(wrap, nothing());
    var head = h('tr');
    ['App', 'Képkocka', 'Detekció', 'Takart', 'Det. / 100 kocka'].forEach(function (t) { cell(head, t, null, 'th'); });
    var thead = h('thead');
    thead.appendChild(head);
    table.appendChild(thead);
    var body = h('tbody');
    d.byApp.forEach(function (a) {
      var tr = h('tr');
      var name = cell(tr, a.app === '(unknown)' ? 'ismeretlen app' : a.app);
      name.title = a.app;
      cell(tr, fmt(a.frames));
      cell(tr, fmt(a.detections));
      cell(tr, fmt(a.masked));
      cell(tr, a.frames ? fmt2((a.detections / a.frames) * 100) : '—');
      body.appendChild(tr);
    });
    table.appendChild(body);
  }

  /* ---------- wiring ---------- */

  function pressRange() {
    var buttons = el('range').querySelectorAll('button');
    for (var i = 0; i < buttons.length; i++) {
      buttons[i].setAttribute('aria-pressed', String(Number(buttons[i].getAttribute('data-days')) === state.days));
    }
  }

  el('login-form').addEventListener('submit', function (e) {
    e.preventDefault();
    var password = el('password').value;
    if (!password) return msg('login-msg', 'err', 'Add meg a jelszót.');
    if (!transportOk()) return msg('login-msg', 'err', 'Titkosítatlan kapcsolaton nem küldöm el a jelszót. Nyisd meg https:// címmel.');
    el('login').disabled = true;
    msg('login-msg', '', '');
    enter(password).catch(function (err) { msg('login-msg', 'err', explain(err.message)); })
      .then(function () { el('login').disabled = false; });
  });
  el('logout').addEventListener('click', function () { logout(''); });
  el('refresh').addEventListener('click', function () { load(false); });
  el('auto').addEventListener('change', schedule);
  el('app-filter').addEventListener('change', function () { state.app = this.value; load(false); });
  el('range').addEventListener('click', function (e) {
    var b = e.target.closest('button[data-days]');
    if (!b) return;
    state.days = Number(b.getAttribute('data-days'));
    pressRange();
    load(false);
  });
  document.addEventListener('visibilitychange', function () {
    if (document.visibilityState === 'visible' && state.loggedIn && el('auto').checked) load(false);
  });

  pressRange();
  // A live session cookie (a reload, or a second tab) skips the form: try the data once.
  if (transportOk()) {
    load(true, true).then(function () {
      state.loggedIn = true;
      el('login-view').classList.add('hidden');
      el('app').classList.remove('hidden');
      el('logout').classList.remove('hidden');
      schedule();
    }, function () { /* not logged in: the form stays */ });
  }
})();

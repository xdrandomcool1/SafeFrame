/* SafeFrame Diszpécser dashboard (web/dispatcher.html). DEMO ONLY: a simulated dispatcher.
   Vanilla JS, no build step: session-cookie login, SOS incidents and children's quiet requests
   on a map, incident detail (witness reports, nearest institutions, timeline, resolve), chat
   with one witness or the family, the witness QR code and the family invite panel. No units are
   dispatched (owner's decision 2026-12-21).
   Works without internet: Leaflet and the QR encoder are vendored, and when the OSM tiles do not
   load the map falls back to the institutions' dots and city names.
   Every string that comes from the backend is placed with textContent, never innerHTML, so a
   malicious payload cannot inject markup. */
/* global qrcode */
(function () {
  'use strict';

  /* ---------------- helpers ---------------- */

  function $(id) { return document.getElementById(id); }

  function el(tag, className, text) {
    var node = document.createElement(tag);
    if (className) node.className = className;
    if (text !== undefined && text !== null) node.textContent = String(text);
    return node;
  }

  function clear(node) { while (node.firstChild) node.removeChild(node.firstChild); }

  function show(node, visible) { node.classList.toggle('hidden', !visible); }

  function fmtTime(iso) {
    var d = (typeof iso === 'number') ? new Date(iso) : new Date(iso);
    if (isNaN(d.getTime())) return '—';
    return d.toLocaleString('hu-HU', { year: 'numeric', month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit' });
  }

  function relTime(iso) {
    var t = (typeof iso === 'number') ? iso : new Date(iso).getTime();
    if (isNaN(t)) return '';
    var s = (Date.now() - t) / 1000;
    if (s < 0) s = 0;
    if (s < 60) return 'most';
    if (s < 3600) return Math.floor(s / 60) + ' perce';
    if (s < 86400) return Math.floor(s / 3600) + ' órája';
    return Math.floor(s / 86400) + ' napja';
  }

  function timeOf(x) {
    var t = (typeof x === 'number') ? x : new Date(x).getTime();
    return isNaN(t) ? 0 : t;
  }

  function fmtClock(t) {
    return new Date(t).toLocaleTimeString('hu-HU', { hour: '2-digit', minute: '2-digit', second: '2-digit' });
  }

  /** 4:07 or 1:04:07 */
  function fmtElapsed(ms) {
    var s = Math.max(0, Math.floor(ms / 1000));
    var h = Math.floor(s / 3600), m = Math.floor(s / 60) % 60;
    var two = function (n) { return (n < 10 ? '0' : '') + n; };
    return (h ? h + ':' + two(m) : m) + ':' + two(s % 60);
  }

  function distanceKm(aLat, aLon, bLat, bLon) {
    var rad = Math.PI / 180;
    var h = Math.pow(Math.sin((bLat - aLat) * rad / 2), 2) +
      Math.cos(aLat * rad) * Math.cos(bLat * rad) * Math.pow(Math.sin((bLon - aLon) * rad / 2), 2);
    return 12742 * Math.asin(Math.sqrt(h));
  }

  function fmtDistance(km) {
    if (km < 0.95) return Math.max(10, Math.round(km * 100) * 10) + ' m';
    return km.toLocaleString('hu-HU', { minimumFractionDigits: 1, maximumFractionDigits: 1 }) + ' km';
  }

  /* City centres: the place name of an incident (the API has coordinates only) and the labels of
     the map when there are no tiles. */
  var CITIES = [
    ['Budapest', 47.4979, 19.0402], ['Debrecen', 47.5316, 21.6273], ['Szeged', 46.2530, 20.1414],
    ['Miskolc', 48.1035, 20.7784], ['Pécs', 46.0727, 18.2323], ['Győr', 47.6875, 17.6504],
    ['Nyíregyháza', 47.9495, 21.7244], ['Kecskemét', 46.8964, 19.6897], ['Székesfehérvár', 47.1860, 18.4221],
    ['Szombathely', 47.2307, 16.6218], ['Szolnok', 47.1621, 20.1825], ['Tatabánya', 47.5692, 18.4048],
    ['Kaposvár', 46.3594, 17.7968], ['Békéscsaba', 46.6736, 21.0877], ['Veszprém', 47.0930, 17.9115],
    ['Zalaegerszeg', 46.8417, 16.8416], ['Eger', 47.9025, 20.3772], ['Sopron', 47.6817, 16.5845],
    ['Salgótarján', 48.0987, 19.8030], ['Szekszárd', 46.3474, 18.7062]
  ];

  function placeOf(lat, lon) {
    if (!isFinite(lat) || !isFinite(lon)) return 'Ismeretlen hely';
    var best = null, bestKm = Infinity;
    CITIES.forEach(function (c) {
      var km = distanceKm(lat, lon, c[1], c[2]);
      if (km < bestKm) { bestKm = km; best = c; }
    });
    if (bestKm < 9) return best[0];
    if (bestKm < 40) return best[0] + ' környéke';
    return lat.toFixed(4) + ', ' + lon.toFixed(4);
  }

  var reduceMotion = window.matchMedia('(prefers-reduced-motion: reduce)');

  function resolveUrl(u) {
    if (!u || typeof u !== 'string') return '';
    if (/^(https?:)?\/\//i.test(u) || u.indexOf('data:') === 0 || u.indexOf('blob:') === 0) return u;
    return location.origin + (u.charAt(0) === '/' ? u : '/' + u);
  }

  var toastTimer = null;
  function toast(text, isErr) {
    var t = $('toast');
    t.textContent = text;
    t.classList.toggle('err', !!isErr);
    show(t, true);
    if (toastTimer) clearTimeout(toastTimer);
    toastTimer = setTimeout(function () { show(t, false); }, 4200);
  }

  /* ---------------- API ---------------- */

  function ApiError(message, status) {
    this.name = 'ApiError';
    this.message = message;
    this.status = status;
  }
  ApiError.prototype = Object.create(Error.prototype);

  function api(path, opts) {
    opts = opts || {};
    var init = {
      method: opts.method || 'GET',
      credentials: 'same-origin',
      headers: {}
    };
    if (opts.body !== undefined) {
      init.headers['Content-Type'] = 'application/json';
      init.body = JSON.stringify(opts.body);
    }
    return fetch(path, init).then(function (res) {
      if (res.status === 401) onSessionLost();
      return res.json().catch(function () { return null; }).then(function (data) {
        if (!res.ok) {
          var msg = (data && (data.error || data.message)) || ('HTTP ' + res.status);
          throw new ApiError(typeof msg === 'string' ? msg : 'HTTP ' + res.status, res.status);
        }
        return data;
      });
    });
  }

  /* Tolerant list extraction: the backend may answer a bare array or wrap it. */
  function listFrom(data, key) {
    if (Array.isArray(data)) return data;
    if (data && Array.isArray(data[key])) return data[key];
    return [];
  }

  /* ---------------- state ---------------- */

  var state = {
    session: false,
    incidents: [],
    selectedId: null,
    detail: null,          // { incident, witnessReports }
    detailJson: '',        // last rendered detail, to avoid pointless re-renders
    chat: [],
    chatJson: '',
    chatTo: null,          // 'family' or a witness report id; null = pick the default
    knownIncidents: null,  // ids seen so far; null before the first answer
    knownWitnesses: null,
    pois: { hospital: [], police: [], ambulance: [] }
  };

  function isOpen(inc) { return inc.status !== 'resolved' && inc.status !== 'closed'; }

  /** A child's quiet "show me on the map" request (§11b): severity REQUEST, not an SOS. */
  function isRequest(inc) { return String(inc.severity || '').toUpperCase() === 'REQUEST'; }

  /** Seeded and button-made incidents: no family phone is behind them. */
  function isDemo(inc) { return String(inc.familyId || '').indexOf('f_demo_') === 0; }

  /** 1.23.0: an open case is new, ours, or (in the list only) another organization's. */
  function isOurs(inc) { return isOpen(inc) && !!inc.organization && !inc.restricted; }

  function hasPlace(inc) { return isFinite(Number(inc.lat)) && isFinite(Number(inc.lon)); }

  /** null means "not known": Number(null) would put the child at 0, 0. */
  function withPlace(inc) {
    if (inc.lat === null || inc.lon === null) inc.lat = inc.lon = undefined;
    return inc;
  }

  var CLOSE_REASONS = {
    SAFE: 'a gyerek biztonságban van', FALSE_ALARM: 'téves riasztás', HANDED_OVER: 'átadva másnak', UNREACHABLE: 'nem sikerült elérni'
  };

  var CASE_ERRORS = {
    case_taken: 'Ezt az esetet közben egy másik szerv átvette.',
    case_not_taken: 'Előbb vedd át az esetet.',
    case_closed: 'Ez az eset már le van zárva.',
    family_unreachable: 'A család nem érhető el: a szülő kikapcsolta a megosztást.'
  };
  function caseError(err) { return CASE_ERRORS[err.message] || err.message; }

  function nameOf(inc) { return inc.childName || 'A gyerek'; }

  function paintChip(chip, inc) {
    chip.className = 'chip ' + (!isOpen(inc) ? 'chip--resolved' : inc.organization ? 'chip--taken' : isRequest(inc) ? 'chip--request' : 'chip--active');
    chip.textContent = !isOpen(inc) ? 'Lezárva' : inc.restricted ? 'Másnál' : inc.organization ? 'Nálunk' : isRequest(inc) ? 'Jelentkezés' : 'Új SOS';
  }

  /* ---------------- map ---------------- */

  var HUNGARY = [[45.75, 16.1], [48.6, 22.9]];

  var map = L.map('map', {
    minZoom: 6,
    maxZoom: 18,
    zoomSnap: 0.5,
    zoomControl: false,
    preferCanvas: true
  });
  map.fitBounds(HUNGARY);
  map.attributionControl.setPrefix(false);
  L.control.zoom({ position: 'bottomright', zoomInTitle: 'Nagyítás', zoomOutTitle: 'Kicsinyítés' }).addTo(map);

  var tiles = L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', {
    maxZoom: 19,
    attribution: '&copy; <a href="https://www.openstreetmap.org/copyright" target="_blank" rel="noopener">OpenStreetMap</a> közreműködők'
  }).addTo(map);

  var layers = {
    near: L.layerGroup().addTo(map),
    incidents: L.layerGroup().addTo(map),
    witnesses: L.layerGroup().addTo(map),
    cities: L.layerGroup()
  };

  /* ----- no internet: city names instead of tiles ----- */

  CITIES.forEach(function (c) {
    L.marker([c[1], c[2]], {
      icon: L.divIcon({ html: el('span', null, c[0]), className: 'city-label', iconSize: [0, 0] }),
      interactive: false, keyboard: false
    }).addTo(layers.cities);
  });

  var tileMisses = 0;
  function setOffline(off) {
    show($('map-offline'), off);
    if (off) map.addLayer(layers.cities); else map.removeLayer(layers.cities);
  }
  tiles.on('tileerror', function () { tileMisses += 1; if (tileMisses === 3) setOffline(true); });
  tiles.on('tileload', function () { if (tileMisses >= 3) setOffline(false); tileMisses = 0; });

  /* ----- marker icons (inline SVG, no image files) ----- */

  function divIcon(html, size, anchor) {
    return L.divIcon({ html: html, className: 'sf-divicon', iconSize: size, iconAnchor: anchor });
  }

  var POI_TYPES = {
    hospital: { name: 'Kórház', color: '#e58a80', svg:
      '<rect x="2" y="2" width="22" height="22" rx="7" fill="#f1ebdf"/>' +
      '<path d="M13 7.5v11M7.5 13h11" stroke="#b83a30" stroke-width="3.6" stroke-linecap="round"/>' },
    police: { name: 'Rendőrség', color: '#8db4d8', svg:
      '<rect x="2" y="2" width="22" height="22" rx="7" fill="#f1ebdf"/>' +
      '<path d="M13 6.2l6 2v4.6c0 3.7-2.6 6-6 7.4-3.4-1.4-6-3.7-6-7.4V8.2z" fill="#2f6699"/>' },
    ambulance: { name: 'Mentőállomás', color: '#a3b58f', svg:
      '<rect x="2" y="2" width="22" height="22" rx="7" fill="#f1ebdf"/>' +
      '<path d="M13 7v12M7.8 10l10.4 6M18.2 10L7.8 16" stroke="#3f6b3a" stroke-width="2.8" stroke-linecap="round"/>' }
  };

  function poiSvg(type) {
    return '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 26 26" width="26" height="26">' + POI_TYPES[type].svg + '</svg>';
  }

  var ICON_WITNESS_HTML =
    '<svg viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" stroke-width="2" stroke-linejoin="round">' +
    '<path d="M3.5 8.5h3.2l1.9-2.7h6.8l1.9 2.7h3.2v10.2h-17z"/><circle cx="12" cy="13.2" r="3.4"/></svg>';

  /** The incident marker. The label carries the name, so an SOS is readable at country zoom. */
  function incidentIcon(inc, fresh) {
    var open = isOpen(inc);
    var node = el('div', 'sos' + (open ? (isRequest(inc) ? ' sos--request' : '') : ' sos--closed') +
      (inc.id === state.selectedId ? ' sos--selected' : '') + (fresh && open ? ' sos--fresh' : ''));
    if (fresh && open && !isRequest(inc)) {
      node.appendChild(el('i', 'sos__wave'));
      node.appendChild(el('i', 'sos__wave sos__wave--2'));
      node.appendChild(el('i', 'sos__wave sos__wave--3'));
    }
    node.appendChild(el('b', 'sos__core', open ? (isRequest(inc) ? '' : 'SOS') : ''));
    if (open) node.appendChild(el('span', 'sos__label', nameOf(inc)));
    var size = open ? 48 : 16;
    return divIcon(node, [size, size], [size / 2, size / 2]);
  }

  /* ---------------- connection indicator ---------------- */

  function setConn(kind, text) {
    var dot = $('conn-dot');
    dot.className = 'dot dot--' + kind;
    $('conn-text').textContent = text;
  }

  /* ---------------- POIs ---------------- */

  function loadPois() {
    ['hospital', 'police', 'ambulance'].forEach(function (type) {
      api('/api/pois?type=' + encodeURIComponent(type)).then(function (data) {
        // The POI API returns GeoJSON: { type: 'FeatureCollection', features: [{ geometry: { coordinates: [lon, lat] }, properties: { name, ... } }] }
        var features = (data && Array.isArray(data.features)) ? data.features : listFrom(data, 'pois');
        state.pois[type] = features.map(function (f) {
          // GeoJSON feature → flat { lat, lng, name, address }
          if (f && f.geometry && Array.isArray(f.geometry.coordinates)) {
            var props = f.properties || {};
            return {
              lat: f.geometry.coordinates[1],
              lng: f.geometry.coordinates[0],
              name: props.name || props.title || type,
              address: props.address || props['addr:full'] || props['addr:street'] || '',
              phone: props.phone || ''
            };
          }
          // Already flat format
          return f;
        }).filter(function (p) { return p && isFinite(Number(p.lat)) && isFinite(Number(p.lng)); });
        renderPois(type);
        renderNear();
      }).catch(function (err) {
        if (err.status !== 401) console.warn('POI betöltés sikertelen (' + type + '):', err.message);
      });
    });
  }

  /* Quiet by design: a 1.5–4 px dot each on one canvas. Only the institutions nearest to the
     selected incident get an icon (renderNear). */
  function poiStyle(type) {
    var z = map.getZoom();
    return {
      stroke: false,
      fillColor: POI_TYPES[type].color,
      radius: z < 9 ? 1.5 : z < 12 ? 2.5 : 4,
      fillOpacity: z < 9 ? 0.45 : z < 12 ? 0.6 : 0.8
    };
  }

  var poiLayers = { hospital: L.layerGroup().addTo(map), police: L.layerGroup().addTo(map), ambulance: L.layerGroup().addTo(map) };

  function renderPois(type) {
    var group = poiLayers[type];
    group.clearLayers();
    var n = document.querySelector('[data-count="' + type + '"]');
    if (n) n.textContent = String(state.pois[type].length);
    var style = poiStyle(type);
    state.pois[type].forEach(function (p) {
      var dot = L.circleMarker([Number(p.lat), Number(p.lng)], style);
      var tip = el('div');
      tip.appendChild(el('b', null, p.name));
      if (p.address) tip.appendChild(el('div', null, p.address));
      dot.bindTooltip(tip, { direction: 'top', offset: [0, -4] });
      dot.addTo(group);
    });
  }

  /* A canvas is only stretched while the map zooms; the dots would swell into blobs. */
  map.on('zoomstart', function () { map.getPane('overlayPane').style.opacity = '0'; });
  map.on('zoomend', function () {
    map.getPane('overlayPane').style.opacity = '';
    Object.keys(poiLayers).forEach(function (type) {
      var style = poiStyle(type);
      poiLayers[type].eachLayer(function (dot) { dot.setStyle(style); dot.setRadius(style.radius); });
    });
  });

  /* ----- the nearest institution of each kind to the open incident ----- */

  /* OSM's tags are wider than the words "hospital" and "police": they also hold surgeries, border
     crossings and wardens. Only a name that says so may be called the nearest hospital / police. */
  function isRealOne(type, name) {
    if (type === 'hospital') return /kórház|klinika|klinikai|hospital/i.test(name) && !/állat|fog|eszt|magán/i.test(name);
    if (type === 'ambulance') return /mentő/i.test(name);
    if (type === 'police') return /rendőr|rfk/i.test(name) && !/polgárőr/i.test(name);
    return false;
  }

  function nearest(inc) {
    return Object.keys(POI_TYPES).map(function (type) {
      var best = null;
      state.pois[type].forEach(function (p) {
        if (!isRealOne(type, p.name)) return;
        var km = distanceKm(Number(inc.lat), Number(inc.lon), Number(p.lat), Number(p.lng));
        if (!best || km < best.km) best = { type: type, poi: p, km: km };
      });
      return best;
    }).filter(Boolean);
  }

  function renderNear() {
    var list = $('d-near');
    clear(list);
    layers.near.clearLayers();
    var inc = state.detail && state.detail.incident;
    if (!state.selectedId || !inc || !isFinite(Number(inc.lat))) return;
    var here = [Number(inc.lat), Number(inc.lon)];
    var found = nearest(inc);
    show($('near-block'), found.length > 0);
    found.forEach(function (n) {
      var there = [Number(n.poi.lat), Number(n.poi.lng)];
      var row = el('button', 'near');
      row.type = 'button';
      var icon = el('span', 'near__icon');
      icon.innerHTML = poiSvg(n.type); // our own constant, no backend data
      row.appendChild(icon);
      var body = el('span', 'near__body');
      body.appendChild(el('span', 'near__name', n.poi.name));
      body.appendChild(el('span', 'near__addr', n.poi.address || POI_TYPES[n.type].name));
      row.appendChild(body);
      row.appendChild(el('b', 'near__km', fmtDistance(n.km)));
      row.addEventListener('click', function () {
        map.flyToBounds([here, there], { padding: [90, 90], maxZoom: 16, duration: 0.8 });
      });
      var li = el('li');
      li.appendChild(row);
      list.appendChild(li);

      L.polyline([here, there], { color: '#e9dfcf', weight: 2, opacity: 0.85, dashArray: '3 8', interactive: false }).addTo(layers.near);
      var marker = L.marker(there, { icon: divIcon(poiSvg(n.type), [26, 26], [13, 13]), keyboard: false, zIndexOffset: 200 });
      marker.bindTooltip(el('div', null, n.poi.name + ' · ' + fmtDistance(n.km) + ' légvonalban'), { direction: 'top', offset: [0, -14] });
      marker.addTo(layers.near);
    });
  }

  /* ---------------- incidents (2.5 s poll) ---------------- */

  var incidentMarkers = new Map();   // id -> L.Marker

  function pollIncidents() {
    return api('/api/dispatcher/incidents').then(function (data) {
      applyIncidents(listFrom(data, 'incidents'));
      if (state.selectedId) {
        var current = state.incidents.find(function (i) { return i.id === state.selectedId; });
        if (current && current.restricted) {
          toast('Az esetet közben átvette: ' + current.organization + '.');
          deselectIncident();
        } else if (current) loadDetail(state.selectedId, true);
      }
    }).catch(function (err) {
      if (err.status !== 401) setConn('err', 'Kapcsolat hiba');
    });
  }

  /** Takes a fresh list; a new open incident gets the one-shot wave, a notice, and is framed. */
  function applyIncidents(incidents) {
    var first = state.knownIncidents === null;
    var known = state.knownIncidents || new Set();
    incidents.forEach(withPlace);
    var fresh = incidents.filter(function (i) { return isOpen(i) && !i.organization && !known.has(i.id); });
    state.incidents = incidents;
    state.knownIncidents = new Set(incidents.map(function (i) { return i.id; }));
    setConn('ok', 'Élő');
    renderIncidentList();
    renderIncidentMarkers(new Set(fresh.map(function (i) { return i.id; })));
    if (first) {
      fitOpen(false);
    } else if (fresh.length) {
      var inc = fresh[0];
      toast((isRequest(inc) ? 'Új jelentkezés: ' : 'Új SOS: ') + nameOf(inc) + ', ' + placeOf(Number(inc.lat), Number(inc.lon)));
      if (!state.selectedId) fitOpen(true);
    }
  }

  function fly(latlng, zoom) {
    if (reduceMotion.matches) map.setView(latlng, zoom);
    else map.flyTo(latlng, zoom, { duration: 1.1 });
  }

  /** Frames every open incident; without one, the whole country. */
  function fitOpen(animate) {
    var points = state.incidents.filter(isOpen).map(function (i) { return [Number(i.lat), Number(i.lon)]; })
      .filter(function (p) { return isFinite(p[0]) && isFinite(p[1]); });
    var bounds = points.length ? points : HUNGARY;
    // The right side leaves room for the name beside the marker.
    var opts = { paddingTopLeft: [70, 70], paddingBottomRight: [190, 80], maxZoom: 12 };
    if (animate && !reduceMotion.matches) map.flyToBounds(bounds, Object.assign({ duration: 1.1 }, opts));
    else map.fitBounds(bounds, opts);
  }

  function incidentRow(inc) {
    var item = el('button', 'incident-item' + (isOpen(inc) ? '' : ' incident-item--closed'));
    item.type = 'button';
    var top = el('div', 'incident-item__top');
    if (inc.restricted) {
      item = el('div', 'incident-item incident-item--other');
      top.appendChild(el('span', 'incident-item__alias', inc.organization));
    } else top.appendChild(el('span', 'incident-item__alias', nameOf(inc)));
    var chip = el('span');
    paintChip(chip, inc);
    top.appendChild(chip);
    item.appendChild(top);
    var sub = el('div', 'incident-item__place');
    sub.appendChild(el('span', null, inc.restricted ? 'Ők intézik' : isOpen(inc) && inc.familyEndedAt ? 'A gyerek lezárta, ellenőrizd' : placeOf(Number(inc.lat), Number(inc.lon))));
    sub.appendChild(el('span', 'incident-item__time', relTime(inc.timestamp)));
    item.appendChild(sub);
    if (!inc.restricted) item.addEventListener('click', function () { selectIncident(inc.id); });
    var li = el('li');
    li.appendChild(item);
    return li;
  }

  function byNewest(a, b) { return timeOf(b.timestamp) - timeOf(a.timestamp); }

  var listJson = '';
  function renderIncidentList() {
    var open = state.incidents.filter(isOpen).sort(byNewest);
    var closed = state.incidents.filter(function (i) { return !isOpen(i); }).sort(byNewest);
    /* Rebuilt only on a change, so a click never lands on a row that was just replaced. */
    var json = JSON.stringify([open, closed, Math.floor(Date.now() / 60000)]);
    if (json === listJson) return;
    listJson = json;
    clear($('incident-list'));
    clear($('closed-list'));
    $('incident-count').textContent = String(open.length);
    show($('list-empty'), open.length === 0);
    show($('closed-wrap'), closed.length > 0);
    open.forEach(function (inc) { $('incident-list').appendChild(incidentRow(inc)); });
    closed.slice(0, 5).forEach(function (inc) { $('closed-list').appendChild(incidentRow(inc)); });
  }

  function renderIncidentMarkers(freshIds) {
    var seen = new Set();
    state.incidents.forEach(function (inc) {
      var lat = Number(inc.lat), lng = Number(inc.lon);
      if (!isFinite(lat) || !isFinite(lng)) return;
      seen.add(inc.id);
      var look = [inc.status, inc.severity, inc.organization, inc.childName, inc.id === state.selectedId].join('|');
      var marker = incidentMarkers.get(inc.id);
      if (!marker) {
        marker = L.marker([lat, lng], {
          icon: incidentIcon(inc, !!freshIds && freshIds.has(inc.id)),
          zIndexOffset: isOpen(inc) ? (isRequest(inc) ? 1500 : 2000) : 300,
          title: (isOpen(inc) ? '' : 'Lezárva: ') + nameOf(inc)
        });
        marker.on('click', function () { selectIncident(inc.id); });
        marker.addTo(layers.incidents);
        incidentMarkers.set(inc.id, marker);
      } else {
        marker.setLatLng([lat, lng]);
        /* A new icon restarts nothing: it is replaced only when the look really changes. */
        if (marker.sfLook !== look && marker.sfLook && marker.sfLook.replace(/\|\w+$/, '') === look.replace(/\|\w+$/, '')) {
          /* only (de)selected: a class, so a running arrival wave is not cut off */
          var node = marker.getElement();
          if (node && node.firstChild) node.firstChild.classList.toggle('sos--selected', inc.id === state.selectedId);
          marker.options.icon = incidentIcon(inc, false);
        } else if (marker.sfLook !== look) {
          marker.setIcon(incidentIcon(inc, false));
          marker.setZIndexOffset(isOpen(inc) ? (isRequest(inc) ? 1500 : 2000) : 300);
        }
      }
      marker.sfLook = look;
    });
    incidentMarkers.forEach(function (marker, id) {
      if (!seen.has(id)) {
        layers.incidents.removeLayer(marker);
        incidentMarkers.delete(id);
      }
    });
  }

  /* ---------------- incident detail ---------------- */

  function selectIncident(id) {
    state.selectedId = id;
    state.detail = null;
    state.detailJson = '';
    state.chat = [];
    state.chatJson = '';
    state.chatTo = null;
    state.placedId = null;
    state.knownWitnesses = null;
    show($('list-view'), false);
    show($('detail-view'), true);
    $('detail-scroll').scrollTop = 0;
    $('chat-input').value = '';
    clear($('d-chat'));
    show($('close-form'), false);
    $('close-form').reset();
    setMsg('resolve-msg', '', '');
    renderIncidentMarkers();

    var inc = state.incidents.find(function (i) { return i.id === id; });
    if (inc) {
      state.detail = { incident: inc, witnessReports: [] };
      renderDetail(false);
      flyToFirstPlace(inc);
    }
    loadDetail(id, false);
    startChatPoll();
    if (window.innerWidth <= 920) $('sidebar').classList.add('expanded');
  }

  /** Once per opened case: when it is opened, or when a case without a position gets its first one. */
  function flyToFirstPlace(inc) {
    if (state.placedId === inc.id || !hasPlace(inc)) return;
    state.placedId = inc.id;
    fly([Number(inc.lat), Number(inc.lon)], 15);
  }

  function deselectIncident() {
    state.selectedId = null;
    state.placedId = null;
    state.detail = null;
    stopChatPoll();
    layers.witnesses.clearLayers();
    layers.near.clearLayers();
    show($('detail-view'), false);
    show($('list-view'), true);
    renderIncidentList();
    renderIncidentMarkers();
    fitOpen(true);
    $('sidebar').classList.remove('expanded');
  }

  function loadDetail(id, quiet) {
    return api('/api/dispatcher/incidents/' + encodeURIComponent(id)).then(function (data) {
      if (state.selectedId !== id) return;
      var inc = withPlace((data && data.incident) || {});
      var witnesses = listFrom(data, 'witnessReports').slice().sort(function (a, b) { return timeOf(b.createdAt) - timeOf(a.createdAt); });
      var known = state.knownWitnesses;
      var fresh = known ? witnesses.filter(function (w) { return !known.has(w.id); }) : [];
      state.knownWitnesses = new Set(witnesses.map(function (w) { return w.id; }));
      state.detail = { incident: inc, witnessReports: witnesses };
      /* The next message goes to whoever just reported, unless one is being typed or it is the family's. */
      if (fresh.length && state.chatTo !== 'family' && !$('chat-input').value) state.chatTo = fresh[0].id;
      renderDetail(quiet, new Set(fresh.map(function (w) { return w.id; })));
      if (fresh.length) {
        toast('Új szemtanú-jelentés érkezett.');
        closeWitness();
        $('detail-scroll').scrollTop = 0;
      }
      if (fresh.length || (!known && witnesses.length)) frameIncident();
    }).catch(function (err) {
      if (err.status !== 401 && !quiet) toast('A részletek betöltése nem sikerült: ' + caseError(err), true);
    });
  }

  /** Frames the incident with its witness reports that are close enough to share a view. */
  function frameIncident() {
    var d = state.detail;
    if (!d || !hasPlace(d.incident)) return;
    var here = [Number(d.incident.lat), Number(d.incident.lon)];
    var points = [here];
    d.witnessReports.forEach(function (w) {
      if (distanceKm(here[0], here[1], Number(w.lat), Number(w.lon)) < 25) points.push([Number(w.lat), Number(w.lon)]);
    });
    if (points.length < 2) return;
    var opts = { padding: [110, 110], maxZoom: 17 };
    if (reduceMotion.matches) map.fitBounds(points, opts);
    else map.flyToBounds(points, Object.assign({ duration: 0.9 }, opts));
  }

  function renderDetail(quiet, freshIds) {
    var d = state.detail;
    if (!d) return;
    var inc = d.incident;

    /* Re-render only when something actually changed, so the panel does not
       flicker on every poll while the dispatcher is reading it. */
    var json = JSON.stringify([inc, d.witnessReports]);
    if (quiet && json === state.detailJson) return;
    state.detailJson = json;

    $('d-alias').textContent = nameOf(inc);
    paintChip($('d-status'), inc);
    $('d-place').textContent = !hasPlace(inc) ? 'A helyzete még nem ismert' : placeOf(Number(inc.lat), Number(inc.lon)) +
      ' (' + Number(inc.lat).toFixed(4) + ', ' + Number(inc.lon).toFixed(4) + ')' +
      (isOpen(inc) && inc.locatedAt ? ' · ' + fmtClock(inc.locatedAt).slice(0, 5) + '-kor' : '');
    $('d-type').textContent = isRequest(inc) ? 'A gyerek kérte, nem SOS' : (isDemo(inc) ? 'Szimulált SOS' : 'SOS a gyerek telefonjáról');
    show($('d-elapsed'), isOpen(inc));
    var ours = isOurs(inc);
    show($('take-btn'), isOpen(inc) && !inc.organization);
    show($('release-btn'), ours);
    show($('resolve-btn'), ours);
    if (!ours) show($('close-form'), false);
    show($('witness-btn'), ours && hasPlace(inc));
    show($('near-block'), hasPlace(inc));
    flyToFirstPlace(inc);
    var notice = noticeOf(inc);
    $('d-notice').textContent = notice;
    show($('d-notice'), !!notice);
    tick();
    renderWitnessList(freshIds);
    renderWitnessMarkers(freshIds);
    renderNear();
    renderTimeline();
    renderChatTo();
  }

  /** What the dispatcher must not miss about an open case. */
  function noticeOf(inc) {
    if (!isOpen(inc)) return '';
    if (inc.familyReachable === false) return 'A szülő kikapcsolta a megosztást. A helyzet nem frissül, és a családnak nem tudsz írni.';
    if (inc.familyEndedAt) {
      return 'A gyerek ' + fmtClock(inc.familyEndedAt).slice(0, 5) + '-kor lezárta a saját SOS-ét, ezért a helyzete már nem frissül. ' +
        'Lehet, hogy más záratta le vele: lezárás előtt győződj meg róla, hogy jól van.';
    }
    return '';
  }

  /* ----- timeline: only what the server really recorded ----- */

  function renderTimeline() {
    var d = state.detail;
    var list = $('d-timeline');
    clear(list);
    if (!d) return;
    var start = timeOf(d.incident.timestamp);
    var events = [{ at: start, text: isRequest(d.incident) ? 'Jelentkezés beérkezett' : 'SOS beérkezett' }];
    if (d.incident.takenAt) events.push({ at: d.incident.takenAt, text: 'Átvette: ' + d.incident.organization });
    if (d.incident.familyEndedAt) events.push({ at: d.incident.familyEndedAt, text: d.incident.familyReachable === false && isOpen(d.incident) ? 'A szülő kikapcsolta a megosztást' : 'A gyerek lezárta a saját SOS-ét' });
    if (d.incident.closedAt) {
      events.push({ at: d.incident.closedAt, text: 'Lezárva: ' + (CLOSE_REASONS[d.incident.closeReason] || 'a család zárta le') + (d.incident.closeNote ? ' („' + d.incident.closeNote + '”)' : '') });
    }
    d.witnessReports.forEach(function (w) { events.push({ at: timeOf(w.createdAt), text: 'Szemtanú-jelentés' }); });
    var reply = state.chat.find(function (m) { return m.senderType === 'dispatcher'; });
    if (reply) events.push({ at: timeOf(reply.createdAt), text: 'A diszpécser első üzenete' });
    events.sort(function (a, b) { return a.at - b.at; });
    events.forEach(function (e) {
      var li = el('li');
      li.appendChild(el('time', null, fmtClock(e.at)));
      li.appendChild(el('span', null, e.text));
      li.appendChild(el('i', null, e.at > start ? '+' + fmtElapsed(e.at - start) : ''));
      list.appendChild(li);
    });
  }

  function tick() {
    $('clock').textContent = fmtClock(Date.now());
    var inc = state.detail && state.detail.incident;
    if (inc && isOpen(inc)) $('d-elapsed').textContent = fmtElapsed(Date.now() - timeOf(inc.timestamp));
  }

  /* ---------------- witness reports ---------------- */

  function photoOf(w) { return resolveUrl(w.photoUrl); }

  function renderWitnessList(freshIds) {
    var list = $('d-witness');
    var d = state.detail;
    clear(list);
    var reports = d ? d.witnessReports : [];
    show($('d-witness-empty'), reports.length === 0);
    reports.forEach(function (w) {
      var item = el('button', 'witness-item' + (freshIds && freshIds.has(w.id) ? ' witness-item--fresh' : ''));
      item.type = 'button';
      var photo = photoOf(w);
      if (photo) {
        var img = el('img');
        img.src = photo;
        img.alt = 'Szemtanú fotója';
        img.addEventListener('error', function () { img.remove(); });
        item.appendChild(img);
      }
      var body = el('div', 'witness-item__body');
      body.appendChild(el('div', 'witness-item__desc', w.description || 'Leírás nélkül'));
      var km = distanceKm(Number(d.incident.lat), Number(d.incident.lon), Number(w.lat), Number(w.lon));
      var meta = [relTime(w.createdAt)];
      if (isFinite(km)) meta.push(fmtDistance(km) + ' az eset helyétől');
      body.appendChild(el('div', 'witness-item__meta', meta.join(' · ')));
      item.appendChild(body);
      item.addEventListener('click', function () { openWitness(w); });
      var li = el('li');
      li.appendChild(item);
      list.appendChild(li);
    });
  }

  function renderWitnessMarkers(freshIds) {
    layers.witnesses.clearLayers();
    var d = state.detail;
    if (!d) return;
    d.witnessReports.forEach(function (w) {
      var lat = Number(w.lat), lng = Number(w.lon);
      if (!isFinite(lat) || !isFinite(lng)) return;
      var html = '<div class="witness-marker' + (freshIds && freshIds.has(w.id) ? ' witness-marker--fresh' : '') + '">' + ICON_WITNESS_HTML + '</div>';
      var marker = L.marker([lat, lng], { icon: divIcon(html, [34, 34], [17, 17]), zIndexOffset: 2500, title: 'Szemtanú-jelentés' });
      marker.on('click', function () { openWitness(w); });
      marker.addTo(layers.witnesses);
    });
  }

  function openWitness(w) {
    var photo = photoOf(w);
    if (isFinite(Number(w.lat)) && isFinite(Number(w.lon))) {
      fly([Number(w.lat), Number(w.lon)], Math.max(map.getZoom(), 16));
    }
    if (photo) {
      $('lightbox-img').src = photo;
      $('lightbox-cap').textContent = w.description || 'Szemtanú fotója';
      show($('lightbox'), true);
    } else if (w.description) {
      toast(w.description);
    }
  }

  /* ---------------- take, hand back, close ---------------- */

  function caseAction(btn, action) {
    var id = state.selectedId;
    if (!id) return;
    btn.disabled = true;
    setMsg('resolve-msg', '', '');
    api('/api/dispatcher/incidents/' + encodeURIComponent(id) + '/' + action, { method: 'POST', body: {} }).then(function () {
      toast(action === 'take' ? 'Az eset nálatok van.' : 'Visszaadva: újra minden szerv látja.');
    }).catch(function (err) {
      if (err.status !== 401) toast(caseError(err), true);
    }).finally(function () {
      btn.disabled = false;
      return pollIncidents();
    });
  }

  function resolveSelected(btn) {
    var id = state.selectedId;
    if (!id) return;
    var reason = document.querySelector('input[name="close-reason"]:checked');
    if (!reason) { setMsg('resolve-msg', 'err', 'Válaszd ki, miért zárod le.'); return; }
    btn.disabled = true;
    setMsg('resolve-msg', '', '');
    var inc = state.detail && state.detail.incident;
    var tell = inc && !isDemo(inc) && inc.familyReachable !== false;
    api('/api/dispatcher/incidents/' + encodeURIComponent(id) + '/resolve', { method: 'POST', body: { reason: reason.value, note: $('close-note').value } }).then(function () {
      toast(tell ? 'Az eset lezárva. A család is látja.' : 'Az eset lezárva.');
      deselectIncident();
      return pollIncidents();
    }).catch(function (err) {
      if (err.status !== 401) setMsg('resolve-msg', 'err', 'A lezárás nem sikerült: ' + caseError(err));
    }).finally(function () {
      btn.disabled = false;
    });
  }

  /* ---------------- chat (2 s poll while a detail is open) ---------------- */

  var chatTimer = null;

  function startChatPoll() {
    stopChatPoll();
    pollChat();
    chatTimer = setInterval(function () {
      if (!document.hidden && state.selectedId) pollChat();
    }, 2000);
  }

  function stopChatPoll() {
    if (chatTimer) { clearInterval(chatTimer); chatTimer = null; }
  }

  function pollChat() {
    var id = state.selectedId;
    if (!id) return;
    return api('/api/dispatcher/incidents/' + encodeURIComponent(id) + '/chat').then(function (data) {
      if (state.selectedId !== id) return;
      var messages = listFrom(data, 'messages');
      var json = JSON.stringify(messages);
      if (json === state.chatJson) return;
      var list = $('d-chat');
      var stick = list.scrollTop + list.clientHeight >= list.scrollHeight - 40;
      state.chatJson = json;
      state.chat = messages;
      renderChat(messages);
      renderTimeline();
      if (stick) list.scrollTop = list.scrollHeight;
    }).catch(function (err) {
      if (err.status !== 401) console.warn('Chat frissítés sikertelen:', err.message);
    });
  }

  /* ----- who the message goes to: one witness, or the family. Neither sees the other's thread. ----- */

  function chatTargets() {
    var d = state.detail;
    if (!d) return [];
    var n = d.witnessReports.length;
    var out = d.witnessReports.map(function (w, i) {
      return { id: w.id, label: n > 1 ? 'Szemtanú ' + (n - i) : 'Szemtanú' };
    });
    if (!isDemo(d.incident) && d.incident.familyReachable !== false) out.unshift({ id: 'family', label: 'Család' });
    return out;
  }

  function targetLabel(id) {
    var t = chatTargets().find(function (x) { return x.id === (id || 'family'); });
    return t ? t.label : 'Szemtanú';
  }

  function renderChatTo() {
    var targets = chatTargets();
    if (!targets.some(function (t) { return t.id === state.chatTo; })) state.chatTo = targets.length ? targets[0].id : null;
    var wrap = $('chat-to');
    clear(wrap);
    if (targets.length > 1) {
      targets.slice(0, 5).forEach(function (t) {
        var b = el('button', 'chat-to__btn' + (t.id === state.chatTo ? ' is-on' : ''), t.label);
        b.type = 'button';
        b.setAttribute('role', 'radio');
        b.setAttribute('aria-checked', String(t.id === state.chatTo));
        b.addEventListener('click', function () { state.chatTo = t.id; renderChatTo(); $('chat-input').focus(); });
        wrap.appendChild(b);
      });
    }
    var open = !!state.detail && isOpen(state.detail.incident);
    var ours = open && isOurs(state.detail.incident);
    var can = ours && !!state.chatTo;
    $('chat-input').disabled = !can;
    $('chat-send').disabled = !can;
    $('chat-input').placeholder = !open ? 'Az eset lezárva' : !ours ? 'Írni átvétel után lehet' : !state.chatTo ? 'Az első szemtanú-jelentés után írhatsz'
      : state.chatTo === 'family' ? 'Üzenet a családnak…' : 'Üzenet: ' + targetLabel(state.chatTo) + '…';
    if (!state.chat.length) renderChat([]);
  }

  function renderChat(messages) {
    var list = $('d-chat');
    clear(list);
    list.classList.toggle('is-empty', !messages.length);
    if (!messages.length) {
      list.appendChild(el('li', 'empty-small', 'Még nincs üzenet.'));
      return;
    }
    messages.forEach(function (m) {
      // API: { id, reportId, senderType: 'dispatcher' | 'witness' | 'family', senderName, message, createdAt }
      var mine = m.senderType === 'dispatcher';
      var row = el('li', 'chat-row ' + (mine ? 'chat-row--dispatcher' : 'chat-row--other'));
      var author = mine ? 'Diszpécser → ' + targetLabel(m.reportId)
        : m.senderType === 'family' ? (m.senderName || 'Család') + ' (család)'
        : targetLabel(m.reportId) + (m.senderName && m.senderName !== 'Szemtanú' ? ' · ' + m.senderName : '');
      row.appendChild(el('div', 'chat-row__meta', author + ' · ' + fmtClock(timeOf(m.createdAt)).slice(0, 5)));
      row.appendChild(el('div', null, m.message || ''));
      list.appendChild(row);
    });
  }

  function sendChat(text) {
    var id = state.selectedId;
    if (!id || !text || !state.chatTo) return;
    var body = { message: text };
    if (state.chatTo !== 'family') body.reportId = state.chatTo;
    api('/api/dispatcher/incidents/' + encodeURIComponent(id) + '/chat', { method: 'POST', body: body }).then(function () {
      state.chatJson = '';
      $('d-chat').scrollTop = $('d-chat').scrollHeight;
      pollChat();
    }).catch(function (err) {
      if (!$('chat-input').value) $('chat-input').value = text; // nothing typed is lost
      if (err.status !== 401) toast('Az üzenet küldése nem sikerült: ' + caseError(err), true);
    });
  }

  /* ---------------- QR codes ---------------- */

  /** Dark modules on white with a quiet zone, as one SVG path: sharp at any projector size. */
  function drawQr(node, text) {
    clear(node);
    var qr = qrcode(0, 'M');
    qr.addData(text);
    qr.make();
    var n = qr.getModuleCount(), d = '';
    for (var y = 0; y < n; y++) for (var x = 0; x < n; x++) if (qr.isDark(y, x)) d += 'M' + (x + 4) + ' ' + (y + 4) + 'h1v1h-1z';
    var ns = 'http://www.w3.org/2000/svg';
    var svg = document.createElementNS(ns, 'svg');
    svg.setAttribute('viewBox', '0 0 ' + (n + 8) + ' ' + (n + 8));
    svg.setAttribute('shape-rendering', 'crispEdges');
    var path = document.createElementNS(ns, 'path');
    path.setAttribute('d', d);
    path.setAttribute('fill', '#0e1310');
    svg.appendChild(path);
    node.appendChild(svg);
  }

  /* The link names the incident and a position rounded to about 1 km. Both sit after the #, which
     browsers do not send to the server, so they stay out of access logs. */
  function witnessLink() {
    var inc = state.detail && state.detail.incident;
    if (!inc || !hasPlace(inc)) return '';
    return location.origin + '/witness.html#eset=' + encodeURIComponent(inc.id) +
      '&k=' + Number(inc.lat).toFixed(2) + ',' + Number(inc.lon).toFixed(2);
  }

  function openWitnessPanel() {
    var link = witnessLink();
    if (!link) return;
    drawQr($('witness-qr'), link);
    show($('witness-local'), /^(localhost|127\.|\[::1\])/.test(location.hostname));
    show($('witness-panel'), true);
    $('witness-close').focus();
  }

  function closeWitness() { show($('witness-panel'), false); }

  function copyText(text, done) {
    if (navigator.clipboard && navigator.clipboard.writeText) {
      navigator.clipboard.writeText(text).then(function () { toast(done); }, function () { toast('A másolás nem sikerült.', true); });
    } else {
      // http on the LAN address has no clipboard API
      var t = el('textarea');
      t.value = text;
      document.body.appendChild(t);
      t.select();
      var ok = document.execCommand('copy');
      t.remove();
      toast(ok ? done : 'A másolás nem sikerült.', !ok);
    }
  }

  /* ---------------- demo incident ---------------- */

  function createDemoIncident(btn) {
    btn.disabled = true;
    api('/api/dispatcher/demo-incident', { method: 'POST', body: {} }).then(function (data) {
      var inc = data && data.incident;
      if (state.selectedId) deselectIncident();
      return pollIncidents().then(function () {
        /* It lands on the overview first, then the map flies in, unless something else was opened. */
        setTimeout(function () {
          if (inc && inc.id && !state.selectedId && state.session) selectIncident(inc.id);
        }, reduceMotion.matches ? 0 : 2200);
      });
    }).catch(function (err) {
      if (err.status !== 401) toast('A demo incidens létrehozása nem sikerült: ' + err.message, true);
    }).finally(function () {
      btn.disabled = false;
    });
  }

  /* ---------------- session / login ---------------- */

  var pollers = [];

  function startPolling() {
    stopPolling();
    pollers.push(setInterval(function () { if (!document.hidden) pollIncidents(); }, 2500));
    pollers.push(setInterval(tick, 1000));
    tick();
    pollIncidents();
  }

  function stopPolling() {
    pollers.forEach(clearInterval);
    pollers = [];
    stopChatPoll();
  }

  function enterApp() {
    state.session = true;
    show($('login-view'), false);
    show($('app'), true);
    setConn('wait', 'Kapcsolódás…');
    /* the map was initialized while hidden; tell Leaflet the real size */
    map.invalidateSize();
    loadPois();
    startPolling();
  }

  function onSessionLost() {
    if (!state.session) return;
    state.session = false;
    stopPolling();
    state.knownIncidents = null;
    closeWitness();
    closeInvite();
    if (state.selectedId) deselectIncident();
    show($('app'), false);
    show($('login-view'), true);
    setMsg('login-msg', 'err', 'A munkamenet lejárt. Jelentkezz be újra.');
  }

  function setMsg(id, cls, text) {
    var node = $(id);
    node.className = 'msg' + (cls ? ' ' + cls : '');
    node.textContent = text || '';
  }

  var LOGIN_ERRORS = {
    too_many_attempts: 'Túl sok hibás próbálkozás. Várj negyed órát, és próbáld újra.',
    rate_limited: 'Túl sok kérés. Várj egy percet.',
    invalid_setup: 'Ez a beállító link lejárt, vagy már felhasználták. Kérj újat az üzemeltetőtől.',
    bad_code: 'A kód nem jó, vagy már lejárt. Írd be a mostanit.',
    dispatcher_disabled: 'A diszpécserrendszer ezen a szerveren ki van kapcsolva.',
    not_found: 'A diszpécser felület ezen a címen nem érhető el.',
    https_required: 'Ez a felület csak https:// címen működik.'
  };

  function loginError(err, unauthorized) {
    return LOGIN_ERRORS[err.message] || (err.status === 401 || err.status === 400 ? unauthorized : 'Nem sikerült: ' + err.message);
  }

  /** Shows the form this server uses (named accounts, or the local demo's token) and who is in. */
  function applySession(info) {
    var demo = info.mode === 'demo';
    state.demo = demo;
    show($('token-field'), demo);
    show($('account-fields'), !demo);
    show($('closed-note'), !demo);
    $('who').textContent = !demo && info.user ? info.user.organization + ' · ' + info.user.name : '';
    return !!info.user;
  }

  function checkSession() {
    return api('/api/dispatcher/session').then(applySession);
  }

  function login(btn) {
    var body = state.demo
      ? { token: $('token').value.trim() }
      : { email: $('login-email').value.trim(), password: $('login-password').value, code: $('login-code').value };
    if (state.demo ? !body.token : !(body.email && body.password && body.code)) {
      setMsg('login-msg', 'err', state.demo ? 'Add meg a tokent.' : 'Töltsd ki mindhárom mezőt.');
      return;
    }
    btn.disabled = true;
    setMsg('login-msg', '', '');
    api('/api/dispatcher/login', { method: 'POST', body: body }).then(checkSession).then(function () {
      $('token').value = $('login-password').value = $('login-code').value = '';
      enterApp();
    }).catch(function (err) {
      $('login-code').value = '';
      setMsg('login-msg', 'err', loginError(err, state.demo
        ? 'Hibás token. Próbáld újra.'
        : 'Az e-mail-cím, a jelszó vagy a kód nem jó. Egy kód csak egyszer használható, várd meg a következőt.'));
    }).finally(function () {
      btn.disabled = false;
    });
  }

  /* ---------------- one-time setup link (docs/DISPATCHER_ACCESS.md) ---------------- */

  var setupToken = null;

  function openSetup(token) {
    setupToken = token;
    api('/api/dispatcher/setup/start', { method: 'POST', body: { setupToken: token } }).then(function (info) {
      $('setup-name').textContent = info.name;
      $('setup-org').textContent = info.organization + ' · ' + info.email;
      $('setup-email').value = info.email;
      $('setup-secret').textContent = info.secret.replace(/(.{4})/g, '$1 ').trim();
      drawQr($('setup-qr'), info.otpauth);
      show($('login-form'), false);
      show($('setup-form'), true);
    }).catch(function (err) {
      setMsg('login-msg', 'err', loginError(err, LOGIN_ERRORS.invalid_setup));
    });
  }

  function finishSetup(btn) {
    var password = $('setup-password').value;
    if (password.length < 12) { setMsg('setup-msg', 'err', 'A jelszó legyen legalább 12 karakter.'); return; }
    if (password !== $('setup-password2').value) { setMsg('setup-msg', 'err', 'A két jelszó nem egyezik.'); return; }
    btn.disabled = true;
    setMsg('setup-msg', '', '');
    api('/api/dispatcher/setup/finish', { method: 'POST', body: { setupToken: setupToken, password: password, code: $('setup-code').value } })
      .then(checkSession)
      .then(function () {
        $('setup-form').reset();
        $('setup-secret').textContent = '';
        clear($('setup-qr'));
        show($('setup-form'), false);
        show($('login-form'), true);
        enterApp();
      }).catch(function (err) {
        setMsg('setup-msg', 'err', loginError(err, LOGIN_ERRORS.bad_code));
      }).finally(function () {
        btn.disabled = false;
      });
  }

  function logout() {
    api('/api/dispatcher/logout', { method: 'POST', body: {} }).catch(function () {}).finally(function () {
      state.session = true;   // so onSessionLost-style reset runs
      onSessionLost();
      setMsg('login-msg', '', '');
    });
  }

  /* ---------------- family bridge invite (DEMO, docs/DISPATCHER_BRIDGE.md) ---------------- */

  var BRIDGE_ERRORS = {
    bridge_disabled: 'A családhíd nincs bekapcsolva a szerveren (SF_DISPATCHER_DEMO=true kell).',
    public_url_missing: 'A szerveren nincs SAFEFRAME_API_BASE_URL, ezért nem lehet meghívó linket adni.'
  };

  function bridgeError(err) {
    return BRIDGE_ERRORS[err.message] || err.message;
  }

  function openInvite() {
    show($('invite-panel'), true);
    loadBridgeFamilies();
  }

  function closeInvite() {
    show($('invite-panel'), false);
  }

  function createInvite(btn) {
    btn.disabled = true;
    setMsg('invite-msg', '', '');
    api('/api/dispatcher/bridge/invite', { method: 'POST', body: {} }).then(function (data) {
      $('invite-link').value = data.link;
      $('invite-open').href = data.link;
      drawQr($('invite-qr'), data.link);
      $('invite-expiry').textContent = 'Lejár: ' + fmtTime(data.expiresAt);
      show($('invite-result'), true);
    }).catch(function (err) {
      if (err.status !== 401) setMsg('invite-msg', 'err', 'Nem sikerült: ' + bridgeError(err));
    }).finally(function () {
      btn.disabled = false;
    });
  }

  function copyInvite() {
    var text = $('invite-link').value;
    if (text) copyText(text, 'Meghívó link a vágólapon.');
  }

  function loadBridgeFamilies() {
    return api('/api/dispatcher/bridge/families').then(function (data) {
      renderBridgeFamilies(listFrom(data, 'families'));
    }).catch(function (err) {
      if (err.status === 401) return;
      renderBridgeFamilies([]);
      setMsg('invite-msg', 'err', bridgeError(err));
    });
  }

  function renderBridgeFamilies(families) {
    var list = $('bridge-families');
    clear(list);
    show($('bridge-families-empty'), families.length === 0);
    families.forEach(function (f) {
      var removed = f.state !== 'active';
      var item = el('li', 'bridge-family' + (removed ? ' bridge-family--removed' : ''));
      var info = el('div');
      info.appendChild(el('div', null, f.childName || 'A gyerek'));
      var meta = removed ? 'Eltávolítva' : 'Meghívva ' + relTime(f.joinedAt);
      if (!removed && f.lastSeenAt) meta += ' · utoljára elérve ' + relTime(f.lastSeenAt);
      info.appendChild(el('div', 'bridge-family__meta', meta));
      item.appendChild(info);
      if (!removed) {
        var btn = el('button', 'btn small ghost', 'Eltávolítás');
        btn.type = 'button';
        btn.addEventListener('click', function () { removeBridgeFamily(f, btn); });
        item.appendChild(btn);
      }
      list.appendChild(item);
    });
  }

  function removeBridgeFamily(f, btn) {
    if (!window.confirm('Kilépteted a diszpécsert a(z) „' + (f.childName || 'A gyerek') + '” családból? A kulcsát töröljük.')) return;
    btn.disabled = true;
    api('/api/dispatcher/bridge/families/' + encodeURIComponent(f.familyId), { method: 'DELETE' }).then(function (data) {
      toast(data && data.relayLeft === false
        ? 'A kulcs törölve, de a relé most nem érhető el; a következő lekérdezéskor kilép.'
        : 'A diszpécser kilépett a családból.');
      return loadBridgeFamilies();
    }).catch(function (err) {
      btn.disabled = false;
      if (err.status !== 401) toast('Nem sikerült: ' + bridgeError(err), true);
    });
  }

  /* ---------------- wiring ---------------- */

  function init() {
    /* login */
    $('login-form').addEventListener('submit', function (e) {
      e.preventDefault();
      login($('login-btn'));
    });
    $('setup-form').addEventListener('submit', function (e) {
      e.preventDefault();
      finishSetup($('setup-btn'));
    });
    $('logout-btn').addEventListener('click', logout);

    /* demo incident (two buttons: topbar + empty state) */
    $('demo-btn').addEventListener('click', function () { createDemoIncident(this); });
    $('demo-btn-2').addEventListener('click', function () { createDemoIncident(this); });

    /* family bridge invite */
    $('invite-btn').addEventListener('click', openInvite);
    $('invite-close').addEventListener('click', closeInvite);
    $('invite-panel').addEventListener('click', function (e) { if (e.target === this) closeInvite(); });
    $('invite-create').addEventListener('click', function () { createInvite(this); });
    $('invite-copy').addEventListener('click', copyInvite);

    /* witness QR */
    $('witness-btn').addEventListener('click', openWitnessPanel);
    $('witness-close').addEventListener('click', closeWitness);
    $('witness-panel').addEventListener('click', function (e) { if (e.target === this) closeWitness(); });
    $('witness-copy').addEventListener('click', function () { copyText(witnessLink(), 'Szemtanú link a vágólapon.'); });
    $('witness-open').addEventListener('click', function () {
      window.open(witnessLink(), 'szemtanu', 'popup,width=400,height=860');
      closeWitness();
    });

    /* detail navigation */
    $('back-btn').addEventListener('click', deselectIncident);

    /* resolve */
    $('take-btn').addEventListener('click', function () { caseAction(this, 'take'); });
    $('release-btn').addEventListener('click', function () { caseAction(this, 'release'); });
    $('resolve-btn').addEventListener('click', function () {
      show($('close-form'), $('close-form').classList.contains('hidden'));
      setMsg('resolve-msg', '', '');
    });
    $('close-cancel').addEventListener('click', function () { show($('close-form'), false); });
    $('close-form').addEventListener('submit', function (e) { e.preventDefault(); resolveSelected($('close-confirm')); });

    /* chat */
    $('chat-form').addEventListener('submit', function (e) {
      e.preventDefault();
      var input = $('chat-input');
      var text = input.value.trim();
      if (!text) return;
      input.value = '';
      sendChat(text);
    });

    /* legend layer toggles */
    Array.prototype.forEach.call(document.querySelectorAll('#legend input[data-layer]'), function (cb) {
      cb.addEventListener('change', function () {
        var group = poiLayers[cb.getAttribute('data-layer')];
        if (!group) return;
        if (cb.checked) map.addLayer(group); else map.removeLayer(group);
      });
    });

    /* mobile bottom sheet */
    $('sheet-handle').addEventListener('click', function () {
      $('sidebar').classList.toggle('expanded');
    });

    /* lightbox */
    $('lightbox').addEventListener('click', function () { show($('lightbox'), false); });
    document.addEventListener('keydown', function (e) {
      if (e.key === 'Escape') {
        show($('lightbox'), false);
        closeInvite();
        closeWitness();
        if (state.selectedId && window.innerWidth <= 920) $('sidebar').classList.remove('expanded');
      }
    });

    /* back from another window: catch up at once */
    document.addEventListener('visibilitychange', function () {
      if (!document.hidden && state.session) { pollIncidents(); if (state.selectedId) pollChat(); }
    });

    /* a setup link: the token leaves the address bar (and the history) at once */
    var setup = /^#beallitas=([A-Za-z0-9_-]+)$/.exec(location.hash);
    if (setup) window.history.replaceState(null, '', location.pathname);

    /* session probe: a valid cookie skips the login form */
    checkSession().then(function (signedIn) {
      if (setup) openSetup(setup[1]);
      else if (signedIn) enterApp();
    }).catch(function (err) {
      setMsg('login-msg', 'err', loginError(err, 'A szerver nem érhető el: ' + err.message));
    });
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', init);
  } else {
    init();
  }
})();

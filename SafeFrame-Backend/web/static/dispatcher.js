/* SafeFrame Diszpécser dashboard (web/dispatcher.html -> /dispatcher).
   Vanilla JS, no build step. Talks to the dispatcher backend API (see
   docs/DISPATCHER_API_CONTRACT.md): session-cookie login, POI layers, SOS
   incidents (5 s poll), simulated units (2 s poll, CSS-smoothed movement),
   incident detail with dispatch + witness reports, chat (3 s poll) and a
   demo-incident generator for the jury.
   Every string that comes from the backend is placed with textContent, never
   innerHTML, so a malicious payload cannot inject markup. */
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
      if (res.status === 401) {
        onSessionLost();
        throw new ApiError('unauthorized', 401);
      }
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
    units: [],
    selectedId: null,
    detail: null,          // { incident, witnessReports, assignedUnits }
    detailJson: '',        // last rendered detail, to avoid pointless re-renders
    chatJson: '',
    pois: { hospital: [], police: [], ambulance: [] }
  };

  var UNIT_STATUS_HU = {
    en_route: 'Úton',
    on_scene: 'Helyszínen',
    returning: 'Visszatér',
    available: 'Elérhető',
    busy: 'Foglalt',
    offline: 'Kikapcsolva'
  };

  var INCIDENT_STATUS_HU = {
    active: 'Aktív',
    dispatched: 'Egység úton',
    resolved: 'Lezárt',
    closed: 'Lezárt'
  };

  function unitStatusHu(s) { return UNIT_STATUS_HU[s] || s || '—'; }
  function incidentStatusHu(s) { return INCIDENT_STATUS_HU[s] || s || '—'; }
  function incidentStatusClass(s) {
    if (s === 'active') return 'chip--active';
    if (s === 'dispatched') return 'chip--dispatched';
    if (s === 'resolved' || s === 'closed') return 'chip--resolved';
    return '';
  }

  /* ---------------- map ---------------- */

  var map = L.map('map', {
    center: [47.1, 19.5],   // Magyarország közepe
    zoom: 7,
    minZoom: 6,
    maxZoom: 18,
    zoomControl: true
  });

  L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', {
    maxZoom: 19,
    attribution: '&copy; <a href="https://www.openstreetmap.org/copyright" target="_blank" rel="noopener">OpenStreetMap</a> közreműködők'
  }).addTo(map);

  var layers = {
    hospital: L.layerGroup().addTo(map),
    police: L.layerGroup().addTo(map),
    ambulance: L.layerGroup().addTo(map),
    incidents: L.layerGroup().addTo(map),
    units: L.layerGroup().addTo(map),
    witnesses: L.layerGroup().addTo(map)
  };

  /* ----- marker icons (inline SVG / emoji, no image files) ----- */

  function divIcon(html, size, anchor) {
    return L.divIcon({ html: html, className: 'sf-divicon', iconSize: size, iconAnchor: anchor });
  }

  var ICON_HOSPITAL = divIcon(
    '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 26 26" width="26" height="26">' +
    '<circle cx="13" cy="13" r="11.5" fill="#f1ebdf" stroke="#0e1310" stroke-opacity="0.3"/>' +
    '<path d="M13 6.5v13M6.5 13h13" stroke="#d64545" stroke-width="5" stroke-linecap="round"/></svg>',
    [26, 26], [13, 13]);

  var ICON_POLICE = divIcon(
    '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 26 26" width="26" height="26">' +
    '<path d="M13 1.8l9.2 3.1v7.2c0 6-4.1 9.7-9.2 12.1-5.1-2.4-9.2-6.1-9.2-12.1V4.9z" fill="#3b82c4" stroke="#f1ebdf" stroke-width="1.4"/>' +
    '<path d="M13 6.6l1.7 3.5 3.8.5-2.8 2.6.7 3.8-3.4-1.9-3.4 1.9.7-3.8-2.8-2.6 3.8-.5z" fill="#f1ebdf"/></svg>',
    [26, 26], [13, 13]);

  var ICON_AMBULANCE = divIcon(
    '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 26 26" width="26" height="26">' +
    '<rect x="2.2" y="2.2" width="21.6" height="21.6" rx="6" fill="#2e7d4f" stroke="#f1ebdf" stroke-width="1.4"/>' +
    '<path d="M13 7v12M7 13h12" stroke="#ffffff" stroke-width="4.4" stroke-linecap="round"/></svg>',
    [26, 26], [13, 13]);

  var ICON_WITNESS = divIcon('<div class="witness-marker">📷</div>', [30, 30], [15, 15]);

  function sosIcon(resolved) {
    return divIcon(
      '<div class="sos-marker' + (resolved ? ' sos-marker--resolved' : '') + '">' +
      '<span class="sos-ring"></span><span class="sos-core"></span></div>',
      [26, 26], [13, 13]);
  }

  function unitIcon(type) {
    var emoji = type === 'ambulance' ? '🚑' : '🚓';
    return divIcon('<div class="unit-marker unit-marker--' + (type === 'ambulance' ? 'ambulance' : 'police') + '">' + emoji + '</div>', [30, 30], [15, 15]);
  }

  var POI_ICONS = { hospital: ICON_HOSPITAL, police: ICON_POLICE, ambulance: ICON_AMBULANCE };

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
      }).catch(function (err) {
        if (err.status !== 401) console.warn('POI betöltés sikertelen (' + type + '):', err.message);
      });
    });
  }

  function renderPois(type) {
    var group = layers[type];
    group.clearLayers();
    state.pois[type].forEach(function (p) {
      var lat = Number(p.lat), lng = Number(p.lng);
      if (!isFinite(lat) || !isFinite(lng)) return;
      var marker = L.marker([lat, lng], { icon: POI_ICONS[type], keyboard: false });
      var tip = el('div');
      tip.appendChild(el('b', null, p.name || type));
      if (p.address) tip.appendChild(el('div', null, p.address));
      marker.bindTooltip(tip, { direction: 'top', offset: [0, -12] });
      marker.addTo(group);
    });
  }

  /* ---------------- incidents (5 s poll) ---------------- */

  var incidentMarkers = new Map();   // id -> L.Marker

  function pollIncidents() {
    return api('/api/dispatcher/incidents').then(function (data) {
      state.incidents = listFrom(data, 'incidents');
      setConn('ok', 'Élő');
      renderIncidentList();
      renderIncidentMarkers();
      if (state.selectedId) {
        var stillThere = state.incidents.some(function (i) { return i.id === state.selectedId; });
        if (stillThere) loadDetail(state.selectedId, true);
      }
    }).catch(function (err) {
      if (err.status !== 401) setConn('err', 'Kapcsolat hiba');
    });
  }

  function renderIncidentList() {
    var list = $('incident-list');
    clear(list);
    var active = state.incidents.filter(function (i) { return i.status !== 'resolved' && i.status !== 'closed'; });
    $('incident-count').textContent = String(active.length);
    show($('list-empty'), active.length === 0);

    active.forEach(function (inc) {
      var item = el('button', 'incident-item' + (inc.id === state.selectedId ? ' incident-item--selected' : ''));
      item.type = 'button';
      var top = el('div', 'incident-item__top');
      top.appendChild(el('span', 'incident-item__alias', inc.childName || inc.childName || inc.childAlias || inc.alias || 'Ismeretlen'));
      var chip = el('span', 'chip ' + incidentStatusClass(inc.status), incidentStatusHu(inc.status));
      top.appendChild(chip);
      top.appendChild(el('span', 'incident-item__time', relTime(inc.timestamp || inc.createdAt)));
      item.appendChild(top);
      item.appendChild(el('div', 'incident-item__place', inc.address || inc.place || (Number(inc.lat).toFixed(4) + ', ' + Number(inc.lon).toFixed(4))));
      var unitCount = (inc.assignedUnits && inc.assignedUnits.length) || inc.unitCount || 0;
      if (unitCount > 0) item.appendChild(el('div', 'incident-item__units', '🚓🚑 ' + unitCount + ' egység rendelve'));
      item.addEventListener('click', function () { selectIncident(inc.id); });
      list.appendChild(item);
    });
  }

  function renderIncidentMarkers() {
    var seen = new Set();
    state.incidents.forEach(function (inc) {
      var lat = Number(inc.lat), lng = Number(inc.lon);
      if (!isFinite(lat) || !isFinite(lng)) return;
      seen.add(inc.id);
      var resolved = inc.status === 'resolved' || inc.status === 'closed';
      var marker = incidentMarkers.get(inc.id);
      if (!marker) {
        marker = L.marker([lat, lng], { icon: sosIcon(resolved), zIndexOffset: 800 });
        marker.on('click', function () { selectIncident(inc.id); });
        marker.addTo(layers.incidents);
        incidentMarkers.set(inc.id, marker);
      } else {
        marker.setLatLng([lat, lng]);
        marker.setIcon(sosIcon(resolved));
      }
      var tip = el('div');
      tip.appendChild(el('b', null, '🚨 SOS – ' + (inc.childName || inc.childAlias || inc.alias || 'Ismeretlen')));
      tip.appendChild(el('div', null, inc.address || ''));
      tip.appendChild(el('div', null, incidentStatusHu(inc.status) + ' · ' + relTime(inc.timestamp || inc.createdAt)));
      marker.bindTooltip(tip, { direction: 'top', offset: [0, -12] });
    });
    incidentMarkers.forEach(function (marker, id) {
      if (!seen.has(id)) {
        layers.incidents.removeLayer(marker);
        incidentMarkers.delete(id);
      }
    });
  }

  /* ---------------- units (2 s poll, smooth movement) ---------------- */

  var unitMarkers = new Map();       // id -> L.Marker

  function pollUnits() {
    return api('/api/dispatcher/units').then(function (data) {
      state.units = listFrom(data, 'units');
      renderUnits();
    }).catch(function (err) {
      if (err.status !== 401) console.warn('Egység frissítés sikertelen:', err.message);
    });
  }

  function unitTooltip(u) {
    var tip = el('div');
    tip.appendChild(el('b', null, (u.type === 'ambulance' ? '🚑 Mentő ' : '🚓 Rendőr ') + (u.label || u.id)));
    tip.appendChild(el('div', null, 'Státusz: ' + unitStatusHu(u.status)));
    if (u.baseName) tip.appendChild(el('div', null, 'Bázis: ' + u.baseName));
    if (u.speedKmh) tip.appendChild(el('div', null, 'Sebesség: ' + Math.round(u.speedKmh) + ' km/h'));
    if (u.remainingKm !== undefined && u.remainingKm !== null) {
      tip.appendChild(el('div', null, 'Hátralévő: ' + u.remainingKm + ' km'));
    }
    if (u.etaMin !== undefined && u.etaMin !== null) {
      var etaEl = el('div', 'unit-eta', '⏱️ ETA: ' + u.etaMin + ' perc');
      etaEl.style.fontWeight = 'bold';
      etaEl.style.color = u.etaMin <= 3 ? '#d64545' : '#2e7d4f';
      tip.appendChild(etaEl);
    }
    if (u.incidentId) tip.appendChild(el('div', null, 'Incidens: ' + u.incidentId));
    return tip;
  }

  var unitRoutes = new Map();  // id -> L.Polyline

  function renderUnits() {
    var seen = new Set();
    state.units.forEach(function (u) {
      var lat = Number(u.lat), lng = Number(u.lon);
      if (!isFinite(lat) || !isFinite(lng)) return;
      seen.add(u.id);
      var marker = unitMarkers.get(u.id);
      if (!marker) {
        marker = L.marker([lat, lng], { icon: unitIcon(u.type), zIndexOffset: 500, keyboard: false });
        marker.bindTooltip(unitTooltip(u), { direction: 'top', offset: [0, -14] });
        marker.addTo(layers.units);
        unitMarkers.set(u.id, marker);
      } else {
        marker.setLatLng([lat, lng]);
        marker.setTooltipContent(unitTooltip(u));
      }
      // Draw the planned route as a dashed polyline
      if (u.route && Array.isArray(u.route) && u.route.length > 1) {
        var routeLatLngs = u.route.map(function (wp) {
          return [Number(wp.lat), Number(wp.lon !== undefined ? wp.lon : wp.lng)];
        }).filter(function (ll) { return isFinite(ll[0]) && isFinite(ll[1]); });
        if (routeLatLngs.length > 1) {
          var existing = unitRoutes.get(u.id);
          if (existing) {
            existing.setLatLngs(routeLatLngs);
          } else {
            var color = u.type === 'ambulance' ? '#2e7d4f' : '#3b82c4';
            var poly = L.polyline(routeLatLngs, {
              color: color,
              weight: 3,
              opacity: 0.6,
              dashArray: '8, 6',
              lineCap: 'round'
            }).addTo(layers.units);
            unitRoutes.set(u.id, poly);
          }
        }
      }
    });
    unitMarkers.forEach(function (marker, id) {
      if (!seen.has(id)) {
        layers.units.removeLayer(marker);
        unitMarkers.delete(id);
        var route = unitRoutes.get(id);
        if (route) { layers.units.removeLayer(route); unitRoutes.delete(id); }
      }
    });
    renderDetailUnits();
  }

  /* ---------------- incident detail ---------------- */

  function selectIncident(id) {
    state.selectedId = id;
    state.detailJson = '';
    state.chatJson = '';
    show($('list-view'), false);
    show($('detail-view'), true);
    $('sidebar').scrollTop = 0;
    renderIncidentList();

    var inc = state.incidents.find(function (i) { return i.id === id; });
    if (inc && isFinite(Number(inc.lat)) && isFinite(Number(inc.lon))) {
      map.flyTo([Number(inc.lat), Number(inc.lon)], Math.max(map.getZoom(), 14), { duration: 0.9 });
    }
    loadDetail(id, false);
    startChatPoll();
    if (window.innerWidth <= 920) $('sidebar').classList.add('expanded');
  }

  function deselectIncident() {
    state.selectedId = null;
    state.detail = null;
    stopChatPoll();
    layers.witnesses.clearLayers();
    show($('detail-view'), false);
    show($('list-view'), true);
    renderIncidentList();
    $('sidebar').classList.remove('expanded');
  }

  function loadDetail(id, quiet) {
    return api('/api/dispatcher/incidents/' + encodeURIComponent(id)).then(function (data) {
      var inc = (data && data.incident) || data || {};
      var witnesses = listFrom(data, 'witnessReports');
      if (!witnesses.length && data) witnesses = listFrom(data, 'witnesses');
      if (!witnesses.length && inc) witnesses = listFrom(inc, 'witnessReports');
      var assigned = listFrom(data, 'assignedUnits');
      if (!assigned.length && data) assigned = listFrom(data, 'units');
      state.detail = { incident: inc, witnessReports: witnesses, assignedUnits: assigned };
      renderDetail(quiet);
      renderWitnessMarkers();
    }).catch(function (err) {
      if (err.status !== 401 && !quiet) toast('A részletek betöltése nem sikerült: ' + err.message, true);
    });
  }

  function renderDetail(quiet) {
    var d = state.detail;
    if (!d) return;
    var inc = d.incident;

    /* Re-render only when something actually changed, so the panel does not
       flicker on every 5 s poll while the dispatcher is reading it. */
    var json = JSON.stringify([inc, d.assignedUnits, d.witnessReports]);
    if (quiet && json === state.detailJson) return;
    state.detailJson = json;

    $('d-alias').textContent = inc.childName || inc.childAlias || inc.alias || 'Ismeretlen';
    var chip = $('d-status');
    chip.className = 'chip ' + incidentStatusClass(inc.status);
    chip.textContent = incidentStatusHu(inc.status);
    $('d-place').textContent = inc.address || inc.place ||
      (isFinite(Number(inc.lat)) ? Number(inc.lat).toFixed(5) + ', ' + Number(inc.lon).toFixed(5) : '—');
    $('d-time').textContent = fmtTime(inc.timestamp || inc.createdAt) +
      ((inc.timestamp || inc.createdAt) ? ' (' + relTime(inc.timestamp || inc.createdAt) + ')' : '');
    $('d-type').textContent = inc.signalType === 'witness' ? 'Szemtanú jelzés' :
      (inc.type === 'demo' || inc.demo ? 'Demo SOS (szimulált)' : 'SOS riasztás');
    show($('d-message'), !!inc.message);
    if (inc.message) $('d-message').textContent = inc.message;

    renderDetailUnits();
    renderWitnessList();
  }

  function renderDetailUnits() {
    var list = $('d-units');
    if (!list) return;
    var d = state.detail;
    var mine = [];
    if (d) {
      var id = state.selectedId;
      /* assigned units from the detail answer, plus live units pointing at this incident */
      mine = d.assignedUnits.slice();
      state.units.forEach(function (u) {
        if (u.incidentId === id && !mine.some(function (m) { return m.id === u.id; })) mine.push(u);
      });
    }
    clear(list);
    mine.forEach(function (u) {
      var row = el('li', 'unit-row');
      row.appendChild(el('span', null, (u.type === 'ambulance' ? '🚑' : '🚓') + ' ' + (u.label || u.id)));
      var st = el('span', 'unit-row__status unit-row__status--' + (u.status || ''), unitStatusHu(u.status));
      row.appendChild(st);
      list.appendChild(row);
    });
  }

  /* ---------------- witness reports ---------------- */

  function renderWitnessList() {
    var list = $('d-witness');
    var d = state.detail;
    clear(list);
    var reports = d ? d.witnessReports : [];
    show($('d-witness-empty'), reports.length === 0);
    reports.forEach(function (w) {
      var item = el('button', 'witness-item');
      item.type = 'button';
      var photo = resolveUrl(w.photoUrl || w.photo || w.imageUrl);
      if (photo) {
        var img = el('img');
        img.src = photo;
        img.alt = 'Szemtanú fotó';
        img.loading = 'lazy';
        item.appendChild(img);
      }
      var body = el('div', 'witness-item__body');
      body.appendChild(el('div', 'witness-item__desc', w.description || w.text || 'Szemtanú jelentés'));
      var meta = [relTime(w.createdAt)];
      if (w.address) meta.push(w.address);
      else if (isFinite(Number(w.lat))) meta.push(Number(w.lat).toFixed(4) + ', ' + Number(wLon(w)).toFixed(4));
      body.appendChild(el('div', 'witness-item__meta', meta.filter(Boolean).join(' · ')));
      item.appendChild(body);
      item.addEventListener('click', function () { openWitness(w); });
      list.appendChild(item);
    });
  }

  /** The API sends `lon`; older payloads had `lng`. */
  function wLon(w) {
    return w.lon !== undefined ? w.lon : w.lng;
  }

  function renderWitnessMarkers() {
    layers.witnesses.clearLayers();
    var d = state.detail;
    if (!d) return;
    d.witnessReports.forEach(function (w) {
      var lat = Number(w.lat), lng = Number(wLon(w));
      if (!isFinite(lat) || !isFinite(lng)) return;
      var marker = L.marker([lat, lng], { icon: ICON_WITNESS, zIndexOffset: 600 });
      marker.on('click', function () { openWitness(w); });
      var tip = el('div');
      tip.appendChild(el('b', null, '📷 Szemtanú jelentés'));
      tip.appendChild(el('div', null, w.description || ''));
      marker.bindTooltip(tip, { direction: 'top', offset: [0, -14] });
      marker.addTo(layers.witnesses);
    });
  }

  function openWitness(w) {
    var photo = resolveUrl(w.photoUrl || w.photo || w.imageUrl);
    if (isFinite(Number(w.lat)) && isFinite(Number(wLon(w)))) {
      map.flyTo([Number(w.lat), Number(wLon(w))], Math.max(map.getZoom(), 15), { duration: 0.7 });
    }
    if (photo) {
      $('lightbox-img').src = photo;
      $('lightbox-cap').textContent = w.description || 'Szemtanú fotó';
      show($('lightbox'), true);
    } else if (w.description) {
      toast(w.description);
    }
  }

  /* ---------------- dispatch ---------------- */

  function dispatch(unitType, count, btn) {
    var id = state.selectedId;
    if (!id) return;
    var msg = $('dispatch-msg');
    msg.className = 'msg';
    msg.textContent = '';
    btn.disabled = true;
    api('/api/dispatcher/incidents/' + encodeURIComponent(id) + '/dispatch', {
      method: 'POST',
      body: { unitType: unitType, count: count }
    }).then(function () {
      msg.className = 'msg ok';
      msg.textContent = count + ' × ' + (unitType === 'police' ? 'rendőr' : 'mentő') + ' egység riasztva.';
      loadDetail(id, true);
      pollUnits();
      pollIncidents();
    }).catch(function (err) {
      if (err.status === 401) return;
      msg.className = 'msg err';
      msg.textContent = 'A küldés nem sikerült: ' + err.message;
    }).finally(function () {
      btn.disabled = false;
    });
  }

  /* ---------------- chat (3 s poll while a detail is open) ---------------- */

  var chatTimer = null;

  function startChatPoll() {
    stopChatPoll();
    pollChat();
    chatTimer = setInterval(function () {
      if (!document.hidden && state.selectedId) pollChat();
    }, 3000);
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
      renderChat(messages);
      if (stick) list.scrollTop = list.scrollHeight;
    }).catch(function (err) {
      if (err.status !== 401) console.warn('Chat frissítés sikertelen:', err.message);
    });
  }

  function renderChat(messages) {
    var list = $('d-chat');
    clear(list);
    if (!messages.length) {
      list.appendChild(el('li', 'empty-small', 'Még nincs üzenet. Írj a családnak vagy a szemtanúnak!'));
      return;
    }
    messages.forEach(function (m) {
      // API: { id, senderType: 'dispatcher' | 'witness' | 'family', senderName, message, createdAt }
      var kind = m.senderType || m.from || m.sender;
      var mine = kind === 'dispatcher' || m.direction === 'out';
      var row = el('li', 'chat-row ' + (mine ? 'chat-row--dispatcher' : 'chat-row--other'));
      var fallback = mine ? 'Diszpécser' : (kind === 'witness' ? 'Szemtanú' : (kind === 'system' ? 'Rendszer' : 'Család'));
      var author = m.senderName || m.author || m.authorLabel || fallback;
      if (kind === 'family' && m.senderName) author = m.senderName + ' (család)';
      row.appendChild(el('div', 'chat-row__meta', author + ' · ' + fmtTime(m.createdAt)));
      row.appendChild(el('div', null, m.message || m.text || ''));
      list.appendChild(row);
    });
  }

  function sendChat(text) {
    var id = state.selectedId;
    if (!id || !text) return;
    api('/api/dispatcher/incidents/' + encodeURIComponent(id) + '/chat', {
      method: 'POST',
      body: { message: text }
    }).then(function () {
      state.chatJson = '';
      pollChat();
    }).catch(function (err) {
      if (err.status !== 401) toast('Az üzenet küldése nem sikerült: ' + err.message, true);
    });
  }

  /* ---------------- demo incident ---------------- */

  function createDemoIncident(btn) {
    btn.disabled = true;
    api('/api/dispatcher/demo-incident', { method: 'POST', body: {} }).then(function (data) {
      var inc = (data && data.incident) || data;
      toast('Demo incidens létrehozva' + (inc && (inc.address || inc.city) ? ': ' + (inc.address || inc.city) : '') + '.');
      return pollIncidents().then(function () {
        if (inc && inc.id) selectIncident(inc.id);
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
    pollers.push(setInterval(function () { if (!document.hidden) pollIncidents(); }, 5000));
    pollers.push(setInterval(function () { if (!document.hidden) pollUnits(); }, 2000));
    pollIncidents();
    pollUnits();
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
    setTimeout(function () { map.invalidateSize(); }, 60);
    loadPois();
    startPolling();
  }

  function onSessionLost() {
    if (!state.session) return;
    state.session = false;
    stopPolling();
    show($('app'), false);
    show($('login-view'), true);
    setMsg('login-msg', 'err', 'A munkamenet lejárt. Jelentkezz be újra.');
  }

  function setMsg(id, cls, text) {
    var node = $(id);
    node.className = 'msg' + (cls ? ' ' + cls : '');
    node.textContent = text || '';
  }

  function login(token, btn) {
    btn.disabled = true;
    setMsg('login-msg', '', '');
    api('/api/dispatcher/login', { method: 'POST', body: { token: token } }).then(function () {
      $('token').value = '';
      enterApp();
    }).catch(function (err) {
      if (err.status === 401) setMsg('login-msg', 'err', 'Hibás token. Próbáld újra.');
      else setMsg('login-msg', 'err', 'A belépés nem sikerült: ' + err.message);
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
    if (!text) return;
    var done = function () { toast('Meghívó link a vágólapon.'); };
    if (navigator.clipboard && navigator.clipboard.writeText) {
      navigator.clipboard.writeText(text).then(done, function () { $('invite-link').select(); });
    } else {
      $('invite-link').select();
    }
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
      var token = $('token').value.trim();
      if (!token) { setMsg('login-msg', 'err', 'Add meg a tokent.'); return; }
      login(token, $('login-btn'));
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

    /* detail navigation */
    $('back-btn').addEventListener('click', deselectIncident);

    /* dispatch buttons */
    Array.prototype.forEach.call(document.querySelectorAll('.dispatch-btn'), function (btn) {
      btn.addEventListener('click', function () {
        dispatch(btn.getAttribute('data-unit'), Number(btn.getAttribute('data-count')), btn);
      });
    });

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
        var group = layers[cb.getAttribute('data-layer')];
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
        if (state.selectedId && window.innerWidth <= 920) $('sidebar').classList.remove('expanded');
      }
    });

    /* session probe: a valid cookie skips the login form */
    api('/api/dispatcher/incidents').then(function (data) {
      state.incidents = listFrom(data, 'incidents');
      enterApp();
      renderIncidentList();
      renderIncidentMarkers();
      setConn('ok', 'Élő');
    }).catch(function (err) {
      if (err.status === 401) {
        setMsg('login-msg', '', '');   // no session yet: just the form, no error text
      } else {
        setMsg('login-msg', 'err', 'A szerver nem érhető el: ' + err.message);
      }
    });
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', init);
  } else {
    init();
  }
})();

/* SafeFrame demo page (relay 1.17.0, /demo): draws the simulated family of demo-model.js.

   Two phones and a test panel. Everything runs in this tab: no fetch, no storage, no tracking
   (the route's Content-Security-Policy has connect-src 'none'). Motion follows the site's rule:
   nothing loops, each transition plays once after a click, and "Animációk eltávolítása" or the
   system's reduced-motion setting shows final states. No inline styles (the CSP forbids them):
   computed values go into SVG attributes or CSS custom properties set through the CSSOM. */
/* global window, document, setTimeout, setInterval, clearInterval */
(function () {
  'use strict';

  const SF = window.SafeFrameDemo;
  if (!SF || !window.SafeFrameRing) return;
  const demo = SF.create();
  // The light behind the phones (demo-aura.js); the demo is complete without it.
  const light = window.SafeFrameLight || { set() {}, pass() {}, plate() {} };
  const $ = (id) => document.getElementById(id);

  // ---------------- the app's own words (res/values/strings.xml) ----------------
  const REASON = { HOMEWORK: 'Házi feladat', FINISH_GAME: 'Befejezem a játékot', TALKING: 'Beszélgetek', MUSIC_SPORT: 'Zene / edzés', READING: 'Olvasok', FAMILY: 'Családi program' };
  const SIGNAL = {
    BULLYING: 'Zaklatás', GROOMING: 'Gyanús közeledés', PERSONAL_DATA: 'Személyes adat megosztása', SELF_HARM: 'Önbántás',
    EXPLICIT_IMAGE: 'Felnőtt tartalom a képernyőn', LIMIT_REACHED: 'Elfogyott a napi idő', SOS: 'SOS a gyerektől',
  };
  const SEVERITY = { HIGH: 'Magas kockázat', MEDIUM: 'Figyelmet érdemel', LOW: 'Tájékoztatás' };
  const NUDGE = {
    BULLYING: 'Biztos elküldöd? Így hangzik annak, aki megkapja.',
    GROOMING: 'Ezt nem szabad elküldeni — nem jó ilyet írni, kérni vagy titkolózni. Gondold át, mielőtt elküldöd!',
    PERSONAL_DATA: 'Ezt csak olyannak add meg, akit a valóságban is ismersz',
    SELF_HARM: 'Nem vagy egyedül. Ha most nehéz, a Kék Vonal ingyen hívható: 116-111.',
  };
  const FREQ = {
    REALTIME: ['Folyamatos', 'Másodpercenként 2–8-szor, a mozgástól függően'],
    BALANCED: ['Kiegyensúlyozott', 'Legfeljebb másodpercenként kétszer'],
    SAVER: ['Takarékos', 'Másodpercenként egyszer'],
    LOW: ['Ritka', 'Kétmásodpercenként'],
  };
  const HOP = { 'child>relay': ['Gyerek', 'szerver'], 'relay>parent': ['szerver', 'Szülő'], 'parent>relay': ['Szülő', 'szerver'], 'relay>child': ['szerver', 'Gyerek'] };
  const TYPE = {
    heartbeat: 'állapot (heartbeat)', time_request: 'kérés: több idő', time_answer: 'válasz a kérésre', signal: 'jelzés',
    limits_update: 'új időkeret', protection_update: 'képernyővédelem beállítása', child_settings: 'a gyerek telefonjának beállításai',
    quick_action: 'gyors művelet: +15 perc', pause_request: 'kérés: leállítás', pause_answer: 'válasz a leállításra',
    sos_incident: 'SOS esemény', sos_response: 'válasz az SOS-re', sos_resolve: 'az SOS lezárása',
  };
  const SEES = [
    'Mennyi ideig van nyitva egy app',
    'Írás közben: bántás, titkolózás, személyes adatok, önbántás',
    'Ha a szülő bekapcsolja: felnőtt tartalmú képek a kiválasztott appokban. Az AI a telefonon fut, a képet senki nem látja.',
  ];
  const NEVER = [
    'Üzenetek és begépelt szöveg',
    'Képernyőképek, fotók, videók: semmi nem mentődik és nem megy el. Az AI csak a memóriában nézi a képernyőt.',
    'Jelszavak és jelszómezők',
  ];

  // ---------------- drawn pictures (the site's hero feed) ----------------
  const ART = [
    '<svg viewBox="0 0 100 74" preserveAspectRatio="xMidYMid slice" aria-hidden="true"><rect width="100" height="74" fill="#e9e8df"/><path d="M0 54 Q50 44 100 52 V74 H0Z" fill="#93a275"/><path d="M0 62 Q50 56 100 62 V74 H0Z" fill="#7b8d60"/><rect x="58" y="34" width="3" height="18" fill="#4b4637"/><ellipse cx="60" cy="30" rx="17" ry="11" fill="#58694a"/><ellipse cx="51" cy="34" rx="9" ry="7" fill="#4c5c40"/></svg>',
    '<svg viewBox="0 0 100 74" preserveAspectRatio="xMidYMid slice" aria-hidden="true"><rect width="100" height="74" fill="#cdbfa9"/><g transform="rotate(-8 50 35)"><rect x="20" y="12" width="60" height="44" rx="2" fill="#f1ece0"/><path d="M50 12v44" stroke="#d9cdb8"/><path d="M27 24h17M27 30h15M56 24h17M56 30h13M56 36h16" stroke="#cbbfa9" stroke-width="1.5"/></g><path d="M64 60 86 46" stroke="#6b7f5b" stroke-width="3" stroke-linecap="round"/></svg>',
    '<svg viewBox="0 0 100 74" preserveAspectRatio="xMidYMid slice" aria-hidden="true"><rect width="100" height="74" fill="#e4e6dd"/><circle cx="72" cy="22" r="10" fill="#efe2c6"/><path d="M0 48 Q30 34 58 44 T100 40 V74 H0Z" fill="#9aa889"/><path d="M0 60 Q44 50 100 58 V74 H0Z" fill="#6b7f5b"/></svg>',
    '<svg viewBox="0 0 100 74" preserveAspectRatio="xMidYMid slice" aria-hidden="true"><rect width="100" height="74" fill="#ebe4d6"/><rect x="18" y="48" width="66" height="10" rx="2" fill="#b89c79"/><rect x="24" y="38" width="58" height="10" rx="2" fill="#7e8f6a"/><rect x="20" y="29" width="62" height="9" rx="2" fill="#d6c3a5"/><path d="M26 33h40" stroke="#efe6d6" stroke-width="1.4"/></svg>',
    '<svg viewBox="0 0 100 74" preserveAspectRatio="xMidYMid slice" aria-hidden="true"><rect width="100" height="74" fill="#e9dfcf"/><circle cx="30" cy="30" r="24" fill="#c9a27f"/><circle cx="72" cy="52" r="26" fill="#8fa07c"/><circle cx="58" cy="22" r="14" fill="#d8b896"/></svg>',
    '<svg viewBox="0 0 100 74" preserveAspectRatio="xMidYMid slice" aria-hidden="true"><rect width="100" height="74" fill="#ded3c0"/><path d="M50 18 Q32 11 14 16 V54 Q32 50 50 56Z" fill="#f6f1e5"/><path d="M50 18 Q68 11 86 16 V54 Q68 50 50 56Z" fill="#efe8d9"/><path d="M20 26q12-3 24 1M20 32q12-3 24 1M20 38q12-3 24 1M56 27q12-4 24-1M56 33q12-4 24-1" stroke="#cfc3ae" stroke-width="1.2" fill="none"/></svg>',
  ];
  // The simulated adult picture: a labelled pattern, never a photo.
  const SAMPLE = '<svg viewBox="0 0 100 74" preserveAspectRatio="xMidYMid slice" aria-hidden="true"><defs><pattern id="sfstripe" width="8" height="8" patternUnits="userSpaceOnUse" patternTransform="rotate(45)"><rect width="8" height="8" fill="#e8c9b4"/><rect width="4" height="8" fill="#d9a88a"/></pattern></defs><rect width="100" height="74" fill="url(#sfstripe)"/><rect x="24" y="22" width="52" height="30" rx="6" fill="#fbf6ee"/><text x="50" y="42" text-anchor="middle" font-family="Inter, Arial, sans-serif" font-size="14" font-weight="700" fill="#934731">18+ minta</text></svg>';

  // ---------------- helpers ----------------
  const esc = (s) => String(s).replace(/[&<>"']/g, (ch) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[ch]);
  const hm = (clock) => `${Math.floor(clock / 60)}:${String(clock % 60).padStart(2, '0')}`;
  const icon = (id, cls) => `<svg class="ic${cls ? ` ${cls}` : ''}" aria-hidden="true"><use href="#${id}"/></svg>`;
  function greeting(clock) {
    if (clock < 5 * 60) return 'Jó éjt';
    if (clock < 10 * 60) return 'Jó reggelt';
    if (clock < 18 * 60) return 'Szia';
    if (clock < 22 * 60) return 'Jó estét';
    return 'Jó éjt';
  }
  function inFlight(c, type) {
    const st = demo.state;
    return st.parentOut.some((e) => e.childId === c.id && e.type === type) || c.toChild.some((e) => e.type === type);
  }

  // ---------------- page state that is not the family's ----------------
  const reduceQuery = window.matchMedia ? window.matchMedia('(prefers-reduced-motion: reduce)') : null;
  const ui = {
    phone: 'kid',
    group: 'kep',
    wireSeen: 0,
    plates: 0,
    tab: 'today',
    sub: null,      // the page opened on top of the parent's tab
    os: 'android',  // the parent's phone: 'android' or 'ios'
    home: false,    // the child's phone shows Android's home screen
    pin: null,      // digits typed on the child's PIN page, null = closed
    sosAsk: false,
    askMinutes: 15,
    askReason: null,
    adjust: null,
    run: null,
    runTicks: 0,
    rm: !!(reduceQuery && reduceQuery.matches),
    seenPlates: new Set(),
    seenToast: 0,
    seenShake: 0,
    prevKid: '',
    prevTab: '',
    openWire: new Set(),
    wireLen: -1,
    syncTimer: 0,
    inSync: false,
    focusField: false,
    queued: false,
  };

  // ---------------- pieces shared by the screens (SharedUiComponents.kt) ----------------
  /** "1 ó 24 p", the app's own short form (duration_hm). */
  function dm(min) {
    const m = Math.max(0, Math.round(min));
    const h = Math.floor(m / 60);
    if (!h) return `${m} p`;
    return m % 60 ? `${h} ó ${m % 60} p` : `${h} óra`;
  }
  const ring = window.SafeFrameRing;
  const tile = (ic) => (ic === 'plate' ? '<i class="tile36 tile36--plate" aria-hidden="true"><b></b></i>' : `<i class="tile36">${icon(ic)}</i>`);
  /** GroupRow: icon well, title, one quiet line, then a value, a control or a chevron. */
  function row(ic, title, sub, o) {
    const x = o || {};
    const tag = x.act ? 'button' : 'div';
    const attrs = x.act ? ` type="button" data-act="${x.act}"${x.v ? ` data-v="${x.v}"` : ''}` : '';
    return `<${tag} class="grow${x.cls ? ` ${x.cls}` : ''}"${attrs}>${ic ? tile(ic) : ''}<span class="grow__t"><b>${esc(title)}</b>${sub ? `<span>${esc(sub)}</span>` : ''}</span>${x.value ? `<span class="grow__v">${esc(x.value)}</span>` : ''}${x.dot ? `<i class="dot dot--${x.dot}" aria-hidden="true"></i>` : ''}${x.end || ''}${x.act && !x.plain ? icon('i-chev', 'chev') : ''}</${tag}>`;
  }
  const card = (inner, cls) => `<div class="card${cls ? ` ${cls}` : ''}">${inner}</div>`;
  const head = (t) => `<p class="sech">${esc(t)}</p>`;
  const foot = (t) => `<p class="foot-note">${esc(t)}</p>`;
  const prim = (act, label, ic, extra) => `<button type="button" class="pbtn" data-act="${act}"${extra || ''}>${ic ? icon(ic) : ''}${esc(label)}</button>`;
  const caps = (act, label, ic, extra) => `<button type="button" class="caps" data-act="${act}"${extra || ''}>${ic ? icon(ic) : ''}${esc(label)}</button>`;
  const tabs = (items, sel, act) => `<nav class="tabs" aria-label="Fülek">${items.map(([k, label, ic, badge]) => `<button type="button" data-act="${act}" data-v="${k}" aria-current="${k === sel}" aria-label="${label}">${icon(ic)}<span>${label}</span>${badge ? '<em></em>' : ''}</button>`).join('')}</nav>`;
  const sheet = (inner, close, label) => `<div class="sheet"><button type="button" class="sheet__dim" data-act="${close}" aria-label="Bezárás" tabindex="-1"></button><div class="sheet__in" role="dialog" aria-label="${esc(label)}"><i class="sheet__bar" aria-hidden="true"></i>${inner}</div></div>`;
  const dialog = (title, body, no, yes) => `<div class="sheet"><button type="button" class="sheet__dim" data-act="${no[0]}" aria-label="Bezárás" tabindex="-1"></button><div class="dlg" role="alertdialog" aria-label="${esc(title)}"><h4>${esc(title)}</h4><p>${esc(body)}</p><div><button type="button" data-act="${no[0]}">${esc(no[1])}</button><button type="button" class="yes" data-act="${yes[0]}">${esc(yes[1])}</button></div></div></div>`;
  const WEEKDAY = ['Péntek', 'Szombat', 'Vasárnap', 'Hétfő', 'Kedd', 'Szerda', 'Csütörtök']; // day 0 is 2026-12-04
  const dateLine = () => `${WEEKDAY[demo.state.day % 7]}, dec. ${4 + demo.state.day}.`;

  // ---------------- child phone (Android 4.2.0) ----------------
  function kidToast(c) {
    const t = c.dev.toast;
    if (!t) return '';
    let title = '';
    let text = '';
    if (t.kind === 'warn') { title = `Még ${t.minutes} perc mára`; text = 'Ideje befejezni, amit csinálsz. Ha kell, kérhetsz több időt.'; }
    else if (t.kind === 'approved' || t.kind === 'plus') { title = `Megkaptad: +${t.minutes} perc`; text = t.kind === 'plus' ? 'Hozzáadva a mai időhöz' : 'A szülőd jóváhagyta a kérésed.'; }
    else if (t.kind === 'denied') { title = 'A szülőd most nem adott több időt'; text = 'Később kérhetsz újra.'; }
    else if (t.kind === 'expired') { title = 'A kérésedre nem jött válasz'; text = 'Két óra után lejár. Kérhetsz újra.'; }
    const fresh = t.id !== ui.seenToast;
    ui.seenToast = t.id;
    return `<div class="note${fresh ? ' is-in' : ''}" role="status"><span class="note__app">${icon('sf-logo', 'note__logo')} SafeFrame · most</span><b>${esc(title)}</b><span>${esc(text)}</span><button type="button" class="note__x" data-act="kid-toast-x" aria-label="Értesítés bezárása">${icon('i-x')}</button></div>`;
  }

  function kidToday(c) {
    const d = c.dev;
    const st = demo.state;
    const left = demo.remaining(c);
    const allow = demo.allowance(c);
    const noLimit = d.settings.limit <= 0;
    const r = d.request;
    const pending = r && r.status === 'pending';
    const sent = () => (c.out.length || !st.net.relay || !c.online ? 'A kérés úton van… Amint a szüleid telefonja megkapta, itt látod.' : 'A szüleid értesítést kaptak. Ha döntöttek, itt látod.');
    let out = `<h3 class="h1">${esc(greeting(st.clock))}, ${esc(c.name)}</h3>
      <div class="paper hero-k">
        <div class="bigring">${ring(noLimit ? 0 : d.used / Math.max(1, allow))}<span>${noLimit ? '<em>Ma nincs időkeret</em>' : `<b>${left}</b>perc maradt`}</span></div>
        <p>Ma eddig ${dm(d.used)}${noLimit ? '' : ` · keret ${dm(allow)}`}</p>
      </div>`;
    if (d.pause && d.pause.status !== 'expired') {
      const t = {
        pending: ['i-pause', 'Leállítási kérelem elküldve', c.out.length || !st.net.relay || !c.online ? sent() : 'A szüleid értesítést kaptak. Ha jóváhagyják, minden védelem kikapcsol.'],
        approved: ['i-check', 'Leállítás jóváhagyva – a védelem kikapcsolt', ''],
        denied: ['i-x', 'A szülőd elutasította a leállítást', ''],
      }[d.pause.status];
      out += card(row(t[0], t[1], t[2]));
    }
    if (r) {
      const t = {
        pending: ['i-clock', `Kérésed elküldve: ${r.minutes} perc`, sent()],
        approved: ['i-check', `Megkaptad: +${r.granted} perc`, ''],
        denied: ['i-x', 'A szülőd most nem adott több időt', ''],
        expired: ['i-clock', 'A kérésedre nem jött válasz', 'Két óra után lejár. Kérhetsz újra.'],
      }[r.status];
      out += card(row(t[0], t[1], t[2], { cls: r.status === 'approved' ? 'grow--ok' : '' }));
    }
    if (!pending && !noLimit) out += prim('kid-ask', 'Több időt kérek', 'i-clock', ' data-tall="1"');
    if (d.settings.protection && !d.running) {
      out += `<div class="card strip"><i class="dot dot--bad" aria-hidden="true"></i><span class="grow__t"><b>A védelem leállt — indítsd újra</b><span>Az Android leállította a képernyő megosztását.</span></span><button type="button" class="caps caps--s" data-act="restart">Újraindítás</button></div>`;
    }
    out += card(row('i-call', 'SOS a szülőnek', 'Ha baj van, itt szólhatsz. Küldés előtt rákérdezünk.', { act: 'sos-ask' }));
    if (d.sos && d.sos.active) {
      const a = { GOING: 'Úton van', CAN_GO: 'Tud jönni', CANNOT_GO: 'Nem tud jönni', SEEN: 'Látta' }[d.sos.answer];
      out += `${head('SOS állapot')}<div class="paper sosk">${row('i-call', 'SOS elküldve – az eset aktív', `Elküldve: ${hm(d.sos.at)}`, { cls: 'grow--sos' })}${row('i-clock', a ? `Anya: ${a}` : 'Még egyik szülő sem válaszolt.', '')}</div>${caps('sos-close', 'Lezárom az SOS-t', 'i-check', ' data-wide="1"')}`;
    }
    if (d.settings.protection && d.running) out += card(row('plate', 'Képernyővédelem bekapcsolva', d.covered ? `Ma ${d.covered} takarás` : 'Ma még nem takart semmit', { act: 'kid-open', v: 'feed', dot: 'ok' }));
    out += `<div class="two">${d.settings.protection && !(d.pause && d.pause.status === 'pending') ? caps('pause-ask', 'Leállítás', 'i-pause') : ''}${caps('pin-open', 'Szülői mód', 'i-lock')}</div>`;
    return out;
  }

  const ASK_ICON = { HOMEWORK: 'i-chat', FINISH_GAME: 'i-game', TALKING: 'i-chat', MUSIC_SPORT: 'i-music', READING: 'i-chat', FAMILY: 'i-home' };
  function minutesChips(act, list, value) {
    return `<div class="chips">${list.map(([m, label]) => `<button type="button" class="chip" data-act="${act}" data-v="${m}" aria-pressed="${m === value}">${m === value ? icon('i-check') : ''}${label}</button>`).join('')}</div>`;
  }
  function slider(v, max) {
    const x = (v / max) * 360;
    return `<svg class="slide" viewBox="0 0 364 44" aria-hidden="true"><rect x="0" y="14" width="${Math.max(6, x - 6).toFixed(1)}" height="16" rx="8" class="slide__on"/><rect x="${(x + 6).toFixed(1)}" y="14" width="${Math.max(6, 358 - x).toFixed(1)}" height="16" rx="8" class="slide__off"/><rect x="${(x - 2).toFixed(1)}" y="0" width="4" height="44" rx="2" class="slide__bar"/></svg>`;
  }
  function kidAsk() {
    const m = ui.askMinutes;
    return sheet(`
      <h4 class="h2">Mennyi időt kérsz?</h4>
      ${prim('ask-quick', 'Kérek +15 percet', 'i-plus')}
      <p class="or"><span>vagy állítsd be magad</span></p>
      <div class="step"><button type="button" class="sq" data-act="ask-step" data-v="-5" aria-label="5 perccel kevesebb"${m <= 5 ? ' disabled' : ''}>${icon('i-minus')}</button><span><b>${m}</b>perc</span><button type="button" class="sq" data-act="ask-step" data-v="5" aria-label="5 perccel több"${m >= 120 ? ' disabled' : ''}>${icon('i-plus')}</button></div>
      ${slider(m, 120)}
      ${minutesChips('ask-set', [[10, '10'], [15, '15'], [30, '30'], [45, '45'], [60, '60']], m)}
      <p class="q">Mire kell? (nem kötelező)</p>
      <div class="chips">${demo.REASONS.map((k) => `<button type="button" class="chip" data-act="ask-reason" data-v="${k}" aria-pressed="${ui.askReason === k}">${icon(ASK_ICON[k])}${esc(REASON[k])}</button>`).join('')}</div>
      ${prim('ask-send', `Kérés küldése · ${m} perc`, 'i-send')}`, 'kid-close', 'Mennyi időt kérsz?');
  }

  function kidSee() {
    const line = (ic, t, s) => `<div class="why">${tile(ic)}<span><b>${t}</b><span>${s}</span></span></div>`;
    return `
      <h3 class="h1">Mit lát a SafeFrame?</h3>
      <p class="sub">Ezt mindig megnézheted. Ha valami nem tiszta, kérdezd meg a szüleidet.</p>
      ${head('Ha valamit eltakart')}
      <div class="card pad"><div class="why">${tile('plate')}<span><b class="h2">Ez nem büntetés</b><span class="why__big">Néha fekete lap kerül egy kép fölé. Ez nem rólad szól, és nincs miért szégyellned magad miatta.</span></span></div>
        ${line('i-eye', 'Mi történt', 'A telefon megnézte a képernyőn lévő képet, és úgy találta, hogy valami nem neked való. Ezért takarta el.')}
        ${line('i-x', 'A kép nem maradt meg', 'Nem készült róla kép, nem ment el sehova, és nem látja senki. Csak a takarás látszik.')}
        ${line('i-clock', 'Ha tovább szeretnéd nézni', 'Kérhetsz egy kis időt a szülődtől. Egy koppintás, és már látja is a kérésedet.')}
        ${prim('kid-ask', 'Kérek egy kis időt', 'i-clock')}</div>
      ${head('Amit a SafeFrame figyel')}
      ${card(SEES.map((t) => row('i-ok', t, '')).join(''), 'lines')}
      ${head('Amit soha nem lát és nem küld el')}
      ${card(NEVER.map((t) => row('i-x', t, '')).join(''), 'lines')}`;
  }

  function kidFeed(c) {
    const d = c.dev;
    const tiles = d.slots.map((s, i) => {
      let plate = '';
      if (s.plate) {
        const fresh = !ui.seenPlates.has(s.plateAt);
        ui.seenPlates.add(s.plateAt);
        plate = `<div class="plate${fresh ? ' is-in' : ''}" role="img" aria-label="Fekete takarás">${d.settings.plateDebug ? '<span class="plate__dbg">felnőtt tartalom · 0.87</span>' : ''}</div>`;
      }
      const art = s.kind === 'adult' ? SAMPLE : ART[s.art % ART.length];
      return `<div class="tile${i % 3 === 0 ? ' tile--tall' : ''}">${art}${plate}</div>`;
    });
    return `
      <div class="app-head"><b>Képek</b><span>hírfolyam</span></div>
      <div class="feed"><div class="feed__col">${tiles[0]}${tiles[2]}${tiles[4]}</div><div class="feed__col">${tiles[1]}${tiles[3]}${tiles[5]}</div></div>`;
  }

  // The SafeFrame keyboard, dark theme, with its own accent row switched on (KeyboardLayouts.kt).
  const KEYS = ['öüóőúéáűí', 'qwertzuiop', 'asdfghjkl', 'yxcvbnm'];
  const HINTS = { q: 1, w: 2, e: 3, r: 4, t: 5, z: 6, u: 7, i: 8, o: 9, p: 0, a: '@', s: '#', d: '€', f: '_', g: '&', h: '-', j: '+', k: '(', l: ')', y: '*', x: '"', c: "'", v: ':', b: ';', n: '!', m: '?' };
  function kidChat(c) {
    const d = c.dev;
    const kb = d.kb;
    const pw = kb.field === 'password';
    const bubbles = d.chat.map((m) => `<p class="bub${m.me ? ' bub--me' : ''}">${esc(m.text)}</p>`).join('');
    const shown = pw ? '•'.repeat(Array.from(kb.text).length) : esc(kb.text);
    let nudge = '';
    if (kb.nudge && kb.risk) {
      const shake = kb.shake !== ui.seenShake;
      ui.seenShake = kb.shake;
      nudge = `<div class="nudge${shake ? ' is-shake' : ''}" role="alert"><p>${esc(NUDGE[kb.risk.category])}</p><button type="button" data-act="nudge-ok">OK</button></div>`;
    }
    const cap = !kb.text;
    const key = (k) => { const v = cap ? k.toUpperCase() : k; return `<button type="button" class="key" data-act="key" data-v="${v}" tabindex="-1">${HINTS[k] !== undefined ? `<i>${esc(HINTS[k])}</i>` : ''}${v}</button>`; };
    const rows = KEYS.map((r, i) => `<div class="kb__row${i === 0 || i === 2 ? ' kb__row--in' : ''}">${i === 3 ? `<button type="button" class="key key--fn key--w" data-act="nosim" aria-label="Shift" tabindex="-1">${icon('i-shift')}</button>` : ''}${Array.from(r).map(key).join('')}${i === 3 ? `<button type="button" class="key key--fn key--w" data-act="bksp" aria-label="Törlés" tabindex="-1">${icon('i-del')}</button>` : ''}</div>`).join('');
    return `
      <div class="app-head app-head--chat"><i class="av av--s">E</i><b>Edzés csapat</b></div>
      <div class="chat" id="chat-log">${bubbles}</div>
      <div class="seg" role="group" aria-label="Mező">
        <button type="button" data-act="field" data-v="message" aria-pressed="${!pw}">Üzenet</button>
        <button type="button" data-act="field" data-v="password" aria-pressed="${pw}">${icon('i-lock')} Jelszó</button>
      </div>
      <div class="field${pw ? ' field--pw' : ''}" id="kb-field" tabindex="0" role="textbox" aria-label="${pw ? 'Jelszó' : 'Üzenet'}" aria-multiline="false">${shown || `<span class="field__ph">${pw ? 'Jelszó' : 'Üzenet'}</span>`}<i class="caret" aria-hidden="true"></i></div>
      <div class="kb" aria-label="SafeFrame billentyűzet">
        ${pw ? '<p class="kb__pw">Jelszómező: a billentyűzet itt nem javasol, nem tanul és nem ellenőriz semmit.</p>' : nudge}
        ${rows}
        <div class="kb__row"><button type="button" class="key key--fn key--w" data-act="nosim" tabindex="-1">?123</button><button type="button" class="key" data-act="key" data-v="," tabindex="-1">,</button><button type="button" class="key key--fn" data-act="nosim" tabindex="-1" aria-label="Emoji">${icon('i-emoji')}</button><button type="button" class="key key--space" data-act="key" data-v=" " tabindex="-1" aria-label="szóköz">Magyar</button><button type="button" class="key" data-act="key" data-v="." tabindex="-1">.</button><button type="button" class="key key--send key--w" data-act="enter" aria-label="Küldés" tabindex="-1">${icon('i-send')}</button></div>
      </div>`;
  }

  function kidBlocked(c) {
    const r = c.dev.request;
    const pending = r && r.status === 'pending';
    return `
      <div class="block"><div class="block__mid">
        <div class="arch" aria-hidden="true"><i>${icon('i-hour')}</i></div>
        <h3>Mára ennyi volt</h3>
        <p>${pending ? 'Elküldted a kérést. A szülőd a Szülői módban látja.' : 'Ha valami fontos, kérj több időt. A szülőd eldönti.'}</p>
        <span class="info">${icon('i-clock')}Holnap 0:00-kor véget ér</span></div>
        <div class="block__act">${pending ? '' : prim('kid-ask', 'Több időt kérek')}
        <button type="button" class="quiet" data-act="kid-home">Vissza a kezdőképernyőre</button>
        <button type="button" class="quiet quiet--2" data-act="nosim">Kék Vonal · 116-111</button></div>
      </div>`;
  }

  /** Android's own home screen: the way between the simulated apps. */
  function kidHome() {
    const app = (v, cls, ic, label) => `<button type="button" class="app" data-act="kid-open" data-v="${v}"><i class="${cls}">${icon(ic)}</i>${label}</button>`;
    return `<div class="home"><p><b>${hm(demo.state.clock)}</b>${esc(dateLine())}</p><div>${app('today', 'app--sf', 'sf-kid', 'SafeFrame')}${app('feed', 'app--img', 'i-image', 'Képek')}${app('chat', 'app--msg', 'i-chat', 'Üzenetek')}</div></div>`;
  }

  function kidPin() {
    const keys = [1, 2, 3, 4, 5, 6, 7, 8, 9, '', 0, 'x'].map((k) => (k === '' ? '<i></i>' : `<button type="button" class="${k === 'x' ? 'pin__del' : ''}" data-act="pin-key" data-v="${k}"${k === 'x' ? ' aria-label="Törlés"' : ''}>${k === 'x' ? icon('i-del') : k}</button>`)).join('');
    return `<div class="pinp"><h3 class="h1">Szülői mód</h3><p class="sub">Írd be a családi PIN-kódot. A demóban bármelyik négy számjegy jó, és +15 percet ad.</p>
      <div class="pin__dots" aria-hidden="true">${[0, 1, 2, 3].map((i) => `<i${i < ui.pin ? ' class="on"' : ''}></i>`).join('')}</div><div class="pin__pad">${keys}</div><button type="button" class="quiet" data-act="pin-close">Mégse</button></div>`;
  }

  function statusBar(os, net, battery) {
    return `<div class="sbar sbar--${os}"><span>${hm(demo.state.clock)}</span>${os === 'ios' ? '<i class="island" aria-hidden="true"></i>' : '<i class="punch" aria-hidden="true"></i>'}<span class="sbar__r">${icon(net ? 'i-wifi' : 'i-wifi-off')}<span class="sr-only">${net ? 'online' : 'nincs net'}</span> ${battery}%</span></div>`;
  }

  function renderKid() {
    const c = demo.child();
    const d = c.dev;
    const screen = d.screen;
    const inApp = !ui.home && (screen === 'today' || screen === 'see' || (screen === 'ask' && !demo.blocked(c)));
    let body;
    if (ui.pin !== null) body = kidPin();
    else if (ui.home) body = kidHome();
    else if (screen === 'blocked' || (screen === 'ask' && demo.blocked(c))) body = kidBlocked(c);
    else if (screen === 'see') body = kidSee();
    else if (screen === 'feed') body = kidFeed(c);
    else if (screen === 'chat') body = kidChat(c);
    else body = kidToday(c);
    const base = ui.pin !== null ? 'pin' : ui.home ? 'home' : screen === 'ask' ? (demo.blocked(c) ? 'blocked' : 'today') : screen;
    const entered = ui.prevKid !== `${c.id}:${base}`;
    ui.prevKid = `${c.id}:${base}`;
    let over = '';
    if (screen === 'ask' && !ui.home && ui.pin === null) over = kidAsk();
    else if (ui.sosAsk) over = dialog('Elküldöd az SOS-t?', 'A szülőd telefonja hangosan jelez, és látja, hol vagy. Amíg nem nyomod meg a Küldés gombot, semmi nem megy el.', ['sos-no', 'Mégse'], ['sos-yes', 'Küldés']);
    const forest = !(base === 'feed' || base === 'chat');
    return `
      <div class="scrwrap${forest ? ' forest' : ' plainapp'}">
      ${statusBar('android', c.online, d.battery)}
      ${kidToast(c)}
      <div class="scr${entered ? ' is-enter' : ''}${base === 'chat' ? ' scr--chat' : ''}${base === 'blocked' || base === 'home' || base === 'pin' ? ' scr--full' : ''}${inApp ? ' scr--tabs' : ''}" data-scroll="kid-${base}">${body}</div>
      ${inApp && ui.pin === null ? tabs([['today', 'Ma', 'i-sun'], ['see', 'Mit lát?', 'i-eye']], screen === 'see' ? 'see' : 'today', 'kid-open') : ''}
      <button type="button" class="gest" data-act="kid-home" aria-label="Kezdőképernyő"></button>
      ${over}</div>`;
  }

  // ---------------- parent phone (Android 4.2.0 and the iPhone app 4.2.0) ----------------
  function applyLine(c, key) {
    if (demo.applyStatus(key, c) === 'applied') return '<p class="apply apply--ok"><i class="dot dot--ok"></i>Alkalmazva a gyerek telefonján</p>';
    const st = demo.state;
    if (st.clock - c.par.seenAt > 5 || !c.online || !st.net.relay) {
      return `<p class="apply"><i class="dot dot--warn"></i>Elküldve, vár a gyerek telefonjára (utoljára jelentkezett: ${hm(c.par.seenAt)})</p>`;
    }
    return '<p class="apply"><i class="dot dot--warn"></i>Elküldve, a gyerek telefonja még nem erősítette meg</p>';
  }
  const swi = (act, on, label, extra) => `<button type="button" class="sw" role="switch" aria-checked="${on}" data-act="${act}"${extra || ''} aria-label="${esc(label)}"><i>${icon('i-check')}</i></button>`;
  const ios = () => ui.os === 'ios';
  const sigIcon = { EXPLICIT_IMAGE: 'plate', PERSONAL_DATA: 'i-id', LIMIT_REACHED: 'i-hour', BULLYING: 'i-chat', GROOMING: 'i-eye', SELF_HARM: 'i-heart', SOS: 'i-call' };
  const sevDot = { HIGH: 'bad', MEDIUM: 'warn', LOW: 'ok' };
  function sigRows(list) {
    return list.map((x) => row(sigIcon[x.category] || 'i-eye', SIGNAL[x.category] || x.category, `${SEVERITY[x.severity]} · ${x.day < demo.state.day ? 'tegnap ' : ''}${hm(x.clock)}`, {
      dot: ios() ? '' : sevDot[x.severity], end: x.fresh ? `<em class="new">${ios() ? 'Új' : 'ÚJ'}</em>` : '',
    })).join('');
  }
  const ago = (at) => { const m = demo.state.clock - at; return m < 2 ? 'épp most' : m < 60 ? `${m} perce` : hm(at); };

  function parHeader(c, title, eyebrow, back) {
    const st = demo.state;
    const other = st.children.some((k, i) => i !== st.active && (k.par.requests.length || (k.par.sos && k.par.sos.active)));
    return `${back ? `<button type="button" class="back" data-act="par-back">${icon('i-back')}${back}</button>` : ''}
      <div class="ph"><div>${eyebrow ? `<p class="eb">${esc(eyebrow)}</p>` : ''}<h3 class="h1">${esc(title)}</h3></div><button type="button" class="av" data-act="next-child" aria-label="${esc(c.name)}: gyerek váltása">${esc(c.name.slice(0, 1))}${other ? '<em></em>' : ''}</button></div>`;
  }

  function parRequests(c) {
    const st = demo.state;
    return c.par.requests.map((q) => {
      const when = st.clock - q.at < 2 ? (ios() ? 'épp most' : 'most') : hm(q.at);
      if (q.kind === 'pause') {
        return `<div class="paper req">${row('i-pause', ios() ? `${c.name} szünetet kér` : `${c.name} leállítást kér`, '', { cls: 'grow--pause' })}<p class="req__warn">Leállítja a cenzúrát, a billentyűzet-figyelmeztetéseket és az időkorlátot.</p><p class="req__when">${when}</p>
          <div class="two"><button type="button" class="caps caps--paper" data-act="req-no" data-v="${q.id}">Most nem</button><button type="button" class="caps ${ios() ? 'caps--red' : 'caps--ink'}" data-act="req-yes" data-v="${q.id}">${icon('i-check')}${ios() ? 'Kikapcsolom' : 'Leállítás'}</button></div></div>`;
      }
      const meta = `${q.reason ? `${REASON[q.reason]} · ` : ''}${when}`;
      const top = ios()
        ? `<button type="button" class="grow req__ios" data-act="req-adjust" data-v="${q.id}"><span class="plusn"><b>+${q.minutes}</b>perc</span><span class="grow__t"><b>${esc(c.name)} több időt kér</b><span>${esc(meta)}</span></span>${icon('i-chev', 'chev')}</button>`
        : row('i-clock', `${c.name} +${q.minutes} percet kér`, meta, { act: 'req-adjust', v: q.id, plain: true, cls: 'grow--req' });
      return `<div class="paper req">${top}<div class="two"><button type="button" class="caps caps--paper" data-act="req-no" data-v="${q.id}">Most nem</button><button type="button" class="caps ${ios() ? 'caps--terra' : 'caps--ink'}" data-act="req-yes" data-v="${q.id}">${icon('i-check')}Mehet</button></div></div>`;
    }).join('');
  }

  function parSosCard(c) {
    const s = c.par.sos;
    if (!s || !s.active) return '';
    if (ios()) {
      return `<div class="paper sosp"><p class="sosp__t"><i>SOS</i><b>${esc(c.name)} SOS-t küldött</b></p><p class="sosp__l"><span><b>${hm(s.at)}</b>${s.answer ? `Te: ${esc(ANSWER[s.answer])}` : 'Még nincs válasz'}</span><em>AKTÍV</em></p><button type="button" class="caps caps--red" data-act="par-sub" data-v="sos" data-wide="1">${icon('i-send')}Összes SOS esemény</button></div>`;
    }
    return `<div class="paper sosp">${row('i-call', `${c.name} SOS-t küldött`, hm(s.at), { cls: 'grow--sos', dot: 'bad' })}${prim('par-sub', 'Megnyitás', '', ' data-v="sos"')}</div>`;
  }

  function parQuick(c) {
    const busy = inFlight(c, 'quick_action');
    const q = (act, ic, label, dis) => `<button type="button" class="qt" data-act="${act}"${dis ? ' disabled' : ''}><i>${icon(ic)}</i>${label}</button>`;
    return `<div class="quick">${q('par-plus15', 'i-plus', busy ? 'Elküldve' : '+15 perc', busy)}${q('nosim', 'i-pause', 'Szünet')}${q('nosim', 'i-moon', 'Alvásidő')}</div>`;
  }

  function parToday(c) {
    const st = demo.state;
    const r = c.par.report;
    const allow = r.limit + r.bonus;
    const left = Math.max(0, allow - r.used);
    const noLimit = r.limit <= 0;
    const busy = c.par.requests.length > 0 || (c.par.sos && c.par.sos.active);
    const off = !c.par.desired.protection;
    const stopped = !off && r.running === false;
    let out = parHeader(c, c.name, ios() ? '' : dateLine().toUpperCase());
    out += parSosCard(c) + parRequests(c);
    if (off || stopped) {
      const t = off
        ? ['A védelem ki van kapcsolva', 'Visszakapcsolja a képernyővédelmet, a billentyűzet-figyelmeztetéseket és a leállítás előtti időkorlátokat.', 'Minden védelem visszakapcsolása', 'resume']
        : ['A védelem leállt a gyerek telefonján', 'A beállítás be van kapcsolva, de a gyerek telefonján most nem fut. Ha újraindul, itt látszik.', 'Beállítások újraküldése', 'resend'];
      out += `${ios() ? '' : head('Védelem állapota')}<div class="card pad"><p class="pf"><i class="dot dot--warn"></i>${t[0]}</p><p class="pf__b">${t[1]}</p>${prim(t[3], t[2])}</div>`;
    }
    if (!st.net.parent) out += card(row('i-cloudoff', ios() ? 'Nincs kapcsolat a szerverrel' : 'Ez a telefon most nincs interneten', 'Amit most beállítasz, a következő kapcsolatnál megy el. Addig a gyerek legutóbb küldött adatait látod.', { cls: 'grow--warn' }));
    if (demo.isStale(c)) out += card(row('i-cloudoff', `${c.name} telefonja régóta nem jelentkezett`, `Utoljára ${hm(c.par.seenAt)}. Lehet, hogy ki van kapcsolva vagy nincs neten.`, { cls: 'grow--warn' }));
    const frac = noLimit ? 0 : r.used / Math.max(1, allow);
    if (ios()) {
      const s = off ? ['bad', 'Védelem kikapcsolva'] : stopped ? ['bad', 'A védelem leállt'] : ['ok', 'Védelem fut'];
      const n = noLimit ? r.used : left;
      out += `<div class="paper hero-i"><p class="hero-i__s hero-i__s--${s[0]}"><span>${icon('i-shield')}${s[1]}</span><span>${r.battery}%&ensp;${ago(c.par.seenAt)}</span></p>
        <div class="bigring bigring--i">${ring(frac, '', 20)}<span><b>${n < 60 ? n : `${Math.floor(n / 60)}:${String(n % 60).padStart(2, '0')}`}</b>${n < 60 ? 'perc' : 'óra'} ${noLimit ? 'ma' : 'maradt'}</span></div>
        <p>${noLimit ? 'Ma nincs időkeret' : `${dm(r.used)} használva · keret ${dm(allow)}`}</p>${parQuick(c)}</div>`;
    } else {
      const n = noLimit ? r.used : left;
      out += `<div class="${busy ? 'card' : 'paper'} hero-p"><div class="hero-p__t"><div><b class="fig">${noLimit ? `${Math.floor(n / 60)}:${String(n % 60).padStart(2, '0')}` : n}</b><span>${noLimit ? 'ma eddig, időkeret nélkül' : left ? 'perc maradt' : 'A mai időkeret elfogyott'}</span><span class="info">${icon('i-batt')}Akku ${r.battery}%</span></div>
        ${noLimit ? '' : `<div class="smallring">${ring(frac, busy ? 'ring--dark' : '', 23)}<span><b>${Math.floor(r.used / 60)}:${String(r.used % 60).padStart(2, '0')}</b>/ ${dm(allow)}</span></div>`}</div>
        ${row('', 'Mai összefoglaló', '', { act: 'par-sub', v: 'day' })}</div>${parQuick(c)}`;
      if (!off && !stopped) out += card(row('plate', 'A védelem fut', r.covered ? `Ma ${r.covered} alkalommal takart` : 'Ma még nem takart el semmit', { dot: 'ok' }));
    }
    const all = c.par.signals.length;
    if (ios()) {
      out += `<div class="card act"><p class="act__h"><span class="sech">Jelzések</span>${all ? `<button type="button" data-act="par-sub" data-v="signals">Összes (${all})</button>` : ''}</p>${all ? sigRows(c.par.signals.slice(0, 3)) : row('i-bell', 'Nincs jelzés', 'Ha történik valami fontos, itt látod: a témát, sosem a tartalmat.')}${row('i-bars', 'Mai összefoglaló', 'A nap, a hét és a jelentkezések', { act: 'par-sub', v: 'day' })}</div>`;
    } else {
      out += head('Jelzések') + card(all ? sigRows(c.par.signals.slice(0, 3)) + row('', `Összes (${all})`, '', { act: 'par-sub', v: 'signals', cls: 'grow--all' }) : row('i-bell', 'Nincs jelzés', ''));
    }
    return out;
  }

  const ANSWER = { GOING: 'Megyek', CAN_GO: 'Tudok menni', CANNOT_GO: 'Nem tudok menni', SEEN: 'Láttam' };
  function parSos(c) {
    const s = c.par.sos;
    if (!s) return parHeader(c, 'SOS esemény', c.name.toUpperCase(), 'Ma') + card(row('i-call', 'Nincs SOS esemény', ''));
    const b = (k, cls) => `<button type="button" class="${cls}" data-act="sos-answer" data-v="${k}" aria-pressed="${s.answer === k}">${s.answer === k ? icon('i-check') : ''}${ANSWER[k]}</button>`;
    return `${parHeader(c, ios() ? 'SOS' : 'SOS esemény', c.name.toUpperCase(), 'Ma')}<p class="sub">Elkezdődött: ${hm(s.at)}</p>
      <div class="paper ans"><p class="ans__s ans__s--${s.active ? 'on' : 'off'}"><i class="dot dot--${s.active ? 'bad' : 'ok'}"></i>${s.active ? 'Aktív' : 'Lezárva'}</p>${s.active ? `<h4>A te válaszod</h4>${b('GOING', 'pbtn')}<div class="two">${b('CAN_GO', 'caps caps--paper')}${b('CANNOT_GO', 'caps caps--paper')}</div>${b('SEEN', 'caps caps--paper caps--w')}` : `<h4>Az SOS lezárult</h4>`}</div>
      ${head('Ki megy?')}${card(`<p class="sub sub--in">${s.answer ? `Te: ${ANSWER[s.answer]}` : 'Még nincs válasz.'}</p>`, 'pad')}
      ${foot('A demó nem mutat valódi helyet. Az appban itt térkép és üzenetek is vannak.')}`;
  }

  function parDay(c) {
    const st = demo.state;
    const r = c.par.report;
    const today = c.par.signals.filter((x) => x.day === st.day);
    const ok = c.par.answered.filter((a) => a.approved);
    const no = c.par.answered.length - ok.length;
    const week = c.par.week.concat([r.used]);
    const max = Math.max(60, r.limit, ...week);
    const days = ['P', 'Szo', 'V', 'H', 'K', 'Sze', 'Cs'];
    const bars = week.map((m, i) => {
      const h = Math.max(4, (m / max) * 104);
      const x = i * 48 + 13;
      const today7 = i === week.length - 1;
      return `<rect x="${x}" y="0" width="22" height="104" rx="11" class="wk__trk"/><rect x="${x}" y="${(104 - h).toFixed(1)}" width="22" height="${h.toFixed(1)}" rx="11" class="wk__bar${r.limit && m > r.limit + (today7 ? r.bonus : 0) ? ' wk__bar--over' : today7 ? ' wk__bar--today' : ''}"/><text x="${x + 11}" y="124" text-anchor="middle"${today7 ? ' class="on"' : ''}>${today7 ? 'Ma' : days[(st.day + 7 - (week.length - 1 - i)) % 7]}</text>`;
    }).join('');
    return `${parHeader(c, 'Mai összefoglaló', '', 'Ma')}<p class="sub">Ami ma történt, egy helyen. Csak számok és időpontok, semmi abból, amit a gyerek írt vagy nézett.</p>
      ${head('Védelem')}${card(row('plate', 'Eltakart tartalom', '', { value: String(r.covered) }))}${foot('Csak a darabszám jön át. Hogy mi volt a képernyőn, azt senki nem látja, te sem.')}
      ${head('Mai jelzések')}${today.length ? `<div class="paper">${sigRows(today.slice(0, 5))}</div>` : card(row('i-bell', 'Ma nem jött jelzés', ''))}
      ${head('Időkérések')}${card(ok.length || no || c.par.requests.length ? row('i-check', 'Jóváhagyva', '', { value: String(ok.length) }) + row('i-x', 'Elutasítva', '', { value: String(no) }) + row('i-clock', 'Válaszra vár', '', { value: String(c.par.requests.length) }) : row('i-clock', 'Ma nem kért több időt', 'Ha a gyerek több időt kér, itt látod, mi lett vele.'))}
      ${head('Képernyőidő')}<div class="card pad"><svg class="wk" viewBox="0 0 336 130" role="img" aria-label="Az elmúlt hét nap képernyőideje percben: ${week.join(', ')}">${bars}</svg></div>`;
  }

  function parSettings(c) {
    const p = c.par.desired;
    const st = demo.state;
    const lim = p.limit ? dm(p.limit) : ios() ? 'Nincs keret' : 'Nincs';
    const i = ios();
    return `${parHeader(c, 'Beállítások', '')}
      ${head('Szabályok')}${card(row('i-watch', 'Korlátok', i ? 'Napi keret, alvásidő, iskolaidő' : '', { act: 'par-sub', v: 'limits', value: lim })
        + row(i ? 'i-shield' : 'plate', i ? 'Védelem' : 'AI képernyővédelem', i ? 'Képernyő, appok, DNS-szűrő' : '', { act: 'par-sub', v: 'protection', value: p.protection ? 'Be' : 'Ki' })
        + row(i ? 'i-ok' : 'i-grid', 'Mindig engedélyezett', '', { act: 'nosim', value: i ? 'Nincs' : '0 app' }), 'lines')}
      ${head('Család')}${card(row(i ? 'i-user' : 'i-pen', 'A gyerek neve', '', { act: 'nosim', value: c.name })
        + row(i ? 'i-phone' : 'i-call', 'A gyerek telefonja', i ? 'Billentyűzet, engedélyek' : 'Billentyűzet, rezgés, hibakeresés, engedélyek', { act: 'par-sub', v: 'phone' }), 'lines')}
      ${head('Gyerekek')}${card(row('i-link', 'Párosítás', 'Összekötve', { act: 'nosim' }) + (st.children.length < demo.MAX_CHILDREN ? row('i-plus', 'Gyerek hozzáadása', '', { act: 'add-child' }) : ''), 'lines')}${foot('Minden gyerek külön, titkosított kapcsolatot kap, saját korlátokkal. A családi PIN közös.')}`;
  }

  function parLimits(c) {
    const p = c.par.desired;
    return `${parHeader(c, 'Korlátok', '', 'Beállítások')}<p class="sub">Amit itt átállítasz, a gyerek telefonjára is átmegy.</p>
      ${head('Napi időkeret')}<div class="card"><div class="grow">${tile('i-watch')}<span class="grow__t"><b>Időkeret</b></span><span class="grow__v">${p.limit ? dm(p.limit) : 'Nincs'}</span>
        <button type="button" class="rnd" data-act="limit-step" data-v="-15" aria-label="Csökkentés 15 perccel"${p.limit <= 0 ? ' disabled' : ''}>${icon('i-minus')}</button><button type="button" class="rnd" data-act="limit-step" data-v="15" aria-label="Növelés 15 perccel"${p.limit >= 720 ? ' disabled' : ''}>${icon('i-plus')}</button></div>
        <div class="lim">${minutesChips('limit-set', [[60, '1 óra'], [90, '1 ó 30 p'], [120, '2 óra'], [180, '3 óra']], p.limit)}</div>${applyLine(c, 'limit')}</div>
      ${foot('Az összes app együtt, a mindig engedélyezettek nélkül. Éjfélkor újraindul.')}
      ${head('Hétvége')}${card(`<div class="grow">${tile('i-moon')}<span class="grow__t"><b>Külön hétvégi keret</b></span>${swi('nosim', false, 'Külön hétvégi keret')}</div>`)}
      ${foot('Szombaton és vasárnap. Kikapcsolva a hétköznapi keret érvényes.')}`;
  }

  function parProtection(c) {
    const p = c.par.desired;
    const r = c.par.report;
    const status = !p.protection ? 'Kikapcsolva' : r.running ? 'Fut' : 'Engedélyre vár';
    const detail = !p.protection ? 'Kapcsold be, és válaszd ki, mely appokat és milyen gyakran nézze.' : r.running ? 'A modell a telefonon fut. Kép soha nem hagyja el a telefont.' : `${c.name} telefonján értesítés jelent meg: a képernyő elemzését ott kell egyszer engedélyezni.`;
    const radios = demo.FREQUENCIES.map((f) => `<button type="button" class="grow radio" role="radio" aria-checked="${p.freq === f}" data-act="freq" data-v="${f}"${p.protection ? '' : ' disabled'}><span class="grow__t"><b>${esc(FREQ[f][0])}</b><span>${esc(FREQ[f][1])}</span></span><i></i></button>`).join('');
    return `${parHeader(c, ios() ? 'Védelem' : 'AI képernyővédelem', '', 'Beállítások')}<p class="sub sub--b">A gyerek telefonján egy AI modell fekete takarással eltakarja a felnőtt tartalmat, más appok felett is.</p>
      <div class="paper aih"><div class="mini" aria-hidden="true"><i></i><p>${icon('sf-logo')}SafeFrame</p><div><div><span class="mini__p">${icon('sf-logo')}TAKARVA</span><img src="/static/img/feed1.webp" alt=""><span>${ART[1]}</span></div><div><span>${ART[0]}</span><span>${ART[3]}</span><span>${ART[5]}</span></div></div></div>
        <div><p>${esc(c.name)} telefonján</p><b><i class="dot dot--${status === 'Fut' ? 'okp' : 'warn'}"></i>${status}</b><p>${esc(detail)}</p><code>${esc(FREQ[p.freq][0])}</code></div></div>
      ${card(`<div class="grow">${tile('i-shield')}<span class="grow__t"><b>Bekapcsolva</b><span>A felnőtt tartalmat fekete négyzet takarja</span></span>${swi('prot', p.protection, 'Bekapcsolva')}</div>${applyLine(c, 'protection')}`)}
      ${foot('Az Android a gyerek telefonján kér engedélyt a képernyő elemzéséhez, újraindítás után újra. Ha a védelem használat közben leáll, jelzést kapsz.')}
      ${head('Milyen gyakran nézze?')}<div class="card lines" role="radiogroup" aria-label="Milyen gyakran nézze?">${radios}${applyLine(c, 'freq')}</div>
      ${foot('A ritkább ellenőrzés kevesebb akkut fogyaszt, de lassabban takar, amikor új kép jelenik meg.')}`;
  }

  function parPhone(c) {
    const p = c.par.desired;
    const t = (ic, act, on, title, sub, key) => `<div class="grow">${tile(ic)}<span class="grow__t"><b>${esc(title)}</b><span>${esc(sub)}</span></span>${swi(act, on, title)}</div>${applyLine(c, key)}`;
    return `${parHeader(c, 'A gyerek telefonja', '', 'Beállítások')}<p class="sub sub--b">Ezek a gyerek telefonján érvényesek. A gyerek telefonja a következő szinkronnál alkalmazza és visszaigazolja őket.</p>
      ${head('Beállítások a gyerek telefonján')}${card(t('i-kbd', 'nudges', p.nudges, 'Szólás küldés előtt', 'Kockázatos üzenetnél egy rövid kérdés jelenik meg', 'nudges'))}
      ${foot('Végponttól végpontig titkosítva megy át. A szerver nem látja, mit kapcsoltál.')}
      ${head('Hibakeresés')}${card(t('i-bug', 'dbg', p.plateDebug, 'Debug: biztonság a takarásokon', 'A gyerek telefonján a fekete takarásokon látszik, mit talált a modell és hány százalékban biztos benne.', 'plateDebug'))}
      ${head('App')}${card(row('i-phone', 'App a gyerek telefonján', '', { value: c.par.report.version }))}`;
  }

  function parMap(c) {
    return `<div class="map"><svg viewBox="0 0 412 760" preserveAspectRatio="xMidYMid slice" aria-hidden="true"><rect width="412" height="760" fill="#1b251f"/><g stroke="#2c3a31" stroke-width="26" fill="none"><path d="M-20 180 440 120M-20 420 440 470M90-20 140 800M300-20 270 800"/></g><g stroke="#243029" stroke-width="12" fill="none"><path d="M-20 300 440 290M-20 580 440 640M200-20 215 800M-20 60 440 20M380-20 360 800"/></g><path d="M-20 700C120 640 260 760 440 690V800H-20Z" fill="#22384a"/><rect x="155" y="310" width="100" height="95" rx="16" fill="#2b3d2c"/></svg>
      <i class="av map__me">${esc(c.name.slice(0, 1))}</i><div class="card pad map__c"><b>${esc(c.name)}</b><span>A térkép itt csak rajz: a demó nem kér és nem mutat helyet. Az appban a legfrissebb pozíció látszik, titkosítva érkezik.</span></div></div>`;
  }

  function parApprove(c) {
    const q = ui.adjust && c.par.requests.find((x) => x.id === ui.adjust.id);
    if (!q) return '';
    const m = ui.adjust.minutes;
    const r = c.par.report;
    const list = [15, q.minutes, 30].filter((v, i, a) => a.indexOf(v) === i).sort((a, b) => a - b).map((v) => [v, String(v)]);
    return sheet(`<div class="aphead"><i class="av">${esc(c.name.slice(0, 1))}</i><span><b class="h2">${esc(c.name)} kérése</b><span>${hm(q.at)}${q.reason ? ` · ${esc(REASON[q.reason])}` : ''}</span></span></div>
      <div class="step"><button type="button" class="sq sq--r" data-act="adj-step" data-v="-5" aria-label="5 perccel kevesebb"${m <= 5 ? ' disabled' : ''}>${icon('i-minus')}</button><span><b>+${m}</b>perc ma</span><button type="button" class="sq sq--r" data-act="adj-step" data-v="5" aria-label="5 perccel több"${m >= 120 ? ' disabled' : ''}>${icon('i-plus')}</button></div>
      ${minutesChips('adj-set', list.concat([[10, 'Csak 10']]), m)}
      <p class="apinfo">${icon('i-hour')}Ma eddig ${dm(r.used)}${r.limit ? ` · keret ${dm(r.limit + r.bonus)}` : ''}</p>
      ${prim('req-yes', `Jóváhagyom · +${m} perc`, 'i-check', ` data-v="${q.id}"`)}
      <button type="button" class="caps caps--w caps--t" data-act="req-no" data-v="${q.id}">Most nem</button>`, 'adj-close', `${c.name} kérése`);
  }

  function renderPar() {
    const st = demo.state;
    const c = demo.child();
    const sub = ui.sub;
    let body;
    if (sub === 'limits') body = parLimits(c);
    else if (sub === 'protection') body = parProtection(c);
    else if (sub === 'phone') body = parPhone(c);
    else if (sub === 'day') body = parDay(c);
    else if (sub === 'sos') body = parSos(c);
    else if (sub === 'signals') body = `${parHeader(c, 'Jelzések', '', 'Ma')}${c.par.signals.length ? card(sigRows(c.par.signals.slice(0, 20)), 'lines') : card(row('i-bell', 'Nincs jelzés', ''))}${foot('Csak a témát és az időpontot látod. A tartalom a gyerek telefonján marad, és ott sem mentődik.')}`;
    else if (ui.tab === 'map') body = parMap(c);
    else if (ui.tab === 'settings') body = parSettings(c);
    else body = parToday(c);
    const where = `${c.id}:${ui.tab}:${sub || ''}:${ui.os}`;
    const entered = ui.prevTab !== where;
    ui.prevTab = where;
    const unread = ui.tab !== 'today' && c.par.signals.some((x) => x.fresh);
    return `
      <div class="scrwrap forest os-${ui.os}">
      ${statusBar(ui.os, st.net.parent, 64)}
      <div class="scr scr--tabs${entered ? ' is-enter' : ''}${ui.tab === 'map' && !sub ? ' scr--full' : ''}" data-scroll="par-${ui.tab}-${sub || ''}">${body}</div>
      ${tabs([['today', 'Ma', 'i-sun', unread], ['map', 'Térkép', ios() ? 'i-map' : 'i-pin'], ['settings', 'Beállítások', 'i-gear']], ui.tab, 'tab')}
      <i class="gest gest--still" aria-hidden="true"></i>
      ${ui.adjust ? parApprove(c) : ''}</div>`;
  }

  // ---------------- panel and wire ----------------
  function renderPanel() {
    const st = demo.state;
    const c = demo.child();
    const d = c.dev;
    $('sim-clock').textContent = hm(st.clock);
    $('panel').setAttribute('data-group', ui.group);
    for (const b of $('groups').querySelectorAll('button')) b.setAttribute('aria-pressed', String(b.getAttribute('data-v') === ui.group));
    $('sim-day').textContent = st.day ? `· ${st.day + 1}. nap` : '';
    const press = (id, on) => $(id).setAttribute('aria-pressed', String(!!on));
    press('btn-fail', d.failure);
    press('btn-stop', !d.running);
    press('net-child', c.online);
    press('net-parent', st.net.parent);
    press('net-relay', st.net.relay);
    $('net-child').textContent = c.online ? 'Gyerek telefonja online' : 'Gyerek telefonja offline';
    $('net-parent').textContent = st.net.parent ? 'Szülő telefonja online' : 'Szülő telefonja offline';
    $('net-relay').textContent = st.net.relay ? 'Szerver elérhető' : 'Szerver nem elérhető';
    press('auto-sync', st.autoSync);
    press('rm', ui.rm);
    for (const b of document.querySelectorAll('[data-act="os"]')) b.setAttribute('aria-pressed', String(b.getAttribute('data-v') === ui.os));
    press('run', !!ui.run);
    $('btn-adult').disabled = d.failure || d.slots.every((s) => s.kind === 'adult');
    let hint = 'A felnőtt kép egy rajzolt minta. A fekete lap ott jelenik meg, ahol a modell találatot jelez.';
    if (d.failure) hint = 'Modell hiba: a meglévő fekete lapok a helyükön maradnak, akkor is, ha a kép eltűnik (fail closed). Új képet csak a következő hibátlan elemzés néz meg.';
    else if (!d.running && d.settings.protection) hint = 'A védelem leállt, mint egy újraindítás után: a gyerek telefonján értesítés kéri az indítást, a szülő telefonja jelzi, hogy nem fut.';
    else if (!d.settings.protection) hint = 'A szülő kikapcsolta a képernyővédelmet (Szülő telefonja → Beállítások → AI képernyővédelem), ezért a minta nincs letakarva.';
    $('hint-protect').textContent = hint;
    const q = demo.waiting();
    $('queue').hidden = !q;
    $('queue').textContent = q ? `${q} vár` : '';
    $('kids-picker').innerHTML = st.children.map((k, i) => `<button type="button" data-act="select-child" data-v="${i}" aria-pressed="${i === st.active}">${esc(k.name)}</button>`).join('');
    $('btn-add').disabled = st.children.length >= demo.MAX_CHILDREN;
    $('kids-hint').textContent = st.children.length >= demo.MAX_CHILDREN
      ? 'Elérted a 8 gyereket: egy szülő telefonján ennél több nem lehet.'
      : 'Egy szülő telefonján legfeljebb 8 gyerek lehet, mindegyik külön családként, saját kulccsal.';

    const who = [`${c.name} · SafeFrame ${demo.APP_VERSION}`];
    if (!c.online) who.push('nincs net');
    if (d.failure) who.push('modell: időtúllépés');
    if (!d.running && d.settings.protection) who.push('védelem leállt');
    $('kid-who').textContent = who.join(' · ');
  }

  function renderWire() {
    const st = demo.state;
    if (st.wire.length === ui.wireLen) return;
    ui.wireLen = st.wire.length;
    $('wire-empty').hidden = st.wire.length > 0;
    const items = st.wire.slice(-40).reverse().map((w) => {
      const kid = st.children.find((k) => k.id === w.childId);
      const fam = kid ? kid.familyId : '';
      const [a, b] = HOP[w.hop];
      const from = w.hop === 'child>relay' || w.hop === 'relay>parent' ? 'gyerek' : 'szülő';
      const open = ui.openWire.has(w.n) ? ' open' : '';
      return `<li><details data-n="${w.n}"${open}>
        <summary><span class="wire__hop">${esc(a)} → ${esc(b)}</span><span class="wire__relay">család ${esc(fam)} · küldő: ${from} · ${w.bytes} bájt</span><span class="wire__t">${hm(w.clock)}</span></summary>
        <div class="wire__body">
          <p><b>A szerver ennyit lát:</b> egy ${w.bytes} bájtos titkosított borítékot a(z) ${esc(fam)} családnak. Hogy mi van benne, azt nem.</p>
          <p><b>A telefonok kinyitva ezt látják (${esc(TYPE[w.type] || w.type)}, ${esc(kid ? kid.name : '')}):</b></p>
          <pre>${esc(JSON.stringify(w.msg, null, 1).replace(/\[\s*([-\d.,\s]*?)\s*\]/g, (m, nums) => `[${nums.replace(/\s+/g, ' ')}]`))}</pre>
        </div></details></li>`;
    });
    $('wire-list').innerHTML = items.join('');
  }

  // ---------------- drawing ----------------
  function saveScroll(root) {
    const map = {};
    for (const el of root.querySelectorAll('[data-scroll]')) map[el.getAttribute('data-scroll')] = el.scrollTop;
    return map;
  }
  function restoreScroll(root, map) {
    for (const el of root.querySelectorAll('[data-scroll]')) {
      const k = el.getAttribute('data-scroll');
      if (k in map) el.scrollTop = map[k];
    }
  }

  function render() {
    ui.queued = false;
    const kidRoot = $('kid-screen');
    const parRoot = $('par-screen');
    const ks = saveScroll(kidRoot);
    const ps = saveScroll(parRoot);
    const hadFocus = document.activeElement && document.activeElement.id === 'kb-field';
    kidRoot.innerHTML = renderKid();
    parRoot.innerHTML = renderPar();
    restoreScroll(kidRoot, ks);
    restoreScroll(parRoot, ps);
    const log = $('chat-log');
    if (log) log.scrollTop = log.scrollHeight;
    if (hadFocus || ui.focusField) {
      ui.focusField = false;
      const f = $('kb-field');
      if (f) f.focus({ preventScroll: true });
    }
    renderPanel();
    renderWire();
    renderLight();
  }

  function renderLight() {
    const st = demo.state;
    const c = demo.child();
    const plates = c.dev.slots.filter((s) => s.plate).length;
    light.set({
      kid: c.online, parent: st.net.parent, relay: st.net.relay,
      stopped: c.dev.settings.protection && !c.dev.running, covered: plates > 0, blocked: demo.blocked(c),
    });
    if (plates > ui.plates) light.plate();
    ui.plates = plates;
    if (st.wire.length > ui.wireSeen) light.pass(st.wire.slice(ui.wireSeen).map((w) => w.hop));
    ui.wireSeen = st.wire.length;
  }

  function schedule() {
    if (ui.queued) return;
    ui.queued = true;
    Promise.resolve().then(render);
  }

  /** Every change made by a person (or the running clock) may have something to deliver. */
  function maybeSync() {
    if (ui.inSync || !demo.state.autoSync || ui.syncTimer || !demo.waiting()) return;
    // A short wait, so "Elküldve…" is visible before the answer comes back.
    ui.syncTimer = setTimeout(() => {
      ui.syncTimer = 0;
      ui.inSync = true;
      try { demo.sync(); } finally { ui.inSync = false; }
    }, 1100);
  }

  demo.subscribe(() => {
    schedule();
    maybeSync();
  });

  function announce(text) {
    $('announce').textContent = text;
  }

  // ---------------- the running clock ----------------
  function stopRun() {
    if (ui.run) clearInterval(ui.run);
    ui.run = null;
    schedule();
  }
  function startRun() {
    if (ui.run) return;
    ui.runTicks = 0;
    ui.run = setInterval(() => {
      ui.runTicks++;
      // Stops by itself: at the block screen, at the end of the day, in a hidden tab, after 3 hours.
      if (document.hidden || demo.blocked(demo.child()) || demo.state.clock >= 24 * 60 - 1 || ui.runTicks > 180) { stopRun(); return; }
      demo.advance(1);
    }, 1000);
    schedule();
  }

  // ---------------- input ----------------
  function act(name, v) {
    const st = demo.state;
    const c = demo.child();
    switch (name) {
      // panel
      case 'group': ui.group = v; schedule(); break;
      case 'advance': demo.advance(Number(v)); break;
      case 'run': if (ui.run) stopRun(); else startRun(); break;
      case 'end-day': demo.endOfDay(); ui.tab = 'today'; ui.sub = 'day'; showPhone('par'); announce('A napi összefoglaló a szülő telefonján, a Ma lapon.'); break;
      case 'new-day': demo.newDay(); break;
      case 'adult': ui.home = false; ui.pin = null; if (demo.adultArrives()) { showPhone('kid'); announce('A minta megjelent a Képek appban.'); } break;
      case 'adult-off': demo.adultLeaves(); break;
      case 'fail': demo.setFailure(!c.dev.failure); break;
      case 'stop': if (c.dev.running) demo.stopProtection(); else demo.restartProtection(); break;
      case 'phrase':
        if (demo.blocked(c)) { announce('Elfogyott az idő: előbb kérj vagy adj több időt.'); break; }
        ui.home = false; ui.pin = null;
        demo.open('chat');
        if (c.dev.kb.field !== 'message') demo.setField('message');
        demo.setText(v);
        ui.focusField = true;
        showPhone('kid');
        break;
      case 'password':
        if (demo.blocked(c)) break;
        ui.home = false; ui.pin = null;
        demo.open('chat');
        demo.setField('password');
        ui.focusField = true;
        showPhone('kid');
        break;
      case 'net': demo.setNet(v, !(v === 'child' ? c.online : st.net[v])); break;
      case 'auto-sync': demo.setAutoSync(!st.autoSync); break;
      case 'sync': ui.inSync = true; try { demo.sync(); } finally { ui.inSync = false; } break;
      case 'local-plus': demo.localPlus15(); showPhone('kid'); break;
      case 'select-child': demo.selectChild(Number(v)); ui.adjust = null; ui.sosAsk = false; ui.pin = null; break;
      case 'next-child': demo.selectChild((st.active + 1) % st.children.length); ui.adjust = null; ui.sosAsk = false; ui.pin = null; break;
      case 'os': ui.os = v === 'ios' ? 'ios' : 'android'; schedule(); break;
      case 'nosim': hintToast(); break;
      case 'add-child': demo.addChild(); break;
      case 'rm': ui.rm = !ui.rm; applyMotion(); schedule(); break;
      case 'reset': stopRun(); demo.reset(); Object.assign(ui, { tab: 'today', sub: null, home: false, pin: null, sosAsk: false, askMinutes: 15, askReason: null, adjust: null, wireLen: -1, wireSeen: 0, plates: 0 }); ui.openWire.clear(); break;
      case 'show-phone': showPhone(v); break;
      // child phone
      case 'kid-open': ui.home = false; ui.sosAsk = false; demo.open(v); break;
      case 'kid-home': ui.home = true; ui.pin = null; ui.sosAsk = false; schedule(); break;
      case 'kid-close': demo.open('today'); break;
      case 'ask-set': ui.askMinutes = Number(v); schedule(); break;
      case 'ask-quick': demo.askMore(15, ui.askReason); break;
      case 'sos-ask': ui.sosAsk = true; schedule(); break;
      case 'sos-no': ui.sosAsk = false; schedule(); break;
      case 'sos-yes': ui.sosAsk = false; demo.sos(); schedule(); break;
      case 'sos-close': demo.closeSos(); break;
      case 'pause-ask': demo.askPause(); break;
      case 'pin-open': ui.pin = 0; schedule(); break;
      case 'pin-close': ui.pin = null; schedule(); break;
      case 'pin-key':
        // Any four digits open it here; only how many were pressed is kept.
        ui.pin = v === 'x' ? Math.max(0, ui.pin - 1) : ui.pin + 1;
        if (ui.pin >= 4) { ui.pin = null; demo.localPlus15(); }
        schedule();
        break;
      case 'kid-ask': ui.home = false; ui.askMinutes = 15; ui.askReason = null; demo.open('ask'); break;
      case 'ask-step': ui.askMinutes = Math.min(120, Math.max(5, ui.askMinutes + Number(v))); schedule(); break;
      case 'ask-reason': ui.askReason = ui.askReason === v ? null : v; schedule(); break;
      case 'ask-send': demo.askMore(ui.askMinutes, ui.askReason); break;
      case 'kid-toast-x': demo.dismissToast(); break;
      case 'restart': demo.restartProtection(); break;
      case 'field': demo.setField(v); ui.focusField = true; break;
      case 'key': demo.typeKey(v); ui.focusField = true; break;
      case 'bksp': demo.backspace(); ui.focusField = true; break;
      case 'enter': {
        const res = demo.enter();
        ui.focusField = true;
        if (res === 'nudged') announce('Figyelmeztetés: nyomj OK-t, utána a következő Enter elküldi.');
        break;
      }
      case 'nudge-ok': demo.nudgeOk(); ui.focusField = true; break;
      // parent phone
      case 'tab': ui.tab = v; ui.sub = null; ui.adjust = null; schedule(); break;
      case 'par-sub': ui.sub = v; if (v === 'signals') demo.markSignalsRead(); schedule(); break;
      case 'par-back': ui.sub = null; schedule(); break;
      case 'adj-close': ui.adjust = null; schedule(); break;
      case 'adj-set': if (ui.adjust) ui.adjust.minutes = Number(v); schedule(); break;
      case 'limit-set': demo.setSetting('limit', Number(v)); break;
      case 'sos-answer': demo.answerSos(v); break;
      case 'resume': demo.resumeAll(); break;
      case 'resend': demo.resend(); break;
      case 'par-plus15': demo.plus15(); break;
      case 'req-adjust': {
        const id = Number(v);
        const q = c.par.requests.find((r) => r.id === id);
        ui.adjust = ui.adjust && ui.adjust.id === id ? null : q ? { id, minutes: q.minutes } : null;
        schedule();
        break;
      }
      case 'adj-step': if (ui.adjust) ui.adjust.minutes = Math.min(120, Math.max(5, ui.adjust.minutes + Number(v))); schedule(); break;
      case 'req-yes': {
        const id = Number(v);
        const minutes = ui.adjust && ui.adjust.id === id ? ui.adjust.minutes : undefined;
        ui.adjust = null;
        demo.answer(id, true, minutes);
        break;
      }
      case 'req-no': ui.adjust = null; demo.answer(Number(v), false); break;
      case 'signals-read': demo.markSignalsRead(); break;
      case 'limit-step': demo.setSetting('limit', c.par.desired.limit + Number(v)); break;
      case 'prot': demo.setSetting('protection', !c.par.desired.protection); break;
      case 'freq': demo.setSetting('freq', v); break;
      case 'nudges': demo.setSetting('nudges', !c.par.desired.nudges); break;
      case 'dbg': demo.setSetting('plateDebug', !c.par.desired.plateDebug); break;
      default: break;
    }
  }

  const SHOWN = ['adult', 'phrase', 'password', 'end-day', 'local-plus', 'stop'];
  const narrow = window.matchMedia ? window.matchMedia('(max-width: 760px)') : null;
  document.addEventListener('click', (e) => {
    const el = e.target.closest('[data-act]');
    if (!el || el.disabled) return;
    const name = el.getAttribute('data-act');
    act(name, el.getAttribute('data-v'));
    // On a narrow screen the phone is below the panel: go and see what the press has done.
    if (SHOWN.includes(name) && el.closest('#panel') && narrow && narrow.matches) {
      $('phones').scrollIntoView({ behavior: ui.rm ? 'auto' : 'smooth', block: 'start' });
    }
  });

  // The keyboard's text field also takes a real keyboard while it has the focus.
  document.addEventListener('keydown', (e) => {
    if (!e.target || e.target.id !== 'kb-field' || e.ctrlKey || e.metaKey || e.altKey) return;
    if (e.key === 'Enter') { e.preventDefault(); act('enter'); }
    else if (e.key === 'Backspace') { e.preventDefault(); act('bksp'); }
    else if (e.key.length === 1) { e.preventDefault(); demo.typeKey(e.key); ui.focusField = true; }
  });

  // Which wire rows are open survives a redraw (toggle does not bubble; capture reaches it).
  document.addEventListener('toggle', (e) => {
    const d = e.target;
    if (!d || d.tagName !== 'DETAILS' || !d.hasAttribute('data-n')) return;
    const n = Number(d.getAttribute('data-n'));
    if (d.open) ui.openWire.add(n);
    else ui.openWire.delete(n);
  }, true);

  /** Something the real app does and this simulation does not: said once, in plain words. */
  function hintToast() {
    const box = $('nosim');
    box.hidden = false;
    box.classList.remove('is-in');
    void box.offsetWidth;
    box.classList.add('is-in');
    clearTimeout(ui.nosimTimer);
    ui.nosimTimer = setTimeout(() => { box.hidden = true; }, 2600);
  }

  document.addEventListener('visibilitychange', () => { if (document.hidden && ui.run) stopRun(); });

  function showPhone(which) {
    ui.phone = which === 'par' ? 'par' : 'kid';
    $('stage').setAttribute('data-show', ui.phone);
    $('tab-kid').setAttribute('aria-selected', String(ui.phone === 'kid'));
    $('tab-par').setAttribute('aria-selected', String(ui.phone === 'par'));
    schedule();
  }

  function applyMotion() {
    document.documentElement.classList.toggle('rm', ui.rm);
  }
  if (reduceQuery && reduceQuery.addEventListener) {
    reduceQuery.addEventListener('change', (e) => { ui.rm = e.matches; applyMotion(); schedule(); });
  }

  applyMotion();
  $('demo').hidden = false;
  render();
})();

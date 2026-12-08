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
  if (!SF) return;
  const demo = SF.create();
  const $ = (id) => document.getElementById(id);

  // ---------------- the app's own words (res/values/strings.xml) ----------------
  const REASON = { HOMEWORK: 'Házi feladat', FINISH_GAME: 'Befejezem a játékot', TALKING: 'Beszélgetek', MUSIC_SPORT: 'Zene / edzés', READING: 'Olvasok', FAMILY: 'Családi program' };
  const SIGNAL = {
    BULLYING: 'Zaklatás', GROOMING: 'Gyanús közeledés', PERSONAL_DATA: 'Személyes adat megosztása', SELF_HARM: 'Önbántás',
    EXPLICIT_IMAGE: 'Felnőtt tartalom a képernyőn', LIMIT_REACHED: 'Elfogyott a napi idő',
  };
  const SEVERITY = { HIGH: 'Magas kockázat', MEDIUM: 'Figyelmet érdemel', LOW: 'Tájékoztatás' };
  const NUDGE = {
    BULLYING: 'Biztos elküldöd? Így hangzik annak, aki megkapja.',
    GROOMING: 'Ha valaki titkolózást vagy képet kér tőled, szólj egy felnőttnek, akiben megbízol',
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
    quick_action: 'gyors művelet: +15 perc',
  };
  const PARENT_SEES = [
    'Képernyőidő appokra bontva',
    'Jelzés: téma, időpont, súlyosság',
    'A több időre vonatkozó kéréseid',
    'Ha a képernyővédelem eltakart valamit vagy leállt, időponttal, és hányszor takart ma (csak a szám)',
    'A telefonod akkuját (5%-os lépésben), a SafeFrame verzióját és hogy mikor jelentkezett utoljára',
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
  function dur(min) {
    const m = Math.max(0, Math.round(min));
    if (m < 60) return `${m} perc`;
    const h = Math.floor(m / 60);
    const r = m % 60;
    return r ? `${h} óra ${r} perc` : `${h} óra`;
  }
  const icon = (id, cls) => `<svg class="ic${cls ? ` ${cls}` : ''}" aria-hidden="true"><use href="#${id}"/></svg>`;
  const btn = (act, label, extra) => `<button type="button" data-act="${act}"${extra || ''}>${label}</button>`;
  function greeting(clock) {
    if (clock < 10 * 60) return 'Jó reggelt';
    if (clock < 18 * 60) return 'Szia';
    if (clock < 22 * 60) return 'Jó estét';
    return 'Jó éjt';
  }
  function ring(fraction, cls) {
    const p = Math.max(0, Math.min(1, fraction)) * 100;
    return `<svg class="ring ${cls || ''}" viewBox="0 0 120 120" aria-hidden="true"><circle cx="60" cy="60" r="50" class="ring__trk"/><circle cx="60" cy="60" r="50" class="ring__arc" pathLength="100" stroke-dasharray="${p.toFixed(1)} 100"/></svg>`;
  }
  function inFlight(c, type) {
    const st = demo.state;
    return st.parentOut.some((e) => e.childId === c.id && e.type === type) || c.toChild.some((e) => e.type === type);
  }

  // ---------------- page state that is not the family's ----------------
  const reduceQuery = window.matchMedia ? window.matchMedia('(prefers-reduced-motion: reduce)') : null;
  const ui = {
    phone: 'kid',
    tab: 'today',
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

  // ---------------- child phone ----------------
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
    return `<div class="note${fresh ? ' is-in' : ''}" role="status"><span class="note__app">${icon('sf-logo', 'note__logo')} SafeFrame · most</span><b>${esc(title)}</b><span>${esc(text)}</span><button type="button" class="note__x" data-act="kid-toast-x" aria-label="Értesítés bezárása">×</button></div>`;
  }

  function kidStartNote(c) {
    const d = c.dev;
    if (!d.settings.protection || d.running) return '';
    return `<div class="note note--sys" role="status"><span class="note__app">${icon('sf-logo', 'note__logo')} SafeFrame</span><b>Képernyővédelem: indításra vár</b><span>Bekapcsoláskor az Android rákérdez a képernyőrögzítésre. Ez csak helyi elemzést jelent.</span><button type="button" class="note__act" data-act="restart">Indítás</button></div>`;
  }

  function kidToday(c) {
    const d = c.dev;
    const st = demo.state;
    const left = demo.remaining(c);
    const allow = demo.allowance(c);
    const noLimit = d.settings.limit <= 0;
    let req = '';
    const r = d.request;
    if (r) {
      const rows = {
        pending: [`Kérésed elküldve: ${dur(r.minutes)}`, 'A szülőd a Szülői módban hagyhatja jóvá'],
        approved: [`Megkaptad: +${dur(r.granted)}`, 'Hozzáadva a mai időhöz'],
        denied: ['A szülőd most nem adott több időt', 'Később kérhetsz újra.'],
        expired: ['A kérésedre nem jött válasz', 'Két óra után lejár. Kérhetsz újra.'],
      }[r.status];
      req = `<div class="krow">${icon('i-clock', 'krow__ic')}<span><b>${esc(rows[0])}</b>${esc(rows[1])}</span></div>`;
    }
    let prot;
    if (!d.settings.protection) prot = ['Képernyővédelem', 'A szülő nem kapcsolta be'];
    else if (!d.running) prot = ['Képernyővédelem', 'Indításra vár'];
    else prot = ['Képernyővédelem bekapcsolva', d.covered ? `Ma ${d.covered} alkalommal takart` : 'Ma még nem takart el semmit'];
    const pending = r && r.status === 'pending';
    return `
      <p class="k-hello">${esc(greeting(st.clock))}, ${esc(c.name)}</p>
      <h3 class="k-day">Ma</h3>
      <div class="paper kcard">
        <div class="kring">${ring(noLimit ? 1 : left / Math.max(1, allow), 'ring--kid')}<span>${noLimit ? '<b>∞</b>ma nincs keret' : `<b>${left}</b>perc maradt`}</span></div>
        <div class="kstats"><span><b>${esc(dur(d.used))}</b>Ma eddig</span><span><b>${noLimit ? 'Nincs' : esc(dur(allow))}</b>Időkeret${d.bonus ? ` (+${d.bonus})` : ''}</span></div>
      </div>
      ${req}
      <div class="krow"><i class="krow__plate" aria-hidden="true"></i><span><b>${esc(prot[0])}</b>${esc(prot[1])}</span></div>
      <button type="button" class="pbtn" data-act="kid-ask"${pending || noLimit ? ' disabled' : ''}>Több időt kérek</button>
      <div class="krow krow--help"><span><b>Kék Vonal · 116-111</b>Ingyenes, névtelen, éjjel-nappal hívható</span></div>`;
  }

  function kidAsk() {
    const chips = demo.REASONS.map((k) => `<button type="button" class="chip" data-act="ask-reason" data-v="${k}" aria-pressed="${ui.askReason === k}">${esc(REASON[k])}</button>`).join('');
    return `
      <button type="button" class="back" data-act="kid-open" data-v="today">${icon('i-back')} Vissza</button>
      <h3 class="k-title">Mennyi időt kérsz?</h3>
      <p class="k-sub">A szülőd a Szülői módban látja a kérést, és eldönti.</p>
      <div class="paper stepper">
        <button type="button" data-act="ask-step" data-v="-5" aria-label="5 perccel kevesebb"${ui.askMinutes <= 5 ? ' disabled' : ''}>−</button>
        <span><b>${ui.askMinutes}</b>perc</span>
        <button type="button" data-act="ask-step" data-v="5" aria-label="5 perccel több"${ui.askMinutes >= 120 ? ' disabled' : ''}>+</button>
      </div>
      <p class="k-label">Mire kell? (nem kötelező)</p>
      <div class="chips">${chips}</div>
      <button type="button" class="pbtn" data-act="ask-send">Kérés küldése · ${esc(dur(ui.askMinutes))}</button>`;
  }

  function kidSee() {
    return `
      <button type="button" class="back" data-act="kid-open" data-v="today">${icon('i-back')} Vissza</button>
      <h3 class="k-title">Mit lát a SafeFrame?</h3>
      <p class="k-sub">Ezt mindig megnézheted. Ha valami nem tiszta, kérdezd meg a szüleidet.</p>
      <p class="sec">Amit a szülő lát</p>
      <ul class="list" role="list">${PARENT_SEES.map((t) => `<li>${esc(t)}</li>`).join('')}</ul>
      <p class="sec">Amit soha nem lát és nem küld el</p>
      <ul class="list list--never" role="list">${NEVER.map((t) => `<li>${esc(t)}</li>`).join('')}</ul>
      <p class="foot-note">Egy jelzés így néz ki: „Zaklatás · 21:40 · magas”. Hogy mi volt az üzenetben, azt senki nem látja.</p>`;
  }

  function kidFeed(c) {
    const d = c.dev;
    const tiles = d.slots.map((s, i) => {
      let plate = '';
      if (s.plate) {
        const fresh = !ui.seenPlates.has(s.plateAt);
        ui.seenPlates.add(s.plateAt);
        const dbg = d.settings.plateDebug ? '<span class="plate__dbg">felnőtt tartalom · 0.87</span>' : '';
        plate = `<div class="plate${fresh ? ' is-in' : ''}" role="img" aria-label="Fekete takarás">${dbg}</div>`;
      }
      const art = s.kind === 'adult' ? SAMPLE : ART[s.art % ART.length];
      return `<div class="tile${i % 3 === 0 ? ' tile--tall' : ''}">${art}${plate}</div>`;
    });
    return `
      <div class="app-head"><b>Képek</b><span>hírfolyam</span></div>
      <div class="feed"><div class="feed__col">${tiles[0]}${tiles[2]}${tiles[4]}</div><div class="feed__col">${tiles[1]}${tiles[3]}${tiles[5]}</div></div>`;
  }

  const KEYS = [
    ['q', 'w', 'e', 'r', 't', 'z', 'u', 'i', 'o', 'p', 'ő'],
    ['a', 's', 'd', 'f', 'g', 'h', 'j', 'k', 'l', 'é', 'á'],
    ['y', 'x', 'c', 'v', 'b', 'n', 'm', 'ö', 'ü', 'ú'],
  ];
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
    const rows = KEYS.map((row, ri) => `<div class="kb__row">${row.map((k) => `<button type="button" class="key" data-act="key" data-v="${k}" tabindex="-1">${k}</button>`).join('')}${ri === 2 ? `<button type="button" class="key key--fn" data-act="bksp" aria-label="Törlés" tabindex="-1">${icon('i-del')}</button>` : ''}</div>`).join('');
    return `
      <div class="app-head"><b>Üzenetek</b><span>Edzés csapat</span></div>
      <div class="chat" id="chat-log">${bubbles}</div>
      <div class="seg" role="group" aria-label="Mező">
        <button type="button" data-act="field" data-v="message" aria-pressed="${!pw}">Üzenet</button>
        <button type="button" data-act="field" data-v="password" aria-pressed="${pw}">${icon('i-lock')} Jelszó</button>
      </div>
      <div class="field${pw ? ' field--pw' : ''}" id="kb-field" tabindex="0" role="textbox" aria-label="${pw ? 'Jelszó' : 'Üzenet'}" aria-multiline="false">${shown || `<span class="field__ph">${pw ? 'Jelszó' : 'Üzenet'}</span>`}<i class="caret" aria-hidden="true"></i></div>
      <div class="kb${pw ? ' kb--pw' : ''}" aria-label="SafeFrame billentyűzet">
        ${pw ? '<p class="kb__pw">Jelszómező: a billentyűzet itt nem javasol, nem tanul és nem ellenőriz semmit.</p>' : nudge}
        ${rows}
        <div class="kb__row"><button type="button" class="key key--fn" data-act="key" data-v="," tabindex="-1">,</button><button type="button" class="key key--space" data-act="key" data-v=" " tabindex="-1" aria-label="szóköz">szóköz</button><button type="button" class="key key--fn" data-act="key" data-v="." tabindex="-1">.</button><button type="button" class="key key--send" data-act="enter" aria-label="Küldés" tabindex="-1">${icon('i-send')}</button></div>
      </div>`;
  }

  function kidBlocked(c) {
    const r = c.dev.request;
    const pending = r && r.status === 'pending';
    return `
      <div class="block">
        ${icon('sf-logo', 'block__logo')}
        <h3>Mára ennyi volt</h3>
        <p>Ha valami fontos, kérj több időt. A szülőd eldönti.</p>
        ${pending ? '<p class="block__sent">Elküldted a kérést. A szülőd a Szülői módban látja.</p>' : `<button type="button" class="pbtn" data-act="block-ask">Több időt kérek (${esc(dur(15))})</button>`}
        <button type="button" class="ghost" data-act="kid-open" data-v="see">Mit lát a SafeFrame?</button>
      </div>`;
  }

  function renderKid() {
    const c = demo.child();
    const d = c.dev;
    const st = demo.state;
    const screen = d.screen;
    let body;
    if (screen === 'blocked') body = kidBlocked(c);
    else if (screen === 'ask') body = kidAsk();
    else if (screen === 'see') body = kidSee();
    else if (screen === 'feed') body = kidFeed(c);
    else if (screen === 'chat') body = kidChat(c);
    else body = kidToday(c);
    const entered = ui.prevKid !== `${c.id}:${screen}`;
    ui.prevKid = `${c.id}:${screen}`;
    const dock = screen === 'blocked' ? '' : `
      <nav class="dock" aria-label="Appok">
        <button type="button" data-act="kid-open" data-v="today" aria-current="${screen === 'today' || screen === 'ask' || screen === 'see'}">${icon('sf-logo')}<span>SafeFrame</span></button>
        <button type="button" data-act="kid-open" data-v="feed" aria-current="${screen === 'feed'}">${icon('i-image')}<span>Képek</span></button>
        <button type="button" data-act="kid-open" data-v="chat" aria-current="${screen === 'chat'}">${icon('i-chat')}<span>Üzenetek</span></button>
        <button type="button" data-act="kid-open" data-v="see" aria-current="false">${icon('i-eye')}<span>Mit lát?</span></button>
      </nav>`;
    return `
      <div class="sbar"><span>${hm(st.clock)}</span><i class="island" aria-hidden="true"></i><span class="sbar__r">${icon(c.online ? 'i-wifi' : 'i-wifi-off')}<span class="sr-only">${c.online ? 'online' : 'nincs net'}</span> ${d.battery}%</span></div>
      ${kidStartNote(c)}${kidToast(c)}
      <div class="scr${entered ? ' is-enter' : ''}${screen === 'chat' ? ' scr--chat' : ''}" data-scroll="kid-${screen}">${body}</div>
      ${dock}`;
  }

  // ---------------- parent phone ----------------
  function applyLine(c, key) {
    if (demo.applyStatus(key, c) === 'applied') return `<p class="apply apply--ok">${icon('i-check')} Alkalmazva a gyerek telefonján</p>`;
    const st = demo.state;
    if (st.clock - c.par.seenAt > 5 || !c.online || !st.net.relay) {
      return `<p class="apply apply--wait">Elküldve, vár a gyerek telefonjára (utoljára jelentkezett: ${hm(c.par.seenAt)})</p>`;
    }
    return '<p class="apply apply--wait">Elküldve, a gyerek telefonja még nem erősítette meg</p>';
  }
  function sw(act, on, label, sub, extra) {
    return `<div class="trow"><span><b>${esc(label)}</b>${sub ? esc(sub) : ''}</span><button type="button" class="sw" role="switch" aria-checked="${on}" data-act="${act}"${extra || ''} aria-label="${esc(label)}"><i></i></button></div>`;
  }

  function parToday(c) {
    const st = demo.state;
    const r = c.par.report;
    const allow = r.limit + r.bonus;
    const left = Math.max(0, allow - r.used);
    const noLimit = r.limit <= 0;
    let out = '';
    const s = st.summary;
    if (s && s.childId === c.id) {
      out += `<div class="paper sum"><p class="eyebrow-s">Napi összefoglaló · ${esc(c.name)}</p>
        <dl>
          <div><dt>Képernyőidő</dt><dd>${esc(dur(s.used))}${noLimit ? '' : ` / ${esc(dur(s.limit + s.bonus))}`}</dd></div>
          <div><dt>Takarás</dt><dd>${s.covered} alkalom</dd></div>
          <div><dt>Jelzések</dt><dd>${s.signals}${s.high ? ` (${s.high} magas)` : ''}</dd></div>
          <div><dt>Kérések</dt><dd>${s.approved} jóváhagyva, ${s.denied} elutasítva</dd></div>
        </dl>
        <p class="sum__foot">Csak számok és témák. Utoljára jelentkezett: ${hm(s.seenAt)}.</p></div>`;
    }
    if (demo.isStale(c)) {
      out += `<div class="warn"><b>${esc(c.name)} telefonja régóta nem jelentkezett</b><span>Utoljára ${hm(c.par.seenAt)}. Lehet, hogy ki van kapcsolva vagy nincs neten.</span></div>`;
    }
    out += `<div class="pcard">
      <p class="pcard__h">${esc(c.name)} ma</p>
      <div class="pusage">${ring(noLimit ? 0 : r.used / Math.max(1, allow), 'ring--par')}<div><b class="big">${esc(dur(r.used))}</b><span>${noLimit ? 'Ma nincs időkeret' : left > 0 ? `Még ${esc(dur(left))} van hátra` : 'A mai időkeret elfogyott'}</span></div></div>
      <div class="pchips"><span>Keret: ${noLimit ? 'Nincs' : esc(dur(r.limit))}${r.bonus ? ` +${r.bonus}` : ''}</span><span>Akku ${r.battery}%</span><span>Jelentkezett: ${hm(c.par.seenAt)}</span></div>
      <div class="quick">${btn('par-plus15', '+15 perc', inFlight(c, 'quick_action') ? ' disabled' : '')}${inFlight(c, 'quick_action') ? '<span class="quick__sent">Elküldve, a gyerek telefonjára vár</span>' : ''}</div>
    </div>`;
    if (c.par.desired.protection && r.running === false) {
      out += `<div class="warn"><b>A képernyővédelem nem fut ${esc(c.name)} telefonján</b><span>Ott értesítés kéri, hogy újra elindítsák. Újraindítás után ez mindig kell.</span></div>`;
    } else if (r.running) {
      out += `<div class="prow"><i class="krow__plate" aria-hidden="true"></i><span><b>Képernyővédelem</b>${r.covered ? `Ma ${r.covered} alkalommal takart` : 'Fut. Ma még nem takart el semmit.'}</span></div>`;
    } else {
      out += '<div class="prow"><i class="krow__plate" aria-hidden="true"></i><span><b>Képernyővédelem</b>Kikapcsolva</span></div>';
    }

    out += '<p class="sec">Kérések</p>';
    if (!c.par.requests.length) out += '<p class="empty">Most nincs nyitott kérés.</p>';
    for (const q of c.par.requests) {
      const adj = ui.adjust && ui.adjust.id === q.id ? ui.adjust.minutes : null;
      out += `<div class="paper req">
        <button type="button" class="req__t" data-act="req-adjust" data-v="${q.id}" aria-expanded="${adj !== null}"><b>${esc(c.name)} +${q.minutes} percet kér</b><span>${q.reason ? esc(REASON[q.reason]) + ' · ' : ''}${st.clock - q.at < 2 ? 'most' : hm(q.at)}</span></button>
        ${adj !== null ? `<div class="stepper stepper--s"><button type="button" data-act="adj-step" data-v="-5" aria-label="5 perccel kevesebb"${adj <= 5 ? ' disabled' : ''}>−</button><span><b>${adj}</b>perc</span><button type="button" data-act="adj-step" data-v="5" aria-label="5 perccel több"${adj >= 120 ? ' disabled' : ''}>+</button></div>
          <button type="button" class="pbtn" data-act="req-yes" data-v="${q.id}">Jóváhagyom · +${esc(dur(adj))}</button>` : `<div class="req__b">${btn('req-yes', 'Mehet', ` data-v="${q.id}" class="pbtn pbtn--s"`)}${btn('req-no', 'Most nem', ` data-v="${q.id}" class="ghost ghost--s"`)}</div>`}
      </div>`;
    }
    if (c.par.requests.length) out += '<p class="foot-note">Koppints a kérésre, ha más időt adnál, mint amennyit kért.</p>';

    const fresh = c.par.signals.filter((x) => x.fresh).length;
    out += '<p class="sec">Legutóbbi jelzések</p>';
    if (fresh) out += '<p class="mark"><button type="button" class="link" data-act="signals-read">Mind olvasott</button></p>';
    if (!c.par.signals.length) {
      out += '<div class="empty"><b>Nincs jelzés</b><br>Ha a SafeFrame valami fontosat észlel, itt látod: témát, időpontot, súlyosságot.</div>';
    } else {
      out += `<ul class="sig" role="list">${c.par.signals.slice(0, 8).map((x) => `<li class="sig--${x.severity.toLowerCase()}"><span><b>${esc(SIGNAL[x.category] || x.category)}</b>${x.day < st.day ? 'tegnap ' : ''}${hm(x.clock)} · ${esc(SEVERITY[x.severity])}</span>${x.fresh ? '<em>ÚJ</em>' : ''}</li>`).join('')}</ul>`;
    }
    out += '<p class="foot-note">Csak a témát és az időpontot látod. A tartalom a gyerek telefonján marad, és ott sem mentődik.</p>';

    const week = c.par.week.concat([r.used]);
    const max = Math.max(60, ...week);
    const avg = Math.round(week.reduce((a, b) => a + b, 0) / week.length);
    const days = ['H', 'K', 'Sze', 'Cs', 'P', 'Szo', 'Ma'];
    const bars = week.map((m, i) => {
      const h = Math.max(2, Math.round((m / max) * 60));
      return `<g><rect x="${i * 30 + 6}" y="${70 - h}" width="18" height="${h}" rx="4" class="${i === week.length - 1 ? 'bar bar--today' : 'bar'}"/><text x="${i * 30 + 15}" y="84" text-anchor="middle">${days[i + 7 - week.length] || ''}</text></g>`;
    }).join('');
    out += `<p class="sec">Ez a hét</p><div class="pcard week"><svg viewBox="0 0 210 88" role="img" aria-label="Az elmúlt hét nap képernyőideje percben: ${week.join(', ')}">${bars}</svg><p><b>${esc(dur(avg))}</b> átlag naponta</p></div>`;
    return out;
  }

  function parLimits(c) {
    const p = c.par.desired;
    return `
      <h3 class="p-title">Korlátok</h3>
      <p class="sec">Napi időkeret</p>
      <div class="pcard">
        <div class="trow"><span><b>Időkeret</b>${p.limit ? esc(dur(p.limit)) : 'Nincs'}</span>
          <div class="stepper stepper--s stepper--inline"><button type="button" data-act="limit-step" data-v="-15" aria-label="Csökkentés 15 perccel"${p.limit <= 0 ? ' disabled' : ''}>−</button><button type="button" data-act="limit-step" data-v="15" aria-label="Növelés 15 perccel"${p.limit >= 720 ? ' disabled' : ''}>+</button></div></div>
        ${applyLine(c, 'limit')}
      </div>
      <p class="foot-note">Az összes app együtt, a mindig engedélyezettek nélkül. Éjfélkor újraindul.</p>`;
  }

  function parProtection(c) {
    const p = c.par.desired;
    const r = c.par.report;
    const status = !p.protection ? 'Kikapcsolva' : r.running ? 'Fut' : 'Engedélyre vár';
    const radios = demo.FREQUENCIES.map((f) => `<button type="button" class="radio" role="radio" aria-checked="${p.freq === f}" data-act="freq" data-v="${f}"${p.protection ? '' : ' disabled'}><i></i><span><b>${esc(FREQ[f][0])}</b>${esc(FREQ[f][1])}</span></button>`).join('');
    return `
      <h3 class="p-title">AI képernyővédelem</h3>
      <p class="p-sub">A gyerek telefonján egy AI modell fekete takarással eltakarja a felnőtt tartalmat, más appok felett is.</p>
      <div class="pcard">
        <p class="kv"><span>${esc(c.name)} telefonján</span><b>${status}</b></p>
        ${sw('prot', p.protection, 'Bekapcsolva', 'A felnőtt tartalmat fekete négyzet takarja')}
        ${applyLine(c, 'protection')}
      </div>
      <p class="sec">Milyen gyakran nézze?</p>
      <div class="pcard" role="radiogroup" aria-label="Milyen gyakran nézze?">${radios}${applyLine(c, 'freq')}</div>
      <p class="foot-note">A ritkább ellenőrzés kevesebb akkut fogyaszt, de lassabban takar, amikor új kép jelenik meg.</p>`;
  }

  function parPhone(c) {
    const p = c.par.desired;
    return `
      <h3 class="p-title">A gyerek telefonja</h3>
      <p class="p-sub">Ezek a gyerek telefonján érvényesek. A gyerek telefonja a következő szinkronnál alkalmazza és visszaigazolja őket.</p>
      <p class="sec">Beállítások a gyerek telefonján</p>
      <div class="pcard">
        ${sw('nudges', p.nudges, 'Szólás küldés előtt', 'Kockázatos üzenetnél egy rövid kérdés jelenik meg')}
        ${applyLine(c, 'nudges')}
        ${sw('dbg', p.plateDebug, 'Debug: biztonság a takarásokon', 'A gyerek telefonján a fekete takarásokon látszik, mit talált a modell és hány százalékban biztos benne.')}
        ${applyLine(c, 'plateDebug')}
      </div>
      <p class="foot-note">Végponttól végpontig titkosítva megy át. A szerver nem látja, mit kapcsoltál.</p>
      <div class="pcard"><p class="kv"><span>App a gyerek telefonján</span><b>${esc(c.par.report.version)}</b></p></div>`;
  }

  function renderPar() {
    const st = demo.state;
    const c = demo.child();
    let body;
    if (ui.tab === 'limits') body = parLimits(c);
    else if (ui.tab === 'protection') body = parProtection(c);
    else if (ui.tab === 'phone') body = parPhone(c);
    else body = parToday(c);
    const entered = ui.prevTab !== `${c.id}:${ui.tab}`;
    ui.prevTab = `${c.id}:${ui.tab}`;
    const kids = st.children.length > 1
      ? `<div class="kids" role="group" aria-label="Gyerekek">${st.children.map((k, i) => {
        const dot = k.par.requests.length || k.par.signals.some((x) => x.fresh);
        return `<button type="button" class="kid-chip" data-act="select-child" data-v="${i}" aria-pressed="${i === st.active}"><i>${esc(k.name.slice(0, 1))}</i>${esc(k.name)}${dot ? '<em aria-label="új"></em>' : ''}</button>`;
      }).join('')}</div>`
      : '';
    const tab = (k, label) => `<button type="button" data-act="tab" data-v="${k}" aria-current="${ui.tab === k}">${label}</button>`;
    return `
      <div class="sbar"><span>${hm(st.clock)}</span><i class="island" aria-hidden="true"></i><span class="sbar__r">${icon(st.net.parent ? 'i-wifi' : 'i-wifi-off')}<span class="sr-only">${st.net.parent ? 'online' : 'nincs net'}</span> 64%</span></div>
      ${kids}
      <div class="scr scr--par${entered ? ' is-enter' : ''}" data-scroll="par-${ui.tab}">${body}</div>
      <nav class="tabs" aria-label="Szülői mód">${tab('today', 'Ma')}${tab('limits', 'Korlátok')}${tab('protection', 'Védelem')}${tab('phone', 'Telefon')}</nav>`;
  }

  // ---------------- panel and wire ----------------
  function renderPanel() {
    const st = demo.state;
    const c = demo.child();
    const d = c.dev;
    $('sim-clock').textContent = hm(st.clock);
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
    press('run', !!ui.run);
    $('btn-adult').disabled = d.failure || d.slots.every((s) => s.kind === 'adult');
    let hint = 'A felnőtt kép egy rajzolt minta. A fekete lap ott jelenik meg, ahol a modell találatot jelez.';
    if (d.failure) hint = 'Modell hiba: a meglévő fekete lapok a helyükön maradnak, akkor is, ha a kép eltűnik (fail closed). Új képet csak a következő hibátlan elemzés néz meg.';
    else if (!d.running && d.settings.protection) hint = 'A védelem leállt, mint egy újraindítás után: a gyerek telefonján értesítés kéri az indítást, a szülő telefonja jelzi, hogy nem fut.';
    else if (!d.settings.protection) hint = 'A szülő kikapcsolta a képernyővédelmet (Szülő telefonja → Védelem), ezért a minta nincs letakarva.';
    $('hint-protect').textContent = hint;
    const q = demo.waiting();
    $('queue').hidden = !q;
    $('queue').textContent = q ? `${q} vár` : '';
    $('kids-picker').innerHTML = st.children.map((k, i) => `<button type="button" data-act="select-child" data-v="${i}" aria-pressed="${i === st.active}">${esc(k.name)}</button>`).join('');
    $('btn-add').disabled = st.children.length >= demo.MAX_CHILDREN;
    $('kids-hint').textContent = st.children.length >= demo.MAX_CHILDREN
      ? 'Elérted a 8 gyereket: egy szülő telefonján ennél több nem lehet.'
      : 'Egy szülő telefonján legfeljebb 8 gyerek lehet, mindegyik külön családként, saját kulccsal.';

    const who = [`${c.name} · Android · SafeFrame ${demo.APP_VERSION}`];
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
      case 'advance': demo.advance(Number(v)); break;
      case 'run': if (ui.run) stopRun(); else startRun(); break;
      case 'end-day': demo.endOfDay(); ui.tab = 'today'; showPhone('par'); announce('A napi összefoglaló a szülő telefonján, a Ma lapon.'); break;
      case 'new-day': demo.newDay(); break;
      case 'adult': if (demo.adultArrives()) { showPhone('kid'); announce('A minta megjelent a Képek appban.'); } break;
      case 'adult-off': demo.adultLeaves(); break;
      case 'fail': demo.setFailure(!c.dev.failure); break;
      case 'stop': if (c.dev.running) demo.stopProtection(); else demo.restartProtection(); break;
      case 'phrase':
        if (demo.blocked(c)) { announce('Elfogyott az idő: előbb kérj vagy adj több időt.'); break; }
        demo.open('chat');
        if (c.dev.kb.field !== 'message') demo.setField('message');
        demo.setText(v);
        ui.focusField = true;
        showPhone('kid');
        break;
      case 'password':
        if (demo.blocked(c)) break;
        demo.open('chat');
        demo.setField('password');
        ui.focusField = true;
        showPhone('kid');
        break;
      case 'net': demo.setNet(v, !(v === 'child' ? c.online : st.net[v])); break;
      case 'auto-sync': demo.setAutoSync(!st.autoSync); break;
      case 'sync': ui.inSync = true; try { demo.sync(); } finally { ui.inSync = false; } break;
      case 'local-plus': demo.localPlus15(); showPhone('kid'); break;
      case 'select-child': demo.selectChild(Number(v)); ui.adjust = null; break;
      case 'add-child': demo.addChild(); break;
      case 'rm': ui.rm = !ui.rm; applyMotion(); schedule(); break;
      case 'reset': stopRun(); demo.reset(); Object.assign(ui, { tab: 'today', askMinutes: 15, askReason: null, adjust: null, wireLen: -1 }); ui.openWire.clear(); break;
      case 'show-phone': showPhone(v); break;
      // child phone
      case 'kid-open': demo.open(v); break;
      case 'kid-ask': ui.askMinutes = 15; ui.askReason = null; demo.open('ask'); break;
      case 'ask-step': ui.askMinutes = Math.min(120, Math.max(5, ui.askMinutes + Number(v))); schedule(); break;
      case 'ask-reason': ui.askReason = ui.askReason === v ? null : v; schedule(); break;
      case 'ask-send': demo.askMore(ui.askMinutes, ui.askReason); break;
      case 'block-ask': demo.askMore(15, null); break;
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
      case 'tab': ui.tab = v; schedule(); break;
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

  document.addEventListener('click', (e) => {
    const el = e.target.closest('[data-act]');
    if (!el || el.disabled) return;
    act(el.getAttribute('data-act'), el.getAttribute('data-v'));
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

  document.addEventListener('visibilitychange', () => { if (document.hidden && ui.run) stopRun(); });

  function showPhone(which) {
    ui.phone = which === 'par' ? 'par' : 'kid';
    $('stage').setAttribute('data-show', ui.phone);
    $('tab-kid').setAttribute('aria-selected', String(ui.phone === 'kid'));
    $('tab-par').setAttribute('aria-selected', String(ui.phone === 'par'));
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

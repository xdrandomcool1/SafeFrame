/* SafeFrame demo (relay 1.17.0, /demo): the simulated family behind the page.

   Pure state: no DOM, no network, no timers, no randomness. The page (demo.js) calls the actions
   and draws the state; the tests (test/demo-page.test.ts) call the same actions without a browser.

   What it simulates, after the real app (Android 4.2.0, sync/FamilyActions.kt, SyncEngine.kt):
   - one child phone per child and one parent phone that holds up to 8 children;
   - every message between them is a sealed envelope through the relay, which only sees its size;
     the type names and body keys are the app's own (time_request, time_answer, signal, heartbeat,
     limits_update, protection_update, child_settings, quick_action);
   - the limit is enforced on the child's phone, also offline (warnings at 10 and 2 minutes left);
   - a parent edit is "pending" until the child's heartbeat reports the revision as applied;
   - a failed analysis keeps the plates it had (fail closed); a stopped protection is reported;
   - a time request expires after two hours without an answer;
   - the keyboard nudge has one OK button, nothing is classified in a password field.
   No real content: the "adult" picture is a drawn placeholder, the keyboard check is a short word
   list standing in for the app's on-device classifier. */
/* global module, TextEncoder */
(function (root) {
  'use strict';

  const MAX_CHILDREN = 8;
  const REQUEST_TTL_MIN = 120;          // TimeRequest.EXPIRY_MS
  const STALE_AFTER_MIN = 120;          // ChildStatus.STALE_MS
  const WARN_THRESHOLDS = [10, 2];      // WarnSteps (3.7.6)
  const DAY_MIN = 24 * 60;
  const APP_VERSION = '4.2.0';
  const SLOT_COUNT = 6;
  const SOS_ANSWERS = ['GOING', 'CAN_GO', 'CANNOT_GO', 'SEEN'];
  const FREQUENCIES = ['REALTIME', 'BALANCED', 'SAVER', 'LOW'];
  const REASONS = ['HOMEWORK', 'FINISH_GAME', 'TALKING', 'MUSIC_SPORT', 'READING', 'FAMILY'];
  const SETTING_GROUP = { limit: 'limits', protection: 'protection', freq: 'protection', nudges: 'settings', plateDebug: 'settings' };
  const GROUP_TYPE = { limits: 'limits_update', protection: 'protection_update', settings: 'child_settings' };
  // 2026-12-04 00:00 local time, so sentAt / atMillis look like the app's (Unix ms).
  const EPOCH = Date.UTC(2026, 11, 3, 23, 0, 0);

  const NAMES = ['Bence', 'Lili', 'Máté', 'Zoé', 'Dani', 'Emma', 'Ádám', 'Hanna'];
  const SEEDS = [
    { limit: 120, used: 96, battery: 80, covered: 1, week: [95, 110, 80, 120, 105, 140] },
    { limit: 90, used: 31, battery: 55, covered: 0, week: [60, 85, 90, 70, 88, 90] },
  ];

  /* The keyboard check of the demo. The app runs its own classifier on the phone; this list only
     makes the four nudges reachable. Lower case, accents folded. */
  const RISK_RULES = [
    { category: 'SELF_HARM', severity: 'HIGH', words: ['semmi ertelme', 'bantani magam', 'nem akarok elni', 'eltunnek orokre'] },
    { category: 'GROOMING', severity: 'HIGH', words: ['maradjon titok', 'ne szolj senkinek', 'kuldj kepet', 'kuldj egy kepet', 'talalkozzunk titokban'] },
    { category: 'BULLYING', severity: 'MEDIUM', words: ['mindenki utal', 'hulye vagy', 'bena vagy', 'senki nem kedvel', 'ne gyere'] },
    { category: 'PERSONAL_DATA', severity: 'MEDIUM', words: ['a cimem', 'lakcimem', 'a jelszavam', 'telefonszamom', 'utca '] },
  ];

  function fold(s) {
    return String(s).toLowerCase().normalize('NFD').replace(/[̀-ͯ]/g, '');
  }

  /** The demo's stand-in for the keyboard classifier: { category, severity } or null. */
  function classifyText(text) {
    const t = fold(text);
    if (!t.trim()) return null;
    for (const r of RISK_RULES) if (r.words.some((w) => t.includes(w))) return { category: r.category, severity: r.severity };
    return null;
  }

  function freshSlots() {
    // Six drawn pictures; slot 2 is where the simulated adult picture arrives first.
    const slots = [];
    for (let i = 0; i < SLOT_COUNT; i++) slots.push({ kind: 'safe', art: i, plate: false, plateAt: 0 });
    return slots;
  }

  function newChild(index) {
    const seed = SEEDS[index] || { limit: 120, used: 0, battery: 90, covered: 0, week: [0, 0, 0, 0, 0, 0] };
    const name = NAMES[index] || `Gyerek ${index + 1}`;
    const settings = { limit: seed.limit, protection: true, freq: 'REALTIME', nudges: true, plateDebug: false };
    return {
      id: `c${index + 1}`,
      familyId: `f${(0x3a7 + index * 0x51).toString(16)}${'e9c41b'.slice(index % 3)}`.slice(0, 8),
      name,
      online: true,
      // ---- the child's phone ----
      dev: {
        settings: Object.assign({}, settings),
        applied: { limits: 1, protection: 1, settings: 1 },
        used: seed.used,
        bonus: 0,
        warned: [],
        limitSignalled: false,
        running: true,
        failure: false,
        slots: freshSlots(),
        covered: seed.covered,
        battery: seed.battery,
        request: null,
        pause: null,     // the last "Leállítás" request: { id, at, status }
        sos: null,       // the last SOS: { id, at, active, answer }
        screen: 'today',
        toast: null,
        kb: { field: 'message', text: '', risk: null, ack: false, nudge: false, recorded: null, shake: 0 },
        chat: [{ me: false, text: 'Szia! Holnap jössz edzésre?' }],
        lastHeartbeat: null,
        week: seed.week.slice(),
      },
      // ---- what the parent's phone knows about this child ----
      par: {
        desired: Object.assign({}, settings),
        revisions: { limits: 1, protection: 1, settings: 1 },
        pendingSince: {},
        report: { used: seed.used, limit: seed.limit, bonus: 0, covered: seed.covered, running: true, battery: seed.battery, version: APP_VERSION, applied: { limits: 1, protection: 1, settings: 1 } },
        seenAt: 0,
        requests: [],
        sos: null,
        answered: [],
        signals: [],
        week: seed.week.slice(),
      },
      out: [],        // child phone -> relay, waiting for the child's network
      toChild: [],    // relay mailbox for this child's phone
    };
  }

  function create(options) {
    const opts = options || {};
    let state;
    const listeners = [];
    let seq = 0;

    function reset() {
      seq = 0;
      state = {
        clock: opts.startClock ?? 16 * 60 + 20,
        day: 0,
        active: 0,
        children: [newChild(0), newChild(1)],
        net: { parent: true, relay: true },
        autoSync: true,
        parentOut: [],   // parent phone -> relay, waiting for the parent's network
        toParent: [],    // relay mailbox for the parent's phone
        wire: [],        // every hop an envelope made, newest last
        summary: null,   // the end-of-day summary card on the parent's phone
        events: 0,       // bumped on every change; the page uses it to schedule a sync
      };
      for (const c of state.children) {
        c.par.seenAt = state.clock - 3;
        c.dev.lastHeartbeat = state.clock - 3;
      }
      emit();
    }

    function emit() {
      state.events++;
      for (const fn of listeners) fn(state);
    }

    const child = () => state.children[state.active];
    const allowance = (c) => c.dev.settings.limit + c.dev.bonus;
    const remaining = (c) => Math.max(0, allowance(c) - c.dev.used);
    const blocked = (c) => c.dev.settings.limit > 0 && remaining(c) <= 0;
    const atMillis = (clock) => EPOCH + (state.day * DAY_MIN + clock) * 60000;

    function toast(c, kind, minutes) {
      c.dev.toast = { kind, minutes: minutes || 0, id: ++seq };
    }

    // ---------------- envelopes ----------------

    function plaintext(type, body) {
      return { type, body, sentAt: atMillis(state.clock) };
    }
    function envelope(c, from, type, body) {
      const msg = plaintext(type, body);
      const json = JSON.stringify(msg);
      // AES-GCM: the ciphertext is as long as the plaintext, plus nonce (12) and tag (16); the
      // relay's own header (family, sender, id, ts) adds about a hundred bytes.
      const bytes = new TextEncoder().encode(json).length + 28 + 104;
      return { id: ++seq, childId: c.id, from, type, msg, bytes };
    }
    function log(env, hop) {
      state.wire.push({ n: state.wire.length + 1, clock: state.clock, hop, type: env.type, childId: env.childId, bytes: env.bytes, msg: env.msg, id: env.id });
      if (state.wire.length > 200) state.wire.shift();
    }
    function sendFromChild(c, type, body) {
      const env = envelope(c, 'child', type, body);
      if (type === 'heartbeat') {
        // One heartbeat waits at a time: a newer one replaces it (the app's fingerprint check).
        c.out = c.out.filter((e) => e.type !== 'heartbeat');
      }
      c.out.push(env);
    }
    function sendFromParent(c, type, body) {
      state.parentOut.push(envelope(c, 'parent', type, body));
    }

    function heartbeat(c) {
      const d = c.dev;
      sendFromChild(c, 'heartbeat', {
        usedMinutes: d.used,
        limitMinutes: d.settings.limit,
        bonusMinutes: d.bonus,
        screenProtection: d.settings.protection && d.running,
        coveredToday: d.covered,
        battery: Math.floor(d.battery / 5) * 5,
        versionName: APP_VERSION,
        week: d.week.concat([d.used]),
        applied: Object.assign({}, d.applied),
      });
    }

    function recordSignal(c, category, severity) {
      sendFromChild(c, 'signal', { category, severity, atMillis: atMillis(state.clock) });
    }

    // ---------------- delivery ----------------

    /** Unix ms (the wire's clock) back to the demo's { day, clock }. */
    function dayClock(ms) {
      const total = Math.round((ms - EPOCH) / 60000);
      return { day: Math.floor(total / DAY_MIN), clock: ((total % DAY_MIN) + DAY_MIN) % DAY_MIN };
    }

    function onParentReceives(env) {
      const c = state.children.find((x) => x.id === env.childId);
      if (!c) return;
      const b = env.msg.body;
      c.par.seenAt = state.clock;
      if (env.type === 'heartbeat') {
        c.par.report = {
          used: b.usedMinutes, limit: b.limitMinutes, bonus: b.bonusMinutes, covered: b.coveredToday,
          running: b.screenProtection, battery: b.battery, version: b.versionName, applied: b.applied,
        };
        c.par.week = b.week.slice(0, -1);
        // A key stops being pending only when the child reports its revision as applied.
        for (const key of Object.keys(c.par.pendingSince)) {
          const group = SETTING_GROUP[key];
          if ((b.applied[group] || 0) >= c.par.revisions[group]) delete c.par.pendingSince[key];
        }
      } else if (env.type === 'time_request') {
        const t = dayClock(b.requestedAt);
        if (t.day === state.day) c.par.requests.push({ id: b.id, minutes: b.minutes, reason: b.reason || null, at: t.clock });
      } else if (env.type === 'pause_request') {
        const t = dayClock(b.requestedAt);
        if (t.day === state.day) c.par.requests.push({ id: b.id, kind: 'pause', minutes: 0, reason: null, at: t.clock });
      } else if (env.type === 'sos_incident') {
        c.par.sos = { id: b.id, at: dayClock(b.createdAt).clock, active: true, answer: null };
      } else if (env.type === 'sos_resolve') {
        if (c.par.sos && c.par.sos.id === b.id) c.par.sos.active = false;
      } else if (env.type === 'signal') {
        const t = dayClock(b.atMillis);
        c.par.signals.unshift({ category: b.category, severity: b.severity, day: t.day, clock: t.clock, fresh: true });
        if (c.par.signals.length > 60) c.par.signals.pop();
      }
    }

    function onChildReceives(c, env) {
      const d = c.dev;
      const b = env.msg.body;
      if (env.type === 'limits_update') {
        d.settings.limit = b.dailyLimitMinutes;
        d.applied.limits = b.revision;
        enforce(c);
      } else if (env.type === 'protection_update') {
        d.settings.protection = b.enabled;
        d.settings.freq = b.frequency;
        d.applied.protection = b.revision;
        analyse(c);
      } else if (env.type === 'child_settings') {
        d.settings.nudges = b.keyboardNudges;
        d.settings.plateDebug = b.plateDebug;
        d.applied.settings = b.revision;
        retype(c);
      } else if (env.type === 'time_answer') {
        if (d.request && d.request.id === b.requestId && d.request.status === 'pending') {
          if (b.approved) {
            d.bonus += b.grantedMinutes;
            d.request.status = 'approved';
            d.request.granted = b.grantedMinutes;
            toast(c, 'approved', b.grantedMinutes);
          } else {
            d.request.status = 'denied';
            toast(c, 'denied');
          }
          enforce(c);
        }
      } else if (env.type === 'pause_answer') {
        if (d.pause && d.pause.id === b.requestId) d.pause.status = b.approved ? 'approved' : 'denied';
      } else if (env.type === 'sos_response') {
        if (d.sos && d.sos.id === b.incidentId) d.sos.answer = b.response;
      } else if (env.type === 'quick_action' && b.action === 'PLUS_15') {
        d.bonus += 15;
        toast(c, 'plus', 15);
        enforce(c);
      }
      heartbeat(c);
    }

    /** One pass along every hop that is up. Returns how many hops were made. */
    function pass() {
      let moved = 0;
      const relay = state.net.relay;
      for (const c of state.children) {
        if (relay && c.online && c.out.length) {
          for (const env of c.out.splice(0)) { log(env, 'child>relay'); state.toParent.push(env); moved++; }
        }
      }
      if (relay && state.net.parent && state.parentOut.length) {
        for (const env of state.parentOut.splice(0)) {
          log(env, 'parent>relay');
          state.children.find((c) => c.id === env.childId)?.toChild.push(env);
          moved++;
        }
      }
      if (relay && state.net.parent && state.toParent.length) {
        for (const env of state.toParent.splice(0)) { log(env, 'relay>parent'); onParentReceives(env); moved++; }
      }
      for (const c of state.children) {
        if (relay && c.online && c.toChild.length) {
          for (const env of c.toChild.splice(0)) { log(env, 'relay>child'); onChildReceives(c, env); moved++; }
        }
      }
      return moved;
    }

    /** Delivers whatever the network allows, including the heartbeats the deliveries cause. */
    function sync() {
      let total = 0;
      for (let i = 0; i < 6; i++) {
        const moved = pass();
        total += moved;
        if (!moved) break;
      }
      emit();
      return total;
    }

    function waiting() {
      let n = state.parentOut.length + state.toParent.length;
      for (const c of state.children) n += c.out.length + c.toChild.length;
      return n;
    }

    // ---------------- child phone logic ----------------

    /** The limit on the child's phone: warnings, the block screen, the one LIMIT_REACHED signal. */
    function enforce(c) {
      const d = c.dev;
      if (d.settings.limit <= 0) return;
      const left = remaining(c);
      for (const t of WARN_THRESHOLDS) {
        if (left > 0 && left <= t && !d.warned.includes(t)) {
          d.warned.push(t);
          toast(c, 'warn', left);
        }
      }
      if (left > 0) {
        // Time was added: the warnings may come again before the new end.
        d.warned = d.warned.filter((t) => left <= t);
        if (d.screen === 'blocked') d.screen = 'today';
        return;
      }
      if (d.toast && d.toast.kind === 'warn') d.toast = null;
      if (!d.limitSignalled) {
        d.limitSignalled = true;
        recordSignal(c, 'LIMIT_REACHED', 'LOW');
      }
      if (d.screen !== 'ask') d.screen = 'blocked';
    }

    /** One analysed frame on the child's screen (the feed). A failed run changes nothing. */
    function analyse(c) {
      const d = c.dev;
      const watching = d.settings.protection && d.running;
      if (!watching) {
        for (const s of d.slots) s.plate = false;
        return;
      }
      if (d.failure) return; // fail closed: the last plates stay, nothing is cleared
      for (const s of d.slots) {
        const want = s.kind === 'adult';
        if (want && !s.plate) {
          s.plate = true;
          s.plateAt = ++seq;
          d.covered++;
          recordSignal(c, 'EXPLICIT_IMAGE', 'MEDIUM');
        } else if (!want && s.plate) {
          s.plate = false;
        }
      }
    }

    function retype(c) {
      const kb = c.dev.kb;
      if (kb.field === 'password') {
        kb.risk = null;
        kb.nudge = false;
        return;
      }
      const risk = classifyText(kb.text);
      if (!risk) {
        kb.risk = null;
        kb.nudge = false;
        kb.ack = false;
        return;
      }
      const changed = !kb.risk || kb.risk.category !== risk.category;
      kb.risk = risk;
      if (changed) kb.ack = false;
      // The signal is recorded once per category for this text, whatever the nudge setting.
      if (kb.recorded !== risk.category) {
        kb.recorded = risk.category;
        recordSignal(c, risk.category, risk.severity);
      }
      kb.nudge = c.dev.settings.nudges && !kb.ack;
    }

    // ---------------- actions ----------------

    const api = {
      MAX_CHILDREN, REQUEST_TTL_MIN, STALE_AFTER_MIN, FREQUENCIES, REASONS, SOS_ANSWERS, SLOT_COUNT, APP_VERSION,
      get state() { return state; },
      subscribe(fn) { listeners.push(fn); },
      reset,
      sync,
      waiting,
      remaining,
      allowance,
      blocked,
      child,

      // --- simulation ---
      advance(minutes) {
        const n = Math.max(0, Math.floor(minutes));
        for (let i = 0; i < n; i++) {
          if (state.clock >= DAY_MIN - 1) break;
          state.clock++;
          for (const c of state.children) {
            const d = c.dev;
            // Only the active child is using the phone in the demo; the others sit idle.
            if (c === child() && !blocked(c) && d.screen !== 'off') d.used++;
            if (c === child() && i % 20 === 19) d.battery = Math.max(5, d.battery - 1);
            enforce(c);
            if (d.request && d.request.status === 'pending' && state.clock - d.request.at >= REQUEST_TTL_MIN) {
              d.request.status = 'expired';
              toast(c, 'expired');
            }
            c.par.requests = c.par.requests.filter((r) => state.clock - r.at < REQUEST_TTL_MIN);
          }
        }
        for (const c of state.children) if (c === child() || c.dev.used !== c.par.report.used) heartbeat(c);
        emit();
      },

      endOfDay() {
        const c = child();
        const r = c.par.report;
        const signals = c.par.signals.filter((s) => s.day === state.day && s.category !== 'EXPLICIT_IMAGE');
        state.summary = {
          childId: c.id,
          used: r.used,
          limit: r.limit,
          bonus: r.bonus,
          covered: r.covered,
          signals: signals.length,
          high: signals.filter((s) => s.severity === 'HIGH').length,
          approved: c.par.answered.filter((a) => a.approved).length,
          denied: c.par.answered.filter((a) => !a.approved).length,
          seenAt: c.par.seenAt,
        };
        emit();
      },

      newDay() {
        state.day++;
        state.clock = 7 * 60 + 30;
        state.summary = null;
        for (const c of state.children) {
          const d = c.dev;
          d.week = d.week.concat([d.used]).slice(-6);
          d.used = 0;
          d.bonus = 0;
          d.warned = [];
          d.limitSignalled = false;
          d.covered = 0;
          d.toast = null;
          d.slots = freshSlots();
          if (d.screen === 'blocked') d.screen = 'today';
          if (d.request && d.request.status === 'pending') d.request.status = 'expired';
          d.pause = null;
          c.par.requests = [];
          c.par.answered = [];
          heartbeat(c);
        }
        emit();
      },

      selectChild(i) {
        if (i >= 0 && i < state.children.length) state.active = i;
        state.summary = null;
        emit();
      },

      addChild() {
        if (state.children.length >= MAX_CHILDREN) return false;
        const c = newChild(state.children.length);
        c.par.seenAt = state.clock;
        c.dev.lastHeartbeat = state.clock;
        state.children.push(c);
        state.active = state.children.length - 1;
        emit();
        return true;
      },

      setNet(which, up) {
        if (which === 'child') child().online = !!up;
        else if (which === 'parent' || which === 'relay') state.net[which] = !!up;
        emit();
      },

      setAutoSync(on) { state.autoSync = !!on; emit(); },

      // --- child phone ---
      open(screen) {
        const c = child();
        if (blocked(c) && screen !== 'ask' && screen !== 'see' && screen !== 'blocked') screen = 'blocked';
        c.dev.screen = screen;
        if (screen === 'feed') analyse(c);
        emit();
      },

      dismissToast() { child().dev.toast = null; emit(); },

      askMore(minutes, reason) {
        const c = child();
        const d = c.dev;
        if (d.request && d.request.status === 'pending') return false;
        const m = Math.min(120, Math.max(5, Math.round(minutes / 5) * 5));
        const r = REASONS.includes(reason) ? reason : null;
        const id = atMillis(state.clock) + ++seq;
        d.request = { id, minutes: m, reason: r, at: state.clock, status: 'pending', granted: 0 };
        const body = { id, minutes: m, requestedAt: atMillis(state.clock) };
        if (r) body.reason = r;
        sendFromChild(c, 'time_request', body);
        d.screen = blocked(c) ? 'blocked' : 'today';
        emit();
        return true;
      },

      /** "Leállítás": asks the parent to switch the protection off; no minutes are involved. */
      askPause() {
        const c = child();
        const d = c.dev;
        if (d.pause && d.pause.status === 'pending') return false;
        d.pause = { id: atMillis(state.clock) + ++seq, at: state.clock, status: 'pending' };
        sendFromChild(c, 'pause_request', { id: d.pause.id, requestedAt: atMillis(state.clock) });
        emit();
        return true;
      },

      /** The SOS, sent only after the child confirmed it. One active case at a time. */
      sos() {
        const c = child();
        const d = c.dev;
        if (d.sos && d.sos.active) return false;
        d.sos = { id: `sos-${++seq}`, at: state.clock, active: true, answer: null };
        recordSignal(c, 'SOS', 'HIGH');
        sendFromChild(c, 'sos_incident', { id: d.sos.id, createdAt: atMillis(state.clock), status: 'ACTIVE' });
        emit();
        return true;
      },

      /** Only the child who sent it closes the SOS. */
      closeSos() {
        const c = child();
        if (!c.dev.sos || !c.dev.sos.active) return;
        c.dev.sos.active = false;
        sendFromChild(c, 'sos_resolve', { id: c.dev.sos.id });
        emit();
      },

      answerSos(response) {
        const c = child();
        if (!c.par.sos || !c.par.sos.active || !SOS_ANSWERS.includes(response)) return;
        c.par.sos.answer = response;
        sendFromParent(c, 'sos_response', { incidentId: c.par.sos.id, response });
        emit();
      },

      /** The parent, on the child's phone behind the PIN (works offline): +15 minutes now. */
      localPlus15() {
        const c = child();
        c.dev.bonus += 15;
        toast(c, 'plus', 15);
        enforce(c);
        heartbeat(c);
        emit();
      },

      adultArrives() {
        const c = child();
        const d = c.dev;
        if (d.failure) return false; // the page explains: a failing analysis cannot look at it yet
        const slot = d.slots.find((s, i) => s.kind === 'safe' && i % 3 === 2) || d.slots.find((s) => s.kind === 'safe');
        if (!slot) return false;
        slot.kind = 'adult';
        d.screen = blocked(c) ? 'blocked' : 'feed';
        analyse(c);
        heartbeat(c);
        emit();
        return true;
      },

      adultLeaves() {
        const c = child();
        for (const s of c.dev.slots) if (s.kind === 'adult') s.kind = 'safe';
        analyse(c);
        heartbeat(c);
        emit();
      },

      setFailure(on) {
        const c = child();
        c.dev.failure = !!on;
        analyse(c);
        emit();
      },

      stopProtection() {
        const c = child();
        c.dev.running = false;
        analyse(c);
        heartbeat(c);
        emit();
      },

      restartProtection() {
        const c = child();
        c.dev.running = true;
        analyse(c);
        heartbeat(c);
        emit();
      },

      setField(field) {
        const kb = child().dev.kb;
        kb.field = field === 'password' ? 'password' : 'message';
        kb.text = '';
        kb.ack = false;
        kb.recorded = null;
        retype(child());
        emit();
      },

      setText(text) {
        const c = child();
        c.dev.kb.text = String(text).slice(0, 160);
        retype(c);
        emit();
      },

      typeKey(ch) {
        const c = child();
        if (c.dev.kb.text.length < 160) c.dev.kb.text += ch;
        retype(c);
        emit();
      },

      backspace() {
        const c = child();
        c.dev.kb.text = Array.from(c.dev.kb.text).slice(0, -1).join('');
        retype(c);
        emit();
      },

      /** Enter. A risky, unacknowledged message is not sent on the first press. */
      enter() {
        const c = child();
        const kb = c.dev.kb;
        if (!kb.text.trim()) return 'empty';
        if (kb.field === 'message' && kb.risk && c.dev.settings.nudges && !kb.ack) {
          kb.nudge = true;
          kb.shake++;
          emit();
          return 'nudged';
        }
        c.dev.chat.push({ me: true, text: kb.field === 'password' ? '•'.repeat(Math.min(kb.text.length, 12)) : kb.text, password: kb.field === 'password' });
        if (c.dev.chat.length > 12) c.dev.chat.shift();
        kb.text = '';
        kb.risk = null;
        kb.ack = false;
        kb.nudge = false;
        kb.recorded = null;
        emit();
        return 'sent';
      },

      nudgeOk() {
        const kb = child().dev.kb;
        kb.ack = true;
        kb.nudge = false;
        emit();
      },

      // --- parent phone ---
      setSetting(key, value) {
        const c = child();
        if (!(key in SETTING_GROUP)) return;
        let v = value;
        if (key === 'limit') v = Math.min(12 * 60, Math.max(0, Math.round(value / 15) * 15));
        if (key === 'freq' && !FREQUENCIES.includes(value)) return;
        if (key === 'protection' || key === 'nudges' || key === 'plateDebug') v = !!value;
        if (c.par.desired[key] === v) return;
        c.par.desired[key] = v;
        const group = SETTING_GROUP[key];
        const rev = ++c.par.revisions[group];
        for (const k of Object.keys(SETTING_GROUP)) if (SETTING_GROUP[k] === group && c.par.desired[k] !== c.dev.settings[k]) c.par.pendingSince[k] ??= state.clock;
        c.par.pendingSince[key] = state.clock;
        const p = c.par.desired;
        let body;
        if (group === 'limits') body = { dailyLimitMinutes: p.limit, childName: c.name, revision: rev };
        else if (group === 'protection') body = { enabled: p.protection, allApps: true, apps: [], frequency: p.freq, revision: rev };
        else body = { keyboardNudges: p.nudges, haptics: true, plateDebug: p.plateDebug, detectionLog: false, revision: rev };
        // A newer edit of the same group replaces the one still waiting on this phone.
        state.parentOut = state.parentOut.filter((e) => !(e.childId === c.id && e.type === GROUP_TYPE[group]));
        sendFromParent(c, GROUP_TYPE[group], body);
        emit();
      },

      /** 'applied' | 'pending' for one setting on the parent's screen. */
      applyStatus(key, c0) {
        const c = c0 || child();
        return key in c.par.pendingSince ? 'pending' : 'applied';
      },

      answer(requestId, approved, minutes) {
        const c = child();
        const req = c.par.requests.find((r) => r.id === requestId);
        if (!req) return false;
        if (req.kind === 'pause') {
          c.par.requests = c.par.requests.filter((r) => r.id !== requestId);
          sendFromParent(c, 'pause_answer', { requestId, approved: !!approved });
          if (approved) {
            // Stops the plates, the keyboard warnings and the limit; what was set comes back later.
            c.par.backup = { limit: c.par.desired.limit, nudges: c.par.desired.nudges };
            this.setSetting('protection', false);
            this.setSetting('nudges', false);
            this.setSetting('limit', 0);
          }
          emit();
          return true;
        }
        const granted = approved ? Math.min(120, Math.max(5, Math.round((minutes ?? req.minutes) / 5) * 5)) : 0;
        c.par.requests = c.par.requests.filter((r) => r.id !== requestId);
        c.par.answered.push({ id: requestId, approved: !!approved, minutes: granted });
        sendFromParent(c, 'time_answer', { requestId, approved: !!approved, grantedMinutes: granted });
        emit();
        return true;
      },

      /** "Minden védelem visszakapcsolása": the protection and what was set before the stop. */
      resumeAll() {
        const c = child();
        const b = c.par.backup;
        this.setSetting('protection', true);
        if (b) { this.setSetting('nudges', b.nudges); this.setSetting('limit', b.limit); c.par.backup = null; }
        if (c.dev.pause) c.dev.pause = null;
        emit();
      },

      /** Sends the protection setting again; the only lever this phone has when it stopped there. */
      resend() {
        const c = child();
        const p = c.par.desired;
        const rev = ++c.par.revisions.protection;
        c.par.pendingSince.protection = state.clock;
        sendFromParent(c, 'protection_update', { enabled: p.protection, allApps: true, apps: [], frequency: p.freq, revision: rev });
        emit();
      },

      plus15() {
        sendFromParent(child(), 'quick_action', { action: 'PLUS_15' });
        emit();
      },

      markSignalsRead() {
        for (const s of child().par.signals) s.fresh = false;
        emit();
      },

      isStale(c0) {
        const c = c0 || child();
        return state.clock - c.par.seenAt > STALE_AFTER_MIN;
      },
    };

    reset();
    return api;
  }

  const SafeFrameDemo = { create, classifyText, fold, MAX_CHILDREN, NAMES };
  if (typeof module === 'object' && module.exports) module.exports = SafeFrameDemo;
  root.SafeFrameDemo = SafeFrameDemo;
})(typeof globalThis !== 'undefined' ? globalThis : this);

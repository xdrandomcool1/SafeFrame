"use strict";

const $ = (id) => document.getElementById(id);
const state = { registerMode: false, oldest: null, me: null, refreshTimer: null };

async function api(path, opts = {}) {
  const init = { credentials: "same-origin", headers: {}, ...opts };
  if (opts.json !== undefined) {
    init.method = init.method || "POST";
    init.headers["Content-Type"] = "application/json";
    init.body = JSON.stringify(opts.json);
  }
  const res = await fetch(path, init);
  if (res.status === 401 && !path.startsWith("/api/v1/auth/")) {
    showAuth();
    throw new Error("Nincs bejelentkezve");
  }
  const body = res.headers.get("content-type")?.includes("json") ? await res.json() : null;
  if (!res.ok) {
    let msg = body?.detail ?? `Hiba (${res.status})`;
    if (Array.isArray(msg)) msg = msg.map((d) => d.msg).join(", ");
    throw new Error(msg);
  }
  return body;
}

function toast(msg) {
  const t = $("toast");
  t.textContent = msg;
  t.hidden = false;
  clearTimeout(toast.timer);
  toast.timer = setTimeout(() => (t.hidden = true), 3500);
}

function el(tag, attrs = {}, ...children) {
  const e = document.createElement(tag);
  for (const [k, v] of Object.entries(attrs)) {
    if (k === "class") e.className = v;
    else if (k.startsWith("on")) e.addEventListener(k.slice(2), v);
    else if (v !== undefined && v !== null && v !== false) e.setAttribute(k, v);
  }
  for (const c of children.flat()) if (c !== null && c !== undefined) e.append(c);
  return e;
}

const fmtTime = (s) =>
  new Date(s * 1000).toLocaleString("hu-HU", { month: "short", day: "numeric", hour: "2-digit", minute: "2-digit" });

function ago(s) {
  if (!s) return "soha";
  const d = Math.max(0, Date.now() / 1000 - s);
  if (d < 90) return "most";
  if (d < 3600) return `${Math.round(d / 60)} perce`;
  if (d < 86400) return `${Math.round(d / 3600)} órája`;
  return `${Math.round(d / 86400)} napja`;
}

/* ---------------- auth ---------------- */
function showAuth() {
  clearInterval(state.refreshTimer);
  $("appView").hidden = true;
  $("logoutBtn").hidden = true;
  $("authView").hidden = false;
}

function setAuthMode(register) {
  state.registerMode = register;
  $("authTitle").textContent = register ? "Szülői fiók létrehozása" : "Bejelentkezés";
  $("authSubmit").textContent = register ? "Regisztráció" : "Belépés";
  $("authToggle").textContent = register ? "Van már fiókod? Belépés" : "Nincs még fiókod? Regisztráció";
  $("authForm").password.autocomplete = register ? "new-password" : "current-password";
  $("authError").textContent = "";
}

$("authToggle").addEventListener("click", (e) => { e.preventDefault(); setAuthMode(!state.registerMode); });
$("authForm").addEventListener("submit", async (e) => {
  e.preventDefault();
  const f = e.target;
  $("authError").textContent = "";
  try {
    await api(state.registerMode ? "/api/v1/auth/register" : "/api/v1/auth/login",
      { json: { email: f.email.value, password: f.password.value } });
    f.password.value = "";
    await startApp();
  } catch (err) {
    $("authError").textContent = err.message;
  }
});
$("logoutBtn").addEventListener("click", async () => { await api("/api/v1/auth/logout", { method: "POST" }); showAuth(); });

/* ---------------- tabs ---------------- */
document.querySelectorAll(".tabs button").forEach((b) =>
  b.addEventListener("click", () => selectTab(b.dataset.tab)));

function selectTab(name) {
  document.querySelectorAll(".tabs button").forEach((b) => b.classList.toggle("active", b.dataset.tab === name));
  document.querySelectorAll(".tab").forEach((t) => (t.hidden = t.id !== `tab-${name}`));
  if (name === "devices") loadDevices();
}

/* ---------------- alerts ---------------- */
const KIND_LABEL = { text: "Begépelt szöveg", visual: "Képernyő tartalom", tamper: "Védelem", offline: "Kapcsolat", test: "Teszt" };

function highlight(context, matched) {
  if (!context) return null;
  const q = el("div", { class: "quote" });
  const i = matched ? context.toLowerCase().lastIndexOf(matched.toLowerCase()) : -1;
  if (i < 0) { q.textContent = context; return q; }
  q.append(context.slice(0, i), el("mark", {}, context.slice(i, i + matched.length)), context.slice(i + matched.length));
  return q;
}

function alertCard(a) {
  const card = el("article", { class: `alert sev${a.severity}${a.acknowledged ? " read" : ""}`, id: `alert-${a.id}` },
    el("div", { class: "alert-head" },
      el("div", { class: "alert-title" }, `${a.child_name}: ${a.label}`),
      el("div", { class: "alert-meta" }, fmtTime(a.occurred_at))),
    el("div", {},
      el("span", { class: "chip" }, a.category_label),
      el("span", { class: "chip" }, KIND_LABEL[a.kind] || a.kind),
      a.app_package ? el("span", { class: "chip" }, a.app_package) : null,
      el("span", { class: "chip" }, a.device_name)),
    highlight(a.context || a.matched_text, a.matched_text));
  if (a.has_screenshot) {
    const src = `/api/v1/alerts/${a.id}/screenshot`;
    card.append(el("img", { class: "shot", src, loading: "lazy", alt: "Képernyőkép",
      onclick: () => { $("shotImg").src = src; $("shotDialog").showModal(); } }));
  }
  if (!a.acknowledged) {
    card.append(el("div", { class: "alert-actions" }, el("button", { class: "ghost", onclick: async () => {
      await api(`/api/v1/alerts/${a.id}/ack`, { method: "POST" });
      card.classList.add("read");
      card.querySelector(".alert-actions").remove();
      refreshBadge();
    } }, "Olvasottnak jelöl")));
  }
  return card;
}

async function loadAlerts(append = false) {
  const params = new URLSearchParams({ limit: "30" });
  if ($("onlyUnread").checked) params.set("unacknowledged", "true");
  if (append && state.oldest) params.set("before", String(state.oldest));
  const data = await api(`/api/v1/alerts?${params}`);
  const list = $("alertList");
  if (!append) list.replaceChildren();
  for (const a of data.alerts) list.append(alertCard(a));
  if (!list.children.length) {
    list.append(el("div", { class: "empty" }, "Nincs riasztás. 🎉"));
  }
  state.oldest = data.alerts.length ? data.alerts[data.alerts.length - 1].occurred_at : state.oldest;
  $("moreBtn").hidden = data.alerts.length < 30;
  setBadge(data.unacknowledged);
  focusHashAlert();
}

function setBadge(n) {
  $("unreadBadge").hidden = !n;
  $("unreadBadge").textContent = n > 99 ? "99+" : String(n);
  document.title = n ? `(${n}) SafeFrame Szülő` : "SafeFrame Szülő";
}

async function refreshBadge() {
  const d = await api("/api/v1/alerts?limit=1");
  setBadge(d.unacknowledged);
}

function focusHashAlert() {
  const m = location.hash.match(/^#alert-(.+)$/);
  if (!m) return;
  const card = document.getElementById(`alert-${m[1]}`);
  if (card) { card.classList.add("flash"); card.scrollIntoView({ block: "center" }); }
}

$("onlyUnread").addEventListener("change", () => loadAlerts());
$("moreBtn").addEventListener("click", () => loadAlerts(true));
$("ackAllBtn").addEventListener("click", async () => { await api("/api/v1/alerts/ack-all", { method: "POST" }); loadAlerts(); });
$("shotClose").addEventListener("click", () => $("shotDialog").close());

/* ---------------- devices ---------------- */
function flag(ok, good, badText) {
  if (ok === null || ok === undefined) return el("span", { class: "pill" }, `${good}: ?`);
  return el("span", { class: `pill ${ok ? "ok" : "bad"}` }, ok ? `✓ ${good}` : `✗ ${badText}`);
}

async function loadDevices() {
  const devices = await api("/api/v1/devices");
  const list = $("deviceList");
  list.replaceChildren();
  if (!devices.length) list.append(el("div", { class: "empty" }, "Még nincs párosított eszköz."));
  for (const d of devices) {
    const s = d.status || {};
    list.append(el("div", { class: "card device" },
      el("div", { class: "alert-head" },
        el("div", { class: "alert-title" }, `${d.child_name} – ${d.device_name}`),
        el("div", { class: `alert-meta ${d.online ? "ok" : "bad"}` }, d.online ? `online (${ago(d.last_seen)})` : `offline (${ago(d.last_seen)})`)),
      el("div", { class: "muted" }, `${d.platform === "ios" ? "iOS" : "Android"} · v${d.app_version || "?"}`),
      el("div", { class: "status" },
        flag(s.keyboard_selected, "Billentyűzet aktív", "Másik billentyűzet"),
        d.platform === "android" ? flag(s.accessibility_enabled, "Akadálymentesítés", "Akadálymentesítés ki") : null,
        d.platform === "android" ? flag(s.protection_running, "Képernyővédelem", "Képernyővédelem ki") : null,
        s.pending_alerts ? el("span", { class: "pill warn" }, `${s.pending_alerts} küldésre vár`) : null),
      el("div", { class: "alert-actions" }, el("button", { class: "ghost", onclick: async () => {
        if (!confirm(`Biztosan leválasztod: ${d.child_name} – ${d.device_name}?`)) return;
        await api(`/api/v1/devices/${d.id}`, { method: "DELETE" });
        loadDevices();
      } }, "Leválasztás"))));
  }
}

$("pairForm").addEventListener("submit", async (e) => {
  e.preventDefault();
  try {
    const r = await api("/api/v1/pairing-codes", { json: { child_name: e.target.child_name.value } });
    $("pairServer").textContent = r.server_url;
    $("pairCode").textContent = r.code;
    $("pairExpiry").textContent = `A kód ${new Date(r.expires_at * 1000).toLocaleTimeString("hu-HU", { hour: "2-digit", minute: "2-digit" })}-ig érvényes, egyszer használható.`;
    $("pairResult").hidden = false;
  } catch (err) { toast(err.message); }
});

/* ---------------- settings ---------------- */
function renderSettings(me) {
  state.me = me;
  $("ntfyServer").textContent = me.ntfy_server;
  $("ntfyTopic").textContent = me.ntfy_topic;
  $("notifyEmail").checked = me.notify_email;
  $("notifyEmail").disabled = !me.email_available;
  $("emailUnavailable").hidden = me.email_available;
  $("minSeverity").value = String(me.min_severity);
}

async function saveSettings(patch) {
  try { renderSettings(await api("/api/v1/me/settings", { method: "PUT", json: patch })); toast("Mentve"); }
  catch (err) { toast(err.message); }
}

$("notifyEmail").addEventListener("change", (e) => saveSettings({ notify_email: e.target.checked }));
$("minSeverity").addEventListener("change", (e) => saveSettings({ min_severity: Number(e.target.value) }));
$("regenTopicBtn").addEventListener("click", () => {
  if (confirm("Új témánál az ntfy appban újra fel kell iratkozni. Folytatod?")) saveSettings({ regenerate_ntfy_topic: true });
});
$("testBtn").addEventListener("click", async () => {
  try {
    await api("/api/v1/me/test-notification", { method: "POST" });
    $("testResult").textContent = "Elküldve – pár másodpercen belül meg kell érkeznie.";
    loadAlerts();
  } catch (err) { $("testResult").textContent = err.message; }
});

/* ---------------- boot ---------------- */
async function startApp() {
  renderSettings(await api("/api/v1/me"));
  $("authView").hidden = true;
  $("appView").hidden = false;
  $("logoutBtn").hidden = false;
  await loadAlerts();
  clearInterval(state.refreshTimer);
  state.refreshTimer = setInterval(() => { if (!document.hidden) loadAlerts().catch(() => {}); }, 20000);
}

window.addEventListener("hashchange", focusHashAlert);
document.addEventListener("visibilitychange", () => { if (!document.hidden && state.me) loadAlerts().catch(() => {}); });

if ("serviceWorker" in navigator) navigator.serviceWorker.register("sw.js").catch(() => {});
setAuthMode(false);
startApp().catch(showAuth);

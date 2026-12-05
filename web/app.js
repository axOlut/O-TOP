// O'TOP — version web (iPhone, ordinateur). Même serveur et mêmes données que l'application Android.
import { S } from "./i18n.js";

const API = localStorage.getItem("otop.api") || "https://otop-api.infosaxolut.workers.dev";
const $ = (sel, el = document) => el.querySelector(sel);
const app = $("#app");

// ---------------------------------------------------------------- petits outils
const store = {
    get: (k, d = null) => { try { const v = localStorage.getItem("otop." + k); return v == null ? d : JSON.parse(v); } catch (e) { return d; } },
    set: (k, v) => { try { localStorage.setItem("otop." + k, JSON.stringify(v)); } catch (e) { /* plein */ } },
    del: (k) => { try { localStorage.removeItem("otop." + k); } catch (e) { /* rien */ } },
};
let lang = store.get("lang") || ((navigator.language || "fr").startsWith("en") ? "en" : "fr");
const s = (k, ...a) => { let t = (S[lang] && S[lang][k]) ?? S.fr[k] ?? k; a.forEach((v, i) => { t = t.replaceAll(`{${i}}`, v); }); return t; };
function h(tag, attrs, ...kids) {
    const el = document.createElement(tag);
    for (const [k, v] of Object.entries(attrs || {})) {
        if (v == null || v === false) continue;
        if (k.startsWith("on")) el.addEventListener(k.slice(2).toLowerCase(), v);
        else if (k === "class") el.className = v;
        else if (k === "style" && typeof v === "object") Object.assign(el.style, v);
        else if (k === "html") el.innerHTML = v;
        else el.setAttribute(k, v === true ? "" : v);
    }
    for (const c of kids.flat(Infinity)) if (c != null && c !== false) el.append(c instanceof Node ? c : document.createTextNode(String(c)));
    return el;
}
const money = (n) => new Intl.NumberFormat(lang === "en" ? "en" : "fr-FR").format(n || 0).replace(/ | /g, " ") + " F";
const dateFmt = (d, opts = { day: "numeric", month: "long", year: "numeric" }) => new Date(typeof d === "string" ? d + "T12:00:00" : d).toLocaleDateString(lang === "en" ? "en-GB" : "fr-FR", opts);
const timeFmt = (ts) => new Date(ts).toLocaleString(lang === "en" ? "en-GB" : "fr-FR", { day: "numeric", month: "short", hour: "2-digit", minute: "2-digit" });
const today = () => new Date(Date.now() + 3600000).toISOString().slice(0, 10);
const daysTo = (d) => Math.round((new Date(d + "T12:00:00Z") - new Date(today() + "T12:00:00Z")) / 86400000);
function toast(msg) {
    const t = h("div", { class: "toast", role: "status" }, msg);
    document.body.append(t);
    setTimeout(() => t.remove(), 3200);
}
async function sha(x) {
    const b = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(x));
    return [...new Uint8Array(b)].map((v) => v.toString(16).padStart(2, "0")).join("");
}

// ---------------------------------------------------------------- serveur (avec copie hors connexion)
let token = store.get("token");
let offline = false;
async function api(path, body = {}, { cache } = {}) {
    try {
        const r = await fetch(API + path, { method: "POST", headers: { "content-type": "application/json", ...(token ? { authorization: "Bearer " + token } : {}) }, body: JSON.stringify(body) });
        const j = await r.json().catch(() => ({ error: "server" }));
        if (r.status === 401) { token = null; store.del("token"); route(); throw new Error("auth"); }
        if (!r.ok) throw Object.assign(new Error(j.error || "server"), { code: j.error });
        offline = false;
        if (cache) store.set("c." + cache, j);
        return j;
    } catch (e) {
        if (e.code || e.message === "auth") throw e;
        // Pas de réseau : dernière copie connue, en lecture seule
        if (cache) { const c = store.get("c." + cache); if (c) { offline = true; return c; } }
        throw Object.assign(new Error("network"), { code: "network" });
    }
}
const err = (e) => toast(s("e_" + (e.code || e.message)) !== "e_" + (e.code || e.message) ? s("e_" + (e.code || e.message)) : s("e_generic"));

// ---------------------------------------------------------------- mise en page
function topbar(title, back, ...actions) {
    return h("header", { class: "topbar" },
        back ? h("button", { class: "icon", "aria-label": s("back"), onClick: back }, "←") : h("img", { src: "icon-192.png", alt: "", class: "logo" }),
        h("h1", {}, title), h("div", { class: "grow" }), ...actions);
}
function screen(...kids) {
    app.replaceChildren(h("div", { class: "screen" }, ...kids));
    window.scrollTo(0, 0);
}
function sheet(title, ...kids) {
    const back = h("div", { class: "sheet-back", onClick: (e) => { if (e.target === back) close(); } });
    const close = () => back.remove();
    back.append(h("div", { class: "sheet", role: "dialog", "aria-label": title }, h("div", { class: "sheet-head" }, h("h2", {}, title), h("button", { class: "icon", "aria-label": s("close"), onClick: close }, "✕")), ...kids));
    document.body.append(back);
    return close;
}
function field(label, input, hint) {
    return h("label", { class: "field" }, h("span", {}, label), input, hint ? h("small", {}, hint) : null);
}
function confirmBox(title, text, okLabel) {
    return new Promise((res) => {
        const close = sheet(title, h("p", {}, text), h("div", { class: "row" },
            h("button", { class: "btn ghost", onClick: () => { close(); res(false); } }, s("cancel")),
            h("button", { class: "btn", onClick: () => { close(); res(true); } }, okLabel || s("confirm"))));
    });
}
function busyBtn(btn, fn) {
    return async (...a) => {
        if (btn.disabled) return;
        btn.disabled = true;
        try { await fn(...a); } catch (e) { err(e); } finally { btn.disabled = false; }
    };
}

// ---------------------------------------------------------------- verrou (code secret)
let unlocked = !store.get("pin");
function lockScreen() {
    let code = "";
    const dots = h("div", { class: "dots" });
    const msg = h("p", { class: "muted center" }, s("pin_enter"));
    const draw = () => dots.replaceChildren(...[0, 1, 2, 3].map((i) => h("i", { class: i < code.length ? "on" : "" })));
    const press = async (d) => {
        if (d === "⌫") code = code.slice(0, -1); else if (code.length < 4) code += d;
        draw();
        if (code.length === 4) {
            if (await sha("otop:" + code) === store.get("pin")) { unlocked = true; route(); }
            else { msg.textContent = s("pin_wrong"); code = ""; setTimeout(draw, 300); }
        }
    };
    draw();
    screen(h("div", { class: "lock" }, h("img", { src: "icon-192.png", alt: "", class: "lock-logo" }), msg, dots,
        h("div", { class: "pad" }, ..."123456789".split("").map((d) => h("button", { onClick: () => press(d) }, d)), h("span"), h("button", { onClick: () => press("0") }, "0"), h("button", { "aria-label": s("erase"), onClick: () => press("⌫") }, "⌫")),
        h("button", { class: "link", onClick: async () => { if (await confirmBox(s("pin_forgot"), s("pin_forgot_sub"), s("logout"))) { store.del("pin"); logout(); } } }, s("pin_forgot"))));
}

// ---------------------------------------------------------------- connexion
let config = store.get("config") || {};
async function loadConfig() {
    try { config = await (await fetch(API + "/api/config")).json(); store.set("config", config); } catch (e) { /* hors connexion */ }
}
function loginScreen() {
    const email = h("input", { type: "email", inputmode: "email", autocomplete: "email", placeholder: "nom@exemple.com", required: true });
    const box = h("div", { class: "stack" });
    const google = h("div", { id: "gbtn", class: "gbtn" });
    const step1 = () => {
        const btn = h("button", { class: "btn wide", type: "submit" }, s("get_code"));
        box.replaceChildren(h("form", { class: "stack", onSubmit: (e) => { e.preventDefault(); send(); } }, field(s("email"), email), btn));
        const send = busyBtn(btn, async () => {
            const r = await api("/api/auth/email", { email: email.value.trim() });
            step2(r.dev);
        });
    };
    const step2 = (dev) => {
        const code = h("input", { inputmode: "numeric", autocomplete: "one-time-code", maxlength: 6, placeholder: "••••••", class: "code", value: dev || "" });
        const btn = h("button", { class: "btn wide", type: "submit" }, s("login"));
        const go = busyBtn(btn, async () => {
            const r = await api("/api/auth/verify", { email: email.value.trim(), code: code.value.trim() });
            signedIn(r);
        });
        box.replaceChildren(h("p", { class: "muted" }, s("code_sent", email.value.trim())),
            h("form", { class: "stack", onSubmit: (e) => { e.preventDefault(); go(); } }, field(s("code"), code), btn),
            h("button", { class: "link", onClick: step1 }, s("change_email")));
        code.focus();
    };
    step1();
    screen(h("div", { class: "login" },
        h("img", { src: "logo.png", alt: "O'TOP", class: "brand" }),
        h("h1", {}, s("welcome")), h("p", { class: "muted center" }, s("tagline")),
        h("ul", { class: "pitch" }, h("li", {}, s("pitch1")), h("li", {}, s("pitch2")), h("li", {}, s("pitch3"))),
        box,
        config.googleClientId ? h("div", { class: "or" }, h("span", {}, s("or"))) : null,
        config.googleClientId ? google : null,
        h("p", { class: "tiny muted center" }, s("legal_note")),
        langSwitch()));
    if (config.googleClientId) mountGoogle(google);
}
function mountGoogle(el) {
    const init = () => {
        window.google.accounts.id.initialize({
            client_id: config.googleClientId,
            callback: async (resp) => { try { signedIn(await api("/api/auth/google", { idToken: resp.credential })); } catch (e) { err(e); } },
        });
        window.google.accounts.id.renderButton(el, { theme: "outline", size: "large", width: Math.min(360, el.clientWidth || 320), text: "continue_with", locale: lang });
    };
    if (window.google && window.google.accounts) return init();
    const sc = h("script", { src: "https://accounts.google.com/gsi/client", async: true });
    sc.onload = init;
    document.head.append(sc);
}
function signedIn(r) {
    token = r.token; store.set("token", token); store.set("me", r.user);
    if (!r.user.phone || r.user.name === r.user.email.split("@")[0]) location.hash = "#/profile?first=1";
    else location.hash = pendingJoin() ? "#/join/" + pendingJoin() : "#/";
    route();
}
const pendingJoin = () => store.get("join");
async function logout() {
    try { await api("/api/logout"); } catch (e) { /* déjà déconnecté */ }
    token = null; store.del("token"); store.del("me");
    Object.keys(localStorage).filter((k) => k.startsWith("otop.c.")).forEach((k) => localStorage.removeItem(k));
    location.hash = "#/"; route();
}
function langSwitch() {
    return h("div", { class: "chips center" }, ["fr", "en"].map((l) => h("button", { class: "chip" + (lang === l ? " on" : ""), onClick: () => { lang = l; store.set("lang", l); document.documentElement.lang = l; route(); } }, l === "fr" ? "Français" : "English")));
}

// ---------------------------------------------------------------- accueil
async function home() {
    const list = h("div", { class: "stack" }, h("div", { class: "skeleton" }), h("div", { class: "skeleton" }));
    const me = store.get("me") || {};
    screen(topbar("O'TOP", null, h("button", { class: "icon", "aria-label": s("settings"), onClick: () => (location.hash = "#/settings") }, "⚙")),
        h("main", { class: "page stack" },
            h("div", { class: "hello" }, h("div", {}, h("div", { class: "muted" }, s("hello")), h("div", { class: "big" }, me.name || "")),
                scoreBadge(me.score, me.count)),
            h("div", { class: "row" },
                h("button", { class: "btn wide", onClick: () => (location.hash = "#/create") }, "+ ", s("create")),
                h("button", { class: "btn soft wide", onClick: () => (location.hash = "#/join") }, s("join"))),
            list));
    try {
        const r = await api("/api/tontines", {}, { cache: "home" });
        store.set("me", r.me);
        if (offline) list.before(h("div", { class: "banner" }, s("offline")));
        if (!r.tontines.length) list.replaceChildren(h("div", { class: "empty" }, h("img", { src: "logo.png", alt: "" }), h("p", {}, s("no_tontine"))));
        else list.replaceChildren(...r.tontines.map(tontineCard));
        const hello = $(".hello .big"); if (hello) hello.textContent = r.me.name;
        const badge = $(".hello .score"); if (badge) badge.replaceWith(scoreBadge(r.me.score, r.me.count));
    } catch (e) { list.replaceChildren(h("p", { class: "muted" }, s("e_network"))); }
}
function scoreBadge(score, count) {
    return h("div", { class: "score " + (score == null ? "new" : score >= 90 ? "good" : score >= 70 ? "mid" : "low"), title: s("score_help") },
        h("b", {}, score == null ? s("new_label") : score + " %"), h("small", {}, score == null ? s("score") : s("punctuality_n", count)));
}
function tontineCard(t) {
    const sub = [];
    if (t.memberStatus === "pending") sub.push(h("span", { class: "tag warn" }, s("waiting_admission")));
    else if (t.status === "open") sub.push(h("span", { class: "tag" }, s("recruiting", t.members, t.size)));
    else if (t.status === "active") {
        const d = daysTo(t.roundDate);
        sub.push(h("span", {}, s("round_n", t.round + 1), " · ", d === 0 ? s("today") : d > 0 ? s("in_days", d) : dateFmt(t.roundDate)));
        if (t.myPayment === "confirmed") sub.push(h("span", { class: "tag ok" }, s("paid")));
        else if (t.myPayment === "declared") sub.push(h("span", { class: "tag" }, s("declared")));
        else if (t.myTurn && t.myTurn === t.roundDate) sub.push(h("span", { class: "tag gold" }, s("your_turn")));
        else sub.push(h("span", { class: "tag warn" }, s("to_pay")));
        if (t.myTurn && t.myTurn > today()) sub.push(h("span", { class: "muted" }, s("your_turn_on", dateFmt(t.myTurn, { day: "numeric", month: "short" }))));
    } else sub.push(h("span", { class: "tag" }, s("finished")));
    return h("button", { class: "card tcard", onClick: () => (location.hash = "#/t/" + t.id) },
        h("div", { class: "tc-top" }, h("b", {}, t.name), h("span", { class: "amount" }, money(t.amount))),
        h("div", { class: "muted small" }, s("freq_" + t.freq), " · ", s("members_n", t.members), " · ", s("role_" + t.role)),
        h("div", { class: "tc-sub" }, ...sub));
}

// ---------------------------------------------------------------- créer
function createScreen() {
    const f = {
        name: h("input", { maxlength: 60, placeholder: s("name_ph"), required: true }),
        amount: h("input", { type: "number", inputmode: "numeric", min: 100, step: 100, placeholder: "10000", required: true }),
        freq: h("select", {}, ["weekly", "biweekly", "monthly"].map((v) => h("option", { value: v }, s("freq_" + v)))),
        start: h("input", { type: "date", value: today(), required: true }),
        size: h("input", { type: "number", inputmode: "numeric", min: 2, max: 100, value: 10, required: true }),
        order: h("select", {}, h("option", { value: "draw" }, s("order_draw")), h("option", { value: "fixed" }, s("order_fixed"))),
        penalty: h("input", { type: "number", inputmode: "numeric", min: 0, step: 100, value: 0 }),
        grace: h("input", { type: "number", inputmode: "numeric", min: 0, max: 30, value: 0 }),
        solidarity: h("input", { type: "number", inputmode: "numeric", min: 0, step: 100, value: 0 }),
        whatsapp: h("input", { type: "url", placeholder: "https://chat.whatsapp.com/…" }),
        momo: h("input", { inputmode: "tel", placeholder: "6XX XX XX XX" }),
        rules: h("textarea", { rows: 6, maxlength: 4000 }, s("rules_default")),
    };
    const btn = h("button", { class: "btn wide", type: "submit" }, s("create_btn"));
    const go = busyBtn(btn, async () => {
        const r = await api("/api/tontine/create", { name: f.name.value, amount: +f.amount.value, freq: f.freq.value, start: f.start.value, size: +f.size.value,
            order_mode: f.order.value, penalty: +f.penalty.value || 0, grace: +f.grace.value || 0, solidarity: +f.solidarity.value || 0,
            whatsapp: f.whatsapp.value.trim(), rules: f.rules.value, momo: f.momo.value });
        toast(s("created"));
        location.hash = "#/t/" + r.id;
    });
    screen(topbar(s("create"), () => history.back()), h("main", { class: "page" }, h("form", { class: "stack", onSubmit: (e) => { e.preventDefault(); go(); } },
        h("h3", {}, s("sec_basics")),
        field(s("t_name"), f.name), field(s("amount"), f.amount, s("amount_hint")),
        h("div", { class: "row" }, field(s("frequency"), f.freq), field(s("start"), f.start)),
        h("div", { class: "row" }, field(s("size"), f.size), field(s("order"), f.order)),
        h("h3", {}, s("sec_rules")),
        h("div", { class: "row" }, field(s("penalty"), f.penalty, s("penalty_hint")), field(s("grace"), f.grace, s("grace_hint"))),
        field(s("solidarity"), f.solidarity, s("solidarity_hint")),
        field(s("rules"), f.rules, s("rules_hint")),
        h("h3", {}, s("sec_contact")),
        field(s("momo_mine"), f.momo, s("momo_hint")), field(s("whatsapp"), f.whatsapp),
        h("p", { class: "note" }, s("no_money_note")),
        btn)));
    f.name.focus();
}

// ---------------------------------------------------------------- rejoindre
function joinScreen(code0) {
    if (code0) store.set("join", code0);
    const code = h("input", { maxlength: 6, placeholder: "ABC123", class: "code", value: code0 || "", autocapitalize: "characters" });
    const out = h("div", { class: "stack" });
    const btn = h("button", { class: "btn wide", type: "submit" }, s("see_tontine"));
    const look = busyBtn(btn, async () => {
        const p = await api("/api/tontine/preview", { code: code.value.trim().toUpperCase() });
        if (p.already) { store.del("join"); location.hash = "#/t/" + p.id; return; }
        const accept = h("input", { type: "checkbox" });
        const momo = h("input", { inputmode: "tel", placeholder: "6XX XX XX XX" });
        const g = h("select", {}, h("option", { value: "" }, s("no_guarantor")), p.members.map((m) => h("option", { value: m.id }, m.name)));
        const jb = h("button", { class: "btn wide" }, s("ask_join"));
        jb.onclick = busyBtn(jb, async () => {
            if (!accept.checked) { toast(s("accept_rules_first")); return; }
            const r = await api("/api/tontine/join", { code: code.value.trim().toUpperCase(), rules: true, guarantor: g.value, momo: momo.value });
            store.del("join");
            toast(s("join_sent"));
            location.hash = "#/t/" + r.id;
        });
        out.replaceChildren(h("div", { class: "card stack" },
            h("h2", {}, p.name),
            h("div", { class: "kv" }, kv(s("amount"), money(p.amount)), kv(s("frequency"), s("freq_" + p.freq)), kv(s("start"), dateFmt(p.start)),
                kv(s("members"), `${p.members.length} / ${p.size}`), p.penalty ? kv(s("penalty"), money(p.penalty)) : null, p.solidarity ? kv(s("solidarity"), money(p.solidarity)) : null),
            h("h3", {}, s("members")),
            h("div", { class: "chips" }, p.members.map((m) => h("span", { class: "chip" }, m.name, m.score != null ? ` · ${m.score} %` : ""))),
            h("h3", {}, s("rules")), h("div", { class: "rules" }, p.rules || s("no_rules")),
            field(s("guarantor"), g, s("guarantor_hint")), field(s("momo_mine"), momo, s("momo_hint")),
            h("label", { class: "check" }, accept, h("span", {}, s("accept_rules"))), jb));
    });
    screen(topbar(s("join"), () => (location.hash = "#/")), h("main", { class: "page stack" },
        h("p", { class: "muted" }, s("join_help")),
        h("form", { class: "stack", onSubmit: (e) => { e.preventDefault(); look(); } }, field(s("invite_code"), code), btn), out));
    if (code0) look();
}
const kv = (k, v) => h("div", {}, h("small", {}, k), h("b", {}, v));

// ---------------------------------------------------------------- une tontine
let T = null; // dernière tontine chargée
let tab = "rounds";
let poll = null;
async function loadT(id) {
    T = await api("/api/tontine/get", { id }, { cache: "t." + id });
    return T;
}
async function tontineScreen(id, wantTab) {
    if (wantTab) tab = wantTab;
    if (!T || T.tontine.id !== id) { T = store.get("c.t." + id); tab = wantTab || "rounds"; }
    if (T) drawT(); else screen(topbar("…", () => (location.hash = "#/")), h("main", { class: "page" }, h("div", { class: "skeleton" })));
    try { await loadT(id); drawT(); } catch (e) { if (e.code === "not_member" || e.code === "not_found") { location.hash = "#/"; } err(e); return; }
    clearInterval(poll);
    // Temps réel : on recharge toutes les 20 secondes tant que l'écran est ouvert et visible
    poll = setInterval(async () => {
        if (!location.hash.startsWith("#/t/" + id) || document.hidden || $(".sheet-back")) return;
        try { const before = JSON.stringify(T); await loadT(id); if (JSON.stringify(T) !== before) drawT(); } catch (e) { /* plus tard */ }
    }, 20000);
}
const M = (id) => T.members.find((m) => m.id === id) || { name: "?" };
const isBureau = () => ["president", "tresorier", "secretaire"].includes(T.me.role) && T.me.status === "active";
const can = (what) => ({
    president: T.me.role === "president", treasury: ["president", "tresorier"].includes(T.me.role), secretary: ["president", "secretaire"].includes(T.me.role),
})[what] && T.me.status === "active";

function drawT() {
    const t = T.tontine;
    const tabs = [["rounds", s("tab_rounds")], ["members", s("tab_members")], ["votes", s("tab_votes")], ["journal", s("tab_journal")], ["more", s("tab_more")]];
    const openVotes = T.votes.filter((v) => v.status === "open" && !v.mine).length;
    const body = h("main", { class: "page stack" });
    screen(topbar(t.name, () => (location.hash = "#/"), t.whatsapp ? h("a", { class: "icon wa", href: t.whatsapp, target: "_blank", rel: "noopener", "aria-label": "WhatsApp" }, waIcon()) : null),
        offline ? h("div", { class: "banner" }, s("offline")) : null,
        h("nav", { class: "tabs" }, tabs.map(([k, l]) => h("button", { class: tab === k ? "on" : "", onClick: () => { tab = k; location.hash = `#/t/${t.id}/${k}`; } }, l, k === "votes" && openVotes ? h("i", { class: "dot" }, openVotes) : null))),
        body);
    if (T.me.status === "pending") body.append(h("div", { class: "banner warn" }, s("pending_banner")));
    ({ rounds: tabRounds, members: tabMembers, votes: tabVotes, journal: tabJournal, more: tabMore })[tab](body);
}
function waIcon() {
    const sp = h("span", { html: '<svg viewBox="0 0 24 24" width="22" height="22" aria-hidden="true"><path fill="currentColor" d="M12 2a10 10 0 0 0-8.6 15.1L2 22l5-1.3A10 10 0 1 0 12 2zm0 18.2a8.2 8.2 0 0 1-4.2-1.2l-.3-.2-3 .8.8-2.9-.2-.3A8.2 8.2 0 1 1 12 20.2zm4.5-6.1c-.2-.1-1.5-.7-1.7-.8s-.4-.1-.6.1-.7.8-.8 1-.3.2-.5.1a6.7 6.7 0 0 1-3.3-2.9c-.2-.4.2-.4.7-1.3.1-.2 0-.3 0-.4l-.8-1.8c-.2-.5-.4-.4-.6-.4h-.5a1 1 0 0 0-.7.3 3 3 0 0 0-.9 2.2 5.2 5.2 0 0 0 1.1 2.7 11.8 11.8 0 0 0 4.5 4c1.7.7 2.3.8 3.1.7a2.7 2.7 0 0 0 1.8-1.3 2.2 2.2 0 0 0 .2-1.3c-.1-.1-.3-.2-.5-.3z"/></svg>' });
    return sp;
}

// ---- onglet Tours
function tabRounds(body) {
    const t = T.tontine;
    if (t.status === "open") {
        const actives = T.members.filter((m) => m.status === "active");
        body.append(h("div", { class: "card stack" },
            h("h2", {}, s("recruiting_title")),
            h("p", { class: "muted" }, s("recruiting_sub", actives.length, t.size)),
            inviteBox(),
            can("president") ? startBox(actives) : h("p", { class: "muted small" }, s("wait_start"))));
        return;
    }
    const k = T.current ?? 0;
    const r = T.rounds[k];
    if (r) body.append(roundCard(r, true));
    const due = myDue();
    if (due.length > 1) body.append(h("div", { class: "banner warn" }, s("you_owe_rounds", due.length)));
    body.append(h("h3", {}, s("calendar")),
        h("div", { class: "timeline" }, T.rounds.map((x) => {
            const b = M(x.beneficiary);
            const mine = x.beneficiary === T.me.id;
            const st = x.k < k ? "past" : x.k === k ? "now" : "next";
            return h("button", { class: `tl ${st}${mine ? " mine" : ""}`, onClick: () => roundSheet(x) },
                h("span", { class: "tl-n" }, x.k + 1),
                h("span", { class: "grow" }, h("b", {}, b.name, mine ? ` (${s("you")})` : ""), h("small", {}, dateFmt(x.date, { weekday: "short", day: "numeric", month: "short" }))),
                h("span", { class: "tl-amt" }, money(x.received), h("small", {}, "/ " + money(x.expected))));
        })));
}
function myDue() {
    return T.rounds.filter((r) => r.k <= (T.current ?? 0)).filter((r) => (r.rows.find((x) => x.member === T.me.id) || {}).status === "unpaid");
}
function roundCard(r, current) {
    const t = T.tontine;
    const b = M(r.beneficiary);
    const mine = r.rows.find((x) => x.member === T.me.id);
    const pct = r.expected ? Math.round(100 * r.received / r.expected) : 0;
    const d = daysTo(r.date);
    const iAmBen = r.beneficiary === T.me.id;
    const card = h("div", { class: "card round stack" + (iAmBen ? " gold" : "") },
        h("div", { class: "rc-head" }, h("span", { class: "tag" }, s("round_n", r.k + 1)), h("span", { class: "muted" }, dateFmt(r.date, { weekday: "long", day: "numeric", month: "long" }), current ? ` · ${d === 0 ? s("today") : d > 0 ? s("in_days", d) : s("days_ago", -d)}` : "")),
        h("div", { class: "ben" }, h("small", {}, s("beneficiary")), h("b", {}, iAmBen ? s("you_receive") : b.name), b.status === "excluded" ? h("span", { class: "tag warn" }, s("excluded")) : null),
        h("div", { class: "progress", role: "progressbar", "aria-valuenow": pct, "aria-valuemin": 0, "aria-valuemax": 100 }, h("i", { style: { width: pct + "%" } })),
        h("div", { class: "row between" }, h("span", {}, h("b", {}, money(r.received)), " ", s("received")), h("span", { class: "muted" }, s("expected"), " ", money(r.expected))));
    if (mine && T.me.status === "active") {
        if (mine.status === "unpaid") card.append(h("div", { class: "row" }, h("button", { class: "btn wide", onClick: () => paySheet(r) }, s("pay_my_share", money(t.amount)))));
        else card.append(h("div", { class: "mystatus " + mine.status }, s("my_status_" + mine.status)));
    }
    card.append(h("button", { class: "btn ghost", onClick: () => roundSheet(r) }, s("see_detail")));
    return card;
}
function roundSheet(r) {
    const t = T.tontine;
    const rowsEl = h("div", { class: "list" });
    const canConfirmRound = can("treasury") || r.beneficiary === T.me.id;
    for (const row of r.rows) {
        const m = M(row.member);
        const pays = T.payments.filter((p) => p.kind === "cot" && p.round === r.k && p.member_id === row.member && p.status !== "rejected");
        const p = pays[pays.length - 1];
        const actions = [];
        if (p && p.proof) actions.push(h("button", { class: "chip", onClick: () => showProof(p) }, "📎 ", s("proof")));
        if (p && ["declared", "contested"].includes(p.status) && canConfirmRound && !(p.member_id === T.me.id && !m.offline)) {
            const ok = h("button", { class: "chip ok", onClick: () => doConfirm(p, true) }, "✓ ", s("confirm"));
            const no = h("button", { class: "chip bad", onClick: () => doConfirm(p, false) }, "✕ ", s("reject"));
            actions.push(ok, no);
        }
        if (p && p.status === "confirmed") {
            actions.push(h("button", { class: "chip", onClick: () => shareReceipt(p) }, "🧾 ", s("receipt")));
            if (T.me.status === "active") actions.push(h("button", { class: "chip", onClick: () => contestSheet(p) }, s("contest")));
        }
        if (row.status === "unpaid" && T.me.status === "active") {
            if (isBureau() && m.offline) actions.push(h("button", { class: "chip", onClick: () => declareSheet(r, m) }, s("record_payment")));
            if (row.member !== T.me.id) actions.push(h("button", { class: "chip", onClick: () => remind(m, r) }, s("remind")));
        }
        rowsEl.append(h("div", { class: "li" },
            h("div", { class: "grow" }, h("b", {}, m.name, m.id === T.me.id ? ` (${s("you")})` : ""),
                h("small", { class: "st " + row.status }, s("st_" + row.status), row.late ? ` · ${s("late")}` : "", row.at ? ` · ${timeFmt(row.at)}` : ""),
                p && p.status === "contested" ? h("small", { class: "st contested" }, s("contested_because", p.reason)) : null),
            h("div", { class: "acts" }, actions)));
    }
    const b = M(r.beneficiary);
    const se = r.seance;
    sheet(s("round_n", r.k + 1) + " · " + dateFmt(r.date, { day: "numeric", month: "long" }),
        h("p", {}, s("beneficiary"), " : ", h("b", {}, b.name), b.momo ? h("span", { class: "muted" }, " · ", s("momo_short"), " ", b.momo) : null),
        h("p", { class: "muted small" }, s("deadline_on", timeFmt(r.deadline - 60000))),
        rowsEl,
        se ? h("div", { class: "card soft stack" }, h("b", {}, s("seance")), se.place ? h("div", {}, "📍 ", se.place) : null,
            h("div", { class: "small" }, s("present_n", JSON.parse(se.present || "[]").length)), se.notes ? h("div", { class: "small pre" }, se.notes) : null) : null,
        h("div", { class: "row wrap" },
            can("secretary") ? h("button", { class: "btn soft", onClick: () => seanceSheet(r) }, s("seance_edit")) : null,
            h("button", { class: "btn soft", onClick: () => shareText(minutes(r)) }, s("share_minutes"))));
}
async function doConfirm(p, ok) {
    let reason = "";
    if (!ok) { reason = prompt(s("reject_reason")) || ""; if (!reason) return; }
    try {
        const r = await api("/api/pay/confirm", { id: T.tontine.id, paymentId: p.id, ok, reason });
        toast(ok ? s("confirmed_receipt", r.receipt) : s("rejected"));
        document.querySelectorAll(".sheet-back").forEach((x) => x.remove());
        await loadT(T.tontine.id); drawT();
    } catch (e) { err(e); }
}
function contestSheet(p) {
    const reason = h("textarea", { rows: 3, maxlength: 300, placeholder: s("contest_ph") });
    const btn = h("button", { class: "btn wide" }, s("contest"));
    const close = sheet(s("contest"), h("p", { class: "muted" }, s("contest_help")), reason, btn);
    btn.onclick = busyBtn(btn, async () => {
        await api("/api/pay/contest", { id: T.tontine.id, paymentId: p.id, reason: reason.value });
        close(); document.querySelectorAll(".sheet-back").forEach((x) => x.remove());
        toast(s("contested")); await loadT(T.tontine.id); drawT();
    });
}
async function showProof(p) {
    try {
        const r = await api("/api/pay/proof", { id: T.tontine.id, paymentId: p.id });
        sheet(s("proof"), h("img", { src: r.data, alt: s("proof"), class: "proof" }));
    } catch (e) { err(e); }
}
function receiptText(p) {
    const t = T.tontine, m = M(p.member_id), c = M(p.confirmed_by);
    return s("receipt_text", p.receipt, t.name, m.name, money(p.amount), p.round != null ? s("round_n", p.round + 1) : s("kind_" + p.kind), c.name, timeFmt(p.confirmed_at), location.origin + location.pathname + "#/r/" + p.receipt);
}
const shareReceipt = (p) => shareText(receiptText(p));
async function shareText(text) {
    if (navigator.share) { try { await navigator.share({ text }); return; } catch (e) { if (e.name === "AbortError") return; } }
    try { await navigator.clipboard.writeText(text); toast(s("copied")); } catch (e) { sheet(s("share"), h("textarea", { rows: 10 }, text)); }
}
function remind(m, r) {
    const t = T.tontine;
    const text = s("remind_text", m.name, money(t.amount), t.name, s("round_n", r.k + 1), M(r.beneficiary).name, dateFmt(r.date, { day: "numeric", month: "long" }));
    const phone = (m.phone || "").replace(/\D/g, "");
    const intl = phone.length === 9 ? "237" + phone : phone;
    if (intl) window.open(`https://wa.me/${intl}?text=${encodeURIComponent(text)}`, "_blank");
    else shareText(text);
}

// ---- payer
function paySheet(r) {
    const t = T.tontine, b = M(r.beneficiary);
    const num = (b.momo || b.phone || "").replace(/\s/g, "");
    const copy = async () => { try { await navigator.clipboard.writeText(num); toast(s("copied")); } catch (e) { /* rien */ } };
    const close = sheet(s("pay_title"),
        h("div", { class: "card soft stack" },
            h("div", { class: "kv" }, kv(s("to"), b.name), kv(s("amount"), money(t.amount))),
            num ? h("div", { class: "row between" }, h("span", {}, s("momo_short"), " ", h("b", {}, num)), h("button", { class: "chip", onClick: copy }, s("copy"))) : h("p", { class: "muted small" }, s("no_momo"))),
        h("p", { class: "muted small" }, s("pay_help")),
        h("div", { class: "row" },
            h("a", { class: "btn om", href: "tel:%23150%23" }, "Orange Money"),
            h("a", { class: "btn momo", href: "tel:*126%23" }, "MTN MoMo")),
        h("button", { class: "btn wide", onClick: () => { close(); declareSheet(r, M(T.me.id)); } }, s("i_paid")),
        h("p", { class: "note" }, s("no_money_note")));
}
function declareSheet(r, m) {
    const t = T.tontine;
    let proof = null;
    const preview = h("div", { class: "proof-prev" });
    const file = h("input", { type: "file", accept: "image/*", class: "hidden" });
    file.onchange = async () => {
        const f = file.files[0]; if (!f) return;
        proof = await shrink(f);
        preview.replaceChildren(h("img", { src: proof, alt: "" }));
    };
    const note = h("input", { maxlength: 300, placeholder: s("note_ph") });
    const btn = h("button", { class: "btn wide" }, s("declare_btn"));
    const close = sheet(m.id === T.me.id ? s("i_paid") : s("record_for", m.name),
        h("p", { class: "muted" }, s("declare_help", money(t.amount), s("round_n", r.k + 1))),
        h("button", { class: "btn soft wide", onClick: () => file.click() }, "📷 ", s("add_proof")), file, preview,
        field(s("note"), note), btn);
    btn.onclick = busyBtn(btn, async () => {
        await api("/api/pay/declare", { id: t.id, round: r.k, memberId: m.id, proof, note: note.value });
        close(); document.querySelectorAll(".sheet-back").forEach((x) => x.remove());
        toast(s("declared_toast")); await loadT(t.id); drawT();
    });
}
/** Photo du reçu réduite (≈ 1000 px, JPEG) : légère à envoyer et à garder. */
async function shrink(file) {
    const img = await createImageBitmap(file).catch(() => null);
    if (!img) return null;
    const k = Math.min(1, 1000 / Math.max(img.width, img.height));
    const c = h("canvas"); c.width = Math.round(img.width * k); c.height = Math.round(img.height * k);
    c.getContext("2d").drawImage(img, 0, 0, c.width, c.height);
    return c.toDataURL("image/jpeg", 0.7);
}

// ---- séance et compte rendu
function seanceSheet(r) {
    const se = r.seance || {};
    const present = new Set(JSON.parse(se.present || "[]"));
    const place = h("input", { maxlength: 120, value: se.place || "", placeholder: s("place_ph") });
    const notes = h("textarea", { rows: 4, maxlength: 3000 }, se.notes || "");
    const list = h("div", { class: "list" }, T.members.filter((m) => m.status === "active").map((m) => {
        const c = h("input", { type: "checkbox", checked: present.has(m.id) });
        c.onchange = () => (c.checked ? present.add(m.id) : present.delete(m.id));
        return h("label", { class: "li check" }, c, h("span", {}, m.name));
    }));
    const btn = h("button", { class: "btn wide" }, s("save"));
    const close = sheet(s("seance") + " · " + s("round_n", r.k + 1), field(s("place"), place), h("b", {}, s("presence")), list, field(s("notes"), notes), btn);
    btn.onclick = busyBtn(btn, async () => {
        await api("/api/seance/save", { id: T.tontine.id, round: r.k, place: place.value, notes: notes.value, present: [...present] });
        close(); document.querySelectorAll(".sheet-back").forEach((x) => x.remove());
        toast(s("saved")); await loadT(T.tontine.id); drawT();
    });
}
function minutes(r) {
    const t = T.tontine, se = r.seance || {};
    const pres = JSON.parse(se.present || "[]").map((id) => M(id).name);
    const late = r.rows.filter((x) => x.late).map((x) => M(x.member).name);
    const unpaid = r.rows.filter((x) => x.status !== "confirmed").map((x) => M(x.member).name);
    return [
        s("min_title", t.name, r.k + 1), s("min_date", dateFmt(r.date, { weekday: "long", day: "numeric", month: "long", year: "numeric" })),
        se.place ? s("min_place", se.place) : null,
        pres.length ? s("min_present", pres.length, pres.join(", ")) : null,
        s("min_ben", M(r.beneficiary).name), s("min_money", money(r.received), money(r.expected)),
        unpaid.length ? s("min_unpaid", unpaid.join(", ")) : s("min_all_paid"),
        late.length ? s("min_late", late.join(", ")) : null,
        se.notes ? s("min_notes", se.notes) : null, "", s("min_footer"),
    ].filter((x) => x != null).join("\n");
}

// ---- onglet Membres
function tabMembers(body) {
    const t = T.tontine;
    const list = h("div", { class: "list card" });
    for (const m of T.members) {
        const pos = m.position > 0 ? h("span", { class: "pos" }, m.position) : h("span", { class: "pos empty" }, "–");
        list.append(h("button", { class: "li", onClick: () => memberSheet(m) }, pos,
            h("div", { class: "grow" }, h("b", {}, m.name, m.id === T.me.id ? ` (${s("you")})` : ""),
                h("small", {}, s("role_" + m.role), m.offline ? ` · ${s("offline_member")}` : "", m.status !== "active" ? ` · ${s("ms_" + m.status)}` : "",
                    m.penaltyDue ? ` · ${s("penalty_due", money(m.penaltyDue))}` : "")),
            m.offline ? null : scoreBadge(m.score, m.count)));
    }
    body.append(list);
    if (isBureau()) body.append(h("button", { class: "btn soft wide", onClick: addOfflineSheet }, "+ ", s("add_offline")));
    if (t.status === "open") body.append(inviteBox());
}
function memberSheet(m) {
    const acts = [];
    if (can("president") && !m.offline && m.status === "active") {
        const sel = h("select", {}, ["president", "tresorier", "secretaire", "membre"].map((r) => h("option", { value: r, selected: r === m.role }, s("role_" + r))));
        const b = h("button", { class: "btn soft" }, s("change_role"));
        b.onclick = busyBtn(b, async () => { await api("/api/member/role", { id: T.tontine.id, memberId: m.id, role: sel.value }); toast(s("saved")); document.querySelectorAll(".sheet-back").forEach((x) => x.remove()); await loadT(T.tontine.id); drawT(); });
        acts.push(h("div", { class: "row" }, sel, b));
    }
    if (m.id === T.me.id || (isBureau() && m.offline)) {
        const momo = h("input", { inputmode: "tel", value: m.momo || "", placeholder: "6XX XX XX XX" });
        const phone = h("input", { inputmode: "tel", value: m.phone || "", placeholder: "6XX XX XX XX" });
        const b = h("button", { class: "btn soft" }, s("save"));
        b.onclick = busyBtn(b, async () => { await api("/api/member/update", { id: T.tontine.id, memberId: m.id, momo: momo.value, phone: phone.value }); toast(s("saved")); document.querySelectorAll(".sheet-back").forEach((x) => x.remove()); await loadT(T.tontine.id); drawT(); });
        acts.push(field(s("momo_number"), momo), field(s("phone"), phone), b);
    }
    if (T.tontine.status === "active" && m.id !== T.me.id && m.position > 0 && T.me.status === "active" && M(T.me.id).position > 0) {
        acts.push(h("button", { class: "btn ghost", onClick: async () => {
            if (!await confirmBox(s("swap_ask"), s("swap_ask_sub", m.name, m.position), s("send_request"))) return;
            try { await api("/api/vote/create", { id: T.tontine.id, kind: "swap", with: m.id }); toast(s("vote_created")); document.querySelectorAll(".sheet-back").forEach((x) => x.remove()); tab = "votes"; await loadT(T.tontine.id); drawT(); } catch (e) { err(e); }
        } }, "⇄ ", s("swap_turn")));
    }
    if (isBureau() && m.id !== T.me.id && m.status === "active") {
        acts.push(h("button", { class: "btn ghost danger", onClick: async () => {
            const why = prompt(s("exclude_reason")); if (why == null) return;
            try { await api("/api/vote/create", { id: T.tontine.id, kind: "exclude", memberId: m.id, title: why }); toast(s("vote_created")); document.querySelectorAll(".sheet-back").forEach((x) => x.remove()); tab = "votes"; await loadT(T.tontine.id); drawT(); } catch (e) { err(e); }
        } }, s("propose_exclusion")));
    }
    sheet(m.name,
        h("div", { class: "kv" }, kv(s("role"), s("role_" + m.role)), kv(s("turn"), m.position > 0 ? (T.rounds[m.position - 1] ? `${m.position} · ${dateFmt(T.rounds[m.position - 1].date, { day: "numeric", month: "short" })}` : String(m.position)) : "–"),
            kv(s("score"), m.offline ? "–" : m.score == null ? s("new_label") : `${m.score} % (${m.count})`), kv(s("late_n"), String(m.late)),
            m.penaltyDue ? kv(s("penalty_due_k"), money(m.penaltyDue)) : null, m.guarantor ? kv(s("guarantor"), m.guarantor) : null,
            m.momo ? kv(s("momo_short"), m.momo) : null, kv(s("joined"), dateFmt(m.joined)), m.rulesAt ? kv(s("rules_accepted"), timeFmt(m.rulesAt)) : null),
        ...acts);
}
function addOfflineSheet() {
    const name = h("input", { maxlength: 60 }), phone = h("input", { inputmode: "tel", placeholder: "6XX XX XX XX" }), momo = h("input", { inputmode: "tel", placeholder: "6XX XX XX XX" });
    const btn = h("button", { class: "btn wide" }, s("add"));
    const close = sheet(s("add_offline"), h("p", { class: "muted small" }, s("add_offline_help")), field(s("full_name"), name), field(s("phone"), phone), field(s("momo_number"), momo), btn);
    btn.onclick = busyBtn(btn, async () => { await api("/api/member/add", { id: T.tontine.id, name: name.value, phone: phone.value, momo: momo.value }); close(); toast(s("added")); await loadT(T.tontine.id); drawT(); });
}
function inviteBox() {
    const t = T.tontine;
    const link = location.origin + location.pathname + "#/join/" + t.code;
    const text = s("invite_text", t.name, money(t.amount), s("freq_" + t.freq).toLowerCase(), t.code, link);
    return h("div", { class: "invite" }, h("small", {}, s("invite_code")), h("div", { class: "codebig" }, t.code),
        h("div", { class: "row" }, h("button", { class: "btn", onClick: () => shareText(text) }, s("invite_share")),
            h("button", { class: "btn soft", onClick: async () => { try { await navigator.clipboard.writeText(t.code); toast(s("copied")); } catch (e) { /* rien */ } } }, s("copy"))));
}
function startBox(actives) {
    const t = T.tontine;
    const box = h("div", { class: "stack" });
    if (t.orderMode === "fixed") {
        let order = actives.slice().sort((a, b) => (a.position || 999) - (b.position || 999));
        const list = h("div", { class: "list" });
        const draw = () => list.replaceChildren(...order.map((m, i) => h("div", { class: "li" }, h("span", { class: "pos" }, i + 1), h("span", { class: "grow" }, m.name),
            i > 0 ? h("button", { class: "chip", "aria-label": s("move_up"), onClick: () => { [order[i - 1], order[i]] = [order[i], order[i - 1]]; draw(); } }, "↑") : null)));
        draw();
        const save = h("button", { class: "btn soft" }, s("save_order"));
        save.onclick = busyBtn(save, async () => { await api("/api/tontine/order", { id: t.id, order: order.map((m) => m.id) }); toast(s("saved")); });
        box.append(h("b", {}, s("order_fixed")), list, save);
    } else box.append(h("p", { class: "muted small" }, s("draw_help")));
    const go = h("button", { class: "btn wide" }, t.orderMode === "draw" ? s("start_draw") : s("start"));
    go.onclick = busyBtn(go, async () => {
        if (!await confirmBox(s("start_q"), s("start_q_sub", actives.length), s("start"))) return;
        if (t.orderMode === "fixed") await api("/api/tontine/order", { id: t.id, order: [...box.querySelectorAll(".li .grow")].map((el) => actives.find((m) => m.name === el.textContent).id) }).catch(() => {});
        await api("/api/tontine/start", { id: t.id });
        toast(s("started")); await loadT(t.id); drawT();
    });
    box.append(go);
    return box;
}

// ---- onglet Votes
function tabVotes(body) {
    if (T.me.status === "active") body.append(h("button", { class: "btn soft wide", onClick: newVoteSheet }, "+ ", s("new_vote")));
    if (!T.votes.length) { body.append(h("p", { class: "muted center" }, s("no_votes"))); return; }
    for (const v of T.votes) {
        const acts = [];
        const concerned = (v.kind === "admit" || v.kind === "exclude") && v.payload.member === T.me.id;
        if (v.status === "open" && !v.mine && T.me.status === "active" && !concerned) {
            const yes = h("button", { class: "btn" }, s("yes")), no = h("button", { class: "btn ghost" }, s("no"));
            const cast = (c, b) => busyBtn(b, async () => { await api("/api/vote/cast", { id: T.tontine.id, voteId: v.id, choice: c }); toast(s("voted")); await loadT(T.tontine.id); drawT(); });
            yes.onclick = cast("yes", yes); no.onclick = cast("no", no);
            acts.push(h("div", { class: "row" }, yes, no));
        }
        const pend = v.kind === "admit" ? M(v.payload.member) : null;
        body.append(h("div", { class: "card stack vote " + v.status },
            h("div", { class: "row between" }, h("span", { class: "tag " + (v.status === "passed" ? "ok" : v.status === "rejected" ? "warn" : "") }, s("vs_" + v.status)), h("small", { class: "muted" }, timeFmt(v.created))),
            h("b", {}, v.title),
            pend && pend.name !== "?" ? h("small", { class: "muted" }, s("score"), " : ", pend.score == null ? s("new_label") : `${pend.score} % (${pend.count})`, pend.guarantor ? ` · ${s("guarantor")} : ${pend.guarantor}` : "") : null,
            v.kind === "swap" ? h("small", { class: "muted" }, s("swap_rule")) : h("small", { class: "muted" }, s("majority_rule", Math.floor((v.voters - (v.kind === "free" ? 0 : 1)) / 2) + 1)),
            h("div", { class: "votebar" }, h("span", { class: "yes" }, `${s("yes")} ${v.yes}`), h("span", { class: "no" }, `${s("no")} ${v.no}`), v.mine ? h("small", {}, s("you_voted", s(v.mine))) : null),
            ...acts));
    }
}
function newVoteSheet() {
    const title = h("textarea", { rows: 3, maxlength: 160, placeholder: s("vote_ph") });
    const btn = h("button", { class: "btn wide" }, s("open_vote"));
    const close = sheet(s("new_vote"), h("p", { class: "muted small" }, s("vote_help")), title, btn);
    btn.onclick = busyBtn(btn, async () => { await api("/api/vote/create", { id: T.tontine.id, kind: "free", title: title.value }); close(); toast(s("vote_created")); await loadT(T.tontine.id); drawT(); });
}

// ---- onglet Journal
async function tabJournal(body) {
    body.append(h("p", { class: "muted small" }, s("journal_help")));
    const list = h("div", { class: "journal" });
    const more = h("button", { class: "btn ghost wide hidden" }, s("load_more"));
    body.append(list, more);
    let last = null;
    const load = async () => {
        const r = await api("/api/journal", { id: T.tontine.id, before: last }, { cache: last ? null : "j." + T.tontine.id });
        for (const it of r.items) list.append(h("div", { class: "jl" }, h("small", {}, timeFmt(it.at), " · ", it.actor), h("div", {}, journalLine(it))));
        last = r.items.length ? r.items[r.items.length - 1].id : last;
        more.classList.toggle("hidden", r.items.length < 60);
    };
    more.onclick = busyBtn(more, load);
    try { await load(); } catch (e) { err(e); }
}
function journalLine(it) {
    const d = it.detail || {};
    const round = d.round ? " · " + s("round_n", d.round) : "";
    const changes = (obj) => Object.entries(obj).filter(([, v]) => v && typeof v === "object" && "before" in v).map(([k, v]) => `${s("f_" + k)} : ${v.before ?? "—"} → ${v.after ?? "—"}`).join(" ; ");
    switch (it.action) {
        case "create": return s("j_create", d.name, money(d.amount));
        case "join_request": return s("j_join", d.member) + (d.guarantor ? " · " + s("guarantor") + " : " + d.guarantor : "");
        case "add_offline": return s("j_add_offline", d.member);
        case "role": return s("j_role", d.member, s("role_" + d.before), s("role_" + d.after));
        case "order": return s("j_order", (d.order || []).join(", "));
        case "draw": return s("j_draw", (d.order || []).join(" · "));
        case "start": return s("j_start", (d.order || []).join(" · "));
        case "declare": return s("j_declare", d.member, money(d.amount), s("kind_" + d.kind)) + round + (d.proof ? " · 📎" : "") + (d.by ? " · " + s("by", d.by) : "");
        case "confirm": return s("j_confirm", d.member, money(d.amount), s("kind_" + d.kind)) + round + " · " + s("receipt") + " " + d.receipt;
        case "reject": return s("j_reject", d.member, money(d.amount)) + round + (d.reason ? " · " + d.reason : "");
        case "contest": return s("j_contest", d.member, money(d.amount)) + round + " · " + d.reason;
        case "seance": case "seance_update": return s("j_seance", d.round, d.place || "—", d.present);
        case "expense": return s("j_expense", money(d.amount), d.reason);
        case "vote_open": return s("j_vote_open", d.title);
        case "vote": return s("j_vote", d.title, s(d.choice));
        case "vote_passed": return s("j_vote_passed", d.title);
        case "vote_rejected": return s("j_vote_rejected", d.title);
        case "swap": return s("j_swap", d.a, d.aTurn, d.b, d.bTurn);
        case "update": return s("j_update", changes(d));
        case "member_update": return s("j_member_update", d.member, changes(d));
        case "rename": return s("j_rename", d.before, d.after);
        case "leave": return s("j_leave", d.member);
        default: return it.action;
    }
}

// ---- onglet Plus
function tabMore(body) {
    const t = T.tontine;
    body.append(h("div", { class: "card stack" }, h("h3", {}, s("infos")),
        h("div", { class: "kv" }, kv(s("amount"), money(t.amount)), kv(s("frequency"), s("freq_" + t.freq)), kv(s("start"), dateFmt(t.start)),
            kv(s("order"), s(t.orderMode === "draw" ? "order_draw" : "order_fixed")), kv(s("penalty"), t.penalty ? money(t.penalty) + (t.grace ? " · " + s("grace_n", t.grace) : "") : s("none")),
            kv(s("pot"), money(t.amount * Math.max(0, T.members.filter((m) => m.status === "active").length - 1))), kv(s("invite_code"), t.code))));
    body.append(h("div", { class: "card stack" }, h("h3", {}, s("rules")), h("div", { class: "rules" }, t.rules || s("no_rules"))));
    if (t.solidarity || T.solidarity.in) body.append(solidarityCard());
    body.append(h("div", { class: "card stack" }, h("h3", {}, s("report")), h("p", { class: "muted small" }, s("report_help")),
        h("div", { class: "row wrap" }, h("button", { class: "btn soft", onClick: () => shareText(reportText()) }, s("share_report")),
            h("button", { class: "btn soft", onClick: printReport }, s("print_pdf")))));
    if (can("president")) body.append(settingsCard());
    if (t.status === "open" && T.me.role !== "president") body.append(h("button", { class: "btn ghost danger wide", onClick: async () => {
        if (!await confirmBox(s("leave"), s("leave_sub"), s("leave"))) return;
        try { await api("/api/tontine/leave", { id: t.id }); location.hash = "#/"; } catch (e) { err(e); }
    } }, s("leave")));
}
function solidarityCard() {
    const t = T.tontine, so = T.solidarity;
    const card = h("div", { class: "card stack" }, h("h3", {}, s("solidarity_fund")),
        h("div", { class: "kv" }, kv(s("collected"), money(so.in)), kv(s("spent"), money(so.out)), kv(s("balance"), money(so.balance))),
        t.solidarity ? h("p", { class: "muted small" }, s("solidarity_per", money(t.solidarity))) : null);
    const mineSol = T.payments.filter((p) => p.kind === "sol" && p.member_id === T.me.id);
    if (T.me.status === "active") card.append(h("button", { class: "btn soft", onClick: () => solSheet() }, s("pay_solidarity")));
    if (can("treasury")) card.append(h("button", { class: "btn ghost", onClick: expenseSheet }, s("add_expense")));
    const pending = T.payments.filter((p) => p.kind !== "cot" && ["declared", "contested"].includes(p.status));
    if (pending.length && can("treasury")) card.append(h("b", {}, s("to_confirm")), ...pending.map((p) => h("div", { class: "li" }, h("span", { class: "grow" }, M(p.member_id).name, " · ", money(p.amount), " · ", s("kind_" + p.kind)),
        p.proof ? h("button", { class: "chip", onClick: () => showProof(p) }, "📎") : null,
        p.member_id !== T.me.id ? h("button", { class: "chip ok", onClick: () => doConfirm(p, true) }, "✓") : null, p.member_id !== T.me.id ? h("button", { class: "chip bad", onClick: () => doConfirm(p, false) }, "✕") : null)));
    if (so.expenses.length) card.append(h("b", {}, s("expenses")), ...so.expenses.map((e) => h("div", { class: "li" }, h("span", { class: "grow" }, e.reason, h("small", {}, timeFmt(e.at), " · ", M(e.by_member).name)), h("b", {}, "− " + money(e.amount)))));
    card.append(h("small", { class: "muted" }, s("my_sol_n", mineSol.filter((p) => p.status === "confirmed").length)));
    return card;
}
function solSheet(kind = "sol") {
    const t = T.tontine;
    const amount = h("input", { type: "number", inputmode: "numeric", value: kind === "sol" ? t.solidarity || "" : M(T.me.id).penaltyDue || "" });
    let proof = null;
    const file = h("input", { type: "file", accept: "image/*", class: "hidden" });
    const prev = h("div", { class: "proof-prev" });
    file.onchange = async () => { proof = await shrink(file.files[0]); prev.replaceChildren(h("img", { src: proof, alt: "" })); };
    const btn = h("button", { class: "btn wide" }, s("declare_btn"));
    const close = sheet(s(kind === "sol" ? "pay_solidarity" : "pay_penalty"), field(s("amount"), amount), h("button", { class: "btn soft wide", onClick: () => file.click() }, "📷 ", s("add_proof")), file, prev, btn);
    btn.onclick = busyBtn(btn, async () => { await api("/api/pay/declare", { id: t.id, kind, amount: +amount.value, proof }); close(); toast(s("declared_toast")); await loadT(t.id); drawT(); });
}
function expenseSheet() {
    const amount = h("input", { type: "number", inputmode: "numeric" }), reason = h("input", { maxlength: 200, placeholder: s("expense_ph") });
    const btn = h("button", { class: "btn wide" }, s("save"));
    const close = sheet(s("add_expense"), field(s("amount"), amount), field(s("reason"), reason), btn);
    btn.onclick = busyBtn(btn, async () => { await api("/api/expense/add", { id: T.tontine.id, amount: +amount.value, reason: reason.value }); close(); toast(s("saved")); await loadT(T.tontine.id); drawT(); });
}
function settingsCard() {
    const t = T.tontine;
    const f = { whatsapp: h("input", { type: "url", value: t.whatsapp || "" }), rules: h("textarea", { rows: 5 }, t.rules || ""), penalty: h("input", { type: "number", value: t.penalty }), grace: h("input", { type: "number", value: t.grace }), solidarity: h("input", { type: "number", value: t.solidarity }) };
    const btn = h("button", { class: "btn soft" }, s("save"));
    btn.onclick = busyBtn(btn, async () => {
        await api("/api/tontine/update", { id: t.id, fields: { whatsapp: f.whatsapp.value.trim(), rules: f.rules.value, penalty: +f.penalty.value || 0, grace: +f.grace.value || 0, solidarity: +f.solidarity.value || 0 } });
        toast(s("saved")); await loadT(t.id); drawT();
    });
    return h("details", { class: "card" }, h("summary", {}, s("president_settings")), h("div", { class: "stack" }, h("p", { class: "muted small" }, s("settings_logged")),
        field(s("whatsapp"), f.whatsapp), h("div", { class: "row" }, field(s("penalty"), f.penalty), field(s("grace"), f.grace)), field(s("solidarity"), f.solidarity), field(s("rules"), f.rules), btn));
}
function reportText() {
    const t = T.tontine;
    const lines = [s("rep_title", t.name), s("rep_date", dateFmt(Date.now())), ""];
    for (const r of T.rounds) lines.push(`${s("round_n", r.k + 1)} · ${dateFmt(r.date, { day: "numeric", month: "short" })} · ${M(r.beneficiary).name} · ${money(r.received)} / ${money(r.expected)}`);
    lines.push("", s("rep_members"));
    for (const m of T.members.filter((x) => x.status !== "left")) lines.push(`- ${m.name}${m.score != null ? ` · ${m.score} %` : ""}${m.late ? ` · ${s("late_n")} ${m.late}` : ""}${m.penaltyDue ? ` · ${s("penalty_due", money(m.penaltyDue))}` : ""}`);
    if (t.solidarity || T.solidarity.in) lines.push("", s("rep_solidarity", money(T.solidarity.balance)));
    lines.push("", s("min_footer"));
    return lines.join("\n");
}
function printReport() {
    const t = T.tontine;
    const w = h("div", { class: "print" }, h("img", { src: "logo.png", alt: "", class: "plogo" }), h("h1", {}, t.name), h("p", {}, s("rep_date", dateFmt(Date.now()))),
        h("table", {}, h("thead", {}, h("tr", {}, h("th", {}, "#"), h("th", {}, s("date")), h("th", {}, s("beneficiary")), h("th", {}, s("received")), h("th", {}, s("expected")))),
            h("tbody", {}, T.rounds.map((r) => h("tr", {}, h("td", {}, r.k + 1), h("td", {}, dateFmt(r.date)), h("td", {}, M(r.beneficiary).name), h("td", {}, money(r.received)), h("td", {}, money(r.expected)))))),
        h("h2", {}, s("rep_members")),
        h("table", {}, h("thead", {}, h("tr", {}, h("th", {}, s("member")), h("th", {}, s("role")), h("th", {}, s("score")), h("th", {}, s("late_n")), h("th", {}, s("penalty_due_k")))),
            h("tbody", {}, T.members.filter((m) => m.status !== "left").map((m) => h("tr", {}, h("td", {}, m.name), h("td", {}, s("role_" + m.role)), h("td", {}, m.score == null ? "–" : m.score + " %"), h("td", {}, m.late), h("td", {}, money(m.penaltyDue)))))),
        h("p", { class: "muted" }, s("min_footer")));
    document.body.append(w);
    window.print();
    setTimeout(() => w.remove(), 1000);
}

// ---------------------------------------------------------------- vérifier un reçu (page publique)
async function receiptScreen(code) {
    const box = h("div", { class: "card stack" }, h("p", { class: "muted" }, "…"));
    screen(topbar(s("verify_receipt"), () => (location.hash = "#/")), h("main", { class: "page stack" }, box));
    try {
        const r = await (await fetch(API + "/api/receipt/" + code)).json();
        if (r.error) throw new Error();
        box.replaceChildren(h("div", { class: "verified" }, "✓ ", s("receipt_valid")), h("div", { class: "kv" }, kv(s("receipt"), r.code), kv(s("tontine"), r.tontine), kv(s("member"), r.member),
            kv(s("amount"), money(r.amount)), kv(s("for_label"), r.round ? s("round_n", r.round) : s("kind_" + r.kind)), kv(s("confirmed_by"), r.confirmer || "—"), kv(s("date"), timeFmt(r.confirmedAt))));
    } catch (e) { box.replaceChildren(h("div", { class: "verified bad" }, "✕ ", s("receipt_invalid"))); }
}

// ---------------------------------------------------------------- profil et réglages
function profileScreen(first) {
    const me = store.get("me") || {};
    const name = h("input", { maxlength: 60, value: me.name || "", autocomplete: "name" });
    const phone = h("input", { inputmode: "tel", value: me.phone || "", placeholder: "6XX XX XX XX", autocomplete: "tel" });
    const btn = h("button", { class: "btn wide", type: "submit" }, s(first ? "continue_btn" : "save"));
    const go = busyBtn(btn, async () => {
        const u = await api("/api/me/update", { name: name.value, phone: phone.value });
        store.set("me", u); toast(s("saved"));
        location.hash = pendingJoin() ? "#/join/" + pendingJoin() : "#/";
    });
    screen(topbar(s(first ? "your_profile" : "profile"), first ? null : () => history.back()), h("main", { class: "page" }, h("form", { class: "stack", onSubmit: (e) => { e.preventDefault(); go(); } },
        first ? h("p", { class: "muted" }, s("profile_first")) : null, field(s("full_name"), name, s("name_hint")), field(s("phone"), phone, s("phone_hint")), btn)));
}
function settingsScreen() {
    const me = store.get("me") || {};
    const pinOn = !!store.get("pin");
    screen(topbar(s("settings"), () => (location.hash = "#/")), h("main", { class: "page stack" },
        h("button", { class: "card li", onClick: () => (location.hash = "#/profile") }, h("div", { class: "grow" }, h("b", {}, me.name), h("small", {}, me.email)), "›"),
        h("div", { class: "card stack" }, h("b", {}, s("security")),
            h("button", { class: "btn soft", onClick: () => (pinOn ? (store.del("pin"), toast(s("pin_off")), settingsScreen()) : pinSetup()) }, pinOn ? s("pin_disable") : s("pin_enable"))),
        h("div", { class: "card stack" }, h("b", {}, s("language")), langSwitch()),
        h("div", { class: "card stack" }, h("b", {}, s("install")), h("p", { class: "muted small" }, s("install_help"))),
        h("div", { class: "card stack" }, h("b", {}, s("about")), h("p", { class: "muted small" }, s("about_text")), h("p", { class: "note" }, s("no_money_note"))),
        h("button", { class: "btn ghost danger wide", onClick: logout }, s("logout"))));
}
function pinSetup() {
    let first = null;
    const input = h("input", { inputmode: "numeric", maxlength: 4, class: "code", placeholder: "••••", type: "password" });
    const msg = h("p", { class: "muted" }, s("pin_choose"));
    const close = sheet(s("pin_enable"), msg, input, h("button", { class: "btn wide", onClick: async () => {
        const v = input.value.trim();
        if (!/^\d{4}$/.test(v)) { toast(s("pin_4")); return; }
        if (!first) { first = v; input.value = ""; msg.textContent = s("pin_again"); return; }
        if (v !== first) { first = null; input.value = ""; msg.textContent = s("pin_mismatch"); return; }
        store.set("pin", await sha("otop:" + v)); close(); toast(s("pin_on")); settingsScreen();
    } }, s("confirm")));
    input.focus();
}

// ---------------------------------------------------------------- navigation
function route() {
    clearInterval(poll);
    document.querySelectorAll(".sheet-back").forEach((x) => x.remove());
    document.documentElement.lang = lang;
    const hash = location.hash.replace(/^#/, "") || "/";
    const [path, query] = hash.split("?");
    const parts = path.split("/").filter(Boolean);
    if (parts[0] === "r" && parts[1]) return receiptScreen(parts[1]);
    if (parts[0] === "join" && parts[1] && !token) store.set("join", parts[1].toUpperCase());
    if (!token) return loginScreen();
    if (!unlocked) return lockScreen();
    if (parts[0] === "create") return createScreen();
    if (parts[0] === "join") return joinScreen(parts[1] ? parts[1].toUpperCase() : pendingJoin());
    if (parts[0] === "t" && parts[1]) return tontineScreen(parts[1], parts[2]);
    if (parts[0] === "profile") return profileScreen(query === "first=1");
    if (parts[0] === "settings") return settingsScreen();
    return home();
}
addEventListener("hashchange", route);
addEventListener("online", () => { if (offline) route(); });
if ("serviceWorker" in navigator) navigator.serviceWorker.register("sw.js").catch(() => {});
loadConfig().then(() => { if (!token && !location.hash.startsWith("#/r/")) route(); });
route();

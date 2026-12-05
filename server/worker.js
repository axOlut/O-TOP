// O'TOP : serveur de la tontine digitale (Cloudflare Worker + base D1 « DB »).
// L'application ne garde JAMAIS l'argent : elle enregistre qui a payé, qui reçoit et quand, avec preuves,
// dans un journal que personne ne peut effacer. Tout le monde voit la même chose, en temps réel.
//
// Secrets / variables Cloudflare :
//   RESEND_KEY        clé d'envoi des emails (resend.com) — secret
//   MAIL_FROM         expéditeur, ex. « O'TOP <noreply@axolut.net> » (sinon l'adresse de test de Resend)
//   GOOGLE_CLIENT_ID  identifiant client Web Google (public) ; vide = bouton Google masqué
// Les tables sont créées toutes seules au premier appel.

const DAY = 86400000;
const TZ = 3600000; // Cameroun : UTC+1, sans heure d'été
const ROLES = ["president", "tresorier", "secretaire", "membre"];
const BUREAU = ["president", "tresorier", "secretaire"];
const FREQ = { weekly: 7, biweekly: 14, monthly: 0 };

const SCHEMA = [
    `CREATE TABLE IF NOT EXISTS users (id TEXT PRIMARY KEY, email TEXT UNIQUE, name TEXT, phone TEXT, google_sub TEXT, created INTEGER)`,
    `CREATE TABLE IF NOT EXISTS sessions (token TEXT PRIMARY KEY, user_id TEXT, created INTEGER, last INTEGER)`,
    `CREATE TABLE IF NOT EXISTS otps (email TEXT PRIMARY KEY, hash TEXT, expires INTEGER, tries INTEGER, sent INTEGER, window INTEGER)`,
    `CREATE TABLE IF NOT EXISTS tontines (id TEXT PRIMARY KEY, code TEXT UNIQUE, name TEXT, amount INTEGER, freq TEXT, start TEXT, size INTEGER,
        order_mode TEXT, penalty INTEGER, grace INTEGER, whatsapp TEXT, rules TEXT, solidarity INTEGER, status TEXT, created_by TEXT, created INTEGER)`,
    `CREATE TABLE IF NOT EXISTS members (id TEXT PRIMARY KEY, tontine_id TEXT, user_id TEXT, name TEXT, phone TEXT, momo TEXT, role TEXT, position INTEGER,
        guarantor TEXT, rules_at INTEGER, status TEXT, joined INTEGER)`,
    `CREATE INDEX IF NOT EXISTS members_t ON members (tontine_id)`,
    `CREATE INDEX IF NOT EXISTS members_u ON members (user_id)`,
    `CREATE TABLE IF NOT EXISTS payments (id TEXT PRIMARY KEY, tontine_id TEXT, round INTEGER, member_id TEXT, kind TEXT, amount INTEGER, status TEXT,
        proof INTEGER, note TEXT, declared_by TEXT, declared_at INTEGER, confirmed_by TEXT, confirmed_at INTEGER, reason TEXT, receipt TEXT)`,
    `CREATE INDEX IF NOT EXISTS payments_t ON payments (tontine_id)`,
    `CREATE INDEX IF NOT EXISTS payments_r ON payments (receipt)`,
    `CREATE TABLE IF NOT EXISTS proofs (payment_id TEXT PRIMARY KEY, data TEXT)`,
    `CREATE TABLE IF NOT EXISTS expenses (id TEXT PRIMARY KEY, tontine_id TEXT, amount INTEGER, reason TEXT, by_member TEXT, at INTEGER)`,
    `CREATE TABLE IF NOT EXISTS seances (tontine_id TEXT, round INTEGER, place TEXT, notes TEXT, present TEXT, updated_by TEXT, at INTEGER, PRIMARY KEY (tontine_id, round))`,
    `CREATE TABLE IF NOT EXISTS votes (id TEXT PRIMARY KEY, tontine_id TEXT, kind TEXT, title TEXT, payload TEXT, created_by TEXT, created INTEGER, status TEXT, closed INTEGER)`,
    `CREATE TABLE IF NOT EXISTS ballots (vote_id TEXT, member_id TEXT, choice TEXT, at INTEGER, PRIMARY KEY (vote_id, member_id))`,
    `CREATE TABLE IF NOT EXISTS journal (id INTEGER PRIMARY KEY AUTOINCREMENT, tontine_id TEXT, actor TEXT, action TEXT, detail TEXT, at INTEGER)`,
    `CREATE INDEX IF NOT EXISTS journal_t ON journal (tontine_id, id)`,
];
let ready = false;
async function setup(env) {
    if (ready) return;
    await env.DB.batch(SCHEMA.map((s) => env.DB.prepare(s)));
    ready = true;
}

// ---------------------------------------------------------------- outils
const json = (data, status = 200) => new Response(JSON.stringify(data), {
    status, headers: { "content-type": "application/json; charset=utf-8", "access-control-allow-origin": "*", "cache-control": "no-store" },
});
class Fail extends Error { constructor(code, status = 400) { super(code); this.code = code; this.status = status; } }
const fail = (code, status = 400) => { throw new Fail(code, status); };
const uid = () => crypto.randomUUID().replace(/-/g, "").slice(0, 20);
const now = () => Date.now();
const clean = (v, max = 200) => String(v ?? "").replace(/[\u0000-\u001f]/g, " ").trim().slice(0, max);
const int = (v, min = 0, max = 1e12) => { const n = Math.round(Number(v)); if (!Number.isFinite(n) || n < min || n > max) fail("bad_number"); return n; };
async function sha(s) {
    const b = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(s));
    return [...new Uint8Array(b)].map((x) => x.toString(16).padStart(2, "0")).join("");
}
function randCode(n, alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789") {
    const r = crypto.getRandomValues(new Uint8Array(n));
    return [...r].map((x) => alphabet[x % alphabet.length]).join("");
}
const all = async (env, sql, ...b) => (await env.DB.prepare(sql).bind(...b).all()).results || [];
const one = (env, sql, ...b) => env.DB.prepare(sql).bind(...b).first();
const run = (env, sql, ...b) => env.DB.prepare(sql).bind(...b).run();

async function log(env, tontineId, actor, action, detail = {}) {
    await run(env, "INSERT INTO journal (tontine_id, actor, action, detail, at) VALUES (?, ?, ?, ?, ?)", tontineId, actor, action, JSON.stringify(detail), now());
}

// ---------------------------------------------------------------- dates des tours
function dayOf(ts) { return new Date(ts + TZ).toISOString().slice(0, 10); }
function addMonths(ymd, k) {
    const [y, m, d] = ymd.split("-").map(Number);
    const t = new Date(Date.UTC(y, m - 1 + k, 1));
    const last = new Date(Date.UTC(t.getUTCFullYear(), t.getUTCMonth() + 1, 0)).getUTCDate();
    t.setUTCDate(Math.min(d, last));
    return t.toISOString().slice(0, 10);
}
function roundDate(t, k) {
    if (t.freq === "monthly") return addMonths(t.start, k);
    const [y, m, d] = t.start.split("-").map(Number);
    return new Date(Date.UTC(y, m - 1, d) + k * FREQ[t.freq] * DAY).toISOString().slice(0, 10);
}
/** Fin du délai pour payer le tour (minuit, heure du Cameroun, après les jours de grâce). */
function deadline(t, date) {
    const [y, m, d] = date.split("-").map(Number);
    return Date.UTC(y, m - 1, d) + (1 + (t.grace || 0)) * DAY - TZ;
}

// ---------------------------------------------------------------- authentification
async function sendMail(env, to, subject, html) {
    if (!env.RESEND_KEY) fail("mail_not_configured", 503);
    const r = await fetch("https://api.resend.com/emails", {
        method: "POST",
        headers: { authorization: `Bearer ${env.RESEND_KEY}`, "content-type": "application/json" },
        body: JSON.stringify({ from: env.MAIL_FROM || "O'TOP <onboarding@resend.dev>", to: [to], subject, html }),
    });
    if (!r.ok) { console.log("resend", r.status, await r.text()); fail("mail_failed", 502); }
}

async function authEmail(env, body) {
    const email = clean(body.email, 120).toLowerCase();
    if (!/^[^@\s]+@[^@\s]+\.[^@\s]+$/.test(email)) fail("bad_email");
    const o = await one(env, "SELECT * FROM otps WHERE email = ?", email);
    const t = now();
    let sent = o && o.window > t - 3600000 ? o.sent : 0;
    if (sent >= 5) fail("too_many", 429);
    const code = String(crypto.getRandomValues(new Uint32Array(1))[0] % 1000000).padStart(6, "0");
    await run(env, "INSERT OR REPLACE INTO otps (email, hash, expires, tries, sent, window) VALUES (?, ?, ?, 0, ?, ?)",
        email, await sha(email + ":" + code), t + 10 * 60000, sent + 1, sent ? o.window : t);
    if (env.DEV_MAIL === "1") return { ok: true, dev: code }; // tests sur l'ordinateur uniquement (jamais en ligne)
    await sendMail(env, email, `Ton code O'TOP : ${code}`,
        `<div style="font-family:sans-serif;font-size:16px;color:#14231f"><p>Bonjour,</p><p>Voici ton code de connexion à O'TOP :</p>
         <p style="font-size:32px;font-weight:700;letter-spacing:6px;color:#126B5D">${code}</p>
         <p>Il est valable 10 minutes. Si tu n'as rien demandé, ignore cet email.</p><p>O'TOP — Ensemble, franchissons les étapes.</p></div>`);
    return { ok: true };
}

async function newSession(env, user) {
    const token = randCode(40, "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789");
    await run(env, "INSERT INTO sessions (token, user_id, created, last) VALUES (?, ?, ?, ?)", token, user.id, now(), now());
    return { token, user: await meOf(env, user) };
}

async function userByEmail(env, email, name = "", sub = null) {
    let u = await one(env, "SELECT * FROM users WHERE email = ?", email);
    if (!u) {
        u = { id: uid(), email, name: clean(name, 60) || email.split("@")[0], phone: "", google_sub: sub, created: now() };
        await run(env, "INSERT INTO users (id, email, name, phone, google_sub, created) VALUES (?, ?, ?, ?, ?, ?)", u.id, u.email, u.name, u.phone, u.google_sub, u.created);
    } else if (sub && !u.google_sub) await run(env, "UPDATE users SET google_sub = ? WHERE id = ?", sub, u.id);
    return u;
}

async function authVerify(env, body) {
    const email = clean(body.email, 120).toLowerCase();
    const code = clean(body.code, 6);
    const o = await one(env, "SELECT * FROM otps WHERE email = ?", email);
    if (!o || o.expires < now()) fail("code_expired");
    if (o.tries >= 5) fail("too_many", 429);
    if (o.hash !== await sha(email + ":" + code)) {
        await run(env, "UPDATE otps SET tries = tries + 1 WHERE email = ?", email);
        fail("bad_code");
    }
    await run(env, "DELETE FROM otps WHERE email = ?", email);
    return newSession(env, await userByEmail(env, email));
}

let googleKeys = null, googleKeysAt = 0;
const b64u = (s) => Uint8Array.from(atob(s.replace(/-/g, "+").replace(/_/g, "/") + "===".slice((s.length + 3) % 4)), (c) => c.charCodeAt(0));
async function authGoogle(env, body) {
    const ids = String(env.GOOGLE_CLIENT_ID || "").split(",").map((x) => x.trim()).filter(Boolean);
    if (!ids.length) fail("google_not_configured", 503);
    const parts = String(body.idToken || "").split(".");
    if (parts.length !== 3) fail("bad_token");
    const head = JSON.parse(new TextDecoder().decode(b64u(parts[0])));
    const claims = JSON.parse(new TextDecoder().decode(b64u(parts[1])));
    if (!googleKeys || now() - googleKeysAt > 3600000) {
        googleKeys = (await (await fetch("https://www.googleapis.com/oauth2/v3/certs")).json()).keys;
        googleKeysAt = now();
    }
    const jwk = googleKeys.find((k) => k.kid === head.kid);
    if (!jwk) fail("bad_token");
    const key = await crypto.subtle.importKey("jwk", jwk, { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, ["verify"]);
    const okSig = await crypto.subtle.verify("RSASSA-PKCS1-v1_5", key, b64u(parts[2]), new TextEncoder().encode(parts[0] + "." + parts[1]));
    if (!okSig || !ids.includes(claims.aud) || !["accounts.google.com", "https://accounts.google.com"].includes(claims.iss)
        || claims.exp * 1000 < now() || !claims.email || claims.email_verified === false) fail("bad_token");
    return newSession(env, await userByEmail(env, String(claims.email).toLowerCase(), claims.name, claims.sub));
}

async function userOf(env, req) {
    const token = (req.headers.get("authorization") || "").replace(/^Bearer\s+/i, "");
    if (!token) fail("auth", 401);
    const s = await one(env, "SELECT * FROM sessions WHERE token = ?", token);
    if (!s) fail("auth", 401);
    if (now() - s.last > DAY) await run(env, "UPDATE sessions SET last = ? WHERE token = ?", now(), token);
    const u = await one(env, "SELECT * FROM users WHERE id = ?", s.user_id);
    if (!u) fail("auth", 401);
    u.token = token;
    return u;
}

// ---------------------------------------------------------------- score de confiance (ponctualité, toutes tontines confondues)
async function scoresOf(env, userIds) {
    const out = {};
    if (!userIds.length) return out;
    const q = userIds.map(() => "?").join(",");
    const rows = await all(env, `SELECT m.user_id, m.position, m.status, t.id tid, t.freq, t.start, t.grace, t.status ts,
        (SELECT COUNT(*) FROM members x WHERE x.tontine_id = t.id AND x.status IN ('active','excluded') AND x.position > 0) n
        FROM members m JOIN tontines t ON t.id = m.tontine_id WHERE m.user_id IN (${q}) AND t.status != 'open' AND m.status IN ('active','excluded','left')`, ...userIds);
    const pays = await all(env, `SELECT m.user_id, p.tontine_id, p.round, p.declared_at FROM payments p JOIN members m ON m.id = p.member_id
        WHERE m.user_id IN (${q}) AND p.kind = 'cot' AND p.status = 'confirmed'`, ...userIds);
    const paid = {};
    for (const p of pays) { const k = p.user_id + "|" + p.tontine_id + "|" + p.round; paid[k] = Math.min(paid[k] || Infinity, p.declared_at); }
    for (const r of rows) {
        const s = out[r.user_id] || (out[r.user_id] = { onTime: 0, late: 0 });
        for (let k = 0; k < r.n; k++) {
            const end = deadline(r, roundDate(r, k));
            const at = paid[r.user_id + "|" + r.tid + "|" + k];
            if (at !== undefined) { if (at <= end) s.onTime++; else s.late++; }
            else if (end < now()) s.late++;
        }
    }
    for (const id of userIds) {
        const s = out[id] || { onTime: 0, late: 0 };
        const n = s.onTime + s.late;
        out[id] = { score: n ? Math.round(100 * s.onTime / n) : null, count: n, late: s.late };
    }
    return out;
}

async function meOf(env, u) {
    const sc = (await scoresOf(env, [u.id]))[u.id];
    return { id: u.id, email: u.email, name: u.name, phone: u.phone || "", score: sc.score, count: sc.count };
}

// ---------------------------------------------------------------- tontines
async function myTontines(env, u) {
    const rows = await all(env, `SELECT t.*, m.id mid, m.role, m.status mstatus, m.position FROM members m JOIN tontines t ON t.id = m.tontine_id
        WHERE m.user_id = ? AND m.status IN ('active','pending') ORDER BY t.created DESC`, u.id);
    const out = [];
    for (const t of rows) {
        const n = (await one(env, "SELECT COUNT(*) c FROM members WHERE tontine_id = ? AND status = 'active'", t.id)).c;
        const turns = (await one(env, "SELECT COUNT(*) c FROM members WHERE tontine_id = ? AND position > 0 AND status IN ('active','excluded')", t.id)).c;
        const item = { id: t.id, name: t.name, amount: t.amount, freq: t.freq, status: t.status, role: t.role, memberStatus: t.mstatus, members: n, size: t.size };
        if (t.status === "active") {
            const k = currentRound(t, turns);
            item.round = k;
            item.roundDate = roundDate(t, k);
            item.myTurn = t.position > 0 ? roundDate(t, t.position - 1) : null;
            const mine = await one(env, "SELECT status FROM payments WHERE tontine_id = ? AND member_id = ? AND round = ? AND kind = 'cot' AND status IN ('declared','confirmed') ORDER BY declared_at DESC", t.id, t.mid, k);
            item.myPayment = mine ? mine.status : null;
        }
        out.push(item);
    }
    return { tontines: out, me: await meOf(env, u) };
}

function currentRound(t, n) {
    const today = dayOf(now());
    let k = 0;
    while (k < n - 1 && roundDate(t, k) < today && deadline(t, roundDate(t, k)) < now()) k++;
    return k;
}

function tontineFields(body, t = {}) {
    const f = {};
    if ("name" in body) { f.name = clean(body.name, 60); if (f.name.length < 2) fail("bad_name"); }
    if ("amount" in body) f.amount = int(body.amount, 100, 100000000);
    if ("freq" in body) { if (!(body.freq in FREQ)) fail("bad_freq"); f.freq = body.freq; }
    if ("start" in body) { if (!/^\d{4}-\d{2}-\d{2}$/.test(body.start)) fail("bad_date"); f.start = body.start; }
    if ("size" in body) f.size = int(body.size, 2, 100);
    if ("order_mode" in body) { if (!["draw", "fixed"].includes(body.order_mode)) fail("bad_order"); f.order_mode = body.order_mode; }
    if ("penalty" in body) f.penalty = int(body.penalty || 0, 0, 100000000);
    if ("grace" in body) f.grace = int(body.grace || 0, 0, 30);
    if ("whatsapp" in body) { f.whatsapp = clean(body.whatsapp, 200); if (f.whatsapp && !/^https:\/\/(chat\.whatsapp\.com|wa\.me)\//.test(f.whatsapp)) fail("bad_link"); }
    if ("rules" in body) f.rules = clean(body.rules, 4000).replace(/ {2,}/g, " ");
    if ("solidarity" in body) f.solidarity = int(body.solidarity || 0, 0, 100000000);
    return f;
}

async function createTontine(env, u, body) {
    const f = tontineFields(body);
    for (const k of ["name", "amount", "freq", "start", "size", "order_mode"]) if (!(k in f)) fail("missing_" + k);
    let code;
    for (let i = 0; i < 8; i++) { code = randCode(6); if (!await one(env, "SELECT id FROM tontines WHERE code = ?", code)) break; }
    const t = { id: uid(), code, penalty: 0, grace: 0, whatsapp: "", rules: "", solidarity: 0, ...f, status: "open", created_by: u.id, created: now() };
    await run(env, `INSERT INTO tontines (id, code, name, amount, freq, start, size, order_mode, penalty, grace, whatsapp, rules, solidarity, status, created_by, created)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`, t.id, t.code, t.name, t.amount, t.freq, t.start, t.size, t.order_mode, t.penalty, t.grace,
        t.whatsapp, t.rules, t.solidarity, t.status, t.created_by, t.created);
    const mid = uid();
    await run(env, `INSERT INTO members (id, tontine_id, user_id, name, phone, momo, role, position, guarantor, rules_at, status, joined)
        VALUES (?, ?, ?, ?, ?, ?, 'president', 1, '', ?, 'active', ?)`, mid, t.id, u.id, u.name, u.phone || "", clean(body.momo, 20), now(), now());
    await log(env, t.id, u.name, "create", { name: t.name, amount: t.amount, freq: t.freq, start: t.start, size: t.size, order: t.order_mode, penalty: t.penalty, grace: t.grace, solidarity: t.solidarity });
    return { id: t.id, code: t.code };
}

async function ctx(env, u, id, need) {
    const t = await one(env, "SELECT * FROM tontines WHERE id = ?", clean(id, 40));
    if (!t) fail("not_found", 404);
    const me = await one(env, "SELECT * FROM members WHERE tontine_id = ? AND user_id = ? AND status IN ('active','pending')", t.id, u.id);
    if (!me) fail("not_member", 403);
    if (need === "active" && me.status !== "active") fail("pending");
    if (Array.isArray(need) && (me.status !== "active" || !need.includes(me.role))) fail("forbidden", 403);
    return { t, me };
}

async function preview(env, u, body) {
    const t = await one(env, "SELECT * FROM tontines WHERE code = ?", clean(body.code, 10).toUpperCase());
    if (!t) fail("bad_code");
    const members = await all(env, "SELECT id, name, role, user_id FROM members WHERE tontine_id = ? AND status = 'active' ORDER BY position", t.id);
    const sc = await scoresOf(env, members.map((m) => m.user_id).filter(Boolean));
    const already = await one(env, "SELECT status FROM members WHERE tontine_id = ? AND user_id = ? AND status IN ('active','pending')", t.id, u.id);
    return {
        id: t.id, name: t.name, amount: t.amount, freq: t.freq, start: t.start, size: t.size, status: t.status, rules: t.rules, penalty: t.penalty, grace: t.grace,
        solidarity: t.solidarity, already: already ? already.status : null,
        members: members.map((m) => ({ id: m.id, name: m.name, role: m.role, score: m.user_id ? sc[m.user_id].score : null })),
    };
}

async function join(env, u, body) {
    const t = await one(env, "SELECT * FROM tontines WHERE code = ?", clean(body.code, 10).toUpperCase());
    if (!t) fail("bad_code");
    if (t.status === "done") fail("finished");
    if (!body.rules) fail("rules_required");
    const was = await one(env, "SELECT * FROM members WHERE tontine_id = ? AND user_id = ?", t.id, u.id);
    if (was && ["active", "pending"].includes(was.status)) return { id: t.id };
    if (was && was.status === "excluded") fail("excluded", 403);
    const n = (await one(env, "SELECT COUNT(*) c FROM members WHERE tontine_id = ? AND status IN ('active','pending')", t.id)).c;
    if (n >= t.size) fail("full");
    const g = clean(body.guarantor, 40);
    if (g && !await one(env, "SELECT id FROM members WHERE id = ? AND tontine_id = ? AND status = 'active'", g, t.id)) fail("bad_guarantor");
    const mid = uid();
    await run(env, `INSERT INTO members (id, tontine_id, user_id, name, phone, momo, role, position, guarantor, rules_at, status, joined)
        VALUES (?, ?, ?, ?, ?, ?, 'membre', 0, ?, ?, 'pending', ?)`, mid, t.id, u.id, u.name, u.phone || "", clean(body.momo, 20), g, now(), now());
    await log(env, t.id, u.name, "join_request", { member: u.name, guarantor: g ? (await one(env, "SELECT name FROM members WHERE id = ?", g)).name : null, rules: true });
    const vid = uid();
    await run(env, "INSERT INTO votes (id, tontine_id, kind, title, payload, created_by, created, status) VALUES (?, ?, 'admit', ?, ?, ?, ?, 'open')",
        vid, t.id, `Admettre ${u.name}`, JSON.stringify({ member: mid }), mid, now());
    await settle(env, t, vid);
    return { id: t.id };
}

async function members(env, t) {
    return all(env, "SELECT * FROM members WHERE tontine_id = ? ORDER BY CASE WHEN position > 0 THEN position ELSE 999 END, joined", t.id);
}

/** Toute la tontine, telle que chacun la voit. Les calculs (tours, retards, pénalités, soldes) sont faits ici, une seule fois. */
async function getTontine(env, u, body) {
    const { t, me } = await ctx(env, u, body.id);
    const ms = await members(env, t);
    const sc = await scoresOf(env, ms.map((m) => m.user_id).filter(Boolean));
    const pays = await all(env, "SELECT id, round, member_id, kind, amount, status, proof, note, declared_by, declared_at, confirmed_by, confirmed_at, reason, receipt FROM payments WHERE tontine_id = ? ORDER BY declared_at", t.id);
    const seances = await all(env, "SELECT * FROM seances WHERE tontine_id = ?", t.id);
    const votes = await all(env, "SELECT * FROM votes WHERE tontine_id = ? ORDER BY created DESC LIMIT 40", t.id);
    const ballots = votes.length ? await all(env, `SELECT * FROM ballots WHERE vote_id IN (${votes.map(() => "?").join(",")})`, ...votes.map((v) => v.id)) : [];
    const expenses = await all(env, "SELECT * FROM expenses WHERE tontine_id = ? ORDER BY at DESC", t.id);
    const name = Object.fromEntries(ms.map((m) => [m.id, m.name]));
    const turners = ms.filter((m) => m.position > 0 && m.status !== "pending").sort((a, b) => a.position - b.position);
    const payers = ms.filter((m) => m.status === "active");
    const rounds = [];
    const lateBy = {};
    if (t.status !== "open") {
        turners.forEach((b, k) => {
            const date = roundDate(t, k), end = deadline(t, date);
            const cots = pays.filter((p) => p.round === k && p.kind === "cot");
            const rows = payers.filter((m) => m.id !== b.id).map((m) => {
                const ps = cots.filter((p) => p.member_id === m.id);
                const ok = ps.find((p) => p.status === "confirmed");
                const pend = ps.find((p) => p.status === "declared" || p.status === "contested");
                const late = ok ? ok.declared_at > end : end < now();
                if (late) lateBy[m.id] = (lateBy[m.id] || 0) + 1;
                return { member: m.id, status: ok ? "confirmed" : pend ? pend.status : "unpaid", late, at: ok ? ok.declared_at : pend ? pend.declared_at : null };
            });
            const expected = rows.length * t.amount;
            const received = rows.filter((r) => r.status === "confirmed").length * t.amount;
            rounds.push({ k, date, deadline: end, beneficiary: b.id, beneficiaryStatus: b.status, expected, received, rows, seance: seances.find((s) => s.round === k) || null });
        });
    }
    const penPaid = {};
    for (const p of pays) if (p.kind === "pen" && p.status === "confirmed") penPaid[p.member_id] = (penPaid[p.member_id] || 0) + p.amount;
    const solIn = pays.filter((p) => p.kind === "sol" && p.status === "confirmed").reduce((a, p) => a + p.amount, 0);
    const solOut = expenses.reduce((a, e) => a + e.amount, 0);
    return {
        tontine: { id: t.id, code: t.code, name: t.name, amount: t.amount, freq: t.freq, start: t.start, size: t.size, orderMode: t.order_mode, penalty: t.penalty,
            grace: t.grace, whatsapp: t.whatsapp, rules: t.rules, solidarity: t.solidarity, status: t.status, created: t.created },
        me: { id: me.id, role: me.role, status: me.status },
        current: t.status === "active" ? currentRound(t, turners.length) : null,
        members: ms.filter((m) => m.status !== "refused").map((m) => ({
            id: m.id, name: m.name, phone: m.phone, momo: m.momo, role: m.role, position: m.position, status: m.status, offline: !m.user_id,
            guarantor: m.guarantor ? name[m.guarantor] || "" : "", rulesAt: m.rules_at, joined: m.joined,
            score: m.user_id ? sc[m.user_id].score : null, count: m.user_id ? sc[m.user_id].count : 0,
            late: lateBy[m.id] || 0, penaltyDue: Math.max(0, (lateBy[m.id] || 0) * t.penalty - (penPaid[m.id] || 0)),
        })),
        rounds,
        payments: pays.map((p) => ({ ...p, proof: !!p.proof })),
        votes: votes.map((v) => {
            const bs = ballots.filter((b) => b.vote_id === v.id);
            return { id: v.id, kind: v.kind, title: v.title, payload: JSON.parse(v.payload || "{}"), createdBy: v.created_by, created: v.created, status: v.status, closed: v.closed,
                yes: bs.filter((b) => b.choice === "yes").length, no: bs.filter((b) => b.choice === "no").length, mine: (bs.find((b) => b.member_id === me.id) || {}).choice || null,
                voters: payers.length };
        }),
        solidarity: { in: solIn, out: solOut, balance: solIn - solOut, expenses },
        serverTime: now(),
    };
}

async function updateTontine(env, u, body) {
    const { t, me } = await ctx(env, u, body.id, ["president"]);
    const f = tontineFields(body.fields || {});
    if (t.status !== "open") for (const k of ["amount", "freq", "start", "size", "order_mode"]) if (k in f && f[k] !== t[k]) fail("locked_after_start");
    const changes = {};
    for (const [k, v] of Object.entries(f)) if (v !== t[k]) changes[k] = { before: t[k], after: v };
    if (!Object.keys(changes).length) return { ok: true };
    await run(env, `UPDATE tontines SET ${Object.keys(changes).map((k) => `${k} = ?`).join(", ")} WHERE id = ?`, ...Object.values(changes).map((c) => c.after), t.id);
    await log(env, t.id, me.name, "update", changes);
    return { ok: true };
}

async function setOrder(env, u, body) {
    const { t, me } = await ctx(env, u, body.id, ["president"]);
    if (t.status !== "open") fail("locked_after_start");
    const ms = (await members(env, t)).filter((m) => m.status === "active");
    const order = (body.order || []).map((x) => clean(x, 40));
    if (order.length !== ms.length || ms.some((m) => !order.includes(m.id))) fail("bad_order");
    await env.DB.batch(order.map((id, i) => env.DB.prepare("UPDATE members SET position = ? WHERE id = ?").bind(i + 1, id)));
    await log(env, t.id, me.name, "order", { order: order.map((id) => ms.find((m) => m.id === id).name) });
    return { ok: true };
}

async function start(env, u, body) {
    const { t, me } = await ctx(env, u, body.id, ["president"]);
    if (t.status !== "open") fail("already_started");
    let ms = (await members(env, t)).filter((m) => m.status === "active");
    if (ms.length < 2) fail("need_members");
    if (t.order_mode === "draw") {
        // Tirage au sort : hasard cryptographique, résultat complet inscrit au journal (visible par tous, impossible à refaire)
        const r = crypto.getRandomValues(new Uint32Array(ms.length));
        ms = ms.map((m, i) => ({ m, r: r[i] })).sort((a, b) => a.r - b.r).map((x) => x.m);
    } else ms.sort((a, b) => (a.position || 999) - (b.position || 999));
    await env.DB.batch([
        ...ms.map((m, i) => env.DB.prepare("UPDATE members SET position = ? WHERE id = ?").bind(i + 1, m.id)),
        env.DB.prepare("UPDATE members SET position = 0 WHERE tontine_id = ? AND status != 'active'").bind(t.id),
        env.DB.prepare("UPDATE tontines SET status = 'active', size = ? WHERE id = ?").bind(ms.length, t.id),
    ]);
    await log(env, t.id, me.name, t.order_mode === "draw" ? "draw" : "start", { order: ms.map((m, i) => `${i + 1}. ${m.name}`), members: ms.length, first: roundDate(t, 0) });
    return { ok: true };
}

async function addMember(env, u, body) {
    const { t, me } = await ctx(env, u, body.id, BUREAU);
    const n = (await one(env, "SELECT COUNT(*) c FROM members WHERE tontine_id = ? AND status IN ('active','pending')", t.id)).c;
    if (t.status === "open" && n >= t.size) fail("full");
    const nm = clean(body.name, 60);
    if (nm.length < 2) fail("bad_name");
    const pos = t.status === "open" ? 0 : ((await one(env, "SELECT MAX(position) p FROM members WHERE tontine_id = ?", t.id)).p || 0) + 1;
    const mid = uid();
    await run(env, `INSERT INTO members (id, tontine_id, user_id, name, phone, momo, role, position, guarantor, rules_at, status, joined)
        VALUES (?, ?, NULL, ?, ?, ?, 'membre', ?, '', ?, 'active', ?)`, mid, t.id, nm, clean(body.phone, 20), clean(body.momo, 20), pos, now(), now());
    if (t.status !== "open") await run(env, "UPDATE tontines SET size = size + 1 WHERE id = ?", t.id);
    await log(env, t.id, me.name, "add_offline", { member: nm, phone: clean(body.phone, 20) });
    return { ok: true, id: mid };
}

async function setRole(env, u, body) {
    const { t, me } = await ctx(env, u, body.id, ["president"]);
    const m = await one(env, "SELECT * FROM members WHERE id = ? AND tontine_id = ? AND status = 'active'", clean(body.memberId, 40), t.id);
    if (!m) fail("not_found", 404);
    if (!ROLES.includes(body.role)) fail("bad_role");
    if (m.id === me.id && body.role !== "president") {
        const others = (await one(env, "SELECT COUNT(*) c FROM members WHERE tontine_id = ? AND role = 'president' AND status = 'active' AND id != ?", t.id, me.id)).c;
        if (!others) fail("need_president");
    }
    await run(env, "UPDATE members SET role = ? WHERE id = ?", body.role, m.id);
    await log(env, t.id, me.name, "role", { member: m.name, before: m.role, after: body.role });
    return { ok: true };
}

async function updateMember(env, u, body) {
    const { t, me } = await ctx(env, u, body.id);
    const m = await one(env, "SELECT * FROM members WHERE id = ? AND tontine_id = ?", clean(body.memberId, 40), t.id);
    if (!m) fail("not_found", 404);
    const self = m.id === me.id;
    if (!self && !(BUREAU.includes(me.role) && !m.user_id)) fail("forbidden", 403);
    const f = {};
    if ("momo" in body) f.momo = clean(body.momo, 20);
    if ("phone" in body) f.phone = clean(body.phone, 20);
    if ("name" in body && !m.user_id) f.name = clean(body.name, 60);
    const changes = {};
    for (const [k, v] of Object.entries(f)) if (v !== m[k]) changes[k] = { before: m[k], after: v };
    if (!Object.keys(changes).length) return { ok: true };
    await run(env, `UPDATE members SET ${Object.keys(changes).map((k) => `${k} = ?`).join(", ")} WHERE id = ?`, ...Object.values(changes).map((c) => c.after), m.id);
    await log(env, t.id, me.name, "member_update", { member: m.name, ...changes });
    return { ok: true };
}

async function leave(env, u, body) {
    const { t, me } = await ctx(env, u, body.id);
    if (t.status === "active" && me.status === "active") fail("cannot_leave_active");
    await run(env, "UPDATE members SET status = 'left', position = 0 WHERE id = ?", me.id);
    await log(env, t.id, me.name, "leave", { member: me.name });
    return { ok: true };
}

// ---------------------------------------------------------------- cotisations
async function declare(env, u, body) {
    const { t, me } = await ctx(env, u, body.id, "active");
    const m = await one(env, "SELECT * FROM members WHERE id = ? AND tontine_id = ? AND status = 'active'", clean(body.memberId || me.id, 40), t.id);
    if (!m) fail("not_found", 404);
    if (m.id !== me.id && !(BUREAU.includes(me.role))) fail("forbidden", 403);
    const kind = ["cot", "pen", "sol"].includes(body.kind) ? body.kind : "cot";
    let round = null, amount;
    if (kind === "cot") {
        if (t.status !== "active") fail("not_started");
        const n = (await one(env, "SELECT COUNT(*) c FROM members WHERE tontine_id = ? AND position > 0", t.id)).c;
        round = int(body.round, 0, n - 1);
        const ben = await one(env, "SELECT id FROM members WHERE tontine_id = ? AND position = ?", t.id, round + 1);
        if (ben && ben.id === m.id) fail("beneficiary");
        if (await one(env, "SELECT id FROM payments WHERE tontine_id = ? AND member_id = ? AND round = ? AND kind = 'cot' AND status IN ('declared','confirmed','contested')", t.id, m.id, round)) fail("already_declared");
        amount = t.amount;
    } else {
        round = body.round == null ? null : int(body.round, 0, 1000);
        amount = int(body.amount, 1, 100000000);
    }
    const id = uid();
    const proof = typeof body.proof === "string" && body.proof.length > 100 ? body.proof : null;
    if (proof && proof.length > 900000) fail("proof_too_big");
    const stmts = [env.DB.prepare(`INSERT INTO payments (id, tontine_id, round, member_id, kind, amount, status, proof, note, declared_by, declared_at)
        VALUES (?, ?, ?, ?, ?, ?, 'declared', ?, ?, ?, ?)`).bind(id, t.id, round, m.id, kind, amount, proof ? 1 : 0, clean(body.note, 300), me.id, now())];
    if (proof) stmts.push(env.DB.prepare("INSERT INTO proofs (payment_id, data) VALUES (?, ?)").bind(id, proof));
    await env.DB.batch(stmts);
    await log(env, t.id, me.name, "declare", { member: m.name, kind, amount, round: round == null ? null : round + 1, proof: !!proof, by: me.id === m.id ? null : me.name });
    return { ok: true, id };
}

async function confirm(env, u, body) {
    const { t, me } = await ctx(env, u, body.id, "active");
    const p = await one(env, "SELECT * FROM payments WHERE id = ? AND tontine_id = ?", clean(body.paymentId, 40), t.id);
    if (!p) fail("not_found", 404);
    const ben = p.kind === "cot" ? await one(env, "SELECT id FROM members WHERE tontine_id = ? AND position = ?", t.id, p.round + 1) : null;
    const allowed = ["president", "tresorier"].includes(me.role) || (ben && ben.id === me.id);
    if (!allowed) fail("forbidden", 403);
    const m = await one(env, "SELECT * FROM members WHERE id = ?", p.member_id);
    if (p.member_id === me.id && m.user_id) fail("self_confirm", 403); // personne ne confirme son propre paiement
    if (!["declared", "contested"].includes(p.status)) fail("bad_state");
    const ok = !!body.ok;
    const receipt = ok ? randCode(8) : null;
    await run(env, "UPDATE payments SET status = ?, confirmed_by = ?, confirmed_at = ?, reason = ?, receipt = ? WHERE id = ?",
        ok ? "confirmed" : "rejected", me.id, now(), clean(body.reason, 300), receipt, p.id);
    await log(env, t.id, me.name, ok ? "confirm" : "reject", { member: m.name, kind: p.kind, amount: p.amount, round: p.round == null ? null : p.round + 1, reason: clean(body.reason, 300) || null, receipt });
    return { ok: true, receipt };
}

async function contest(env, u, body) {
    const { t, me } = await ctx(env, u, body.id, "active");
    const p = await one(env, "SELECT * FROM payments WHERE id = ? AND tontine_id = ?", clean(body.paymentId, 40), t.id);
    if (!p) fail("not_found", 404);
    const reason = clean(body.reason, 300);
    if (reason.length < 3) fail("reason_required");
    const m = await one(env, "SELECT name FROM members WHERE id = ?", p.member_id);
    await run(env, "UPDATE payments SET status = 'contested', reason = ? WHERE id = ?", reason, p.id);
    await log(env, t.id, me.name, "contest", { member: m.name, kind: p.kind, amount: p.amount, round: p.round == null ? null : p.round + 1, before: p.status, reason });
    return { ok: true };
}

async function proofOf(env, u, body) {
    const { t } = await ctx(env, u, body.id);
    const p = await one(env, "SELECT p.payment_id, p.data FROM proofs p JOIN payments x ON x.id = p.payment_id WHERE p.payment_id = ? AND x.tontine_id = ?", clean(body.paymentId, 40), t.id);
    if (!p) fail("not_found", 404);
    return { data: p.data };
}

async function receipt(env, code) {
    const p = await one(env, `SELECT p.*, m.name member, t.name tontine, c.name confirmer FROM payments p JOIN members m ON m.id = p.member_id
        JOIN tontines t ON t.id = p.tontine_id LEFT JOIN members c ON c.id = p.confirmed_by WHERE p.receipt = ? AND p.status = 'confirmed'`, clean(code, 10).toUpperCase());
    if (!p) fail("not_found", 404);
    return { code: p.receipt, tontine: p.tontine, member: p.member, kind: p.kind, amount: p.amount, round: p.round == null ? null : p.round + 1, declaredAt: p.declared_at, confirmedAt: p.confirmed_at, confirmer: p.confirmer };
}

// ---------------------------------------------------------------- séances, caisse de solidarité
async function saveSeance(env, u, body) {
    const { t, me } = await ctx(env, u, body.id, ["president", "secretaire"]);
    const round = int(body.round, 0, 1000);
    const present = (Array.isArray(body.present) ? body.present : []).map((x) => clean(x, 40)).slice(0, 200);
    const place = clean(body.place, 120), notes = clean(body.notes, 3000);
    const before = await one(env, "SELECT * FROM seances WHERE tontine_id = ? AND round = ?", t.id, round);
    await run(env, "INSERT OR REPLACE INTO seances (tontine_id, round, place, notes, present, updated_by, at) VALUES (?, ?, ?, ?, ?, ?, ?)",
        t.id, round, place, notes, JSON.stringify(present), me.id, now());
    await log(env, t.id, me.name, before ? "seance_update" : "seance", { round: round + 1, place, present: present.length, notes: notes.slice(0, 200),
        before: before ? { place: before.place, present: JSON.parse(before.present || "[]").length, notes: (before.notes || "").slice(0, 200) } : null });
    return { ok: true };
}

async function addExpense(env, u, body) {
    const { t, me } = await ctx(env, u, body.id, ["president", "tresorier"]);
    const amount = int(body.amount, 1, 100000000), reason = clean(body.reason, 200);
    if (reason.length < 3) fail("reason_required");
    await run(env, "INSERT INTO expenses (id, tontine_id, amount, reason, by_member, at) VALUES (?, ?, ?, ?, ?, ?)", uid(), t.id, amount, reason, me.id, now());
    await log(env, t.id, me.name, "expense", { amount, reason });
    return { ok: true };
}

// ---------------------------------------------------------------- votes
async function createVote(env, u, body) {
    const { t, me } = await ctx(env, u, body.id, "active");
    const kind = ["swap", "exclude", "free"].includes(body.kind) ? body.kind : "free";
    let title = clean(body.title, 160), payload = {};
    if (kind === "swap") {
        if (t.status !== "active") fail("not_started");
        const other = await one(env, "SELECT * FROM members WHERE id = ? AND tontine_id = ? AND status = 'active' AND position > 0", clean(body.with, 40), t.id);
        if (!other || other.id === me.id || !me.position) fail("bad_member");
        // Seulement des tours à venir : un tour déjà commencé (cotisations confirmées) ou passé ne s'échange plus
        const turns = (await one(env, "SELECT COUNT(*) c FROM members WHERE tontine_id = ? AND position > 0 AND status IN ('active','excluded')", t.id)).c;
        const cur = currentRound(t, turns);
        for (const pos of [me.position, other.position]) {
            if (pos - 1 < cur || await one(env, "SELECT 1 x FROM payments WHERE tontine_id = ? AND round = ? AND kind = 'cot' AND status = 'confirmed'", t.id, pos - 1)) fail("turn_started");
        }
        payload = { a: me.id, b: other.id };
        title = `Échange de tour : ${me.name} (tour ${me.position}) ⇄ ${other.name} (tour ${other.position})`;
    } else if (kind === "exclude") {
        if (!BUREAU.includes(me.role)) fail("forbidden", 403);
        const m = await one(env, "SELECT * FROM members WHERE id = ? AND tontine_id = ? AND status = 'active'", clean(body.memberId, 40), t.id);
        if (!m || m.id === me.id) fail("bad_member");
        payload = { member: m.id };
        title = `Exclure ${m.name}` + (title ? ` — ${title}` : "");
    } else if (title.length < 5) fail("title_required");
    const id = uid();
    await run(env, "INSERT INTO votes (id, tontine_id, kind, title, payload, created_by, created, status) VALUES (?, ?, ?, ?, ?, ?, ?, 'open')", id, t.id, kind, title, JSON.stringify(payload), me.id, now());
    await run(env, "INSERT INTO ballots (vote_id, member_id, choice, at) VALUES (?, ?, 'yes', ?)", id, me.id, now());
    await log(env, t.id, me.name, "vote_open", { title });
    await settle(env, t, id);
    return { ok: true, id };
}

async function castVote(env, u, body) {
    const { t, me } = await ctx(env, u, body.id, "active");
    const v = await one(env, "SELECT * FROM votes WHERE id = ? AND tontine_id = ?", clean(body.voteId, 40), t.id);
    if (!v) fail("not_found", 404);
    if (v.status !== "open") fail("closed");
    const choice = body.choice === "yes" ? "yes" : "no";
    const p = JSON.parse(v.payload || "{}");
    if (v.kind === "admit" && p.member === me.id) fail("forbidden", 403);
    if (v.kind === "exclude" && p.member === me.id) fail("forbidden", 403);
    if (await one(env, "SELECT 1 x FROM ballots WHERE vote_id = ? AND member_id = ?", v.id, me.id)) fail("already_voted");
    await run(env, "INSERT INTO ballots (vote_id, member_id, choice, at) VALUES (?, ?, ?, ?)", v.id, me.id, choice, now());
    await log(env, t.id, me.name, "vote", { title: v.title, choice });
    await settle(env, t, v.id);
    return { ok: true };
}

/** Clôture un vote dès que le résultat est certain (majorité des membres actifs), puis l'applique. */
async function settle(env, t, voteId) {
    const v = await one(env, "SELECT * FROM votes WHERE id = ?", voteId);
    if (!v || v.status !== "open") return;
    const p = JSON.parse(v.payload || "{}");
    const voters = await all(env, "SELECT id, role FROM members WHERE tontine_id = ? AND status = 'active'", t.id);
    const bs = await all(env, "SELECT * FROM ballots WHERE vote_id = ?", v.id);
    let passed = null;
    if (v.kind === "swap") {
        // Échange : il faut l'accord du membre concerné ET d'un membre du bureau (autre que le demandeur)
        const b = bs.find((x) => x.member_id === p.b);
        const bureau = bs.find((x) => x.member_id !== p.a && x.choice === "yes" && BUREAU.includes((voters.find((m) => m.id === x.member_id) || {}).role));
        if (b && b.choice === "no") passed = false;
        else if (b && b.choice === "yes" && bureau) passed = true;
        else if (bs.some((x) => x.choice === "no" && BUREAU.includes((voters.find((m) => m.id === x.member_id) || {}).role))) passed = false;
    } else {
        const eligible = voters.filter((m) => !(v.kind !== "free" && m.id === p.member)).length;
        const need = Math.floor(eligible / 2) + 1;
        const yes = bs.filter((x) => x.choice === "yes").length, no = bs.filter((x) => x.choice === "no").length;
        if (yes >= need) passed = true; else if (no > eligible - need) passed = false;
    }
    if (passed === null) return;
    await run(env, "UPDATE votes SET status = ?, closed = ? WHERE id = ?", passed ? "passed" : "rejected", now(), v.id);
    await log(env, t.id, "O'TOP", passed ? "vote_passed" : "vote_rejected", { title: v.title });
    if (!passed) {
        if (v.kind === "admit") await run(env, "UPDATE members SET status = 'refused' WHERE id = ? AND status = 'pending'", p.member);
        return;
    }
    const tt = await one(env, "SELECT * FROM tontines WHERE id = ?", t.id);
    if (v.kind === "admit") {
        const pos = tt.status === "open" ? 0 : ((await one(env, "SELECT MAX(position) p FROM members WHERE tontine_id = ?", t.id)).p || 0) + 1;
        await run(env, "UPDATE members SET status = 'active', position = ? WHERE id = ? AND status = 'pending'", pos, p.member);
        if (tt.status !== "open") await run(env, "UPDATE tontines SET size = size + 1 WHERE id = ?", t.id);
    } else if (v.kind === "exclude") {
        await run(env, "UPDATE members SET status = 'excluded' WHERE id = ?", p.member);
    } else if (v.kind === "swap") {
        const a = await one(env, "SELECT * FROM members WHERE id = ?", p.a), b = await one(env, "SELECT * FROM members WHERE id = ?", p.b);
        await env.DB.batch([
            env.DB.prepare("UPDATE members SET position = ? WHERE id = ?").bind(b.position, a.id),
            env.DB.prepare("UPDATE members SET position = ? WHERE id = ?").bind(a.position, b.id),
        ]);
        await log(env, t.id, "O'TOP", "swap", { a: a.name, b: b.name, aTurn: b.position, bTurn: a.position });
    }
}

async function journal(env, u, body) {
    const { t } = await ctx(env, u, body.id);
    const before = body.before ? int(body.before, 1) : 1e15;
    const rows = await all(env, "SELECT id, actor, action, detail, at FROM journal WHERE tontine_id = ? AND id < ? ORDER BY id DESC LIMIT 60", t.id, before);
    return { items: rows.map((r) => ({ ...r, detail: JSON.parse(r.detail || "{}") })) };
}

async function updateMe(env, u, body) {
    const name = clean(body.name, 60), phone = clean(body.phone, 20);
    if (name.length < 2) fail("bad_name");
    await run(env, "UPDATE users SET name = ?, phone = ? WHERE id = ?", name, phone, u.id);
    // Le nom suit dans les tontines (journal : l'ancien nom reste dans les anciennes lignes)
    const ms = await all(env, "SELECT id, tontine_id, name FROM members WHERE user_id = ? AND status IN ('active','pending')", u.id);
    for (const m of ms) if (m.name !== name) {
        await run(env, "UPDATE members SET name = ? WHERE id = ?", name, m.id);
        await log(env, m.tontine_id, name, "rename", { before: m.name, after: name });
    }
    return meOf(env, { ...u, name, phone });
}

// ---------------------------------------------------------------- routes
const ROUTES = {
    "/api/me": (env, u) => meOf(env, u),
    "/api/me/update": updateMe,
    "/api/logout": async (env, u) => { await run(env, "DELETE FROM sessions WHERE token = ?", u.token); return { ok: true }; },
    "/api/tontines": (env, u) => myTontines(env, u),
    "/api/tontine/create": createTontine,
    "/api/tontine/preview": preview,
    "/api/tontine/join": join,
    "/api/tontine/get": getTontine,
    "/api/tontine/update": updateTontine,
    "/api/tontine/order": setOrder,
    "/api/tontine/start": start,
    "/api/tontine/leave": leave,
    "/api/member/add": addMember,
    "/api/member/role": setRole,
    "/api/member/update": updateMember,
    "/api/pay/declare": declare,
    "/api/pay/confirm": confirm,
    "/api/pay/contest": contest,
    "/api/pay/proof": proofOf,
    "/api/seance/save": saveSeance,
    "/api/expense/add": addExpense,
    "/api/vote/create": createVote,
    "/api/vote/cast": castVote,
    "/api/journal": journal,
};

export default {
    async fetch(req, env) {
        if (req.method === "OPTIONS") return new Response(null, { headers: {
            "access-control-allow-origin": "*", "access-control-allow-methods": "GET, POST, OPTIONS",
            "access-control-allow-headers": "content-type, authorization", "access-control-max-age": "86400" } });
        const url = new URL(req.url);
        try {
            if (url.pathname === "/" || url.pathname === "/api/health") return json({ ok: true, app: "otop", db: !!env.DB, mail: !!env.RESEND_KEY, google: !!env.GOOGLE_CLIENT_ID });
            if (!env.DB) fail("db_missing", 503);
            await setup(env);
            if (url.pathname === "/api/config") return json({ googleClientId: String(env.GOOGLE_CLIENT_ID || "").split(",")[0].trim() });
            const rm = url.pathname.match(/^\/api\/receipt\/([A-Za-z0-9]{6,10})$/);
            if (rm) return json(await receipt(env, rm[1]));
            if (req.method !== "POST") fail("method", 405);
            const body = await req.json().catch(() => ({}));
            if (url.pathname === "/api/auth/email") return json(await authEmail(env, body));
            if (url.pathname === "/api/auth/verify") return json(await authVerify(env, body));
            if (url.pathname === "/api/auth/google") return json(await authGoogle(env, body));
            const h = ROUTES[url.pathname];
            if (!h) fail("not_found", 404);
            const u = await userOf(env, req);
            return json(await h(env, u, body));
        } catch (e) {
            if (e instanceof Fail) return json({ error: e.code }, e.status);
            console.log("error", e && e.stack || e);
            return json({ error: "server" }, 500);
        }
    },
};

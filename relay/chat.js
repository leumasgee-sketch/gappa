/*
 * Gappa Chat on the family relay (owner OK'd 2026-12-18).
 *
 * Family members message each other inside Gappa. Each message carries the original text plus a translation for each
 * language in the chat (the SENDER's phone translates, offline first, then Claude). The relay only passes messages on:
 *
 *   - Members = the people on the admin page (family codes) that aren't paused. A phone counts as that person when it
 *     uses their code or its approved access request is linked to it (same rule as every other relay endpoint).
 *     Public member ids are a hash of the code; codes are never shown to other phones.
 *   - Chats: one "dm-<a>-<b>" per pair of members, plus groups people make themselves ("g-<random>", like any chat
 *     app). No automatic whole-family chat (owner 12-18: one-on-one chats plus groups a person makes, no app-wide family chat). Groups are kept in KV as chatgroup:<id> = {id, name, members, by, at}.
 *   - Each chat is one Durable Object (ChatRoom) holding its waiting messages in order (seq 1, 2, 3 ...).
 *   - A message is deleted as soon as every other member's phone has confirmed it (ack); anything left after 30 days
 *     (owner chose 12-18) is deleted by a daily alarm. Voice notes live in the same object, in 1 MB pieces, and go
 *     with their message. No copy is kept: history lives on the phones.
 *   - New-message pushes go through Firebase Cloud Messaging when the FCM_SERVICE_ACCOUNT secret is set. A push holds
 *     only the chat id and number, never the text; the phone then fetches over HTTPS. Without the secret the relay
 *     still works and phones see messages when they sync (app open, live socket, or periodic check).
 *
 * Endpoints (all need an approved phone):
 *   GET  /v1/chat/me                       {me:{id,name}, members:[{id,name}], chats:[{id,kind,name,members}]}
 *   GET  /v1/chat/sync                     {chats:{<chat>: last seq}}
 *   GET  /v1/chat/messages?chat=&after=    {messages:[…], last, receipts:{<member>:{d,r}}}
 *   POST /v1/chat/send                     {chat, cid, kind:"text"|"voice", lang, text, tr:{en,mr}, voice?:{id,ms}} -> {seq, at}
 *   POST /v1/chat/ack                      {chat, delivered, read} -> {ok}
 *   POST /v1/chat/nudge                    {chat, seq} -> {sent, waiting:[ids]} (12-20, owner request: a notice when a
 *                                          message isn't delivered in reasonable time): the sender's phone asks
 *                                          once, after an hour on one tick; the relay pushes the wake-up again to the
 *                                          members who still haven't collected seq. Once per message.
 *   Receipts carry s = when that member's phone last checked in (GET /v1/chat/sync), to the nearest 10 minutes (test relay 12-20, build 15).
 *   POST /v1/chat/voice?chat=&ms=          body = audio bytes (<= 3 MB) -> {id}
 *   GET  /v1/chat/voice?chat=&id=          audio bytes
 *   POST /v1/chat/group                    {name, members:[ids]} -> the new group chat (maker is in it)
 *   POST /v1/chat/group/edit               {chat, name?, add?:[ids], remove?:[ids]} rename/add: any member; removing
 *                                          others: the group's maker; anyone can remove themselves (leave)
 *   PUT  /v1/chat/push-token               {token} (FCM registration token; "" removes it)
 *   PUT  /v1/chat/profile                  {lang:"en"|"mr"}: the language this person reads (mr100: a message whose
 *                                          readers all read the language it was written in isn't translated at all)
 *   POST /v1/chat/pushtest                 -> {sent, every_min, wait_min, misses}: a test push {t:"ping"} to the caller's own
 *                                          phone (Stay connected, 12-20, Gappa Test 17); the numbers tell the app how to judge it
 *   GET  /v1/chat/live?chat=               WebSocket: {"t":"new","chat","seq"} / {"t":"receipt",...} while the app is open;
 *                                          12-20 (build 16): also {"t":"call",...} rings (same fields as the ring push)
 *   Calls (mr115, owner 12-19: captioned video calls, one-to-one chats only; only while the var CALLS_ENABLED is 1):
 *   GET  /v1/chat/turn?chat=&call=         {iceServers:[...]} short-lived Cloudflare TURN credentials when the TURN_KEY_ID
 *                                          and TURN_KEY_TOKEN secrets exist, otherwise public STUN only. Only for an open
 *                                          call of that chat; the caller's first request opens the call record (A7)
 *   POST /v1/chat/call                     {chat, call, video, act:"ring"|"cancel"} wakes the other phone (push, 60 s)
 *   GET  /v1/chat/signal?chat=&call=       WebSocket: passes WebRTC set-up messages (offer/answer/ice/accept/decline/
 *                                          hangup/busy) between the two phones of one call. Only a short call record is
 *                                          kept (who called whom, when, ringing/live/ended; deleted after a day); the
 *                                          call's audio, video and captions go phone to phone (or via TURN), never here.
 * Admin: GET /admin/api/chats               per chat: waiting messages, oldest, size. Never any text.
 */
import { readBytes, readJson, TOO_BIG } from "./body.js";
import { DurableObject } from "cloudflare:workers";

export const KEEP_DAYS = 30;
const MAX_TEXT = 4000;            // characters, original
const MAX_TR = 8000;              // characters, each translation
const MAX_VOICE = 3 * 1024 * 1024;
const PAGE_BYTES = 1024 * 1024;   // mr113: most message bytes in one /v1/chat/messages answer
const MAX_JSON = 256 * 1024;      // mr113: largest JSON body a chat request may declare
const MAX_VOICE_MS = 5 * 60 * 1000;
const PIECE = 1024 * 1024;        // Durable Object values must stay under 2 MB
const LANGS = ["en", "mr"];
const HIDDEN = ["deploy-check"];  // relay-deploy's test person never appears as a family member
// owner 12-20: the test devices are seen only by the owner and by each
// other; relatives' chat lists don't show them. Override with the relay var TEST_DEVICES / TEST_VIEWERS (comma list).
const isTestDevice = (env, name) => {
  const n = String(name || "").toLowerCase();
  const list = String(env.TEST_DEVICES || "").toLowerCase().split(",").map((x) => x.trim()).filter(Boolean);
  return list.some((x) => n.startsWith(x));
};
const seesTestDevices = (env, me) => isTestDevice(env, me.name) ||
  String(env.TEST_VIEWERS || "").toLowerCase().split(",").map((x) => x.trim()).filter(Boolean)
    .some((x) => String(me.name || "").toLowerCase().startsWith(x));
const shownTo = (env, me, m) => seesTestDevices(env, me) || !isTestDevice(env, m.name);

const pad = (n) => String(n).padStart(12, "0");

export async function hash(s, n = 12) {
  const d = await crypto.subtle.digest("SHA-256", new TextEncoder().encode("gappa-chat:" + s));
  return [...new Uint8Array(d)].map((b) => b.toString(16).padStart(2, "0")).join("").slice(0, n);
}

// ------------------------------------------------------------------------------------------------ members

export const MEMBERS_ALL = "members:all";
let langCache = null, langCacheAt = 0;

async function listPeople(env) {
  const out = [];
  let cursor;
  do {
    const list = await env.RELAY.list({ prefix: "code:", cursor });
    for (const k of list.keys) {
      const code = k.name.slice(5);
      let p = {};
      try { p = JSON.parse((await env.RELAY.get(k.name)) || "{}"); } catch (e) { p = {}; }
      out.push({ id: "m" + (await hash(code)), name: String(p.name || "Family"), code, paused: !!p.paused });
    }
    cursor = list.list_complete ? undefined : list.cursor;
  } while (cursor);
  return out;
}
const sortPeople = (a) => a.sort((x, y) => x.name.localeCompare(y.name) || x.id.localeCompare(y.id));

/**
 * Everyone with a code, paused people included. mr113 (review M2): the list lives in the Ledger Durable Object (one
 * change at a time, read-your-writes); the KV value "members:all" only seeds it once. Cached 15 s per Worker instance.
 */
let rosterCache = null, rosterCacheAt = 0;
async function snapshot(env, fresh = false) {
  if (!fresh && rosterCache && Date.now() - rosterCacheAt < 15000) return rosterCache;
  const led = ledgerOf(env);
  let all = await led.rosterGet();
  if (!Array.isArray(all)) {
    try { all = JSON.parse((await env.RELAY.get(MEMBERS_ALL)) || "null"); } catch (e) { all = null; }
    if (!Array.isArray(all)) all = await listPeople(env);
    await led.rosterSet(sortPeople(all));
  }
  rosterCache = sortPeople(all.slice());
  rosterCacheAt = Date.now();
  return rosterCache;
}

/**
 * Call after anyone is added, approved, renamed, paused or deleted on the admin page: (code, person) or (code, null)
 * for a delete. The change is made inside the Ledger, so changes close together can't lose each other.
 */
export async function membersChanged(env, code, person) {
  await snapshot(env, true);   // makes sure the Ledger has been seeded
  const entry = person ? { id: "m" + (await hash(code)), name: String(person.name || "Family"), code, paused: !!person.paused } : null;
  const all = await ledgerOf(env).rosterChange(code, entry);
  rosterCache = all ? sortPeople(all.slice()) : null;
  rosterCacheAt = Date.now();
}

/**
 * Everyone on the admin page who isn't paused: [{id, name, code}]. rebuild (admin page only): list the codes again
 * and repair the Ledger's list if it has drifted. fresh: skip the 15 s cache (used when a request is refused).
 */
export async function members(env, rebuild = false, fresh = false) {
  let all = await snapshot(env, rebuild || fresh);
  if (rebuild) {
    const real = sortPeople(await listPeople(env));
    if (JSON.stringify(real) !== JSON.stringify(all)) { await ledgerOf(env).rosterSet(real); all = real; rosterCache = real; rosterCacheAt = Date.now(); }
  }
  return all.filter((m) => !m.paused && !HIDDEN.includes(m.name)).map((m) => ({ id: m.id, name: m.name, code: m.code }));
}

/** The family code behind an approved phone ("" when none): its own code, or the code its access request got. */
async function codeOf(env, who) {
  if (!who) return "";
  if (who.startsWith("rtf-")) return who;
  if (who.startsWith("d")) {
    try {
      const r = JSON.parse((await env.RELAY.get("req:" + who.slice(1))) || "{}");
      return r.status === "approved" && r.code ? r.code : "";
    } catch (e) {
      return "";
    }
  }
  return "";
}

const MAX_GROUP = 30;

// 12-18 (Cloudflare: KV daily operation limit 50% by 14:00 UTC): every chat sync listed "chatgroup:" (list = 1 of the free
// plan's 1,000 write/list/delete operations a day). All groups now live in ONE key, read with get and cached a minute
// per Worker instance; the old per-group keys stay as a backup and seed the index once if it is missing.
const GROUPS_KEY = "chatgroups:all";   // mr109: only seeds the Ledger once (see Ledger.groupsAll)
let groupCache = null, groupCacheAt = 0;
const ledgerOf = (env) => env.LEDGER.get(env.LEDGER.idFromName("ledger"));

/** Every group. The Ledger holds them (consistent, one edit at a time); a 10 s per-instance cache, refreshed on a miss. */
async function groups(env, fresh = false) {
  if (!fresh && groupCache && Date.now() - groupCacheAt < 10000) return groupCache;
  const led = ledgerOf(env);
  let out = await led.groupsAll();
  if (!out) {   // first run after the change: copy the KV index in, once
    let seed = [];
    try { seed = JSON.parse((await env.RELAY.get(GROUPS_KEY)) || "[]"); } catch (e) { seed = []; }
    await led.groupsSeed(Array.isArray(seed) ? seed : []);
    out = (await led.groupsAll()) || [];
  }
  groupCache = out;
  groupCacheAt = Date.now();
  return out;
}

async function groupById(env, id) {
  return (await groups(env)).find((g) => g.id === id) || (await groups(env, true)).find((g) => g.id === id) || null;
}

const groupView = (g, ids) => ({ id: g.id, kind: "group", name: g.name, members: g.members.filter((x) => ids.includes(x)), by: g.by });

/** Chats a member is in: a direct chat with everyone else, and the groups they belong to. */
async function chatsOf(env, me, all) {
  const ids = all.map((m) => m.id);
  const out = (await groups(env)).filter((g) => g.members.includes(me.id)).map((g) => groupView(g, ids));
  for (const m of all) {
    if (m.id === me.id || !shownTo(env, me, m)) continue;
    const pair = [me.id, m.id].sort();
    out.push({ id: `dm-${pair[0]}-${pair[1]}`, kind: "direct", name: m.name, members: pair });
  }
  return out;
}

/** Member ids of a chat, or null when it isn't a valid chat. */
async function chatMembers(env, chat, all) {
  if (/^g-[0-9a-f]{16}$/.test(chat || "")) {
    const g = await groupById(env, chat);
    if (!g) return null;
    const ids = all.map((m) => m.id);
    return g.members.filter((x) => ids.includes(x));
  }
  const m = /^dm-(m[0-9a-f]{12})-(m[0-9a-f]{12})$/.exec(chat || "");
  if (!m || m[1] >= m[2]) return null;
  const ids = all.map((x) => x.id);
  return ids.includes(m[1]) && ids.includes(m[2]) ? [m[1], m[2]] : null;
}

const roomOf = (env, chat) => env.CHAT.get(env.CHAT.idFromName(chat));

// ------------------------------------------------------------------------------------------------ Firebase push

let fcmToken = null, fcmTokenUntil = 0;

function b64url(bytes) {
  let s = "";
  for (const b of bytes) s += String.fromCharCode(b);
  return btoa(s).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

async function fcmAccess(sa) {
  if (fcmToken && Date.now() < fcmTokenUntil) return fcmToken;
  const now = Math.floor(Date.now() / 1000);
  const enc = (o) => b64url(new TextEncoder().encode(JSON.stringify(o)));
  const unsigned = enc({ alg: "RS256", typ: "JWT" }) + "." +
    enc({ iss: sa.client_email, scope: "https://www.googleapis.com/auth/firebase.messaging", aud: "https://oauth2.googleapis.com/token", iat: now, exp: now + 3600 });
  const pem = String(sa.private_key || "").replace(/-----[^-]+-----/g, "").replace(/\s+/g, "");
  const der = Uint8Array.from(atob(pem), (c) => c.charCodeAt(0));
  const key = await crypto.subtle.importKey("pkcs8", der, { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, ["sign"]);
  const sig = new Uint8Array(await crypto.subtle.sign("RSASSA-PKCS1-v1_5", key, new TextEncoder().encode(unsigned)));
  const r = await fetch("https://oauth2.googleapis.com/token", {
    method: "POST",
    headers: { "content-type": "application/x-www-form-urlencoded" },
    body: "grant_type=" + encodeURIComponent("urn:ietf:params:oauth:grant-type:jwt-bearer") + "&assertion=" + unsigned + "." + b64url(sig),
  });
  if (!r.ok) throw new Error("FCM sign-in " + r.status + " " + (await r.text()).slice(0, 120));
  const j = await r.json();
  fcmToken = j.access_token;
  fcmTokenUntil = Date.now() + (Math.max(60, (j.expires_in || 3600) - 300)) * 1000;
  return fcmToken;
}

const CALL_ID = /^[A-Za-z0-9_-]{8,64}$/;
const SIGNAL_TYPES = ["offer", "answer", "ice", "accept", "decline", "hangup", "busy", "ping", "cap"];   // mr115: "cap" = a caption sent this way too (owner 12-19: text gets through when video is choppy)
const MAX_SIGNAL = 64 * 1024;     // one WebRTC description is a few KB
const MAX_SIGNALS = 8000;         // per phone per call (ICE candidates are many but not that many)
// Calls release review A7 (12-20, the owner): every call has a short-lived record in its chat's room. Only the two people of the
// one-to-one chat can join, one socket each (a reconnect replaces the old one); a call that isn't answered is gone
// after CALL_RING_MS, a live one after CALL_MAX_MS; one call at a time per chat; a person can start at most
// CALL_STARTS per CALL_STARTS_MS in a chat. TURN credentials are only handed out for such a call.
const CALL_RING_MS = 90 * 1000, CALL_MAX_MS = 4 * 3600 * 1000;
const RERING_MS = 50 * 1000;      // mr120: a reconnecting phone is rung again only while the caller is surely still waiting
const CALL_STARTS = 10, CALL_STARTS_MS = 10 * 60 * 1000;
const LIVE_MAX_MS = 60 * 60 * 1000;   // mr121 (review M5): a chat connection re-checks access at least hourly
const CALL_JOINS = 40;            // sockets one person may open for one call (reconnects after Wi-Fi blips)
const MAX_CAP = 4 * 1024;         // one caption message
const CAPS_PER_MIN = 120;
const CALL_GRACE_MS = 30 * 1000;  // review M1: a call with nobody on its line stops blocking the chat after this
const PUBLIC_STUN = [{ urls: ["stun:stun.cloudflare.com:3478", "stun:stun.l.google.com:19302"] }];

/** mr115: ICE servers for a call. Cloudflare TURN (free up to 1,000 GB a month) when its key is set, else STUN only. */
export async function iceServers(env, who) {
  if (!env.TURN_KEY_ID || !env.TURN_KEY_TOKEN) return { iceServers: PUBLIC_STUN, turn: false };
  try {
    const r = await fetch(`https://rtc.live.cloudflare.com/v1/turn/keys/${env.TURN_KEY_ID}/credentials/generate-ice-servers`, {
      method: "POST",
      headers: { authorization: "Bearer " + env.TURN_KEY_TOKEN, "content-type": "application/json" },
      body: JSON.stringify({ ttl: 4 * 3600, customIdentifier: String(who).slice(0, 32) }),
    });
    if (!r.ok) throw new Error("TURN " + r.status);
    const j = await r.json();
    if (!Array.isArray(j.iceServers) || !j.iceServers.length) throw new Error("TURN empty");
    return { iceServers: j.iceServers, turn: true };
  } catch (e) {
    console.log("turn credentials failed: " + String(e && e.message));
    return { iceServers: PUBLIC_STUN, turn: false };
  }
}

/** The same small message over a person's open chat connections (phones that don't get Google's pushes). */
export async function liveToMember(env, member, o) {
  let n = 0;
  for (const m of await members(env)) {
    if (m.id === member) continue;
    try { n += await roomOf(env, "dm-" + [m.id, member].sort().join("-")).liveTo(member, o); } catch (e) { /* next one */ }
  }
  return n;
}

/** Wake each recipient's phone. Data-only, high priority; holds no message text. Never throws. */
export async function push(env, recipients, data) {
  const res = await pushOnce(env, recipients, data);
  // 12-18 (first real test: no wake-ups arrived, and nothing showed why): keep the last attempt's outcome for the
  // admin page and the deploy check. Counts and Google's error text only; never tokens or message text.
  try {
    // 12-18: in the Ledger, not KV (this ran on every message; KV allows 1,000 writes a day on the free plan)
    await env.LEDGER.get(env.LEDGER.idFromName("ledger")).setNote("chatpush:last", { at: new Date().toISOString(), ...res });
  } catch (e) {}
  return res;
}

async function pushOnce(env, recipients, data) {
  if (!env.FCM_SERVICE_ACCOUNT) return { sent: 0, reason: "no FCM_SERVICE_ACCOUNT" };
  let sent = 0, withToken = 0;
  const errors = [];
  try {
    const sa = JSON.parse(env.FCM_SERVICE_ACCOUNT);
    const access = await fcmAccess(sa);
    for (const id of recipients) {
      const token = await env.RELAY.get("fcm:" + id);
      if (!token) continue;
      withToken++;
      const r = await fetch(`https://fcm.googleapis.com/v1/projects/${sa.project_id}/messages:send`, {
        method: "POST",
        headers: { authorization: "Bearer " + access, "content-type": "application/json" },
        body: JSON.stringify({
          message: {
            token,
            data: Object.fromEntries(Object.entries(data).map(([k, v]) => [k, String(v)])),
            // 12-18: FCM refuses a ttl over 4 weeks (400 INVALID_ARGUMENT)
            // mr115: a ring is worthless after a minute and must not collapse into (or be replaced by) a chat wake-up
            android: data.t === "help" || data.t === "helpask"
              ? { priority: "HIGH", ttl: "86400s", collapse_key: data.t }
              : data.t === "ping"
              ? { priority: "HIGH", ttl: "600s", collapse_key: "ping" }
              : data.t === "call"
              ? { priority: "HIGH", ttl: "60s", collapse_key: "call-" + data.chat }
              : { priority: "HIGH", ttl: Math.min(KEEP_DAYS * 86400, 28 * 86400) + "s", collapse_key: "chat-" + data.chat },
          },
        }),
      });
      if (r.ok) sent++;
      else {
        const t = await r.text();
        errors.push(r.status + " " + t.replace(/\s+/g, " ").slice(0, 200));
        // UNREGISTERED / INVALID_ARGUMENT: the app was removed or the token is stale; the phone sends a new one on open
        if ((r.status === 404 || r.status === 400) && /UNREGISTERED|registration token/i.test(t)) await env.RELAY.delete("fcm:" + id);
      }
    }
  } catch (e) {
    console.log("chat push failed: " + String(e && e.message));   // never message text
    return { recipients: recipients.length, with_token: withToken, sent, reason: String(e && e.message).slice(0, 300) };
  }
  return { recipients: recipients.length, with_token: withToken, sent, errors };
}

// ------------------------------------------------------------------------------------------------ endpoints

export async function chat(request, env, ctx, path, { json, apiError, approvedPhone, ledger }) {
  const who = await approvedPhone(request, env);
  if (!who) return apiError(401, "authentication_error", "Not approved.");
  const code = await codeOf(env, who);
  const all = await members(env);
  const me = all.find((m) => m.code === code);
  if (!me) return apiError(403, "permission_error", "This phone isn't linked to a family member on the admin page.");

  const url = new URL(request.url);
  const q = (k) => url.searchParams.get(k) || "";
  const langs = {};
  if (!langCache || Date.now() - langCacheAt > 60000) {   // 12-18: one read per person per minute, not per request
    const l = {};
    await Promise.all(all.map(async (m) => { l[m.id] = (await env.RELAY.get("chatlang:" + m.id)) || ""; }));
    langCache = l;
    langCacheAt = Date.now();
  }
  Object.assign(langs, langCache);
  const pub = (m) => ({ id: m.id, name: m.name, lang: langs[m.id] || "" });
  const heavy = path === "/v1/chat/send" || path === "/v1/chat/voice";
  if (!(await ledger.allow((heavy ? "cs:" : "cr:") + me.id, heavy ? 60 : 600, 60)))
    return apiError(429, "rate_limit_error", "Too many chat requests. Wait a moment.");

  if (path === "/v1/chat/me" && request.method === "GET")
    return json({ me: pub(me), members: all.filter((m) => m.id !== me.id && shownTo(env, me, m)).map(pub), chats: await chatsOf(env, me, all), keep_days: KEEP_DAYS });

  if (path === "/v1/chat/sync" && request.method === "GET") {
    const out = {};
    // 12-20: also notes when this person's phone last checked in (shown to a sender whose message waits)
    await Promise.all((await chatsOf(env, me, all)).map(async (c) => { out[c.id] = await roomOf(env, c.id).lastFor(me.id); }));
    return json({ chats: out });
  }

  if (path === "/v1/chat/profile" && request.method === "PUT") {
    const b = await readJson(request, MAX_JSON, null);
    if (b === TOO_BIG) return apiError(413, "invalid_request_error", "Request too large.");
    if (!b || typeof b !== "object" || Array.isArray(b)) return apiError(400, "invalid_request_error", "Bad JSON.");
    if (!LANGS.includes(b.lang)) return apiError(400, "invalid_request_error", "Bad language.");
    if (langs[me.id] !== b.lang) await env.RELAY.put("chatlang:" + me.id, b.lang);
    if (langCache) langCache[me.id] = b.lang;
    return json({ ok: true });
  }

  if (path === "/v1/chat/push-token" && request.method === "PUT") {
    const b = await readJson(request, MAX_JSON, null);
    if (b === TOO_BIG) return apiError(413, "invalid_request_error", "Request too large.");
    if (!b || typeof b !== "object" || Array.isArray(b)) return apiError(400, "invalid_request_error", "Bad JSON.");
    const t = String(b.token || "").trim();
    if (!t) { await env.RELAY.delete("fcm:" + me.id); return json({ ok: true, push: false }); }
    if (!/^[A-Za-z0-9_:.-]{20,4096}$/.test(t)) return apiError(400, "invalid_request_error", "Bad push token.");
    await env.RELAY.put("fcm:" + me.id, t);
    return json({ ok: true, push: !!env.FCM_SERVICE_ACCOUNT });
  }


  // 12-20 (owner request): the phone checks that Google push
  // reaches it by asking for a test push to itself. If tests keep missing, the app keeps its own connection open
  // (Stay connected). The timings come from here so they can change without an app update (vars PUSH_TEST_*).
  if (path === "/v1/chat/pushtest" && request.method === "POST") {
    // mr117 review M4: the phone's own probe id comes back in the push, so a late push can't be taken for a newer test;
    // no_token tells "this phone has no push token here" apart from a passing FCM error (not the phone's fault)
    // (own body parse: the shared `body` below is declared later; using it here threw -> HTTP 500, 12-20 18:39)
    const pb = await readJson(request, MAX_JSON, null);
    if (pb === TOO_BIG) return apiError(413, "invalid_request_error", "Request too large.");
    if (!pb || typeof pb !== "object" || Array.isArray(pb)) return apiError(400, "invalid_request_error", "Bad JSON.");
    const n = String((pb && pb.n) || "").replace(/[^0-9]/g, "").slice(0, 20);
    const res = (await push(env, [me.id], { t: "ping", chat: "ping", n })) || {};
    const num = (v, d, lo, hi) => { const n = parseInt(v); return Number.isFinite(n) ? Math.max(lo, Math.min(hi, n)) : d; };
    return json({
      ok: true, sent: res.sent || 0, no_token: res.with_token === 0,
      every_min: num(env.PUSH_TEST_EVERY_MIN, 360, 15, 7 * 1440),
      wait_min: num(env.PUSH_TEST_WAIT_MIN, 5, 1, 60),
      misses: num(env.PUSH_TEST_MISSES, 2, 1, 10),
    });
  }

  // ChatGPT build-12 review B5: calls have their own switch on the relay (var CALLS_ENABLED=1), so the live relay can
  // carry this code with calls off, and calls can be switched off again without touching chat
  if ((path === "/v1/chat/turn" || path === "/v1/chat/call" || path === "/v1/chat/signal") && env.CALLS_ENABLED !== "1")
    return apiError(403, "permission_error", "Calls are switched off for now.");
  // TEMPORARY (Gappa Test build 11 and older ask for TURN without a call): remove before calls go to the live relay
  if (path === "/v1/chat/turn" && request.method === "GET" && !q("chat") && env.LEGACY_TURN === "1") return json(await iceServers(env, me.id));

  if (path === "/v1/chat/group" && request.method === "POST") {
    const b = await readJson(request, MAX_JSON, null);
    if (b === TOO_BIG) return apiError(413, "invalid_request_error", "Request too large.");
    if (!b || typeof b !== "object" || Array.isArray(b)) return apiError(400, "invalid_request_error", "Bad JSON.");
    const name = String(b.name || "").replace(/[\u0000-\u001f<>]/g, "").trim().slice(0, 40);
    if (!name) return apiError(400, "invalid_request_error", "Group name needed.");
    const ids = all.map((m) => m.id);
    const add = [...new Set((Array.isArray(b.members) ? b.members : []).map(String))].filter((x) => x !== me.id);
    if (!add.length || add.some((x) => !ids.includes(x))) return apiError(400, "invalid_request_error", "Pick people for the group.");
    if (add.length + 1 > MAX_GROUP) return apiError(400, "invalid_request_error", "Too many people.");
    const id = "g-" + [...crypto.getRandomValues(new Uint8Array(8))].map((x) => x.toString(16).padStart(2, "0")).join("");
    const g = { id, name, members: [me.id, ...add], by: me.id, at: new Date().toISOString() };
    await groups(env);   // seeds the Ledger on the very first call
    const r = await ledgerOf(env).groupCreate(g, 50);
    if (r.error) return apiError(...r.error);
    groupCache = null;
    return json(groupView(g, ids), 201);
  }

  if (path === "/v1/chat/group/edit" && request.method === "POST") {
    const b = await readJson(request, MAX_JSON, null);
    if (b === TOO_BIG) return apiError(413, "invalid_request_error", "Request too large.");
    if (!b || typeof b !== "object" || Array.isArray(b)) return apiError(400, "invalid_request_error", "Bad JSON.");
    const id = String(b.chat || "");
    if (!/^g-[0-9a-f]{16}$/.test(id)) return apiError(404, "not_found_error", "No such group.");
    const ids = all.map((m) => m.id);
    await groups(env);
    const r = await ledgerOf(env).groupEdit(id, me.id, { name: b.name, add: b.add, remove: b.remove }, ids, MAX_GROUP);
    if (r.error) return apiError(...r.error);
    groupCache = null;
    // people added now don't get messages sent before they joined (ChatRoom keeps who each message was for)
    // mr121 (review M5): someone removed (or the group gone) loses the group's open connections now, not at their next reconnect
    try { await roomOf(env, id).kickExcept(r.deleted ? [] : r.group.members); } catch (e) {}
    if (r.deleted) return json({ id, deleted: true });
    return json(groupView(r.group, ids));
  }

  // everything below is about one chat the phone's person must be in
  let chatId = q("chat");
  let body = null;
  if (request.method === "POST" && path !== "/v1/chat/voice") {
    if (parseInt(request.headers.get("content-length") || "0") > MAX_JSON) return apiError(413, "invalid_request_error", "Request too large.");
    body = await readJson(request, MAX_JSON, null);
    if (body === TOO_BIG) return apiError(413, "invalid_request_error", "Request too large.");
    if (!body || typeof body !== "object") return apiError(400, "invalid_request_error", "Bad JSON.");
    chatId = String(body.chat || "");
  }
  const ids = await chatMembers(env, chatId, all);
  if (!ids || !ids.includes(me.id)) return apiError(404, "not_found_error", "No such chat.");
  const room = roomOf(env, chatId);

  if (path === "/v1/chat/messages" && request.method === "GET") {
    const after = Math.max(0, parseInt(q("after") || "0") || 0);
    return json(await room.list(after, 200, ids, me.id));
  }

  if (path === "/v1/chat/send" && request.method === "POST") {
    const kind = body.kind === "voice" ? "voice" : "text";
    const cid = String(body.cid || "");
    if (!/^[A-Za-z0-9_-]{8,64}$/.test(cid)) return apiError(400, "invalid_request_error", "Bad message id.");
    const lang = LANGS.includes(body.lang) ? body.lang : "";
    if (!lang) return apiError(400, "invalid_request_error", "Bad language.");
    const text = String(body.text || "");
    if (text.length > MAX_TEXT || (!text.trim() && kind === "text")) return apiError(400, "invalid_request_error", "Message empty or too long.");
    const tr = {};
    for (const l of LANGS) {
      if (body.tr && typeof body.tr[l] === "string") {
        if (body.tr[l].length > MAX_TR) return apiError(400, "invalid_request_error", "Translation too long.");
        tr[l] = body.tr[l];
      }
    }
    let voice = null;
    if (kind === "voice") {
      const vid = String((body.voice && body.voice.id) || "");
      if (!(await room.hasVoice(vid, me.id))) return apiError(400, "invalid_request_error", "Upload the voice note first.");
      voice = { id: vid, ms: Math.max(0, Math.min(MAX_VOICE_MS, Number(body.voice.ms) || 0)) };
    }
    const r = await room.send({ cid, from: me.id, to: ids, kind, lang, text, tr, voice, via: String(body.via || "").slice(0, 20) });
    if (!r.dup) ctx.waitUntil(push(env, ids.filter((x) => x !== me.id), { t: "chat", chat: chatId, seq: r.seq }));
    return json(r);
  }

  if (path === "/v1/chat/ack" && request.method === "POST") {
    const d = Math.max(0, parseInt(body.delivered) || 0), rd = Math.max(0, parseInt(body.read) || 0);
    return json(await room.ack(me.id, d, Math.min(rd, d), ids));
  }

  if (path === "/v1/chat/nudge" && request.method === "POST") {
    const seq = Math.max(0, parseInt(body.seq) || 0);
    const r = await room.nudge(me.id, seq, ids);
    if (r.error) return apiError(...r.error);
    if (r.waiting.length) ctx.waitUntil(push(env, r.waiting, { t: "chat", chat: chatId, seq }));
    return json({ ok: true, sent: r.waiting.length, waiting: r.waiting, again: !!r.again });
  }

  if (path === "/v1/chat/voice" && request.method === "POST") {
    const len = parseInt(request.headers.get("content-length") || "0");
    if (len > MAX_VOICE) return apiError(413, "invalid_request_error", "Voice note too long.");
    const mime = String(request.headers.get("content-type") || "").split(";")[0].trim();
    if (!/^audio\/[a-z0-9.+-]{1,30}$/.test(mime)) return apiError(400, "invalid_request_error", "Not audio.");
    const bytes = await readBytes(request, MAX_VOICE);
    if (bytes === null) return apiError(413, "invalid_request_error", "Voice note too long.");
    if (!bytes.length || bytes.length > MAX_VOICE) return apiError(413, "invalid_request_error", "Voice note empty or too long.");
    return json(await room.putVoice(me.id, mime, bytes), 201);
  }

  if (path === "/v1/chat/voice" && request.method === "GET") {
    const v = await room.getVoice(q("id"), me.id);
    if (!v) return apiError(404, "not_found_error", "Voice note gone.");
    return new Response(v.bytes, { headers: { "content-type": v.mime, "cache-control": "no-store" } });
  }

  if (path === "/v1/chat/live" && request.method === "GET") {
    if ((request.headers.get("upgrade") || "").toLowerCase() !== "websocket") return apiError(426, "invalid_request_error", "WebSocket only.");
    const h = new Headers(request.headers);
    h.set("x-chat-member", me.id);
    return room.fetch(new Request("https://room/live", { headers: h }));
  }

  if (path === "/v1/chat/turn" && request.method === "GET") {
    // review A7: TURN only for a real call of this chat (the caller's first request opens the call record)
    if (ids.length !== 2) return apiError(400, "invalid_request_error", "Calls are one-to-one only.");
    const call = q("call");
    if (!CALL_ID.test(call)) return apiError(400, "invalid_request_error", "Bad call id.");
    const r = await room.callJoin(call, me.id, ids.find((x) => x !== me.id));
    if (r.error) return apiError(...r.error);
    return json(await iceServers(env, me.id));
  }

  if (path === "/v1/chat/call" && request.method === "POST") {
    if (ids.length !== 2) return apiError(400, "invalid_request_error", "Calls are one-to-one only.");
    const call = String(body.call || "");
    if (!CALL_ID.test(call)) return apiError(400, "invalid_request_error", "Bad call id.");
    const act = body.act === "cancel" ? "cancel" : body.act === "end" ? "end" : "ring";
    const peer = ids.find((x) => x !== me.id);
    // review A7: ringing needs a call record started by this person; cancelling (or any end) closes it
    const r = act === "ring" ? await room.callJoin(call, me.id, peer, true) : await room.callEnd(call, me.id, peer);
    if (r.error) return apiError(...r.error);
    if (act === "end") {
      // ChatGPT build-12 review A3: every way a call ends tells the relay; safe to repeat.
      // mr117 review M1 (12-20, seen live: the owner hung up while ringing, "end" won the race with "cancel", the cancel
      // was then skipped and the other phone kept ringing): whichever arrives first, a caller ending a call that was
      // still ringing tells the other phone, exactly once (the record is "ended" after this).
      if (!(r.wasRinging && r.by === me.id)) return json({ ok: true });
    }
    // ChatGPT build-12 review A4: one ring push per call; a cancel only for a call that was really ringing
    if (act === "ring" && r.rec && r.rec.rung) return json({ ok: true, sent: r.rec.rungSent || 0, again: true });
    if (act === "cancel" && !r.wasRinging) return json({ ok: true, sent: 0 });
    const wire = act === "end" ? "cancel" : act;
    // "from" is a reserved FCM data key (Google refuses the whole message): the caller goes as "caller" (Gappa Test 12-19: no ring)
    const ringMsg = { t: "call", chat: chatId, call, caller: me.id, name: me.name, video: body.video ? "1" : "0", act: wire };
    // 12-20 (the owner, Fire tablets: Google push can't reach apps there): the ring also goes over the other phone's open
    // chat connection (/v1/chat/live) while Gappa is on its screen, so a phone without working push still rings
    const live = await room.liveTo(peer, ringMsg);
    const res = (await push(env, [peer], ringMsg)) || {};
    if (act === "ring") await room.callRung(call, (res.sent || 0) + live, ringMsg);
    return json({ ok: true, sent: res.sent || 0, live });
  }

  if (path === "/v1/chat/signal" && request.method === "GET") {
    if (ids.length !== 2) return apiError(400, "invalid_request_error", "Calls are one-to-one only.");
    if ((request.headers.get("upgrade") || "").toLowerCase() !== "websocket") return apiError(426, "invalid_request_error", "WebSocket only.");
    const call = q("call");
    if (!CALL_ID.test(call)) return apiError(400, "invalid_request_error", "Bad call id.");
    // review A7: joining needs an open call of this chat (the caller's first step opens it: TURN, ring or this)
    const r = await room.callJoin(call, me.id, ids.find((x) => x !== me.id));
    if (r.error) return apiError(...r.error);
    const h = new Headers(request.headers);
    h.set("x-chat-member", me.id);
    h.set("x-call-id", call);
    return room.fetch(new Request("https://room/signal", { headers: h }));
  }

  return apiError(404, "not_found_error", "Not found.");
}

/** Admin page: what is waiting on the relay, per chat. No message text, no codes. */
export async function chatAdmin(env) {
  const all = await members(env, true);
  const rows = [];
  const names = Object.fromEntries(all.map((m) => [m.id, m.name]));
  const seen = new Set();
  for (const m of all) {
    for (const c of await chatsOf(env, m, all)) {
      if (seen.has(c.id)) continue;
      seen.add(c.id);
      const s = await roomOf(env, c.id).stats();
      if (!s.last) continue;   // never used
      rows.push({ chat: c.id, name: c.kind === "group" ? c.name + " (group)" : c.members.map((x) => names[x] || x).join(" + "), ...s });
    }
  }
  const push = [];
  for (const m of all) if (await env.RELAY.get("fcm:" + m.id)) push.push(m.name);
  let lastPush = null;
  try { lastPush = await env.LEDGER.get(env.LEDGER.idFromName("ledger")).getNote("chatpush:last"); } catch (e) {}
  return { keep_days: KEEP_DAYS, push_configured: !!env.FCM_SERVICE_ACCOUNT, phones_with_push: push, last_push: lastPush, chats: rows };
}

// ------------------------------------------------------------------------------------------------ one chat

/*
 * Storage: "seq" = last number given; m:<seq> = message; c:<sender>:<cid> = seq (a resend after a lost answer isn't doubled);
 * rc:<member> = {d, r} highest delivered / read; vm:<id> = voice info; vp:<id>:<n> = voice piece.
 */
export class ChatRoom extends DurableObject {
  async _alarmSoon() {
    if ((await this.ctx.storage.getAlarm()) === null) await this.ctx.storage.setAlarm(Date.now() + 86400 * 1000);
  }

  async last() {
    return (await this.ctx.storage.get("seq")) || 0;
  }

  /** 12-20: last() for a phone checking in; keeps ls:<member> (at most one write per 10 minutes). */
  async lastFor(member) {
    const now = Date.now();
    const was = (await this.ctx.storage.get("ls:" + member)) || 0;
    if (now - was > 10 * 60 * 1000) await this.ctx.storage.put("ls:" + member, now);
    return this.last();
  }

  /**
   * 12-20: the sender's late-message check. Returns the members (not the sender) the message seq was for who
   * haven't collected it. Repeats get {again:true} and no one to push (one extra push per message).
   */
  async nudge(member, seq, memberIds) {
    const m = await this.ctx.storage.get("m:" + pad(seq));
    if (!m) return { waiting: [] };   // already delivered everywhere (deleted) or never existed
    if (m.from !== member) return { error: [403, "permission_error", "Only the sender can do that."] };
    // mr117 review S2: only for a message that has really waited (the app asks after an hour)
    if (Date.now() - Date.parse(m.at) < 50 * 60 * 1000) return { error: [409, "invalid_request_error", "Too soon."] };
    const rc = await this._receipts(memberIds);
    const forWhom = Array.isArray(m.to) ? m.to.filter((id) => memberIds.includes(id)) : memberIds;
    const waiting = forWhom.filter((id) => id !== member && (rc[id] ? rc[id].d : 0) < seq);
    if (m.nudged) return { waiting: [], again: true };
    m.nudged = Date.now();
    await this.ctx.storage.put("m:" + pad(seq), m);
    return { waiting };
  }

  async send(msg) {
    const ck = "c:" + msg.from + ":" + msg.cid;   // per sender: one phone can't collide with another's ids
    const dup = await this.ctx.storage.get(ck);
    if (dup) return { seq: dup.seq, at: dup.at, dup: true };
    const seq = ((await this.ctx.storage.get("seq")) || 0) + 1;
    const at = new Date().toISOString();
    const m = { seq, at, ...msg };
    await this.ctx.storage.put({ seq, ["m:" + pad(seq)]: m, [ck]: { seq, at, t: Date.now() } });
    if (msg.voice) {
      const vm = await this.ctx.storage.get("vm:" + msg.voice.id);
      if (vm) { vm.seq = seq; await this.ctx.storage.put("vm:" + msg.voice.id, vm); }
    }
    // mr109 review (critical): the sender's receipts are NOT moved here. They used to be set to this seq, which also
    // marked earlier messages from others as delivered to the sender before their phone had fetched them, so the relay
    // could delete them unseen. The sender's own messages never wait for the sender anyway (_cleanDelivered).
    this._broadcast({ t: "new", seq });
    await this._alarmSoon();
    return { seq, at };
  }

  /** Messages after `after` that `member` may read: sent while they were in the chat (m.to), or their own. */
  async list(after, limit, memberIds, member) {
    const msgs = [];
    let bytes = 0, more = false;
    let start = "m:" + pad(after + 1);
    // skips messages from before a person joined a group; keeps paging so a run of those can't hide later ones
    for (let round = 0; round < 50 && msgs.length < limit; round++) {
      const page = await this.ctx.storage.list({ prefix: "m:", start, limit: 500 });
      if (!page.size) break;
      let lastKey = "";
      for (const [k, m] of page) {
        lastKey = k;
        if (!member || !Array.isArray(m.to) || m.to.includes(member) || m.from === member) {
          // mr113 review (M1): a page is at most ~1 MB. 200 long messages with both translations came to 12 MB, over
          // the phone's 8 MB reply cap, and the phone asked for the same page for ever.
          const size = JSON.stringify(m).length * 3;   // worst case bytes
          if (msgs.length && bytes + size > PAGE_BYTES) { more = true; break; }
          bytes += size;
          msgs.push(m);
        }
        if (msgs.length >= limit) { more = true; break; }
      }
      if (more || page.size < 500) break;
      start = lastKey + "\u0000";
    }
    const last = await this.last();
    if (more && msgs.length && msgs[msgs.length - 1].seq >= last) more = false;
    return { messages: msgs, last, more, receipts: await this._receipts(memberIds) };
  }

  async _receipts(memberIds) {
    const out = {};
    for (const id of memberIds) {
      const r = (await this.ctx.storage.get("rc:" + id)) || { d: 0, r: 0 };
      const s = await this.ctx.storage.get("ls:" + id);   // 12-20: last check-in (new key; absent before)
      out[id] = s ? { d: r.d, r: r.r, s } : r;
    }
    return out;
  }

  async ack(member, d, r, memberIds) {
    const top = await this.last();
    const old = (await this.ctx.storage.get("rc:" + member)) || { d: 0, r: 0 };
    const now = { d: Math.min(top, Math.max(old.d, d)), r: Math.min(top, Math.max(old.r, r)) };
    if (now.d !== old.d || now.r !== old.r) {
      await this.ctx.storage.put("rc:" + member, now);
      this._broadcast({ t: "receipt", member, d: now.d, r: now.r });
    }
    const removed = await this._cleanDelivered(memberIds);
    return { ok: true, removed };
  }

  /** Delete every message all of its recipients have confirmed (the sender doesn't need its own copy back). */
  async _cleanDelivered(memberIds) {
    const rc = await this._receipts(memberIds);
    let removed = 0;
    for (const [k, m] of await this.ctx.storage.list({ prefix: "m:", limit: 500 })) {
      // who it was for when sent (people added later don't hold it up; people who left don't either)
      const forWhom = Array.isArray(m.to) ? m.to.filter((id) => memberIds.includes(id)) : memberIds;
      const waiting = forWhom.filter((id) => id !== m.from && (rc[id] ? rc[id].d : 0) < m.seq);
      if (waiting.length) break;   // keep order simple: stop at the first message someone still needs
      await this._drop(k, m);
      removed++;
    }
    return removed;
  }

  async _drop(key, m) {
    await this.ctx.storage.delete(key);
    if (m.voice) await this._dropVoice(m.voice.id);
  }

  async _dropVoice(id) {
    const vm = await this.ctx.storage.get("vm:" + id);
    if (!vm) return;
    const keys = ["vm:" + id];
    for (let i = 0; i < vm.pieces; i++) keys.push(`vp:${id}:${i}`);
    await this.ctx.storage.delete(keys);
  }

  async putVoice(from, mime, bytes) {
    const id = "v" + crypto.randomUUID().replace(/-/g, "");
    const pieces = Math.ceil(bytes.length / PIECE);
    const put = { ["vm:" + id]: { from, mime, size: bytes.length, pieces, at: Date.now(), seq: 0 } };
    for (let i = 0; i < pieces; i++) put[`vp:${id}:${i}`] = bytes.slice(i * PIECE, (i + 1) * PIECE);
    await this.ctx.storage.put(put);
    await this._alarmSoon();
    return { id, size: bytes.length };
  }

  async hasVoice(id, from) {
    if (!/^v[0-9a-f]{32}$/.test(id || "")) return false;
    const vm = await this.ctx.storage.get("vm:" + id);
    return !!(vm && vm.from === from);
  }

  async getVoice(id, member) {
    if (!/^v[0-9a-f]{32}$/.test(id || "")) return null;
    const vm = await this.ctx.storage.get("vm:" + id);
    if (!vm) return null;
    // mr113 review: only the people the message was sent to (someone added to the group later can't fetch it by id)
    if (member && vm.from !== member) {
      const m = vm.seq ? await this.ctx.storage.get("m:" + pad(vm.seq)) : null;
      if (!m || (Array.isArray(m.to) && !m.to.includes(member))) return null;
    }
    const out = new Uint8Array(vm.size);
    let off = 0;
    for (let i = 0; i < vm.pieces; i++) {
      const p = await this.ctx.storage.get(`vp:${id}:${i}`);
      if (!p) return null;
      out.set(p, off);
      off += p.length;
    }
    return { mime: vm.mime, bytes: out };
  }

  /** Daily: messages and voice notes older than 30 days, voice uploads never sent (1 day), old resend markers. */
  async alarm() {
    const cutoff = Date.now() - KEEP_DAYS * 86400 * 1000;
    for (const [k, m] of await this.ctx.storage.list({ prefix: "m:" })) {
      if (Date.parse(m.at) < cutoff) await this._drop(k, m);
    }
    for (const [k, vm] of await this.ctx.storage.list({ prefix: "vm:" })) {
      if ((vm.seq === 0 && vm.at < Date.now() - 86400 * 1000) || vm.at < cutoff) await this._dropVoice(k.slice(3));
    }
    // review A7: call records go a day after they started (they hold only who, when and the state)
    const oldCalls = [];
    for (const [k, c] of await this.ctx.storage.list({ prefix: "call:" })) if (c.at < Date.now() - 86400 * 1000) oldCalls.push(k);
    for (let i = 0; i < oldCalls.length; i += 128) await this.ctx.storage.delete(oldCalls.slice(i, i + 128));
    const oldC = [];
    for (const [k, c] of await this.ctx.storage.list({ prefix: "c:" })) if (c.t < cutoff) oldC.push(k);
    for (let i = 0; i < oldC.length; i += 128) await this.ctx.storage.delete(oldC.slice(i, i + 128));
    const left = (await this.ctx.storage.list({ prefix: "m:", limit: 1 })).size + (await this.ctx.storage.list({ prefix: "vm:", limit: 1 })).size
      + (await this.ctx.storage.list({ prefix: "call:", limit: 1 })).size;
    if (left) await this.ctx.storage.setAlarm(Date.now() + 86400 * 1000);
  }

  async stats() {
    let waiting = 0, oldest = "", bytes = 0, voice = 0;
    for (const [, m] of await this.ctx.storage.list({ prefix: "m:" })) {
      waiting++;
      if (!oldest) oldest = m.at;
      bytes += (m.text || "").length + Object.values(m.tr || {}).join("").length;
    }
    for (const [, vm] of await this.ctx.storage.list({ prefix: "vm:" })) { voice++; bytes += vm.size; }
    return { last: await this.last(), waiting, oldest, voice_notes: voice, bytes };
  }

  // ---------------------------------------------------------------- calls (release review A7)

  _callLive(rec, now) {
    if (!rec || rec.state === "ended") return false;
    return rec.state === "live" ? now - rec.liveAt < CALL_MAX_MS : now - rec.at < CALL_RING_MS;
  }

  /** Review M1 (12-20): a call that still holds its chat: open, and a phone is on its line (or was, moments ago).
   *  A call whose phones all vanished without hanging up (app killed, phone off) stops blocking new calls. */
  _callHolds(call, rec, now) {
    if (!this._callLive(rec, now)) return false;
    if (this.ctx.getWebSockets("sig:" + call).some((w) => { const a = w.deserializeAttachment(); return a && !a.replaced && !a.gone; })) return true;
    return now - (rec.lastSock || rec.at) < CALL_GRACE_MS;
  }

  /** Open (first request from the caller) or check a call. mustBeCaller: only the person who started it (ringing). */
  async callJoin(call, me, peer, mustBeCaller = false) {
    const now = Date.now();
    let rec = await this.ctx.storage.get("call:" + call);
    if (rec) {
      if (rec.by !== me && rec.peer !== me) return { error: [403, "permission_error", "Not your call."] };
      if (mustBeCaller && rec.by !== me) return { error: [403, "permission_error", "Not your call."] };
      if (!this._callLive(rec, now)) return { error: [410, "invalid_request_error", "That call has ended."] };
      return { ok: true, rec };
    }
    if (!peer) return { error: [400, "invalid_request_error", "Calls are one-to-one only."] };
    // one call at a time in a chat
    for (const [k, c] of await this.ctx.storage.list({ prefix: "call:" })) {
      if (this._callHolds(k.slice(5), c, now)) return { error: [409, "invalid_request_error", "Already on a call."] };
    }
    const starts = ((await this.ctx.storage.get("cs:" + me)) || []).filter((t) => now - t < CALL_STARTS_MS);
    if (starts.length >= CALL_STARTS) return { error: [429, "rate_limit_error", "Too many calls. Try again in a few minutes."] };
    starts.push(now);
    rec = { by: me, peer, at: now, state: "ringing", liveAt: 0, joins: {} };
    await this.ctx.storage.put({ ["call:" + call]: rec, ["cs:" + me]: starts });
    await this._alarmSoon();
    return { ok: true, rec };
  }

  async callEnd(call, me, peer) {
    const rec = await this.ctx.storage.get("call:" + call);
    if (!rec) {
      // ChatGPT build-12 review A4: an end for a call the relay never saw leaves a marker, so it can't be opened later
      if (peer) {
        await this.ctx.storage.put("call:" + call, { by: me, peer, at: Date.now(), state: "ended", liveAt: 0, endAt: Date.now(), joins: {} });
        await this._alarmSoon();
      }
      return { ok: true, wasRinging: false };
    }
    if (rec.by !== me && rec.peer !== me) return { error: [403, "permission_error", "Not your call."] };
    const wasRinging = rec.state === "ringing";
    if (rec.state !== "ended") { rec.state = "ended"; rec.endAt = Date.now(); await this.ctx.storage.put("call:" + call, rec); }
    return { ok: true, wasRinging, by: rec.by };
  }

  /** ChatGPT build-12 review A4: remember that the ring push went out (one per call). */
  async callRung(call, sent, ring) {
    const rec = await this.ctx.storage.get("call:" + call);
    if (!rec) return;
    rec.rung = true; rec.rungSent = sent;
    if (ring) rec.ring = ring;   // mr120: kept so a phone that reconnects while it still rings gets it again
    await this.ctx.storage.put("call:" + call, rec);
  }

  // live updates while the app is open (hibernating WebSockets: no cost while idle)
  async fetch(request) {
    const member = request.headers.get("x-chat-member") || "";
    const pair = new WebSocketPair();
    if (new URL(request.url).pathname === "/signal") {
      // mr115: one socket per phone per call; messages go only to the other phone(s) of the same call
      const call = request.headers.get("x-call-id") || "";
      // review A7: only the two people of an open call; one socket each (the newest wins: reconnects)
      const rec = await this.ctx.storage.get("call:" + call);
      if (!rec || (rec.by !== member && rec.peer !== member) || !this._callLive(rec, Date.now()))
        return new Response("No such call", { status: 403 });
      rec.joins = rec.joins || {};
      rec.joins[member] = (rec.joins[member] || 0) + 1;
      if (rec.joins[member] > CALL_JOINS) return new Response("Too many reconnects", { status: 429 });
      await this.ctx.storage.put("call:" + call, rec);
      for (const w of this.ctx.getWebSockets("sig:" + call)) {
        const x = w.deserializeAttachment();
        if (x && x.member === member) { x.replaced = true; w.serializeAttachment(x); try { w.close(4000, "replaced"); } catch (e) {} }
      }
      this.ctx.acceptWebSocket(pair[1], ["sig:" + call]);
      pair[1].serializeAttachment({ sig: true, call, member, n: 0 });
      const others = this._callPeers(call, member);
      pair[1].send(JSON.stringify({ t: "joined", peers: others.length }));
      for (const o of others) { try { o.send(JSON.stringify({ t: "peer", from: member })); } catch (e) {} }
      return new Response(null, { status: 101, webSocket: pair[0] });
    }
    this.ctx.acceptWebSocket(pair[1], [member]);
    pair[1].serializeAttachment({ live: true, member, at: Date.now() });   // mr121: for the hourly re-check and kicks
    pair[1].send(JSON.stringify({ t: "hello", last: await this.last() }));
    // mr120 (stress test 12-20: Wi-Fi dropped during a ring, the ring went into the dead connection, the Fire came back
    // 28 s before the ring ended and never rang): a call still ringing for this phone is sent again on (re)connect.
    // The phone ignores a ring for a call it already shows.
    try {
      const now = Date.now();
      for (const [, c] of await this.ctx.storage.list({ prefix: "call:" })) {
        if (c.state === "ringing" && c.peer === member && c.ring && now - c.at < RERING_MS) pair[1].send(JSON.stringify(c.ring));
      }
    } catch (e) {}
    return new Response(null, { status: 101, webSocket: pair[0] });
  }

  _callPeers(call, member) {
    return this.ctx.getWebSockets("sig:" + call).filter((w) => {
      const a = w.deserializeAttachment();
      return a && a.member !== member && !a.replaced && !a.gone;
    });
  }

  async webSocketMessage(ws, msg) {
    const a = ws.deserializeAttachment();
    if (!a || !a.sig) {
      if (msg === "ping") ws.send("pong");
      return;
    }
    if (msg === "ping") { ws.send("pong"); return; }
    if (typeof msg !== "string" || msg.length > MAX_SIGNAL) return;
    a.n = (a.n || 0) + 1;
    if (a.n > MAX_SIGNALS) { try { ws.close(1008, "too many messages"); } catch (e) {} return; }
    ws.serializeAttachment(a);
    let o;
    try { o = JSON.parse(msg); } catch (e) { return; }
    if (!o || !SIGNAL_TYPES.includes(o.t) || o.t === "ping") return;
    // review A7: the call must still be open; captions only once it is live, small and not a flood
    const rec = await this.ctx.storage.get("call:" + a.call);
    const now = Date.now();
    if (!this._callLive(rec, now)) { try { ws.close(4001, "call over"); } catch (e) {} return; }
    if (o.t === "cap") {
      if (rec.state !== "live" || msg.length > MAX_CAP) return;
      const minute = Math.floor(now / 60000);
      if (a.capMin !== minute) { a.capMin = minute; a.caps = 0; }
      if (++a.caps > CAPS_PER_MIN) { ws.serializeAttachment(a); return; }
      ws.serializeAttachment(a);
    }
    if (o.t === "accept" && rec.state === "ringing" && a.member === rec.peer) {
      rec.state = "live"; rec.liveAt = now; await this.ctx.storage.put("call:" + a.call, rec);
    } else if ((o.t === "hangup" || o.t === "decline" || o.t === "busy") && rec.state !== "ended") {
      const wasRinging = rec.state === "ringing";
      rec.state = "ended"; rec.endAt = now; await this.ctx.storage.put("call:" + a.call, rec);
      // mr120 device test (review M1 again): the caller's hang-up arrived HERE first (on the call line), so
      // the record was "ended" before the app's HTTP end/cancel came, and those then had nothing to cancel: the other
      // phone kept ringing 53 s. The caller hanging up while it rings now cancels the ring on the other phone from here.
      if (wasRinging && a.member === rec.by && rec.ring) {
        const m = { ...rec.ring, act: "cancel" };
        try { await this.liveTo(rec.peer, m); } catch (e) {}
        try { await push(this.env, [rec.peer], m); } catch (e) {}
      }
    }
    o.from = a.member;   // the relay says who sent it; a phone can't speak for another
    const s = JSON.stringify(o);
    for (const w of this._callPeers(a.call, a.member)) { try { w.send(s); } catch (e) {} }
  }

  async webSocketClose(ws, code) {
    await this._sigGone(ws);
    try { ws.close(code, "bye"); } catch (e) { /* already closed */ }
  }

  // review M1: a socket that broke with an error leaves the call the same way as a closed one
  async webSocketError(ws) {
    await this._sigGone(ws);
  }

  async _sigGone(ws) {
    const a = ws.deserializeAttachment();
    if (!a || !a.sig || a.replaced || a.gone) return;   // a socket replaced by a reconnect didn't leave
    a.gone = true;
    try { ws.serializeAttachment(a); } catch (e) { /* closed */ }
    const s = JSON.stringify({ t: "left", from: a.member });
    const rest = this._callPeers(a.call, a.member);
    for (const w of rest) { try { w.send(s); } catch (e) {} }
    if (rest.length) return;
    const rec = await this.ctx.storage.get("call:" + a.call);
    if (!rec || rec.state === "ended") return;
    if (rec.state === "ringing") {
      // review A7: nobody left on the line before an answer: the call is over
      rec.state = "ended"; rec.endAt = Date.now();
    } else {
      // review M2 (12-20): a live call whose lines all dropped (relay restart, both phones' Wi-Fi) is NOT over: the
      // phones re-join and the media may still be flowing. It stops holding the chat after CALL_GRACE_MS (M1).
      rec.lastSock = Date.now();
    }
    await this.ctx.storage.put("call:" + a.call, rec);
  }

  /**
   * mr121 (review M5): a chat connection older than LIVE_MAX_MS is closed instead of used, so the phone reconnects and
   * the Worker checks its code, approval and membership again (paused or removed people stop getting events within the
   * hour). Returns true if the socket may be used.
   */
  _fresh(ws, a, now) {
    if (a && a.sig) return false;   // call sockets get only their call's messages
    if (!a || !a.live || now - a.at > LIVE_MAX_MS) {
      try { ws.close(4001, "re-check"); } catch (e) {}
      return false;
    }
    return true;
  }

  /**
   * 12-20: one message to one member's open chat connections (not call sockets). Returns how many got it.
   * mr128 (testing: a call never rang on a tablet without push that had been idle over an hour): a connection
   * past the hour was closed INSTEAD of rung, and a sleeping tablet didn't reconnect in time. Only rings and cancels come
   * through here, and the same ring goes out as a push whatever the connection's age: so deliver it first, then close.
   */
  async liveTo(member, o) {
    const s = JSON.stringify(o);
    const now = Date.now();
    let n = 0;
    for (const ws of this.ctx.getWebSockets(member)) {
      const a = ws.deserializeAttachment();
      if (!a || !a.live) { this._fresh(ws, a, now); continue; }
      try { ws.send(s); n++; } catch (e) { /* gone */ }
      this._fresh(ws, a, now);
    }
    return n;
  }

  /** mr121 (review M5): close the open chat connections of everyone not in keep (removed from a group, group deleted). */
  async kickExcept(keep) {
    let n = 0;
    for (const ws of this.ctx.getWebSockets()) {
      const a = ws.deserializeAttachment();
      if (!a || a.sig || keep.includes(a.member)) continue;
      try { ws.close(4003, "removed"); n++; } catch (e) {}
    }
    return n;
  }

  _broadcast(o) {
    const s = JSON.stringify(o);
    const now = Date.now();
    for (const ws of this.ctx.getWebSockets()) {
      if (!this._fresh(ws, ws.deserializeAttachment(), now)) continue;
      try { ws.send(s); } catch (e) { /* gone */ }
    }
  }
}

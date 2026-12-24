/*
 * Setup help (owner 2026-12-26): a person asks for help in Gappa's Settings, and for 24 hours the app owner can change
 * that phone's app settings from the admin page. Nothing is possible unless the person tapped Allow on that phone.
 *
 * Phone (signed in like the other /v1 routes; the session id is known only to the phone that asked):
 *   POST /v1/help {act:"open", lang, version, device, values, missing}  -> {id, until}
 *   GET  /v1/help?id=                                                   -> {open, until, changes:[{n,key,value}]}
 *   POST /v1/help {act:"report", id, results:[{n,state}], values, missing} -> {ok}
 *   POST /v1/help {act:"stop", id}                                      -> {ok}
 * Admin: state.help = open sessions; POST /admin/api/help {member, set:{key:value,...}} | {member, ask:"mic"} | {member, end:true}
 *
 * The lists below are the whole of what can be changed; the app has the same list (family/SetupHelp.java) and refuses
 * anything else. Never here: what a person shares, history, WhatsApp reading, keys, codes, addresses.
 * One session per person, in the Ledger ("h:<member>"), gone a week after it ends. No message text.
 */
import { members, push, liveToMember } from "./chat.js";

export const HELP_MS = 24 * 3600 * 1000;
const YES_NO = ["true", "false"];
export const HELP_SETTINGS = {
  myLanguage: { label: "My language", values: ["en", "mr"] },
  textSize: { label: "Text size", values: ["normal", "large", "xlarge"] },
  checkBeforeSend: { label: "Check before sending", values: YES_NO, normal: "false" },
  showBothLanguages: { label: "Both languages in messages", values: YES_NO, normal: "false" },
  offlineOnly: { label: "Translate offline only", values: YES_NO, normal: "false" },
  claudeMode: { label: "Use Claude", values: YES_NO, normal: "true" },
  stayMode: { label: "Stay connected", values: ["auto", "on", "off"], normal: "auto" },
  callWaitLonger: { label: "Calls: wait longer for full sentences", values: YES_NO, normal: "false" },
  callReadAloud: { label: "Calls: read their words aloud", values: YES_NO, normal: "false" },
  micSensibility: { label: "Microphone sensitivity (0 to 100)", min: 0, max: 100, normal: "50" },
  speechTimeout: { label: "Pause that ends a line (ms)", min: 100, max: 5000, normal: "1300" },
  prevVoiceDuration: { label: "Sound kept from before speech (ms)", min: 100, max: 1800, normal: "1300" },
  roundTripCheck: { label: "Double-check translations", values: YES_NO, normal: "true" },
  checkBeforeTranslating: { label: "Check speech before translating", values: YES_NO, normal: "false" },
  showCulturalNotes: { label: "Cultural notes", values: YES_NO, normal: "true" },
  showRomanised: { label: "Marathi in Latin letters", values: YES_NO, normal: "true" },
  politenessLevel: { label: "Politeness in Marathi", values: ["respectful", "close", "formal", "auto"] },
  speakerIsWoman: { label: "This person is a woman", values: YES_NO },
  listenerIsWoman: { label: "The listener is a woman", values: YES_NO },
};
export const HELP_ASKS = { mic: "Microphone", notifications: "Notifications", battery: "Battery: unrestricted", camera: "Camera" };
const STATES = ["applied", "asked", "declined", "undone", "failed"];

export function allowed(key, value) {
  const s = Object.prototype.hasOwnProperty.call(HELP_SETTINGS, key) ? HELP_SETTINGS[key] : null;
  if (!s) return false;
  if (s.values) return s.values.includes(value);
  return /^\d{1,5}$/.test(value) && +value >= s.min && +value <= s.max;
}

function cleanValues(v) {
  const out = {};
  for (const k of Object.keys(HELP_SETTINGS)) if (v && typeof v === "object" && allowed(k, String(v[k]))) out[k] = String(v[k]);
  return out;
}
const cleanMissing = (m) => (Array.isArray(m) ? Object.keys(HELP_ASKS).filter((k) => m.includes(k)) : []);
const clip = (v, n) => String(v == null ? "" : v).replace(/[\u0000-\u001f<>]/g, "").slice(0, n);
const ledgerOf = (env) => env.LEDGER.get(env.LEDGER.idFromName("ledger"));

/** Wakes the phone: push, and its open chat connection for phones that don't get Google's pushes. */
async function wake(env, member) {
  const m = { t: "help" };
  await push(env, [member], m);
  await liveToMember(env, member, m);
}

export async function help(request, env, me, { json, apiError }) {
  const led = ledgerOf(env);
  if (request.method === "GET") {
    if (!(await led.allow("hg:" + me.id, 30, 60))) return apiError(429, "rate_limit_error", "Too many requests.");
    const s = await led.helpGet(me.id, new URL(request.url).searchParams.get("id") || "");
    if (!s || s.ended || s.until <= Date.now()) return json({ open: false });
    return json({ open: true, until: s.until, changes: s.changes.filter((c) => c.state === "waiting").map(({ n, key, value }) => ({ n, key, value })) });
  }
  if (request.method !== "POST") return apiError(405, "invalid_request_error", "GET or POST.");
  if (Number(request.headers.get("content-length") || 0) > 8192) return apiError(413, "invalid_request_error", "Too long.");
  const b = await request.json().catch(() => null);
  if (!b || typeof b !== "object") return apiError(400, "invalid_request_error", "Bad request.");
  if (b.act === "open") {
    if (!(await led.allow("ho:" + me.id, 10, 86400))) return apiError(429, "rate_limit_error", "Too many requests today.");
    const now = Date.now();
    const s = {
      id: crypto.randomUUID(), member: me.id, at: now, until: now + HELP_MS, ended: "", lang: b.lang === "mr" ? "mr" : "en",
      version: clip(b.version, 40), device: clip(b.device, 80), values: cleanValues(b.values), missing: cleanMissing(b.missing), seen: now, changes: [],
    };
    await led.helpOpen(s);
    try {   // tells the app owner's phone at once; the to-do list (GitHub) is only made every few hours
      const owners = String(env.HELP_OWNERS || "").toLowerCase().split(",").map((x) => x.trim()).filter(Boolean);
      const to = (await members(env)).filter((m) => m.id !== me.id && owners.some((o) => m.name.toLowerCase().split(" ")[0] === o)).map((m) => m.id);
      const note = { t: "helpask", name: clip(me.name, 40) };
      await push(env, to, note);
      for (const m of to) await liveToMember(env, m, note);
    } catch (e) { /* the request itself is saved */ }
    return json({ id: s.id, until: s.until }, 201);
  }
  if (!(await led.allow("hp:" + me.id, 60, 60))) return apiError(429, "rate_limit_error", "Too many requests.");
  const id = String(b.id || "");
  if (b.act === "stop") return json({ ok: await led.helpEnd(me.id, id, "stopped by the person") });
  if (b.act === "report") {
    const results = (Array.isArray(b.results) ? b.results : []).slice(0, 100)
      .filter((r) => r && Number.isInteger(r.n) && STATES.includes(r.state)).map((r) => ({ n: r.n, state: r.state }));
    return json({ ok: await led.helpReport(me.id, id, results, cleanValues(b.values), cleanMissing(b.missing)) });
  }
  return apiError(400, "invalid_request_error", "Unknown act.");
}

/** For the admin page: who asked and is still open, newest first. The session id stays here. */
export async function helpList(env) {
  const names = Object.fromEntries((await members(env)).map((m) => [m.id, m.name]));
  return (await ledgerOf(env).helpAll()).filter((s) => !s.ended && s.until > Date.now() && names[s.member])
    .sort((a, b) => b.at - a.at).map(({ id, ...s }) => ({ ...s, name: names[s.member] }));
}

export async function helpAdmin(env, b) {
  const led = ledgerOf(env);
  const member = String(b.member || "");
  if (b.end) return (await led.helpEnd(member, null, "ended on the admin page")) ? { ok: true } : { error: "Not open." };
  const add = [];
  if (b.ask !== undefined) {
    if (!Object.prototype.hasOwnProperty.call(HELP_ASKS, String(b.ask))) return { error: "Unknown permission." };
    add.push({ key: "ask", value: String(b.ask) });
  }
  for (const [k, v] of Object.entries(b.set && typeof b.set === "object" ? b.set : {})) {
    if (!allowed(k, String(v))) return { error: "Not allowed: " + clip(k, 40) };
    add.push({ key: k, value: String(v) });
  }
  if (!add.length) return { error: "Nothing to change." };
  const r = await led.helpChange(member, add);
  if (!r) return { error: "This person's 24 hours are over, or they stopped it." };
  if (r.full) return { error: "Too many changes in one request. They can ask again." };
  await wake(env, member);
  return { ok: true };
}

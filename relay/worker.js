/*
 * RTranslator family relay (Cloudflare Worker).
 *
 * Family phones use Claude mode without carrying the owner's Anthropic key. The app talks to this
 * Worker exactly as it would talk to the Claude API (same /v1/messages request), but sends a
 * personal family code instead of a key. The Worker:
 *   1. checks the code (unknown, paused or over its monthly limit -> refused, the app falls back
 *      to its offline translator),
 *   2. sets the model chosen for that person (so nobody can pick a pricier one),
 *   3. forwards the request to api.anthropic.com with the owner's key (a Worker secret, never in
 *      the app or the repo),
 *   4. adds the cost of the answer to that person's monthly total.
 *
 * the owner manages codes, limits and models at  https://<worker>/admin  (admin password = the
 * RELAY_ADMIN_TOKEN secret). Everything is stored in the KV namespace bound as RELAY.
 *
 * Message text passes through and is not stored. Only totals per code and month are kept.
 */

import { Ledger } from "./ledger.js";
import PRIVACY_MD from "./privacy.js";
import { readText, readJson, TOO_BIG } from "./body.js";
import { downloads } from "./downloads.js";
import { ChatRoom, chat, chatAdmin, members, membersChanged, hash } from "./chat.js";
import { help, helpList, helpAdmin, HELP_SETTINGS, HELP_ASKS } from "./help.js";
export { Ledger, ChatRoom };

// $ per million tokens: [input, output, cache read]. Cache writes cost 1.25 x input.
// Unknown models are charged at the Opus price (the highest here), so limits err on the safe side.
const PRICES = {
  "claude-opus-5-5": [4, 20, 0.2],
  "claude-sonnet-5-5": [2, 10, 0.1],
  "claude-haiku-5-5": [0.1, 0.5, 0.01],
};
const MODELS = Object.keys(PRICES);
const DEAREST = "claude-opus-5-5";   // mr113: reserve at this price when a fallback model is allowed
const DEFAULT_MODEL = "claude-sonnet-5-5";
const DEFAULT_LIMIT_USD = 3;

const json = (obj, status = 200) =>
  new Response(JSON.stringify(obj), { status, headers: { "content-type": "application/json" } });

// Errors in the Claude API's own shape, so the app's SDK reads them. 403 is not retried by the SDK.
const apiError = (status, type, message) => json({ type: "error", error: { type, message } }, status);

const month = () => new Date().toISOString().slice(0, 7); // "2026-12"

function cost(model, u) {
  const p = PRICES[model] || PRICES["claude-opus-5-5"];
  const inTok = u.input_tokens || 0, out = u.output_tokens || 0;
  const cw = u.cache_creation_input_tokens || 0, cr = u.cache_read_input_tokens || 0;
  return (inTok * p[0] + cw * p[0] * 1.25 + cr * p[2] + out * p[1]) / 1e6;
}

async function getJSON(env, key, fallback) {
  const v = await env.RELAY.get(key);
  return v ? JSON.parse(v) : fallback;
}

async function settings(env) {
  return getJSON(env, "settings", { all_paused: false, total_usd_month: 30 });
}

function sameString(a, b) {
  if (typeof a !== "string" || typeof b !== "string" || a.length !== b.length) return false;
  let d = 0;
  for (let i = 0; i < a.length; i++) d |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return d === 0;
}

function newCode() {
  const abc = "abcdefghjkmnpqrstuvwxyz23456789"; // no look-alikes (0/o, 1/l/i)
  const b = crypto.getRandomValues(new Uint8Array(12));
  let s = "";
  for (const x of b) s += abc[x % abc.length];
  return "rtf-" + s;
}

// ---------------------------------------------------------------- relay

// Only these request fields reach Anthropic (review item 3): no tools, MCP servers, containers or other extras that
// cost money the relay doesn't count. Only the betas the app uses pass.
const ALLOWED_FIELDS = ["model", "max_tokens", "system", "messages", "output_config", "fallbacks", "metadata", "stop_sequences"];
const ALLOWED_BETAS = [/^server-side-fallback-\d{4}-\d{2}-\d{2}$/];
const MAX_BODY = 96 * 1024;   // a translation request is a few KB (the ruleset is swapped in here, after this check)

const ledgerOf = (env) => env.LEDGER.get(env.LEDGER.idFromName("ledger"));

const UPSTREAM_MS = 120000;   // mr113: a Claude call gets two minutes, then the phone falls back
/** Most a call can cost: input bytes (~3 per token, priced as a cache write) + max_tokens of output. */
function estimate(model, inputBytes, maxTokens) {
  const p = PRICES[model] || PRICES["claude-opus-5-5"];
  return ((inputBytes / 3) * p[0] * 1.25 + maxTokens * p[1]) / 1e6;
}

async function relay(request, env, ctx) {
  // The Java SDK sends its key as "Authorization: Bearer <key>", other clients as x-api-key: accept both.
  const bearer = (request.headers.get("authorization") || "").replace(/^Bearer\s+/i, "");
  const code = (request.headers.get("x-api-key") || bearer || "").trim();
  if (!code.startsWith("rtf-")) return apiError(401, "authentication_error", "Not a family code.");
  const person = await getJSON(env, "code:" + code, null);
  if (!person) return apiError(401, "authentication_error", "Unknown family code.");
  const s = await settings(env);
  if (s.all_paused || person.paused) return apiError(403, "permission_error", "Claude is paused for this code.");

  // mr113 review: refuse by the declared size before buffering the body
  if (parseInt(request.headers.get("content-length") || "0") > MAX_BODY * 4) return apiError(413, "request_too_large", "Request too large for the relay.");
  const raw = await readText(request, MAX_BODY);
  if (raw === null) return apiError(413, "request_too_large", "Request too large for the relay.");
  let sent;
  try {
    sent = JSON.parse(raw);
  } catch {
    return apiError(400, "invalid_request_error", "Bad request body.");
  }
  if (!sent || typeof sent !== "object" || Array.isArray(sent)) return apiError(400, "invalid_request_error", "Bad request body.");
  if (sent.stream) return apiError(400, "invalid_request_error", "Streaming is not supported by the relay.");
  const body = {};
  for (const f of ALLOWED_FIELDS) if (sent[f] !== undefined) body[f] = sent[f];
  if (!Array.isArray(body.messages) || !body.messages.length) return apiError(400, "invalid_request_error", "No messages.");
  body.model = MODELS.includes(person.model) ? person.model : DEFAULT_MODEL;
  // mr115 (call captions, owner 12-19): a phone may ask for Haiku, the
  // cheapest model, for a request; it can never pick a dearer one than its person's
  if (sent.model === "claude-haiku-5-5") body.model = "claude-haiku-5-5";
  // mr115: caption calls (Haiku only, low effort) may turn thinking off for speed; every other request keeps the
  // model's default (mr83's thinking-off on Sonnet emptied answers)
  if (body.model === "claude-haiku-5-5" && sent.thinking && sent.thinking.type === "disabled") body.thinking = { type: "disabled" };
  // mr60: the shared ruleset lives here; the app sends "{{RULESET}}" as its first (cached) system block
  if (Array.isArray(body.system) && body.system[0] && body.system[0].text === "{{RULESET}}") {
    const rs = await getJSON(env, "ruleset:current", null);
    if (!rs || !rs.text) return apiError(503, "api_error", "No ruleset on the relay yet.");
    body.system[0].text = rs.text;
  }
  // mr113 review: a number, whole and positive, or the default (a string or NaN used to reach the cost estimate)
  const wanted = Number(body.max_tokens);
  body.max_tokens = Number.isFinite(wanted) && wanted >= 1 ? Math.min(Math.floor(wanted), 8000) : 4000;
  // mr83 thinking-off + tight max_tokens REVERTED 12-13: Claude answers came back empty, so phones fell back to offline.

  let beta = (request.headers.get("anthropic-beta") || "").split(",").map((x) => x.trim())
    .filter((x) => x && ALLOWED_BETAS.some((re) => re.test(x)));
  if (body.model.includes("haiku")) {
    // Haiku has no server-side refusal fallback
    delete body.fallbacks;
    beta = beta.filter((x) => !x.startsWith("server-side-fallback"));
  }
  const headers = {
    "content-type": "application/json",
    "x-api-key": env.ANTHROPIC_API_KEY,
    "anthropic-version": request.headers.get("anthropic-version") || "2023-06-01",
  };
  if (beta.length) headers["anthropic-beta"] = beta.join(",");
  const out = JSON.stringify(body);

  // Reserve the most this call can cost before sending it (review item 2), settle the real cost after.
  const m = month();
  const ledger = ledgerOf(env);
  const res = await ledger.reserve({
    code, month: m,
    limitUsd: person.usd_month ?? DEFAULT_LIMIT_USD,
    familyLimitUsd: s.total_usd_month,
    // mr113 review: UTF-8 bytes, not characters (Marathi is ~1 token a character, 3 bytes), and the dearest model
    // the call may end on when a fallback is allowed
    estimate: estimate(body.fallbacks ? DEAREST : body.model, new TextEncoder().encode(out).length, body.max_tokens),
    seedUsed: parseFloat((await env.RELAY.get(`use:${m}:${code}`)) || "0"),
    seedAll: parseFloat((await env.RELAY.get(`use:${m}:_all`)) || "0"),
  });
  if (!res.ok) return apiError(res.status, res.status === 429 ? "rate_limit_error" : "permission_error", res.reason);

  let usd = 0, upstream, text, sentUpstream = false;
  const reserved = estimate(body.fallbacks ? DEAREST : body.model, new TextEncoder().encode(out).length, body.max_tokens);
  try {
    const url = new URL(request.url);
    const q = url.searchParams.get("beta") === "true" ? "?beta=true" : "";
    sentUpstream = true;
    upstream = await fetch((env.UPSTREAM || "https://api.anthropic.com") + "/v1/messages" + q,
      { method: "POST", headers, body: out, signal: AbortSignal.timeout(UPSTREAM_MS) });
    text = await upstream.text();
    if (upstream.ok) {
      try {
        const answer = JSON.parse(text);
        usd = cost(answer.model || body.model, answer.usage || {});
        if (!Number.isFinite(usd) || usd < 0) usd = reserved;
      } catch {
        usd = reserved;   // mr113 review: answered but unreadable: Anthropic charged something, count the reservation
      }
    }
  } catch (e) {
    // mr113 review: no answer in time, or the connection broke after the request left. It may still be charged, so the
    // reservation is counted rather than nothing. The phone falls back to its own translator.
    if (sentUpstream) usd = reserved;
    return apiError(504, "api_error", "Claude didn't answer in time.");
  } finally {
    ctx.waitUntil(ledger.settle({ id: res.id, code, month: m, usd }));
  }
  return new Response(text, { status: upstream.status, headers: { "content-type": "application/json" } });
}

// ---------------------------------------------------------------- admin

// ---------------------------------------------------------------- problem reports (mr119, owner 12-20)
// "an easy bug reporting button ... so they don't feel like they're bothering me": the app's "Report a problem"
// sends {kind, text, version, device, logs} here; it goes to "Gappa Help" (the admin page + the to-do digest),
// never to a person by name. KV report:<id>; kept 90 days. The text is the reporter's own words, shown only on the
// admin page (the GitHub to-do only says who and what kind).

const REPORT_KINDS = ["call", "message", "translation", "setup", "other"];

async function report(request, env) {
  const bearer = (request.headers.get("authorization") || "").replace(/^Bearer\s+/i, "");
  let code = (request.headers.get("x-api-key") || bearer || "").trim();
  if (!code.startsWith("rtf-")) {
    const device = (request.headers.get("x-device-token") || "").trim();
    if (/^[A-Za-z0-9_-]{32,80}$/.test(device)) {
      const req = await getJSON(env, "req:" + (await sha(device)), null);
      if (req && req.status === "approved" && req.code) code = req.code;
    }
  }
  if (!code.startsWith("rtf-")) return apiError(401, "authentication_error", "Not a family code.");
  const person = await getJSON(env, "code:" + code, null);
  if (!person) return apiError(401, "authentication_error", "Unknown family code.");
  if (!(await ledgerOf(env).allow("report:" + code, 10, 86400))) return apiError(429, "rate_limit_error", "Too many reports today.");
  const b = await readJson(request, 64 * 1024, null);
  if (b === TOO_BIG) return apiError(413, "request_too_large", "Report too large.");
  if (!b || typeof b !== "object") return apiError(400, "invalid_request_error", "Bad report.");
  const clip = (v, n) => String(v == null ? "" : v).replace(/[\u0000-\u0008\u000b-\u001f]/g, "").slice(0, n);
  const at = new Date().toISOString();
  const id = at.replace(/[^0-9]/g, "").slice(0, 14) + "-" + crypto.randomUUID().slice(0, 8);
  const r = {
    id, at, name: person.name || "unnamed",
    kind: REPORT_KINDS.includes(b.kind) ? b.kind : "other",
    text: clip(b.text, 2000), version: clip(b.version, 40), device: clip(b.device, 80),
    logs: clip(b.logs, 120), lang: b.lang === "mr" ? "mr" : "en", status: "open",
  };
  await env.RELAY.put("report:" + id, JSON.stringify(r), { expirationTtl: 90 * 86400 });
  return json({ ok: true, id }, 201);
}

async function reports(env) {
  const out = [];
  const list = await env.RELAY.list({ prefix: "report:" });
  for (const k of list.keys) {
    const r = await getJSON(env, k.name, null);
    if (r && r.status === "open") out.push(r);
  }
  out.sort((a, b) => a.at.localeCompare(b.at));
  return out;
}

// ---------------------------------------------------------------- logs (mr55)
// Family phones have no GitHub token. Send logs PUTs {message, content(base64 zip)} here with the family code;
// the relay files it in the private logs repo under the person's name, with its own write token (LOGS_TOKEN).

const LOG_NAME = /^Gappa-(logs|diagnostics)-[A-Za-z0-9._-]{1,80}\.zip$/;

async function logs(request, env, name) {
  const bearer = (request.headers.get("authorization") || "").replace(/^Bearer\s+/i, "");
  let code = (request.headers.get("x-api-key") || bearer || "").trim();
  if (!code.startsWith("rtf-")) {
    // recheck item 5: phones with their own Anthropic key send logs with their approved device token instead
    const device = (request.headers.get("x-device-token") || "").trim();
    if (/^[A-Za-z0-9_-]{32,80}$/.test(device)) {
      const req = await getJSON(env, "req:" + (await sha(device)), null);
      if (req && req.status === "approved" && req.code) code = req.code;
    }
  }
  if (!code.startsWith("rtf-")) return apiError(401, "authentication_error", "Not a family code.");
  const person = await getJSON(env, "code:" + code, null);
  if (!person) return apiError(401, "authentication_error", "Unknown family code.");
  if (!env.LOGS_TOKEN) return apiError(503, "api_error", "Logs are not set up on the relay.");
  if (!LOG_NAME.test(name)) return apiError(400, "invalid_request_error", "Bad log file name.");
  if (person.paused) return apiError(403, "permission_error", "This code is paused.");   // review item 11
  if (!(await ledgerOf(env).allow("logs:" + code, 12, 86400))) return apiError(429, "rate_limit_error", "Too many log uploads today.");
  const len = parseInt(request.headers.get("content-length") || "-1");
  if (len < 0) return apiError(411, "invalid_request_error", "Content-Length needed.");
  // recheck item 7: Workers hold the whole body in memory; phones keep zips under 5 MB (about 7 MB as base64)
  if (len > 10 * 1024 * 1024) return apiError(413, "request_too_large", "Log file too big.");
  // Low memory (Workers have 128 MB): the base64 zip is cut out of the body text and passed on as it is, instead
  // of parsing the whole JSON and writing it again.
  const raw = await readText(request, 10 * 1024 * 1024);
  if (raw === null) return apiError(413, "request_too_large", "Log file too big.");
  const at = raw.indexOf('"content"');
  const q1 = at < 0 ? -1 : raw.indexOf('"', raw.indexOf(":", at) + 1);
  const q2 = q1 < 0 ? -1 : raw.indexOf('"', q1 + 1);
  // mr72: Android's JSONObject writes every "/" as "\/", so the base64 arrived with backslashes and every upload got 400.
  const content = q1 < 0 || q2 < 0 ? "" : raw.slice(q1 + 1, q2).replace(/\\\//g, "/");
  if (!content || !/^[A-Za-z0-9+/=]+$/.test(content)) return apiError(400, "invalid_request_error", "No content.");
  const mm = raw.slice(0, at).match(/"message"\s*:\s*"([^"\\]{0,100})/) || raw.slice(q2).match(/"message"\s*:\s*"([^"\\]{0,100})/);
  const body = { message: mm ? mm[1] : "", content };
  const who = (person.name || "unnamed").toLowerCase().normalize("NFKD").replace(/[^a-z0-9]+/g, "-").replace(/^-|-$/g, "") || "unnamed";
  const stamp = (name.match(/-(\d{8})-\d{6}\.zip$/) || [])[1] || new Date().toISOString().slice(0, 10).replace(/-/g, "");
  const path = `${env.LOGS_DIR || "logs/family"}/${who}/${stamp.slice(0, 4)}/${stamp.slice(4, 6)}/${name}`;
  const repo = env.LOGS_REPO || "";
  const gh = await fetch(`https://api.github.com/repos/${repo}/contents/${path}`, {
    method: "PUT",
    headers: {
      authorization: "Bearer " + env.LOGS_TOKEN,
      accept: "application/vnd.github+json",
      "x-github-api-version": "2022-11-28",
      "content-type": "application/json",
      "user-agent": "rtranslator-relay",
    },
    body: '{"message":' + JSON.stringify(`logs ${who} ${String(body.message || "").slice(0, 100)}`) + ',"content":"' + body.content + '"}',
  });
  if (gh.status === 200 || gh.status === 201) {
    await env.RELAY.put(`logs:${code}`, new Date().toISOString());
    return json({ ok: true, path }, 201);
  }
  return apiError(502, "api_error", "GitHub refused the log upload (" + gh.status + ").");
}

// ---------------------------------------------------------------- access requests (mr58)
// A phone without a code asks for one: POST /v1/request {name, note} with header x-device-token (32+ random chars made
// on the phone, kept there). the owner approves or denies on the admin page; the phone polls GET /v1/request with the
// same header and receives its code once approved. Only the hash of the device token is stored.

async function sha(s) {
  const d = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(s));
  return [...new Uint8Array(d)].map((b) => b.toString(16).padStart(2, "0")).join("").slice(0, 24);
}

async function accessRequest(request, env) {
  const token = (request.headers.get("x-device-token") || "").trim();
  if (!/^[A-Za-z0-9_-]{32,80}$/.test(token)) return apiError(400, "invalid_request_error", "Bad device token.");
  const id = await sha(token);
  const key = "req:" + id;
  const old = await getJSON(env, key, null);
  if (request.method === "GET") {
    if (!old) return json({ status: "none" });
    return json(old.status === "approved" ? { status: "approved", code: old.code } : { status: old.status });
  }
  // POST: a new request, rate-limited per device and per network address, with a cap on pending requests
  if (old && old.status === "approved") return json({ status: "approved", code: old.code });
  if (old && old.status === "denied") return json({ status: "denied" });   // recheck item 14: denied stays denied
  const day = new Date().toISOString().slice(0, 10);
  const ip = request.headers.get("cf-connecting-ip") || "?";
  const nDev = parseInt((await env.RELAY.get(`rq:${day}:${id}`)) || "0");
  const nIp = parseInt((await env.RELAY.get(`rq:${day}:ip:${ip}`)) || "0");
  if (nDev >= 3 || nIp >= 6) return apiError(429, "rate_limit_error", "Too many requests today. Try again tomorrow.");
  // recheck item 14: only requests still waiting count towards the cap (approved and denied ones don't block new people)
  if (!old && (await requests(env)).length >= 30) return apiError(429, "rate_limit_error", "Too many requests waiting.");
  let b;
  try {
    b = await readJson(request, 16 * 1024, {});
    if (b === TOO_BIG) return apiError(413, "request_too_large", "Request too large.");
  } catch (e) {
    b = {};
  }
  if (!b || typeof b !== "object" || Array.isArray(b)) b = {};
  const name = String(b.name || "").replace(/[\u0000-\u001f<>]/g, "").trim().slice(0, 40);
  if (!name) return apiError(400, "invalid_request_error", "Name needed.");
  const note = String(b.note || "").replace(/[\u0000-\u001f<>]/g, " ").trim().slice(0, 200);
  const r = { id, name, note, status: "pending", created: old?.created || new Date().toISOString(), updated: new Date().toISOString() };
  await env.RELAY.put(key, JSON.stringify(r));
  await env.RELAY.put(`rq:${day}:${id}`, String(nDev + 1), { expirationTtl: 172800 });
  await env.RELAY.put(`rq:${day}:ip:${ip}`, String(nIp + 1), { expirationTtl: 172800 });
  return json({ status: "pending" }, 201);
}

async function requests(env) {
  const out = [];
  const list = await env.RELAY.list({ prefix: "req:" });
  for (const k of list.keys) {
    const r = await getJSON(env, k.name, null);
    if (r && r.status === "pending") out.push({ id: r.id, name: r.name, note: r.note, created: r.created });
  }
  out.sort((a, b) => a.created.localeCompare(b.created));
  return out;
}

// ---------------------------------------------------------------- shared ruleset (mr60)
// ruleset:current {version, text, updated, note}; ruleset:v<N> keeps every version for rollback.
// Proposals from the weekly run are read from the logs repo (reports/ruleset-proposal.md) and applied only by the owner.

async function saveRuleset(env, text, note) {
  const cur = await getJSON(env, "ruleset:current", { version: 0 });
  const r = { version: (cur.version || 0) + 1, text, note: String(note || "").slice(0, 200), updated: new Date().toISOString() };
  await env.RELAY.put("ruleset:v" + r.version, JSON.stringify(r));
  await env.RELAY.put("ruleset:current", JSON.stringify(r));
  return r;
}

/** An approved phone: a family code that isn't paused, or a device token whose access request was approved. Who, or "". */
async function approvedPhone(request, env) {
  const bearer = (request.headers.get("authorization") || "").replace(/^Bearer\s+/i, "");
  const code = (request.headers.get("x-api-key") || bearer || "").trim();
  const device = (request.headers.get("x-device-token") || "").trim();
  if (code.startsWith("rtf-")) {
    const p = await getJSON(env, "code:" + code, null);
    if (p && !p.paused) return code;
  }
  if (/^[A-Za-z0-9_-]{32,80}$/.test(device)) {
    const r = await getJSON(env, "req:" + (await sha(device)), null);
    if (r && r.status === "approved") {
      // mr109 review: an approval made a family code; once that person is paused or deleted on /admin the phone is out too
      if (r.code) {
        const p = await getJSON(env, "code:" + r.code, null);
        if (!p || p.paused) return "";
      }
      return "d" + r.id;
    }
  }
  return "";
}

/** The family code behind an approved phone (its own, or the one its approval made), or "". */
async function approvedCode(request, env) {
  const who = await approvedPhone(request, env);
  if (!who.startsWith("d")) return who;
  const r = await getJSON(env, "req:" + who.slice(1), null);
  return (r && r.code) || "";
}

async function rulesetForPhone(request, env) {
  const who = await approvedPhone(request, env);
  if (!who) return apiError(401, "authentication_error", "Not approved.");
  const day = new Date().toISOString().slice(0, 10);
  const n = parseInt((await env.RELAY.get(`rs:${day}:${who}`)) || "0");
  if (n >= 20) return apiError(429, "rate_limit_error", "Too many ruleset requests today.");
  await env.RELAY.put(`rs:${day}:${who}`, String(n + 1), { expirationTtl: 172800 });
  const rs = await getJSON(env, "ruleset:current", null);
  if (!rs) return apiError(404, "not_found_error", "No ruleset yet.");
  return json({ version: rs.version, text: rs.text });
}

async function proposal(env) {
  // mr71: a change to claude/ruleset.md on the source repo's main is offered first (Claude sessions edit it there);
  // otherwise the weekly run's reports/ruleset-proposal.md in the logs repo. Applied only when the owner taps Apply.
  const cur = await getJSON(env, "ruleset:current", null);
  if (env.MODELS_TOKEN) {
    const repo = env.MODELS_REPO || "";
    const r = await fetch(`https://api.github.com/repos/${repo}/contents/claude/ruleset.md?ref=main`, {
      headers: { authorization: "Bearer " + env.MODELS_TOKEN, accept: "application/vnd.github.raw", "user-agent": "rtranslator-relay" },
    });
    if (r.ok) {
      const t = await r.text();
      if (!cur || t.trim() !== String(cur.text || "").trim()) return t;
    }
  }
  if (!env.LOGS_TOKEN) return null;
  const repo = env.LOGS_REPO || "";
  const r = await fetch(`https://api.github.com/repos/${repo}/contents/reports/ruleset-proposal.md`, {
    headers: { authorization: "Bearer " + env.LOGS_TOKEN, accept: "application/vnd.github.raw", "user-agent": "rtranslator-relay" },
  });
  return r.ok ? await r.text() : null;
}

async function state(env) {
  const m = month();
  const s = await settings(env);
  const list = await env.RELAY.list({ prefix: "code:" });
  const people = [];
  const led = await ledgerOf(env).usage(m);   // counters live in the Ledger since the pre-beta fixes
  for (const k of list.keys) {
    const code = k.name.slice(5);
    const p = await getJSON(env, k.name, {});
    people.push({
      code,
      name: p.name || "",
      model: p.model || DEFAULT_MODEL,
      usd_month: p.usd_month ?? DEFAULT_LIMIT_USD,
      paused: !!p.paused,
      used_usd: led.codes[code] ? led.codes[code].used : parseFloat((await env.RELAY.get(`use:${m}:${code}`)) || "0"),
      calls: (led.codes[code] ? led.codes[code].calls : 0) + parseInt((await env.RELAY.get(`calls:${m}:${code}`)) || "0"),
      last_call: (led.codes[code] && led.codes[code].seen) || (await env.RELAY.get(`seen:${code}`)) || "",
      last_logs: (await env.RELAY.get(`logs:${code}`)) || "",
    });
  }
  people.sort((a, b) => a.name.localeCompare(b.name));
  return {
    month: m,
    settings: s,
    used_all_usd: led.all || parseFloat((await env.RELAY.get(`use:${m}:_all`)) || "0"),
    models: MODELS,
    people,
    requests: await requests(env),
    reports: await reports(env),
    help: await helpList(env),
    help_settings: HELP_SETTINGS,
    help_asks: HELP_ASKS,
  };
}

async function admin(request, env, path) {
  if (path === "/admin") return new Response(ADMIN_HTML, { headers: {
    "content-type": "text/html; charset=utf-8",
    "cache-control": "no-store",
    "x-frame-options": "DENY",
    "referrer-policy": "no-referrer",
    "x-content-type-options": "nosniff",
    // inline script and style are part of the page; nothing may be loaded from elsewhere or frame it
    "content-security-policy": "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; connect-src 'self'; img-src 'self' data:; frame-ancestors 'none'; base-uri 'none'; form-action 'self'",
  } });
  if (!env.RELAY_ADMIN_TOKEN || !sameString(request.headers.get("x-admin-token") || "", env.RELAY_ADMIN_TOKEN))
    return json({ error: "Wrong admin password." }, 401);
  if (path === "/admin/api/state") return json(await state(env));
  if (path === "/admin/api/chats") return json(await chatAdmin(env));
  if (path === "/admin/api/check") return json(await check(env, new URL(request.url).searchParams.get("name")));   // Gappa Chat: what's waiting, never text
  if (path === "/admin/api/keycheck") {
    // Is the Anthropic key accepted? (lists models: free, no tokens used). Never returns the key.
    const r = await fetch("https://api.anthropic.com/v1/models?limit=1", {
      headers: { "x-api-key": env.ANTHROPIC_API_KEY || "", "anthropic-version": "2023-06-01" },
    });
    let detail = "";
    if (!r.ok) detail = ((await r.json().catch(() => ({}))).error || {}).message || "";
    return json({ key_ok: r.ok, status: r.status, detail });
  }
  if (path === "/admin/api/ruleset" && request.method === "GET") {
    const cur = await getJSON(env, "ruleset:current", null);
    const versions = [];
    for (let v = cur ? cur.version : 0; v > 0 && versions.length < 10; v--) {
      const r = await getJSON(env, "ruleset:v" + v, null);
      if (r) versions.push({ version: r.version, updated: r.updated, note: r.note, chars: r.text.length });
    }
    return json({ current: cur, versions, proposal: await proposal(env) });
  }
  if (request.method !== "POST") return json({ error: "POST only" }, 405);
  const b = await readJson(request, 256 * 1024, {});
  if (b === TOO_BIG) return json({ error: "Request too large" }, 413);
  if (!b || typeof b !== "object" || Array.isArray(b)) return json({ error: "Bad JSON" }, 400);
  if (path === "/admin/api/person") {
    const code = b.code && (await env.RELAY.get("code:" + b.code)) !== null ? b.code : newCode();
    const old = await getJSON(env, "code:" + code, {});
    const p = {
      name: String(b.name ?? old.name ?? "").slice(0, 40),
      model: MODELS.includes(b.model) ? b.model : old.model || DEFAULT_MODEL,
      usd_month: Math.max(0, Math.min(100, Number(b.usd_month ?? old.usd_month ?? DEFAULT_LIMIT_USD))),
      paused: b.paused ?? old.paused ?? false,
    };
    await env.RELAY.put("code:" + code, JSON.stringify(p));
    await membersChanged(env, code, p);   // chat lists pick it up at once
    return json({ code, ...p });
  }
  if (path === "/admin/api/help") {
    const r = await helpAdmin(env, b);
    return json(r, r.error ? 400 : 200);
  }
  if (path === "/admin/api/report-done") {
    const r = await getJSON(env, "report:" + String(b.id || ""), null);
    if (!r) return json({ error: "No such report." }, 404);
    r.status = "done";
    r.done = new Date().toISOString();
    await env.RELAY.put("report:" + r.id, JSON.stringify(r), { expirationTtl: 30 * 86400 });
    return json({ ok: true });
  }
  if (path === "/admin/api/approve" || path === "/admin/api/deny") {
    const r = await getJSON(env, "req:" + b.id, null);
    if (!r) return json({ error: "No such request." }, 404);
    if (path === "/admin/api/deny") {
      r.status = "denied";
    } else {
      const code = newCode();
      const p = {
        name: r.name,
        model: MODELS.includes(b.model) ? b.model : DEFAULT_MODEL,
        usd_month: Math.max(0, Math.min(100, Number(b.usd_month ?? DEFAULT_LIMIT_USD))),
        paused: false,
      };
      await env.RELAY.put("code:" + code, JSON.stringify(p));
      r.status = "approved";
      r.code = code;
      await membersChanged(env, code, p);   // the new person shows in everyone's chats at once
    }
    r.updated = new Date().toISOString();
    await env.RELAY.put("req:" + b.id, JSON.stringify(r));
    return json({ ok: true, status: r.status });
  }
  if (path === "/admin/api/ruleset") {
    // {text, note}: new version; {rollback: N}: make version N current again (as a new version); {seed}: only when empty
    if (b.seed) {
      if (await env.RELAY.get("ruleset:current")) return json({ ok: true, seeded: false });
      return json({ ok: true, seeded: true, version: (await saveRuleset(env, String(b.text || ""), "first copy from the app")).version });
    }
    let text = b.text, note = b.note;
    if (b.rollback) {
      const old = await getJSON(env, "ruleset:v" + Number(b.rollback), null);
      if (!old) return json({ error: "No such version." }, 404);
      text = old.text;
      note = "rollback to v" + old.version;
    }
    if (b.proposal) {
      text = await proposal(env);
      if (!text) return json({ error: "No proposal." }, 404);
      note = "weekly proposal applied";
    }
    text = String(text || "");
    if (text.trim().length < 200 || text.length > 60000) return json({ error: "Ruleset must be 200 to 60000 characters." }, 400);
    const r = await saveRuleset(env, text, note);
    return json({ ok: true, version: r.version });
  }
  if (path === "/admin/api/delete") {
    await env.RELAY.delete("code:" + b.code);
    await membersChanged(env, b.code, null);
    return json({ ok: true });
  }
  if (path === "/admin/api/settings") {
    const s = await settings(env);
    if (b.all_paused !== undefined) s.all_paused = !!b.all_paused;
    if (b.downloads_paused !== undefined) s.downloads_paused = !!b.downloads_paused;
    if (b.app_hold !== undefined) s.app_hold = !!b.app_hold;
    if (b.downloads_need_approval !== undefined) s.downloads_need_approval = !!b.downloads_need_approval;
    if (b.total_usd_month !== undefined) s.total_usd_month = Math.max(0, Math.min(500, Number(b.total_usd_month)));
    await env.RELAY.put("settings", JSON.stringify(s));
    return json(s);
  }
  return json({ error: "not found" }, 404);
}

export default {
  async fetch(request, env, ctx) {
    const path = new URL(request.url).pathname.replace(/\/+$/, "") || "/";
    try {
      if (path.startsWith("/v1/")) {   // 12-18: remember each phone's last requests for /admin/api/check
        const res = await phoneRoute(request, env, ctx, path);
        ctx.waitUntil(noteActivity(request, env, path, res.status).catch(() => {}));
        return res;
      }
      if (path === "/admin" || path.startsWith("/admin/api/")) return await admin(request, env, path);
      if (path === "/privacy" && request.method === "GET") return privacyPage(env);   // public privacy policy URL
      if (path === "/") return new Response("RTranslator family relay is running.\n");
      return apiError(404, "not_found_error", "Not found.");
    } catch (e) {
      return apiError(500, "api_error", "Relay error: " + (e && e.message ? e.message : "unknown"));
    }
  },
};

/** The phone-facing routes (everything under /v1/). */
async function phoneRoute(request, env, ctx, path) {
    {
      if (path === "/v1/messages" && request.method === "POST") return await relay(request, env, ctx);
      if (path === "/v1/request" && (request.method === "POST" || request.method === "GET")) return await accessRequest(request, env);
      if (path === "/v1/ruleset" && request.method === "GET") return await rulesetForPhone(request, env);
      if ((path === "/v1/pack/manifest" || path === "/v1/pack/link" || path === "/v1/pack/file" || path === "/v1/app/latest" || path === "/v1/asr-fixes") && request.method === "GET")
        return await downloads(request, env, path, json, apiError, ledgerOf(env), settings, approvedPhone);
      if (path.startsWith("/v1/chat/")) return await chat(request, env, ctx, path, { json, apiError, approvedPhone, ledger: ledgerOf(env) });
      if (path.startsWith("/v1/logs/") && request.method === "PUT") return await logs(request, env, path.slice(9));
      if (path === "/v1/help") {
        const code = await approvedCode(request, env);
        const me = code && (await members(env)).find((m) => m.code === code);
        if (!me) return apiError(401, "authentication_error", "Not approved.");
        return await help(request, env, me, { json, apiError });
      }
      if (path === "/v1/report" && request.method === "POST") return await report(request, env);
      return apiError(404, "not_found_error", "Not found.");
    }
}

/** Who a phone request came from: "d:<request id>" (device token) or "c:<member id>" (family code); "" if neither. */
async function phoneKey(request) {
  const device = (request.headers.get("x-device-token") || "").trim();
  if (/^[A-Za-z0-9_-]{32,80}$/.test(device)) return "d:" + (await sha(device));
  const bearer = (request.headers.get("authorization") || "").replace(/^Bearer\s+/i, "");
  const code = (request.headers.get("x-api-key") || bearer || "").trim();
  if (code.startsWith("rtf-")) return "c:m" + (await hash(code));
  return "";
}

const knownPhones = new Map();   // who -> time last confirmed (per Worker instance)

async function noteActivity(request, env, path, status) {
  const who = await phoneKey(request);
  if (!who) return;
  // mr113 review (H2): activity is kept ONLY for a phone the relay knows (a recorded access request or a real family
  // code), whatever the answer was. Before, a made-up device token that got a 200 "none" or a 404 left a permanent
  // record each, without limit. One KV read per phone per 10 minutes per Worker instance.
  if (Date.now() - (knownPhones.get(who) || 0) > 600000) {
    const bearer = (request.headers.get("authorization") || "").replace(/^Bearer\s+/i, "");
    const code = (request.headers.get("x-api-key") || bearer || "").trim();
    const known = who.startsWith("d:") ? await env.RELAY.get("req:" + who.slice(2)) : await env.RELAY.get("code:" + code);
    if (!known) return;
    if (knownPhones.size > 500) knownPhones.clear();
    knownPhones.set(who, Date.now());
  }
  const p = path.startsWith("/v1/logs/") ? "/v1/logs" : path;   // the log path holds a name
  await ledgerOf(env).act(who, { t: new Date().toISOString(), path: request.method + " " + p, status });
}

/**
 * 12-18: GET /admin/api/check?name=Asha — everything about one person, for troubleshooting a phone: their access
 * requests (status, dates), their family entry (paused, last Claude call, push set up) and the last relay requests
 * from their phone(s). Never codes, tokens or message text. Empty name = everyone.
 */
async function check(env, name) {
  const q = String(name || "").trim().toLowerCase();
  const match = (n) => !q || String(n || "").toLowerCase().includes(q);
  const reqs = [];
  let cursor;
  do {
    const list = await env.RELAY.list({ prefix: "req:", cursor });
    for (const k of list.keys) {
      const r = await getJSON(env, k.name, null);
      if (r && match(r.name)) reqs.push(r);
    }
    cursor = list.list_complete ? undefined : list.cursor;
  } while (cursor);
  const people = [];
  const m = month();
  const led = await ledgerOf(env).usage(m);
  const codeList = await env.RELAY.list({ prefix: "code:" });
  for (const k of codeList.keys) {
    const code = k.name.slice(5);
    const p = await getJSON(env, k.name, {});
    if (!match(p.name)) continue;
    const id = "m" + (await hash(code));
    people.push({ name: p.name || "", paused: !!p.paused, member: id, code, last_claude_call: (led.codes[code] && led.codes[code].seen) || "",
      push_registered: !!(await env.RELAY.get("fcm:" + id)), lang: (await env.RELAY.get("chatlang:" + id)) || "" });
  }
  const whos = [...reqs.map((r) => "d:" + r.id), ...people.map((p) => "c:" + p.member)];
  const acts = await ledgerOf(env).acts(whos);
  return {
    asked: name || "(everyone)",
    settings: await settings(env),
    requests: reqs.map((r) => ({ name: r.name, status: r.status, created: r.created || "", updated: r.updated || "",
      linked_to: r.code ? (people.find((p) => p.code === r.code) || {}).name || "a family entry" : "", recent: acts["d:" + r.id] })),
    people: people.map((p) => ({ name: p.name, paused: p.paused, last_claude_call: p.last_claude_call, push_registered: p.push_registered,
      chat_language: p.lang, recent: acts["c:" + p.member] })),
  };
}

// ---------------------------------------------------------------- public privacy policy (Google Play needs a URL)

function esc(t) {
  return t.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;");
}

function inline(t) {
  return esc(t).replace(/\*\*(.+?)\*\*/g, "<strong>$1</strong>").replace(/\*(.+?)\*/g, "<em>$1</em>");
}

// Small Markdown subset: headings, paragraphs, "- " lists, pipe tables, bold, italics.
export function markdownToHtml(md) {
  const out = [];
  const lines = md.replace(/\r/g, "").split("\n");
  let i = 0;
  while (i < lines.length) {
    const l = lines[i];
    if (!l.trim()) { i++; continue; }
    const h = l.match(/^(#{1,3})\s+(.*)$/);
    if (h) { out.push(`<h${h[1].length}>${inline(h[2])}</h${h[1].length}>`); i++; continue; }
    if (l.startsWith("- ")) {
      out.push("<ul>");
      while (i < lines.length && lines[i].startsWith("- ")) { out.push(`<li>${inline(lines[i].slice(2))}</li>`); i++; }
      out.push("</ul>");
      continue;
    }
    if (l.startsWith("|")) {
      const rows = [];
      while (i < lines.length && lines[i].startsWith("|")) { rows.push(lines[i]); i++; }
      const cells = (r) => r.trim().replace(/^\||\|$/g, "").split("|").map((c) => c.trim());
      out.push("<table>");
      rows.forEach((r, k) => {
        if (/^\|[\s|:-]+\|$/.test(r.trim())) return;
        const tag = k === 0 ? "th" : "td";
        out.push("<tr>" + cells(r).map((c) => `<${tag}>${inline(c)}</${tag}>`).join("") + "</tr>");
      });
      out.push("</table>");
      continue;
    }
    const para = [];
    while (i < lines.length && lines[i].trim() && !/^(#|- |\|)/.test(lines[i])) { para.push(lines[i]); i++; }
    out.push(`<p>${inline(para.join(" "))}</p>`);
  }
  return out.join("\n");
}

function privacyPage(env) {
  const op = (env && env.OPERATOR_NAME) || "the relay operator (OPERATOR_NAME not set)";
  const contact = (env && env.OPERATOR_CONTACT) || "(OPERATOR_CONTACT not set)";
  let md = PRIVACY_MD.split("{{OPERATOR}}").join(op).split("{{CONTACT}}").join(contact);
  if (env && env.OPERATOR_NAME && env.OPERATOR_CONTACT) md = md.split("\n").filter((l) => !l.startsWith("*Operator:")).join("\n");
  const html = `<!DOCTYPE html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Gappa privacy policy</title><style>body{font-family:system-ui,sans-serif;max-width:46rem;margin:2rem auto;padding:0 1rem;line-height:1.5;color:#222}
table{border-collapse:collapse;width:100%}th,td{border:1px solid #ccc;padding:.4rem;text-align:left;vertical-align:top}h1{font-size:1.5rem}</style></head>
<body>${markdownToHtml(md)}</body></html>`;
  return new Response(html, { headers: { "content-type": "text/html; charset=utf-8", "cache-control": "public, max-age=3600" } });
}

// ---------------------------------------------------------------- admin page (phone-friendly)

const ADMIN_HTML = `<!DOCTYPE html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Family Claude relay</title>
<style>
 body{font:16px system-ui,sans-serif;margin:0;padding:16px;max-width:640px;margin:auto;color:#202124}
 h1{font-size:22px} .card{border:1px solid #dadce0;border-radius:12px;padding:12px;margin:10px 0}
 input,select,button{font:inherit;padding:8px;border-radius:8px;border:1px solid #dadce0}
 button{background:#1b6ef3;color:#fff;border:0;padding:9px 14px} button.light{background:#e3edfd;color:#1b6ef3}
 .row{display:flex;gap:8px;flex-wrap:wrap;align-items:center;margin:6px 0} .muted{color:#5f6368;font-size:14px}
 code{background:#f1f3f4;padding:3px 6px;border-radius:6px;font-size:15px} .bar{height:8px;background:#eee;border-radius:4px}
 .bar>div{height:8px;background:#1b6ef3;border-radius:4px} .over>div{background:#d93025}
</style></head><body>
<h1>Family Claude relay</h1>
<div id="login" class="card"><div class="row"><input id="tok" type="password" placeholder="Admin password" style="flex:1">
<button onclick="saveTok()">Open</button></div><div class="muted">Saved on this phone only.</div></div>
<div id="main" style="display:none">
 <div class="card"><b id="month"></b>: <span id="total"></span>
  <div class="row"><label>Family limit per month $ <input id="tlim" type="number" min="0" step="1" style="width:90px"></label>
  <button class="light" onclick="saveSettings()">Save</button></div>
  <div class="row"><label><input id="allp" type="checkbox" onchange="saveSettings()"> Pause Claude for everyone</label></div>
  <div class="row"><label><input id="dlp" type="checkbox" onchange="saveSettings()"> Pause model and app downloads</label></div>
  <div class="row"><label><input id="aph" type="checkbox" onchange="saveSettings()"> Hold app updates (sideloaded phones stay on their version; models still update)</label></div>
  <div class="row"><label><input id="dna" type="checkbox" onchange="saveSettings()"> Models only for approved phones (turn on once every phone has mr79 or newer: older phones can't download models while it's on)</label></div></div>
 <div id="reqs"></div>
 <div id="help"></div>
 <div id="reports"></div>
 <div class="card"><b>Claude ruleset</b> <span id="rsv" class="muted"></span>
  <div id="rsprop"></div>
  <details><summary>View / edit</summary><textarea id="rstext" style="width:100%;height:300px;font:13px monospace"></textarea>
  <div class="row"><input id="rsnote" placeholder="What changed (optional)" style="flex:1"><button onclick="saveRs()">Save as new version</button></div>
  <div id="rsvers" class="muted"></div></details></div>
 <div id="people"></div>
 <div class="card"><b>Gappa Chat</b> <span class="muted">(messages waiting on the relay; never their text)</span>
  <details ontoggle="if(this.open)loadChats()"><summary>Show</summary><div id="chats" class="muted">Loading…</div></details></div>
 <div class="card"><b>Add a person</b>
  <div class="row"><input id="nn" placeholder="Name" style="flex:1"><label>$ / month <input id="nl" type="number" value="3" min="0" style="width:70px"></label></div>
  <div class="row"><select id="nm"></select><button onclick="add()">Make code</button></div></div>
 <p class="muted">Send each person their code (for example on WhatsApp). On their phone: Settings › Claude mode › paste the code in the key box, then switch Claude mode on. A paused code, or one over its limit, simply falls back to the offline translator.</p>
</div>
<script>
let T=sessionStorage.getItem("relayAdmin")||"", S=null;
const api=(p,b)=>fetch("/admin/api/"+p,{method:b?"POST":"GET",headers:{"x-admin-token":T,"content-type":"application/json"},body:b?JSON.stringify(b):undefined}).then(async r=>{const j=await r.json();if(!r.ok)throw new Error(j.error||r.status);return j;});
async function loadChats(){const C=await api("chats");const el=document.getElementById("chats");
el.innerHTML="Kept up to "+C.keep_days+" days. Push: "+(C.push_configured?"on":"not set up yet")+(C.phones_with_push.length?" ("+C.phones_with_push.map(esc).join(", ")+")":"")+(C.last_push?"<br>Last push "+esc(C.last_push.at)+": sent "+C.last_push.sent+" of "+(C.last_push.with_token??"?")+(C.last_push.reason?" · "+esc(C.last_push.reason):"")+((C.last_push.errors||[]).length?" · "+esc(C.last_push.errors.join(" | ")):""):"")+"<br>"+
(C.chats.length?C.chats.map(c=>esc(c.name)+": "+c.waiting+" waiting"+(c.voice_notes?", "+c.voice_notes+" voice":"")+(c.oldest?", oldest "+esc(c.oldest.slice(0,16).replace("T"," ")):"")+", "+Math.round(c.bytes/1024)+" KB").join("<br>"):"No chats used yet.");}
function saveTok(){T=document.getElementById("tok").value.trim();sessionStorage.setItem("relayAdmin",T);load();}
function esc(s){return String(s).replace(/[&<>"]/g,c=>({"&":"&amp;","<":"&lt;",">":"&gt;",'"':"&quot;"}[c]));}
async function load(){try{S=await api("state");}catch(e){document.getElementById("login").style.display="";alert(e.message);return;}
 document.getElementById("login").style.display="none";document.getElementById("main").style.display="";
 document.getElementById("month").textContent=S.month;loadRs().catch(()=>{});
 document.getElementById("total").textContent="$"+S.used_all_usd.toFixed(2)+" used of $"+S.settings.total_usd_month;
 document.getElementById("tlim").value=S.settings.total_usd_month;document.getElementById("allp").checked=S.settings.all_paused;document.getElementById("dlp").checked=!!S.settings.downloads_paused;document.getElementById("aph").checked=!!S.settings.app_hold;document.getElementById("dna").checked=!!S.settings.downloads_need_approval;
 const opts=m=>S.models.map(x=>'<option'+(x===m?' selected':'')+'>'+x+'</option>').join("");
 document.getElementById("nm").innerHTML=opts("claude-sonnet-5-5");
 showReports();showHelp();
 document.getElementById("reqs").innerHTML=(S.requests||[]).map((r,i)=>'<div class="card" style="border:2px solid #1b6ef3"><b>Asks for Claude: '+esc(r.name)+'</b>'+
  (r.note?'<div class="muted">'+esc(r.note)+'</div>':'')+'<div class="muted">'+esc(r.created.slice(0,16).replace("T"," "))+' UTC</div>'+
  '<div class="row"><label>$ / month <input id="rl'+i+'" type="number" min="0" value="3" style="width:70px"></label><select id="rm'+i+'">'+opts("claude-sonnet-5-5")+'</select></div>'+
  '<div class="row"><button onclick="approve('+i+')">Approve</button><button class="light" onclick="deny('+i+')">Deny</button></div></div>').join("");
 document.getElementById("people").innerHTML=S.people.map((p,i)=>{const pct=Math.min(100,100*p.used_usd/Math.max(0.01,p.usd_month));
  return '<div class="card"><div class="row"><b style="flex:1">'+esc(p.name||"(no name)")+'</b>'+(p.paused?'<span class="muted">paused</span>':'')+'</div>'+
  '<div class="row"><code>'+esc(p.code)+'</code><button class="light" onclick="copy('+i+')">Copy</button></div>'+
  '<div class="muted">$'+p.used_usd.toFixed(2)+' of $'+p.usd_month+' this month, '+p.calls+' translations</div>'+
  '<div class="bar'+(pct>=100?' over':'')+'"><div style="width:'+pct+'%"></div></div>'+
  '<div class="row"><label>$ / month <input id="l'+i+'" type="number" min="0" value="'+p.usd_month+'" style="width:70px"></label><select id="m'+i+'">'+opts(p.model)+'</select></div>'+
  '<div class="row"><button class="light" onclick="save('+i+')">Save</button><button class="light" onclick="pause('+i+')">'+(p.paused?'Resume':'Pause')+'</button><button class="light" onclick="del('+i+')">Delete</button></div></div>';}).join("");}
async function add(){const n=document.getElementById("nn").value.trim();if(!n)return alert("Name?");
 await api("person",{name:n,usd_month:+document.getElementById("nl").value,model:document.getElementById("nm").value});document.getElementById("nn").value="";load();}
async function loadRs(){const R=await api("ruleset");RS=R;
 document.getElementById("rsv").textContent=R.current?("version "+R.current.version+", "+R.current.updated.slice(0,10)):"none yet";
 document.getElementById("rstext").value=R.current?R.current.text:"";
 document.getElementById("rsprop").innerHTML=R.proposal&&(!R.current||R.proposal.trim()!==R.current.text.trim())?'<div class="row"><span class="muted" style="flex:1">The weekly run proposed changes.</span><button onclick="showProp()">See</button><button onclick="applyProp()">Apply</button></div><pre id="prop" style="display:none;white-space:pre-wrap;font-size:12px"></pre>':"";
 document.getElementById("rsvers").innerHTML=R.versions.map(v=>'v'+v.version+' '+esc(v.updated.slice(0,16).replace("T"," "))+' '+esc(v.note||"")+(R.current&&v.version!==R.current.version?' <button class="light" onclick="rollRs('+v.version+')">Use this</button>':'')).join("<br>");}
let RS=null;
function showProp(){const p=document.getElementById("prop");p.textContent=RS.proposal;p.style.display="";}
async function applyProp(){if(confirm("Use the proposed ruleset for everyone?")){await api("ruleset",{proposal:true});loadRs();}}
async function saveRs(){await api("ruleset",{text:document.getElementById("rstext").value,note:document.getElementById("rsnote").value});loadRs();}
async function rollRs(v){if(confirm("Go back to version "+v+"?")){await api("ruleset",{rollback:v});loadRs();}}
function showReports(){const R=S.reports||[];document.getElementById("reports").innerHTML=R.length?'<div class="card" style="border:2px solid #f9a825"><b>Problem reports ('+R.length+')</b>'+
 R.map((r,i)=>'<div style="margin-top:10px"><b>'+esc(r.name)+'</b> · '+esc(r.kind)+' · <span class="muted">'+esc(r.at.slice(0,16).replace("T"," "))+' UTC, '+esc(r.version)+', '+esc(r.device)+(r.logs?', logs sent':'')+'</span>'+
 '<div style="white-space:pre-wrap">'+esc(r.text||"(no words)")+'</div><div class="row"><button class="light" onclick="repDone('+i+')">Done</button></div></div>').join("")+'</div>':"";}
const HS={waiting:"waiting for their phone",asked:"shown on their phone, waiting for their tap",applied:"done",declined:"they said no",undone:"they undid it",failed:"didn't work on their phone"};
const HV={"true":"On","false":"Off",en:"English",mr:"मराठी",normal:"Normal",large:"Large",xlarge:"Extra large",auto:"Automatic",on:"Always on",off:"Off",respectful:"Respectful (तुम्ही)",close:"Close (तू)",formal:"Formal (आपण)"};
const hv=v=>HV[v]||v, ago=t=>{const m=Math.round((Date.now()-t)/60000);return m<1?"just now":m<60?m+" min ago":Math.round(m/60)+" h ago";};
function showHelp(){const H=S.help||[];document.getElementById("help").innerHTML=H.map((h,i)=>{const left=Math.max(0,h.until-Date.now());
 const wait={};h.changes.forEach(c=>{if(c.key!=="ask"&&(c.state==="waiting"||c.state==="asked"))wait[c.key]=c;});
 return '<div class="card" style="border:2px solid #10605f"><b>'+esc(h.name)+' asks for setup help</b><div class="muted">'+esc(h.version)+', '+esc(h.device)+'. You can change these for another '+(left>3600000?Math.round(left/3600000)+' h':Math.ceil(left/60000)+' min')+'. Phone last heard from '+ago(h.seen)+'.</div>'+
 (h.missing.length?'<div class="row"><b>Missing on the phone:</b></div>'+h.missing.map(k=>'<div class="row"><span style="flex:1">'+esc(S.help_asks[k])+'</span><button class="light" onclick="helpAsk('+i+',\\''+k+'\\')">Ask them to allow it</button></div>').join(""):'')+
 '<details open><summary>Settings</summary>'+Object.keys(S.help_settings).map(k=>{const d=S.help_settings[k],v=h.values[k],id='h'+i+'_'+k,odd=d.normal!==undefined&&v!==undefined&&v!==d.normal;
  return '<div class="row"><label for="'+id+'" style="flex:1">'+esc(d.label)+(odd?' <span class="muted">(normally '+esc(hv(d.normal))+')</span>':'')+(wait[k]?'<br><span class="muted">'+esc(hv(wait[k].value))+': '+HS[wait[k].state]+'</span>':'')+'</label>'+
  (v===undefined?'<span class="muted">not on this phone</span>':d.values?'<select id="'+id+'" onchange="helpSet('+i+',\\''+k+'\\',this.value)">'+d.values.map(x=>'<option value="'+x+'"'+(x===v?' selected':'')+'>'+esc(hv(x))+'</option>').join("")+'</select>':
  '<input id="'+id+'" type="number" min="'+d.min+'" max="'+d.max+'" value="'+esc(v)+'" style="width:80px" onchange="helpSet('+i+',\\''+k+'\\',this.value)">')+'</div>';}).join("")+'</details>'+
 (h.changes.length?'<div class="muted" style="margin-top:8px">'+h.changes.slice(-12).reverse().map(c=>esc(c.key==="ask"?"Asked: "+S.help_asks[c.value]:S.help_settings[c.key].label+": "+hv(c.value))+' · '+HS[c.state]).join("<br>")+'</div>':'')+
 '<div class="row"><button class="light" onclick="load()">Refresh</button><button class="light" onclick="helpNormal('+i+')">Back to normal settings</button><button class="light" onclick="helpEnd('+i+')">End help</button></div></div>';}).join("");}
async function helpDo(b){try{await api("help",b);}catch(e){alert(e.message);}load();}
function helpSet(i,k,v){helpDo({member:S.help[i].member,set:{[k]:v}});}
function helpAsk(i,k){helpDo({member:S.help[i].member,ask:k});}
function helpEnd(i){if(confirm("End setup help for "+S.help[i].name+"?"))helpDo({member:S.help[i].member,end:true});}
function helpNormal(i){const h=S.help[i],set={};for(const k in S.help_settings){const n=S.help_settings[k].normal;if(n!==undefined&&h.values[k]!==undefined&&h.values[k]!==n)set[k]=n;}
 if(!Object.keys(set).length)return alert("Everything is on its normal setting already.");
 if(confirm("Change these back?\\n"+Object.keys(set).map(k=>S.help_settings[k].label+": "+hv(set[k])).join("\\n")))helpDo({member:h.member,set});}
async function repDone(i){await api("report-done",{id:S.reports[i].id});load();}
async function approve(i){const r=S.requests[i];await api("approve",{id:r.id,usd_month:+document.getElementById("rl"+i).value,model:document.getElementById("rm"+i).value});load();}
async function deny(i){const r=S.requests[i];if(confirm("Deny "+r.name+"?"))await api("deny",{id:r.id});load();}
async function save(i){const p=S.people[i];await api("person",{code:p.code,usd_month:+document.getElementById("l"+i).value,model:document.getElementById("m"+i).value});load();}
async function pause(i){const p=S.people[i];await api("person",{code:p.code,paused:!p.paused});load();}
async function del(i){const p=S.people[i];if(confirm("Delete "+(p.name||p.code)+"? Their code stops working."))await api("delete",{code:p.code});load();}
async function saveSettings(){await api("settings",{total_usd_month:+document.getElementById("tlim").value,all_paused:document.getElementById("allp").checked,downloads_paused:document.getElementById("dlp").checked,app_hold:document.getElementById("aph").checked,downloads_need_approval:document.getElementById("dna").checked});load();}
function copy(i){navigator.clipboard.writeText(S.people[i].code).then(()=>alert("Copied"));}
if(T)load();
</script></body></html>`;

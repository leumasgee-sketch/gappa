/*
 * Model packs and app updates through the relay (pre-beta review items 4 and 6).
 *
 * Before: every APK carried a GitHub token that could read the whole private source repo. Now the token lives only
 * in the relay (Worker secret MODELS_TOKEN, set from the repo secret MODELS_READ_TOKEN), and phones ask the relay for:
 *   GET /v1/pack/manifest                  models/family-latest.json (which pack is current)
 *   GET /v1/pack/link?tag=packs-…&asset=…  a short-lived download link for one model-pack file
 *   GET /v1/pack/file?tag=…&asset=…  mr106: the same file streamed through Cloudflare (for networks that can't reach GitHub)
 *   GET /v1/app/latest                     the newest APK: {version, name, size, sha256, url} (url = short-lived link)
 * The links point straight at GitHub's file storage and carry no token; the big download never passes through the
 * Worker. Only release assets of tags starting "packs-" and the latest app release can be reached: no source code.
 * Rate-limited per network address; the owner can stop all downloads with the admin page's "Pause downloads".
 */

const GH = "https://api.github.com/repos/";

function ghHeaders(env, accept) {
  return {
    authorization: "Bearer " + env.MODELS_TOKEN,
    accept: accept || "application/vnd.github+json",
    "x-github-api-version": "2022-11-28",
    "user-agent": "rtranslator-relay",
  };
}

/** The short-lived storage link for a release asset (GitHub answers the asset URL with a redirect). */
async function assetLink(env, apiUrl) {
  const r = await fetch(apiUrl, { headers: ghHeaders(env, "application/octet-stream"), redirect: "manual" });
  const loc = r.headers.get("location");
  if (r.status >= 300 && r.status < 400 && loc) return loc;
  throw new Error("asset link: GitHub " + r.status);
}

/** The name the owner gave this phone on the admin page: a family code's person, or an approved access request's name. */
async function phoneName(env, who) {
  const get = async (k) => { try { const v = await env.RELAY.get(k); return v ? JSON.parse(v) : null; } catch (e) { return null; } };
  if (who.startsWith("rtf-")) return String(((await get("code:" + who)) || {}).name || "");
  if (!who.startsWith("d")) return "";
  const r = (await get("req:" + who.slice(1))) || {};
  // an approved request is linked to a family code: that person's name is the one on the admin page and in the logs
  const p = r.code ? await get("code:" + r.code) : null;
  return String((p && p.name) || r.name || "");
}

export async function downloads(request, env, path, json, apiError, ledger, settings, approvedPhone) {
  if (!env.MODELS_TOKEN) return apiError(503, "api_error", "Downloads are not set up on the relay.");
  const s = await settings(env);
  if (s.downloads_paused) return apiError(403, "permission_error", "Downloads are paused.");
  // mr79 (review of mr75): the family pack and the fix list hold family names. With "Models only for approved phones"
  // on (admin page), they need a family code or an approved device token. The app download stays open: the APK holds
  // no family data, and old sideloaded phones need it to update.
  if (s.downloads_need_approval && path !== "/v1/app/latest" && !(await approvedPhone(request, env)))
    return apiError(401, "authentication_error", "This phone isn't approved yet. Ask the owner for access first.");
  const ip = request.headers.get("cf-connecting-ip") || "?";
  if (!(await ledger.allow("ip:" + ip, 120, 3600))) return apiError(429, "rate_limit_error", "Too many downloads from this network. Try again in an hour.");
  const repo = env.MODELS_REPO || "";
  const url = new URL(request.url);

  if (path === "/v1/pack/manifest") {
    // 2026-12-16 (owner chose): a test pack goes to named testers before everyone.
    // models/family-test.json = a normal manifest plus "testers": ["alex", ...] (start of the person's name on
    // the admin page, any case). Everyone else, and testers once that file is gone, get models/family-latest.json.
    const who = await approvedPhone(request, env);
    if (who) {
      const t = await fetch(`${GH}${repo}/contents/models/family-test.json?ref=main`, { headers: ghHeaders(env, "application/vnd.github.raw") });
      if (t.ok) {
        try {
          const m = JSON.parse(await t.text());
          const name = (await phoneName(env, who)).toLowerCase();
          if (name && (m.testers || []).some((x) => x && name.startsWith(String(x).toLowerCase()))) {
            delete m.testers;
            return new Response(JSON.stringify(m), { headers: { "content-type": "application/json", "cache-control": "no-store" } });
          }
        } catch (e) { /* a broken test file never blocks the normal pack */ }
      }
    }
    const r = await fetch(`${GH}${repo}/contents/models/family-latest.json?ref=main`, { headers: ghHeaders(env, "application/vnd.github.raw") });
    if (!r.ok) return apiError(502, "api_error", "Pack list unavailable (" + r.status + ").");
    return new Response(await r.text(), { headers: { "content-type": "application/json", "cache-control": "no-store" } });
  }

  if (path === "/v1/asr-fixes") {
    // mr70: the weekly run's list of repeated mishearings (lang, heard, fixed); small, plain text
    const r = await fetch(`${GH}${repo}/contents/models/asr-fixes.txt?ref=main`, { headers: ghHeaders(env, "application/vnd.github.raw") });
    if (r.status === 404) return apiError(404, "not_found_error", "No fix list yet.");
    if (!r.ok) return apiError(502, "api_error", "Fix list unavailable (" + r.status + ").");
    return new Response(await r.text(), { headers: { "content-type": "text/plain; charset=utf-8", "cache-control": "no-store" } });
  }

  if (path === "/v1/pack/link") {
    const tag = url.searchParams.get("tag") || "", asset = url.searchParams.get("asset") || "";
    if (!/^packs-[A-Za-z0-9._-]{1,60}$/.test(tag) || !/^[A-Za-z0-9._-]{1,120}$/.test(asset))
      return apiError(400, "invalid_request_error", "Bad pack name.");
    const rel = await fetch(`${GH}${repo}/releases/tags/${tag}`, { headers: ghHeaders(env) });
    if (!rel.ok) return apiError(404, "not_found_error", "No such pack.");
    const a = ((await rel.json()).assets || []).find((x) => x.name === asset);
    if (!a) return apiError(404, "not_found_error", "No such pack file.");
    return json({ url: await assetLink(env, a.url), size: a.size });
  }

  if (path === "/v1/pack/file") {
    // mr106 (12-18): one tester's network got the GitHub link but almost no bytes from GitHub's file storage
    // (0.00 of 1.64 GB). This streams the same file through Cloudflare instead: the phone talks only to the relay,
    // the Worker fetches from GitHub and passes the bytes on untouched (Range passes through, so drops resume).
    // The app tries GitHub first and switches here when the download stalls.
    const tag = url.searchParams.get("tag") || "", asset = url.searchParams.get("asset") || "";
    if (!/^packs-[A-Za-z0-9._-]{1,60}$/.test(tag) || !/^[A-Za-z0-9._-]{1,120}$/.test(asset))
      return apiError(400, "invalid_request_error", "Bad pack name.");
    const rel = await fetch(`${GH}${repo}/releases/tags/${tag}`, { headers: ghHeaders(env) });
    if (!rel.ok) return apiError(404, "not_found_error", "No such pack.");
    const a = ((await rel.json()).assets || []).find((x) => x.name === asset);
    if (!a) return apiError(404, "not_found_error", "No such pack file.");
    const h = {};
    const range = request.headers.get("range");
    if (range && /^bytes=\d+-\d*$/.test(range)) h.range = range;
    const r = await fetch(await assetLink(env, a.url), { headers: h });
    if (r.status !== 200 && r.status !== 206) return apiError(502, "api_error", "Pack storage answered " + r.status + ".");
    const out = new Headers({ "content-type": "application/octet-stream", "cache-control": "no-store" });
    for (const k of ["content-length", "content-range", "accept-ranges", "etag"]) { const v = r.headers.get(k); if (v) out.set(k, v); }
    return new Response(r.body, { status: r.status, headers: out });
  }

  if (path === "/v1/app/latest") {
    // recheck item 15: the owner can hold app updates (models keep flowing) while a new build is tried on one phone
    if (s.app_hold) return apiError(403, "permission_error", "App updates are on hold.");
    const rel = await fetch(`${GH}${repo}/releases/latest`, { headers: ghHeaders(env) });
    if (!rel.ok) return apiError(502, "api_error", "No app release (" + rel.status + ").");
    const r = await rel.json();
    const a = (r.assets || []).find((x) => /\.apk$/i.test(x.name));
    if (!a) return apiError(404, "not_found_error", "No APK in the latest release.");
    // tag v2.1.5-mr.58 -> version "2.1.5-mr.58"
    const sha256 = String(a.digest || "").startsWith("sha256:") ? a.digest.slice(7) : "";
    return json({ version: String(r.tag_name || "").replace(/^v/, ""), name: a.name, size: a.size, sha256, url: await assetLink(env, a.url) });
  }
  return apiError(404, "not_found_error", "Not found.");
}

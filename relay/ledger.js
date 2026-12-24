/*
 * Ledger: the relay's spend counters and rate limits, in ONE Durable Object (pre-beta review items 2 and 10).
 *
 * KV allows about one write per second per key and is eventually consistent, so two phones calling at the same
 * moment could each read the old total and one of the adds was lost; when a write failed the spend simply wasn't
 * counted. A Durable Object runs one request at a time with strongly consistent storage, so every add counts.
 *
 * Spend works as reserve -> settle: before a Claude call the relay reserves the most that call can cost (input size
 * + max_tokens at the model's price). The call is refused if used + reserved + this estimate would pass the person's
 * or the family's monthly limit, so many calls at once can't overshoot. After the answer the reservation is replaced
 * by the real cost. Reservations older than 10 minutes are dropped (a call that died never settled).
 *
 * Storage keys: u:<month>:<code> = {used, calls, seen}, u:<month>:_all = {used}, r:<id> = reservation,
 * rl:<key>:<window> = hit count (expires with its window).
 */
import { DurableObject } from "cloudflare:workers";

const RESERVATION_MS = 10 * 60 * 1000;

export class Ledger extends DurableObject {
  async _rec(key) {
    return (await this.ctx.storage.get(key)) || { used: 0, calls: 0, seen: "" };
  }

  async _reserved(month, code) {
    const now = Date.now();
    const all = await this.ctx.storage.list({ prefix: "r:" });
    let mine = 0, total = 0;
    const stale = [];
    for (const [k, r] of all) {
      if (now - r.at > RESERVATION_MS) { stale.push(k); continue; }
      if (r.month !== month) continue;
      total += r.usd;
      if (r.code === code) mine += r.usd;
    }
    if (stale.length) await this.ctx.storage.delete(stale);
    return { mine, total };
  }

  /** Fixed-window rate limit: true when this hit is allowed. */
  async _hit(key, limit, windowSec) {
    const w = Math.floor(Date.now() / 1000 / windowSec);
    const k = `rl:${key}:${windowSec}:${w}`;
    const n = ((await this.ctx.storage.get(k)) || 0) + 1;
    await this.ctx.storage.put(k, n);
    // old windows: removed lazily by the alarm
    const a = await this.ctx.storage.getAlarm();
    if (a === null) await this.ctx.storage.setAlarm(Date.now() + 3600 * 1000);
    return n <= limit;
  }

  async alarm() {
    const now = Math.floor(Date.now() / 1000);
    const old = [];
    for (const [k] of await this.ctx.storage.list({ prefix: "rl:" })) {
      const parts = k.split(":");
      const windowSec = parseInt(parts[parts.length - 2]), idx = parseInt(parts[parts.length - 1]);
      if ((idx + 1) * windowSec < now - 60) old.push(k);
    }
    for (let i = 0; i < old.length; i += 128) await this.ctx.storage.delete(old.slice(i, i + 128));
    // mr113 review: activity of phones not heard from for 90 days goes (the lists had no expiry)
    const gone = [], cutoff = new Date(Date.now() - 90 * 86400 * 1000).toISOString();
    for (const [k, l] of await this.ctx.storage.list({ prefix: "a:" })) {
      const last = Array.isArray(l) && l.length ? l[l.length - 1] : null;
      if (!last || String(last.t || "") < cutoff) gone.push(k);
    }
    for (let i = 0; i < gone.length; i += 128) await this.ctx.storage.delete(gone.slice(i, i + 128));
    await this.helpAll();   // drops setup help requests a week after they ended
    if ((await this.ctx.storage.list({ prefix: "rl:", limit: 1 })).size) await this.ctx.storage.setAlarm(Date.now() + 3600 * 1000);
  }

  /** Generic limiter for other endpoints (logs, downloads). */
  async allow(key, limit, windowSec) {
    return this._hit(key, limit, windowSec);
  }

  /**
   * Before a Claude call. seed = what KV said this code (and the family) had used this month, taken only the first
   * time this month is seen here (the counters moved from KV to the Ledger mid-month).
   * Returns {ok:true, id} or {ok:false, reason, status}.
   */
  async reserve({ code, month, limitUsd, familyLimitUsd, estimate, seedUsed, seedAll, perMinute = 20, perDay = 400 }) {
    if (!(await this._hit("m:" + code, perMinute, 60))) return { ok: false, status: 429, reason: "Too many translations in a minute. Wait a moment." };
    if (!(await this._hit("d:" + code, perDay, 86400))) return { ok: false, status: 429, reason: "Too many translations today." };
    const keyMine = `u:${month}:${code}`, keyAll = `u:${month}:_all`;
    let mine = await this.ctx.storage.get(keyMine);
    if (!mine) { mine = { used: seedUsed || 0, calls: 0, seen: "" }; await this.ctx.storage.put(keyMine, mine); }
    let all = await this.ctx.storage.get(keyAll);
    if (!all) { all = { used: seedAll || 0 }; await this.ctx.storage.put(keyAll, all); }
    const r = await this._reserved(month, code);
    if (mine.used + r.mine + estimate > limitUsd) return { ok: false, status: 403, reason: "Monthly limit reached for this code." };
    if (all.used + r.total + estimate > familyLimitUsd) return { ok: false, status: 403, reason: "Monthly family limit reached." };
    const id = crypto.randomUUID();
    await this.ctx.storage.put("r:" + id, { code, month, usd: estimate, at: Date.now() });
    return { ok: true, id };
  }

  /** After the call: drop the reservation, add the real cost (0 when the call failed). */
  async settle({ id, code, month, usd }) {
    await this.ctx.storage.delete("r:" + id);
    const keyMine = `u:${month}:${code}`, keyAll = `u:${month}:_all`;
    const mine = await this._rec(keyMine);
    const all = (await this.ctx.storage.get(keyAll)) || { used: 0 };
    mine.used += usd;
    if (usd > 0) mine.calls += 1;
    mine.seen = new Date().toISOString();
    all.used += usd;
    await this.ctx.storage.put({ [keyMine]: mine, [keyAll]: all });
    return { used: mine.used };
  }

  /**
   * 12-18 (owner request): the last few relay requests per phone, kept here and
   * not in KV (KV's free plan allows 1,000 writes a day). e = {t, path, status, note}; never message text or codes.
   */
  async act(who, e) {
    const k = "a:" + who;
    const l = (await this.ctx.storage.get(k)) || [];
    const last = l[l.length - 1];
    // a phone polling the same thing with the same answer: bump the count instead of filling the list
    if (last && last.path === e.path && last.status === e.status) { last.n = (last.n || 1) + 1; last.t = e.t; }
    else l.push(e);
    while (l.length > 25) l.shift();
    await this.ctx.storage.put(k, l);
  }

  /**
   * 12-18 (scaling check): small status notes that change often (e.g. the last chat push result, written on every
   * message). Kept here: KV's free plan allows only 1,000 writes a day, this storage has no such daily cap.
   */
  /** mr113 (review M2): the family list lives here, so two admin changes at once can't overwrite each other. */
  async rosterGet() {
    return (await this.ctx.storage.get("roster")) || null;
  }

  async rosterSet(list) {
    await this.ctx.storage.put("roster", list);
    return list;
  }

  /** Add / replace (entry) or remove (null) one code. Null when the roster was never seeded. */
  async rosterChange(code, entry) {
    const cur = await this.ctx.storage.get("roster");
    if (!cur) return null;
    const all = cur.filter((m) => m.code !== code);
    if (entry) all.push(entry);
    await this.ctx.storage.put("roster", all);
    return all;
  }

  async setNote(key, value) {
    await this.ctx.storage.put("n:" + key, value);
  }

  async getNote(key) {
    return (await this.ctx.storage.get("n:" + key)) || null;
  }

  // ---------------------------------------------------------------------------------------------- setup help
  // owner 12-26 (help.js): one session per person, "h:<member>". id null = the admin page.

  async helpOpen(s) {
    await this.ctx.storage.put("h:" + s.member, s);
  }

  async helpGet(member, id) {
    const s = await this.ctx.storage.get("h:" + member);
    return s && (id === null || s.id === id) ? s : null;
  }

  async _helpLive(member, id) {
    const s = await this.helpGet(member, id);
    return s && !s.ended && s.until > Date.now() ? s : null;
  }

  async helpEnd(member, id, why) {
    const s = await this._helpLive(member, id);
    if (!s) return false;
    s.ended = why;
    await this.ctx.storage.put("h:" + member, s);
    return true;
  }

  /** A newer change of the same setting replaces one the phone hasn't fetched yet. */
  async helpChange(member, add) {
    const s = await this._helpLive(member, null);
    if (!s) return null;
    if (s.changes.length + add.length > 200) return { full: true };
    for (const c of add) {
      s.changes = s.changes.filter((x) => !(x.state === "waiting" && x.key === c.key && (c.key !== "ask" || x.value === c.value)));
      s.last = (s.last || 0) + 1;
      s.changes.push({ n: s.last, key: c.key, value: c.value, at: Date.now(), state: "waiting" });
    }
    await this.ctx.storage.put("h:" + member, s);
    return { ok: true };
  }

  async helpReport(member, id, results, values, missing) {
    const s = await this._helpLive(member, id);
    if (!s) return false;
    for (const r of results) {
      const c = s.changes.find((x) => x.n === r.n);
      if (c) c.state = r.state;
    }
    s.values = values;
    s.missing = missing;
    s.seen = Date.now();
    await this.ctx.storage.put("h:" + member, s);
    return true;
  }

  async helpAll() {
    const out = [], old = [];
    for (const [k, s] of await this.ctx.storage.list({ prefix: "h:" })) {
      if (s.until < Date.now() - 7 * 86400 * 1000) old.push(k); else out.push(s);
    }
    if (old.length) await this.ctx.storage.delete(old);
    return out;
  }

  // ---------------------------------------------------------------------------------------------- chat groups
  // mr109 review: groups lived in one KV key (read-modify-write, eventually consistent), so two edits at once could
  // wipe each other out and a new group could be missing for a minute in another Worker instance. They live here now:
  // this object runs one request at a time and its storage is consistent. KV "chatgroups:all" seeds it once.

  async groupsAll() {
    if (!(await this.ctx.storage.get("gseeded"))) return null;
    const out = [];
    for (const [, g] of await this.ctx.storage.list({ prefix: "g:" })) out.push(g);
    return out;
  }

  async groupsSeed(list) {
    if (await this.ctx.storage.get("gseeded")) return;
    for (const g of list || []) if (g && g.id) await this.ctx.storage.put("g:" + g.id, g);
    await this.ctx.storage.put("gseeded", true);
  }

  async groupCreate(g, maxPerMaker) {
    let mine = 0;
    for (const [, x] of await this.ctx.storage.list({ prefix: "g:" })) if (x.by === g.by) mine++;
    if (mine >= maxPerMaker) return { error: [429, "rate_limit_error", "Too many groups."] };
    await this.ctx.storage.put("g:" + g.id, g);
    return { group: g };
  }

  /** b = {name, add, remove}; ids = everyone on the admin page now. */
  async groupEdit(id, me, b, ids, maxGroup) {
    const g = await this.ctx.storage.get("g:" + id);
    if (!g || !g.members.includes(me)) return { error: [404, "not_found_error", "No such group."] };
    if (b.name !== undefined) {
      const name = String(b.name || "").replace(/[\u0000-\u001f<>]/g, "").trim().slice(0, 40);
      if (name) g.name = name;
    }
    const joined = Date.now();
    for (const x of Array.isArray(b.add) ? b.add.map(String) : []) {
      if (!ids.includes(x)) return { error: [400, "invalid_request_error", "Unknown person."] };
      if (!g.members.includes(x)) g.members.push(x);
    }
    if (g.members.length > maxGroup) return { error: [400, "invalid_request_error", "Too many people."] };
    for (const x of Array.isArray(b.remove) ? b.remove.map(String) : []) {
      if (x !== me && g.by !== me) return { error: [403, "permission_error", "Only the group's maker can remove people."] };
      g.members = g.members.filter((y) => y !== x);
    }
    if (!g.members.some((x) => ids.includes(x))) {
      await this.ctx.storage.delete("g:" + id);
      return { deleted: true, group: g, at: joined };
    }
    await this.ctx.storage.put("g:" + id, g);
    return { group: g, at: joined };
  }

  /** who -> list, for the admin check. */
  async acts(whos) {
    const out = {};
    for (const w of whos) out[w] = (await this.ctx.storage.get("a:" + w)) || [];
    return out;
  }

  /** For the admin page: {codes: {code: {used, calls, seen}}, all}. */
  async usage(month) {
    const out = {};
    let total = 0;
    for (const [k, v] of await this.ctx.storage.list({ prefix: `u:${month}:` })) {
      const code = k.slice(`u:${month}:`.length);
      if (code === "_all") total = v.used;
      else out[code] = v;
    }
    return { codes: out, all: total };
  }
}

// Reads a request body while counting the bytes that actually arrive, and stops as soon as there are more than
// `max` (a missing or wrong Content-Length can't get a bigger body past it). Returns null when too big.
export async function readBytes(request, max) {
  if (!request.body) return new Uint8Array(0);
  const declared = parseInt(request.headers.get("content-length") || "-1");
  if (declared > max) return null;
  const reader = request.body.getReader();
  const parts = [];
  let n = 0;
  for (;;) {
    const { done, value } = await reader.read();
    if (done) break;
    n += value.byteLength;
    if (n > max) {
      try { await reader.cancel(); } catch (e) {}
      return null;
    }
    parts.push(value);
  }
  const out = new Uint8Array(n);
  let at = 0;
  for (const p of parts) { out.set(p, at); at += p.byteLength; }
  return out;
}

export async function readText(request, max) {
  const b = await readBytes(request, max);
  return b === null ? null : new TextDecoder().decode(b);
}

// JSON body of at most `max` bytes: the parsed value, `fallback` when it isn't JSON, or TOO_BIG.
export const TOO_BIG = Symbol("too big");
export async function readJson(request, max, fallback) {
  const t = await readText(request, max);
  if (t === null) return TOO_BIG;
  try { return JSON.parse(t); } catch (e) { return fallback; }
}

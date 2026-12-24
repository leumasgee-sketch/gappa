/*
 * Gappa 12-20 (owner request): on a Fire tablet Google push never reaches apps, so calls
 * never rang there. While Gappa is on screen it now keeps one connection per one-to-one chat open to the relay
 * (GET /v1/chat/live). A ring for this phone comes over it as well as by push, so any phone with Gappa open rings,
 * push or no push. CallRing drops the second copy ("already ringing"). New-message notes over it trigger a sync too,
 * so open chats update at once. Closed when Gappa leaves the screen (Global.onStop), unless Stay connected holds it
 * open (StayConnected: phones where Google push never arrives). Then group chats connect too, and a new-message note
 * runs the same fetch-and-notify as a push.
 * Licensed under the Apache License, Version 2.0.
 */
package nie.translator.rtranslator.chat;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import nie.translator.rtranslator.cloud.ClaudeKey;
import nie.translator.rtranslator.cloud.ClaudeTranslator;
import nie.translator.rtranslator.family.AccessRequest;
import nie.translator.rtranslator.tools.Diagnostics;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;

public final class LiveLink {
    private LiveLink() {
    }

    private static final Map<String, WebSocket> open = new HashMap<>();
    private static Handler main;

    private static synchronized Handler main() {   // lazy: unit tests have no main looper
        if (main == null) main = new Handler(Looper.getMainLooper());
        return main;
    }
    private static volatile boolean on, screen, held;
    // mr121 (review S1): per-chat retry state. Transient failures back off 15 s, 30 s, 1 min ... up to 10 min (with
    // jitter); a refusal (401/403/404: not approved, removed from the chat, chat gone) waits an hour or until the chat
    // list changes; 429 honours Retry-After. One reconnect timer for the whole phone.
    private static final Map<String, Integer> fails = new HashMap<>();
    private static final Map<String, Long> notBefore = new HashMap<>();
    // mr123: chats whose link is up now, and when the others were last up (screens poll slowly while messages arrive here)
    private static final java.util.Set<String> up = new java.util.HashSet<>();
    private static final Map<String, Long> lastUp = new HashMap<>();
    static final long GRACE_MS = 2 * 60_000;
    private static long timerAt;
    static final long FIRST_RETRY_MS = 15_000, MAX_RETRY_MS = 10 * 60_000, REFUSED_MS = 60 * 60_000;
    /** mr128: the relay closes a link after an hour so its access is checked again: not a failure, reconnect at once. */
    static final int RECHECK = 4001;
    private static OkHttpClient http;

    private static synchronized OkHttpClient http() {
        if (http == null)
            http = new OkHttpClient.Builder().pingInterval(60, TimeUnit.SECONDS).connectTimeout(10, TimeUnit.SECONDS).readTimeout(0, TimeUnit.SECONDS).build();
        return http;
    }

    /** Gappa came on screen. */
    public static void start(Context c) {
        if (!nie.translator.rtranslator.BuildConfig.CALLS) return;
        screen = true;
        on = true;
        final Context app = c.getApplicationContext();
        StayConnected.apply(app);   // Android lets a foreground service start now that Gappa is on screen
        Chat.io.execute(() -> connectAll(app));
    }

    /** Stay connected started or stopped: keep the connections open with Gappa closed. */
    static void hold(Context c, boolean h) {
        final Context app = c.getApplicationContext();
        held = h;
        if (h) {
            on = true;
            Chat.io.execute(() -> connectAll(app));
        } else if (!screen) {
            closeAll();
        }
    }

    /** The chat list changed (approved, new chat): connect any chat not yet connected, if on screen. */
    static void roomsChanged(Context app) {
        synchronized (LiveLink.class) {   // a refused chat may be allowed now
            notBefore.clear();
            fails.clear();
        }
        if (on) connectAll(app);
    }

    /** Gappa left the screen. */
    public static void stop() {
        screen = false;
        if (!held) closeAll();
    }

    private static synchronized void closeAll() {
        on = false;
        main().removeCallbacksAndMessages(null);
        timerAt = 0;
        fails.clear();
        notBefore.clear();
        for (WebSocket w : open.values()) {
            try {
                w.close(1000, null);
            } catch (Throwable ignored) {
            }
        }
        open.clear();
        up.clear();
        lastUp.clear();
    }

    /**
     * mr123 (Cloudflare 12-22: a tablet without push, left on Chats, asked every 10 s and used most of the relay's daily
     * limit): true when every chat's new messages reach this phone over its live link. A link lost under two minutes ago
     * still counts: it reconnects, and the relay's "hello" then says what was missed.
     */
    static boolean carriesAll(Context c) {
        List<String> ids = new ArrayList<>();
        for (Chat.Room r : Chat.rooms(c.getApplicationContext())) ids.add(r.id);
        synchronized (LiveLink.class) {
            return on && covers(ids, up, lastUp, android.os.SystemClock.elapsedRealtime());
        }
    }

    static boolean covers(Collection<String> chats, Collection<String> up, Map<String, Long> lastUp, long now) {
        if (chats.isEmpty()) return false;
        for (String id : chats) {
            if (up.contains(id)) continue;
            Long t = lastUp.get(id);
            if (t == null || now - t >= GRACE_MS) return false;
        }
        return true;
    }

    private static synchronized void connectAll(Context app) {
        if (!on) return;
        try {
            if (!Chat.available(app)) return;
            long now = android.os.SystemClock.elapsedRealtime();
            for (Chat.Room r : Chat.rooms(app)) {
                if (open.containsKey(r.id)) continue;
                Long nb = notBefore.get(r.id);
                if (nb != null && nb > now) {
                    schedule(app, nb);
                    continue;
                }
                // on screen: calls are one-to-one only; mr123: a phone without push also gets its groups' messages here
                if (!held && Push.on(app) && (r.group() || r.members.size() != 2)) continue;
                connect(app, r.id);
            }
        } catch (Throwable e) {
            new Diagnostics.Row("call").note("live link failed: " + e.getClass().getSimpleName()).log();
        }
    }

    private static void connect(final Context app, final String chat) {
        String relay = ClaudeTranslator.callRelayUrl(app);   // the relay that rings (the test relay while calls are new)
        String key = ClaudeKey.get(app);
        if (!relay.startsWith("https://") || !ClaudeTranslator.isFamilyCode(key)) return;
        Request req = new Request.Builder()
                .url(relay + "/v1/chat/live?chat=" + ChatApi.enc(chat))
                .header("x-api-key", key)
                .header("x-device-token", AccessRequest.deviceToken(app))
                .build();
        WebSocket w = http().newWebSocket(req, new WebSocketListener() {
            @Override
            public void onOpen(WebSocket ws, Response resp) {
                synchronized (LiveLink.class) {
                    if (open.get(chat) != ws) return;
                    fails.remove(chat);
                    notBefore.remove(chat);
                    up.add(chat);
                }
            }

            @Override
            public void onMessage(WebSocket ws, String text) {
                synchronized (LiveLink.class) {   // review M5/S1: a replaced or closed link's late messages are ignored
                    if (open.get(chat) != ws) return;
                }
                try {
                    JSONObject o = new JSONObject(text);
                    String t = o.optString("t");
                    if ("call".equals(t)) {
                        Map<String, String> d = new HashMap<>();
                        for (Iterator<String> it = o.keys(); it.hasNext(); ) {
                            String k = it.next();
                            d.put(k, o.optString(k));
                        }
                        if (d.get("chat") == null || d.get("chat").isEmpty()) d.put("chat", chat);
                        new Diagnostics.Row("call").note("ring over live link (" + d.get("act") + ")").log();
                        CallRing.push(app, d);
                    } else if ("help".equals(t) || "helpask".equals(t)) {   // mr131: setup help
                        final String who = o.optString("name");
                        new Thread(() -> SetupHelp.wake(app, t, who), "setup-help").start();
                    } else if ("new".equals(t) || "hello".equals(t)) {
                        // mr118 (review M3): "hello" on every (re)connect carries the newest seq: catch up on anything
                        // sent while the link was down (a "new" in that gap was never delivered)
                        if ("hello".equals(t) && o.optLong("last") <= Chat.cursor(app, chat)) {
                            // up to date: nothing to fetch
                        } else if (screen) Chat.requestSync(app);
                        else {
                            final long seq = "hello".equals(t) ? o.optLong("last") : o.optLong("seq");
                            Chat.io.execute(() -> Chat.pushWake(app, chat, seq));
                        }   // Gappa closed: fetch and notify, as a push would
                    }
                } catch (Throwable ignored) {
                }
            }

            @Override
            public void onClosing(WebSocket ws, int code, String reason) {
                ws.close(1000, null);
            }

            @Override
            public void onClosed(WebSocket ws, int code, String reason) {
                dropped(app, chat, ws, code == RECHECK ? RECHECK : 0, null);
            }

            @Override
            public void onFailure(WebSocket ws, Throwable t, Response resp) {
                if (on) new Diagnostics.Row("call").note("live link lost: " + t.getClass().getSimpleName() + (resp == null ? "" : " HTTP " + resp.code())).log();
                dropped(app, chat, ws, resp == null ? 0 : resp.code(), resp == null ? null : resp.header("Retry-After"));
            }
        });
        open.put(chat, w);
    }

    /** A connection ended: try again later while Gappa is still on screen (or held), backing off per chat. */
    private static void dropped(final Context app, final String chat, WebSocket ws, int http, String retryAfter) {
        long at;
        synchronized (LiveLink.class) {
            if (open.get(chat) != ws) return;   // an old link: its replacement (or closeAll) owns the chat now
            open.remove(chat);
            if (up.remove(chat)) lastUp.put(chat, android.os.SystemClock.elapsedRealtime());
            if (!on) return;
            at = android.os.SystemClock.elapsedRealtime() + retryDelay(chat, http, retryAfter);
            notBefore.put(chat, at);
        }
        schedule(app, at);
    }

    /** How long to wait before this chat's next try; counts the failure. */
    private static long retryDelay(String chat, int http, String retryAfter) {
        if (http == RECHECK) return 500;
        if (http == 401 || http == 403 || http == 404) {
            new Diagnostics.Row("call").note("live link refused (HTTP " + http + "): next try in 1 h or when the chat list changes").log();
            return REFUSED_MS;
        }
        if (http == 429 && retryAfter != null) {
            try {
                return Math.min(MAX_RETRY_MS, Math.max(FIRST_RETRY_MS, Long.parseLong(retryAfter.trim()) * 1000));
            } catch (NumberFormatException ignored) {
            }
        }
        int n = fails.containsKey(chat) ? fails.get(chat) : 0;
        fails.put(chat, n + 1);
        return backoff(n, Math.random());
    }

    /** 15 s, 30 s, 1 min, 2 min ... capped at 10 min, each with up to 25% random extra so phones don't retry in step. */
    static long backoff(int failures, double random) {
        long d = FIRST_RETRY_MS << Math.min(failures, 10);
        d = Math.min(d, MAX_RETRY_MS);
        return d + (long) (d * 0.25 * random);
    }

    /** One timer for the phone: fires at the earliest pending retry. */
    private static synchronized void schedule(final Context app, long at) {
        if (!on) return;
        if (timerAt != 0 && timerAt <= at) return;
        timerAt = at;
        main().removeCallbacksAndMessages(null);
        main().postDelayed(() -> {
            synchronized (LiveLink.class) {
                timerAt = 0;
            }
            Chat.io.execute(() -> connectAll(app));
        }, Math.max(0, at - android.os.SystemClock.elapsedRealtime()));
    }
}

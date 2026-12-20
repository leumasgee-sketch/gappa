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

import java.util.HashMap;
import java.util.Iterator;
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
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static volatile boolean on, screen, held;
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
        if (on) connectAll(app);
    }

    /** Gappa left the screen. */
    public static void stop() {
        screen = false;
        if (!held) closeAll();
    }

    private static synchronized void closeAll() {
        on = false;
        main.removeCallbacksAndMessages(null);
        for (WebSocket w : open.values()) {
            try {
                w.close(1000, null);
            } catch (Throwable ignored) {
            }
        }
        open.clear();
    }

    private static synchronized void connectAll(Context app) {
        if (!on) return;
        try {
            if (!Chat.available(app)) return;
            for (Chat.Room r : Chat.rooms(app)) {
                if (open.containsKey(r.id)) continue;
                if (!held && (r.group() || r.members.size() != 2)) continue;   // on screen: calls are one-to-one only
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
            public void onMessage(WebSocket ws, String text) {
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
                dropped(app, chat, ws);
            }

            @Override
            public void onFailure(WebSocket ws, Throwable t, Response resp) {
                if (on) new Diagnostics.Row("call").note("live link lost: " + t.getClass().getSimpleName() + (resp == null ? "" : " HTTP " + resp.code())).log();
                dropped(app, chat, ws);
            }
        });
        open.put(chat, w);
    }

    /** A connection ended: try again in 15 s while Gappa is still on screen (not after a refusal storm: one per chat). */
    private static void dropped(final Context app, final String chat, WebSocket ws) {
        synchronized (LiveLink.class) {
            if (open.get(chat) == ws) open.remove(chat);
        }
        if (on) main.postDelayed(() -> Chat.io.execute(() -> connectAll(app)), 15000);
    }
}

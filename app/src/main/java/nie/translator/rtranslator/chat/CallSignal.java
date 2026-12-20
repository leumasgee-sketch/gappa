package nie.translator.rtranslator.chat;

import android.content.Context;

import org.json.JSONObject;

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

/**
 * mr115: the call's set-up line through the relay (GET /v1/chat/signal, a WebSocket for this one call). It carries
 * only WebRTC set-up messages (offer, answer, network candidates, accept/decline/hang-up), never audio, video or
 * captions. The relay stamps who sent each message and passes it to the other phone in the call.
 */
final class CallSignal {
    interface Listener {
        void message(JSONObject o);

        /** failed: the socket broke (not a normal close). */
        void closed(boolean failed);
    }

    private static OkHttpClient http;
    private final Context app;
    private final String chat, call;
    private final Listener listener;
    private WebSocket ws;
    private volatile boolean closing;

    CallSignal(Context c, String chat, String call, Listener l) {
        this.app = c.getApplicationContext();
        this.chat = chat;
        this.call = call;
        this.listener = l;
    }

    /** A new call id: 20 url-safe characters. */
    static String newCallId() {
        java.security.SecureRandom r = new java.security.SecureRandom();
        String abc = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 20; i++) b.append(abc.charAt(r.nextInt(abc.length())));
        return b.toString();
    }

    private static synchronized OkHttpClient http() {
        if (http == null)
            http = new OkHttpClient.Builder().pingInterval(20, TimeUnit.SECONDS).connectTimeout(10, TimeUnit.SECONDS).readTimeout(0, TimeUnit.SECONDS).build();
        return http;
    }

    void open() {
        String relay = ClaudeTranslator.callRelayUrl(app);   // the test relay while calls are new
        String key = ClaudeKey.get(app);
        if (!relay.startsWith("https://") || !ClaudeTranslator.isFamilyCode(key)) {
            listener.closed(true);
            return;
        }
        Request r = new Request.Builder()
                .url(relay + "/v1/chat/signal?chat=" + ChatApi.enc(chat) + "&call=" + ChatApi.enc(call))
                .header("x-api-key", key)
                .header("x-device-token", AccessRequest.deviceToken(app))
                .build();
        ws = http().newWebSocket(r, new WebSocketListener() {
            @Override
            public void onMessage(WebSocket w, String text) {
                if ("pong".equals(text)) return;
                try {
                    listener.message(new JSONObject(text));
                } catch (Exception ignored) {
                }
            }

            @Override
            public void onClosing(WebSocket w, int code, String reason) {
                w.close(1000, null);
            }

            @Override
            public void onClosed(WebSocket w, int code, String reason) {
                listener.closed(!closing && code != 1000);
            }

            @Override
            public void onFailure(WebSocket w, Throwable t, Response resp) {
                if (!closing) new Diagnostics.Row("call").note("signal failed: " + t.getClass().getSimpleName() + (resp == null ? "" : " HTTP " + resp.code())).log();
                // review M2 (12-20): the relay refusing the line (call over, or not ours) is final: don't retry it every 8 s
                // for the rest of the call. Sound and video go phone to phone and carry on; hang-up still goes as "bye".
                boolean refused = resp != null && (resp.code() == 403 || resp.code() == 410);
                listener.closed(!closing && !refused);
            }
        });
    }

    void send(JSONObject o) {
        WebSocket w = ws;
        if (w != null && o != null) w.send(o.toString());
    }

    void close() {
        closing = true;
        WebSocket w = ws;
        if (w != null) w.close(1000, "bye");
    }
}

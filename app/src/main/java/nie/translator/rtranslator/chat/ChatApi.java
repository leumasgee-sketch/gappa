/*
 * Gappa Chat (mr100, owner 2026-12-18): talks to the family relay's /v1/chat/* endpoints (relay/chat.js).
 * The phone signs in the same way as for Claude: its family code (if it has one) and its approved device token.
 * Off the main thread only. Licensed under the Apache License, Version 2.0.
 */
package nie.translator.rtranslator.chat;

import android.content.Context;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

import nie.translator.rtranslator.cloud.ClaudeKey;
import nie.translator.rtranslator.cloud.ClaudeTranslator;
import nie.translator.rtranslator.family.AccessRequest;

final class ChatApi {
    static final int MAX_REPLY = 8 * 1024 * 1024;

    /** HTTP status (0 = no connection) and the answer's JSON (empty object when none). */
    static final class Reply {
        final int status;
        final JSONObject json;

        Reply(int status, JSONObject json) {
            this.status = status;
            this.json = json;
        }

        boolean ok() {
            return status >= 200 && status < 300;
        }

        /** The relay's error message, for logs (never shown with message text). */
        String error() {
            JSONObject e = json.optJSONObject("error");
            return e == null ? "HTTP " + status : "HTTP " + status + " " + e.optString("message");
        }
    }

    private ChatApi() {
    }

    static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    static Reply get(Context c, String path) {
        return call(c, "GET", path, null);
    }

    static Reply post(Context c, String path, JSONObject body) {
        return call(c, "POST", path, body);
    }

    static Reply put(Context c, String path, JSONObject body) {
        return call(c, "PUT", path, body);
    }

    private static Reply call(Context c, String method, String path, JSONObject body) {
        // mr115: call set-up goes to the call (test) relay; everything else stays on the main relay
        String relay = path.startsWith("/v1/chat/call") || path.startsWith("/v1/chat/turn") ? ClaudeTranslator.callRelayUrl(c) : ClaudeTranslator.relayUrl(c);
        if (!relay.startsWith("https://")) return new Reply(0, new JSONObject());
        HttpURLConnection h = null;
        try {
            h = (HttpURLConnection) new URL(relay + path).openConnection();
            h.setConnectTimeout(10000);
            h.setReadTimeout(20000);
            h.setRequestMethod(method);
            String key = ClaudeKey.get(c);
            if (ClaudeTranslator.isFamilyCode(key)) h.setRequestProperty("x-api-key", key);
            h.setRequestProperty("x-device-token", AccessRequest.deviceToken(c));
            if (body != null) {
                byte[] b = body.toString().getBytes(StandardCharsets.UTF_8);
                h.setDoOutput(true);
                h.setRequestProperty("content-type", "application/json");
                h.setFixedLengthStreamingMode(b.length);
                try (OutputStream o = h.getOutputStream()) {
                    o.write(b);
                }
            }
            int status = h.getResponseCode();
            InputStream in = status >= 400 ? h.getErrorStream() : h.getInputStream();
            String text = "";
            if (in != null) {
                try (InputStream i = in) {
                    ByteArrayOutputStream bo = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    // mr112 (review: no limit on a reply): 200 messages of 4,000 characters fit several times over;
                    // anything larger is not a real relay answer and is dropped as a failed call
                    while ((n = i.read(buf)) > 0) {
                        if (bo.size() + n > MAX_REPLY) throw new IOException("reply too large");
                        bo.write(buf, 0, n);
                    }
                    text = bo.toString("UTF-8");
                }
            }
            JSONObject j;
            try {
                j = text.trim().isEmpty() ? new JSONObject() : new JSONObject(text);
            } catch (Exception e) {
                // mr113 (review): a "200" whose body isn't JSON (a captive Wi-Fi page, a cut-off answer) is a failed
                // call, not an empty success: it used to read as "no new messages" or "sent"
                if (status >= 200 && status < 300) return new Reply(0, new JSONObject());
                j = new JSONObject();
            }
            return new Reply(status, j);
        } catch (IOException e) {
            return new Reply(0, new JSONObject());
        } finally {
            if (h != null) h.disconnect();
        }
    }
}

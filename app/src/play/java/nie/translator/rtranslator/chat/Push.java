package nie.translator.rtranslator.chat;

import android.content.Context;
import android.content.SharedPreferences;

import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseOptions;
import com.google.firebase.messaging.FirebaseMessaging;

import org.json.JSONObject;

import nie.translator.rtranslator.BuildConfig;
import nie.translator.rtranslator.tools.Diagnostics;

/**
 * mr101 (owner 12-18): Gappa Chat push through Firebase Cloud Messaging.
 * The relay sends a data-only, high-priority wake-up (chat id + number, never message text) to each recipient's
 * token; PushService then runs one Chat.sync, which fetches, translates and notifies exactly like the 15-minute check.
 * Play build only. Without a Firebase config in the build (secret GOOGLE_SERVICES_JSON) this does nothing.
 */
public final class Push {
    private static final String PREF_TOKEN = "chatPushToken", PREF_SENT = "chatPushSent";
    private static volatile boolean ready;

    private Push() {
    }

    /** True when this build can receive pushes and the relay has this phone's token. */
    public static boolean on(Context c) {
        return configured() && !p(c).getString(PREF_SENT, "").isEmpty();
    }

    static boolean configured() {
        return !BuildConfig.FCM_APP_ID.isEmpty() && !BuildConfig.FCM_API_KEY.isEmpty() && !BuildConfig.FCM_PROJECT_ID.isEmpty();
    }

    private static SharedPreferences p(Context c) {
        return androidx.preference.PreferenceManager.getDefaultSharedPreferences(c.getApplicationContext());
    }

    /** App start (Global.onCreate): sets Firebase up so a wake-up arriving with the app closed can be handled. */
    public static void boot(Context c) {
        init(c.getApplicationContext());
    }

    private static synchronized boolean init(Context app) {
        if (ready) return true;
        if (!configured()) return false;
        try {
            if (FirebaseApp.getApps(app).isEmpty()) {
                FirebaseApp.initializeApp(app, new FirebaseOptions.Builder()
                        .setApplicationId(BuildConfig.FCM_APP_ID)
                        .setApiKey(BuildConfig.FCM_API_KEY)
                        .setProjectId(BuildConfig.FCM_PROJECT_ID)
                        .setGcmSenderId(BuildConfig.FCM_SENDER_ID)
                        .build());
            }
            ready = true;
        } catch (Throwable e) {
            new Diagnostics.Row("chat_push").note("init failed: " + e.getClass().getSimpleName()).log();
        }
        return ready;
    }

    /** Once this phone is in Gappa Chat: get the push token and give it to the relay (if new). Any thread. */
    public static void start(Context c) {
        final Context app = c.getApplicationContext();
        if (!init(app)) return;
        try {
            FirebaseMessaging.getInstance().getToken().addOnCompleteListener(t -> {
                if (t.isSuccessful() && t.getResult() != null) Chat.io.execute(() -> send(app, t.getResult()));
                else new Diagnostics.Row("chat_push").note("no token: " + (t.getException() == null ? "?" : t.getException().getClass().getSimpleName())).log();
            });
        } catch (Throwable e) {
            new Diagnostics.Row("chat_push").note("token failed: " + e.getClass().getSimpleName()).log();
        }
    }

    /** PUT /v1/chat/push-token. Re-sent when the token changes or a week has passed (the relay drops stale ones). Background. */
    static void send(Context app, String token) {
        if (token == null || token.isEmpty() || !Chat.available(app)) return;
        SharedPreferences sp = p(app);
        long week = 7L * 24 * 3600 * 1000;
        if (token.equals(sp.getString(PREF_SENT, "")) && System.currentTimeMillis() - sp.getLong(PREF_SENT + "At", 0) < week) return;
        try {
            ChatApi.Reply r = ChatApi.put(app, "/v1/chat/push-token", new JSONObject().put("token", token));
            if (r.ok()) {
                sp.edit().putString(PREF_TOKEN, token).putString(PREF_SENT, token).putLong(PREF_SENT + "At", System.currentTimeMillis()).apply();
                new Diagnostics.Row("chat_push").note("token sent").log();
                Chat.schedule(app);   // mr114: push works, so the background check becomes a 3-hour backstop
            } else {
                new Diagnostics.Row("chat_push").note("token refused " + r.status).log();
            }
        } catch (Exception e) {
            new Diagnostics.Row("chat_push").note("token send failed: " + e.getClass().getSimpleName()).log();
        }
    }

    /** A new token from Firebase (first run, restore, or Firebase rotated it). */
    static void newToken(Context c, String token) {
        final Context app = c.getApplicationContext();
        p(app).edit().putString(PREF_TOKEN, token).apply();
        Chat.io.execute(() -> send(app, token));
    }
}

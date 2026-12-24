/*
 * Setup help (owner 2026-12-26): "allow users to request admin setup assistance which would then allow me to adjust
 * app settings per user". The person taps Allow on this phone; for 24 hours the app owner can change the settings listed
 * here from the relay's admin page (relay/help.js has the same list). This class keeps the state, fetches the changes,
 * applies them and reports back; SetupHelpActivity shows them with Undo and Stop.
 *
 * This phone decides: only the settings below, only these values, only while the 24 hours it noted itself last, and only
 * for the request it made. What a person shares, history, WhatsApp reading, keys, codes and addresses are not in the
 * list on purpose. Changes that send more text online, and the language (Gappa restarts), wait for the person's tap.
 * Licensed under the Apache License, Version 2.0.
 */
package nie.translator.rtranslator.chat;

import android.app.Activity;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;

import androidx.core.app.NotificationCompat;
import androidx.preference.PreferenceManager;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.Map;

import nie.translator.rtranslator.BuildConfig;
import nie.translator.rtranslator.Global;
import nie.translator.rtranslator.R;
import nie.translator.rtranslator.cloud.ClaudeTranslator;
import nie.translator.rtranslator.cloud.Recheck;
import nie.translator.rtranslator.cloud.Router;
import nie.translator.rtranslator.culture.CultureStore;
import nie.translator.rtranslator.family.MyLanguage;
import nie.translator.rtranslator.tools.BatteryCheck;
import nie.translator.rtranslator.tools.Diagnostics;
import nie.translator.rtranslator.tools.Ui;

public final class SetupHelp {
    static final long LENGTH_MS = 24 * 3600 * 1000L;
    static final String ASK = "ask";   // a "change" that asks for an Android permission instead
    static final String WAITING = "asked", APPLIED = "applied", DECLINED = "declined", UNDONE = "undone", FAILED = "failed";
    private static final String[] YES_NO = {"true", "false"};
    private static final int NOTIF = 7520, NOTIF_OWNER = 7521;
    private static final String CHANNEL = "gappa_setup_help";

    /** One setting: its name for the person, and the values it may get (or min to max for a number). */
    static final class Setting {
        final String en, mr;
        final String[] values;
        final int min, max;

        Setting(String en, String mr, String... values) {
            this.en = en;
            this.mr = mr;
            this.values = values;
            this.min = this.max = 0;
        }

        Setting(String en, String mr, int min, int max) {
            this.en = en;
            this.mr = mr;
            this.values = null;
            this.min = min;
            this.max = max;
        }
    }

    static final Map<String, Setting> SETTINGS = new LinkedHashMap<>();

    static {
        SETTINGS.put("myLanguage", new Setting("My language", "माझी भाषा", "en", "mr"));
        SETTINGS.put("textSize", new Setting("Text size", "अक्षरांचा आकार", "normal", "large", "xlarge"));
        SETTINGS.put("checkBeforeSend", new Setting("Check before sending", "पाठवण्याआधी तपासा", YES_NO));
        SETTINGS.put("showBothLanguages", new Setting("Both languages in messages", "संदेशांत दोन्ही भाषा", YES_NO));
        SETTINGS.put("offlineOnly", new Setting("Translate offline only", "फक्त ऑफलाइन भाषांतर", YES_NO));
        SETTINGS.put("claudeMode", new Setting("Use Claude", "Claude वापरा", YES_NO));
        SETTINGS.put("stayMode", new Setting("Stay connected", "जोडलेले राहा", "auto", "on", "off"));
        SETTINGS.put("callWaitLonger", new Setting("Calls: wait longer before sending", "कॉल: पाठवण्याआधी जास्त थांबा", YES_NO));
        SETTINGS.put("callReadAloud", new Setting("Calls: read their words aloud", "कॉल: त्यांचे शब्द वाचून दाखवा", YES_NO));
        SETTINGS.put("micSensibility", new Setting("Microphone sensitivity", "मायक्रोफोनची संवेदनशीलता", 0, 100));
        SETTINGS.put("speechTimeout", new Setting("Pause that ends a line (ms)", "वाक्य संपवणारा विराम (ms)", 100, 5000));
        SETTINGS.put("prevVoiceDuration", new Setting("Sound kept from before speech (ms)", "बोलण्याआधीचा आवाज (ms)", 100, 1800));
        SETTINGS.put("roundTripCheck", new Setting("Double-check translations", "भाषांतर पुन्हा तपासा", YES_NO));
        SETTINGS.put("checkBeforeTranslating", new Setting("Check speech before translating", "भाषांतराआधी बोलणे तपासा", YES_NO));
        SETTINGS.put("showCulturalNotes", new Setting("Cultural notes", "सांस्कृतिक टिपा", YES_NO));
        SETTINGS.put("showRomanised", new Setting("Marathi in Latin letters", "इंग्रजी अक्षरांत मराठी", YES_NO));
        SETTINGS.put("politenessLevel", new Setting("Politeness in Marathi", "मराठीतील आदर", "respectful", "close", "formal", "auto"));
        SETTINGS.put("speakerIsWoman", new Setting("I am a woman", "मी स्त्री आहे", YES_NO));
        SETTINGS.put("listenerIsWoman", new Setting("The listener is a woman", "ऐकणारी व्यक्ती स्त्री आहे", YES_NO));
    }

    static final String[] ASKS = {"mic", "notifications", "battery", "camera"};

    private SetupHelp() {
    }

    // ------------------------------------------------------------------ rules (pure, for tests)

    static boolean allowed(String key, String value) {
        if (key == null || value == null) return false;
        if (ASK.equals(key)) return java.util.Arrays.asList(ASKS).contains(value);
        Setting s = SETTINGS.get(key);
        if (s == null) return false;
        if (s.values != null) return java.util.Arrays.asList(s.values).contains(value);
        if (!value.matches("[0-9]{1,5}")) return false;
        int n = Integer.parseInt(value);
        return n >= s.min && n <= s.max;
    }

    /** Waits for the person's tap: a permission, the language (restarts Gappa), or more text going online than now. */
    static boolean needsTap(String key, String value) {
        return ASK.equals(key) || "myLanguage".equals(key) || "offlineOnly".equals(key) && "false".equals(value)
                || "claudeMode".equals(key) && "true".equals(value);
    }

    /** Both clocks: the relay's end time, and never longer than 24 hours after this phone's own Allow. */
    static boolean open(String id, long startedAt, long until, long now) {
        return id != null && !id.isEmpty() && now >= startedAt - 60_000 && now < Math.min(until, startedAt + LENGTH_MS);
    }

    // ------------------------------------------------------------------ state

    private static final Object LOCK = new Object();
    private static volatile Runnable watcher;   // the open Setup help screen
    private static volatile int changesMade;    // Settings redraws itself when this moved
    private static long lastCheck;

    private static SharedPreferences p(Context c) {
        return c.getApplicationContext().getSharedPreferences("setup_help", Context.MODE_PRIVATE);
    }

    public static boolean active(Context c) {
        SharedPreferences s = p(c);
        return open(s.getString("id", ""), s.getLong("at", 0), s.getLong("until", 0), System.currentTimeMillis());
    }

    static long until(Context c) {
        SharedPreferences s = p(c);
        return Math.min(s.getLong("until", 0), s.getLong("at", 0) + LENGTH_MS);
    }

    public static int changesMade() {
        return changesMade;
    }

    static void watch(Runnable r) {
        watcher = r;
    }

    private static void tell() {
        Runnable r = watcher;
        if (r != null) new android.os.Handler(android.os.Looper.getMainLooper()).post(r);
    }

    /** Everything from this request (or the last one): [{n, key, value, old, state}]. */
    static JSONArray items(Context c) {
        try {
            return new JSONArray(p(c).getString("items", "[]"));
        } catch (JSONException e) {
            return new JSONArray();
        }
    }

    private static JSONObject item(JSONArray all, int n) {
        for (int i = 0; i < all.length(); i++) if (all.optJSONObject(i) != null && all.optJSONObject(i).optInt("n") == n) return all.optJSONObject(i);
        return null;
    }

    private static void save(Context c, JSONArray items) {
        p(c).edit().putString("items", items.toString()).putBoolean("unsent", true).commit();
    }

    // ------------------------------------------------------------------ this phone's settings

    static String get(Context c, String key) {
        SharedPreferences sp = PreferenceManager.getDefaultSharedPreferences(c);
        Global g = (Global) c.getApplicationContext();
        switch (key) {
            case "myLanguage": return MyLanguage.get(c);
            case "textSize": return Ui.textSize(c);
            case "offlineOnly": return String.valueOf("offline".equals(sp.getString(Router.PREF_ROUTE, "auto")));
            case "stayMode": return StayConnected.mode(c);
            case "micSensibility": return String.valueOf(g.getMicSensitivity());
            case "speechTimeout": return String.valueOf(g.getSpeechTimeout());
            case "prevVoiceDuration": return String.valueOf(g.getPrevVoiceDuration());
            case "politenessLevel": return sp.getString(CultureStore.PREF_POLITENESS, "respectful");
            case "roundTripCheck":
            case "showCulturalNotes":
            case "showRomanised": return String.valueOf(sp.getBoolean(key, true));
            default: return String.valueOf(sp.getBoolean(key, false));
        }
    }

    private static void set(Context c, String key, String value) {
        SharedPreferences sp = PreferenceManager.getDefaultSharedPreferences(c);
        Global g = (Global) c.getApplicationContext();
        switch (key) {
            case "myLanguage":
                MyLanguage.setNow(c, value);
                break;
            case "textSize":
                Ui.setTextSize(c, value);
                break;
            case "offlineOnly":   // the same two steps as the switch in Settings
                sp.edit().putString(Router.PREF_ROUTE, "true".equals(value) ? "offline" : "auto").putBoolean(key, "true".equals(value)).apply();
                if ("true".equals(value)) Recheck.clear(c);
                break;
            case "stayMode":
                StayConnected.setMode(c, value);
                break;
            case "micSensibility":
                g.setMicSensitivity(Integer.parseInt(value));
                break;
            case "speechTimeout":
                g.setSpeechTimeout(Integer.parseInt(value));
                break;
            case "prevVoiceDuration":
                g.setPrevVoiceDuration(Integer.parseInt(value));
                break;
            case "politenessLevel":
                sp.edit().putString(CultureStore.PREF_POLITENESS, value).apply();
                break;
            default:
                sp.edit().putBoolean(key, "true".equals(value)).apply();
        }
        changesMade++;
    }

    static boolean missing(Context c, String what) {
        switch (what) {
            case "mic": return c.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED;
            case "camera": return BuildConfig.CALLS && c.checkSelfPermission(android.Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED;
            case "notifications": return !androidx.core.app.NotificationManagerCompat.from(c).areNotificationsEnabled();
            default:
                String b = BatteryCheck.problem(c);
                return b != null && !"notifications".equals(b);
        }
    }

    private static JSONObject snapshot(Context c, JSONObject into) throws JSONException {
        JSONObject v = new JSONObject();
        for (String k : SETTINGS.keySet()) if (BuildConfig.CALLS || !"stayMode".equals(k) && !k.startsWith("call")) v.put(k, get(c, k));
        JSONArray m = new JSONArray();
        for (String a : ASKS) if (missing(c, a)) m.put(a);
        return into.put("values", v).put("missing", m);
    }

    // ------------------------------------------------------------------ talking to the relay (background threads)

    /** The person tapped Allow. HTTP status; 0 = no connection. */
    static int request(Context c) {
        Context app = c.getApplicationContext();
        long now = System.currentTimeMillis();
        try {
            String version = app.getPackageManager().getPackageInfo(app.getPackageName(), 0).versionName;
            ChatApi.Reply r = ChatApi.post(app, "/v1/help", snapshot(app, new JSONObject().put("act", "open").put("lang", MyLanguage.get(app))
                    .put("version", version).put("device", Build.MANUFACTURER + " " + Build.MODEL + ", Android " + Build.VERSION.RELEASE)));
            String id = r.json.optString("id");
            if (r.ok() && !id.isEmpty()) {
                synchronized (LOCK) {
                    p(app).edit().clear().putString("id", id).putLong("at", now).putLong("until", r.json.optLong("until")).commit();
                }
            }
            new Diagnostics.Row("setup_help").note(r.ok() ? "asked" : "ask failed: HTTP " + r.status).log();
            tell();
            return r.ok() && id.isEmpty() ? 0 : r.status;
        } catch (Exception e) {
            return 0;
        }
    }

    /** Stops here at once, whether or not the relay can be told. What was already changed stays, with its Undo. */
    static void stop(Context c) {
        final Context app = c.getApplicationContext();
        final String id;
        synchronized (LOCK) {
            id = p(app).getString("id", "");
            p(app).edit().remove("id").commit();
        }
        new Diagnostics.Row("setup_help").note("stopped").log();
        tell();
        if (!id.isEmpty()) new Thread(() -> {
            try {
                ChatApi.post(app, "/v1/help", new JSONObject().put("act", "stop").put("id", id));
            } catch (JSONException ignored) {
            }
        }, "setup-help").start();
    }

    /** Called often (chat sync, Gappa opened): asks the relay at most once a minute, and only while help is on. */
    public static void tick(Context c) {
        if (!active(c)) return;
        long now = android.os.SystemClock.elapsedRealtime();
        synchronized (LOCK) {
            if (lastCheck != 0 && now - lastCheck < 60_000) return;
            lastCheck = now;
        }
        sync(c);
    }

    static void syncSoon(Context c) {
        final Context app = c.getApplicationContext();
        new Thread(() -> sync(app), "setup-help").start();
    }

    /** Fetches what was changed on the admin page, applies it, says so on this phone, and reports back. */
    public static void sync(Context c) {
        Context app = c.getApplicationContext();
        String id = p(app).getString("id", "");
        if (!active(app)) return;
        ChatApi.Reply r = ChatApi.get(app, "/v1/help?id=" + ChatApi.enc(id));
        if (!r.ok()) return;
        if (!r.json.optBoolean("open")) {
            synchronized (LOCK) {
                if (id.equals(p(app).getString("id", ""))) p(app).edit().remove("id").commit();
            }
            tell();
            return;
        }
        JSONArray changes = r.json.optJSONArray("changes");
        int fresh = 0;
        for (int i = 0; changes != null && i < changes.length(); i++) {
            JSONObject ch = changes.optJSONObject(i);
            if (ch != null && take(app, id, ch)) fresh++;
        }
        checkAsks(app);
        if (fresh > 0) {
            notifyPerson(app);
            tell();
        }
        if (p(app).getBoolean("unsent", false)) report(app, id);
    }

    /** One change from the relay. False when it was already handled or help ended meanwhile. */
    private static boolean take(Context app, String id, JSONObject ch) {
        synchronized (LOCK) {   // Stop and Undo can't fall in between
            if (!active(app) || !id.equals(p(app).getString("id", ""))) return false;
            JSONArray all = items(app);
            int n = ch.optInt("n");
            if (n <= 0) return false;
            if (item(all, n) != null) {   // handled before, but the report didn't arrive
                p(app).edit().putBoolean("unsent", true).apply();
                return false;
            }
            String key = ch.optString("key"), value = ch.optString("value");
            String state = FAILED, old = "";
            try {
                if (allowed(key, value)) {
                    if (!ASK.equals(key)) old = get(app, key);
                    if (value.equals(old)) state = APPLIED;
                    else if (needsTap(key, value)) state = WAITING;
                    else {
                        set(app, key, value);
                        state = APPLIED;
                    }
                }
                // an older question about the same thing is answered by this newer one
                for (int i = 0; i < all.length(); i++) {
                    JSONObject o = all.getJSONObject(i);
                    if (WAITING.equals(o.optString("state")) && key.equals(o.optString("key")) && (!ASK.equals(key) || value.equals(o.optString("value"))))
                        o.put("state", DECLINED);
                }
                all.put(new JSONObject().put("n", n).put("key", key).put("value", value).put("old", old).put("state", state));
            } catch (Exception e) {
                new Diagnostics.Row("setup_help").note("change failed: " + e.getClass().getSimpleName()).log();
                return false;
            }
            save(app, all);
            new Diagnostics.Row("setup_help").note(key + " = " + value + ": " + state).log();
            return !FAILED.equals(state);
        }
    }

    private static void report(Context app, String id) {
        try {
            JSONArray all = items(app), results = new JSONArray();
            for (int i = Math.max(0, all.length() - 100); i < all.length(); i++)
                results.put(new JSONObject().put("n", all.getJSONObject(i).getInt("n")).put("state", all.getJSONObject(i).getString("state")));
            String sent = all.toString();
            ChatApi.Reply r = ChatApi.post(app, "/v1/help", snapshot(app, new JSONObject().put("act", "report").put("id", id).put("results", results)));
            synchronized (LOCK) {
                if (r.ok() && sent.equals(items(app).toString())) p(app).edit().putBoolean("unsent", false).apply();
            }
        } catch (JSONException ignored) {
        }
    }

    // ------------------------------------------------------------------ the person's taps

    /** "Change" on something that waited for a tap. True when it was done (the caller restarts Gappa for the language). */
    static boolean accept(Context c, int n) {
        synchronized (LOCK) {
            if (!active(c)) return false;
            JSONArray all = items(c);
            JSONObject o = item(all, n);
            if (o == null || !WAITING.equals(o.optString("state")) || ASK.equals(o.optString("key"))) return false;
            return put(c, all, o, o.optString("value"), APPLIED);
        }
    }

    static void decline(Context c, int n) {
        synchronized (LOCK) {
            JSONArray all = items(c);
            JSONObject o = item(all, n);
            if (o == null || !WAITING.equals(o.optString("state"))) return;
            try {
                o.put("state", DECLINED);
            } catch (JSONException ignored) {
            }
            save(c, all);
        }
        syncSoon(c);
    }

    /** Back to what it was before this change; also after help has ended. */
    static boolean undo(Context c, int n) {
        synchronized (LOCK) {
            JSONArray all = items(c);
            JSONObject o = item(all, n);
            if (o == null || !canUndo(all, o)) return false;
            return put(c, all, o, o.optString("old"), UNDONE);
        }
    }

    /** Only the newest change of a setting can be undone, and only when it changed something. */
    static boolean canUndo(JSONArray all, JSONObject o) {
        if (!APPLIED.equals(o.optString("state")) || ASK.equals(o.optString("key")) || o.optString("old").equals(o.optString("value"))) return false;
        for (int i = 0; i < all.length(); i++) {
            JSONObject x = all.optJSONObject(i);
            if (x != null && x.optInt("n") > o.optInt("n") && APPLIED.equals(x.optString("state")) && x.optString("key").equals(o.optString("key"))) return false;
        }
        return allowed(o.optString("key"), o.optString("old"));
    }

    private static boolean put(Context c, JSONArray all, JSONObject o, String value, String state) {
        try {
            set(c, o.optString("key"), value);
            o.put("state", state);
        } catch (Exception e) {
            return false;
        }
        save(c, all);
        new Diagnostics.Row("setup_help").note(o.optString("key") + ": " + state + " by the person").logNow();
        syncSoon(c);
        return true;
    }

    /** A permission that was asked for and is there now counts as done. */
    static void checkAsks(Context c) {
        synchronized (LOCK) {
            JSONArray all = items(c);
            boolean changed = false;
            for (int i = 0; i < all.length(); i++) {
                JSONObject o = all.optJSONObject(i);
                if (o == null || !ASK.equals(o.optString("key")) || !WAITING.equals(o.optString("state")) || missing(c, o.optString("value"))) continue;
                try {
                    o.put("state", APPLIED);
                    changed = true;
                } catch (JSONException ignored) {
                }
            }
            if (changed) save(c, all);
        }
    }

    // ------------------------------------------------------------------ words

    static String name(Context c, String key, String value) {
        if (ASK.equals(key)) {
            switch (value) {
                case "mic": return MyLanguage.pick(c, "Allow the microphone", "मायक्रोफोनला परवानगी द्या");
                case "camera": return MyLanguage.pick(c, "Allow the camera", "कॅमेऱ्याला परवानगी द्या");
                case "notifications": return MyLanguage.pick(c, "Allow notifications", "सूचनांना परवानगी द्या");
                default: return MyLanguage.pick(c, "Let Gappa run in the background", "गप्पाला बॅकग्राउंडमध्ये चालू द्या");
            }
        }
        Setting s = SETTINGS.get(key);
        return s == null ? key : MyLanguage.pick(c, s.en, s.mr);
    }

    static String value(Context c, String key, String v) {
        switch (v) {
            case "true": return MyLanguage.pick(c, "On", "चालू");
            case "false": return MyLanguage.pick(c, "Off", "बंद");
            case "en": return "English";
            case "mr": return "मराठी";
            case "normal": return MyLanguage.pick(c, "Normal", "सामान्य");
            case "large": return MyLanguage.pick(c, "Large", "मोठा");
            case "xlarge": return MyLanguage.pick(c, "Extra large", "खूप मोठा");
            case "on": return MyLanguage.pick(c, "Always on", "नेहमी चालू");
            case "off": return MyLanguage.pick(c, "Off", "बंद");
            case "auto": return "politenessLevel".equals(key) ? MyLanguage.pick(c, "As the translator writes it", "भाषांतरात येईल तसे") : MyLanguage.pick(c, "Automatic", "आपोआप");
            case "respectful": return MyLanguage.pick(c, "Respectful (तुम्ही)", "आदराने (तुम्ही)");
            case "close": return MyLanguage.pick(c, "Close (तू)", "जवळचे (तू)");
            case "formal": return MyLanguage.pick(c, "Formal (आपण)", "औपचारिक (आपण)");
            default: return v;
        }
    }

    // ------------------------------------------------------------------ notifications

    private static NotificationManager channel(Context app) {
        NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null && Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null)
            nm.createNotificationChannel(new NotificationChannel(CHANNEL, MyLanguage.pick(app, "Setup help", "सेटअप मदत"), NotificationManager.IMPORTANCE_DEFAULT));
        return nm;
    }

    private static void show(Context app, int id, String title, String text, Intent open) {
        NotificationManager nm = channel(app);
        if (nm == null) return;
        PendingIntent pi = PendingIntent.getActivity(app, id, open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        try {
            nm.notify(id, new NotificationCompat.Builder(app, CHANNEL).setSmallIcon(R.drawable.mic_icon).setContentTitle(title).setContentText(text)
                    .setStyle(new NotificationCompat.BigTextStyle().bigText(text)).setAutoCancel(true).setContentIntent(pi).build());
        } catch (Throwable ignored) {   // notifications not allowed: the Setup help screen shows it all the same
        }
    }

    private static void notifyPerson(Context app) {
        if (watcher != null) return;   // they are looking at the list
        boolean asks = false;
        JSONArray all = items(app);
        for (int i = 0; i < all.length(); i++) asks |= WAITING.equals(all.optJSONObject(i).optString("state"));
        show(app, NOTIF, MyLanguage.pick(app, "Setup help", "सेटअप मदत"),
                asks ? MyLanguage.pick(app, "Something needs your OK. Tap to see it.", "तुमची संमती हवी आहे. पाहण्यासाठी दाबा.")
                        : MyLanguage.pick(app, "Gappa's settings were changed for you. Tap to see what, or to undo it.", "गप्पाच्या सेटिंग्ज तुमच्यासाठी बदलल्या. काय बदलले ते पाहण्यासाठी किंवा परत करण्यासाठी दाबा."),
                new Intent(app, SetupHelpActivity.class));
    }

    static void clearNotification(Activity a) {
        NotificationManager nm = (NotificationManager) a.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.cancel(NOTIF);
    }

    /** The relay's wake-ups: "help" = something changed for this phone, "helpask" = (app owner only) somebody asks. */
    public static boolean wake(Context c, String t, String who) {
        final Context app = c.getApplicationContext();
        if ("help".equals(t)) {
            sync(app);
            return true;
        }
        if (!"helpask".equals(t)) return false;
        String relay = ClaudeTranslator.relayUrl(app);
        if (relay.startsWith("https://")) show(app, NOTIF_OWNER, MyLanguage.pick(app, who + " asks for setup help", who + " यांना सेटअप मदत हवी आहे"),
                MyLanguage.pick(app, "You can change their settings on the admin page for 24 hours.", "तुम्ही 24 तास अ‍ॅडमिन पानावर त्यांच्या सेटिंग्ज बदलू शकता."),
                new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(relay + "/admin")));
        return true;
    }
}

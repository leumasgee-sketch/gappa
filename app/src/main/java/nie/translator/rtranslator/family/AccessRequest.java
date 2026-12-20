package nie.translator.rtranslator.family;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;

import nie.translator.rtranslator.cloud.ClaudeKey;
import nie.translator.rtranslator.cloud.ClaudeTranslator;
import nie.translator.rtranslator.tools.Diagnostics;

/**
 * mr58 (owner 2026-12-12): phones ask the owner for Claude access instead of being handed a code, so a passed-on APK
 * gets nothing until the owner approves that person. The phone sends {name, note} to the family relay with a random
 * device token it keeps; the owner approves or denies on the relay's admin page; this job asks every hour while a
 * request is pending and, once approved, stores the code (ClaudeKey) and switches Claude mode on. A person's own
 * Anthropic key (pasted in Settings) still works and goes straight to Anthropic.
 */
public class AccessRequest extends JobService {
    private static final String PREF_TOKEN = "accessDeviceToken";
    public static final String PREF_STATUS = "accessStatus";   // "", pending, approved, denied
    private static final int JOB_POLL = 7470;

    private static SharedPreferences p(Context c) {
        return androidx.preference.PreferenceManager.getDefaultSharedPreferences(c.getApplicationContext());
    }

    public static String status(Context c) {
        return p(c).getString(PREF_STATUS, "");
    }

    public static String deviceToken(Context c) {
        return token(c);
    }

    private static String token(Context c) {
        String t = p(c).getString(PREF_TOKEN, "");
        if (t.length() < 32) {
            t = stableToken(c);
            if (t == null) {
                byte[] b = new byte[24];
                new SecureRandom().nextBytes(b);
                t = android.util.Base64.encodeToString(b, android.util.Base64.URL_SAFE | android.util.Base64.NO_WRAP | android.util.Base64.NO_PADDING);
            }
            p(c).edit().putString(PREF_TOKEN, t).apply();
        }
        return t;
    }

    /**
     * mr99 (owner 12-17): a reinstall or "Clear storage" used to make a new random
     * token, so the relay saw a new phone and the owner had to approve it again. New installs now derive the token from
     * Android's per-app device id (Settings.Secure.ANDROID_ID: the same for this phone + this signing key, kept through
     * reinstalls, reset only by a factory reset), hashed so the id itself never leaves the phone. Phones that already
     * have a token keep it. Null when the id is missing or the known bad emulator value: then a random token, as before.
     */
    static String stableToken(Context c) {
        try {
            String id = android.provider.Settings.Secure.getString(c.getContentResolver(), android.provider.Settings.Secure.ANDROID_ID);
            return stableToken(id);
        } catch (Throwable e) {
            return null;
        }
    }

    static String stableToken(String androidId) {
        if (androidId == null || androidId.length() < 8 || "9774d56d682e549c".equals(androidId)) return null;
        try {
            byte[] h = java.security.MessageDigest.getInstance("SHA-256").digest(("gappa-device-token:" + androidId).getBytes("UTF-8"));
            StringBuilder hex = new StringBuilder();   // 64 hex characters (java.util.Base64 needs Android 8; minSdk is 24)
            for (byte x : h) hex.append(String.format(java.util.Locale.US, "%02x", x));
            return hex.toString();
        } catch (Exception e) {
            return null;
        }
    }

    /** Sends the request (call off the main thread). Returns a message for the person. */
    public static String send(Context c, String name, String note) {
        String relay = ClaudeTranslator.relayUrl(c);
        if (!relay.startsWith("https://")) return "No family relay in this build.";
        try {
            JSONObject body = new JSONObject().put("name", name).put("note", note == null ? "" : note);
            Object[] r = http(relay + "/v1/request", "POST", token(c), body.toString());
            int code = (Integer) r[0];
            JSONObject j = new JSONObject((String) r[1]);
            if (code == 429) return j.optJSONObject("error") != null ? j.getJSONObject("error").optString("message") : "Too many requests.";
            if (code / 100 != 2) return "Request failed (" + code + ").";
            handle(c, j);
            new Diagnostics.Row("access_request").note("sent: " + j.optString("status")).log();
            return "approved".equals(status(c)) ? MyLanguage.pick(c, "Approved: Claude is on.", "मंजूर झाले: Claude चालू आहे.") : MyLanguage.pick(c, "Sent. Claude turns on by itself once it's approved.", "पाठवले. मंजूर झाल्यावर Claude आपोआप चालू होईल.");
        } catch (Exception e) {
            return "Request failed: " + e.getMessage();
        }
    }

    /** Asks the relay for the answer; stores the code when approved. Returns true while still pending. */
    public static boolean poll(Context c) {
        String relay = ClaudeTranslator.relayUrl(c);
        if (!relay.startsWith("https://") || !"pending".equals(status(c))) return false;
        try {
            Object[] r = http(relay + "/v1/request", "GET", token(c), null);
            int code = (Integer) r[0];
            if (code != 200) {
                lastCheck(c, "HTTP " + code);
                return true;
            }
            JSONObject j = new JSONObject((String) r[1]);
            lastCheck(c, "relay: " + j.optString("status", "?"));
            handle(c, j);
        } catch (Exception e) {
            lastCheck(c, e.getClass().getSimpleName());
            return true;
        }
        return "pending".equals(status(c));
    }

    /**
     * mr101 (the test phone 12-18 sat on "waiting" while the relay said approved, and nothing showed why): the last
     * re-check's answer and time, shown small on the waiting screen and logged once per change. Never the code.
     */
    public static final String PREF_LAST_CHECK = "accessLastCheck";

    private static void lastCheck(Context c, String what) {
        String old = p(c).getString(PREF_LAST_CHECK, "");
        String now = new java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(new java.util.Date()) + " " + what;
        p(c).edit().putString(PREF_LAST_CHECK, now).apply();
        if (!old.endsWith(" " + what)) new Diagnostics.Row("access_request").note("check: " + what).log();
    }

    public static String lastCheck(Context c) {
        return p(c).getString(PREF_LAST_CHECK, "");
    }

    private static void handle(Context c, JSONObject j) {
        String st = j.optString("status");
        if ("approved".equals(st) && j.optString("code").startsWith("rtf-")) {
            String own = ClaudeKey.get(c);
            if (own.isEmpty() || ClaudeTranslator.isFamilyCode(own)) {   // never replace a person's own key
                ClaudeKey.set(c, j.optString("code"));
                p(c).edit().putBoolean(ClaudeTranslator.PREF_ON, true).apply();
            }
            new Diagnostics.Row("access_request").note("approved").log();
            // mr90 (owner 12-13): the translator can download now. Setup starts it by itself; a notification
            // brings the person back if the app isn't open.
            if (!"approved".equals(status(c)) && !nie.translator.rtranslator.tools.ModelStore.problems(c).isEmpty()) {
                p(c).edit().putBoolean(SetupActivity.PREF_AUTO_DOWNLOAD, true).putBoolean(SetupActivity.PREF_LATER, false).apply();
                approvedNotice(c, false);
            } else if (!"approved".equals(status(c)) && SetupActivity.needed(c)) {
                approvedNotice(c, true);   // mr97: setup is waiting on the approval step; bring the person back to finish it
            }
        }
        p(c).edit().putString(PREF_STATUS, st).apply();
        schedule(c);
    }

    /** mr90: "Approved: tap to download the translator" (opens the app, whose setup starts the download). */
    private static void approvedNotice(Context c, boolean finishSetup) {
        try {
            android.app.NotificationManager nm = (android.app.NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (android.os.Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel("access") == null)
                nm.createNotificationChannel(new android.app.NotificationChannel("access", MyLanguage.str(c, nie.translator.rtranslator.R.string.access_channel),
                        android.app.NotificationManager.IMPORTANCE_DEFAULT));
            android.content.Intent open = new android.content.Intent(c, nie.translator.rtranslator.LoadingActivity.class)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            nm.notify(7471, new androidx.core.app.NotificationCompat.Builder(c, "access")
                    .setSmallIcon(nie.translator.rtranslator.R.drawable.mic_icon)
                    .setContentTitle(MyLanguage.str(c, nie.translator.rtranslator.R.string.access_approved_title))
                    .setContentText(MyLanguage.str(c, finishSetup ? nie.translator.rtranslator.R.string.access_approved_setup_text : nie.translator.rtranslator.R.string.access_approved_text))
                    .setAutoCancel(true)
                    .setContentIntent(android.app.PendingIntent.getActivity(c, 7471, open,
                            android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_IMMUTABLE))
                    .build());
        } catch (Throwable ignored) {
        }
    }

    /** Hourly check while a request is pending (any network). */
    public static void schedule(Context c) {
        JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js == null) return;
        if (!"pending".equals(status(c))) {
            js.cancel(JOB_POLL);
            return;
        }
        if (js.getPendingJob(JOB_POLL) != null) return;
        js.schedule(new JobInfo.Builder(JOB_POLL, new ComponentName(c, AccessRequest.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(60 * 60 * 1000L)
                .setPersisted(true)
                .build());
    }

    private static Object[] http(String url, String method, String token, String body) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod(method);
        c.setConnectTimeout(20000);
        c.setReadTimeout(30000);
        c.setRequestProperty("x-device-token", token);
        c.setRequestProperty("Content-Type", "application/json");
        try {
            if (body != null) {
                c.setDoOutput(true);
                try (OutputStream o = c.getOutputStream()) {
                    o.write(body.getBytes(StandardCharsets.UTF_8));
                }
            }
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            if (in != null) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
                in.close();
            }
            return new Object[]{code, b.toString("UTF-8")};
        } finally {
            c.disconnect();
        }
    }

    /** One dialog for setup and Settings: ask the owner for access, or paste your own Anthropic key. */
    public static void showDialog(final android.app.Activity a, final Runnable done) {
        int pad = (int) (20 * a.getResources().getDisplayMetrics().density);
        android.widget.LinearLayout col = new android.widget.LinearLayout(a);
        col.setOrientation(android.widget.LinearLayout.VERTICAL);
        col.setPadding(pad, pad / 2, pad, 0);
        android.widget.TextView t = new android.widget.TextView(a);
        String st = status(a);
        final boolean relay = Group.hasRelay(a);   // public build: without a group relay only an own key makes sense
        t.setText(!relay ? a.getString(nie.translator.rtranslator.R.string.access_explain_own) : a.getString(nie.translator.rtranslator.R.string.access_explain)
                + ("pending".equals(st) ? "\n\n" + a.getString(nie.translator.rtranslator.R.string.access_pending)
                : "denied".equals(st) ? "\n\n" + a.getString(nie.translator.rtranslator.R.string.access_denied) : ""));
        col.addView(t);
        final android.widget.EditText name = new android.widget.EditText(a);
        name.setHint(nie.translator.rtranslator.R.string.access_name);
        name.setText(Me.name(a));
        if (relay) col.addView(name);
        final android.widget.EditText note = new android.widget.EditText(a);
        note.setHint(nie.translator.rtranslator.R.string.access_note);
        if (relay) col.addView(note);
        final android.widget.EditText own = new android.widget.EditText(a);
        own.setHint(nie.translator.rtranslator.R.string.access_own_key);
        own.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        col.addView(own);
        new android.app.AlertDialog.Builder(a)
                .setTitle(nie.translator.rtranslator.R.string.access_title)
                .setView(col)
                .setPositiveButton(nie.translator.rtranslator.R.string.access_send, (d, w) -> {
                    final String key = own.getText().toString().trim();
                    final String n = name.getText().toString().trim();
                    if (key.startsWith("sk-ant-")) {   // their own key: straight to Anthropic, no relay
                        ClaudeKey.set(a, key);
                        p(a).edit().putBoolean(ClaudeTranslator.PREF_ON, true).apply();
                        android.widget.Toast.makeText(a, nie.translator.rtranslator.R.string.access_own_saved, android.widget.Toast.LENGTH_LONG).show();
                        if (done != null) done.run();
                        return;
                    }
                    if (!relay) {   // no relay to ask: only a key can be saved here
                        if (!key.isEmpty()) android.widget.Toast.makeText(a, nie.translator.rtranslator.R.string.access_bad_key, android.widget.Toast.LENGTH_LONG).show();
                        return;
                    }
                    if (n.isEmpty()) {
                        android.widget.Toast.makeText(a, nie.translator.rtranslator.R.string.access_name, android.widget.Toast.LENGTH_SHORT).show();
                        return;
                    }
                    Me.setName(a, n);   // mr64: Claude knows who "I" is on this phone
                    new Thread(() -> {
                        final String msg = send(a.getApplicationContext(), n, note.getText().toString().trim());
                        a.runOnUiThread(() -> {
                            android.widget.Toast.makeText(a, msg, android.widget.Toast.LENGTH_LONG).show();
                            if (done != null) done.run();
                        });
                    }, "access-send").start();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    @Override
    public boolean onStartJob(final JobParameters params) {
        new Thread(() -> {
            poll(this);
            jobFinished(params, false);
        }, "access-poll").start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return true;
    }
}

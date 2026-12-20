/*
 * Gappa 12-20 (owner request). Some phones never get Google push
 * (the Fire tablet: Fire OS blocks it for every app; phones without Play services; push broken some other way). On
 * those, Gappa keeps its own connection to the relay open in a foreground service with a small permanent
 * notification, the way Telegram and WhatsApp do without push, so calls ring and messages arrive with Gappa closed.
 *
 * When it switches on (automatic):
 *   - the build/phone has no Google push at all (no token), at once, or
 *   - the phone asks the relay for a test push to itself (POST /v1/chat/pushtest) and the test doesn't arrive within
 *     wait_min minutes, misses times in a row (a miss retests after wait_min; otherwise a test every every_min).
 *     The relay hands out these numbers with each test (vars PUSH_TEST_*), so they change without an app update.
 *     Defaults: every 6 h, 5 min wait, 2 misses.
 * Any push arriving (test, message, ring) switches it back off. Settings > "Stay connected" forces it on.
 *
 * Android 12+ won't start a foreground service from the background, so a phone that switches on in a background
 * test starts the service the next time Gappa opens (or the phone restarts). Calls builds only (BuildConfig.CALLS).
 * Licensed under the Apache License, Version 2.0.
 */
package nie.translator.rtranslator.chat;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

import androidx.core.app.NotificationCompat;

import org.json.JSONObject;

import nie.translator.rtranslator.BuildConfig;
import nie.translator.rtranslator.R;
import nie.translator.rtranslator.family.MyLanguage;
import nie.translator.rtranslator.tools.Diagnostics;

public class StayConnected extends Service {
    public static final String PREF_FORCE = "stayConnected";   // build 17 switch: always on (read once into PREF_MODE)
    /** mr117 review S3: the person decides. "auto" (default: on only when push fails), "on" (always), "off" (never). */
    public static final String PREF_MODE = "stayMode";
    static final String PREF_AUTO = "stayAuto", PREF_MISSES = "pushMisses", PREF_PING = "pushPingAt", PREF_TEST = "pushTestAt",
            PREF_EVERY = "pushTestEvery", PREF_WAIT = "pushTestWait", PREF_NEED = "pushTestMisses";
    static final int JOB = 7498, NOTIF = 7499;
    static final String CHANNEL = "gappa_stay2";   // mr118: LOW (was MIN, which some phones hide or demote)
    static final String ACTION_OFF = "app.gappa.stay.OFF";
    private static volatile boolean running;

    // ---------------------------------------------------------------- decisions (pure, unit-tested)

    /** After a test: the new miss count. */
    static int afterTest(int misses, boolean arrived) {
        return arrived ? 0 : misses + 1;
    }

    /** Whether the service should run. */
    static boolean wanted(String mode, boolean auto) {
        return "on".equals(mode) || (!"off".equals(mode) && auto);
    }

    /** When the next test job should run, in ms from now. */
    static long nextRun(long now, long pingAt, long testAt, int misses, int need, long everyMs, long waitMs) {
        if (pingAt > 0) return Math.max(0, pingAt + waitMs - now);   // judge the test in flight
        if (misses > 0 && misses < need) return 0;                     // a miss: test again now
        // (review M4: once enough tests missed, the next test is the regular one, not a job every minute)
        return Math.max(0, testAt + everyMs - now);
    }

    // ---------------------------------------------------------------- state

    private static SharedPreferences p(Context c) {
        return androidx.preference.PreferenceManager.getDefaultSharedPreferences(c.getApplicationContext());
    }

    public static boolean isRunning() {
        return running;
    }

    public static boolean on(Context c) {
        SharedPreferences sp = p(c);
        return BuildConfig.CALLS && wanted(mode(c), sp.getBoolean(PREF_AUTO, false));
    }

    public static String mode(Context c) {
        SharedPreferences sp = p(c);
        String m = sp.getString(PREF_MODE, null);
        if (m == null) {
            m = sp.getBoolean(PREF_FORCE, false) ? "on" : "auto";
            sp.edit().putString(PREF_MODE, m).apply();
        }
        return m;
    }

    public static void setMode(Context c, String m) {
        p(c).edit().putString(PREF_MODE, "on".equals(m) || "off".equals(m) ? m : "auto").apply();
        new Diagnostics.Row("stay").note("mode " + m).log();
        apply(c);
    }

    /** True when the automatic test switched it on (Settings explains why). */
    public static boolean auto(Context c) {
        return p(c).getBoolean(PREF_AUTO, false);
    }

    private static void setAuto(Context app, boolean v, String why) {
        SharedPreferences sp = p(app);
        if (sp.getBoolean(PREF_AUTO, false) == v) return;
        sp.edit().putBoolean(PREF_AUTO, v).apply();
        new Diagnostics.Row("stay").note((v ? "on: " : "off: ") + why).log();
        apply(app);
    }

    /** Gappa opened, the phone restarted, a setting changed: start or stop the service to match, and keep testing. */
    public static void apply(Context c) {
        if (!BuildConfig.CALLS) return;
        Context app = c.getApplicationContext();
        if (on(app) && !running) {
            try {
                if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(new Intent(app, StayConnected.class));
                else app.startService(new Intent(app, StayConnected.class));
            } catch (Throwable e) {   // Android 12+ from the background: starts when Gappa next opens
                new Diagnostics.Row("stay").note("start later: " + e.getClass().getSimpleName()).log();
            }
        } else if (!on(app) && running) {
            app.stopService(new Intent(app, StayConnected.class));
        }
        schedule(app, false);
    }

    /** A test push arrived. mr117 review M4: only the test in flight counts (its id comes back), and only a test
     *  switches the fallback off: an ordinary push getting through once doesn't prove push is reliable here. */
    public static synchronized void pushArrived(Context c, String n) {
        if (!BuildConfig.CALLS) return;
        Context app = c.getApplicationContext();
        SharedPreferences sp = p(app);
        long ping = sp.getLong(PREF_PING, 0);
        if (ping == 0 || !String.valueOf(ping).equals(n)) {
            new Diagnostics.Row("stay").note("late test push ignored").log();
            return;
        }
        new Diagnostics.Row("stay").note("test push arrived after " + Math.max(0, (System.currentTimeMillis() - ping) / 1000) + " s").log();
        sp.edit().putLong(PREF_PING, 0).putInt(PREF_MISSES, 0).apply();
        setAuto(app, false, "test push arrived");
    }

    /** After an app update: test again soon (Push.start sends the token first). */
    static void retestSoon(Context app) {
        p(app).edit().putLong(PREF_TEST, 0).apply();
        schedule(app, true);
    }

    private static void schedule(Context app, boolean replace) {
        JobScheduler js = (JobScheduler) app.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js == null || (!replace && js.getPendingJob(JOB) != null)) return;
        SharedPreferences sp = p(app);
        long now = System.currentTimeMillis();
        long wait = nextRun(now, sp.getLong(PREF_PING, 0), sp.getLong(PREF_TEST, 0), sp.getInt(PREF_MISSES, 0),
                sp.getInt(PREF_NEED, 2), sp.getLong(PREF_EVERY, 360) * 60000L, sp.getLong(PREF_WAIT, 5) * 60000L);
        wait = Math.max(wait, 60000L);   // give Firebase a minute to start / send its token after an open or update
        try {
            js.schedule(new JobInfo.Builder(JOB, new ComponentName(app, Test.class))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setMinimumLatency(wait)
                    .setPersisted(true)
                    .build());
        } catch (Throwable e) {
            new Diagnostics.Row("stay").note("schedule failed: " + e.getClass().getSimpleName()).log();
        }
    }

    /** One step of the push test: judge the test in flight, send a new one when due. Background thread. */
    static synchronized void step(Context app) {
        if (!BuildConfig.CALLS || !Chat.available(app)) return;
        SharedPreferences sp = p(app);
        long now = System.currentTimeMillis();
        int need = sp.getInt(PREF_NEED, 2);
        long ping = sp.getLong(PREF_PING, 0);
        if (ping > 0 && now - ping >= sp.getLong(PREF_WAIT, 5) * 60000L) {
            int misses = afterTest(sp.getInt(PREF_MISSES, 0), false);
            sp.edit().putLong(PREF_PING, 0).putInt(PREF_MISSES, misses).apply();
            new Diagnostics.Row("stay").note("test push missed (" + misses + " of " + need + ")").log();
            if (misses >= need) setAuto(app, true, misses + " test pushes missed");
        }
        if (!Push.on(app)) {   // no Google push on this phone/build at all
            setAuto(app, true, "no Google push");
            sp.edit().putLong(PREF_TEST, now).apply();
            return;
        }
        boolean due = sp.getLong(PREF_PING, 0) == 0 && (sp.getInt(PREF_MISSES, 0) > 0 && sp.getInt(PREF_MISSES, 0) < need
                || now - sp.getLong(PREF_TEST, 0) >= sp.getLong(PREF_EVERY, 360) * 60000L);
        if (!due) return;
        // review M4: the test's id is saved BEFORE asking, so a push faster than the relay's answer still counts
        sp.edit().putLong(PREF_PING, now).putLong(PREF_TEST, now).apply();
        try {
            ChatApi.Reply r = ChatApi.post(app, "/v1/chat/pushtest", new JSONObject().put("n", String.valueOf(now)));
            if (!r.ok()) {   // old relay, refused, offline: not the phone's push failing
                new Diagnostics.Row("stay").note("test refused " + r.status).log();
                if (sp.getLong(PREF_PING, 0) == now) sp.edit().putLong(PREF_PING, 0).apply();
                return;
            }
            SharedPreferences.Editor e = sp.edit()
                    .putLong(PREF_EVERY, r.json.optLong("every_min", 360))
                    .putLong(PREF_WAIT, r.json.optLong("wait_min", 5))
                    .putInt(PREF_NEED, r.json.optInt("misses", 2));
            if (r.json.optInt("sent", 0) > 0) {
                e.apply();
                new Diagnostics.Row("stay").note("test push sent").log();
            } else if (!r.json.optBoolean("no_token", false)) {   // Google refused or failed this time: try again later
                if (sp.getLong(PREF_PING, 0) == now) e.putLong(PREF_PING, 0);
                e.apply();
                new Diagnostics.Row("stay").note("test push not sent (relay/Google error), not counted").log();
            } else {   // the relay has no push token for this phone: a miss straight away
                if (sp.getLong(PREF_PING, 0) == now) e.putLong(PREF_PING, 0);
                int misses = afterTest(sp.getInt(PREF_MISSES, 0), false);
                e.putInt(PREF_MISSES, misses).apply();
                new Diagnostics.Row("stay").note("test push not sent (no token at relay) (" + misses + ")").log();
                if (misses >= r.json.optInt("misses", 2)) setAuto(app, true, "relay has no push token");
                Push.start(app);
            }
        } catch (Throwable ex) {
            new Diagnostics.Row("stay").note("test failed: " + ex.getClass().getSimpleName()).log();
        }
    }

    /** The push test, as a job (runs with the app closed). */
    public static class Test extends JobService {
        @Override
        public boolean onStartJob(JobParameters params) {
            final Context app = getApplicationContext();
            Chat.io.execute(() -> {
                try {
                    step(app);
                } catch (Throwable ignored) {
                }
                jobFinished(params, false);
                schedule(app, true);   // after finishing: re-scheduling the same id while it runs cancels it (seen on the Fire)
            });
            return true;
        }

        @Override
        public boolean onStopJob(JobParameters params) {
            return true;
        }
    }

    /** Phone restarted or Gappa updated: the service may start from here (Android allows it after boot). */
    public static class Boot extends BroadcastReceiver {
        @Override
        public void onReceive(Context c, Intent i) {
            if (!BuildConfig.CALLS) return;
            Context app = c.getApplicationContext();
            String a = i == null ? null : i.getAction();
            if (!Intent.ACTION_BOOT_COMPLETED.equals(a) && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(a)) return;
            if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(a)) retestSoon(app);
            apply(app);
        }
    }

    /** The notification's "Turn off" button (not exported: only our own PendingIntent reaches it). */
    public static class Off extends BroadcastReceiver {
        @Override
        public void onReceive(Context c, Intent i) {
            if (i != null && ACTION_OFF.equals(i.getAction())) setMode(c.getApplicationContext(), "off");
        }
    }

    // ---------------------------------------------------------------- the service

    @Override
    public void onCreate() {
        super.onCreate();
        running = true;
        Notification n = notification(this);
        try {
            if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIF, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING);
            else startForeground(NOTIF, n);
        } catch (Throwable e) {
            new Diagnostics.Row("stay").note("foreground refused: " + e.getClass().getSimpleName()).log();
            running = false;
            stopSelf();
            return;
        }
        new Diagnostics.Row("stay").note("service started").log();
        LiveLink.hold(this, true);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!on(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        return START_STICKY;   // Android restarts it if it has to kill it
    }

    @Override
    public void onDestroy() {
        running = false;
        LiveLink.hold(this, false);
        new Diagnostics.Row("stay").note("service stopped").log();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private static Notification notification(Context c) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26 && nm != null && nm.getNotificationChannel(CHANNEL) == null) {
            try {
                nm.deleteNotificationChannel("gappa_stay");
            } catch (Throwable ignored) {
            }
            NotificationChannel ch = new NotificationChannel(CHANNEL, MyLanguage.pick(c, "Staying connected", "जोडलेले राहणे"), NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        boolean forced = "on".equals(mode(c));
        PendingIntent off = PendingIntent.getBroadcast(c, NOTIF + 1, new Intent(c, Off.class).setAction(ACTION_OFF),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent open = new Intent(c, ChatsActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pi = PendingIntent.getActivity(c, NOTIF, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new NotificationCompat.Builder(c, CHANNEL)
                .setSmallIcon(R.drawable.mic_icon)
                .setContentTitle(MyLanguage.pick(c, "Gappa is staying connected", "गप्पा जोडलेले आहे"))
                .setContentText(forced
                        ? MyLanguage.pick(c, "You turned this on in Settings, so calls and messages arrive right away.", "तुम्ही सेटिंग्जमध्ये हे चालू केले आहे, त्यामुळे कॉल आणि संदेश लगेच येतात.")
                        : MyLanguage.pick(c, "Google's notifications don't reach this phone, so Gappa keeps its own connection for calls and messages.", "या फोनवर Google च्या सूचना पोहोचत नाहीत, म्हणून कॉल आणि संदेशांसाठी गप्पा स्वतःचे कनेक्शन ठेवते."))
                .setStyle(new NotificationCompat.BigTextStyle())
                .setContentIntent(pi)
                .setOngoing(true)
                .setShowWhen(false)
                .addAction(0, MyLanguage.pick(c, "Turn off", "बंद करा"), off)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .build();
    }
}

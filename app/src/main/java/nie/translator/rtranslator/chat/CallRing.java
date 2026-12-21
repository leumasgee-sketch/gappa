package nie.translator.rtranslator.chat;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.RingtoneManager;
import android.os.Build;

import androidx.core.app.NotificationCompat;

import org.json.JSONObject;

import java.util.Map;

import nie.translator.rtranslator.R;
import nie.translator.rtranslator.family.MyLanguage;
import nie.translator.rtranslator.tools.Diagnostics;

/**
 * mr115: an incoming Gappa call. The relay's push ({t:"call", chat, call, from, name, video, act}) shows a ringing
 * notification with Answer and Decline (heads-up; on the lock screen too). "cancel" (they hung up, or nobody answered
 * in 45 s) turns it into a missed-call notification. No full-screen takeover: Play only allows that to calling apps.
 */
public final class CallRing extends BroadcastReceiver {
    static final String CHANNEL = "gappa_calls", MISSED_CHANNEL = "gappa_missed_calls";
    static final int NOTIF = 7310, MISSED = 7311;
    static final String ACTION_DECLINE = "app.gappa.CALL_DECLINE";

    /** From the push service. */
    /** mr117 review M2: the same ring can come by push (Firebase thread) and the live link (OkHttp thread) at once; one at a time. */
    public static synchronized void push(Context c, Map<String, String> d) {
        Context app = c.getApplicationContext();
        String chat = d.get("chat"), call = d.get("call"), from = d.get("caller") != null ? d.get("caller") : d.get("from"), name = d.get("name");
        boolean video = "1".equals(d.get("video"));
        if (!nie.translator.rtranslator.BuildConfig.CALLS) return;   // review A8: no calls in this build, whatever arrives
        // 12-19 (test phone never rang, and nothing showed why): every way out of here leaves a row
        new Diagnostics.Row("call").note("ring push received (" + d.get("act") + ")").log();
        if (chat == null || call == null || !call.matches("[A-Za-z0-9_-]{8,64}")) {
            new Diagnostics.Row("call").note("ring push ignored: bad chat or call id").log();
            return;
        }
        if ("cancel".equals(d.get("act"))) {
            // review 12-19: the call session lives on the main thread; ending it from the push thread could race Answer
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                CallSession s = CallSession.current();
                boolean answered = s != null && s.call.equals(call) && s.state() != CallSession.State.RINGING_IN;
                if (!answered) {
                    cancel(app, call);
                    missed(app, chat, name, video);
                    CallLog.add(app, chat, call, from == null ? "" : from, false, CallLog.code(video, 0, false, "missed"));   // build 8
                    if (s != null && s.call.equals(call)) s.theyGaveUp();
                }
                new Diagnostics.Row("call").note("ring cancelled" + (answered ? " (already answered)" : "")).log();
            });
            return;
        }
        CallSession s = CallSession.current();
        if (s != null && !s.call.equals(call) && s.staleRing()) {   // 12-20: an old ring whose cancel got lost isn't a call
            new Diagnostics.Row("call").note("old ring closed for a new call").log();
            final CallSession old = s;
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> { cancel(app, old.call); old.theyGaveUp(); });
            s = null;
        }
        if (s != null && s.state() != CallSession.State.ENDED) {
            if (!s.call.equals(call)) declineQuietly(app, chat, call, "busy");   // already on a call
            new Diagnostics.Row("call").note("ring push ignored: " + (s.call.equals(call) ? "same call already open" : "busy on another call")).log();
            return;
        }
        // build 8 (review A6): the same ring arriving twice (push retries) rings once
        String[] now = ringing;
        if (now != null && call.equals(now[1]) && android.os.SystemClock.elapsedRealtime() < ringingUntil) {
            new Diagnostics.Row("call").note("ring push ignored: already ringing").log();
            return;
        }
        Chat.Room r = Chat.room(app, chat);
        if (r == null || r.group() || from == null || !r.members.contains(from)) {
            // a chat this phone doesn't know yet: sync once so the name and room exist, then ring
            try {
                Chat.sync(app);
            } catch (Throwable ignored) {
            }
            r = Chat.room(app, chat);
            if (r == null || r.group()) {
                new Diagnostics.Row("call").note("ring push ignored: " + (r == null ? "chat not known on this phone" : "group chat")).log();
                return;
            }
        }
        String who = name == null || name.trim().isEmpty() ? Chat.nameOf(app, from == null ? "" : from) : name.trim();
        ring(app, chat, call, from == null ? "" : from, who, video);
    }

    private static void ring(Context app, String chat, String call, String from, String who, boolean video) {
        NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        channels(app, nm);
        Intent show = CallActivity.incomingIntent(app, chat, call, from, who, video, false);
        Intent answer = CallActivity.incomingIntent(app, chat, call, from, who, video, true);
        Intent decline = new Intent(app, CallRing.class).setAction(ACTION_DECLINE).putExtra("chat", chat).putExtra("call", call);
        // build 8 (review A6): each call's buttons are their own (extras alone don't make PendingIntents different), so an
        // old notification's Decline can't act on a newer call
        show.setData(android.net.Uri.parse("gappa-call://" + call + "/show"));
        answer.setData(android.net.Uri.parse("gappa-call://" + call + "/answer"));
        decline.setData(android.net.Uri.parse("gappa-call://" + call + "/decline"));
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pShow = PendingIntent.getActivity(app, 1, show, flags);
        PendingIntent pAnswer = PendingIntent.getActivity(app, 2, answer, flags);
        PendingIntent pDecline = PendingIntent.getBroadcast(app, 3, decline, flags);
        String title = MyLanguage.pick(app, who + " is calling", who + " कॉल करत आहेत");
        String text = video ? MyLanguage.pick(app, "Gappa video call, with captions", "गप्पा व्हिडिओ कॉल, मथळ्यांसह")
                : MyLanguage.pick(app, "Gappa voice call, with captions", "गप्पा व्हॉइस कॉल, मथळ्यांसह");
        // Gappa Test build 3 (owner 12-19: couldn't answer from the lock screen): a real incoming-call notification.
        // The full-screen intent opens the Answer screen over the lock screen (or as a heads-up while the phone is in use);
        // CallStyle draws the big green Answer / red Decline buttons the phone uses for its own calls.
        android.app.Notification n;
        if (Build.VERSION.SDK_INT >= 31) {
            android.app.Person caller = new android.app.Person.Builder().setName(who).setImportant(true).build();
            n = new android.app.Notification.Builder(app, CHANNEL)
                    .setSmallIcon(R.drawable.mic_icon)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setCategory(android.app.Notification.CATEGORY_CALL)
                    .setVisibility(android.app.Notification.VISIBILITY_PUBLIC)
                    .setOngoing(true)
                    .setAutoCancel(true)
                    .setTimeoutAfter(CallSession.RING_MS)
                    .setContentIntent(pShow)
                    .setFullScreenIntent(pShow, true)
                    .setStyle(android.app.Notification.CallStyle.forIncomingCall(caller, pDecline, pAnswer).setIsVideo(video))
                    .build();
        } else {
            n = new NotificationCompat.Builder(app, CHANNEL)
                    .setSmallIcon(R.drawable.mic_icon)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setCategory(NotificationCompat.CATEGORY_CALL)
                    .setPriority(NotificationCompat.PRIORITY_MAX)
                    .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                    .setOngoing(true)
                    .setAutoCancel(true)
                    .setTimeoutAfter(CallSession.RING_MS)
                    .setContentIntent(pShow)
                    .setFullScreenIntent(pShow, true)
                    .addAction(0, MyLanguage.pick(app, "Decline", "नाकारा"), pDecline)
                    .addAction(0, MyLanguage.pick(app, "Answer", "उत्तर द्या"), pAnswer)
                    .build();
        }
        ringing = new String[]{chat, call, from, who, video ? "1" : "0"};
        ringingUntil = android.os.SystemClock.elapsedRealtime() + CallSession.RING_MS;
        if (Build.VERSION.SDK_INT >= 34 && !nm.canUseFullScreenIntent()) {
            new Diagnostics.Row("call").note("full-screen ring not allowed on this phone (Settings > Apps > special access)").log();
            // build 10: the Chats screen asks again only after a call has actually rung small like this
            androidx.preference.PreferenceManager.getDefaultSharedPreferences(app).edit().putBoolean("callRangSmall", true).apply();
        }
        n.flags |= android.app.Notification.FLAG_INSISTENT;   // rings until answered, declined or timed out
        nm.notify(call, NOTIF, n);
        screenOn(app);
        new Diagnostics.Row("call").note("ringing" + (video ? " video" : " voice")).log();
        // 12-20 (Fire test: the ring arrived and the notification rang, but with Gappa on screen Android shows only a
        // small heads-up, which Fire OS hides): while Gappa is on screen, open the Answer screen straight away, as phone
        // apps do. Allowed: an app on screen may start its own activities.
        if (app instanceof nie.translator.rtranslator.Global && ((nie.translator.rtranslator.Global) app).isForeground() && !TestPartner.on(app)) {
            try {
                app.startActivity(new Intent(show).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                new Diagnostics.Row("call").note("ringing: Answer screen opened (app on screen)").log();
            } catch (Throwable e) {
                new Diagnostics.Row("call").note("ringing: could not open Answer screen: " + e.getClass().getSimpleName()).log();
            }
        }
        if (TestPartner.on(app)) {   // Gappa Test partner phone: answers by itself after two rings
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
                CallSession cur = CallSession.current();
                if (cur != null && cur.call.equals(call) && cur.state() != CallSession.State.RINGING_IN) return;
                String[] r = ringing;
                if (r == null || !call.equals(r[1])) return;   // review 12-19: the caller gave up meanwhile
                try {
                    app.startActivity(answer);
                    new Diagnostics.Row("call").note("test partner opening the call screen to answer").log();
                } catch (Throwable e) {
                    new Diagnostics.Row("call").note("test partner could not open the call screen: " + e.getClass().getSimpleName()).log();
                }
            }, 4000);
        }
    }

    private static void missed(Context app, String chat, String name, boolean video) {
        NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        channels(app, nm);
        Intent open = new Intent(app, ChatActivity.class).putExtra(ChatActivity.EXTRA_CHAT, chat).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .setData(android.net.Uri.parse("gappa-chat://" + chat + "/missed"));   // review M2: each chat's own tap target
        PendingIntent pi = PendingIntent.getActivity(app, 4, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        String who = name == null || name.trim().isEmpty() ? MyLanguage.pick(app, "someone", "कोणीतरी") : name.trim();
        nm.notify(chat, MISSED, new NotificationCompat.Builder(app, MISSED_CHANNEL)
                .setSmallIcon(R.drawable.mic_icon)
                .setContentTitle(MyLanguage.pick(app, "Missed call from " + who, who + " यांचा कॉल चुकला"))
                .setContentText(video ? MyLanguage.pick(app, "Gappa video call", "गप्पा व्हिडिओ कॉल") : MyLanguage.pick(app, "Gappa voice call", "गप्पा व्हॉइस कॉल"))
                .setCategory(NotificationCompat.CATEGORY_MISSED_CALL)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build());
    }

    /** The call ringing on this phone right now, so opening the app shows its Answer screen: {chat, call, from, who, video}. */
    private static volatile String[] ringing;
    private static volatile long ringingUntil;

    /** A call is ringing on this phone right now (the app must not close itself meanwhile). */
    public static boolean isRinging() {
        return ringing != null && android.os.SystemClock.elapsedRealtime() < ringingUntil;
    }

    /** Opening Gappa while a call rings goes straight to its Answer screen (owner 12-19: the app opened to chats). */
    public static boolean showIfRinging(android.app.Activity from) {
        String[] r = ringing;
        if (r == null || android.os.SystemClock.elapsedRealtime() > ringingUntil) return false;
        CallSession s = CallSession.current();
        if (s != null && s.state() != CallSession.State.ENDED && !s.call.equals(r[1])) return false;
        from.startActivity(CallActivity.incomingIntent(from, r[0], r[1], r[2], r[3], "1".equals(r[4]), false));
        return true;
    }

    /**
     * mr121 (tablet test: the screen went dark partway through a ring): keep the screen lit while the call rings, like
     * the phone's own calls. Ends when the ring is cancelled/answered, or after RING_MS at the latest. The deprecated
     * screen lock level is still the only way for a non-activity to hold the screen on; the Answer screen keeps it on itself.
     */
    private static android.os.PowerManager.WakeLock screen;

    @SuppressWarnings("deprecation")
    private static synchronized void screenOn(Context app) {
        try {
            android.os.PowerManager pm = (android.os.PowerManager) app.getSystemService(Context.POWER_SERVICE);
            if (pm == null) return;
            if (screen == null) {
                screen = pm.newWakeLock(android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK | android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP, "gappa:ring");
                screen.setReferenceCounted(false);
            }
            screen.acquire(CallSession.RING_MS);
        } catch (Throwable e) {
            new Diagnostics.Row("call").note("ring: could not keep the screen on: " + e.getClass().getSimpleName()).log();
        }
    }

    private static synchronized void screenOff() {
        try {
            if (screen != null && screen.isHeld()) screen.release();
        } catch (Throwable ignored) {
        }
    }

    static void cancel(Context c, String call) {
        if (ringing != null && call != null && call.equals(ringing[1])) {
            ringing = null;
            screenOff();
        }
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null && call != null) nm.cancel(call, NOTIF);
    }

    private static void channels(Context app, NotificationManager nm) {
        if (Build.VERSION.SDK_INT < 26) return;
        if (nm.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, MyLanguage.pick(app, "Gappa calls", "गप्पा कॉल"), NotificationManager.IMPORTANCE_HIGH);
            ch.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE), new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
            ch.enableVibration(true);
            ch.setVibrationPattern(new long[]{0, 800, 600, 800});
            ch.setLockscreenVisibility(android.app.Notification.VISIBILITY_PUBLIC);
            nm.createNotificationChannel(ch);
        }
        if (nm.getNotificationChannel(MISSED_CHANNEL) == null)
            nm.createNotificationChannel(new NotificationChannel(MISSED_CHANNEL, MyLanguage.pick(app, "Missed Gappa calls", "चुकलेले गप्पा कॉल"), NotificationManager.IMPORTANCE_DEFAULT));
    }

    /** Decline (or "busy") without setting anything up: joins the call's line just long enough to say so. */
    static void declineQuietly(Context c, String chat, String call) {
        declineQuietly(c, chat, call, "decline");
    }

    static void declineQuietly(Context c, String chat, String call, String what) {
        Context app = c.getApplicationContext();
        cancel(app, call);
        final CallSignal[] s = new CallSignal[1];
        s[0] = new CallSignal(app, chat, call, new CallSignal.Listener() {
            public void message(JSONObject o) {
                if ("joined".equals(o.optString("t"))) {
                    s[0].send(new CallSession.JSONObjectBuilder().put("t", what).json);
                    new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(s[0]::close, 800);
                }
            }

            public void closed(boolean failed) {
            }
        });
        s[0].open();
        new Diagnostics.Row("call").note(what).log();
    }

    @Override
    public void onReceive(Context c, Intent i) {
        if (!ACTION_DECLINE.equals(i.getAction())) return;
        String chat = i.getStringExtra("chat"), call = i.getStringExtra("call");
        if (chat == null || call == null) return;
        CallSession s = CallSession.current();
        if (s != null && s.call.equals(call) && s.state() == CallSession.State.RINGING_IN) s.hangUp();
        else if (s != null && s.call.equals(call)) return;   // review A6: already answered (or over): an old button does nothing
        else {
            String[] r = ringing;
            if (r != null && call.equals(r[1]))   // build 8: the call log shows it was declined here
                CallLog.add(c, chat, call, r[2], false, CallLog.code("1".equals(r[4]), 0, false, "declined"));
            declineQuietly(c, chat, call);
        }
    }

    /**
     * Build 4: Android 14+ phones can block the full-screen ring (the owner's Pixel 7 did), so a call shows only as a
     * notification on the lock screen. Ask on the Chats screen, with a button to the exact setting. Build 10 (the owner:
     * "why does it have to ask daily"): asks once, then again only after a call really rang as a small notification.
     */
    /** Android 14+ with full-screen ringing switched off for Gappa. */
    public static boolean fullScreenBlocked(Context c) {
        if (Build.VERSION.SDK_INT < 34) return false;
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        return nm != null && !nm.canUseFullScreenIntent();
    }

    /** Android's "Allow full screen notifications" page for Gappa (or its app page). */
    public static void openFullScreenSetting(android.app.Activity a) {
        new Diagnostics.Row("call").note("opened full-screen ring setting").log();
        try {
            a.startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                    android.net.Uri.parse("package:" + a.getPackageName())));
        } catch (Exception e) {
            a.startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.parse("package:" + a.getPackageName())));
        }
    }

    public static void askFullScreenIfBlocked(android.app.Activity a) {
        if (Build.VERSION.SDK_INT < 34) return;
        NotificationManager nm = a.getSystemService(NotificationManager.class);
        if (nm == null || nm.canUseFullScreenIntent()) return;
        android.content.SharedPreferences sp = androidx.preference.PreferenceManager.getDefaultSharedPreferences(a);
        // owner 12-20: Android switches this off again on every app update. Asking after each small ring nagged him;
        // once per update is fine ("we will just have to make sure we are batching"). Also in the call's ⋯ menu.
        long updated = 0;
        try {
            updated = a.getPackageManager().getPackageInfo(a.getPackageName(), 0).lastUpdateTime;
        } catch (Exception ignored) {
        }
        if (sp.getLong("callFullScreenAskedFor", -1) == updated) return;
        sp.edit().putLong("callFullScreenAskedFor", updated).putLong("callFullScreenAsked", System.currentTimeMillis()).apply();
        new android.app.AlertDialog.Builder(a)
                .setTitle(MyLanguage.pick(a, "Let calls ring on the lock screen", "लॉक स्क्रीनवर कॉल वाजू द्या"))
                .setMessage(MyLanguage.pick(a, "Right now a Gappa call shows only as a small notification when your phone is locked. "
                                + "Turn on \"Allow full screen notifications\" so you can answer straight from the lock screen.",
                        "सध्या फोन लॉक असताना गप्पा कॉल फक्त छोट्या सूचनेत दिसतो. लॉक स्क्रीनवरूनच उत्तर देण्यासाठी "
                                + "\"Allow full screen notifications\" चालू करा."))
                .setPositiveButton(MyLanguage.pick(a, "Open setting", "सेटिंग उघडा"), (d, w) -> openFullScreenSetting(a))
                .setNegativeButton(MyLanguage.pick(a, "Not now", "आता नाही"), null)
                .show();
        new Diagnostics.Row("call").note("asked for full-screen ring").log();
    }
}

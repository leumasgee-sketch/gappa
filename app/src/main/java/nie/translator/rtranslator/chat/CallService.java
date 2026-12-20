package nie.translator.rtranslator.chat;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

import androidx.core.app.NotificationCompat;

import nie.translator.rtranslator.R;
import nie.translator.rtranslator.family.MyLanguage;
import nie.translator.rtranslator.tools.Diagnostics;

/**
 * mr115: keeps a Gappa call going while the screen is off or another app is open (microphone, and camera for
 * video calls). It holds no call state itself: the call lives in CallSession; this only shows "On a Gappa call"
 * with Return and Hang up, and stops when the call ends.
 */
public class CallService extends Service {
    static final String CHANNEL = "gappa_call_ongoing2", ACTION_HANG_UP = "app.gappa.CALL_HANG_UP";
    static final int NOTIF = 7312;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        CallSession s = CallSession.current();
        if (intent != null && ACTION_HANG_UP.equals(intent.getAction())) {
            // review B5: an old notification's Hang up must not end a newer call
            String which = intent.getStringExtra("call");
            // ChatGPT build-12 review A7: an old notification's Hang up does nothing at all to a newer call (it used to
            // stop the service, so the new call lost its "on a call" notification)
            if (s != null && which != null && which.equals(s.call)) {
                s.hangUp();
                stopSelf();
            } else if (s == null || s.state() == CallSession.State.ENDED) stopSelf();
            return START_NOT_STICKY;
        }
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26 && nm != null && nm.getNotificationChannel(CHANNEL) == null)
        {
            // build 10: DEFAULT (not LOW) so the call shows in the status bar and near the top of the shade; silent
            NotificationChannel ch = new NotificationChannel(CHANNEL, MyLanguage.pick(this, "Gappa call in progress", "चालू गप्पा कॉल"), NotificationManager.IMPORTANCE_DEFAULT);
            ch.setSound(null, null);
            ch.enableVibration(false);
            nm.createNotificationChannel(ch);
            try {
                nm.deleteNotificationChannel("gappa_call_ongoing");   // the old quiet one
            } catch (Throwable ignored) {
            }
        }
        int fl = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        PendingIntent back = PendingIntent.getActivity(this, 5, CallActivity.returnIntent(this), fl);
        // review A7: one Hang up link per call (its own data URI), so an old one can't carry a newer call's id
        String cid = s == null ? "" : s.call;
        PendingIntent hang = PendingIntent.getService(this, 6, new Intent(this, CallService.class).setAction(ACTION_HANG_UP)
                .setData(android.net.Uri.parse("gappa-call://hangup/" + android.net.Uri.encode(cid)))
                .putExtra("call", cid), fl);
        boolean over = s == null || s.state() == CallSession.State.ENDED;   // still call startForeground first (Android requires it)
        String who = over || s.peerName.isEmpty() ? "" : " " + MyLanguage.pick(this, "with " + s.peerName, s.peerName + " यांच्याशी");
        String title = MyLanguage.pick(this, "On a Gappa call", "गप्पा कॉल चालू") + who;
        String text = MyLanguage.pick(this, "Tap to return to the call", "कॉलवर परत जाण्यासाठी टॅप करा");
        Notification n = null;
        if (Build.VERSION.SDK_INT >= 31 && !over) {
            // build 10: a real "ongoing call" (green call chip in the status bar on newer Android, top of the shade)
            try {
                android.app.Person peer = new android.app.Person.Builder()
                        .setName(s.peerName.isEmpty() ? MyLanguage.pick(this, "Gappa call", "गप्पा कॉल") : s.peerName).setImportant(true).build();
                n = new Notification.Builder(this, CHANNEL)
                        .setSmallIcon(R.drawable.mic_icon)
                        .setContentTitle(title)
                        .setContentText(text)
                        .setCategory(Notification.CATEGORY_CALL)
                        .setOngoing(true)
                        .setUsesChronometer(true)
                        .setContentIntent(back)
                        .setStyle(Notification.CallStyle.forOngoingCall(peer, hang).setIsVideo(s.video()))
                        .build();
            } catch (Throwable e) {
                new Diagnostics.Row("call").note("call notification: " + e.getClass().getSimpleName()).log();
            }
        }
        Notification plain = new NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.mic_icon)
                .setContentTitle(title)
                .setContentText(text)
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setOngoing(true)
                .setContentIntent(back)
                .addAction(0, MyLanguage.pick(this, "Hang up", "कॉल बंद करा"), hang)
                .build();
        if (n == null) n = plain;
        int type = 0;
        if (Build.VERSION.SDK_INT >= 30) {
            // review B5: only the types whose permission is granted (Android 14 refuses the rest)
            if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED)
                type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
            if (!over && s.video() && checkSelfPermission(android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED)
                type |= ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA;
        }
        if (n != plain && foreground(n, type)) {
            if (over) stopSelf();
            return START_NOT_STICKY;
        }
        if (n != plain) new Diagnostics.Row("call").note("call-style notification refused, plain one used").log();
        // review B5: if Android refuses even the plain one, stop the service now (a started service that never goes
        // foreground crashes the app after a few seconds); the call goes on while its screen is open
        if (!foreground(plain, type) || over) stopSelf();
        return START_NOT_STICKY;
    }

    /** build 10: false when Android refuses (so the call-style notification can fall back to the plain one). */
    private boolean foreground(Notification n, int type) {
        try {
            if (Build.VERSION.SDK_INT >= 30) startForeground(NOTIF, n, type);
            else startForeground(NOTIF, n);
            return true;
        } catch (Throwable e) {
            // the call still works while Gappa is on screen; it may stop if the screen turns off
            new Diagnostics.Row("call").note("foreground refused: " + e.getClass().getSimpleName()).log();
            return false;
        }
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // swiping Gappa away from recent apps keeps the call (like a phone app); Hang up is on the notification
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}

package nie.translator.rtranslator.family;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import androidx.preference.PreferenceManager;

import nie.translator.rtranslator.R;
import nie.translator.rtranslator.tools.Diagnostics;
import nie.translator.rtranslator.tools.ModelStore;

/**
 * mr112 (owner request): after "Skip for now" on the download step, one
 * notification a day says the language files are not there yet, until they are. The bar at the top of every tab
 * (tools/NavBar.nag) is the other half. Both stop by themselves the moment the files are in place.
 */
public class DownloadNag extends JobService {
    private static final int JOB = 7494, NOTIF = 7491;   // 12-20: was 7490, the SAME id as the chat check (Chat.JOB): stop() cancelled the chat backstop job
    private static final String CHANNEL = "gappa_download_reminder";
    private static final long DAY = 24 * 60 * 60 * 1000L;

    /** Called on every app start; cheap when nothing is missing or the job is already there. */
    public static void schedule(Context c) {
        JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js == null) return;
        if (!due(c)) {
            stop(c);
            return;
        }
        if (js.getPendingJob(JOB) != null) return;
        js.schedule(new JobInfo.Builder(JOB, new ComponentName(c, DownloadNag.class)).setPeriodic(DAY).setPersisted(true).build());
    }

    /** Files missing and setup already walked through (during setup the download step itself is on screen). */
    static boolean due(Context c) {
        try {
            if (ModelStore.problems(c).isEmpty()) return false;
        } catch (Throwable t) {
            return false;
        }
        return PreferenceManager.getDefaultSharedPreferences(c).getInt(SetupActivity.PREF_WIZARD, 0) >= SetupActivity.WIZARD;
    }

    public static void stop(Context c) {
        JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js != null && js.getPendingJob(JOB) != null) js.cancel(JOB);
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.cancel(NOTIF);
    }

    @Override
    public boolean onStartJob(JobParameters params) {
        if (!due(this)) {
            stop(this);
            return false;
        }
        try {
            show(this);
        } catch (Throwable t) {
            new Diagnostics.Row("download_nag").note("not shown: " + t.getClass().getSimpleName()).log();
        }
        return false;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return false;
    }

    static void show(Context c) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (Build.VERSION.SDK_INT >= 26)
            nm.createNotificationChannel(new NotificationChannel(CHANNEL, MyLanguage.pick(c, "Download reminder", "डाउनलोडची आठवण"), NotificationManager.IMPORTANCE_DEFAULT));
        boolean running = ModelDownload.running();
        PendingIntent open = PendingIntent.getActivity(c, NOTIF,
                new Intent(c, SetupActivity.class).putExtra(SetupActivity.EXTRA_DOWNLOAD_ONLY, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        String title = MyLanguage.pick(c, "Gappa's download is not finished", "गप्पाचे डाउनलोड पूर्ण झालेले नाही");
        String text = running
                ? MyLanguage.pick(c, "Still downloading. Keep the phone on Wi-Fi. Speech and offline translation work once it finishes.",
                "अजून डाउनलोड होत आहे. फोन Wi-Fi वर ठेवा. पूर्ण झाल्यावर बोलणे आणि ऑफलाइन भाषांतर चालेल.")
                : MyLanguage.pick(c, "Tap to finish it. Until then Gappa can't listen to speech or translate without the internet.",
                "पूर्ण करण्यासाठी दाबा. तोपर्यंत गप्पाला बोलणे ऐकता येत नाही आणि इंटरनेटशिवाय भाषांतर होत नाही.");
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(c, CHANNEL) : new Notification.Builder(c);
        b.setSmallIcon(R.drawable.ic_g_translate).setContentTitle(title).setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text)).setContentIntent(open).setAutoCancel(true).setOnlyAlertOnce(true);
        nm.notify(NOTIF, b.build());
        new Diagnostics.Row("download_nag").note(running ? "shown (downloading)" : "shown (not downloading)").log();
    }
}

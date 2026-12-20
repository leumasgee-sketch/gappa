package nie.translator.rtranslator.family;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;

import nie.translator.rtranslator.tools.Diagnostics;
import nie.translator.rtranslator.tools.History;
import nie.translator.rtranslator.tools.LogSender;

/**
 * mr57 (owner 2026-12-12): each person decides for themselves, on first launch (and in Settings):
 * - shareLogs: send app diagnostics (timings, errors, memory; no message text). Opted-in phones upload
 *   once a day on Wi-Fi by themselves (the job below); the Send logs button still works.
 * - shareTraining: also send translation pairs (files/corrections.csv: the app's translation and Claude's)
 *   to improve the offline models. Off = the phone sends no translation text at all.
 * - keepHistory: keep a history of translations on this phone (⋮ > Transcript and the transcript CSV).
 *   Transcripts are never sent, whatever is chosen. mr114: chat messages you send count as training pairs when training is on.
 * All three are off until chosen. The job class is the daily upload.
 */
public class Privacy extends JobService {
    public static final String PREF_LOGS = "shareLogs";
    public static final String PREF_TRAINING = "shareTraining";
    public static final String PREF_HISTORY = "keepHistory";
    /**
     * mr114 (owner 12-19): sent Gappa Chat lines as training pairs. Saying yes to training from mr114 on includes
     * them (the consent text says so); phones that said yes earlier, under "chat messages are never included", are
     * asked once on the Chats screen and send nothing from chats until they answer.
     */
    public static final String PREF_CHAT_TRAINING = "shareChatTraining";
    public static final String PREF_ASKED = "privacyAsked";
    private static final int JOB_DAILY = 7460;
    /**
     * mr111 (12-18: a phone on mobile data only never sent a daily report): the daily job waits for Wi-Fi,
     * and Android treats any mobile data as metered, so a phone that's never on Wi-Fi never reported. This second
     * daily job may use mobile data, but only sends when nothing went out for 2 days. Reports are about 100 KB; voice
     * clips still wait for Wi-Fi.
     */
    private static final int JOB_ANY = 7461;
    static final long MOBILE_AFTER_MS = 48L * 3600 * 1000;

    private static SharedPreferences p(Context c) {
        return androidx.preference.PreferenceManager.getDefaultSharedPreferences(c.getApplicationContext());
    }

    public static boolean shareLogs(Context c) {
        return p(c).getBoolean(PREF_LOGS, false);
    }

    public static boolean shareTraining(Context c) {
        return shareLogs(c) && p(c).getBoolean(PREF_TRAINING, false);
    }

    public static boolean shareChatTraining(Context c) {
        return shareTraining(c) && p(c).getBoolean(PREF_CHAT_TRAINING, false);
    }

    /** True when this phone said yes to training before chats were included and hasn't been asked about chats. */
    public static boolean chatTrainingUnasked(Context c) {
        return shareTraining(c) && !p(c).contains(PREF_CHAT_TRAINING);
    }

    /** mr114: the person's own answer to the chat question (yes / no), from the chat dialog, setup or Settings. */
    public static void setChatTraining(Context c, boolean on) {
        set(c, PREF_CHAT_TRAINING, on);
    }

    /** mr114: unasked (null), no or yes. */
    public static Boolean chatTrainingAnswer(Context c) {
        return p(c).contains(PREF_CHAT_TRAINING) ? p(c).getBoolean(PREF_CHAT_TRAINING, false) : null;
    }

    public static boolean keepHistory(Context c) {
        return p(c).getBoolean(PREF_HISTORY, false);
    }

    /** True once the person has seen the choices (first launch, or the first start after updating to mr57). */
    public static boolean asked(Context c) {
        return p(c).getBoolean(PREF_ASKED, false);
    }

    public static void set(Context c, String key, boolean on) {
        boolean pairsBefore = shareTraining(c);
        p(c).edit().putBoolean(key, on).putBoolean(PREF_ASKED, true).apply();
        if (!pairsBefore && shareTraining(c)) {
            consentBoundary(c);
        }
        // mr114 (reviews): chat training is its own yes. Nothing here turns it ON (only setChatTraining, from a question
        // that names chats); anything that switches it off, or switches off what it needs, deletes unsent chat rows.
        if ((PREF_CHAT_TRAINING.equals(key) || PREF_TRAINING.equals(key) || PREF_LOGS.equals(key)) && !on) ChatTraining.purge(c);
        if (PREF_HISTORY.equals(key) && !on) clearHistory(c);
        if (VoiceShare.PREF.equals(key) && !on) VoiceShare.clear(c);   // mr63
        if (PREF_LOGS.equals(key) && !on) {   // recheck item 11: voice sharing needs logs: clear clips, switch it off
            p(c).edit().putBoolean(VoiceShare.PREF, false).apply();
            VoiceShare.clear(c);
        }
        new Diagnostics.Row("privacy").note(key + " " + (on ? "on" : "off")).log();
        schedule(c);
    }

    /**
     * mr97 (review): sharing translation pairs was just switched on. Only rows written from now on may be
     * sent, so mark everything already in corrections.csv as sent (it stays on the phone for its own use).
     */
    static void consentBoundary(Context c) {
        final Context app = c.getApplicationContext();
        // mr114 (review): measured on the writer's thread, after rows written while sharing was off have landed
        nie.translator.rtranslator.tools.CorrectionsLog.get(app).afterQueued(() -> {
            java.io.File f = new java.io.File(app.getFilesDir(), "corrections.csv");
            long len = f.isFile() ? f.length() : 0;
            p(app).edit().putLong(LogSender.PREF_CORR_SENT, len).commit();
            new Diagnostics.Row("privacy").note("training pairs from byte " + len + " on").log();
        });
    }

    public static void markAsked(Context c) {
        p(c).edit().putBoolean(PREF_ASKED, true).apply();
    }

    /** Switching the history off deletes what this phone kept. */
    public static void clearHistory(Context c) {
        History.clear(c);
    }

    /** Daily upload on Wi-Fi while logs are shared; cancelled when they aren't. */
    public static void schedule(Context c) {
        JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js == null) return;
        if (!shareLogs(c)) {
            js.cancel(JOB_DAILY);
            js.cancel(JOB_ANY);
            return;
        }
        if (js.getPendingJob(JOB_ANY) == null) {
            JobInfo.Builder a = new JobInfo.Builder(JOB_ANY, new ComponentName(c, Privacy.class))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPeriodic(24 * 60 * 60 * 1000L)
                    .setPersisted(true);
            if (android.os.Build.VERSION.SDK_INT >= 26) a.setRequiresBatteryNotLow(true);
            js.schedule(a.build());
        }
        if (js.getPendingJob(JOB_DAILY) != null) return;
        JobInfo.Builder b = new JobInfo.Builder(JOB_DAILY, new ComponentName(c, Privacy.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                .setPeriodic(24 * 60 * 60 * 1000L)
                .setPersisted(true);
        if (android.os.Build.VERSION.SDK_INT >= 26) b.setRequiresBatteryNotLow(true);
        js.schedule(b.build());
    }

    /** True when the mobile-data job should send: nothing uploaded for 2 days. Pure. */
    static boolean dueOnMobile(long lastUploadMs, long now) {
        return now - lastUploadMs >= MOBILE_AFTER_MS;
    }

    @Override
    public boolean onStartJob(final JobParameters params) {
        new Thread(() -> {
            boolean again = false;
            try {
                boolean mobile = params.getJobId() == JOB_ANY;
                if (mobile && !dueOnMobile(LogSender.lastUploadMs(this), System.currentTimeMillis())) {
                    jobFinished(params, false);   // Wi-Fi reports are arriving: nothing to do
                    return;
                }
                if (shareLogs(this)) {
                    LogSender.Result r = LogSender.send(this, !shareTraining(this));
                    again = !r.uploaded && r.zip != null;   // try again later (no network, relay busy)
                    if (r.zip != null && !r.uploaded) r.zip.delete();
                    if (!mobile && VoiceShare.on(this)) LogSender.sendVoice(this);   // voice only on Wi-Fi   // mr63: own voice clips, ~20 MB a day
                }
            } catch (Throwable t) {
                again = true;
            }
            jobFinished(params, again);
        }, "auto-logs").start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return true;
    }
}

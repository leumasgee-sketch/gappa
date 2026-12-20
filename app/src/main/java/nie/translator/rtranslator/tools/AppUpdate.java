/*
 * RTranslator Marathi (mr61, pre-beta review item 6): app updates without the owner sending APK files.
 *
 * Once a day on Wi-Fi (or when Settings > Check for app update is tapped) the app asks the family relay for the
 * newest APK (GET /v1/app/latest: version, size, sha256, short-lived link). When it is newer than this app, the
 * APK is downloaded quietly into the app's cache, its size and SHA-256 checked, and a notification says it is
 * ready. Tapping it opens Android's own installer (the person confirms; Android asks once to allow installs
 * from this app). The update installs over the current app and keeps the models and settings. Never uninstall.
 *
 * Licensed under the Apache License, Version 2.0.
 */

package nie.translator.rtranslator.tools;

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
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;

import androidx.core.app.NotificationCompat;
import androidx.core.content.FileProvider;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import nie.translator.rtranslator.BuildConfig;
import nie.translator.rtranslator.R;
import nie.translator.rtranslator.family.MyLanguage;

public class AppUpdate extends JobService {
    private static final int JOB_DAILY = 7483, JOB_NOW = 7481, NOTIF_ID = 7482;   // mr109: daily job was 7480 (shared)
    private static final String CHANNEL = "app_update";
    public static final String PREF_STATUS = "appUpdateStatus";
    private static final String PREF_READY = "appUpdateReady";   // file name of a checked APK waiting to be installed
    private static final long MAX_APK = 200L * 1024 * 1024;

    /** Called on every app start; cheap when the job is already scheduled. */
    public static void schedule(Context c) {
        if (relay() == null) return;
        JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js == null) return;
        nie.translator.rtranslator.chat.Chat.freeOldJob(js, AppUpdate.class);
        if (js.getPendingJob(JOB_DAILY) != null) return;
        js.schedule(base(c, JOB_DAILY).setPeriodic(24 * 60 * 60 * 1000L).setPersisted(true).build());
    }

    /** Settings button: install a waiting update now, or check as soon as there is Wi-Fi. */
    public static void checkNow(Context c) {
        if (installReady(c)) return;
        JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js == null || relay() == null) return;
        js.schedule(base(c, JOB_NOW).setOverrideDeadline(60 * 60 * 1000L).build());
        status(c, MyLanguage.str(c, R.string.update_checking));
    }

    private static JobInfo.Builder base(Context c, int id) {
        JobInfo.Builder b = new JobInfo.Builder(id, new ComponentName(c, AppUpdate.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED);
        if (Build.VERSION.SDK_INT >= 26) b.setRequiresStorageNotLow(true);
        return b;
    }

    private static String relay() {
        String r = BuildConfig.CLAUDE_RELAY_URL;
        return r != null && r.startsWith("https://") ? r.replaceAll("/+$", "") : null;
    }

    /** "2.1.5-mr.61" -> 61; -1 when there is no mr number. Pure, for tests. */
    public static int mrNumber(String version) {
        if (version == null) return -1;
        Matcher m = Pattern.compile("mr\\.?(\\d+)").matcher(version);
        return m.find() ? Integer.parseInt(m.group(1)) : -1;
    }

    /** True when remote is a later build than local. Pure, for tests. */
    public static boolean newer(String remote, String local) {
        int r = mrNumber(remote), l = mrNumber(local);
        return r > 0 && l > 0 && r > l;
    }

    public static String statusLine(Context c) {
        return prefs(c).getString(PREF_STATUS, "");
    }

    private static SharedPreferences prefs(Context c) {
        return androidx.preference.PreferenceManager.getDefaultSharedPreferences(c.getApplicationContext());
    }

    private static void status(Context c, String s) {
        prefs(c).edit().putString(PREF_STATUS, s).apply();
    }

    private static File dir(Context c) {
        File d = new File(c.getCacheDir(), "updates");
        if (!d.isDirectory()) d.mkdirs();
        return d;
    }

    /** Opens Android's installer for a checked APK. Returns false when none is waiting. */
    public static boolean installReady(Context c) {
        String name = prefs(c).getString(PREF_READY, "");
        File apk = name.isEmpty() ? null : new File(dir(c), name);
        if (apk == null || !apk.isFile()) return false;
        if (!newer(name, BuildConfig.VERSION_NAME)) {   // already installed: tidy up
            apk.delete();
            prefs(c).edit().remove(PREF_READY).apply();
            status(c, "");
            return false;
        }
        c.startActivity(installIntent(c, apk));
        return true;
    }

    private static Intent installIntent(Context c, File apk) {
        Uri uri = FileProvider.getUriForFile(c, c.getPackageName() + ".logs", apk);
        return new Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    private volatile boolean stop;

    @Override
    public boolean onStartJob(final JobParameters params) {
        stop = false;
        new Thread(() -> {
            boolean again = false;
            try {
                work();
            } catch (Throwable t) {
                new Diagnostics.Row("app_update").note("failed: " + t.getMessage()).log();
                status(this, MyLanguage.str(this, R.string.update_failed));
                again = params.getJobId() == JOB_NOW;
            }
            jobFinished(params, again);
        }, "app-update").start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        stop = true;
        return true;
    }

    private void work() throws Exception {
        String relay = relay();
        if (relay == null) return;
        JSONObject r = new JSONObject(get(relay + "/v1/app/latest"));
        String version = r.getString("version"), name = r.getString("name"), link = r.getString("url");
        long size = r.getLong("size");
        String sha = r.optString("sha256", "").toLowerCase(Locale.US);
        if (!newer(version, BuildConfig.VERSION_NAME)) {
            status(this, MyLanguage.str(this, R.string.update_none, BuildConfig.VERSION_NAME));
            return;
        }
        if (size <= 0 || size > MAX_APK) throw new IOException("odd APK size " + size);
        String fileName = "RTranslator-" + version.replaceAll("[^A-Za-z0-9._-]", "") + ".apk";
        File apk = new File(dir(this), fileName);
        if (!(apk.isFile() && apk.length() == size && !sha.isEmpty() && sha.equals(sha256(apk)))) {
            File[] old = dir(this).listFiles();
            if (old != null) for (File f : old) f.delete();
            download(link, apk);
            if (stop) return;
            if (apk.length() != size || sha.isEmpty() || !sha.equals(sha256(apk))) {   // recheck item 16: hash required
                apk.delete();
                throw new IOException("download damaged");
            }
        }
        prefs(this).edit().putString(PREF_READY, fileName).apply();
        status(this, MyLanguage.str(this, R.string.update_ready, version));
        new Diagnostics.Row("app_update").note("ready " + version + " (" + size / 1024 + " KB)").log();
        notifyReady(version, apk);
    }

    private void notifyReady(String version, File apk) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(new NotificationChannel(CHANNEL, MyLanguage.str(this, R.string.update_channel), NotificationManager.IMPORTANCE_DEFAULT));
        }
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent pi = PendingIntent.getActivity(this, NOTIF_ID, installIntent(this, apk), flags);
        nm.notify(NOTIF_ID, new NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.mic_icon)
                .setContentTitle(MyLanguage.str(this, R.string.update_ready_title))
                .setContentText(MyLanguage.str(this, R.string.update_ready, version))
                .setContentIntent(pi).setAutoCancel(true).build());
    }

    private void download(String link, File out) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(link).openConnection();
        c.setConnectTimeout(20000);
        c.setReadTimeout(60000);
        try {
            if (c.getResponseCode() != 200) throw new IOException("APK download: HTTP " + c.getResponseCode());
            try (InputStream in = c.getInputStream(); OutputStream o = new FileOutputStream(out)) {
                byte[] buf = new byte[1 << 16];
                int n;
                long total = 0;
                while (!stop && (n = in.read(buf)) > 0) {
                    o.write(buf, 0, n);
                    total += n;
                    if (total > MAX_APK) throw new IOException("APK too big");
                }
            }
        } finally {
            c.disconnect();
        }
    }

    private static String get(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(20000);
        c.setReadTimeout(30000);
        c.setRequestProperty("User-Agent", "Gappa");
        try {
            int code = c.getResponseCode();
            if (code != 200) throw new IOException("update check: HTTP " + code);
            try (InputStream in = c.getInputStream()) {
                java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0 && b.size() < 65536) b.write(buf, 0, n);
                return b.toString("UTF-8");
            }
        } finally {
            c.disconnect();
        }
    }

    private static String sha256(File f) throws IOException {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            try (InputStream in = new FileInputStream(f)) {
                byte[] buf = new byte[1 << 16];
                int n;
                while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            }
            StringBuilder s = new StringBuilder();
            for (byte x : md.digest()) s.append(String.format(Locale.US, "%02x", x));
            return s.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }
}

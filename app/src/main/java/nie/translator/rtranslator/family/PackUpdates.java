package nie.translator.rtranslator.family;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;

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
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

import nie.translator.rtranslator.BuildConfig;
import nie.translator.rtranslator.tools.Diagnostics;
import nie.translator.rtranslator.tools.ModelStore;

/**
 * mr55: quiet model-pack updates (owner 2026-12-12: family members may never open the app, so updates
 * must arrive by themselves; no phone notification, status shows on the main screen).
 *
 * A periodic job (Wi-Fi or other unmetered network, battery not low, storage not low) reads
 * models/family-latest.json through the family relay (mr61; the relay holds the read-only token, the APK none):
 * {"id", "tag", "asset", "size", "sha256", "unpacked"?}. When its id differs from the pack this phone has,
 * the zip is downloaded in slices of a few minutes (Range resume between runs), its SHA-256 checked, then
 * ModelStore.importPack unpacks it into staging folders and swaps each folder only after its own check, so
 * a bad or partial pack leaves the old models in place. Only then is the new id recorded.
 */
public class PackUpdates extends JobService {
    public static final String MANIFEST_PATH = "models/family-latest.json";
    public static final String PREF_ID = "familyPackId";
    public static final String PREF_STATUS = "familyPackStatus";
    /** The pack every phone has had so far (first-launch download, or the same models imported by hand). */
    public static final String FIRST_ID = "public-v1";
    private static final int JOB_PERIODIC = 7450, JOB_NOW = 7451;
    private static final long SLICE_MS = 8 * 60 * 1000L;   // a job gets about 10 minutes
    private static final long MARGIN = 300_000_000L;

    /**
     * mr129 (Fire 1, 12-25: a 42 MB update used 223 MB): the periodic check and "Check for model update" ran together,
     * both wrote the same .part file, and its check failed each time. One at a time now, in the whole app.
     */
    private static final java.util.concurrent.atomic.AtomicBoolean busy = new java.util.concurrent.atomic.AtomicBoolean();

    private volatile boolean stop;
    private Thread thread;

    /** Called on every app start; cheap when the job is already scheduled. */
    public static void schedule(Context c) {
        if (!ModelDownload.updatesAvailable()) return;
        JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js == null || js.getPendingJob(JOB_PERIODIC) != null) return;
        js.schedule(base(c, JOB_PERIODIC).setPeriodic(6 * 60 * 60 * 1000L).setPersisted(true).build());
    }

    /** The Settings button: check (and download) as soon as Wi-Fi allows. */
    public static void runNow(Context c) {
        JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js == null) return;
        if (!ModelDownload.updatesAvailable()) {
            status(c, nie.translator.rtranslator.family.MyLanguage.pick(c,
                    "This app has no update source. To get newer models, install a newer release, or import a newer pack in Model files.",
                    "या ॲपला अपडेटचा स्रोत नाही. नवीन मॉडेलसाठी नवीन आवृत्ती इन्स्टॉल करा, किंवा Model files मध्ये नवीन पॅक इम्पोर्ट करा."));
            return;
        }
        js.schedule(base(c, JOB_NOW).setOverrideDeadline(60 * 60 * 1000L).build());
        status(c, nie.translator.rtranslator.family.MyLanguage.pick(c, "Checking for a model update when on Wi-Fi…", "Wi-Fi वर असताना मॉडेल अपडेट तपासले जाईल…"));
    }

    private static JobInfo.Builder base(Context c, int id) {
        JobInfo.Builder b = new JobInfo.Builder(id, new ComponentName(c, PackUpdates.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED);
        if (Build.VERSION.SDK_INT >= 26) b.setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true);
        return b;
    }

    public static String currentId(Context c) {
        return prefs(c).getString(PREF_ID, FIRST_ID);
    }

    /** One line for the main screen; empty when there is nothing to say. */
    public static String statusLine(Context c) {
        return prefs(c).getString(PREF_STATUS, "");
    }

    private static SharedPreferences prefs(Context c) {
        return androidx.preference.PreferenceManager.getDefaultSharedPreferences(c.getApplicationContext());
    }

    private static void status(Context c, String s) {
        prefs(c).edit().putString(PREF_STATUS, s).apply();
    }

    @Override
    public boolean onStartJob(final JobParameters params) {
        if (!busy.compareAndSet(false, true)) {
            // the other job is at it, or this one was stopped and its last read hasn't ended yet: look again in a moment
            jobFinished(params, true);
            return true;
        }
        stop = false;
        thread = new Thread(() -> {
            boolean again = false;
            try {
                nie.translator.rtranslator.culture.AsrFixes.refresh(this);   // mr70: small, daily at most
            } catch (Throwable ignored) {
            }
            try {
                again = work();
            } catch (Throwable t) {
                new Diagnostics.Row("pack_update").note("failed: " + t).log();
                status(this, nie.translator.rtranslator.family.MyLanguage.pick(PackUpdates.this, "Model update failed, will try again: ", "मॉडेल अपडेट झाले नाही, पुन्हा प्रयत्न होईल: ") + t.getMessage());
                again = true;
            } finally {
                busy.set(false);
            }
            jobFinished(params, again);
        }, "pack-update");
        try {
            thread.start();
        } catch (Throwable t) {   // no memory for a thread: don't stay locked
            busy.set(false);
            throw t;
        }
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        stop = true;   // the .part file stays; the next run continues it
        return true;
    }

    /** @return true when there is more to do (download not finished): the job runs again soon. */
    private boolean work() throws Exception {
        if (ModelDownload.running() || !ModelStore.problems(this).isEmpty()) return false;   // first install not done yet
        JSONObject m = new JSONObject(ModelDownload.relayGet(this, "/v1/pack/manifest"));   // mr61: through the relay
        String id = m.getString("id"), tag = m.getString("tag"), asset = m.getString("asset"), sha = m.getString("sha256").toLowerCase(Locale.US);
        long size = m.getLong("size"), unpacked = m.optLong("unpacked", size + size / 3);
        if (id.equals(currentId(this))) return patch(m.optJSONObject("patch"), id);
        File dir = new File(getFilesDir(), "download");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot create " + dir);
        File part = new File(dir, asset + ".part");
        File[] old = dir.listFiles();
        if (old != null) for (File f : old) if (f.getName().endsWith(".part") && !f.equals(part) && !f.getName().startsWith(ModelDownload.ASSET)) f.delete();
        long have = part.isFile() ? part.length() : 0;
        long need = size - have + unpacked + MARGIN, free = getFilesDir().getUsableSpace();
        if (free < need) {
            status(this, String.format(Locale.US, nie.translator.rtranslator.family.MyLanguage.pick(PackUpdates.this, "Model update waiting: needs %.1f GB free, phone has %.1f GB.", "मॉडेल अपडेट थांबले आहे: %.1f GB जागा हवी, फोनमध्ये %.1f GB आहे."), need / 1e9, free / 1e9));
            return false;
        }
        long until = SystemClock.elapsedRealtime() + SLICE_MS;
        while (have < size && !stop && SystemClock.elapsedRealtime() < until) {
            // mr106: GitHub or the relay (whichever worked last); a failed or stuck source swaps to the other one
            boolean via = ModelDownload.viaRelay(this);
            try {
                have = fetch(tag, asset, via, part, until);
            } catch (ModelDownload.NotApproved e) {
                throw e;
            } catch (IOException e) {
                new Diagnostics.Row("pack_update").note("via " + (via ? "relay" : "github") + ": " + e.getMessage()).log();
                androidx.preference.PreferenceManager.getDefaultSharedPreferences(this).edit().putString(ModelDownload.PREF_VIA, via ? "" : "relay").apply();
                throw e;
            }
            status(this, String.format(Locale.US, nie.translator.rtranslator.family.MyLanguage.pick(PackUpdates.this, "Downloading model update: %d%% (Wi-Fi only)", "मॉडेल अपडेट डाउनलोड होत आहे: %d%% (फक्त Wi-Fi)"), (int) (have * 100 / size)));
        }
        if (have < size) return true;
        if (have > size || !sha.equals(sha256(part))) {
            part.delete();
            new Diagnostics.Row("pack_update").note("damaged download of " + id + ", deleted").log();
            status(this, nie.translator.rtranslator.family.MyLanguage.pick(PackUpdates.this, "Model update download was damaged; will try again.", "मॉडेल अपडेटचे डाउनलोड खराब झाले; पुन्हा प्रयत्न होईल."));
            return true;
        }
        status(this, nie.translator.rtranslator.family.MyLanguage.pick(PackUpdates.this, "Installing model update…", "मॉडेल अपडेट बसवत आहे…"));
        String report = ModelStore.importPack(this, Uri.fromFile(part), msg -> { });
        part.delete();
        // mr80 (review of mr75): a part that failed its check keeps the old copy, so the models still work, but the new
        // pack isn't fully in: don't record its id, and try again next time
        if (report.contains("✗") || !ModelStore.problems(this).isEmpty()) {
            new Diagnostics.Row("pack_update").note("import problems " + id + ": " + ModelStore.problems(this)).log();
            status(this, nie.translator.rtranslator.family.MyLanguage.pick(PackUpdates.this, "Model update didn't install cleanly; will try again.", "मॉडेल अपडेट नीट बसले नाही; पुन्हा प्रयत्न होईल."));
            return true;
        }
        prefs(this).edit().putString(PREF_ID, id).apply();
        new Diagnostics.Row("pack_update").note("installed " + id + " (" + tag + "): " + report.replace('\n', ' ')).log();
        status(this, nie.translator.rtranslator.family.MyLanguage.pick(PackUpdates.this, "Models updated ", "मॉडेल अपडेट झाले ") + new SimpleDateFormat("d MMM", Locale.US).format(new Date()) + " (" + id + ").");
        return false;
    }

    /**
     * mr123: a small update on top of the current pack: "patch": {"id", "base", "folder", "tag", "asset", "size", "sha256"}
     * in the same manifest. Versions before mr123 don't know the field and leave it alone.
     */
    private boolean patch(JSONObject p, String current) throws Exception {
        if (p == null || !current.equals(p.optString("base")) || p.getString("id").equals(ModelStore.patchId(this, p.getString("folder")))) {
            status(this, "");
            return false;
        }
        String id = p.getString("id"), asset = p.getString("asset"), tag = p.getString("tag");
        long size = p.getLong("size");
        File dir = new File(getFilesDir(), "download");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot create " + dir);
        File part = new File(dir, asset + ".part");
        if (getFilesDir().getUsableSpace() < 2 * size + MARGIN) return false;   // too full; the present models keep working
        if (part.length() < size) {
            boolean via = ModelDownload.viaRelay(this);
            try {
                fetch(tag, asset, via, part, SystemClock.elapsedRealtime() + SLICE_MS);
            } catch (ModelDownload.NotApproved e) {
                throw e;
            } catch (IOException e) {
                new Diagnostics.Row("pack_update").note("small update via " + (via ? "relay" : "github") + ": " + e.getMessage()).log();
                androidx.preference.PreferenceManager.getDefaultSharedPreferences(this).edit().putString(ModelDownload.PREF_VIA, via ? "" : "relay").apply();
                throw e;
            }
        }
        if (part.length() < size) return true;
        if (part.length() > size || !p.getString("sha256").toLowerCase(Locale.US).equals(sha256(part))) {
            part.delete();
            new Diagnostics.Row("pack_update").note("damaged small update " + id + ", deleted").log();
            return true;
        }
        try {
            ModelStore.importPatch(getFilesDir(), part, p.getString("folder"), id);
        } finally {
            part.delete();
        }
        new Diagnostics.Row("pack_update").note("installed small update " + id + " on " + current).log();
        status(this, nie.translator.rtranslator.family.MyLanguage.pick(PackUpdates.this, "Models updated ", "मॉडेल अपडेट झाले ") + new SimpleDateFormat("d MMM", Locale.US).format(new Date()) + " (" + id + ").");
        return false;
    }

    /** Continues the .part file until done, the slice ends or the job is stopped; returns its length. */
    private long fetch(String tag, String asset, boolean viaRelay, File part, long until) throws IOException {
        long have = part.isFile() ? part.length() : 0;
        HttpURLConnection c = ModelDownload.openPack(this, tag, asset, have, viaRelay);
        boolean append = have > 0 && c.getResponseCode() == 206;
        if (!append) have = 0;
        ModelDownload.StallWatch watch = new ModelDownload.StallWatch(SystemClock.elapsedRealtime(), have);
        try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(part, append)) {
            byte[] buf = new byte[1 << 16];
            int n;
            while (!stop && SystemClock.elapsedRealtime() < until && (n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                have += n;
                double r = watch.window(SystemClock.elapsedRealtime(), have);
                if (r >= 0 && r * 60 < ModelDownload.StallWatch.STUCK_BYTES) throw new ModelDownload.Stalled("no progress for a minute");
            }
        } finally {
            c.disconnect();
        }
        return have;
    }

    private static String sha256(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        }
        StringBuilder s = new StringBuilder();
        for (byte x : md.digest()) s.append(String.format(Locale.US, "%02x", x));
        return s.toString();
    }
}

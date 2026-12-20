/*
 * RTranslator Marathi (family version): one-tap download of all models on first launch.
 *
 * Public build: the models (one zip, built only from public models, see docs/model-pack.md) are an asset of a
 * PUBLIC GitHub release (-PmodelRepo), downloaded directly. A build with a group relay can instead ask the relay
 * for a short-lived link to a private pack (the relay holds the read-only GitHub token; the APK has none).
 *
 * 1. GitHub API: the release by tag -> the asset id of the pack zip.
 * 2. The asset URL with the token answers with a redirect to a short-lived download link; that link
 *    is fetched WITHOUT the token (it must not leave GitHub).
 * 3. The zip is written to files/download/<name>.part, resuming with a Range request after a drop
 *    (the redirect is asked for again each time, because it expires after a few minutes).
 * 4. SHA-256 of the whole zip is checked, then ModelStore.importPack unpacks it (each folder checked
 *    again against its SHA256SUMS), and the zip is deleted.
 *
 * Runs as a foreground service with a progress notification, so it carries on with the screen off.
 * Waits (and retries) when the connection drops; never starts on mobile data unless the user said so.
 *
 * Licensed under the Apache License, Version 2.0.
 */

package nie.translator.rtranslator.family;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;

import androidx.core.app.NotificationCompat;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;

import nie.translator.rtranslator.BuildConfig;
import nie.translator.rtranslator.R;
import nie.translator.rtranslator.tools.Diagnostics;
import nie.translator.rtranslator.tools.ModelStore;

public class ModelDownload extends Service {
    // ---- the pack this build downloads (published by .github/workflows/model-pack.yml) ----
    public static final String REPO = BuildConfig.MODEL_REPO;
    public static final String TAG_NAME = PublicPack.TAG;
    public static final String ASSET = PublicPack.ASSET;
    public static final long SIZE = PublicPack.SIZE;
    public static final String SHA256 = PublicPack.SHA256;
    /** Unpacked size of the pack plus a margin, needed on top of the zip while it is being unpacked. */
    public static final long UNPACKED = PublicPack.UNPACKED;
    private static final long MARGIN = 300_000_000L;

    public static final String EXTRA_ALLOW_MOBILE = "allowMobile";
    private static final String CHANNEL = "model_download";
    private static final int NOTIF_ID = 7400;
    private static final String PREF_INSTALLED = "familyPackInstalled";
    /** mr106: "relay" when the last good download came through the relay (GitHub unreachable or crawling there). */
    static final String PREF_VIA = "packDownloadVia";

    /** What the setup screen shows. */
    public enum Phase {IDLE, WAITING_FOR_WIFI, DOWNLOADING, CHECKING, UNPACKING, DONE, FAILED}

    public static final class State {
        public Phase phase = Phase.IDLE;
        public long done, total = SIZE;
        public long bytesPerSec;
        public String message = "";
        /** mr106: "can't reach the download server…" while both sources give nothing; cleared by real progress. */
        public volatile String problem = "";
    }

    public interface Listener {
        void onState(State s);
    }

    private static final State state = new State();
    private static final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private static volatile boolean running, cancel, allowMobile;

    public static State state() {
        return state;
    }

    public static void listen(Listener l) {
        listeners.addIfAbsent(l);
        l.onState(state);
    }

    public static void unlisten(Listener l) {
        listeners.remove(l);
    }

    public static boolean running() {
        return running;
    }

    /** True when the build can download the first pack: through a relay, or from the public release (-PmodelRepo). */
    public static boolean available() {
        return relayBase() != null || publicRepo() != null;
    }

    /** Later packs (PackUpdates) are only offered by a relay; a build without one installs newer packs by hand. */
    public static boolean updatesAvailable() {
        return relayBase() != null;
    }

    /** Public build: "owner/repo" whose public release holds the pack, or null (-PmodelRepo not set). */
    static String publicRepo() {
        String r = REPO == null ? "" : REPO.trim();
        return r.matches("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+") ? r : null;
    }

    public static boolean installed(Context c) {
        return androidx.preference.PreferenceManager.getDefaultSharedPreferences(c).getBoolean(PREF_INSTALLED, false);
    }

    /** Bytes needed free before starting (zip + unpacked copy + margin, less what is already downloaded). */
    public static long spaceNeeded(Context c) {
        File part = partFile(c);
        long have = part.isFile() ? part.length() : 0;
        return SIZE - have + UNPACKED + MARGIN;
    }

    public static long spaceFree(Context c) {
        return c.getFilesDir().getUsableSpace();
    }

    /** Wi-Fi or another connection that isn't charged by the byte. */
    public static boolean onUnmeteredNetwork(Context c) {
        ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return false;
        Network n = cm.getActiveNetwork();
        NetworkCapabilities nc = n == null ? null : cm.getNetworkCapabilities(n);
        return nc != null && nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                && nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
    }

    public static boolean online(Context c) {
        ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return false;
        Network n = cm.getActiveNetwork();
        NetworkCapabilities nc = n == null ? null : cm.getNetworkCapabilities(n);
        return nc != null && nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
    }

    public static void start(Context c, boolean mobileOk) {
        Intent i = new Intent(c, ModelDownload.class).putExtra(EXTRA_ALLOW_MOBILE, mobileOk);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) c.startForegroundService(i);
        else c.startService(i);
    }

    public static void stop() {
        cancel = true;
    }

    private static File partFile(Context c) {
        return new File(new File(c.getFilesDir(), "download"), ASSET + ".part");
    }

    // ------------------------------------------------------------------ service

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        allowMobile = intent != null && intent.getBooleanExtra(EXTRA_ALLOW_MOBILE, false);
        startForeground(NOTIF_ID, notification(MyLanguage.str(this, R.string.download_starting), 0, 0));
        if (!running) {
            running = true;
            cancel = false;
            new Thread(this::work, "ModelDownload").start();
        }
        return START_NOT_STICKY;
    }

    /** mr109 (review): Android 15+ stops a data-sync service after 6 hours a day; stop cleanly (the part file stays). */
    @Override
    public void onTimeout(int startId, int fgsType) {
        new Diagnostics.Row("model_download").note("Android's 6-hour limit: paused, resumes next time").log();
        cancel = true;
        stopSelf();
    }

    private void work() {
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        PowerManager.WakeLock wl = pm == null ? null : pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "rt:modeldownload");
        android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        android.net.wifi.WifiManager.WifiLock wifi = wm == null ? null : wm.createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "rt:modeldownload");
        try {
            File part = partFile(this);
            File dir = part.getParentFile();
            if (dir != null && !dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot create " + dir);
            long need = spaceNeeded(this), free = spaceFree(this);
            if (free < need) {
                fail(MyLanguage.str(this, R.string.download_no_space, gb(need), gb(free)));
                return;
            }
            int failures = 0;
            // mr106: GitHub first, unless the relay worked better last time; a stalled source swaps to the other
            boolean viaRelay = relayBase() != null && (viaRelay(this) || publicRepo() == null);
            double[] rate = {-1, -1};   // bytes/s seen this run: [GitHub, relay]
            while (!cancel && (!part.isFile() || part.length() < SIZE)) {
                if (!online(this) || (!allowMobile && !onUnmeteredNetwork(this))) {
                    // mr109 (review): no wake or Wi-Fi lock while only waiting for a network (battery)
                    if (wl != null && wl.isHeld()) wl.release();
                    if (wifi != null && wifi.isHeld()) wifi.release();
                    set(Phase.WAITING_FOR_WIFI, part.length(), MyLanguage.str(this, allowMobile ? R.string.download_waiting_net : R.string.download_waiting_wifi));
                    SystemClock.sleep(5000);
                    continue;
                }
                long before = part.isFile() ? part.length() : 0, t0 = SystemClock.elapsedRealtime();
                if (wl != null && !wl.isHeld()) wl.acquire(4 * 60 * 60 * 1000L);
                if (wifi != null && !wifi.isHeld()) wifi.acquire();
                try {
                    fetch(part, viaRelay, rate);
                    failures = 0;
                } catch (NotApproved e) {
                    // mr90 (owner 12-13): no point retrying for an hour; say what's needed. Starts again by itself
                    // once the phone is approved (AccessRequest -> setup).
                    new Diagnostics.Row("model_download").note("needs approval").log();
                    fail(MyLanguage.str(this, R.string.download_needs_approval));
                    return;
                } catch (IOException e) {
                    long got = (part.isFile() ? part.length() : 0) - before;
                    if (got >= 8_000_000L) failures = 0;   // a long good stretch that dropped is not a failure streak
                    failures++;
                    boolean stuck = got < 1_000_000L;
                    new Diagnostics.Row("model_download").note("retry " + failures + " via " + (viaRelay ? "relay" : "github") + ", got "
                            + got / 1000 + " kB in " + (SystemClock.elapsedRealtime() - t0) / 1000 + " s: " + e.getMessage()).log();
                    if (failures >= 30) {
                        fail(MyLanguage.str(this, R.string.download_failed, String.valueOf(e.getMessage())));
                        return;
                    }
                    // a connection error or a stall: try the other source next (the .part file resumes either way)
                    if ((stuck || e instanceof Stalled) && relayBase() != null && publicRepo() != null) viaRelay = !viaRelay;
                    // mr106: after both sources gave (almost) nothing, say so plainly instead of "connection lost"
                    if (stuck && failures >= 2) state.problem = MyLanguage.str(this, R.string.download_cant_reach);
                    set(Phase.WAITING_FOR_WIFI, part.length(), stuck && failures >= 2 ? state.problem : MyLanguage.str(this, R.string.download_retrying));
                    SystemClock.sleep(Math.min(60_000, 3000L * failures));
                }
            }
            if (cancel) {
                set(Phase.IDLE, part.length(), MyLanguage.str(this, R.string.download_paused));
                return;
            }
            set(Phase.CHECKING, SIZE, MyLanguage.str(this, R.string.download_checking));
            if (!SHA256.equals(sha256(part))) {
                if (!part.delete()) part.deleteOnExit();
                fail(MyLanguage.str(this, R.string.download_damaged));
                return;
            }
            set(Phase.UNPACKING, SIZE, MyLanguage.str(this, R.string.download_unpacking));
            String report = ModelStore.importPack(this, Uri.fromFile(part), msg -> set(Phase.UNPACKING, SIZE, msg));
            if (!part.delete()) part.deleteOnExit();
            new Diagnostics.Row("model_download").note("installed " + TAG_NAME + ": " + report.replace('\n', ' ')).log();
            if (!ModelStore.problems(this).isEmpty()) {
                fail(MyLanguage.str(this, R.string.download_incomplete, android.text.TextUtils.join(", ", ModelStore.problems(this))));
                return;
            }
            androidx.preference.PreferenceManager.getDefaultSharedPreferences(this).edit().putBoolean(PREF_INSTALLED, true).apply();
            set(Phase.DONE, SIZE, MyLanguage.str(this, R.string.download_done));
            DownloadNag.stop(this);   // mr112
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTIF_ID + 1, notification(MyLanguage.str(this, R.string.download_done), -1, 0));
        } catch (Throwable t) {
            new Diagnostics.Row("model_download").note("failed: " + t).log();
            fail(MyLanguage.str(this, R.string.download_failed, String.valueOf(t.getMessage())));
        } finally {
            try {
                if (wifi != null && wifi.isHeld()) wifi.release();
                if (wl != null && wl.isHeld()) wl.release();
            } catch (Throwable ignored) {
            }
            running = false;
            stopForeground(true);
            stopSelf();
        }
    }

    /**
     * One attempt: continue the .part file from where it stopped, from GitHub's file storage or (mr106) streamed
     * through the relay. Throws {@link Stalled} when this source is too slow to be worth staying on.
     */
    private void fetch(File part, boolean viaRelay, double[] rate) throws IOException {
        long have = part.isFile() ? part.length() : 0;
        HttpURLConnection c = openPack(this, TAG_NAME, ASSET, have, viaRelay);
        boolean append = have > 0 && c.getResponseCode() == 206;
        if (!append) have = 0;   // server ignored the Range: start again
        long start = SystemClock.elapsedRealtime(), last = start, lastBytes = have, startBytes = have;
        StallWatch watch = new StallWatch(start, have);
        boolean saved = false;
        try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(part, append)) {
            byte[] buf = new byte[1 << 16];
            int n;
            set(Phase.DOWNLOADING, have, "");
            while (!cancel && (n = in.read(buf)) > 0) {
                // public review S2: never write past the expected size (a wrong or endless answer); the
                // sha check then rejects the file and the next attempt starts again
                if (have + n > SIZE) {
                    out.write(buf, 0, (int) Math.max(0, SIZE - have));
                    have = SIZE;
                    throw new IOException("the server sent more than the expected " + SIZE + " bytes");
                }
                out.write(buf, 0, n);
                have += n;
                long now = SystemClock.elapsedRealtime();
                if (now - last >= 1000) {
                    state.bytesPerSec = (have - lastBytes) * 1000 / Math.max(1, now - last);
                    last = now;
                    lastBytes = have;
                    set(Phase.DOWNLOADING, have, "");
                    if (!allowMobile && !onUnmeteredNetwork(this)) throw new IOException("left Wi-Fi");
                    double r = watch.window(now, have);
                    if (r >= 0) {
                        rate[viaRelay ? 1 : 0] = r;   // [GitHub, relay]
                        StallWatch.verdict(r, rate[viaRelay ? 0 : 1], relayBase() != null && publicRepo() != null);
                    }
                    if (!saved && have - startBytes >= 8_000_000L) {   // this source works: start with it next time
                        saved = true;
                        state.problem = "";
                        androidx.preference.PreferenceManager.getDefaultSharedPreferences(this).edit().putString(PREF_VIA, viaRelay ? "relay" : "").apply();
                    }
                }
            }
        } finally {
            c.disconnect();
        }
        // public review S2: a connection that ends cleanly but brought nothing counts as a failure (backs off,
        // gives up after 30) instead of reconnecting in a tight loop
        if (!cancel && have == startBytes && have < SIZE) throw new IOException("the connection ended with no data");
    }

    static boolean viaRelay(Context c) {
        return "relay".equals(androidx.preference.PreferenceManager.getDefaultSharedPreferences(c).getString(PREF_VIA, ""));
    }

    /** mr106: this download source gives (almost) nothing, or much less than the other one did. */
    public static final class Stalled extends IOException {
        Stalled(String msg) {
            super(msg);
        }
    }

    /**
     * mr106: watches one connection in one-minute windows. Gives up on it when a minute brings under 256 kB (stuck),
     * or under 100 kB/s while the other source is untried or was faster (worth swapping; Range resumes there).
     * Public review S2: the slow test applies only when there IS another source; with one source a slow but
     * moving download keeps going.
     */
    static final class StallWatch {
        static final long WINDOW_MS = 60_000, STUCK_BYTES = 256_000;
        static final double SLOW_BPS = 100_000;
        private long winStart, winBytes;

        StallWatch(long now, long have) {
            winStart = now;
            winBytes = have;
        }

        /** @return the rate (bytes/s) of the one-minute window that just closed, else -1. */
        double window(long now, long have) {
            if (now - winStart < WINDOW_MS) return -1;
            double r = (have - winBytes) * 1000.0 / (now - winStart);
            winStart = now;
            winBytes = have;
            return r;
        }

        /** Throws when this source should be left: stuck, or slow while the other source is untried or was faster. */
        static void verdict(double rate, double otherRate, boolean otherSourceExists) throws Stalled {
            if (rate * WINDOW_MS / 1000.0 < STUCK_BYTES) throw new Stalled(String.format(Locale.US, "no progress for a minute (%.0f kB)", rate * 60 / 1000));
            if (otherSourceExists && rate < SLOW_BPS && (otherRate < 0 || otherRate > rate * 1.5))
                throw new Stalled(String.format(Locale.US, "slow (%.0f kB/s), trying the other source", rate / 1000));
        }
    }

    /**
     * mr106: opens the pack file at byte {@code have}: through GitHub's short-lived link, or streamed by the relay
     * (/v1/pack/file, same approval headers as other relay downloads). The answer is checked to be 200 or 206.
     */
    static HttpURLConnection openPack(Context context, String tag, String asset, long have, boolean viaRelay) throws IOException {
        String url;
        if (viaRelay) {
            String relay = relayBase();
            if (relay == null) throw new IOException("no relay address in this build");
            url = relay + "/v1/pack/file?tag=" + java.net.URLEncoder.encode(tag, "UTF-8") + "&asset=" + java.net.URLEncoder.encode(asset, "UTF-8");
        } else {
            url = resolveLink(context, tag, asset);
        }
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(20000);
        c.setReadTimeout(30000);
        if (viaRelay) {
            auth(c, context);
            c.setRequestProperty("User-Agent", "Gappa");
        }
        if (have > 0) c.setRequestProperty("Range", "bytes=" + have + "-");
        int code = c.getResponseCode();
        if (code == 401 && viaRelay) {
            c.disconnect();
            throw new NotApproved("");
        }
        if (code != 200 && code != 206) {
            c.disconnect();
            throw new IOException((viaRelay ? "relay" : "GitHub") + " HTTP " + code);
        }
        return c;
    }

    /**
     * mr55: also used by PackUpdates for later packs. mr61 (pre-beta review item 4): the link comes from the family
     * relay, which holds the read-only GitHub token; the APK has no token any more. The answer is a short-lived link
     * to GitHub's file storage (no token in it), downloaded directly.
     */
    static String resolveLink(Context context, String TAG_NAME, String ASSET) throws IOException {
        String pub = publicRepo();
        // The built-in public pack comes from the public release. Any other pack (one a relay's manifest names)
        // lives on the relay operator's repository, so its link comes from the relay.
        if (pub != null && (PublicPack.TAG.equals(TAG_NAME) || relayBase() == null)) {   // GitHub redirects to its file storage
            return "https://github.com/" + pub + "/releases/download/" + java.net.URLEncoder.encode(TAG_NAME, "UTF-8")
                    + "/" + java.net.URLEncoder.encode(ASSET, "UTF-8");
        }
        String relay = relayBase();
        if (relay == null) throw new IOException("no relay address in this build");
        try {
            JSONObject r = new JSONObject(get(relay + "/v1/pack/link?tag=" + java.net.URLEncoder.encode(TAG_NAME, "UTF-8")
                    + "&asset=" + java.net.URLEncoder.encode(ASSET, "UTF-8"), context));
            return r.getString("url");
        } catch (org.json.JSONException e) {
            throw new IOException("bad answer from the relay");
        }
    }

    /** mr61: the relay address (null when this build has none). */
    static String relayBase() {
        String r = BuildConfig.CLAUDE_RELAY_URL;
        if (r == null || !r.startsWith("https://")) return null;
        return r.replaceAll("/+$", "");
    }

    /** mr61: GET through the relay (relay errors come back as {"error":{"message"}}). */
    /** mr70: the same, for other packages (small text files such as the mishearing fix list). */
    public static String relayGetPublic(Context context, String path) throws IOException {
        return relayGet(context, path);
    }

    /** mr90: the relay refused because this phone isn't approved yet (models only for approved phones). */
    public static final class NotApproved extends IOException {
        NotApproved(String msg) {
            super(msg == null || msg.isEmpty() ? "not approved yet" : msg);
        }
    }

    static String relayGet(Context context, String path) throws IOException {
        String relay = relayBase();
        if (relay == null) throw new IOException("no relay address in this build");
        return get(relay + path, context);
    }

    /**
     * mr79 (review of mr75): the family pack and fix list hold family names, so the relay can require an approved
     * phone for them. Every relay download sends this phone's family code (if it has one) and its device token
     * (approved through an access request or an invite). The relay checks them only once the owner switches that on.
     */
    private static String get(String url, Context context) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(20000);
        c.setReadTimeout(30000);
        auth(c, context);
        c.setRequestProperty("Accept", "application/json");
        c.setRequestProperty("User-Agent", "Gappa");
        int code = c.getResponseCode();
        if (code != 200) {
            String msg = "";
            try (InputStream e = c.getErrorStream()) {
                if (e != null) {
                    ByteArrayOutputStream b = new ByteArrayOutputStream();
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = e.read(buf)) > 0 && b.size() < 4096) b.write(buf, 0, n);
                    msg = new JSONObject(b.toString("UTF-8")).getJSONObject("error").optString("message", "");
                }
            } catch (Exception ignored) {
            }
            c.disconnect();
            if (code == 401) throw new NotApproved(msg);   // mr90: the relay wants an approved phone first
            throw new IOException((msg.isEmpty() ? "download service" : msg) + " (HTTP " + code + ")");
        }
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
            return new String(b.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            c.disconnect();
        }
    }

    /** The phone's family code and device token, for relay calls (checked only with "Models only for approved phones"). */
    private static void auth(HttpURLConnection c, Context context) {
        if (context == null) return;
        String code = nie.translator.rtranslator.cloud.ClaudeKey.get(context);
        if (code != null && code.startsWith("rtf-")) c.setRequestProperty("Authorization", "Bearer " + code);
        String device = AccessRequest.deviceToken(context);
        if (device != null && !device.isEmpty()) c.setRequestProperty("x-device-token", device);
    }

    private String sha256(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        long done = 0, last = 0;
        try (InputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) {
                md.update(buf, 0, n);
                done += n;
                if (done - last > 50_000_000L) {
                    last = done;
                    set(Phase.CHECKING, done, MyLanguage.str(this, R.string.download_checking));
                }
            }
        }
        StringBuilder b = new StringBuilder();
        for (byte x : md.digest()) b.append(String.format(Locale.US, "%02x", x));
        return b.toString();
    }

    // ------------------------------------------------------------------ state + notification

    private void fail(String msg) {
        set(Phase.FAILED, partFile(this).isFile() ? partFile(this).length() : 0, msg);
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.notify(NOTIF_ID + 1, notification(msg, -1, 0));
    }

    private long lastNotify;

    private void set(Phase p, long done, String msg) {
        synchronized (state) {
            state.phase = p;
            state.done = done;
            state.message = msg == null ? "" : msg;
        }
        for (Listener l : listeners) {
            try {
                l.onState(state);
            } catch (Throwable ignored) {
            }
        }
        long now = SystemClock.elapsedRealtime();
        if (p == Phase.DOWNLOADING && now - lastNotify < 2000) return;
        lastNotify = now;
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null || p == Phase.DONE || p == Phase.FAILED) return;
        String text = p == Phase.DOWNLOADING ? progressText(this, state) : state.message;
        nm.notify(NOTIF_ID, notification(text, (int) (done / 1_000_000L), (int) (SIZE / 1_000_000L)));
    }

    public static String progressText(Context c, State s) {
        String speed = s.bytesPerSec > 0 ? String.format(Locale.US, " · %.1f MB/s", s.bytesPerSec / 1e6) : "";
        return MyLanguage.str(c, R.string.download_progress, gb(s.done), gb(s.total)) + speed;
    }

    static String gb(long bytes) {
        return String.format(Locale.US, "%.2f GB", bytes / 1e9);
    }

    private Notification notification(String text, int progress, int max) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, MyLanguage.str(this, R.string.download_channel), NotificationManager.IMPORTANCE_LOW);
            nm.createNotificationChannel(ch);
        }
        Intent open = new Intent(this, SetupActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, NOTIF_ID, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        NotificationCompat.Builder b = new NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.mic_icon)
                .setContentTitle(MyLanguage.str(this, R.string.download_title))
                .setContentText(text)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(pi)
                .setOnlyAlertOnce(true);
        if (progress >= 0) b.setOngoing(true).setProgress(Math.max(0, max), Math.max(0, progress), max <= 0);
        else b.setAutoCancel(true);
        return b.build();
    }
}

/*
 * RTranslator Marathi (mr29): one tap sends the logs for evaluation.
 *
 * Zips the app's log files (diagnostics, transcript, clips, chats, crashes; private files/logs/ since mr42,
 * plus any older copies still in Downloads changed since the last send), plus the private working files (corrections.csv, chats.json, clips.json/csv, learned loanwords)
 * and, if asked, voice clips newest first, and uploads the zip to a private GitHub repo with the
 * contents API: PUT repos/{owner}/{repo}/contents/logs/{yyyy}/{MM}/Gappa-logs-{version}-{time}.zip.
 * The repo is only for logs (not the source); the token is a fine-grained one for that repo with
 * Contents read/write only. Without a token, or if the upload fails, the zip goes to Android's share
 * sheet instead.
 *
 * mr42: after a successful upload the sent log files are deleted from the phone (new lines go to new
 * files); on a full send the app's old CSVs in Downloads that are already archived are deleted too.
 * Kept on the phone: chats.json, corrections.csv, clips, learned words (the app uses them).
 *
 * Never included: family.tsv, the Claude key, the GitHub token, app settings.
 * Each zip stays under 20 MB (GitHub contents API, base64 adds about a third).
 *
 * Licensed under the Apache License, Version 2.0.
 */

package nie.translator.rtranslator.tools;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.util.Base64;

import androidx.preference.PreferenceManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public final class LogSender {
    public static final String PREF_REPO = "logsRepo";
    public static final String PREF_TOKEN = "logsGithubToken";
    public static final String PREF_CLIPS = "logsIncludeClips";
    private static final String PREF_LAST_SENT = "logsLastSentMs";
    private static final String PREF_LAST_TECH = "logsLastTechnicalMs";   // mr30
    public static final String DEFAULT_REPO = "";
    static final long MAX_ZIP = 20L * 1024 * 1024;
    static final long VOICE_ZIP = 5L * 1024 * 1024;
    public static final String PREF_CORR_SENT = "logsCorrectionsSentBytes";

    private static byte[] readAll(File f) throws java.io.IOException {
        try (InputStream in = new FileInputStream(f); ByteArrayOutputStream b = new ByteArrayOutputStream()) {
            byte[] buf = new byte[65536];
            int k;
            while ((k = in.read(buf)) > 0) b.write(buf, 0, k);
            return b.toByteArray();
        }
    }

    public static final class Result {
        public boolean uploaded;
        public String name;          // zip file name
        public File zip;             // kept in cache for the share sheet
        public String message;       // what to tell the user
        public int files;
        public int clipsIn, clipsLeft;
        public boolean technicalOnly;
        long correctionsEnd = -1;      // recheck item 10: corrections.csv bytes covered by this zip
        boolean chatIn;                // mr114: this zip carries chat training rows (family/ChatTraining)
        java.util.List<Object> sent;   // mr42: the log files (File) and old Downloads entries (Uri) in the zip
    }

    private LogSender() {
    }

    /** Builds the zip and uploads it. Call from a background thread. */
    /** mr111: when this phone last uploaded diagnostics (automatic or Send logs), 0 if never. */
    public static long lastUploadMs(Context context) {
        android.content.SharedPreferences p = androidx.preference.PreferenceManager.getDefaultSharedPreferences(context);
        return Math.max(p.getLong(PREF_LAST_SENT, 0), p.getLong(PREF_LAST_TECH, 0));
    }

    public static Result send(Context context) {
        return send(context, false);
    }

    /**
     * mr30: technicalOnly sends only the diagnostics CSVs (timings, engines, errors; no message text),
     * and does not move the "last full send" mark, so transcripts and chats still go in the next full send.
     */
    public static Result send(Context context, boolean technicalOnly) {
        return send(context, technicalOnly, false);
    }

    /** mr119 "Report a problem": the person ticked "send technical details" in the report itself (diagnostics only). */
    public static Result sendForReport(Context context) {
        return send(context, true, true);
    }

    private static Result send(Context context, boolean technicalOnly, boolean askedNow) {
        Context app = context.getApplicationContext();
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(app);
        Result r = new Result();
        // mr57: only what this person opted in to. No logs choice = nothing is made or sent.
        if (!askedNow && !nie.translator.rtranslator.family.Privacy.shareLogs(app)) {
            r.message = nie.translator.rtranslator.family.MyLanguage.pick(context, "Sending logs is off on this phone (Settings > Privacy and logs).", "या फोनवर लॉग पाठवणे बंद आहे (Settings > गोपनीयता आणि लॉग).");
            return r;
        }
        technicalOnly = technicalOnly || !nie.translator.rtranslator.family.Privacy.shareTraining(app);
        r.technicalOnly = technicalOnly;
        r.sent = new ArrayList<>();
        long since = technicalOnly ? Math.max(prefs.getLong(PREF_LAST_TECH, 0), prefs.getLong(PREF_LAST_SENT, 0)) : prefs.getLong(PREF_LAST_SENT, 0);
        long started = System.currentTimeMillis();
        String version = versionName(app);
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date(started));
        r.name = "Gappa-" + (technicalOnly ? "diagnostics-" : "logs-") + version + "-" + stamp + ".zip";
        try {
            File dir = new File(app.getCacheDir(), "logs");
            dir.mkdirs();
            File[] old = dir.listFiles();
            if (old != null) for (File f : old) f.delete();
            r.zip = new File(dir, r.name);
            buildZip(app, r, since, !technicalOnly && prefs.getBoolean(PREF_CLIPS, false), version, started);
        } catch (Exception e) {
            r.message = nie.translator.rtranslator.family.MyLanguage.pick(context, "Could not make the log file: ", "लॉग फाइल बनवता आली नाही: ") + e.getMessage();
            return r;
        }
        String repo = prefs.getString(PREF_REPO, DEFAULT_REPO).trim();
        String token = prefs.getString(PREF_TOKEN, "").trim();
        // mr55: family phones have no GitHub token: with a family code the zip goes through the family relay,
        // which files it under the person's name in the logs repo (the relay holds the write token, not the APK).
        String family = nie.translator.rtranslator.cloud.ClaudeKey.get(app);
        String relay = nie.translator.rtranslator.cloud.ClaudeTranslator.relayUrl(app);
        boolean viaRelay = token.isEmpty() && relay.startsWith("https://") && relayAllowed(app, family);
        if (!viaRelay && (token.isEmpty() || repo.isEmpty() || repo.startsWith("OWNER/") || !repo.contains("/"))) {
            r.message = nie.translator.rtranslator.family.MyLanguage.pick(context, "No logs repo set up (Settings > Send logs): sharing the file instead.", "लॉग repo सेट नाही: त्याऐवजी फाइल शेअर करत आहे.");
            return r;
        }
        // mr114 (review): the chat answer is checked again right before anything leaves the phone
        if (r.chatIn && !nie.translator.rtranslator.family.Privacy.shareChatTraining(app)) {
            r.zip.delete();
            r.message = nie.translator.rtranslator.family.MyLanguage.pick(context, "Privacy choices changed while preparing: nothing sent. Try again.", "तयार करताना गोपनीयता निवडी बदलल्या: काहीही पाठवले नाही. पुन्हा प्रयत्न करा.");
            return r;
        }
        try {
            String path = "logs/" + stamp.substring(0, 4) + "/" + stamp.substring(4, 6) + "/" + r.name;
            String url = viaRelay ? relay + "/v1/logs/" + r.name : "https://api.github.com/repos/" + repo + "/contents/" + path;
            int code = put(url, viaRelay ? relayAuth(family) : token, viaRelay ? nie.translator.rtranslator.family.AccessRequest.deviceToken(app) : null, r.zip, "logs " + version + " " + stamp);
            if (code == 201 || code == 200) {
                r.uploaded = true;
                try {
                    purgeSent(app, r, technicalOnly ? -1 : since);
                } catch (Exception e) {
                    new Diagnostics.Row("send_logs").note("purge failed: " + e.getMessage()).log();
                }
                if (r.correctionsEnd >= 0) prefs.edit().putLong(PREF_CORR_SENT, r.correctionsEnd).apply();
                if (r.chatIn) nie.translator.rtranslator.family.ChatTraining.uploaded(app);
                if (technicalOnly) prefs.edit().putLong(PREF_LAST_TECH, started).apply();
                else prefs.edit().putLong(PREF_LAST_SENT, started).putLong(PREF_LAST_TECH, started).apply();
                r.message = nie.translator.rtranslator.family.MyLanguage.pick(context, "Sent ", "पाठवले: ") + r.name + " (" + r.files + " files" + (r.clipsIn > 0 ? ", " + r.clipsIn + " voice clips" : "")
                        + (r.clipsLeft > 0 ? "; " + r.clipsLeft + " clips left out, too big" : "") + ")";
            } else if (code == 401 || code == 403 || code == 404) {
                r.message = (viaRelay ? "Family code not accepted for logs (relay said " : "Token or repo wrong (GitHub said ") + code + "): sharing the file instead.";
            } else {
                r.message = nie.translator.rtranslator.family.MyLanguage.pick(context, "Upload failed (", "अपलोड झाले नाही (") + (viaRelay ? "relay" : "GitHub") + " said " + code + "): sharing the file instead.";
            }
        } catch (Exception e) {
            r.message = nie.translator.rtranslator.family.MyLanguage.pick(context, "Upload failed (", "अपलोड झाले नाही (") + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()) + "): sharing the file instead.";
        }
        new Diagnostics.Row("send_logs").note((r.uploaded ? "sent " : "not sent ") + r.name + " " + r.zip.length() / 1024 + " KB").log();
        return r;
    }

    private static void buildZip(Context app, Result r, long since, boolean withClips, String version, long now) throws Exception {
        JSONArray files = new JSONArray();
        List<String> sessions = new ArrayList<>();
        try (ZipOutputStream zip = new ZipOutputStream(new java.io.FileOutputStream(r.zip))) {
            // 1. CSV logs in Downloads changed since the last send
            for (Object[] d : downloads(app, since)) {
                String name = (String) d[0];
                // mr57: transcripts, chats and clip notes are never sent; only diagnostics CSVs
                // recheck item 12: crash reports (stack traces, no message text) go along too
                if (!name.startsWith("Gappa-diagnostics-") && !name.startsWith("Gappa-crash-")) {
                    try { ((InputStream) d[1]).close(); } catch (Exception ignored) { }
                    continue;
                }
                if (d.length > 2 && d[2] != null) r.sent.add(d[2]);
                try (InputStream in = (InputStream) d[1]) {
                    long size = add(zip, "downloads/" + name, in);
                    files.put(new JSONObject().put("name", "downloads/" + name).put("bytes", size));
                    String s = name.replaceAll(".*-(\\d{8}-\\d{6})\\..*", "$1");
                    if (!sessions.contains(s)) sessions.add(s);
                }
            }
            // 2. private working files, always
            File fd = app.getFilesDir();
            for (String p : r.technicalOnly ? new ArrayList<String>() : Arrays.asList("corrections.csv", "culture/loanwords-learned.txt")) {   // mr57: training pairs only
                File f = new File(fd, p);
                if (!f.isFile()) continue;
                if (p.equals("corrections.csv")) {
                    // recheck item 10: only the rows added since the last successful send (plus the header line)
                    byte[] all = readAll(f);
                    long from = PreferenceManager.getDefaultSharedPreferences(app).getLong(PREF_CORR_SENT, 0);
                    if (from > all.length) from = 0;   // file was reset
                    int nl = 0;
                    while (nl < all.length && all[nl] != '\n') nl++;
                    int head = Math.min(all.length, nl + 1);
                    int start = (int) Math.max(from, head);
                    r.correctionsEnd = all.length;
                    if (start >= all.length) continue;   // nothing new
                    java.io.ByteArrayOutputStream part = new java.io.ByteArrayOutputStream();
                    part.write(all, 0, head);
                    part.write(all, start, all.length - start);
                    long size = add(zip, "files/" + p, new java.io.ByteArrayInputStream(part.toByteArray()));
                    files.put(new JSONObject().put("name", "files/" + p).put("bytes", size).put("fromByte", start));
                    continue;
                }
                try (InputStream in = new FileInputStream(f)) {
                    long size = add(zip, "files/" + p, in);
                    files.put(new JSONObject().put("name", "files/" + p).put("bytes", size));
                }
            }
            // 2b. mr114: training rows from chat messages you sent, only with the chat yes (checked again before upload)
            if (!r.technicalOnly) {
                File ct = nie.translator.rtranslator.family.ChatTraining.takeForUpload(app);
                if (ct != null) {
                    try (InputStream in = new FileInputStream(ct)) {
                        long size = add(zip, "files/chat_training.csv", in);
                        files.put(new JSONObject().put("name", "files/chat_training.csv").put("bytes", size));
                        r.chatIn = true;
                    }
                }
            }
            // 3. voice clips, newest first, while the zip stays under the cap
            if (false && withClips) {   // mr57: voice audio is never sent
                File[] clips = new File(fd, "clips").listFiles((dd, n) -> n.matches("(?i).*\\.(opus|ogg|m4a|mp3|aac|wav|amr)$"));
                if (clips != null) {
                    Arrays.sort(clips, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
                    long used = r.zip.length();
                    for (File c : clips) {
                        if (used + c.length() + 4096 > MAX_ZIP * 3 / 4) {
                            r.clipsLeft++;
                            continue;
                        }
                        try (InputStream in = new FileInputStream(c)) {
                            add(zip, "files/clips/" + c.getName(), in);
                        }
                        used += c.length();
                        r.clipsIn++;
                    }
                }
            }
            JSONObject m = new JSONObject();
            m.put("versionName", version).put("versionCode", versionCode(app))
                    .put("device", Build.MANUFACTURER + " " + Build.MODEL).put("android", Build.VERSION.RELEASE + " (SDK " + Build.VERSION.SDK_INT + ")")
                    .put("phoneTime", new SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(new Date(now)))
                    .put("timeZone", TimeZone.getDefault().getID())
                    .put("sinceLastSend", since == 0 ? "first send: everything" : new SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(new Date(since)))
                    .put("sessions", new JSONArray(sessions)).put("files", files)
                    .put("clipsIncluded", r.clipsIn).put("clipsLeftOut", r.clipsLeft)
                    .put("content", r.technicalOnly ? "diagnostics only" : "diagnostics + training pairs");
            zip.putNextEntry(new ZipEntry("manifest.json"));
            zip.write(m.toString(2).getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            r.files = files.length();
        }
        if (r.zip.length() > MAX_ZIP * 3 / 4) throw new IllegalStateException("logs too big (" + r.zip.length() / 1024 / 1024 + " MB)");
    }

    static final long LOG_KEEP_MS = 14L * 24 * 3600 * 1000, LOG_KEEP_BYTES = 40L * 1024 * 1024;

    /**
     * mr114 (review P9): unsent log files used to pile up for ever, and once the zip passed its cap the daily upload
     * failed every day. Files older than 14 days go, then the oldest until the rest fit in 40 MB (CSV zips ~10x).
     * Returns the files kept, newest first.
     */
    static File[] capLogs(File[] files, long now) {
        if (files == null) return null;
        File[] sorted = files.clone();
        Arrays.sort(sorted, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        List<File> keep = new ArrayList<>();
        long total = 0;
        int dropped = 0;
        for (File f : sorted) {
            if (!f.getName().matches("Gappa-(diagnostics|crash)-.*")) {   // only the app's own logs, never transcripts
                keep.add(f);
                continue;
            }
            boolean old = now - f.lastModified() > LOG_KEEP_MS;
            if (old || total + f.length() > LOG_KEEP_BYTES) {
                if (f.delete()) dropped++;
                continue;
            }
            total += f.length();
            keep.add(f);
        }
        if (dropped > 0) new Diagnostics.Row("send_logs").note("dropped " + dropped + " old or oversize log files").log();
        return keep.toArray(new File[0]);
    }

    /** {name, InputStream} of this app's CSV logs in Downloads modified after since. */
    private static List<Object[]> downloads(Context app, long since) {
        List<Object[]> out = new ArrayList<>();
        // mr42: private log files: everything still here has not been sent
        File[] mine = DownloadsFile.dir(app).listFiles((d, n) -> n.matches(LOG_NAMES));
        mine = capLogs(mine, System.currentTimeMillis());
        if (mine != null) for (File f : mine) {
            try {
                out.add(new Object[]{f.getName(), new FileInputStream(f), f});
            } catch (Exception ignored) {
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentResolver cr = app.getContentResolver();
            Uri base = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
            String[] cols = {MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.DATE_MODIFIED};
            try (Cursor c = cr.query(base, cols, MediaStore.MediaColumns.DISPLAY_NAME + " LIKE ?",
                    new String[]{"Gappa-%.csv"}, MediaStore.MediaColumns.DATE_MODIFIED + " DESC")) {
                if (c == null) return out;
                while (c.moveToNext()) {
                    long modified = c.getLong(2) * 1000L;   // seconds
                    if (modified < since - 60_000) continue;
                    String name = c.getString(1);
                    if (!name.matches("Gappa-(diagnostics|transcript|clips|chats)-.*\\.csv")) continue;
                    try {
                        Uri u = ContentUris.withAppendedId(base, c.getLong(0));
                        InputStream in = cr.openInputStream(u);
                        if (in != null) out.add(new Object[]{name, in, u});
                    } catch (Exception ignored) {
                    }
                }
            } catch (Exception ignored) {
            }
        } else {
            File dir = app.getExternalFilesDir(null);
            File[] fs = dir == null ? null : dir.listFiles((d, n) -> n.matches("Gappa-(diagnostics|transcript|clips|chats)-.*\\.csv"));
            if (fs != null) for (File f : fs) {
                if (f.lastModified() < since - 60_000) continue;
                try {
                    out.add(new Object[]{f.getName(), new FileInputStream(f)});
                } catch (Exception ignored) {
                }
            }
        }
        return out;
    }

    private static final String LOG_NAMES = "Gappa-(diagnostics|transcript|clips|chats|crash)-.*\\.(csv|txt)";

    /**
     * mr42: deletes what was just uploaded. fullSince >= 0 (a full send): also the app's old Downloads
     * CSVs last changed before the previous full send (archived then).
     */
    private static void purgeSent(Context app, Result r, long fullSince) {
        DownloadsFile.rotateAll();   // lines written from now on go to new files
        int n = 0;
        ContentResolver cr = app.getContentResolver();
        for (Object o : r.sent) {
            try {
                if (o instanceof File) { if (((File) o).delete()) n++; }
                else if (o instanceof Uri) { if (cr.delete((Uri) o, null, null) > 0) n++; }
            } catch (Exception ignored) {
            }
        }
        if (fullSince > 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Uri base = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
            try (Cursor c = cr.query(base, new String[]{MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.DATE_MODIFIED},
                    MediaStore.MediaColumns.DISPLAY_NAME + " LIKE ?", new String[]{"Gappa-%.csv"}, null)) {
                while (c != null && c.moveToNext()) {
                    if (c.getLong(2) * 1000L >= fullSince) continue;
                    if (!c.getString(1).matches("Gappa-(diagnostics|transcript|clips|chats|corrections)-.*\\.csv")) continue;
                    try {
                        if (cr.delete(ContentUris.withAppendedId(base, c.getLong(0)), null, null) > 0) n++;
                    } catch (Exception ignored) {
                    }
                }
            } catch (Exception ignored) {
            }
        }
        new Diagnostics.Row("send_logs").note("removed " + n + " sent log files from the phone").log();
    }

    private static long add(ZipOutputStream zip, String name, InputStream in) throws Exception {
        zip.putNextEntry(new ZipEntry(name));
        byte[] buf = new byte[65536];
        long n = 0;
        int k;
        while ((k = in.read(buf)) > 0) {
            zip.write(buf, 0, k);
            n += k;
        }
        zip.closeEntry();
        return n;
    }

    /**
     * mr63: the owner's own voice clips (files/voice, opt-in) in a separate zip of at most ~20 MB, oldest first,
     * sent like the logs (relay with a family code, else the logs token). Sent clips are deleted from the phone.
     * Returns how many clips went, or -1 when nothing could be sent.
     */
    public static int sendVoice(Context context) {
        Context app = context.getApplicationContext();
        if (!nie.translator.rtranslator.family.Privacy.shareLogs(app) || !nie.translator.rtranslator.family.VoiceShare.on(app)) return -1;
        File[] wavs = nie.translator.rtranslator.family.VoiceShare.dir(app).listFiles((d, n) -> n.endsWith(".wav"));
        if (wavs == null || wavs.length == 0) return 0;
        Arrays.sort(wavs, (a, b) -> a.getName().compareTo(b.getName()));
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(app);
        String repo = prefs.getString(PREF_REPO, DEFAULT_REPO).trim();
        String token = prefs.getString(PREF_TOKEN, "").trim();
        String family = nie.translator.rtranslator.cloud.ClaudeKey.get(app);
        String relay = nie.translator.rtranslator.cloud.ClaudeTranslator.relayUrl(app);
        boolean viaRelay = token.isEmpty() && relay.startsWith("https://") && relayAllowed(app, family);
        if (!viaRelay && (token.isEmpty() || !repo.contains("/"))) return -1;
        String version = versionName(app);
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        String name = "Gappa-logs-voice-" + version + "-" + stamp + ".zip";
        File dir = new File(app.getCacheDir(), "voice");
        dir.mkdirs();
        File zipFile = new File(dir, name);
        List<File> sent = new ArrayList<>();
        final boolean training = nie.translator.rtranslator.family.Privacy.shareTraining(app);
        try (ZipOutputStream zip = new ZipOutputStream(new java.io.FileOutputStream(zipFile))) {
            long used = 0;
            for (File w : wavs) {
                File j = new File(w.getParentFile(), w.getName().replace(".wav", ".json"));
                // recheck item 7: at most ~5 MB a send (the relay holds the whole upload in memory; repo growth)
                if (used + w.length() + j.length() > VOICE_ZIP) break;
                for (File f : new File[]{w, j}) {
                    if (!f.isFile()) continue;
                    if (f == j && !training) {
                        // recheck item 8: without the training choice, Claude's cleaned text stays on the phone
                        try {
                            JSONObject o = new JSONObject(new String(readAll(f), StandardCharsets.UTF_8));
                            o.remove("clean");
                            o.remove("checked");
                            add(zip, "voice/" + f.getName(), new java.io.ByteArrayInputStream(o.toString().getBytes(StandardCharsets.UTF_8)));
                        } catch (Exception bad) {
                            continue;
                        }
                    } else try (InputStream in = new FileInputStream(f)) {
                        add(zip, "voice/" + f.getName(), in);
                    }
                    used += f.length();
                    sent.add(f);
                }
            }
        } catch (Exception e) {
            zipFile.delete();
            return -1;
        }
        try {
            String url = viaRelay ? relay + "/v1/logs/" + name
                    : "https://api.github.com/repos/" + repo + "/contents/logs/" + stamp.substring(0, 4) + "/" + stamp.substring(4, 6) + "/" + name;
            int code = put(url, viaRelay ? relayAuth(family) : token, viaRelay ? nie.translator.rtranslator.family.AccessRequest.deviceToken(app) : null, zipFile, "voice " + version + " " + stamp);
            int clips = 0;
            if (code == 200 || code == 201) {
                for (File f : sent) {
                    if (f.getName().endsWith(".wav")) clips++;
                    f.delete();
                }
            }
            new Diagnostics.Row("send_voice").note((clips > 0 ? "sent " + clips + " clips " : "not sent (" + code + ") ") + zipFile.length() / 1024 + " KB").log();
            return code == 200 || code == 201 ? clips : -1;
        } catch (Exception e) {
            return -1;
        } finally {
            zipFile.delete();
        }
    }

    /** Recheck item 5: a family code, or (own Anthropic key) an access request the owner approved, lets logs go through the relay. */
    private static boolean relayAllowed(Context app, String family) {
        return nie.translator.rtranslator.cloud.ClaudeTranslator.isFamilyCode(family)
                || "approved".equals(nie.translator.rtranslator.family.AccessRequest.status(app));
    }

    /** The relay reads the family code from the key; with an own sk-ant key nothing is sent there (the device token is used). */
    private static String relayAuth(String family) {
        return nie.translator.rtranslator.cloud.ClaudeTranslator.isFamilyCode(family) ? family : "";
    }

    private static int put(String url, String token, String device, File zip, String message) throws Exception {
        byte[] data;
        try (InputStream in = new FileInputStream(zip); ByteArrayOutputStream b = new ByteArrayOutputStream()) {
            byte[] buf = new byte[65536];
            int k;
            while ((k = in.read(buf)) > 0) b.write(buf, 0, k);
            data = b.toByteArray();
        }
        JSONObject body = new JSONObject();
        body.put("message", message);
        body.put("content", Base64.encodeToString(data, Base64.NO_WRAP));
        byte[] out = body.toString().getBytes(StandardCharsets.UTF_8);
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod("PUT");
        c.setConnectTimeout(20000);
        c.setReadTimeout(120000);
        c.setDoOutput(true);
        c.setFixedLengthStreamingMode(out.length);
        if (!token.isEmpty()) c.setRequestProperty("Authorization", "Bearer " + token);
        if (device != null && !device.isEmpty()) c.setRequestProperty("x-device-token", device);
        c.setRequestProperty("Accept", "application/vnd.github+json");
        c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
        c.setRequestProperty("Content-Type", "application/json");
        c.setRequestProperty("User-Agent", "Gappa");
        try (OutputStream o = c.getOutputStream()) {
            o.write(out);
        }
        int code = c.getResponseCode();
        c.disconnect();
        return code;
    }

    private static String versionName(Context app) {
        try {
            return app.getPackageManager().getPackageInfo(app.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "unknown";
        }
    }

    private static long versionCode(Context app) {
        try {
            return Build.VERSION.SDK_INT >= 28 ? app.getPackageManager().getPackageInfo(app.getPackageName(), 0).getLongVersionCode()
                    : app.getPackageManager().getPackageInfo(app.getPackageName(), 0).versionCode;
        } catch (Exception e) {
            return -1;
        }
    }

    /** mr57: what a send contains, from this person's own choices. */
    static String preview(Context app) {
        // mr114 (review C6): said from the actual choices (it used to say chats and voice are never sent)
        boolean pairs = nie.translator.rtranslator.family.Privacy.shareTraining(app);
        boolean chats = nie.translator.rtranslator.family.Privacy.shareChatTraining(app);
        boolean voice = nie.translator.rtranslator.family.VoiceShare.on(app);
        StringBuilder b = new StringBuilder(nie.translator.rtranslator.family.MyLanguage.pick(app, "Sends app diagnostics (timings, errors, memory; no message text)", "ॲपची तांत्रिक माहिती पाठवते (वेळ, त्रुटी, मेमरी; संदेशाचा मजकूर नाही)"));
        if (pairs) b.append(nie.translator.rtranslator.family.MyLanguage.pick(app, ", translation pairs for training (the app's translation and Claude's)", ", प्रशिक्षणासाठी भाषांतरांच्या जोड्या (ॲपचे आणि Claude चे भाषांतर)"));
        if (chats) b.append(nie.translator.rtranslator.family.MyLanguage.pick(app, ", including Gappa Chat messages you send", ", तुम्ही पाठवलेल्या गप्पा चॅट संदेशांसह"));
        if (voice) b.append(nie.translator.rtranslator.family.MyLanguage.pick(app, ", and clips of your own voice (on Wi-Fi)", ", आणि तुमच्या स्वतःच्या आवाजाच्या क्लिप्स (Wi-Fi वर)"));
        b.append(".");
        b.append(nie.translator.rtranslator.family.MyLanguage.pick(app, "\n\nNever sent: History, messages others send you in Gappa Chat",
                "\n\nकधीच पाठवले जात नाही: इतिहास, गप्पा चॅटमध्ये इतरांनी पाठवलेले संदेश"));
        if (!chats) b.append(nie.translator.rtranslator.family.MyLanguage.pick(app, ", your own chat messages", ", तुमचे स्वतःचे चॅट संदेश"));
        if (!voice) b.append(nie.translator.rtranslator.family.MyLanguage.pick(app, ", voice", ", आवाज"));
        b.append(nie.translator.rtranslator.family.MyLanguage.pick(app, ". Change this in Settings > Privacy and logs.", ". हे Settings > गोपनीयता आणि लॉग मध्ये बदला."));
        return b.toString();
    }

    /** Asks once, then runs send() in the background and shows the result. */
    public static void sendFrom(final android.app.Activity activity) {
        if (!nie.translator.rtranslator.family.Privacy.shareLogs(activity)) {
            new android.app.AlertDialog.Builder(activity).setTitle(nie.translator.rtranslator.family.MyLanguage.pick(activity, "Send logs", "लॉग पाठवा"))
                    .setMessage(nie.translator.rtranslator.family.MyLanguage.pick(activity, "Sending logs is off on this phone. Switch on \"Send app diagnostics\" in Settings > Privacy and logs first.", "या फोनवर लॉग पाठवणे बंद आहे. आधी Settings > गोपनीयता आणि लॉग मध्ये \"ॲपची तांत्रिक माहिती पाठवा\" चालू करा."))
                    .setPositiveButton(android.R.string.ok, null).show();
            return;
        }
        new android.app.AlertDialog.Builder(activity)
                .setTitle(nie.translator.rtranslator.family.MyLanguage.pick(activity, "Send logs", "लॉग पाठवा"))
                .setMessage(preview(activity.getApplicationContext()))
                .setPositiveButton(nie.translator.rtranslator.family.MyLanguage.pick(activity, "Send", "पाठवा"), (dlg, w) -> sendNow(activity, false))
                .setNegativeButton(nie.translator.rtranslator.family.MyLanguage.pick(activity, "Cancel", "रद्द करा"), null)
                .show();
    }

    private static void sendNow(final android.app.Activity activity, final boolean technicalOnly) {
        Hint.toast(activity, "sending_logs", nie.translator.rtranslator.family.MyLanguage.pick(activity, "Sending logs…", "लॉग पाठवत आहे…"), android.widget.Toast.LENGTH_SHORT);   // mr86
        new Thread(() -> {
            final Result r = send(activity, technicalOnly);
            activity.runOnUiThread(() -> {
                android.widget.Toast.makeText(activity, r.message, android.widget.Toast.LENGTH_LONG).show();
                if (!r.uploaded && r.zip != null && r.zip.isFile()) share(activity, r.zip);
            });
            // mr129: the dialog says voice clips go too, but only the daily job sent them (Fire 1 test 12-25)
            if (r.uploaded && unmetered(activity)) sendVoice(activity);
        }, "send-logs").start();
    }

    private static boolean unmetered(Context c) {
        android.net.ConnectivityManager m = (android.net.ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
        return m != null && m.getActiveNetworkInfo() != null && !m.isActiveNetworkMetered();
    }

    private static void share(android.app.Activity activity, File zip) {
        try {
            Uri uri = androidx.core.content.FileProvider.getUriForFile(activity, activity.getPackageName() + ".logs", zip);
            android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_SEND);
            i.setType("application/zip");
            i.putExtra(android.content.Intent.EXTRA_STREAM, uri);
            i.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
            activity.startActivity(android.content.Intent.createChooser(i, nie.translator.rtranslator.family.MyLanguage.pick(activity, "Send logs", "लॉग पाठवा")));
        } catch (Exception e) {
            android.widget.Toast.makeText(activity, nie.translator.rtranslator.family.MyLanguage.pick(activity, "Could not share the logs: ", "लॉग शेअर करता आले नाहीत: ") + e.getMessage(), android.widget.Toast.LENGTH_LONG).show();
        }
    }
}

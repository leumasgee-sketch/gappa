package nie.translator.rtranslator.clips;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import nie.translator.rtranslator.tools.Diagnostics;
import nie.translator.rtranslator.tools.DownloadsFile;
import nie.translator.rtranslator.tools.Transcript;

/**
 * mr21: voice clips shared into the app, and what their senders say they said.
 * - files/clips/: the clip files and clips.json (kept so a reference can be added later, even after a restart)
 * - files/clips/clips.csv and Downloads/Gappa-clips-<date>.csv: one row when a clip is
 *   heard and one when its reference is added, with word and letter error rates
 * - Downloads/Gappa-clips/<clip id>.<ext>: a copy of each clip (setting, on by default),
 *   so the clips and the CSV can be used to test recognisers later
 */
public final class ClipStore {
    private static final String TAG = "ClipStore";
    public static final String HEADER = "time,clip,language,seconds,stage,heard,reference,wer_pct,cer_pct,ref_words,word_edits,translation_heard,translation_reference,recognise_ms,audio_file,reference_source,gemini_status,gemini_1,gemini_2\n";
    public static final long REFERENCE_WINDOW_MS = 24L * 3600 * 1000;
    private static ClipStore instance;

    public static class Clip {
        public String id;
        public long time;
        public String file;          // private copy
        public String fileName;      // name used in Downloads
        public String language = ""; // "mr" or "en"
        public double seconds;
        public String heard = "";
        public String translation = "";
        public long messageId = Long.MIN_VALUE;
        public String reference = "";
        public String translationOfReference = "";
        public int refWords, wordEdits, refChars, charEdits;
        public boolean scored;
        public long recogniseMs;
        // mr22: automatic reference from two free Gemini models
        public String gemini1 = "", gemini2 = "";
        public String geminiStatus = "";     // "", "waiting: offline", "waiting: daily limit", "skipped: no Gemini key", "agreed", "check", "no speech", "error: ..."
        public double geminiAgreement = Double.NaN;
        public String referenceSource = "";  // "sender", "gemini", "confirmed"

        public boolean hasReference() {
            return !reference.isEmpty();
        }

        public double wer() {
            return scored && refWords > 0 ? 100.0 * wordEdits / refWords : Double.NaN;
        }

        public double cer() {
            return scored && refChars > 0 ? 100.0 * charEdits / refChars : Double.NaN;
        }

        JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("id", id).put("time", time).put("file", file).put("fileName", fileName).put("language", language).put("seconds", seconds)
                    .put("heard", heard).put("translation", translation).put("messageId", messageId).put("reference", reference)
                    .put("translationOfReference", translationOfReference).put("refWords", refWords).put("wordEdits", wordEdits)
                    .put("refChars", refChars).put("charEdits", charEdits).put("scored", scored).put("recogniseMs", recogniseMs)
                    .put("gemini1", gemini1).put("gemini2", gemini2).put("geminiStatus", geminiStatus)
                    .put("geminiAgreement", Double.isNaN(geminiAgreement) ? -1 : geminiAgreement).put("referenceSource", referenceSource);
            return o;
        }

        static Clip fromJson(JSONObject o) {
            Clip c = new Clip();
            c.id = o.optString("id");
            c.time = o.optLong("time");
            c.file = o.optString("file");
            c.fileName = o.optString("fileName");
            c.language = o.optString("language");
            c.seconds = o.optDouble("seconds", 0);
            c.heard = o.optString("heard");
            c.translation = o.optString("translation");
            c.messageId = Long.MIN_VALUE;   // mr26: message ids start again in each app session, so an old id would point at a new message (a typed one got an old clip's notes)
            c.reference = o.optString("reference");
            c.translationOfReference = o.optString("translationOfReference");
            c.refWords = o.optInt("refWords");
            c.wordEdits = o.optInt("wordEdits");
            c.refChars = o.optInt("refChars");
            c.charEdits = o.optInt("charEdits");
            c.scored = o.optBoolean("scored");
            c.recogniseMs = o.optLong("recogniseMs");
            c.gemini1 = o.optString("gemini1");
            c.gemini2 = o.optString("gemini2");
            c.geminiStatus = o.optString("geminiStatus");
            double ag = o.optDouble("geminiAgreement", -1);
            c.geminiAgreement = ag < 0 ? Double.NaN : ag;
            c.referenceSource = o.optString("referenceSource");
            return c;
        }
    }

    private final Context context;
    private final List<Clip> clips = new ArrayList<>();
    private final DownloadsFile csv;
    private final SimpleDateFormat timeFormat = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);

    private ClipStore(Context context) {
        this.context = context.getApplicationContext();
        this.csv = new DownloadsFile(this.context, "Gappa-clips-", ".csv", "text/csv", HEADER);
        load();
    }

    public static synchronized ClipStore get(Context context) {
        if (instance == null) instance = new ClipStore(context);
        return instance;
    }

    public static File dir(Context context) {
        File d = new File(context.getFilesDir(), "clips");
        if (!d.isDirectory()) d.mkdirs();
        return d;
    }

    public static String newId() {
        return "clip-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
    }

    public synchronized Clip add(String id, File file, String language, double seconds) {
        Clip c = new Clip();
        c.id = id;
        c.time = System.currentTimeMillis();
        c.file = file.getAbsolutePath();
        String name = file.getName();
        c.fileName = id + (name.contains(".") ? name.substring(name.lastIndexOf('.')) : ".ogg");
        c.language = language;
        c.seconds = seconds;
        clips.add(c);
        while (clips.size() > 500) clips.remove(0);
        save();
        return c;
    }

    public synchronized Clip find(String id) {
        for (Clip c : clips) if (c.id.equals(id)) return c;
        return null;
    }

    public synchronized Clip byMessage(long messageId) {
        for (int i = clips.size() - 1; i >= 0; i--) if (clips.get(i).messageId == messageId) return clips.get(i);
        return null;
    }

    /** The newest clip that was heard but has no reference yet, if it came in during the last 24 hours. */
    public synchronized Clip latestAwaitingReference() {
        for (int i = clips.size() - 1; i >= 0; i--) {
            Clip c = clips.get(i);
            if (System.currentTimeMillis() - c.time > REFERENCE_WINDOW_MS) return null;
            if (!c.hasReference() && !c.heard.isEmpty()) return c;
        }
        return null;
    }

    /** Scores the clip against its reference. False when the reference can't be compared (Marathi typed in Latin letters). */
    public synchronized boolean setReference(Clip c, String reference) {
        return setReference(c, reference, "sender");
    }

    public synchronized boolean setReference(Clip c, String reference, String source) {
        c.reference = reference.trim();
        c.referenceSource = source;
        c.scored = false;
        if ("mr".equals(c.language) && !ClipScore.hasDevanagari(c.reference)) {
            save();
            return false;
        }
        ClipScore s = ClipScore.score(c.reference, c.heard);
        c.refWords = s.refWords;
        c.wordEdits = s.wordEdits;
        c.refChars = s.refChars;
        c.charEdits = s.charEdits;
        c.scored = s.refWords > 0;
        save();
        return c.scored;
    }

    /** Clips heard but not yet sent to Gemini (or waiting for the network or the daily limit), oldest first. */
    public synchronized List<Clip> needingGemini() {
        List<Clip> out = new ArrayList<>();
        for (Clip c : clips) {
            if (c.heard.isEmpty() || c.hasReference()) continue;
            if (c.geminiStatus.isEmpty() || c.geminiStatus.startsWith("waiting") || c.geminiStatus.startsWith("skipped")
                    || c.geminiStatus.startsWith("error")) out.add(c);   // mr24: "skipped: no key" is retried once a key is set
        }
        return out;
    }

    /** {clips scored, word edits, reference words} over every scored clip of this language. */
    public synchronized int[] totals(String language) {
        int n = 0, edits = 0, words = 0;
        for (Clip c : clips) {
            if (!c.scored || !language.equals(c.language)) continue;
            n++;
            edits += c.wordEdits;
            words += c.refWords;
        }
        return new int[]{n, edits, words};
    }

    public synchronized void save() {
        try {
            JSONArray a = new JSONArray();
            for (Clip c : clips) a.put(c.toJson());
            File tmp = new File(dir(context), "clips.json.tmp");
            try (OutputStream out = new FileOutputStream(tmp)) {
                out.write(a.toString().getBytes(StandardCharsets.UTF_8));
            }
            tmp.renameTo(new File(dir(context), "clips.json"));
        } catch (Exception e) {
            Log.e(TAG, "save failed", e);
        }
    }

    private void load() {
        File f = new File(dir(context), "clips.json");
        if (!f.isFile()) return;
        try (InputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) f.length()];
            int off = 0;
            while (off < b.length) {
                int r = in.read(b, off, b.length - off);
                if (r < 0) break;
                off += r;
            }
            JSONArray a = new JSONArray(new String(b, 0, off, StandardCharsets.UTF_8));
            for (int i = 0; i < a.length(); i++) clips.add(Clip.fromJson(a.getJSONObject(i)));
        } catch (Exception e) {
            Log.e(TAG, "load failed", e);
        }
    }

    /** Appends a row to the private CSV and the Downloads CSV ("heard" or "checked"). */
    public void log(final String stage, final Clip c) {
        final String line;
        synchronized (this) {
            line = timeFormat.format(new Date()) + "," + c.id + "," + c.language + "," + String.format(Locale.US, "%.1f", c.seconds) + "," + stage + ","
                    + Transcript.quote(c.heard) + "," + Transcript.quote(c.reference) + "," + pct(c.wer()) + "," + pct(c.cer()) + ","
                    + (c.scored ? c.refWords : "") + "," + (c.scored ? c.wordEdits : "") + "," + Transcript.quote(c.translation) + ","
                    + Transcript.quote(c.translationOfReference) + "," + c.recogniseMs + "," + c.fileName + "," + c.referenceSource + ","
                    + Transcript.quote(c.geminiStatus) + "," + Transcript.quote(c.gemini1) + "," + Transcript.quote(c.gemini2) + "\n";
        }
        new Thread(() -> {
            try {
                File f = new File(dir(context), "clips.csv");
                boolean first = !f.isFile();
                try (OutputStream out = new FileOutputStream(f, true)) {
                    if (first) out.write(HEADER.getBytes(StandardCharsets.UTF_8));
                    out.write(line.getBytes(StandardCharsets.UTF_8));
                }
            } catch (Throwable e) {
                Log.e(TAG, "private clips CSV failed", e);
            }
            try {
                csv.append(line);
            } catch (Throwable e) {
                Log.e(TAG, "Downloads clips CSV failed", e);
            }
            new Diagnostics.Row("clip_" + stage).note(c.id + (c.scored ? " wer " + pct(c.wer()) : "")).log();
        }, "clip-log").start();
    }

    private static String pct(double v) {
        return Double.isNaN(v) ? "" : String.format(Locale.US, "%.1f", v);
    }

    /** Copies a clip into Downloads/Gappa-clips/ (best effort). */
    public void copyToDownloads(final Clip c, final String mime) {
        new Thread(() -> {
            try {
                File src = new File(c.file);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ContentResolver r = context.getContentResolver();
                    ContentValues v = new ContentValues();
                    v.put(MediaStore.MediaColumns.DISPLAY_NAME, c.fileName);
                    v.put(MediaStore.MediaColumns.MIME_TYPE, mime == null ? "audio/ogg" : mime);
                    v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Gappa-clips");
                    Uri uri = r.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                    if (uri == null) return;
                    try (InputStream in = new FileInputStream(src); OutputStream out = r.openOutputStream(uri)) {
                        copy(in, out);
                    }
                } else {
                    File d = new File(context.getExternalFilesDir(null), "Gappa-clips");
                    d.mkdirs();
                    try (InputStream in = new FileInputStream(src); OutputStream out = new FileOutputStream(new File(d, c.fileName))) {
                        copy(in, out);
                    }
                }
            } catch (Throwable e) {
                Log.e(TAG, "copy to Downloads failed", e);
            }
        }, "clip-copy").start();
    }

    public static void copy(InputStream in, OutputStream out) throws java.io.IOException {
        copy(in, out, Long.MAX_VALUE);
    }

    /** mr112 (review: shared-in audio had no size limit): the largest voice clip Gappa takes in (a long WhatsApp voice note is a few MB). */
    public static final long MAX_SHARED_BYTES = 40L * 1024 * 1024;

    public static final class TooBig extends java.io.IOException {
        public TooBig() {
            super("too big");
        }
    }

    /** Copies at most max bytes; one byte more and it stops with TooBig (the caller deletes the partial file). */
    public static void copy(InputStream in, OutputStream out, long max) throws java.io.IOException {
        if (out == null) throw new java.io.IOException("no output");
        byte[] b = new byte[64 * 1024];
        int r;
        long total = 0;
        while ((r = in.read(b)) > 0) {
            total += r;
            if (total > max) throw new TooBig();
            out.write(b, 0, r);
        }
    }
}

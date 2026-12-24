package nie.translator.rtranslator.family;

import android.content.Context;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * mr63 (owner 2026-12-12): opt-in voice sharing to improve speech recognition. Only the phone owner's own speech
 * (what they say into the main screen's mics and, since mr126, the message box mic) is kept, only in their own
 * language; voice notes from other people and calls never are.
 * Each clip is saved as files/voice/<time>.wav (16 kHz mono 16-bit) with <time>.json {lang, from, heard, clean, time}:
 * from = "translate" or "message" (the mic it came from), heard = what the offline recogniser made of it,
 * clean = Claude's cleaned source text when Claude changed something, checked = true when Claude saw it and changed
 * nothing. Messages never get clean or checked: Claude's text for a chat message has its own consent.
 * LogSender sends them (Wi-Fi, ~20 MB a day) and deletes what was sent. Off by default; switching off deletes them.
 */
public final class VoiceShare {
    public static final String PREF = "shareVoice";
    public static final String TRANSLATE = "translate", MESSAGE = "message";
    private static final long FOLDER_CAP = 60L * 1024 * 1024;
    private static final int RATE = 16000;
    private static final ExecutorService io = Executors.newSingleThreadExecutor();
    private static volatile String lastHeard = "";
    private static volatile File lastJson;

    private VoiceShare() {
    }

    public static boolean on(Context c) {
        return androidx.preference.PreferenceManager.getDefaultSharedPreferences(c.getApplicationContext()).getBoolean(PREF, false)
                && Privacy.shareLogs(c);   // voice goes with the logs choice
    }

    public static File dir(Context c) {
        return new File(c.getFilesDir(), "voice");
    }

    /** Keeps a copy of the owner's own speech with what was heard. Cheap no-op when sharing is off. */
    public static void keep(Context context, final float[] audio, final String heard, final String lang, final String from) {
        if (Practice.on() || Hide.on()) return;   // mr93; mr112: nor while Hide is on
        // mr64: owner-only. In person the other-language mic is the other person, so only clips in
        // the owner's My language are kept (both mic buttons and both Quick translate buttons).
        if (!worth(audio, heard, lang, MyLanguage.get(context)) || !on(context)) return;
        final Context c = context.getApplicationContext();
        final float[] copy = Arrays.copyOf(audio, audio.length);
        io.execute(() -> {
            try {
                File d = dir(c);
                if (!d.isDirectory() && !d.mkdirs()) return;
                trim(d);
                long t = System.currentTimeMillis();
                writeWav(new File(d, t + ".wav"), copy);
                File j = new File(d, t + ".json");
                try (FileOutputStream o = new FileOutputStream(j)) {
                    o.write(note(lang, heard, from, t, copy.length).toString().getBytes(StandardCharsets.UTF_8));
                }
                if (MESSAGE.equals(from)) return;   // Claude's text is never attached to a message's clip
                lastHeard = heard.trim();
                lastJson = j;
            } catch (Exception ignored) {
            }
        });
    }

    /** The owner's own language, at least half a second, and something was heard. */
    static boolean worth(float[] audio, String heard, String lang, String mine) {
        return lang != null && lang.toLowerCase(java.util.Locale.ROOT).startsWith(mine)
                && audio != null && audio.length >= RATE / 2 && heard != null && !heard.trim().isEmpty();
    }

    static JSONObject note(String lang, String heard, String from, long time, int samples) throws org.json.JSONException {
        return new JSONObject().put("lang", lang).put("from", from).put("heard", heard.trim()).put("clean", "").put("time", time)
                .put("seconds", samples / (double) RATE);
    }

    /** Claude's answer about a clip: the corrected text, or that nothing needed correcting (heard is then usable as is). */
    static void claudeSaid(JSONObject o, String heard, String clean) throws org.json.JSONException {
        String c = clean == null ? "" : clean.trim();
        if (c.isEmpty() || c.equals(heard.trim())) o.put("checked", true);
        else o.put("clean", c);
    }

    /** What Claude made of a line the recogniser heard (empty = nothing to correct), for the newest clip of it. */
    public static void attachClean(Context context, final String heard, final String clean) {
        if (heard == null || !on(context)) return;
        io.execute(() -> {
            File j = lastJson;
            if (j == null || !j.isFile() || !heard.trim().equals(lastHeard)) return;
            try {
                JSONObject o = new JSONObject(read(j));
                claudeSaid(o, heard, clean);
                try (FileOutputStream out = new FileOutputStream(j)) {
                    out.write(o.toString().getBytes(StandardCharsets.UTF_8));
                }
            } catch (Exception ignored) {
            }
        });
    }

    private static String read(File f) throws IOException {
        byte[] b = new byte[(int) f.length()];
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            int n = 0;
            while (n < b.length) {
                int r = in.read(b, n, b.length - n);
                if (r < 0) break;
                n += r;
            }
        }
        return new String(b, StandardCharsets.UTF_8);
    }

    /** Switching the choice off deletes what was kept. */
    public static void clear(Context c) {
        File[] f = dir(c).listFiles();
        if (f != null) for (File x : f) x.delete();
    }

    /** Oldest clips go when the folder passes its cap (sending pauses, e.g. no Wi-Fi for weeks). */
    private static void trim(File d) {
        File[] f = d.listFiles();
        if (f == null) return;
        Arrays.sort(f, (a, b) -> a.getName().compareTo(b.getName()));
        long total = 0;
        for (File x : f) total += x.length();
        for (File x : f) {
            if (total <= FOLDER_CAP) break;
            total -= x.length();
            x.delete();
        }
    }

    static void writeWav(File f, float[] pcm) throws IOException {
        int bytes = pcm.length * 2;
        ByteBuffer b = ByteBuffer.allocate(44 + bytes).order(ByteOrder.LITTLE_ENDIAN);
        b.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36 + bytes).put("WAVE".getBytes(StandardCharsets.US_ASCII));
        b.put("fmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16).putShort((short) 1).putShort((short) 1)
                .putInt(RATE).putInt(RATE * 2).putShort((short) 2).putShort((short) 16);
        b.put("data".getBytes(StandardCharsets.US_ASCII)).putInt(bytes);
        for (float v : pcm) b.putShort((short) Math.max(-32768, Math.min(32767, Math.round(v * 32767f))));
        try (FileOutputStream o = new FileOutputStream(f)) {
            o.write(b.array());
        }
    }
}

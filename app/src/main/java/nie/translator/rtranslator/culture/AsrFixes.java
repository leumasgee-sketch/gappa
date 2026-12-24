/*
 * RTranslator Marathi mr70 (owner 2026-12-12): offline fixes for
 * repeated mishearings. When Claude cleans a speech transcript, the phone logs what was heard and what
 * was meant (training opt-in only, "asr_clean" rows). The weekly run finds word groups the recogniser
 * gets wrong again and again, checks on held-out lines that fixing them helps, and publishes
 * models/asr-fixes.txt. Phones fetch it through the relay (at most daily) and fix those words in what
 * the recogniser heard before translating, also with no signal and no Claude.
 *
 * File: one fix per line, "lang<TAB>heard<TAB>fixed[<TAB>kind]" (lang mr or en; kind "speech", the default, or
 * "typed" for typing slips in messages, mr71); "#" lines are comments.
 * Only whole words are replaced, longest first. Kept in files/culture/asr-fixes.txt (not .tsv, so the
 * culture dictionary doesn't read it).
 */
package nie.translator.rtranslator.culture;

import android.content.Context;
import android.content.SharedPreferences;
import android.preference.PreferenceManager;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import nie.translator.rtranslator.tools.Diagnostics;

public final class AsrFixes {
    public static final String FILE = "culture/asr-fixes.txt";
    private static final String PREF_TIME = "asrFixesTime";
    private static final int MAX_BYTES = 256 * 1024;
    private static List<String[]> fixes;   // {lang, heard, fixed, kind}, longest heard first
    private static List<Pattern> patterns;

    private AsrFixes() {
    }

    /** Fixes known mishearings in a speech transcript. lang "mr" or "en". Never throws; returns text unchanged if no list. */
    public static String apply(Context context, String text, String lang) {
        String fixed = apply(context, text, lang, "speech");
        nie.translator.rtranslator.tools.Unsure.changed(text, fixed, false);
        String phrase = PhraseFix.apply(context, fixed, lang);   // mr123: a common phrase said nearly right
        nie.translator.rtranslator.tools.Unsure.changed(fixed, phrase, true);
        return phrase;
    }

    /** mr71: typing slips in received messages (WhatsApp), from the "typed" part of the list. */
    public static String applyTyped(Context context, String text, String lang) {
        return apply(context, text, lang, "typed");
    }

    private static String apply(Context context, String text, String lang, String kind) {
        if (text == null || text.isEmpty()) return text;
        try {
            load(context.getApplicationContext());
            String out = text;
            int n = 0;
            String l = lang == null ? "" : lang.toLowerCase(Locale.ROOT);
            for (int i = 0; i < fixes.size(); i++) {
                String[] f = fixes.get(i);
                if (!l.startsWith(f[0]) || !kind.equals(f[3])) continue;
                Matcher m = patterns.get(i).matcher(out);
                StringBuffer b = new StringBuffer();
                boolean any = false;
                while (m.find()) {
                    m.appendReplacement(b, Matcher.quoteReplacement(m.group(1) + f[2]));
                    any = true;
                    n++;
                }
                if (any) {
                    m.appendTail(b);
                    out = b.toString();
                }
            }
            if (n > 0) new Diagnostics.Row("asr_fix").note(n + " fixed (" + l + ", " + kind + ")").log();   // a count, no words
            return out;
        } catch (Throwable t) {
            return text;
        }
    }

    private static synchronized void load(Context c) {
        if (fixes != null) return;
        List<String[]> list = new ArrayList<>();
        // The relay's list (internal storage), plus your own list copied over USB to
        // Android/data/<app id>/files/culture/asr-fixes.txt (read on the next start; see docs/adapting.md).
        List<File> sources = new ArrayList<>();
        sources.add(new File(c.getFilesDir(), FILE));
        File ext = c.getExternalFilesDir(null);
        if (ext != null) sources.add(new File(ext, FILE));
        for (File f : sources) {
        if (f.isFile() && f.length() < MAX_BYTES) {
            try (FileInputStream in = new FileInputStream(f)) {
                byte[] b = new byte[(int) f.length()];
                int n = 0, k;
                while (n < b.length && (k = in.read(b, n, b.length - n)) > 0) n += k;
                for (String line : new String(b, 0, n, StandardCharsets.UTF_8).split("\n")) {
                    if (line.startsWith("#")) continue;
                    String[] p = line.split("\t");
                    if (p.length < 3) continue;
                    String lang = p[0].trim(), heard = p[1].trim(), fixed = p[2].trim(), kind = p.length > 3 ? p[3].trim() : "speech";
                    if (!(lang.equals("mr") || lang.equals("en")) || heard.isEmpty() || fixed.isEmpty() || heard.equals(fixed)) continue;
                    if (!(kind.equals("speech") || kind.equals("typed"))) continue;
                    list.add(new String[]{lang, heard, fixed, kind});
                }
            } catch (Exception ignored) {
            }
        }
        }
        list.sort((a, b) -> b[1].length() - a[1].length());
        List<Pattern> ps = new ArrayList<>();
        for (String[] x : list) ps.add(pattern(x[0], x[1]));
        fixes = list;
        patterns = ps;
    }

    /** Whole words: not inside a longer Devanagari or Latin word. Group 1 keeps the character before. */
    static Pattern pattern(String lang, String heard) {
        String word = "\\u0900-\\u097F\\u200C\\u200DA-Za-z0-9";
        int flags = "en".equals(lang) ? Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE : 0;
        return Pattern.compile("(^|[^" + word + "])" + Pattern.quote(heard) + "(?=$|[^" + word + "])", flags);
    }

    /** Fetches the newest list through the relay, at most once a day. Off the main thread. */
    public static void refresh(Context context) {
        Context c = context.getApplicationContext();
        SharedPreferences p = PreferenceManager.getDefaultSharedPreferences(c);
        if (System.currentTimeMillis() - p.getLong(PREF_TIME, 0) < 20 * 3600 * 1000L) return;
        p.edit().putLong(PREF_TIME, System.currentTimeMillis()).apply();
        try {
            String text = nie.translator.rtranslator.family.ModelDownload.relayGetPublic(c, "/v1/asr-fixes");
            if (text == null || text.length() > MAX_BYTES) return;
            File f = new File(c.getFilesDir(), FILE);
            f.getParentFile().mkdirs();
            File tmp = new File(f.getPath() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(text.getBytes(StandardCharsets.UTF_8));
            }
            if (!tmp.renameTo(f)) tmp.delete();
            synchronized (AsrFixes.class) {
                fixes = null;   // reload on next use
            }
            int lines = 0;
            for (String l : text.split("\n")) if (!l.startsWith("#") && l.contains("\t")) lines++;
            new Diagnostics.Row("asr_fixes").note("list updated: " + lines + " fixes").log();
        } catch (Exception e) {
            // no list yet (404) or offline: keep the old one
        }
    }
}

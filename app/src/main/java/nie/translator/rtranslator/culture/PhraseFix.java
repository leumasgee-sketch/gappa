/*
 * Gappa mr123: someone still learning Marathi says a common phrase nearly right, and the
 * speech model writes down some other word ("समाजला" for "समजलं"). When a short Marathi line isn't something people
 * say, but sounds nearly like one common phrase, the phrase is used instead.
 *
 * Only on phones whose language isn't Marathi: native speakers are heard well, and must never be "corrected".
 * assets/culture/phrases_mr.bin is public material only (640 common phrases from IndicVoices transcripts and AI-written Marathi
 * lessons (no personal data), plus counts of common words and word pairs in the IndicVoices transcripts), made by
 * a one-off script during private development (not in this repository); PhraseFixTest checks this code against its results.
 * Checked 12-23: 9 of 14 real practice mishearings came out right (the settings were chosen on those same 14, so
 * that's a best case); 1 of 929 short lines by native speakers changed.
 *
 * Licensed under the Apache License, Version 2.0.
 */
package nie.translator.rtranslator.culture;

import android.content.Context;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import nie.translator.rtranslator.family.MyLanguage;
import nie.translator.rtranslator.tools.Diagnostics;

public final class PhraseFix {
    public static final String ASSET = "culture/phrases_mr.bin";
    static final double MAX_DISTANCE = .18, MARGIN = 8;
    static final int MAX_WORDS = 6;

    private static PhraseFix loaded;
    private static boolean failed;

    private final double total;
    private final Map<String, Integer> index;
    private final int[] wordCount;
    private final long[] pairs;
    private final int[] pairCount;
    private final Set<String> known = new HashSet<>();
    private final List<String> phrases = new ArrayList<>();
    private final Map<String, String> display = new HashMap<>();

    /** The phrase meant, or the text unchanged. Never throws. Off the main thread the first time if possible (reads 1.8 MB). */
    public static String apply(Context c, String text, String lang) {
        if (text == null || text.isEmpty() || !"mr".equals(lang) || MyLanguage.isMarathi(c)) return text;
        try {
            PhraseFix p = get(c);
            String out = p == null ? text : p.fix(text);
            if (!out.equals(text)) new Diagnostics.Row("phrase_fix").chars(out.length()).note("used the common phrase").log();   // no words
            return out;
        } catch (Throwable t) {
            return text;
        }
    }

    /** Reads the list ahead of time (background), so the first spoken line doesn't wait for it. */
    public static void preload(Context c) {
        if (loaded != null || failed || MyLanguage.isMarathi(c)) return;
        final Context app = c.getApplicationContext();
        new Thread(() -> get(app), "phrases").start();
    }

    private static synchronized PhraseFix get(Context c) {
        if (loaded == null && !failed) {
            try (InputStream in = c.getAssets().open(ASSET)) {
                loaded = new PhraseFix(in);
            } catch (Exception e) {
                failed = true;
                new Diagnostics.Row("phrase_fix").note("list not read: " + e.getClass().getSimpleName()).log();
            }
        }
        return loaded;
    }

    PhraseFix(InputStream raw) throws IOException {
        DataInputStream in = new DataInputStream(new BufferedInputStream(raw, 1 << 16));
        if (in.readInt() != 1) throw new IOException("unknown version");
        total = in.readInt();
        int words = in.readInt(), pairN = in.readInt(), phraseN = in.readInt();
        index = new HashMap<>(words * 2);
        wordCount = new int[words];
        for (int i = 0; i < words; i++) {
            index.put(string(in), i);
            wordCount[i] = in.readInt();
        }
        pairs = new long[pairN];
        pairCount = new int[pairN];
        for (int i = 0; i < pairN; i++) {
            pairs[i] = in.readLong();
            pairCount[i] = in.readInt();
        }
        for (int i = 0; i < phraseN; i++) {
            String p = string(in), shown = string(in);
            known.add(p);
            if (!shown.isEmpty()) display.put(p, shown);
            if (in.readBoolean()) phrases.add(p);
        }
    }

    private static String string(DataInputStream in) throws IOException {
        byte[] b = new byte[in.readUnsignedShort()];
        in.readFully(b);
        return new String(b, StandardCharsets.UTF_8);
    }

    /** The words only: no punctuation, no nukta or joiners. */
    static String[] words(String s) {
        String t = Normalizer.normalize(s, Normalizer.Form.NFC).toLowerCase(Locale.ROOT)
                .replace("\u200d", "").replace("\u200c", "").replace("\u093c", "");
        t = t.replaceAll("[^\\p{L}\\p{N}_\u0900-\u0963\u0966-\u097F ]+", " ").trim();
        return t.isEmpty() ? new String[0] : t.split(" +");
    }

    String fix(String text) {
        String p = phraseFor(text);
        if (p == null) return text;
        String shown = display.get(p);
        if (shown != null) return shown;
        String t = text.trim();
        char end = t.charAt(t.length() - 1);
        return end == '?' || end == '.' || end == '!' || end == '।' ? p + end : p;
    }

    /** The common phrase this short line was meant to be, or null. */
    String phraseFor(String text) {
        String[] w = words(text);
        if (w.length == 0 || w.length > MAX_WORDS) return null;
        String h = String.join(" ", w);
        if (known.contains(h)) return null;
        String best = null;
        double bestD = Double.MAX_VALUE;
        for (String p : phrases) {
            if (Math.abs(p.length() - h.length()) > 4) continue;
            double d = distance(h, p);
            if (d < bestD || (d == bestD && p.compareTo(best) < 0)) {
                bestD = d;
                best = p;
            }
        }
        if (best == null || bestD > MAX_DISTANCE) return null;
        return likely(best.split(" ")) - likely(w) > MARGIN ? best : null;
    }

    // ------------------------------------------------------------ how usual a line is (log, from word and pair counts)

    private int id(String w) {
        Integer i = index.get(w);
        return i == null ? -1 : i;
    }

    private double word(int i) {
        return Math.log((i < 0 ? .1 : wordCount[i]) / total);
    }

    private double likely(String[] w) {
        int a = id(w[0]);
        double s = word(a);
        for (int i = 1; i < w.length; i++) {
            int b = id(w[i]);
            int n = 0;
            if (a >= 0 && b >= 0) {
                int k = Arrays.binarySearch(pairs, ((long) a << 20) | b);
                if (k >= 0) n = pairCount[k];
            }
            s += Math.log((n + 20 * Math.exp(word(b))) / ((a < 0 ? 0 : wordCount[a]) + 20));
            a = b;
        }
        return s;
    }

    // ------------------------------------------------------------ how alike two lines sound

    /** Letters an English speaker easily mixes up. */
    private static final String[] ALIKE = {"कखगघ", "चछजझ", "टठतथ", "डढदध", "पफबभ", "नण", "लळ", "शषस", "िी", "ुूोौॉ", "ेै"};
    private static final String SIGNS = "ािीुूेैोौंॉ्";
    private static final Map<Character, Integer> GROUP = new HashMap<>();

    static {
        for (int g = 0; g < ALIKE.length; g++) for (char c : ALIKE[g].toCharArray()) GROUP.put(c, g);
    }

    private static double swap(char a, char b) {
        if (a == b) return 0;
        Integer x = GROUP.get(a), y = GROUP.get(b);
        if (x != null && x.equals(y)) return .25;
        return SIGNS.indexOf(a) >= 0 && SIGNS.indexOf(b) >= 0 ? .5 : 1;
    }

    private static double extra(char c) {
        return "ां्े".indexOf(c) >= 0 ? .3 : "िीुूोौ ".indexOf(c) >= 0 ? .5 : 1;
    }

    static double distance(String a, String b) {
        double[] p = new double[b.length() + 1];
        for (int j = 0; j < b.length(); j++) p[j + 1] = p[j] + extra(b.charAt(j));
        for (int i = 0; i < a.length(); i++) {
            double[] q = new double[p.length];
            char x = a.charAt(i);
            q[0] = p[0] + extra(x);
            for (int j = 0; j < b.length(); j++) {
                char y = b.charAt(j);
                q[j + 1] = Math.min(p[j] + swap(x, y), Math.min(p[j + 1] + extra(x), q[j] + extra(y)));
            }
            p = q;
        }
        return p[b.length()] / Math.max(a.length(), b.length());
    }
}

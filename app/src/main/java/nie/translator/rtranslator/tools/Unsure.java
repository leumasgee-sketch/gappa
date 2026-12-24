/*
 * Gappa mr123: the Marathi speech model knows how sure it was of each word. Words it was
 * less than half sure of are mostly wrong (64 % on clean test clips, 72 % with room echo), so they get an underline wherever the heard line
 * shows: the message box after dictating, and the original line on the Translate screen. Nothing else changes, and the
 * marks are never sent or saved: the last few heard lines stay in memory only.
 *
 * Licensed under the Apache License, Version 2.0.
 */
package nie.translator.rtranslator.tools;

import android.os.Build;
import android.text.Editable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.TextWatcher;
import android.text.style.CharacterStyle;
import android.text.style.UpdateAppearance;
import android.widget.EditText;

import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class Unsure {
    /** Below this the word is marked. See above. */
    public static final float SURE = .5f;
    private static final int KEEP = 40;
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{M}\\p{N}\\u200C\\u200D]+");

    private static final Map<String, boolean[]> LINES = new LinkedHashMap<String, boolean[]>(16, .75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, boolean[]> e) {
            return size() > KEEP;
        }
    };

    private Unsure() {
    }

    /** A line as heard, and how sure the model was of each of its words (split at spaces). */
    public static synchronized void heard(String text, float[] sure) {
        String[] w = split(text);
        if (sure == null || w.length != sure.length) return;
        boolean[] f = new boolean[w.length];
        boolean any = false;
        for (int i = 0; i < f.length; i++) any |= f[i] = sure[i] < SURE;
        if (any) LINES.put(key(w), f);
        else LINES.remove(key(w));   // heard again, clearly this time
    }

    /**
     * The line was changed after it was heard (known mishearing, common phrase). The marks move along; with guess, the
     * words that weren't heard as such are marked too, because the phrase is the app's guess.
     */
    public static synchronized void changed(String from, String to, boolean guess) {
        if (from == null || to == null || from.equals(to)) return;
        String[] a = split(from), b = split(to);
        boolean[] f = LINES.get(key(a));
        if (f == null && !guess) return;
        Set<String> had = new HashSet<>(Arrays.asList(a)), bad = new HashSet<>();
        if (f != null) for (int i = 0; i < a.length; i++) if (f[i]) bad.add(a[i]);
        boolean[] g = new boolean[b.length];
        boolean any = false;
        for (int i = 0; i < b.length; i++) any |= g[i] = bad.contains(b[i]) || (guess && !had.contains(b[i]));
        if (any) LINES.put(key(b), g);
    }

    static synchronized boolean[] flags(String text) {
        return text == null || text.isEmpty() ? null : LINES.get(key(split(text)));
    }

    public static int count(String text) {
        boolean[] f = flags(text);
        int n = 0;
        if (f != null) for (boolean x : f) if (x) n++;
        return n;
    }

    /** The text with its unsure words underlined; the same text when there are none. */
    public static CharSequence mark(String text) {
        boolean[] f = flags(text);
        if (f == null) return text;
        SpannableString s = new SpannableString(text);
        Matcher m = WORD.matcher(text);
        for (int i = 0; m.find() && i < f.length; i++) if (f[i]) s.setSpan(new Line(), m.start(), m.end(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return s;
    }

    /** The box's text with the spoken words added (joined), keeping the box's underlines and adding the new ones. */
    static CharSequence join(Editable box, String joined, String spoken) {
        SpannableString s = new SpannableString(joined);
        int lead = 0;
        while (lead < box.length() && Character.isWhitespace(box.charAt(lead))) lead++;   // joined is trimmed
        for (Line l : box.getSpans(0, box.length(), Line.class)) {
            int a = box.getSpanStart(l) - lead, b = box.getSpanEnd(l) - lead;
            if (a >= 0 && b > a && b <= joined.length()) s.setSpan(new Line(), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        CharSequence m = mark(spoken);
        int at = joined.length() - spoken.length();
        if (m instanceof Spanned && at >= 0)
            for (Line l : ((Spanned) m).getSpans(0, m.length(), Line.class))
                s.setSpan(new Line(), at + ((Spanned) m).getSpanStart(l), at + ((Spanned) m).getSpanEnd(l), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return s;
    }

    /** In an editable box, a word loses its underline as soon as it is edited. */
    public static void clearOnEdit(final EditText box) {
        box.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
                if (!(s instanceof Editable)) return;
                Editable e = (Editable) s;
                for (Line l : e.getSpans(start, start + count, Line.class))
                    if (touches(e.getSpanStart(l), e.getSpanEnd(l), start, count)) e.removeSpan(l);
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });
    }

    /** Pure, for tests: does a change at start (count letters replaced) reach into the word from a to b? */
    static boolean touches(int a, int b, int start, int count) {
        return count == 0 ? start > a && start < b : start < b && start + count > a;
    }

    private static String[] split(String text) {
        java.util.List<String> w = new java.util.ArrayList<>();
        Matcher m = WORD.matcher(text == null ? "" : text);
        while (m.find()) w.add(m.group());
        return w.toArray(new String[0]);
    }

    private static String key(String[] w) {
        return String.join(" ", w);
    }

    /** A thick underline, so it shows at any text size and doesn't look like a link or a spelling mark. */
    private static final class Line extends CharacterStyle implements UpdateAppearance {
        @Override
        public void updateDrawState(TextPaint p) {
            if (Build.VERSION.SDK_INT >= 29) {
                p.underlineColor = nie.translator.rtranslator.cloud.Router.UNSURE_COLOR;
                p.underlineThickness = Math.max(3f, p.getTextSize() / 9f);
            } else {
                p.setUnderlineText(true);
            }
        }
    }
}

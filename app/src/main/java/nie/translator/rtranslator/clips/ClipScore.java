package nie.translator.rtranslator.clips;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * mr21: how close the recogniser's words are to what the speaker says they said. Word error rate
 * (WER) and character error rate (CER) after removing punctuation, joiners and case, with Marathi
 * digits as ASCII digits. Both are edits / words (or letters) of the reference, in percent.
 */
public final class ClipScore {
    public final int refWords, wordEdits, refChars, charEdits;

    private ClipScore(int refWords, int wordEdits, int refChars, int charEdits) {
        this.refWords = refWords;
        this.wordEdits = wordEdits;
        this.refChars = refChars;
        this.charEdits = charEdits;
    }

    public double wer() {
        return refWords == 0 ? Double.NaN : 100.0 * wordEdits / refWords;
    }

    public double cer() {
        return refChars == 0 ? Double.NaN : 100.0 * charEdits / refChars;
    }

    public static ClipScore score(String reference, String heard) {
        List<String> r = words(reference), h = words(heard);
        int[] rc = codePoints(concat(r)), hc = codePoints(concat(h));
        return new ClipScore(r.size(), edits(r, h), rc.length, edits(rc, hc));
    }

    public static String normalise(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); ) {
            int c = s.codePointAt(i);
            i += Character.charCount(c);
            if (c == 0x200C || c == 0x200D || c == 0xFEFF) continue;
            if (c >= 0x0966 && c <= 0x096F) c = '0' + (c - 0x0966);
            if (c == 0x0964 || c == 0x0965) c = ' ';
            int t = Character.getType(c);
            boolean keep = Character.isLetterOrDigit(c) || t == Character.NON_SPACING_MARK || t == Character.COMBINING_SPACING_MARK || t == Character.ENCLOSING_MARK;
            b.appendCodePoint(keep ? c : ' ');
        }
        return b.toString().toLowerCase(Locale.ROOT).trim().replaceAll("\\s+", " ");
    }

    public static List<String> words(String s) {
        List<String> out = new ArrayList<>();
        for (String w : normalise(s).split(" ")) if (!w.isEmpty()) out.add(w);
        return out;
    }

    /** True when the text has Devanagari letters (a Marathi reference typed in Latin letters can't be compared). */
    public static boolean hasDevanagari(String s) {
        if (s == null) return false;
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) >= 0x0900 && s.charAt(i) <= 0x097F) return true;
        return false;
    }

    private static String concat(List<String> words) {
        StringBuilder b = new StringBuilder();
        for (String w : words) b.append(w);
        return b.toString();
    }

    private static int[] codePoints(String s) {
        return s.codePoints().toArray();
    }

    private static int edits(List<String> a, List<String> b) {
        int[] prev = new int[b.size() + 1], cur = new int[b.size() + 1];
        for (int j = 0; j <= b.size(); j++) prev[j] = j;
        for (int i = 1; i <= a.size(); i++) {
            cur[0] = i;
            for (int j = 1; j <= b.size(); j++) {
                int sub = prev[j - 1] + (a.get(i - 1).equals(b.get(j - 1)) ? 0 : 1);
                cur[j] = Math.min(sub, Math.min(prev[j] + 1, cur[j - 1] + 1));
            }
            int[] t = prev; prev = cur; cur = t;
        }
        return prev[b.size()];
    }

    private static int edits(int[] a, int[] b) {
        int[] prev = new int[b.length + 1], cur = new int[b.length + 1];
        for (int j = 0; j <= b.length; j++) prev[j] = j;
        for (int i = 1; i <= a.length; i++) {
            cur[0] = i;
            for (int j = 1; j <= b.length; j++) {
                int sub = prev[j - 1] + (a[i - 1] == b[j - 1] ? 0 : 1);
                cur[j] = Math.min(sub, Math.min(prev[j] + 1, cur[j - 1] + 1));
            }
            int[] t = prev; prev = cur; cur = t;
        }
        return prev[b.length];
    }
}

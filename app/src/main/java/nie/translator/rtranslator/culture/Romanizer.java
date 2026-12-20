/*
 * RTranslator Marathi (mr19): Marathi in English letters, as a pronunciation help.
 *
 * A simple, readable scheme for English speakers (not ISO 15919): aa, ee, oo for long vowels,
 * ch, sh, zh, dny; the inherent "a" is dropped at the end of a word and in the middle where
 * Marathi drops it (vowel-consonant_consonant-vowel). Example: तुम्ही कसे आहात -> tumhi kase aahaat.
 *
 * Licensed under the Apache License, Version 2.0.
 */

package nie.translator.rtranslator.culture;

import java.util.HashMap;
import java.util.Map;

public final class Romanizer {
    private static final Map<Character, String> CONS = new HashMap<>();
    private static final Map<Character, String> VOWELS = new HashMap<>();
    private static final Map<Character, String> SIGNS = new HashMap<>();
    private static final char VIRAMA = '्';

    static {
        String[][] c = {{"क", "k"}, {"ख", "kh"}, {"ग", "g"}, {"घ", "gh"}, {"ङ", "n"}, {"च", "ch"}, {"छ", "chh"}, {"ज", "j"}, {"झ", "zh"},
                {"ञ", "n"}, {"ट", "t"}, {"ठ", "th"}, {"ड", "d"}, {"ढ", "dh"}, {"ण", "n"}, {"त", "t"}, {"थ", "th"}, {"द", "d"}, {"ध", "dh"},
                {"न", "n"}, {"प", "p"}, {"फ", "ph"}, {"ब", "b"}, {"भ", "bh"}, {"म", "m"}, {"य", "y"}, {"र", "r"}, {"ल", "l"}, {"व", "v"},
                {"श", "sh"}, {"ष", "sh"}, {"स", "s"}, {"ह", "h"}, {"ळ", "l"}, {"ऱ", "r"}};
        for (String[] p : c) CONS.put(p[0].charAt(0), p[1]);
        String[][] v = {{"अ", "a"}, {"आ", "aa"}, {"इ", "i"}, {"ई", "ee"}, {"उ", "u"}, {"ऊ", "oo"}, {"ऋ", "ru"}, {"ए", "e"}, {"ऐ", "ai"},
                {"ओ", "o"}, {"औ", "au"}, {"ऑ", "o"}, {"ॲ", "ae"}, {"ऍ", "ae"}};
        for (String[] p : v) VOWELS.put(p[0].charAt(0), p[1]);
        String[][] s = {{"ा", "aa"}, {"ि", "i"}, {"ी", "ee"}, {"ु", "u"}, {"ू", "oo"}, {"ृ", "ru"}, {"े", "e"}, {"ै", "ai"}, {"ो", "o"},
                {"ौ", "au"}, {"ॉ", "o"}, {"ॅ", "ae"}};
        for (String[] p : s) SIGNS.put(p[0].charAt(0), p[1]);
    }

    private Romanizer() {
    }

    /** True when the text contains Devanagari letters. */
    public static boolean hasDevanagari(String text) {
        if (text == null) return false;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch >= 'ऀ' && ch <= 'ॿ' && ch != '।' && ch != '॥') return true;
        }
        return false;
    }

    public static String romanize(String text) {
        if (text == null) return "";
        StringBuilder out = new StringBuilder();
        int i = 0, n = text.length();
        while (i < n) {
            char ch = text.charAt(i);
            if (ch >= 'ऀ' && ch <= 'ॿ' && ch != '।' && ch != '॥') {
                int s = i;
                while (i < n && ((text.charAt(i) >= 'ऀ' && text.charAt(i) <= 'ॿ' && text.charAt(i) != '।' && text.charAt(i) != '॥')
                        || text.charAt(i) == '‌' || text.charAt(i) == '‍')) i++;
                out.append(word(text.substring(s, i)));
            } else {
                if (ch == '।' || ch == '॥') out.append('.');
                else out.append(ch);
                i++;
            }
        }
        return out.toString();
    }

    /** One Devanagari word. Builds syllables, then drops the inherent vowel where Marathi does. */
    static String word(String w) {
        // units: consonant (with inherent a unless followed by a sign/virama), vowel letter, sign
        java.util.List<String> parts = new java.util.ArrayList<>();
        java.util.List<Boolean> inherent = new java.util.ArrayList<>();   // part is a consonant carrying inherent 'a'
        int n = w.length();
        for (int i = 0; i < n; i++) {
            char ch = w.charAt(i);
            if (ch == '‌' || ch == '‍' || ch == '़') continue;
            String cons = CONS.get(ch);
            if (cons != null) {
                // ज्ञ = dny, क्ष = ksh
                if (ch == 'ज' && i + 2 < n && w.charAt(i + 1) == VIRAMA && w.charAt(i + 2) == 'ञ') {
                    cons = "dny";
                    i += 2;
                }
                char next = i + 1 < n ? w.charAt(i + 1) : 0;
                if (next == '़') next = i + 2 < n ? w.charAt(i + 2) : 0;
                if (next == VIRAMA) {
                    parts.add(cons);
                    inherent.add(false);
                    i++;
                } else if (SIGNS.containsKey(next)) {
                    parts.add(cons + SIGNS.get(next));
                    inherent.add(false);
                    i++;
                } else {
                    parts.add(cons);
                    inherent.add(true);
                }
                continue;
            }
            String v = VOWELS.get(ch);
            if (v != null) {
                parts.add(v);
                inherent.add(false);
                continue;
            }
            String sign = SIGNS.get(ch);
            if (sign != null) {
                parts.add(sign);
                inherent.add(false);
                continue;
            }
            if (ch == 'ं' || ch == 'ँ') {   // anusvara
                char after = i + 1 < n ? w.charAt(i + 1) : 0;
                String m = (after == 'प' || after == 'फ' || after == 'ब' || after == 'भ' || after == 'म') ? "m" : "n";
                if (i == n - 1) m = "";   // final anusvara (झालं, केलं) is a nasal vowel: just "a"
                // anusvara closes the previous syllable: its inherent a is kept
                if (!inherent.isEmpty() && inherent.get(inherent.size() - 1)) {
                    parts.set(parts.size() - 1, parts.get(parts.size() - 1) + "a");
                    inherent.set(inherent.size() - 1, false);
                }
                parts.add(m);
                inherent.add(false);
                continue;
            }
            if (ch == 'ः') {
                parts.add("h");
                inherent.add(false);
                continue;
            }
            if (ch >= '०' && ch <= '९') {
                parts.add(String.valueOf((char) ('0' + (ch - '०'))));
                inherent.add(false);
                continue;
            }
            if (ch == 'ॐ') {
                parts.add("om");
                inherent.add(false);
            }
        }
        // schwa deletion: drop the inherent a at the end of the word, and in V C_a C V patterns
        int m = parts.size();
        boolean[] keep = new boolean[m];
        for (int k = 0; k < m; k++) keep[k] = inherent.get(k);
        if (m > 1 && keep[m - 1]) keep[m - 1] = false;
        for (int k = 1; k < m - 1; k++) {
            if (!keep[k]) continue;
            boolean prevVowel = endsWithVowel(parts.get(k - 1)) || keep[k - 1];
            boolean nextHasVowel = inherent.get(k + 1) || endsWithVowel(parts.get(k + 1));
            boolean nextIsCons = startsWithConsonant(parts.get(k + 1));
            boolean nextIsCluster = !inherent.get(k + 1) && !endsWithVowel(parts.get(k + 1)) && k + 2 < m;
            if (prevVowel && nextIsCons && (nextHasVowel || nextIsCluster) && (k + 1 < m - 1 || !inherent.get(k + 1))) {
                keep[k] = false;
            }
        }
        StringBuilder b = new StringBuilder();
        for (int k = 0; k < m; k++) {
            b.append(parts.get(k));
            if (keep[k]) b.append('a');
        }
        // easier to read: final long vowels written short (kasa, tumhi, ganpati)
        String r = b.toString();
        if (r.length() > 3) {
            if (r.endsWith("aa")) r = r.substring(0, r.length() - 1);
            else if (r.endsWith("ee")) r = r.substring(0, r.length() - 2) + "i";
            else if (r.endsWith("oo")) r = r.substring(0, r.length() - 2) + "u";
        }
        return r;
    }

    private static boolean endsWithVowel(String s) {
        if (s.isEmpty()) return false;
        char c = s.charAt(s.length() - 1);
        return c == 'a' || c == 'e' || c == 'i' || c == 'o' || c == 'u';
    }

    private static boolean startsWithConsonant(String s) {
        if (s.isEmpty()) return false;
        char c = s.charAt(0);
        return !(c == 'a' || c == 'e' || c == 'i' || c == 'o' || c == 'u') && Character.isLetter(c);
    }
}

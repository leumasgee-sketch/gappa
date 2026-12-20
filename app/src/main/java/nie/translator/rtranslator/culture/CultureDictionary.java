/*
 * RTranslator Marathi (mr19): offline culture dictionary.
 *
 * A dictionary-style reference (not source material) of India and Maharashtra places, festivals,
 * food, customs, kinship terms, polite forms, offices and land records, calendar words, number
 * words, idioms and slang, plus an optional private family section. One entry per line in a
 * tab-separated file (see assets/culture/dictionary.tsv for the columns). Files are read in this
 * order and later ones add to earlier ones:
 *   1. assets/culture/dictionary.tsv   (in the APK, in git)
 *   2. assets/culture/family.tsv       (optional: your own names list, not in git; see docs/adapting.md)
 *   3. <app files>/culture/*.tsv       (updates and the personal vocabulary the app learns)
 *   4. Android/data/<app>/files/culture/*.tsv  (drop-in updates copied over USB / adb)
 *
 * Matching: Marathi forms match whole words, also with the usual case endings (नाशिकला,
 * पुण्याहून, काकांना). English forms match whole words, case-insensitive. "Misheard" forms are
 * known dictation errors of a term; they produce a "did you mean" option instead of a note.
 * A sound-alike key (aspirates, retroflex/dental, vowel length and sibilants merged) finds
 * near-misses of names and places.
 *
 * Licensed under the Apache License, Version 2.0.
 */

package nie.translator.rtranslator.culture;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class CultureDictionary {

    public static class Entry {
        public final String category;
        public final String[] marathi;
        public final String[] english;
        public final String note;
        public final String noteMarathi;
        public final String plain;
        public final String plainLanguage;
        public final String[] misheard;
        public final boolean quiet;
        public final String source;   // file name, for diagnostics

        Entry(String[] c, String source) {
            category = c[0].trim();
            marathi = split(c[1]);
            english = split(c[2]);
            note = c[3].trim();
            noteMarathi = c[4].trim();
            plain = c[5].trim();
            plainLanguage = c[6].trim();
            misheard = split(c[7]);
            quiet = c[8].contains("q");
            this.source = source;
        }

        public String mainMarathi() {
            return marathi.length > 0 ? marathi[0] : "";
        }

        public String mainEnglish() {
            return english.length > 0 ? english[0] : "";
        }

        public boolean isPersonal() {
            return category.startsWith("family") || category.equals("personal");
        }

        private static String[] split(String s) {
            s = s.trim();
            if (s.isEmpty()) return new String[0];
            ArrayList<String> out = new ArrayList<>();
            for (String p : s.split("\\|")) {
                p = p.trim();
                if (!p.isEmpty()) out.add(p);
            }
            return out.toArray(new String[0]);
        }
    }

    /** A dictionary hit in a text. */
    public static class Hit {
        public final Entry entry;
        public final String form;       // the dictionary form that matched
        public final int start, end;    // character range in the text
        public final String matched;    // the text as it appears
        public final boolean misheard;  // matched a known dictation error of the entry
        public final boolean soundAlike;// matched only by the sound-alike key

        Hit(Entry entry, String form, int start, int end, String matched, boolean misheard, boolean soundAlike) {
            this.entry = entry;
            this.form = form;
            this.start = start;
            this.end = end;
            this.matched = matched;
            this.misheard = misheard;
            this.soundAlike = soundAlike;
        }
    }

    // Marathi postpositions and case endings that may follow a dictionary form inside one word.
    private static final String[] SUFFIXES = {"", "ला", "ना", "ने", "नी", "चा", "ची", "चे", "च्या", "त", "मध्ये", "मधे", "मधी",
            "हून", "ून", "कडे", "कडं", "कडून", "पर्यंत", "पासून", "साठी", "वर", "वरती", "वरून", "ही", "च", "चं", "सुद्धा",
            "बद्दल", "शी", "सोबत", "बरोबर", "मुळे", "मुळं", "नं", "लाच", "तच", "चीच", "चाच", "चेच", "तून", "पेक्षा", "जवळ",
            "कडेच", "ंना", "ंचा", "ंची", "ंचे", "ंच्या", "ंनी", "ंसाठी", "ंकडे", "ंशी", "ं"};
    private static final Set<String> SUFFIX_SET = new HashSet<>();

    static {
        Collections.addAll(SUFFIX_SET, SUFFIXES);
    }

    private final List<Entry> entries = new ArrayList<>();
    // first Marathi word of a form -> forms starting with it
    private final Map<String, List<Object[]>> marathiIndex = new HashMap<>();
    private final Map<String, List<Object[]>> misheardIndex = new HashMap<>();
    private final Map<String, List<Object[]>> soundIndex = new HashMap<>();
    private final List<Object[]> englishForms = new ArrayList<>();   // {Pattern, Entry, form}
    private final List<String> loadedFiles = new ArrayList<>();
    private Set<String> commonWords = Collections.emptySet();

    /** Ordinary Marathi words (one per line): never taken for a misheard name. */
    public void loadCommonWords(InputStream in) throws IOException {
        Set<String> s = new HashSet<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.isEmpty() || line.startsWith("#")) continue;
                s.add(normalizeMarathi(line.trim()));
            }
        }
        commonWords = s;
        loadedFiles.add("common words (" + s.size() + ")");
    }

    private Set<String> commonEnglish = Collections.emptySet();

    /** Ordinary English words: an English form made only of these gives no note ("room", "we"). */
    public void loadCommonEnglish(InputStream in) throws IOException {
        Set<String> s = new HashSet<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.isEmpty() || line.startsWith("#")) continue;
                s.add(line.trim().toLowerCase(Locale.US));
            }
        }
        commonEnglish = s;
        loadedFiles.add("common English words (" + s.size() + ")");
    }

    /** True when every word of an English form is an ordinary English word. */
    public boolean isPlainEnglish(String form) {
        if (commonEnglish.isEmpty()) return false;
        for (String w : form.toLowerCase(Locale.US).split("[^a-z']+")) {
            if (!w.isEmpty() && !commonEnglish.contains(w)) return false;
        }
        return true;
    }

    public boolean isCommonWord(String w) {
        return commonWords.contains(normalizeMarathi(w));
    }

    public int size() {
        return entries.size();
    }

    public List<Entry> getEntries() {
        return entries;
    }

    public List<String> getLoadedFiles() {
        return loadedFiles;
    }

    /** Reads one TSV file. Lines starting with # are comments. Returns the number of entries read. */
    public int load(InputStream in, String name) throws IOException {
        int n = 0;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.isEmpty() || line.startsWith("#") || line.startsWith("﻿#")) continue;
                String[] c = line.split("\t", -1);
                if (c.length < 4) continue;
                String[] full = new String[9];
                for (int i = 0; i < 9; i++) full[i] = i < c.length ? c[i] : "";
                add(new Entry(full, name));
                n++;
            }
        }
        loadedFiles.add(name + " (" + n + ")");
        return n;
    }

    public synchronized void add(Entry e) {
        entries.add(e);
        for (String f : e.marathi) {
            String nf = normalizeMarathi(f);
            String[] words = nf.split(" ");
            if (words.length == 0 || words[0].isEmpty()) continue;
            put(marathiIndex, words[0], new Object[]{words, e, f});
            if (e.isPersonal() || e.category.equals("place")) {
                String key = soundKey(nf);
                if (key.length() >= 3) put(soundIndex, key, new Object[]{words, e, f});
            }
        }
        for (String f : e.misheard) {
            String nf = normalizeMarathi(f);
            String[] words = nf.split(" ");
            if (words.length == 0 || words[0].isEmpty()) continue;
            put(misheardIndex, words[0], new Object[]{words, e, f});
        }
        for (String f : e.english) {
            if (f.length() < 2) continue;
            String quoted = Pattern.quote(f.toLowerCase(Locale.US));
            Pattern p = Pattern.compile("(?<![\\p{L}\\p{N}])" + quoted + "(?:s|es|'s)?(?![\\p{L}\\p{N}])", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
            englishForms.add(new Object[]{p, e, f});
        }
    }

    private static void put(Map<String, List<Object[]>> index, String key, Object[] value) {
        List<Object[]> list = index.get(key);
        if (list == null) {
            list = new ArrayList<>();
            index.put(key, list);
        }
        list.add(value);
    }

    // ---------------------------------------------------------------- normalisation and tokens

    /** Removes zero-width joiners and nukta, unifies candrabindu and Devanagari digits. */
    public static String normalizeMarathi(String s) {
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '‌' || ch == '‍' || ch == '़') continue;
            if (ch == 'ँ') ch = 'ं';
            b.append(ch);
        }
        return b.toString().trim().replaceAll("\\s+", " ");
    }

    /** Word tokens of a text with their character ranges: {start, end} pairs. */
    static List<int[]> tokens(String text) {
        List<int[]> out = new ArrayList<>();
        int i = 0, n = text.length();
        while (i < n) {
            while (i < n && !isWordChar(text.charAt(i))) i++;
            int s = i;
            while (i < n && isWordChar(text.charAt(i))) i++;
            if (i > s) out.add(new int[]{s, i});
        }
        return out;
    }

    static boolean isWordChar(char ch) {
        return Character.isLetterOrDigit(ch) || (ch >= 'ऀ' && ch <= 'ॿ' && ch != '।' && ch != '॥') || ch == '‌' || ch == '‍' || ch == '\'' || ch == '/';
    }

    /** True when word equals form or is form plus a case ending (also the oblique -्या stem). */
    static boolean wordMatches(String word, String form, boolean lastWord) {
        if (word.equals(form)) return true;
        if (!lastWord) return false;
        if (word.startsWith(form) && SUFFIX_SET.contains(word.substring(form.length()))) return true;
        // oblique stem: पुणे -> पुण्या-, -ा -> -्या, -ं (plural oblique) handled by suffixes
        if (form.length() > 1) {
            char last = form.charAt(form.length() - 1);
            if (last == 'े' || last == 'ा' || last == 'ं') {
                String stem = form.substring(0, form.length() - 1) + "्या";
                if (word.startsWith(stem) && SUFFIX_SET.contains(word.substring(stem.length())) && word.length() > stem.length()) return true;
            }
            // vowel-final names take ने/ला directly; consonant-final also ा+suffix (नाशिकाला is rare)
        }
        return false;
    }

    // ---------------------------------------------------------------- lookups

    /** Dictionary terms in a Marathi text (longest match first, no overlaps). */
    public List<Hit> findMarathi(String text) {
        return findMarathi(text, marathiIndex, false);
    }

    /** Known dictation errors in a Marathi text ("did you mean"). */
    public List<Hit> findMisheard(String text) {
        return findMarathi(text, misheardIndex, true);
    }

    private synchronized List<Hit> findMarathi(String text, Map<String, List<Object[]>> index, boolean misheard) {
        List<Hit> hits = new ArrayList<>();
        List<int[]> toks = tokens(text);
        String[] words = new String[toks.size()];
        for (int i = 0; i < words.length; i++) words[i] = normalizeMarathi(text.substring(toks.get(i)[0], toks.get(i)[1]));
        int i = 0;
        while (i < words.length) {
            Object[] best = null;
            int bestLen = 0;
            // candidates are indexed by first word; the first word may itself carry a suffix only when single-word
            for (Map.Entry<String, List<Object[]>> cand : candidates(index, words[i])) {
                for (Object[] f : cand.getValue()) {
                    String[] fw = (String[]) f[0];
                    if (i + fw.length > words.length) continue;
                    boolean ok = true;
                    for (int k = 0; k < fw.length && ok; k++) {
                        ok = wordMatches(words[i + k], fw[k], k == fw.length - 1);
                    }
                    if (ok && fw.length > bestLen) {
                        best = f;
                        bestLen = fw.length;
                    }
                }
            }
            if (best != null) {
                int s = toks.get(i)[0], e = toks.get(i + bestLen - 1)[1];
                hits.add(new Hit((Entry) best[1], (String) best[2], s, e, text.substring(s, e), misheard, false));
                i += bestLen;
            } else {
                i++;
            }
        }
        return hits;
    }

    private static List<Map.Entry<String, List<Object[]>>> candidates(Map<String, List<Object[]>> index, String word) {
        List<Map.Entry<String, List<Object[]>>> out = new ArrayList<>();
        // exact first word, or a prefix of the word (single-word forms with a case ending)
        for (int len = word.length(); len >= 1; len--) {
            String key = word.substring(0, len);
            List<Object[]> l = index.get(key);
            if (l != null) out.add(new java.util.AbstractMap.SimpleEntry<>(key, l));
            if (word.length() - len > 8) break;   // endings are short
        }
        // oblique stems: पुण्याला -> पुणे / पुणा
        int y = word.indexOf("्या");
        if (y > 0) {
            for (String end : new String[]{"े", "ा"}) {
                String key = word.substring(0, y) + end;
                List<Object[]> l = index.get(key);
                if (l != null) out.add(new java.util.AbstractMap.SimpleEntry<>(key, l));
            }
        }
        return out;
    }

    /** Dictionary terms in an English text. */
    public synchronized List<Hit> findEnglish(String text) {
        List<Hit> hits = new ArrayList<>();
        boolean[] used = new boolean[text.length()];
        // longest forms first so "brother-in-law" beats "brother"
        List<Object[]> sorted = new ArrayList<>(englishForms);
        Collections.sort(sorted, (a, b) -> ((String) b[2]).length() - ((String) a[2]).length());
        for (Object[] f : sorted) {
            Matcher m = ((Pattern) f[0]).matcher(text);
            while (m.find()) {
                boolean free = true;
                for (int k = m.start(); k < m.end() && free; k++) free = !used[k];
                if (!free) continue;
                for (int k = m.start(); k < m.end(); k++) used[k] = true;
                hits.add(new Hit((Entry) f[1], (String) f[2], m.start(), m.end(), m.group(), false, false));
            }
        }
        Collections.sort(hits, (a, b) -> a.start - b.start);
        return hits;
    }

    /**
     * Words of a Marathi text that sound like a personal name or place but are spelled differently
     * (possible misrecognition). Only words that are not themselves dictionary terms are checked.
     */
    public synchronized List<Hit> findSoundAlikes(String text, Set<String> knownWords) {
        List<Hit> hits = new ArrayList<>();
        List<int[]> toks = tokens(text);
        for (int[] t : toks) {
            String w = normalizeMarathi(text.substring(t[0], t[1]));
            if (w.length() < 3 || (knownWords != null && knownWords.contains(w))) continue;
            if (!isDevanagari(w)) continue;
            String stem = stripSuffix(w);
            if (commonWords.contains(w) || commonWords.contains(stem)) continue;
            String key = soundKey(stem);
            if (key.length() < 4) continue;
            for (Map.Entry<String, List<Object[]>> e : soundIndex.entrySet()) {
                if (!key.equals(e.getKey())) continue;
                for (Object[] f : e.getValue()) {
                    String[] fw = (String[]) f[0];
                    if (fw.length != 1) continue;
                    if (wordMatches(w, fw[0], true)) continue;   // exact: not a near miss
                    hits.add(new Hit((Entry) f[1], (String) f[2], t[0], t[1], text.substring(t[0], t[1]), false, true));
                }
            }
        }
        return hits;
    }

    static boolean isDevanagari(String w) {
        for (int i = 0; i < w.length(); i++) {
            char ch = w.charAt(i);
            if (ch >= 'ऀ' && ch <= 'ॿ') return true;
        }
        return false;
    }

    static String stripSuffix(String w) {
        String best = w;
        for (String s : SUFFIXES) {
            if (s.length() > 0 && w.endsWith(s) && w.length() - s.length() >= 2 && w.length() - s.length() < best.length()) {
                best = w.substring(0, w.length() - s.length());
            }
        }
        return best;
    }

    /** Sound-alike key: consonant skeleton with similar sounds merged. */
    public static String soundKey(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            char k;
            switch (c) {
                case 'क': case 'ख': case 'ग': case 'घ': k = 'K'; break;
                case 'च': case 'छ': case 'ज': case 'झ': k = 'C'; break;
                case 'ट': case 'ठ': case 'ड': case 'ढ': case 'त': case 'थ': case 'द': case 'ध': k = 'T'; break;
                case 'ण': case 'न': case 'ञ': case 'ङ': k = 'N'; break;
                case 'प': case 'फ': case 'ब': case 'भ': k = 'P'; break;
                case 'म': k = 'M'; break;
                case 'य': k = 'Y'; break;
                case 'र': case 'ऋ': case 'ृ': k = 'R'; break;
                case 'ल': case 'ळ': k = 'L'; break;
                case 'व': k = 'V'; break;
                case 'श': case 'ष': case 'स': k = 'S'; break;
                case 'ह': k = 'H'; break;
                case 'अ': case 'आ': case 'इ': case 'ई': case 'उ': case 'ऊ': case 'ए': case 'ऐ': case 'ओ': case 'औ': case 'ऑ': case 'ॲ':
                    k = b.length() == 0 ? 'A' : 0; break;
                default: k = 0;
            }
            if (k != 0 && (b.length() == 0 || b.charAt(b.length() - 1) != k)) b.append(k);
        }
        return b.toString();
    }

    static boolean withinOne(String a, String b) {
        if (a.equals(b)) return true;
        int la = a.length(), lb = b.length();
        if (Math.abs(la - lb) > 1) return false;
        int i = 0, j = 0, diff = 0;
        while (i < la && j < lb) {
            if (a.charAt(i) == b.charAt(j)) {
                i++;
                j++;
                continue;
            }
            if (++diff > 1) return false;
            if (la > lb) i++;
            else if (lb > la) j++;
            else {
                i++;
                j++;
            }
        }
        return diff + (la - i) + (lb - j) <= 1;
    }

    /** All Marathi dictionary forms (normalised single words), to tell names from ordinary words. */
    /** mr27: an everyday Marathi word (common_mr list), with or without a case ending. */
    public synchronized boolean isCommonWordOrForm(String w) {
        String n = normalizeMarathi(w);
        return commonWords.contains(n) || commonWords.contains(stripSuffix(n));
    }

    public synchronized Set<String> knownMarathiWords() {
        Set<String> out = new HashSet<>(marathiIndex.keySet());
        return out;
    }
}

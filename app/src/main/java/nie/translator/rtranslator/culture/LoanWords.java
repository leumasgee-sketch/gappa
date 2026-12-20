/*
 * RTranslator Marathi (mr26): English words that Marathi speakers say in English.
 *
 * IndicTrans2 translates every English word, including the ones Marathi speakers simply say in English
 * (charger, ticket, bus stop, ICU), so the Marathi comes out stiff or wrong. This
 * keeps such words: before translating, each word on the keep list (and every acronym such as IV or
 * ICU) is put in single quotes, which IndicTrans2 copies across as a marked span; after translating, the
 * span is replaced with the Marathi spelling of the English word (keeping a case ending such as
 * साठी or मध्ये) and the quotes are removed. Acronyms come out as joined letter names (आयसीयू), not
 * "आय. सी. यू.".
 *
 * The keep list is built automatically, not by hand (see the build notes, "monthly update"): words
 * of a large Marathi speech word list (IndicVoices/FLEURS) that the app's own Marathi-to-English
 * model turns back into an English word that sounds the same, kept only where the English-to-Marathi
 * model would otherwise translate them. On the phone, the list grows by itself: a loanword from the
 * built-in candidate list that the family uses in Marathi text or speech is added to
 * files/culture/loanwords-learned.txt and kept from then on.
 *
 * Plain Java. Licensed under the Apache License, Version 2.0.
 */

package nie.translator.rtranslator.culture;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class LoanWords {
    /** English word -> Marathi spelling, kept when translating English to Marathi. */
    private final Map<String, String> keep = new HashMap<>();
    /** Marathi spelling -> English word, for every confirmed loanword (kept only once the family uses it). */
    private final Map<String, String> candidates = new HashMap<>();

    private static final String[] LETTERS = {"ए", "बी", "सी", "डी", "ई", "एफ", "जी", "एच", "आय", "जे", "के", "एल", "एम", "एन", "ओ", "पी",
            "क्यू", "आर", "एस", "टी", "यू", "व्ही", "डब्ल्यू", "एक्स", "वाय", "झेड"};
    private static final Set<String> NOT_ACRONYMS = new java.util.HashSet<>(java.util.Arrays.asList("I", "OK", "AM", "PM", "TV", "A"));
    /** A word after these is used as a verb ("I will dress", "they are holding"): translate it normally. */
    private static final Set<String> VERB_CUES = new java.util.HashSet<>(java.util.Arrays.asList("to", "will", "would", "can", "could",
            "should", "must", "may", "might", "shall", "do", "does", "did", "don't", "didn't", "doesn't", "won't", "can't", "not",
            "i", "you", "we", "they", "he", "she", "it", "am", "is", "are", "was", "were", "be", "been", "being", "please", "let's"));
    private static final String[] SUFFIXES = {"मध्ये", "मधील", "मधून", "साठी", "कडे", "वरून", "वर", "च्या", "चा", "ची", "चे", "ला", "ना", "ने", "नी", "त", "ही"};
    private static final Pattern WORD = Pattern.compile("(?<![\"'\\w])[A-Za-z]+(?![\"'\\w])");
    private static final Pattern QUOTED = Pattern.compile("\\s?[\"'“”‘’]\\s*([^\"'“”‘’]{1,40}?)\\s*[\"'“”‘’]");
    private static final Pattern DOTTED;

    static {
        List<String> names = new ArrayList<>(java.util.Arrays.asList(LETTERS));
        java.util.Collections.sort(names, (a, b) -> b.length() - a.length());
        StringBuilder alt = new StringBuilder();
        for (String n : names) alt.append(alt.length() > 0 ? "|" : "").append(Pattern.quote(n));
        DOTTED = Pattern.compile("(?<![\\u0900-\\u097F])((?:(?:" + alt + ")\\.\\s?){2,5})");
    }

    /** Lines "english<TAB>marathi<TAB>keep" (keep = 1: kept from the start; 0: only once the family uses it). */
    public synchronized void load(InputStream in) throws java.io.IOException {
        BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        String line;
        while ((line = r.readLine()) != null) {
            if (line.startsWith("#") || line.trim().isEmpty()) continue;
            String[] c = line.split("\t");
            if (c.length < 2) continue;
            String en = c[0].trim().toLowerCase(Locale.US), mr = c[1].trim();
            if (en.isEmpty() || mr.isEmpty()) continue;
            candidates.put(mr, en);
            if (c.length < 3 || c[2].trim().equals("1")) keep.put(en, mr);
        }
    }

    public synchronized int size() {
        return keep.size();
    }

    public synchronized boolean keeps(String english) {
        return keep.containsKey(english.toLowerCase(Locale.US));
    }

    /**
     * Loanwords from the candidate list that occur in Marathi text and are not kept yet: returns
     * "english<TAB>marathi" lines to remember (and keeps them from now on).
     */
    public synchronized List<String> learnFrom(String marathi) {
        List<String> out = new ArrayList<>();
        if (marathi == null) return out;
        Matcher m = Pattern.compile("[\\u0900-\\u0963\\u0966-\\u097F]+").matcher(marathi);
        while (m.find()) {
            String w = m.group();
            String en = candidates.get(w);
            if (en == null) en = candidates.get(stripSuffix(w));
            if (en == null || keep.containsKey(en)) continue;
            String form = candidates.containsKey(w) ? w : stripSuffix(w);
            keep.put(en, form);
            out.add(en + "\t" + form);
        }
        return out;
    }

    private static String stripSuffix(String w) {
        for (String s : SUFFIXES) if (w.endsWith(s) && w.length() > s.length() + 1) return w.substring(0, w.length() - s.length());
        return w;
    }

    /** English source with kept words and acronyms in quotes; "english<TAB>marathi" for each goes to 'terms'. */
    public synchronized String protect(String english, List<String> terms) {
        if (english == null) return null;
        if (english.indexOf('"') >= 0) return english;   // the text has quotes of its own: leave it alone
        english = protectTimes(english, terms);
        Matcher m = WORD.matcher(english);
        StringBuffer b = new StringBuffer();
        while (m.find()) {
            String w = m.group();
            String form = null;
            if (w.length() >= 2 && w.length() <= 5 && w.equals(w.toUpperCase(Locale.US)) && !NOT_ACRONYMS.contains(w)) {
                StringBuilder s = new StringBuilder();
                for (char c : w.toCharArray()) s.append(LETTERS[c - 'A']);
                form = s.toString();
            } else {
                String lw = w.toLowerCase(Locale.US);
                if (VERB_CUES.contains(previousWord(english, m.start()))) continue;
                form = keep.get(lw);
                if (form == null && lw.endsWith("s")) form = keep.get(lw.substring(0, lw.length() - 1));
            }
            if (form == null) continue;
            terms.add(w + "\t" + form);
            m.appendReplacement(b, Matcher.quoteReplacement("'" + w + "'"));   // single quotes: kept more often than double (cloud test 16 vs 15 of 20)
        }
        m.appendTail(b);
        return b.toString();
    }

    private static final Pattern TIME = Pattern.compile("(?<![\\d:.])(\\d{1,2})(?:[:.](\\d{2}))?\\s?([AaPp])\\.?\\s?[Mm](?![A-Za-z])");

    /**
     * mr26: "9:23 PM" came out as "9. 23 वाजता". A clock time with AM/PM is marked like a kept word and
     * comes back as रात्री ९:२३ (पहाटे / सकाळी / दुपारी / संध्याकाळी / रात्री by the hour).
     */
    static String protectTimes(String english, List<String> terms) {
        Matcher m = TIME.matcher(english);
        StringBuffer b = new StringBuffer();
        while (m.find()) {
            int h = Integer.parseInt(m.group(1));
            if (h < 1 || h > 12) continue;
            String min = m.group(2);
            boolean pm = Character.toLowerCase(m.group(3).charAt(0)) == 'p';
            int h24 = (h % 12) + (pm ? 12 : 0);
            String part = h24 >= 4 && h24 < 6 ? "पहाटे" : h24 >= 6 && h24 < 12 ? "सकाळी" : h24 >= 12 && h24 < 16 ? "दुपारी"
                    : h24 >= 16 && h24 < 20 ? "संध्याकाळी" : "रात्री";
            String clock = h + (min == null ? "" : ":" + min);
            terms.add(clock + "\t" + part + " " + devanagariDigits(clock));
            m.appendReplacement(b, Matcher.quoteReplacement("'" + clock + "'"));
        }
        m.appendTail(b);
        return b.toString();
    }

    static String devanagariDigits(String s) {
        StringBuilder b = new StringBuilder();
        for (char c : s.toCharArray()) b.append(c >= '0' && c <= '9' ? (char) ('०' + (c - '0')) : c);
        return b.toString();
    }

    private static String digitsOf(String s) {
        StringBuilder b = new StringBuilder();
        for (char c : s.toCharArray()) {
            if (c >= '0' && c <= '9') b.append(c);
            else if (c >= '०' && c <= '९') b.append((char) ('0' + (c - '०')));
        }
        return b.toString();
    }

    private static String previousWord(String s, int i) {
        int e = i;
        while (e > 0 && s.charAt(e - 1) == ' ') e--;
        int b = e;
        while (b > 0 && (Character.isLetter(s.charAt(b - 1)) || s.charAt(b - 1) == '\'' || s.charAt(b - 1) == '’')) b--;
        return s.substring(b, e).toLowerCase(Locale.US).replace('’', '\'');
    }

    /**
     * Puts the Marathi forms in place of the quoted spans and removes the quotes. The translator moves
     * words around (Marathi puts the verb last) and sometimes drops a pair of quotes, so each span is
     * matched to its word by what it holds: the English word itself, or something that starts like the
     * Marathi form. Spans and words left over are paired in order when there are as many of each; any other span keeps the translator's
     * own words.
     */
    public static String restore(String marathi, List<String> terms) {
        if (marathi == null) return null;
        String t = marathi;
        if (terms != null && !terms.isEmpty()) {
            Matcher m = QUOTED.matcher(t);
            List<int[]> spans = new ArrayList<>();
            List<String> contents = new ArrayList<>();
            while (m.find()) {
                spans.add(new int[]{m.start(), m.end()});
                contents.add(m.group(1).trim());
            }
            int n = spans.size();
            String[] english = new String[terms.size()], forms = new String[terms.size()];
            for (int k = 0; k < terms.size(); k++) {
                String[] c = terms.get(k).split("\t", 2);
                english[k] = c.length == 2 ? c[0] : "";
                forms[k] = c[c.length - 1];
            }
            boolean[] used = new boolean[forms.length];
            int[] pick = new int[n];
            java.util.Arrays.fill(pick, -1);
            for (int pass = 0; pass < 2; pass++) {
                for (int i = 0; i < n; i++) {
                    if (pick[i] >= 0) continue;
                    String c = contents.get(i);
                    for (int k = 0; k < forms.length; k++) {
                        if (used[k]) continue;
                        String dk = digitsOf(english[k]);
                        boolean hit = pass == 0 ? c.equalsIgnoreCase(english[k]) || (!dk.isEmpty() && dk.equals(digitsOf(c)))
                                : c.startsWith(forms[k]) || forms[k].startsWith(c) || sameStart(c, forms[k]);
                        if (hit) {
                            pick[i] = k;
                            used[k] = true;
                            break;
                        }
                    }
                }
            }
            int freeSpan = -1, freeSpans = 0, freeTerm = -1, freeTerms = 0;
            for (int i = 0; i < n; i++) if (pick[i] < 0) { freeSpan = i; freeSpans++; }
            for (int k = 0; k < forms.length; k++) if (!used[k]) { freeTerm = k; freeTerms++; }
            if (freeSpans == freeTerms && freeSpans > 0) {   // as many spans as words left: pair them in order
                for (int i = 0, k = 0; i < n; i++) {
                    if (pick[i] >= 0) continue;
                    while (used[k]) k++;
                    pick[i] = k;
                    used[k] = true;
                }
            }
            StringBuilder b = new StringBuilder();
            int last = 0;
            for (int i = 0; i < n; i++) {
                String c = contents.get(i);
                b.append(t, last, spans.get(i)[0]).append(' ');
                if (pick[i] < 0) b.append(c);
                else {
                    String term = forms[pick[i]], suffix = "";
                    for (String s : SUFFIXES) {
                        if (c.endsWith(s) && !c.equals(term) && c.length() > s.length() + 1) {
                            suffix = s;
                            break;
                        }
                    }
                    b.append(term).append(suffix);
                }
                last = spans.get(i)[1];
            }
            b.append(t.substring(last));
            t = b.toString();
        }
        t = t.replaceAll("\\s+", " ").trim().replaceAll(" ([.,!?;:।])", "$1");
        t = joinAcronyms(t);
        t = t.replaceAll("(?<![\\d.])(\\d{1,2})\\.\\s?(\\d{2}) वाजता", "$1:$2 वाजता");   // "9. 23 वाजता" -> "9:23 वाजता"
        if (terms != null) {   // a time whose quotes were dropped: "7.30 वाजता" -> "सकाळी ७:३०"
            for (String term : terms) {
                String[] c = term.split("\t", 2);
                if (c.length < 2 || !c[0].matches("\\d{1,2}(:\\d{2})?") || t.contains(c[1])) continue;
                String pat = "(?<![\\d.:])" + c[0].replace(":", "[.:]\\s?") + "(?![\\d])";
                t = t.replaceFirst(pat, Matcher.quoteReplacement(c[1]));
            }
        }
        t = t.replaceAll("(पहाटे|सकाळी|दुपारी|संध्याकाळी|रात्री) \\1", "$1");   // "आज रात्री रात्री ९:२३"
        t = t.replaceAll("((?:पहाटे|सकाळी|दुपारी|संध्याकाळी|रात्री) [०-९]{1,2}(?::[०-९]{2})?) ?(?:वाजता )?च्या", "$1 वाजण्याच्या");
        t = t.replaceAll("((?:पहाटे|सकाळी|दुपारी|संध्याकाळी|रात्री) [०-९]{1,2}(?::[०-९]{2})?) ?(?:वाजता )?(?:वर|ला)(?![\\u0900-\\u097F])", "$1 वाजता");
        t = t.replaceAll("((?:पहाटे|सकाळी|दुपारी|संध्याकाळी|रात्री) [०-९]{1,2}) (?!वाज)", "$1 वाजता ");
        t = t.replaceAll("([०-९]:[०-९]{2}) वाजता(?!\\S)", "$1");
        if (terms != null && !terms.isEmpty())   // a case ending written apart: "इन्फ्यूजन साठी" -> "इन्फ्यूजनसाठी"
            t = t.replaceAll("([\\u0900-\\u097F]) (साठी|मधील|मध्ये|मधून|कडे)(?![\\u0900-\\u097F])", "$1$2");
        return t;
    }

    /** The first two letters (ignoring vowel signs) are the same: ड्रेसिंगच्या / ड्रेसिंग. */
    private static boolean sameStart(String a, String b) {
        String x = a.replaceAll("[\\u093e-\\u094d\\u0901-\\u0903]", ""), y = b.replaceAll("[\\u093e-\\u094d\\u0901-\\u0903]", "");
        return x.length() >= 2 && y.length() >= 2 && x.substring(0, 2).equals(y.substring(0, 2));
    }

    /** "आय. सी. यू." -> "आयसीयू". */
    public static String joinAcronyms(String t) {
        Matcher m = DOTTED.matcher(t);
        StringBuffer b = new StringBuffer();
        while (m.find()) m.appendReplacement(b, Matcher.quoteReplacement(m.group(1).replace(".", "").replace(" ", "") + " "));
        m.appendTail(b);
        return b.toString().replace("  ", " ").replaceAll(" ([.,!?;:।])", "$1").trim();
    }
}

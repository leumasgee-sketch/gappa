/*
 * RTranslator Marathi (mr19): the culture layer and sanity check around each translation.
 *
 * Before translating: English idioms are rewritten in plain English (with a note), and the
 * question switch (Auto / Question / Statement) fixes the end of the sentence.
 * After translating: politeness level and speaker gender for Marathi output, kinship choices,
 * Indian number notes, cultural notes from the dictionary, romanised Marathi, and warnings with
 * options when something looks wrong (a number or name went missing, untranslated words, a loop,
 * a known dictation error, a question that came out as a statement or the other way round).
 * The round-trip check (translate back and compare) runs afterwards in the service.
 *
 * Plain Java (no Android classes) so it can be tested off the phone.
 *
 * Licensed under the Apache License, Version 2.0.
 */

package nie.translator.rtranslator.culture;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class Annotator {
    public static final String QUESTION_AUTO = "auto";
    public static final String QUESTION_YES = "question";
    public static final String QUESTION_NO = "statement";

    /**
     * Round-trip similarity (chrF, 0-100) below this is flagged. mr26: was 25, which fired on good
     * translations (the owner's 2026-12-10 lines scored 24.8 and 26.2). On 149 family lines the round-trip
     * score barely tracks quality (correlation 0.28); at 25, 6 of 10 warnings were false. Now 15 and
     * only for messages of 5 words or more, so the warning is rare and more often right.
     */
    public static double ROUND_TRIP_THRESHOLD = 15.0;
    public static int ROUND_TRIP_MIN_WORDS = 5;

    public static class Settings {
        public String politeness = Politeness.RESPECTFUL;
        public boolean listenerWoman = false;   // the Marathi-speaking person
        public boolean speakerWoman = false;    // the English-speaking user ("I")
        public boolean romanise = true;
        public boolean notes = true;
        public int maxNotes = 3;
    }

    /** The source after the pre-translation rewrites. */
    public static class Prepared {
        public String text;
        public final List<String> notes = new ArrayList<>();
        public final List<String> idioms = new ArrayList<>();
        /** Names and places found in an English source (their Marathi form is enforced in the translation). */
        public final List<CultureDictionary.Entry> names = new ArrayList<>();
        /** mr24: names fixed in a Marathi source: {heard, right, English name, "start" if it opened the message}. */
        public final List<String[]> fixedNames = new ArrayList<>();
        /** mr24: "how did you get there?" really asks whether the trip went safely. */
        public boolean safeArrival = false;
        /** mr26: Marathi spellings of the English words kept as loanwords, in the order they were quoted. */
        public final List<String> loanTerms = new ArrayList<>();
        /** mr27: the English source had quotes of its own (otherwise quotes in the Marathi are the translator's). */
        public boolean sourceQuoted = false;
        /** mr31: the English source after typing fixes (for the "we" rule). */
        public String sourceEnglish = null;
        /** mr30: links taken out before translating and put back unchanged after. */
        public final List<String> urls = new ArrayList<>();
    }

    private static final Pattern URL = Pattern.compile("(?i)\\b(?:https?://|www\\.)\\S+");

    /** mr30: "https://photos.app.goo.gl/..." came out as "/ / फोटो. एप. गू": links are not translated. */
    static String takeUrls(String s, Prepared p) {
        Matcher m = URL.matcher(s);
        StringBuffer b = new StringBuffer();
        List<String> found = new ArrayList<>();
        while (m.find()) {
            found.add(m.group());
            m.appendReplacement(b, " ");
        }
        m.appendTail(b);
        String rest = b.toString().replaceAll("\\s{2,}", " ").trim();
        if (found.isEmpty() || !rest.matches("(?s).*\\p{L}.*")) return s;
        p.urls.addAll(found);
        return rest;
    }

    /** mr26: English words Marathi speakers keep in English (ड्रेसिंग, आयसीयू). */
    public final LoanWords loanWords = new LoanWords();

    public interface LoanListener {
        void learned(List<String> lines);
    }

    /** mr26: told when a loanword is learned from the family's Marathi, so it can be saved. */
    public volatile LoanListener loanListener;

    private final CultureDictionary dictionary;
    private Set<String> knownWords;
    // mr19: each cultural note is shown once per conversation (app session), not on every message
    private final Set<CultureDictionary.Entry> notedThisSession = java.util.Collections.synchronizedSet(new HashSet<CultureDictionary.Entry>());

    public void newConversation() {
        notedThisSession.clear();
    }
    public Settings settings = new Settings();

    public Annotator(CultureDictionary dictionary) {
        this.dictionary = dictionary;
    }

    public CultureDictionary getDictionary() {
        return dictionary;
    }

    private synchronized Set<String> known() {
        if (knownWords == null) knownWords = dictionary.knownMarathiWords();
        return knownWords;
    }

    public synchronized void dictionaryChanged() {
        knownWords = null;
    }

    // ------------------------------------------------------------------ before translation

    public Prepared prepareSource(String source, boolean marathi, String questionMode) {
        Prepared p = new Prepared();
        String s = source == null ? "" : source.trim();
        s = takeUrls(s, p);
        if (!marathi) {
            s = fixEnglishTyping(s);
            p.sourceEnglish = s;
            s = markNames(s, p);
            // English idioms -> plain English, so the translator does not render them word for word
            for (CultureDictionary.Hit h : dictionary.findEnglish(s)) {
                CultureDictionary.Entry e = h.entry;
                if (!e.category.equals("idiom") || e.plain.isEmpty() || !"en".equals(e.plainLanguage)) continue;
                int i = indexIgnoreCase(s, h.matched);
                if (i < 0) continue;
                s = s.substring(0, i) + e.plain + s.substring(i + h.matched.length());
                p.idioms.add(h.matched);
                p.notes.add("\"" + h.matched + "\" was translated as \"" + e.plain + "\"");
            }
            p.sourceQuoted = Pattern.compile("[\"“”]|(^|\\s)['‘][^'’]+['’]").matcher(s).find();
            s = dropFillers(s);
            s = plainEnglish(s, p);
            s = loanWords.protect(s, p.loanTerms);
        }
        s = joinLines(s);
        if (marathi) {
            s = fixAddressedNames(s, p);
            s = fixMarathiSlips(s);
            s = normaliseColloquial(s);
            s = cousinsInEnglish(s, p);
            s = sharedSurnames(s);
            if (MR_SAFE_ARRIVAL.matcher(s).find()) p.safeArrival = true;
            List<String> learned = loanWords.learnFrom(s);
            LoanListener l = loanListener;
            if (!learned.isEmpty() && l != null) l.learned(learned);
        }
        p.text = applyQuestionMode(s, questionMode);
        return p;
    }

    // ------------------------------------------------------------------ mr24: names said to someone, and small slips

    private static final Set<String> GREETINGS = new HashSet<>(java.util.Arrays.asList(
            "हाय", "हॅलो", "हेलो", "हलो", "नमस्कार", "नमस्ते", "अहो", "अरे", "ए", "ओ", "गुड", "मॉर्निंग"));
    private static final Set<String> AFTER_NAME = new HashSet<>(java.util.Arrays.asList(
            "तुम्ही", "तू", "तुम्हाला", "तुला", "तुमचं", "तुमची", "तुमचा", "तुमचे", "तुझं", "तुझी", "तुझा", "तुझे", "आपण",
            "कसे", "कसा", "कशी", "कसं", "काय", "कुठे", "कुठं", "कधी", "जी", "दादा", "भाऊ", "ताई", "राव", "साहेब",
            "हाय", "हॅलो", "नमस्कार", "नमस्ते", "गुड", "बरं", "ऐका", "ऐक", "बघा", "बघ"));

    /**
     * The recogniser does not know family names, so a name often comes out as an ordinary word that
     * sounds like it (for example the name Kamala heard as कमळ, "lotus"), and the translator then
     * translates it as that word. A word is taken for a family name only where a name is expected: it
     * opens a sentence (or follows a greeting such as हाय / नमस्कार) and the next word is one you say
     * to a person (तुम्ही, तू, कसे, काय, जी ...) or a comma follows. It must be a known misheard form
     * of the name (family list, "Fix a name") or sound like it (same consonants within one, e.g.
     * कमळ / कमला / कमळा). Ordinary uses ("कमळ फुलले आहे") are left alone.
     */
    String fixAddressedNames(String s, Prepared p) {
        List<CultureDictionary.Entry> people = new ArrayList<>();
        for (CultureDictionary.Entry e : dictionary.getEntries()) {
            if ((e.category.equals("family") || e.category.equals("personal")) && !e.mainMarathi().isEmpty()) people.add(e);
        }
        if (people.isEmpty()) return s;
        Matcher m = Pattern.compile("[\\u0900-\\u0963\\u0966-\\u097F\\u200C\\u200D]+").matcher(s);
        List<int[]> words = new ArrayList<>();
        while (m.find()) words.add(new int[]{m.start(), m.end()});
        StringBuilder out = new StringBuilder(s);
        for (int i = words.size() - 1; i >= 0; i--) {
            int[] w = words.get(i);
            String word = s.substring(w[0], w[1]);
            String before = s.substring(i > 0 ? words.get(i - 1)[1] : 0, w[0]);
            boolean sentenceStart = i == 0 || before.matches(".*[.?!।\\n].*");
            boolean afterGreeting = i > 0 && GREETINGS.contains(s.substring(words.get(i - 1)[0], words.get(i - 1)[1]))
                    && (i == 1 || s.substring(words.get(i - 2)[1], words.get(i - 1)[0]).matches(".*[.?!।\\n].*") );
            if (!sentenceStart && !afterGreeting) continue;
            String after = s.substring(w[1], i + 1 < words.size() ? words.get(i + 1)[0] : s.length());
            boolean pauseAfter = after.trim().startsWith(",") || after.trim().startsWith("!") || i + 1 == words.size();
            boolean personNext = i + 1 < words.size() && AFTER_NAME.contains(s.substring(words.get(i + 1)[0], words.get(i + 1)[1]));
            if (!pauseAfter && !personNext) continue;
            CultureDictionary.Entry hit = matchName(word, people);
            if (hit == null) continue;
            String right = hit.mainMarathi();
            out.replace(w[0], w[1], right);
            p.fixedNames.add(0, new String[]{word, right, hit.mainEnglish(), i == 0 || afterGreeting && i == 1 ? "start" : ""});
            p.notes.add("Heard " + word + ", read as the name " + right + (hit.mainEnglish().isEmpty() ? "" : " (" + hit.mainEnglish() + ")"));
        }
        return out.toString();
    }

    private static CultureDictionary.Entry matchName(String word, List<CultureDictionary.Entry> people) {
        for (CultureDictionary.Entry e : people) {
            for (String f : e.marathi) if (f.equals(word)) return null;   // already right
        }
        for (CultureDictionary.Entry e : people) {
            for (String f : e.misheard) if (f.equals(word)) return e;
        }
        String key = CultureDictionary.soundKey(word);
        if (key.length() < 3) return null;
        CultureDictionary.Entry best = null;
        for (CultureDictionary.Entry e : people) {
            for (String f : e.marathi) {
                String fk = CultureDictionary.soundKey(f);
                if (fk.length() < 3 || f.charAt(0) != word.charAt(0)) continue;
                if (CultureDictionary.withinOne(key, fk)) {
                    if (best != null && best != e) return null;   // two names fit: don't guess
                    best = e;
                }
            }
        }
        return best;
    }

    /**
     * Small, safe spelling slips from the recogniser: आठवण (feminine) येतो -> येते, and verbs written
     * without their final anusvara (केल -> केलं), which are not words on their own.
     */
    static String fixMarathiSlips(String s) {
        s = s.replaceAll("आठवण(\\s+)येतो(?![\\u0900-\\u097F])", "आठवण$1येते");
        s = s.replaceAll("आठवण(\\s+)आला(?![\\u0900-\\u097F])", "आठवण$1आली");
        s = s.replaceAll("(?<![\\u0900-\\u097F])(केल|झाल|घेतल|सांगितल|बोलल|पाहिल|बघितल|ऐकल)(?![\\u0900-\\u097F])", "$1ं");
        return s;
    }

    /** mr26: casual WhatsApp spellings and forms the translator misreads (बेयर पितांना -> "Bear Fathers"). */
    private static final String NB = "(?![\\u0900-\\u097F])", NA = "(?<![\\u0900-\\u097F])";
    private static final String[][] MR_CASUAL = {
            {NA + "(बेयर|बियर|बीयर|बिअर्)" + NB, "बिअर"},
            {"([\\u0900-\\u097F]{2,})तांना" + NB, "$1ताना"},              // पितांना, जातांना -> पिताना (while ...ing)
            {NA + "आम्हला" + NB, "आम्हाला"},
            {"([\\u0900-\\u097F]{2,})\\s+हाशाची" + NB, "$1शी"},          // mr39: the ending शी heard as a separate word हाशाची: "<name> हाशाची" -> <name>शी
            {"([\\u0900-\\u097F]{2,})पेशा" + NB, "$1पेक्षा"},                // सर्वांपेशा -> सर्वांपेक्षा (पेशा alone = profession)
            {NA + "सर्वापेक्षा" + NB, "सर्वांपेक्षा"},
            {NA + "(उपन्न|उत्पंन|उतपन्न)" + NB, "उत्पन्न"},                    // income
            {NA + "सुध्या" + NB, "सुद्धा"},                                     // too / also
            {NA + "एरवी" + NB, "सहसा"},                                        // "usually", came out as nothing
            // mr27: "काळजी घ्या ..." followed by a new sentence ran on into it. A sentence end after
            // काळजी घ्या ("take care"), unless the next word says whose care (काळजी घ्या त्यांची)
            {NA + "काळजी\\s+घ्या(?=\\s+(?![\\u0900-\\u097F]*(?:ची|चे|चा)" + NB + ")[\\u0900-\\u097F])", "काळजी घ्या."},
            // "यानंतर ... होणार नाही माझ्याकडून" (afterthought "from me" at the end) read as "after that ...".
            // Said as "यापुढे माझ्याकडून ... होणार नाही", it reads "from now on I won't ..."
            {"(?:यानंतर|यापुढे)(\\s+[^.?!।]*?)\\s+(माझ्याकडून|आमच्याकडून)(?=\\s*(?:[.?!।]|$))", "यापुढे $2$1"},
            {NA + "यानंतर(?=\\s+[^.?!।]*णार\\s+नाही)", "यापुढे"},
            {NA + "(मगाशी|मघाशी|मगाशीच|मघाशीच)" + NB, "थोड्या वेळापूर्वी"},       // "earlier", not "last night"
            {NA + "तुम्हला" + NB, "तुम्हाला"},
            {NA + "अस(\\s+)(झाल|वाटल|केल|म्हणाल)", "असं$1$2"},
            {NA + "होत(?=\\s*(?:[.,?!।]|$)|\\s+(?:आणि|पण|म्हणून|तर|की)" + NB + ")", "होतं"},
            // "<verb>ऊ का त्यांची" (… yours or theirs): का between two choices is "or" (की), not a question
            {"([\\u0900-\\u097F]+ऊ)\\s+का\\s+(त्यांची|त्यांचा|त्यांचे|त्यांच्या|त्याची|त्याचा|त्याचे|तिची|तिचा|तिचे|आमची|आमचा|आमचे|तुमची|तुमचा|तुमचे|माझी|माझा|माझे|आपली|आपला|आपले)" + NB, "$1 की $2"},
    };

    private static final Pattern MR_WORD_L = Pattern.compile("(?<![\\u0900-\\u097F])([\\u0900-\\u097F]*[\\u0915-\\u0939]ल)(?![\\u0900-\\u097F])");
    private static final Pattern MR_SENTENCE = Pattern.compile("[^.?!।]+[.?!।]*");
    private static final Set<String> AFTERTHOUGHT = new HashSet<>(java.util.Arrays.asList(
            "मी", "मला", "तू", "तुला", "तुम्ही", "तुम्हाला", "आम्ही", "आम्हाला", "आपण", "आपल्याला"));
    private static final Pattern MR_YOU_WERE = Pattern.compile("(?<![\\u0900-\\u097F])होतात(?![\\u0900-\\u097F])");
    private static final Pattern MR_THIRD_PLURAL = Pattern.compile("(?<![\\u0900-\\u097F])(ते|त्या|लोक|सगळे|सर्व|गोष्टी|असे|अशा)(?![\\u0900-\\u097F])");

    /**
     * mr26: casual WhatsApp Marathi, made plain before translating (general rules, not phrase lists):
     * a past tense typed without its ं (समजल -> समजलं, whenever समजलं is a known word and समजल is not);
     * a pronoun added at the end as an afterthought moves to the front ("समजलं मला" -> "मला समजलं",
     * "busy होतात तुम्ही" -> "तुम्ही busy होतात"); and होतात with तुम्ही is "you were" (होता), not
     * "they become". Checked on: "I understood.", "You were very busy today."
     */
    private boolean isFamilyName(String marathi) {
        for (CultureDictionary.Entry e : dictionary.getEntries()) {
            if (e.isPersonal() && e.mainMarathi().equals(marathi)) return true;
        }
        return false;
    }

    String normaliseColloquial(String s) {
        s = s.replaceAll("ल्यावर्?ती(च?)(?![\\u0900-\\u097F])", "ल्यावर$1");   // गेल्यावर्तीच -> गेल्यावरच
        for (String[] r : MR_CASUAL) s = s.replaceAll(r[0], r[1]);
        // mr27: a comparison added as an afterthought ("X करणार आहे सर्वांपेक्षा चांगलं") lost its noun:
        // the comparison goes before the noun ("सर्वांपेक्षा चांगलं X करणार आहे")
        s = s.replaceAll("(^|\\s)([\\u0900-\\u097F]+)\\s+([\\u0900-\\u097F]+(?:णार|तो|ते|ती|ला|ले|लं|त))\\s+(आहे|आहोत|आहेत|होतो|होते)\\s*,?\\s+((?:सर्वां|सगळ्यां)पेक्षा)\\s+([\\u0900-\\u097F]+)(?=\\s*(?:[.?!।]|$))",
                "$1$5 $6 $2 $3 $4");
        // mr27: "सर्वांपेक्षा आपले <noun> चांगले आहे" came out "above all, our <noun> is good". With the spoken
        // neuter forms (आपलं ... चांगलं आहे) it reads "better than everyone else's"; singular आहे with -ले is neuter
        Matcher cmp = Pattern.compile("((?:सर्वां|सगळ्यां)पेक्षा\\s+)(आपले|आमचे|तुमचे|माझे)(\\s+[\\u0900-\\u097F]+\\s+)([\\u0900-\\u097F]+)ले(\\s+आहे)" + NB).matcher(s);
        StringBuffer cb = new StringBuffer();
        while (cmp.find()) {
            String pos = cmp.group(2).substring(0, cmp.group(2).length() - 1) + "ं";
            cmp.appendReplacement(cb, Matcher.quoteReplacement(cmp.group(1) + pos + cmp.group(3) + cmp.group(4) + "लं" + cmp.group(5)));
        }
        cmp.appendTail(cb);
        s = cb.toString();
        s = obliqueFamilyNames(s);
        // "जेवढे <noun> आहे तेवढेच" (as many as there are) read literally: say it as "जे ... आहेत तेवढेच"
        s = s.replaceAll(NA + "जेवढे(\\s+[^.?!।]*?\\s+)आहेत?(\\s+)तेवढे(च?)" + NB, "जे$1आहेत$2तेवढे$3");
        s = s.replaceAll(NA + "जेवढा(\\s+[^.?!।]*?\\s+तेवढा)", "जो$1").replaceAll(NA + "जेवढी(\\s+[^.?!।]*?\\s+तेवढी)", "जी$1");
        // A sentence that opens with what it is compared to ("<X>इतकं कठीण नाही") has no subject, and the
        // translator made the comparison the subject ("X isn't that hard"). With हे in front it reads
        // "It's not as hard as X".
        s = s.replaceAll("(^|[.?!।]\\s+)(?!(?:हे|हा|ही|ते|तो|ती|त्या|मी|तू|तुम्ही|आम्ही|आपण|आमचं|आमचा|आमची|तुमचं|तुमचा|तुमची|माझं|माझा|माझी|आणि|पण|मग|आता|तर|आणखी|म्हणून)\\s)((?:[\\u0900-\\u097F]+\\s+)?[\\u0900-\\u097F]+(?:इतकं|इतका|इतकी|इतके|इतक्या|पेक्षा)" + NB + ")", "$1हे $2");
        // "<name>चीही थोडी ओळख झाली" leaves out who got to know them: "we" (आमची ... X-शी)
        Matcher ok = Pattern.compile("(^|[.?!।,]\\s*|\\s)([\\u0900-\\u097F]+?)ची(ही)?(\\s+(?:थोडी|थोडीफार|चांगली|जरा)?\\s*)ओळख\\s+झाली").matcher(s);
        StringBuffer ob = new StringBuffer();
        while (ok.find()) {
            int clauseStart = Math.max(Math.max(s.lastIndexOf('.', ok.start()), s.lastIndexOf('।', ok.start())), Math.max(s.lastIndexOf('?', ok.start()), s.lastIndexOf(',', ok.start())));
            String clause = s.substring(clauseStart + 1, ok.start() + 1);
            boolean hasWho = clause.matches("(?s).*(आमची|आम्हाला|माझी|मला|त्यांची|तुमची|तुम्हाला|आपली|आपल्याला).*")
                    || ok.group(2).matches("(आमची|आम|माझी|मा|त्यां|तुम|आप|त्या|ति|त्या)");
            String rep = hasWho ? ok.group() : ok.group(1) + ok.group(2) + "शी" + (ok.group(3) == null ? "" : ok.group(3)) + " आमची" + ok.group(4).replaceAll("^\\s*", " ") + "ओळख झाली";
            ok.appendReplacement(ob, Matcher.quoteReplacement(rep.replaceAll("\\s{2,}", " ")));
        }
        ok.appendTail(ob);
        s = ob.toString();
        // "शिव," opening a later clause is a cut-off शिवाय (besides). At the very start it may be someone
        // with that name, so there only when it is not in the family list.
        s = s.replaceAll("([.?!।,]\\s*)शिव(\\s*,)", "$1शिवाय$2");
        if (!isFamilyName("शिव")) s = s.replaceAll("^(\\s*)शिव(\\s*,)", "$1शिवाय$2");
        Matcher m = MR_WORD_L.matcher(s);
        StringBuffer b = new StringBuffer();
        while (m.find()) {
            String w = m.group(1);
            boolean fix = w.length() >= 3 && dictionary.isCommonWord(w + "ं") && !dictionary.isCommonWord(w);
            m.appendReplacement(b, Matcher.quoteReplacement(fix ? w + "ं" : w));
        }
        m.appendTail(b);
        s = b.toString();
        StringBuilder out = new StringBuilder();
        Matcher sm = MR_SENTENCE.matcher(s);
        while (sm.find()) {
            String sentence = sm.group();
            String body = sentence.replaceAll("[.?!।\\s]+$", "");
            String end = sentence.substring(body.length());
            String[] words = body.trim().split("\\s+");
            if (words.length >= 2 && AFTERTHOUGHT.contains(words[words.length - 1])
                    && !AFTERTHOUGHT.contains(words[0]) && !words[words.length - 2].endsWith(",")) {
                StringBuilder r = new StringBuilder(words[words.length - 1]);
                for (int i = 0; i < words.length - 1; i++) r.append(' ').append(words[i]);
                body = (body.startsWith(" ") ? " " : "") + r;
            }
            if (body.contains("तुम्ही") && !MR_THIRD_PLURAL.matcher(body).find()) body = MR_YOU_WERE.matcher(body).replaceAll("होता");
            out.append(body).append(end);
        }
        return out.length() > 0 ? out.toString() : s;
    }

    /**
     * mr25: several typed lines go to the translator as one text. A line break without a full stop
     * left the translator unsure where one sentence ended, and it dropped the last lines. Each line
     * now ends with a full stop before the lines are joined.
     */
    static String joinLines(String s) {
        if (s.indexOf('\n') < 0) return s;
        StringBuilder b = new StringBuilder();
        for (String line : s.split("\\r?\\n")) {
            String t = line.trim();
            if (t.isEmpty()) continue;
            char last = t.charAt(t.length() - 1);
            if (".?!।॥,;:…".indexOf(last) < 0) t = t + ".";
            if (b.length() > 0) b.append(' ');
            b.append(t);
        }
        return b.toString();
    }

    static final Pattern MR_SAFE_ARRIVAL = Pattern.compile("(?<![\\u0900-\\u097F])(कसे|कसा|कशी|कसं|नीट|व्यवस्थित)\\s+(पोहोचलात|पोहचलात|पोचलात|पोहोचलास|पोहचलास|पोचलास|पोहोचलीस|पोचलीस|पोहोचले|पोचले)(?![\\u0900-\\u097F])");
    private static final Pattern EN_HOW_ARRIVE = Pattern.compile("\\b(?:How|how) (?:did|have) you (?:get|got|reach|reached|arrive|arrived)(?: there| here| home)?(?: safely| well)?\\s*\\?");

    /** mr24: name kept, and "how did you get there?" as the check-in it is. */
    String finishEnglishFromMarathi(String t, Prepared prepared) {
        t = tidyEnglish(t);
        if (prepared == null) return t;
        String alone = SHORT_REPLIES.get(prepared.text == null ? "" : prepared.text.replaceAll("[\\s.?!,।]+", ""));
        if (alone != null) return alone;
        t = fixCousins(t, prepared.text, prepared);
        if (prepared.safeArrival) {
            Matcher m = EN_HOW_ARRIVE.matcher(t);
            if (m.find()) {
                t = t.substring(0, m.start()) + "Did you get home safely?" + t.substring(m.end());
                if (!prepared.notes.contains(SAFE_NOTE)) prepared.notes.add(SAFE_NOTE);
            }
        }
        for (String[] f : prepared.fixedNames) {
            if (f[2].isEmpty() || !"start".equals(f[3])) continue;
            if (t.toLowerCase(Locale.US).contains(f[2].toLowerCase(Locale.US))) continue;
            String rest = t.trim();
            if (!rest.isEmpty() && !rest.startsWith("I ") && !rest.startsWith("I'")) rest = Character.toLowerCase(rest.charAt(0)) + rest.substring(1);
            t = f[2] + ", " + rest;
        }
        return t;
    }

    /** mr26: one-word chat replies the translator takes word for word (अच्छा -> "Good"). */
    private static final Map<String, String> SHORT_REPLIES = new HashMap<>();

    static {
        SHORT_REPLIES.put("अच्छा", "I see.");
        SHORT_REPLIES.put("काळजीघ्या", "Take care.");
        SHORT_REPLIES.put("अच्छाअच्छा", "I see, I see.");
        SHORT_REPLIES.put("बरं", "Okay.");
        SHORT_REPLIES.put("बर", "Okay.");
        SHORT_REPLIES.put("हम्म", "Hmm.");
        SHORT_REPLIES.put("हो", "Yes.");
        SHORT_REPLIES.put("होय", "Yes.");
        SHORT_REPLIES.put("हो का", "Is that so?");
        SHORT_REPLIES.put("होका", "Is that so?");
        SHORT_REPLIES.put("ठीकआहे", "Okay.");
        SHORT_REPLIES.put("ओके", "Okay.");
        SHORT_REPLIES.put("चालेल", "That works.");
    }

    private static final String[][] EN_PLAIN = {
            // "had worse days" came out as "my days went badly" (the opposite)
            {"\\b(I|we|We)( have|'ve|’ve)?( definitely| certainly| really| surely)? had (worse|better|harder|easier|tougher|busier|rougher) (days|times|nights|weeks|shifts)\\b",
                    "$1$2$3 seen $4 $5 than this"},
            // "it's been busy" lost its subject ("he was busy")
            {"\\b([Ii])t('s|’s| has) been (busy|hectic|crazy|chaotic)\\b", "$1 have been $3"},
    };

    /** mr27: "um", "uh" said or typed in English came out as उम. */
    static String dropFillers(String s) {
        String t = s.replaceAll("(?i)(?<![A-Za-z'])(?:u+m+|u+h+|uhm+|e+r+m+|hmm+)(?![A-Za-z'])\\s*,?", "");
        t = t.replaceAll("\\s+([,.!?])", "$1").replaceAll(",\\s*,", ",").replaceAll(",([.!?])", "$1").replaceAll("\\s{2,}", " ").trim();
        return t.isEmpty() ? s : t;
    }

    /** mr26: English comparisons and empty "it" that the translator gets backwards, said plainly first. */
    String plainEnglish(String s, Prepared p) {
        for (String[] r : EN_PLAIN) {
            Matcher m = Pattern.compile(r[0]).matcher(s);
            if (!m.find()) continue;
            String before = m.group();
            String after = before.replaceAll(r[0], r[1]);
            if (after.startsWith("i ")) after = "I " + after.substring(2);
            s = s.substring(0, m.start()) + after + s.substring(m.end());
            p.notes.add("\"" + before + "\" was translated as \"" + after + "\"");
        }
        return s;
    }

    private static final String[][] KIN_PHRASES = {
            // {Marathi pattern, English put in its place, note}
            {"(मावस|मामे)\\s?(बहिणी|बहीण|बहिण|भावा|भावं|भाऊ)", "maternal cousin", "mother's side"},
            {"(आते|आत्ये|चुलत)\\s?(बहिणी|बहीण|बहिण|भावा|भावं|भाऊ)", "paternal cousin", "father's side"},
            {"(मामाचे|मामांचे|मामाची|मामांची|मावशीचे|मावशीची)\\s+(पोरं|पोरे|मुलं|मुले)", "maternal cousins", "mother's side"},
            {"(काकाचे|काकांचे|काकाची|काकांची|आत्याचे|आत्याची)\\s+(पोरं|पोरे|मुलं|मुले)", "paternal cousins", "father's side"},
            {"(मामाचा|मामांचा|मावशीचा)\\s+(पोरगा|मुलगा)|(मामाची|मामांची|मावशीची)\\s+(पोरगी|मुलगी)", "maternal cousin", "mother's side"},
            {"(काकाचा|काकांचा|आत्याचा)\\s+(पोरगा|मुलगा)|(काकाची|काकांची|आत्याची)\\s+(पोरगी|मुलगी)", "paternal cousin", "father's side"},
    };

    /**
     * mr27: the translator keeps turning मावस भाऊ (mother's sister's son) into "maternal uncle" and मामाचे
     * पोरं into "maternal uncles". These kinship phrases are put into the Marathi as English words
     * ("आशाच्या maternal cousin"), which the translator keeps; a case ending stays attached
     * (मावस बहिणीच्या -> "maternal cousin च्या"). "हेच सर्व जवळचे" (these are all the close ones) gets its noun (नातेवाईक).
     */
    String cousinsInEnglish(String s, Prepared p) {
        for (String[] k : KIN_PHRASES) {
            Matcher m = Pattern.compile("(?<![\\u0900-\\u097F])(?:" + k[0] + ")([\\u0900-\\u097F]*)").matcher(s);
            StringBuffer b = new StringBuffer();
            while (m.find()) {
                String ending = m.group(m.groupCount());
                String said = m.group().substring(0, m.group().length() - ending.length());
                m.appendReplacement(b, Matcher.quoteReplacement(k[1] + (ending.isEmpty() ? "" : " " + ending)));
                String note = said.trim() + ": a cousin on the " + k[2];
                if (!p.notes.contains(note)) p.notes.add(note);
            }
            m.appendTail(b);
            s = b.toString();
        }
        return s.replaceAll("(?<![\\u0900-\\u097F])(सर्व|सगळे)\\s+जवळचे(?=\\s*(?:[.?!।]|$))", "$1 जवळचे नातेवाईक");
    }

    private static final String MR_POSTPOSITION = "(ला|ने|नं|चा|ची|चे|चं|च्या|साठी|शी|कडे|कडून|सोबत|बरोबर|पासून|मुळे)";

    /**
     * mr27: a name ending in -आ that is also a word takes the form -ए before a case ending (for the
     * made-up name आशा: आशेसाठी, "for Asha"), and the translator read it as the word ("for hope"). Family names ending in -आ are put back in their plain
     * form before the ending (आशेसाठी -> आशासाठी), which the translator reads as the name.
     */
    String obliqueFamilyNames(String s) {
        if (dictionary == null) return s;
        for (CultureDictionary.Entry e : dictionary.getEntries()) {
            if (!e.isPersonal()) continue;
            String n = e.mainMarathi();
            if (n.length() < 3 || !n.endsWith("ा")) continue;
            String obl = n.substring(0, n.length() - 1) + "े";
            s = s.replaceAll("(?<![\\u0900-\\u097F])" + Pattern.quote(obl) + MR_POSTPOSITION + "(?![\\u0900-\\u097F])", Matcher.quoteReplacement(n) + "$1");
        }
        return s;
    }

    private static final java.util.Set<String> NAME_ENDINGS = new java.util.HashSet<>(java.util.Arrays.asList(
            "", "ला", "ने", "नं", "नी", "ांनी", "चा", "ची", "चे", "चं", "च्या", "साठी", "शी", "च्याशी", "कडे", "कडून",
            "सोबत", "बरोबर", "पासून", "मुळे", "वर", "वरती", "ही", "च", "ना"));

    /**
     * mr27: a family name the recogniser mishears or breaks across two words. Only for recognised Marathi.
     * A word that is not an everyday
     * word, starts with the same letter as a family name (3+ consonant sounds) and has its consonants
     * (plus an ending) gets the family spelling; or a word with all but the last consonant whose next word
     * starts with that consonant (a name split across two words is joined back). On typed text
     * it only ever changed misspelled names.
     */
    public String repairHeardNames(String s) {
        if (dictionary == null || s == null) return s;
        List<String> names = new ArrayList<>();
        for (CultureDictionary.Entry e : dictionary.getEntries()) {
            if (e.isPersonal() && CultureDictionary.soundKey(e.mainMarathi()).length() >= 3) names.add(e.mainMarathi());
        }
        if (names.isEmpty()) return s;
        String[] ws = s.split(" ", -1);
        Set<String> known = known();
        for (int i = 0; i < ws.length; i++) {
            String w = ws[i];
            String core = w.replaceAll("[^\\u0900-\\u097F]", "");
            if (core.length() < 3 || known.contains(core) || dictionary.isCommonWordOrForm(core) || names.contains(core)) continue;
            for (String n : names) {
                if (core.charAt(0) != n.charAt(0) || core.startsWith(n)) continue;
                String nk = CultureDictionary.soundKey(n);
                boolean done = false;
                for (int len = Math.max(n.length() - 1, 2); len <= Math.min(core.length(), n.length() + 2); len++) {
                    if (CultureDictionary.soundKey(core.substring(0, len)).equals(nk) && NAME_ENDINGS.contains(core.substring(len))) {
                        ws[i] = w.replace(core, n + core.substring(len));
                        done = true;
                        break;
                    }
                }
                if (done) break;
                if (i + 1 < ws.length && CultureDictionary.soundKey(core).equals(nk.substring(0, nk.length() - 1))
                        && ws[i + 1].length() >= 3 && CultureDictionary.soundKey(ws[i + 1].substring(0, 1)).equals(nk.substring(nk.length() - 1))) {
                    ws[i] = w.replace(core, n);
                    ws[i + 1] = ws[i + 1].substring(1);
                    break;
                }
            }
        }
        return String.join(" ", ws);
    }

    private static final Pattern MR_SHARED_SURNAME = Pattern.compile(
            "(?<![\\u0900-\\u097F])([\\u0900-\\u097F]+)\\s+([\\u0900-\\u097F]{2,})\\s+(आणि|व)\\s+([\\u0900-\\u097F]+)\\s+\\2(?![\\u0900-\\u097F])");

    /**
     * mr27: two full names with the same surname ("<A> पवार आणि <B> पवार") came out "A and B are Pawar": the
     * translator pulled the shared surname out. Two full names joined by आणि with the same surname are written in English letters
     * ("A Pawar आणि B Pawar"), which the translator keeps whole. First names use the family list's
     * English when it has them. Only when one of them is a family first name.
     */
    String sharedSurnames(String s) {
        Matcher m = MR_SHARED_SURNAME.matcher(s);
        StringBuffer b = new StringBuffer();
        while (m.find()) {
            // only people: one of the two is a family first name, and the shared word isn't a verb ("चहा घेतला आणि कॉफी घेतला")
            if (!(isFamilyName(m.group(1)) || isFamilyName(m.group(4))) || m.group(2).matches(".*(ला|ली|ले|लं|लो|तो|ते|ती|त|णार|ऊन|वं|वा|वी)")) {
                m.appendReplacement(b, Matcher.quoteReplacement(m.group()));
                continue;
            }
            String sur = latinName(m.group(2));
            m.appendReplacement(b, Matcher.quoteReplacement(latinName(m.group(1)) + " " + sur + " " + m.group(3) + " " + latinName(m.group(4)) + " " + sur));
        }
        m.appendTail(b);
        return b.toString();
    }

    private String latinName(String marathi) {
        if (dictionary != null) {
            for (CultureDictionary.Entry e : dictionary.getEntries()) {
                if (e.isPersonal() && e.mainMarathi().equals(marathi) && !e.mainEnglish().isEmpty()) return e.mainEnglish();
            }
        }
        String r = Romanizer.romanize(marathi).trim();
        return r.isEmpty() ? marathi : Character.toUpperCase(r.charAt(0)) + r.substring(1);
    }

    private static final Pattern MR_COUSIN = Pattern.compile("(?<![\\u0900-\\u097F])(मावस|मामे|आते|आत्ये|चुलत)\\s?(भाऊ|भावा|भावं|बहीण|बहिण)");
    private static final Pattern EN_WRONG_KIN = Pattern.compile("\\b(?:(?:maternal|paternal) )?(aunt|uncle|sister|brother)(s?)\\b", Pattern.CASE_INSENSITIVE);

    /** mr26: मावस बहीण is a cousin (mother's sister's daughter), but came out as "maternal aunt". */
    static String fixCousins(String english, String marathiSource, Prepared p) {
        if (marathiSource == null || english == null) return english;
        Matcher k = MR_COUSIN.matcher(marathiSource);
        while (k.find()) {
            if (english.toLowerCase(Locale.US).contains("cousin")) return english;
            String side = k.group(1).equals("मावस") || k.group(1).equals("मामे") ? "maternal" : "paternal";
            Matcher w = EN_WRONG_KIN.matcher(english);
            if (!w.find()) return english;
            english = english.substring(0, w.start()) + side + " cousin" + w.group(2) + english.substring(w.end());
            String who = k.group(1).equals("मावस") ? "mother's sister's" : k.group(1).equals("मामे") ? "mother's brother's"
                    : k.group(1).equals("चुलत") ? "father's brother's" : "father's sister's";
            String child = k.group(2).startsWith("भा") ? "son" : "daughter";
            if (p != null) p.notes.add(k.group(1) + " " + (child.equals("son") ? "भाऊ" : "बहीण") + ": " + who + " " + child + " (a cousin)");
        }
        return english;
    }

    /** mr26: the translator writes "You 're", "don 't" and sometimes chat spelling ("What r u doing?"). */
    private static final Pattern EN_WE = Pattern.compile("\\b(we|us|our)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern EN_INCLUSIVE = Pattern.compile("\\b(let's|lets|let us|shall we|we can|we could|we should|we both|both of us|you and (i|me)|together|all of us)\\b", Pattern.CASE_INSENSITIVE);

    /**
     * mr31: Marathi has two "we": आम्ही (we, not you) and आपण (you and we). The casual-tuned translator
     * picks आपण more often, which tells the family "you and I went". When the English says we/us/our
     * without an including cue (let's, we can, together...), आपण/आपल्याला become आम्ही/आम्हाला.
     * Frozen test day: wrong "we" 15 -> 8 lines; dev day 18 -> 21 (mixed, net better).
     */
    static String exclusiveWe(String english, String marathi) {
        if (english == null || marathi == null || !EN_WE.matcher(english).find() || EN_INCLUSIVE.matcher(english).find()) return marathi;
        return marathi.replaceAll("(?<![\\u0900-\\u097F])आपण(?![\\u0900-\\u097F])", "आम्ही")
                .replaceAll("(?<![\\u0900-\\u097F])आपल्याला(?![\\u0900-\\u097F])", "आम्हाला");
    }

    static String tidyEnglish(String t) {
        if (t == null) return null;
        t = t.replaceAll("(\\w) ' ?(ll|s|re|ve|d|m)\\b", "$1'$2").replaceAll("(\\w)n ' ?t\\b", "$1n't");
        t = t.replaceAll("\\b(\\d{1,2}) ?: (\\d{2})\\b", "$1:$2");   // mr31: "8: 08 a.m." from the translator
        t = t.replaceAll("\\br u\\b", "are you").replaceAll("\\bR u\\b", "Are you").replaceAll("\\bu\\b", "you").replaceAll("\\bur\\b", "your");
        return t;
    }

    static final String SAFE_NOTE = "\"कसे पोहोचलात?\" is the usual check-in after a trip: did you get home safely?";

    // ------------------------------------------------------------------ mr20: names in English text

    private static final String[][] CONTRACTIONS = {
            {"i", "I"}, {"im", "I'm"}, {"ive", "I've"},
            {"dont", "don't"}, {"didnt", "didn't"}, {"doesnt", "doesn't"}, {"cant", "can't"}, {"couldnt", "couldn't"},
            {"wouldnt", "wouldn't"}, {"shouldnt", "shouldn't"}, {"isnt", "isn't"}, {"arent", "aren't"}, {"wasnt", "wasn't"},
            {"werent", "weren't"}, {"havent", "haven't"}, {"hasnt", "hasn't"}, {"hadnt", "hadn't"}, {"youre", "you're"},
            {"youve", "you've"}, {"theyre", "they're"}, {"theyve", "they've"}, {"thats", "that's"}, {"whats", "what's"},
            {"wheres", "where's"}, {"theres", "there's"}, {"heres", "here's"}};

    /**
     * Typed English often lacks apostrophes ("Ive", "dont"). The translator copes worse with those,
     * so the usual ones are restored. Ambiguous ones ("its", "ill", "id", "lets", "wont") are left alone.
     */
    /** Marathi pair words that the translator splits with a spaced hyphen ("parents" -> "आई - वडील"). */
    /** mr23: the translator writes English "app" as एप; Marathi writes ॲप (also अ‍ॅप). Not एप्रिल, एपिसोड. */
    static final Pattern MR_APP = Pattern.compile("(?<![\\u0900-\\u097F])(?:एप|अॅप|अ‍ॅप)(?![\\u093E-\\u094D\\u0900-\\u0903])");
    private static final Pattern MR_PAIR = Pattern.compile("(?<![\\u0900-\\u097F])(आई|भाऊ|बहीण|बहिण|नवरा|सासू|मुलगा|आजी|काका|मामा|मावशी|आत्या) - (वडील|वडिल|बहीण|बहिण|भाऊ|बायको|सासरे|सासर|मुलगी|आजोबा|काकू|मामी|काका|मामा)");

    static String fixEnglishTyping(String s) {
        StringBuilder out = new StringBuilder();
        Matcher m = Pattern.compile("[A-Za-z]+").matcher(s);
        int last = 0;
        while (m.find()) {
            String w = m.group();
            String repl = null;
            boolean apostropheNext = m.end() < s.length() && (s.charAt(m.end()) == '\'' || s.charAt(m.end()) == '\u2019');
            boolean apostropheBefore = m.start() > 0 && (s.charAt(m.start() - 1) == '\'' || s.charAt(m.start() - 1) == '\u2019');
            if (!apostropheNext && !apostropheBefore) {
                for (String[] c : CONTRACTIONS) {
                    if (c[1] == null || !c[0].equalsIgnoreCase(w)) continue;
                    repl = c[1];
                    if (Character.isUpperCase(w.charAt(0)) && !repl.startsWith("I")) repl = Character.toUpperCase(repl.charAt(0)) + repl.substring(1);
                    break;
                }
            }
            out.append(s, last, m.start()).append(repl != null ? repl : w);
            last = m.end();
        }
        out.append(s.substring(last));
        return out.toString();
    }

    /**
     * Known names and places (family list, places, names added with "Fix a name") are written with a
     * capital letter and a possessive apostrophe ("ritas parents" -> "Rita's parents"). Without this, a
     * lower-case name with no apostrophe is often translated as an ordinary word or a different name;
     * capitalised, with the apostrophe, it comes through as the name.
     */
    String markNames(String s, Prepared p) {
        for (CultureDictionary.Entry e : dictionary.getEntries()) {
            if (!(e.isPersonal() || e.category.equals("place"))) continue;
            for (String form : e.english) {
                if (form == null || form.length() < 3 || !Character.isLetter(form.charAt(0))) continue;
                if (dictionary.isPlainEnglish(form.toLowerCase(Locale.US))) continue;   // "Rose", "Bill" in other senses
                String proper = Character.toUpperCase(form.charAt(0)) + form.substring(1);
                boolean endsS = form.toLowerCase(Locale.US).endsWith("s");
                Pattern pat = Pattern.compile("(?<![A-Za-z'\u2019])" + Pattern.quote(form) + (endsS ? "" : "(s(?![A-Za-z'\u2019]))?") + "(?![A-Za-z])",
                        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
                Matcher m = pat.matcher(s);
                StringBuffer b = new StringBuffer();
                boolean found = false;
                while (m.find()) {
                    found = true;
                    boolean possessive = !endsS && m.group(1) != null;
                    m.appendReplacement(b, Matcher.quoteReplacement(possessive ? proper + "'s" : proper));
                }
                m.appendTail(b);
                if (found) {
                    s = b.toString();
                    if (!p.names.contains(e)) p.names.add(e);
                }
            }
        }
        return s;
    }

    /**
     * Puts the right Marathi spelling of names found in the English source into the translation:
     * wrong forms saved with "Fix a name" (and the dictionary's known mis-spellings) are replaced,
     * keeping the case ending (a saved wrong form रिट gives रिटाचे -> रीटाचे).
     */
    static String enforceNames(String t, List<CultureDictionary.Entry> names) {
        if (names == null) return t;
        for (CultureDictionary.Entry e : names) {
            String right = e.mainMarathi();
            if (right == null || right.isEmpty()) continue;
            for (String wrong : e.misheard) {
                if (wrong == null || wrong.isEmpty() || !Romanizer.hasDevanagari(wrong) || wrong.equals(right)) continue;
                String w = wrong;
                // रिट + ा + चे: when the right name ends in ा, absorb a following ा of the wrong stem
                if (right.endsWith("\u093E") && !w.endsWith("\u093E")) {
                    t = Pattern.compile("(?<![\u0900-\u097F])" + Pattern.quote(w + "\u093E")).matcher(t).replaceAll(Matcher.quoteReplacement(right));
                }
                t = Pattern.compile("(?<![\u0900-\u097F])" + Pattern.quote(w)).matcher(t).replaceAll(Matcher.quoteReplacement(right));
            }
            t = respellLike(t, right);
        }
        return t;
    }

    /**
     * mr27: the translator spells a family name its own way (for example महेश -> महीश). A word that starts with the
     * same letter and whose first part has exactly the name's consonants gets the family spelling, keeping
     * any case ending (महीशचे -> महेशचे). Only names with 3+ consonant sounds, so नाना etc. are not touched.
     */
    static String respellLike(String t, String right) {
        String key = CultureDictionary.soundKey(right);
        if (key.length() < 3 || right.length() < 3) return t;
        Matcher m = Pattern.compile("(?<![\u0900-\u097F])[\u0900-\u097F]+").matcher(t);
        StringBuffer b = new StringBuffer();
        while (m.find()) {
            String w = m.group(), out = w;
            if (!w.startsWith(right) && w.charAt(0) == right.charAt(0)) {
                for (int len = Math.min(w.length(), right.length() + 2); len >= right.length() - 1 && len >= 2; len--) {
                    String head = w.substring(0, len);
                    if (CultureDictionary.soundKey(head).equals(key) && CultureDictionary.soundKey(w).startsWith(key)) {
                        out = right + w.substring(len);
                        break;
                    }
                }
            }
            m.appendReplacement(b, Matcher.quoteReplacement(out));
        }
        m.appendTail(b);
        return b.toString();
    }

    private static int indexIgnoreCase(String s, String part) {
        return s.toLowerCase(Locale.US).indexOf(part.toLowerCase(Locale.US));
    }

    /** Makes the sentence end as a question or a statement (Auto: unchanged). */
    public static String applyQuestionMode(String s, String mode) {
        if (s == null || s.isEmpty() || mode == null || QUESTION_AUTO.equals(mode)) return s;
        String t = s.trim();
        if (QUESTION_YES.equals(mode)) {
            while (!t.isEmpty() && ".।!॥".indexOf(t.charAt(t.length() - 1)) >= 0) t = t.substring(0, t.length() - 1).trim();
            if (!t.endsWith("?")) t = t + "?";
            return t;
        }
        // statement: no question marks at all
        t = t.replace('?', '.').replace("..", ".");
        if (!t.endsWith(".") && !t.endsWith("!") && !t.endsWith("।")) t = t + ".";
        return t;
    }

    // ------------------------------------------------------------------ after translation

    /** Rewrites the translator's output (politeness, gender, question mode). */
    public String finishTarget(String target, boolean targetMarathi, String questionMode) {
        return finishTarget(target, targetMarathi, questionMode, null);
    }

    public String finishTarget(String target, boolean targetMarathi, String questionMode, Prepared prepared) {
        if (target == null) return null;
        String t = target;
        if (targetMarathi) t = LoanWords.restore(t, prepared == null ? null : prepared.loanTerms);
        if (targetMarathi && prepared != null && !prepared.sourceQuoted)   // mr27: quotes the translator added around names
            t = t.replaceAll("\\s?['\"“”‘’]\\s*([\\u0900-\\u097F][^'\"“”‘’]{0,40}?)\\s*['\"“”‘’]", " $1").replaceAll("\\s{2,}", " ").replaceAll(" ([.,!?;:।])", "$1").trim();
        if (targetMarathi && prepared != null) t = enforceNames(t, prepared.names);
        if (targetMarathi && prepared != null) t = exclusiveWe(prepared.sourceEnglish, t);
        if (targetMarathi) t = MR_PAIR.matcher(t).replaceAll("$1-$2");   // "आई - वडील" -> "आई-वडील"
        if (targetMarathi) t = MR_APP.matcher(t).replaceAll("ॲप");         // mr23: "app" came out as एप
        if (targetMarathi) {
            t = Politeness.apply(t, settings.politeness, settings.listenerWoman);
            t = Politeness.speakerGender(t, settings.speakerWoman);
        }
        if (!targetMarathi) t = finishEnglishFromMarathi(t, prepared);
        if (!QUESTION_AUTO.equals(questionMode)) t = applyQuestionMode(t, questionMode);
        if (prepared != null && !prepared.urls.isEmpty()) t = (t + " " + String.join(" ", prepared.urls)).trim();
        return t;
    }

    private static final Pattern MR_QUESTION_WORD = Pattern.compile("(?<![\\u0900-\\u097F])(काय|कुठे|कुठं|कुठून|कधी|कोण|कोणी|कुणी|कोणाला|कुणाला|कोणता|कोणती|कोणते|कोणत्या|किती|कसा|कशी|कसे|कसं|कशाला|कशासाठी|कशाने|कुठला|कुठली|कुठले)(?![\\u0900-\\u097F])");
    private static final Pattern MR_FINAL_KA = Pattern.compile("(?<![\\u0900-\\u097F])(का|ना)\\s*[?.!।]*\\s*$");
    private static final Pattern EN_QUESTION_START = Pattern.compile("^(what|where|when|who|whom|whose|why|how|which|is|are|am|was|were|do|does|did|can|could|will|would|shall|should|may|might|have|has|had)\\b", Pattern.CASE_INSENSITIVE);

    /** True / false when the Marathi text clearly is / is not a question; null when unclear. */
    static Boolean marathiLooksQuestion(String mr) {
        String t = mr.trim();
        if (t.endsWith("?")) return true;
        Matcher m = MR_FINAL_KA.matcher(t);
        if (m.find()) return m.group(1).equals("का") ? Boolean.TRUE : null;   // final ना is usually a tag
        if (MR_QUESTION_WORD.matcher(t).find()) return null;                  // काय/कसा also in statements
        return false;
    }

    static boolean englishIsQuestion(String en) {
        String t = en.trim();
        return t.endsWith("?");
    }

    /**
     * Builds notes, warnings and options for one translated message.
     * @param recognised the recogniser's text (or the typed text)
     * @param sent       the text that was sent to the translator (after rewrites)
     */
    public Annotation annotate(String recognised, String sent, boolean sourceMarathi, String target, boolean fromSpeech,
                               double score, String questionMode, Prepared prepared) {
        Annotation a = new Annotation();
        a.sourceLanguage = sourceMarathi ? "mr" : "en";
        a.targetLanguage = sourceMarathi ? "en" : "mr";
        a.recognisedText = recognised == null ? "" : recognised;
        a.sentSource = sent == null ? "" : sent;
        a.fromSpeech = fromSpeech;
        a.recognitionScore = score;
        String marathi = sourceMarathi ? sent : target;
        String english = sourceMarathi ? target : sent;
        if (settings.romanise) {
            if (sourceMarathi && Romanizer.hasDevanagari(sent)) a.romanSource = Romanizer.romanize(sent);
            if (!sourceMarathi && Romanizer.hasDevanagari(target)) a.romanTarget = Romanizer.romanize(target);
        }
        if (prepared != null) a.notes.addAll(prepared.notes);

        // ---- dictionary notes
        List<CultureDictionary.Hit> mrHits = dictionary.findMarathi(marathi == null ? "" : marathi);
        List<CultureDictionary.Hit> enHits = dictionary.findEnglish(english == null ? "" : english);
        if (settings.notes) {
            Set<CultureDictionary.Entry> seen = new HashSet<>();
            List<CultureDictionary.Hit> all = new ArrayList<>(mrHits);
            for (CultureDictionary.Hit h : enHits) {
                // English side: only terms that are not ordinary English (Diwali, lakh, Talathi), never places
                if (h.entry.category.equals("place") || dictionary.isPlainEnglish(h.form)) continue;
                all.add(h);
            }
            int added = 0;
            for (CultureDictionary.Hit h : all) {
                CultureDictionary.Entry e = h.entry;
                if (e.quiet || e.note.isEmpty() || !seen.add(e) || notedThisSession.contains(e)) continue;
                if (e.category.equals("idiom") && !e.plain.isEmpty()) continue;   // English idioms are handled above
                if (e.category.equals("misheard")) continue;
                if (added >= settings.maxNotes) break;
                String head = sourceMarathi || e.mainEnglish().isEmpty() ? h.matched : e.mainEnglish();
                String name = e.mainEnglish().isEmpty() ? h.matched : e.mainEnglish() + (Romanizer.hasDevanagari(h.matched) ? "" : "");
                a.notes.add((e.category.equals("idiom") ? h.matched + ": " : capitalise(name) + ": ") + e.note);
                notedThisSession.add(e);
                if (!e.noteMarathi.isEmpty() && !sourceMarathi) a.notesMarathi.add(e.mainMarathi() + ": " + e.noteMarathi);
                added++;
                if (head == null) break;
            }
            // sensitive topics: one reminder
            for (CultureDictionary.Hit h : all) {
                if (h.entry.category.equals("sensitive")) {
                    a.warn("sensitive", "Important topic: " + h.entry.note + ".", "महत्त्वाचा विषय: नावे आणि आकडे पुन्हा तपासा.");
                    break;
                }
            }
        }

        // ---- numbers
        List<NumberCheck.Amount> srcAmounts = NumberCheck.find(sent, sourceMarathi);
        List<NumberCheck.Amount> tgtAmounts = NumberCheck.find(target, !sourceMarathi);
        for (String n : NumberCheck.notes(sourceMarathi ? srcAmounts : tgtAmounts)) a.notes.add(n);
        if (!sourceMarathi) {
            for (NumberCheck.Amount am : srcAmounts) {
                if (am.value >= 1e5 && !am.indianUnit) a.notesMarathi.add(am.text + " = " + NumberCheck.indianWords(am.value));
            }
        }
        List<NumberCheck.Amount> missing = NumberCheck.missing(srcAmounts, tgtAmounts);
        if (!missing.isEmpty()) {
            StringBuilder b = new StringBuilder();
            for (NumberCheck.Amount m : missing) b.append(b.length() > 0 ? ", " : "").append(m.text.trim());
            a.warn("number_missing", "Check the number: " + b + " is not in the translation.", "आकडा तपासा: " + b + " भाषांतरात नाही.");
        }

        // ---- untranslated words, loops, empty output
        if (sourceMarathi && Romanizer.hasDevanagari(target)) {
            a.warn("untranslated", "Some words were left untranslated.", "काही शब्दांचे भाषांतर झाले नाही.");
        }
        if (looksLooped(target)) {
            a.warn("loop", "The translation repeats itself; part of it may be wrong.", "भाषांतरात तेच तेच शब्द आले; कृपया पुन्हा सांगा.");
        }
        int srcWords = wordCount(sent), tgtWords = wordCount(target);
        if (srcWords >= 6 && tgtWords <= 1) {
            a.warn("too_short", "The translation is much shorter than what was said.", "भाषांतर खूप छोटे आले; कृपया पुन्हा सांगा.");
        }

        // ---- names and places that went missing (Marathi -> English)
        if (sourceMarathi) {
            for (CultureDictionary.Hit h : mrHits) {
                CultureDictionary.Entry e = h.entry;
                if (!(e.isPersonal() || e.category.equals("place")) || e.english.length == 0) continue;
                if (!englishMentions(target, e)) {
                    a.warn("name_missing", "\"" + e.mainEnglish() + "\" (" + h.matched + ") may be missing from the translation.",
                            "\"" + h.matched + "\" हे नाव भाषांतरात आले नसेल.");
                }
            }
        }

        // ---- did you mean: known dictation errors and sound-alike names (speech only)
        if (sourceMarathi && fromSpeech) {
            for (CultureDictionary.Hit h : dictionary.findMisheard(sent)) {
                String right = h.entry.mainMarathi();
                if (right.isEmpty() || h.matched.equals(right)) continue;
                if (dictionary.isCommonWord(h.matched)) continue;   // a real word (मित्र, पुणे): too many false alarms
                a.addOption(new Annotation.Option(Annotation.OPT_REPLACE_SOURCE, "Did you mean " + right + " (" + h.entry.mainEnglish() + ")?",
                        h.matched, right));
                if (!a.flags.contains("misheard")) a.flags.add("misheard");
            }
            for (CultureDictionary.Hit h : dictionary.findSoundAlikes(sent, known())) {
                if (!h.entry.isPersonal()) continue;   // places and common words: too many false alarms
                String right = h.entry.mainMarathi();
                a.addOption(new Annotation.Option(Annotation.OPT_REPLACE_SOURCE, "Did you mean " + right + " (" + h.entry.mainEnglish() + ")?",
                        h.matched, right));
                if (!a.flags.contains("sound_alike")) a.flags.add("sound_alike");
            }
        }

        // ---- question or statement (Auto mode only: the user did not say)
        if (QUESTION_AUTO.equals(questionMode)) {
            // Marathi -> English: no automatic guess. Tested on 198 family lines, "was it a statement?"
            // was right 1 time in 15; the Auto / Question / Statement switch covers it instead.
            if (!sourceMarathi) {
                boolean enQ = englishIsQuestion(sent);
                Boolean mrQ = marathiLooksQuestion(target);
                if (enQ && Boolean.FALSE.equals(mrQ)) {
                    a.addOption(new Annotation.Option(Annotation.OPT_QUESTION, "Make it a question", "", ""));
                    a.flags.add("question_lost");
                }
            }
        }

        // ---- kinship choices (English -> Marathi)
        if (!sourceMarathi) {
            for (String term : Kinship.findAmbiguous(sent)) {
                for (Kinship.Choice c : Kinship.choices(term)) {
                    a.addOption(new Annotation.Option(Annotation.OPT_KIN, term + " = " + c.marathi + " (" + c.english + ")", term, c.marathi));
                }
                a.flags.add("kin_" + term);
            }
        }
        return a;
    }

    /** The English text mentions the entry's English name (or something spelled close to it). */
    static boolean englishMentions(String english, CultureDictionary.Entry e) {
        if (english == null) return false;
        String low = english.toLowerCase(Locale.US);
        for (String f : e.english) {
            if (low.contains(f.toLowerCase(Locale.US))) return true;
        }
        // loose: same consonant skeleton within one edit (Shivajinagar / Shivajingar)
        for (String w : low.split("[^a-z]+")) {
            if (w.length() < 4) continue;
            for (String f : e.english) {
                for (String fw : f.toLowerCase(Locale.US).split("[^a-z]+")) {
                    if (fw.length() < 4) continue;
                    if (CultureDictionary.withinOne(latinKey(w), latinKey(fw))) return true;
                }
            }
        }
        return false;
    }

    static String latinKey(String w) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < w.length(); i++) {
            char c = w.charAt(i);
            if ("aeiouyhw".indexOf(c) >= 0 && i > 0) continue;
            char k = c;
            if (c == 'b') k = 'p';
            else if (c == 'd') k = 't';
            else if (c == 'g' || c == 'q' || c == 'c') k = 'k';
            else if (c == 'z') k = 'j';
            else if (c == 'v') k = 'w';
            if (b.length() == 0 || b.charAt(b.length() - 1) != k) b.append(k);
        }
        return b.toString();
    }

    /** The same 1-6 words three times in a row, or the translator's own loop warning. */
    static boolean looksLooped(String t) {
        if (t == null) return false;
        if (t.contains("\u26A0")) return true;   // the translator's own loop guard
        String[] w = t.toLowerCase(Locale.US).replaceAll("[^\\p{L}\\p{N}\\s]", " ").trim().split("\\s+");
        for (int n = 1; n <= 6; n++) {
            for (int i = 0; i + 3 * n <= w.length; i++) {
                boolean same = true;
                for (int k = 0; k < n && same; k++) {
                    same = w[i + k].equals(w[i + n + k]) && w[i + k].equals(w[i + 2 * n + k]);
                }
                if (same && (n > 1 || w[i].length() > 2)) return true;
            }
        }
        return false;
    }

    static int wordCount(String s) {
        if (s == null) return 0;
        String t = s.trim();
        return t.isEmpty() ? 0 : t.split("\\s+").length;
    }

    private static String capitalise(String s) {
        if (s == null || s.isEmpty()) return s;
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    // ------------------------------------------------------------------ round trip

    /** chrF (character n-grams 1-6, beta 2), 0-100: how close the back-translation is to the original. */
    public static double chrF(String hypothesis, String reference) {
        String h = hypothesis == null ? "" : hypothesis.replaceAll("\\s+", "");
        String r = reference == null ? "" : reference.replaceAll("\\s+", "");
        if (h.isEmpty() || r.isEmpty()) return 0;
        double precSum = 0, recSum = 0;
        int orders = 0;
        for (int n = 1; n <= 6; n++) {
            Map<String, Integer> hc = ngrams(h, n), rc = ngrams(r, n);
            int ht = 0, rt = 0, match = 0;
            for (int v : hc.values()) ht += v;
            for (int v : rc.values()) rt += v;
            if (ht == 0 || rt == 0) continue;
            for (Map.Entry<String, Integer> e : hc.entrySet()) {
                Integer c = rc.get(e.getKey());
                if (c != null) match += Math.min(c, e.getValue());
            }
            precSum += (double) match / ht;
            recSum += (double) match / rt;
            orders++;
        }
        if (orders == 0) return 0;
        double p = precSum / orders, rc = recSum / orders;
        if (p + rc == 0) return 0;
        double beta2 = 4;
        return 100 * (1 + beta2) * p * rc / (beta2 * p + rc);
    }

    private static Map<String, Integer> ngrams(String s, int n) {
        Map<String, Integer> m = new HashMap<>();
        for (int i = 0; i + n <= s.length(); i++) {
            String g = s.substring(i, i + n);
            Integer c = m.get(g);
            m.put(g, c == null ? 1 : c + 1);
        }
        return m;
    }

    /** Adds the round-trip warning when the back-translation is far from what was said. */
    public static boolean addRoundTrip(Annotation a, String original, String backTranslation) {
        double score = chrF(backTranslation, original);
        if (original == null || original.trim().split("\\s+").length < ROUND_TRIP_MIN_WORDS) return false;
        if (score < ROUND_TRIP_THRESHOLD) {
            a.warn("round_trip", "Translated back, this came out quite different, so the meaning may be off. Ask them to say it another way.",
                    "उलट भाषांतर वेगळे आले, अर्थ चुकला असेल. कृपया वेगळ्या शब्दांत सांगा.");
            return true;
        }
        return false;
    }
}

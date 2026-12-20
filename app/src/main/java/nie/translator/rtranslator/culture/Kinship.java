/*
 * RTranslator Marathi (mr19): kinship picker.
 *
 * English "uncle", "aunt", "cousin", "brother-in-law"... each cover several Marathi words that
 * say exactly which side of the family the person is on. When English text has one of them, the
 * message offers the Marathi choices; picking one puts that word into the Marathi translation.
 *
 * Licensed under the Apache License, Version 2.0.
 */

package nie.translator.rtranslator.culture;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class Kinship {
    /** One choice: the Marathi word and what it means in English. */
    public static class Choice {
        public final String marathi;
        public final String english;

        Choice(String marathi, String english) {
            this.marathi = marathi;
            this.english = english;
        }
    }

    private static final Map<String, Choice[]> TERMS = new LinkedHashMap<>();

    static {
        TERMS.put("brother-in-law", new Choice[]{new Choice("दाजी", "sister's husband"), new Choice("मेहुणा", "wife's brother"),
                new Choice("दीर", "husband's younger brother"), new Choice("भावजी", "husband's elder brother / sister's husband")});
        TERMS.put("sister-in-law", new Choice[]{new Choice("वहिनी", "brother's wife"), new Choice("नणंद", "husband's sister"),
                new Choice("मेहुणी", "wife's sister"), new Choice("जाऊ", "husband's brother's wife")});
        TERMS.put("uncle", new Choice[]{new Choice("मामा", "mother's brother"), new Choice("काका", "father's brother"),
                new Choice("मावसा", "mother's sister's husband"), new Choice("आतोबा", "father's sister's husband")});
        TERMS.put("aunt", new Choice[]{new Choice("मावशी", "mother's sister"), new Choice("आत्या", "father's sister"),
                new Choice("काकू", "father's brother's wife"), new Choice("मामी", "mother's brother's wife")});
        TERMS.put("auntie", TERMS.get("aunt"));
        TERMS.put("cousin", new Choice[]{new Choice("चुलत भाऊ", "father's brother's son"), new Choice("चुलत बहीण", "father's brother's daughter"),
                new Choice("मामे भाऊ", "mother's brother's son"), new Choice("मामे बहीण", "mother's brother's daughter"),
                new Choice("आते भाऊ", "father's sister's son"), new Choice("आते बहीण", "father's sister's daughter"),
                new Choice("मावस भाऊ", "mother's sister's son"), new Choice("मावस बहीण", "mother's sister's daughter")});
        TERMS.put("nephew", new Choice[]{new Choice("पुतण्या", "brother's son"), new Choice("भाचा", "sister's son")});
        TERMS.put("niece", new Choice[]{new Choice("पुतणी", "brother's daughter"), new Choice("भाची", "sister's daughter")});
    }

    private static final Map<String, String[]> EXTRA = new LinkedHashMap<>();

    static {
        EXTRA.put("uncle", new String[]{"काकांचा", "मामांचा"});
        EXTRA.put("aunt", new String[]{"काकी"});
        EXTRA.put("auntie", new String[]{"काकी"});
        EXTRA.put("brother-in-law", new String[]{"मेहुणे", "भाऊजी"});
        EXTRA.put("sister-in-law", new String[]{"भावजय"});
        EXTRA.put("cousin", new String[]{"चुलतभाऊ", "चुलतबहीण", "भाऊ", "बहीण"});
        EXTRA.put("nephew", new String[]{});
        EXTRA.put("niece", new String[]{});
    }

    private static final Pattern WORDS;

    static {
        StringBuilder b = new StringBuilder("(?<![\\p{L}])(");
        boolean first = true;
        for (String t : TERMS.keySet()) {
            if (!first) b.append('|');
            b.append(Pattern.quote(t));
            first = false;
        }
        b.append(")(s)?(?![\\p{L}])");
        WORDS = Pattern.compile(b.toString(), Pattern.CASE_INSENSITIVE);
    }

    private Kinship() {
    }

    /** Ambiguous kin words in an English text, in order, without repeats. */
    public static List<String> findAmbiguous(String english) {
        List<String> out = new ArrayList<>();
        if (english == null) return out;
        Matcher m = WORDS.matcher(english);
        while (m.find()) {
            String t = m.group(1).toLowerCase(Locale.US);
            if (t.equals("auntie")) t = "aunt";
            if (!out.contains(t)) out.add(t);
        }
        return out;
    }

    public static Choice[] choices(String term) {
        return TERMS.get(term);
    }

    /**
     * Puts the chosen Marathi kin word into a Marathi translation: replaces whichever word of the
     * same group the translator used (keeping its case ending), or adds the choice in brackets.
     */
    public static String applyChoice(String marathi, String term, String chosen) {
        Choice[] group = TERMS.get(term);
        if (group == null || marathi == null) return marathi;
        // all Marathi words the translator might have used for this English word, longest first
        List<String> candidates = new ArrayList<>();
        for (Choice c : group) candidates.add(c.marathi);
        // other words the translator uses for the same English word (only this group, never another relative)
        String[] extra = EXTRA.containsKey(term) ? EXTRA.get(term) : new String[0];
        for (String x : extra) if (!candidates.contains(x)) candidates.add(x);
        candidates.sort((a, b) -> b.length() - a.length());
        for (String c : candidates) {
            if (c.equals("भाऊ") || c.equals("बहीण")) {
                if (!term.equals("cousin")) continue;
            }
            int idx = indexOfWord(marathi, c);
            if (idx >= 0) {
                int end = idx + c.length();
                String rest = marathi.substring(end);
                // a case ending inside the same word (मामाला, भाच्याला) needs the oblique form
                boolean suffixed = !rest.isEmpty() && CultureDictionary.isWordChar(rest.charAt(0));
                return marathi.substring(0, idx) + (suffixed ? oblique(chosen) : chosen) + rest;
            }
            // oblique stem in the translation: मेहुण्याने, भाच्याला
            if (OBLIQUE_YA.contains(c)) {
                String stem = oblique(c);
                int i2 = indexOfWord(marathi, stem);
                if (i2 >= 0) return marathi.substring(0, i2) + oblique(chosen) + marathi.substring(i2 + stem.length());
            }
        }
        return marathi + " (" + chosen + ")";
    }

    /** Kin words whose final ा becomes ्या before a case ending (भाचा -> भाच्याला); मामा, काका keep ा. */
    private static final java.util.Set<String> OBLIQUE_YA = new java.util.HashSet<>(java.util.Arrays.asList("भाचा", "मेहुणा"));

    private static String oblique(String word) {
        if (OBLIQUE_YA.contains(word)) return word.substring(0, word.length() - 1) + "्या";
        return word;
    }

    private static int indexOfWord(String s, String w) {
        int from = 0;
        while (true) {
            int i = s.indexOf(w, from);
            if (i < 0) return -1;
            boolean startOk = i == 0 || !CultureDictionary.isWordChar(s.charAt(i - 1));
            if (startOk) return i;
            from = i + 1;
        }
    }
}

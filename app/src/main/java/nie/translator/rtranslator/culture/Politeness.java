/*
 * RTranslator Marathi (mr19): politeness level and speaker gender for English -> Marathi.
 *
 * Marathi "you" has three levels: तू (close: children, siblings, friends), तुम्ही (respectful:
 * elders, in-laws, first meetings) and आपण (very formal). The translator mostly gives तुम्ही but
 * sometimes तू, and mixes masculine and feminine verb forms for "I". These rules rewrite the
 * Marathi output to the chosen level and to the English speaker's gender. They work on whole
 * words only and leave anything they don't recognise unchanged.
 *
 * Licensed under the Apache License, Version 2.0.
 */

package nie.translator.rtranslator.culture;

import java.util.HashMap;
import java.util.Map;

public final class Politeness {
    public static final String AUTO = "auto";
    public static final String RESPECTFUL = "respectful";   // तुम्ही (default)
    public static final String CLOSE = "close";             // तू
    public static final String FORMAL = "formal";           // आपण

    private Politeness() {
    }

    private static final Map<String, String> TU_TO_TUMHI = new HashMap<>();
    private static final Map<String, String> TUMHI_TO_APAN = new HashMap<>();
    private static final Map<String, String> IMPERATIVE_SG_TO_PL = new HashMap<>();
    private static final Map<String, String> IMPERATIVE_PL_TO_SG = new HashMap<>();
    private static final Map<String, String> FUTURE_STEM_SG_TO_PL = new HashMap<>();

    static {
        String[][] p = {{"तू", "तुम्ही"}, {"तुला", "तुम्हाला"}, {"तुझा", "तुमचा"}, {"तुझी", "तुमची"}, {"तुझे", "तुमचे"}, {"तुझं", "तुमचं"},
                {"तुझ्या", "तुमच्या"}, {"तूच", "तुम्हीच"}, {"तुलाच", "तुम्हालाच"}, {"तुझ्याकडे", "तुमच्याकडे"}, {"तुझ्याशी", "तुमच्याशी"},
                {"तुझ्यासाठी", "तुमच्यासाठी"}, {"तुझ्याबरोबर", "तुमच्याबरोबर"}, {"तुझ्यामुळे", "तुमच्यामुळे"}, {"तुझ्याकडून", "तुमच्याकडून"},
                {"तुझ्यावर", "तुमच्यावर"}, {"तुझ्याबद्दल", "तुमच्याबद्दल"}, {"तुझ्यासोबत", "तुमच्यासोबत"}, {"तुझ्यापेक्षा", "तुमच्यापेक्षा"},
                {"आहेस", "आहात"}, {"नाहीस", "नाही"}, {"होतास", "होता"}, {"होतीस", "होता"}, {"नकोस", "नका"}, {"हवंयस", "हवंय"}};
        for (String[] x : p) TU_TO_TUMHI.put(x[0], x[1]);
        String[][] a = {{"तुम्ही", "आपण"}, {"तुम्हाला", "आपल्याला"}, {"तुमचा", "आपला"}, {"तुमची", "आपली"}, {"तुमचे", "आपले"}, {"तुमचं", "आपलं"},
                {"तुमच्या", "आपल्या"}, {"तुम्हीच", "आपणच"}, {"तुमच्याकडे", "आपल्याकडे"}, {"तुमच्याशी", "आपल्याशी"}, {"तुमच्यासाठी", "आपल्यासाठी"},
                {"तुमच्याबरोबर", "आपल्याबरोबर"}, {"तुमच्यामुळे", "आपल्यामुळे"}, {"तुमच्याकडून", "आपल्याकडून"}, {"तुमच्यावर", "आपल्यावर"},
                {"तुमच्याबद्दल", "आपल्याबद्दल"}, {"तुमच्यासोबत", "आपल्यासोबत"}};
        for (String[] x : a) TUMHI_TO_APAN.put(x[0], x[1]);
        String[][] imp = {{"बस", "बसा"}, {"ये", "या"}, {"सांग", "सांगा"}, {"दे", "द्या"}, {"घे", "घ्या"}, {"थांब", "थांबा"}, {"ऐक", "ऐका"},
                {"कर", "करा"}, {"बघ", "बघा"}, {"पाहा", "पाहा"}, {"चल", "चला"}, {"विचार", "विचारा"}, {"ठेव", "ठेवा"}, {"आण", "आणा"},
                {"बोल", "बोला"}, {"लिही", "लिहा"}, {"वाच", "वाचा"}, {"ऊठ", "उठा"}, {"झोप", "झोपा"}, {"जेव", "जेवा"}, {"पी", "प्या"},
                {"हो", "व्हा"}, {"लक्ष दे", "लक्ष द्या"}, {"काळजी घे", "काळजी घ्या"}, {"माफ कर", "माफ करा"}, {"समजून घे", "समजून घ्या"},
                {"धाव", "धावा"}, {"उचल", "उचला"}, {"शिक", "शिका"}, {"भेट", "भेटा"}, {"फिर", "फिरा"}, {"हस", "हसा"}};
        for (String[] x : imp) {
            IMPERATIVE_SG_TO_PL.put(x[0], x[1]);
            IMPERATIVE_PL_TO_SG.put(x[1], x[0]);
        }
        // future 2sg stem -> 2pl form: करशील -> कराल
        String[][] f = {{"ये", "याल"}, {"जा", "जाल"}, {"घे", "घ्याल"}, {"दे", "द्याल"}, {"खा", "खाल"}, {"पी", "प्याल"}, {"हो", "व्हाल"},
                {"कर", "कराल"}, {"बस", "बसाल"}, {"सांग", "सांगाल"}, {"थांब", "थांबाल"}, {"बघ", "बघाल"}, {"पाह", "पाहाल"}, {"राह", "राहाल"},
                {"बोल", "बोलाल"}, {"ऐक", "ऐकाल"}, {"आण", "आणाल"}, {"ठेव", "ठेवाल"}, {"भेट", "भेटाल"}, {"शिक", "शिकाल"}, {"जेव", "जेवाल"},
                {"झोप", "झोपाल"}, {"विसर", "विसराल"}, {"मिळव", "मिळवाल"}, {"शक", "शकाल"}};
        for (String[] x : f) FUTURE_STEM_SG_TO_PL.put(x[0], x[1]);
    }

    /**
     * Rewrites Marathi output to the chosen politeness level.
     * @param listenerWoman gender of the person spoken to (for तू verb forms)
     */
    public static String apply(String marathi, String level, boolean listenerWoman) {
        if (marathi == null || marathi.isEmpty() || level == null || AUTO.equals(level)) return marathi;
        if (CLOSE.equals(level)) return toClose(marathi, listenerWoman);
        String r = toRespectful(marathi);
        if (FORMAL.equals(level)) r = mapWords(r, TUMHI_TO_APAN);
        return r;
    }

    /** तू forms -> तुम्ही forms. */
    static String toRespectful(String s) {
        StringBuilder out = new StringBuilder();
        java.util.List<int[]> toks = CultureDictionary.tokens(s);
        int last = 0;
        boolean hasTu = false;
        for (int[] t : toks) {
            String w = s.substring(t[0], t[1]);
            if (w.startsWith("तू") || w.startsWith("तुझ") || w.startsWith("तुला")) hasTu = true;
        }
        for (int k = 0; k < toks.size(); k++) {
            int[] t = toks.get(k);
            String w = s.substring(t[0], t[1]);
            String r = TU_TO_TUMHI.get(w);
            if (r == null && w.startsWith("तुझ्या")) r = "तुमच्या" + w.substring("तुझ्या".length());
            if (r == null && hasTu) r = verbSgToPl(w, isClauseEnd(s, t[1]));
            out.append(s, last, t[0]).append(r != null ? r : w);
            last = t[1];
        }
        out.append(s.substring(last));
        return out.toString();
    }

    /** 2nd person singular verb -> respectful plural; null when not a recognised form. */
    static String verbSgToPl(String w, boolean clauseEnd) {
        if (w.length() > 3 && (w.endsWith("तोस") || w.endsWith("तेस"))) return w.substring(0, w.length() - 3) + "ता";
        if (w.length() > 4 && (w.endsWith("तोयस") || w.endsWith("तेयस"))) return w.substring(0, w.length() - 4) + "ताय";
        if (w.length() > 3 && (w.endsWith("लास") || w.endsWith("लीस"))) return w.substring(0, w.length() - 3) + "लात";
        if (w.length() > 3 && w.endsWith("शील")) {
            String stem = w.substring(0, w.length() - 3);
            String f = FUTURE_STEM_SG_TO_PL.get(stem);
            if (f != null) return f;
        }
        if (clauseEnd) {
            String p = IMPERATIVE_SG_TO_PL.get(w);
            if (p != null) return p;
        }
        return null;
    }

    /** तुम्ही/आपण forms -> तू forms. */
    static String toClose(String s, boolean woman) {
        java.util.Map<String, String> back = new HashMap<>();
        for (Map.Entry<String, String> e : TU_TO_TUMHI.entrySet()) {
            if (e.getKey().equals("होतीस") || e.getKey().equals("नाहीस")) continue;
            back.put(e.getValue(), e.getKey());
        }
        back.put("होता", woman ? "होतीस" : "होतास");
        for (Map.Entry<String, String> e : TUMHI_TO_APAN.entrySet()) {
            String tu = back.get(e.getKey());
            if (tu != null) back.put(e.getValue(), tu);
        }
        java.util.List<int[]> toks = CultureDictionary.tokens(s);
        boolean hasYou = false;
        for (int[] t : toks) {
            String w = s.substring(t[0], t[1]);
            if (w.startsWith("तुम्ह") || w.startsWith("तुमच") || w.equals("आपण") || w.startsWith("आपल्याला")) hasYou = true;
        }
        StringBuilder out = new StringBuilder();
        int last = 0;
        for (int k = 0; k < toks.size(); k++) {
            int[] t = toks.get(k);
            String w = s.substring(t[0], t[1]);
            String r = null;
            if (w.equals("होता")) {
                r = hasYou ? back.get(w) : null;
            } else if (w.equals("आपण") || w.equals("आपल्या") || w.equals("आपला") || w.equals("आपली") || w.equals("आपले")) {
                r = null;   // आपण is also the inclusive "we": leave it
            } else {
                r = back.get(w);
            }
            if (r == null && w.startsWith("तुमच्या")) r = "तुझ्या" + w.substring("तुमच्या".length());
            if (r == null) r = verbPlToSg(w, woman, isClauseEnd(s, t[1]), hasYou);
            out.append(s, last, t[0]).append(r != null ? r : w);
            last = t[1];
        }
        out.append(s.substring(last));
        return out.toString();
    }

    static String verbPlToSg(String w, boolean woman, boolean clauseEnd, boolean hasYou) {
        if (w.equals("आहात")) return "आहेस";
        if (w.equals("नका")) return "नकोस";
        if (w.length() > 3 && w.endsWith("लात")) return w.substring(0, w.length() - 3) + (woman ? "लीस" : "लास");
        if (w.length() > 3 && w.endsWith("ताय")) return w.substring(0, w.length() - 3) + (woman ? "तेयस" : "तोयस");
        for (Map.Entry<String, String> e : FUTURE_STEM_SG_TO_PL.entrySet()) {
            if (w.equals(e.getValue())) return e.getKey() + "शील";
        }
        if (clauseEnd) {
            String sg = IMPERATIVE_PL_TO_SG.get(w);
            if (sg != null) return sg;
            // present 2pl at the end of a question/sentence: करता का? -> करतोस का?
            if (hasYou && w.length() > 2 && w.endsWith("ता") && !w.equals("होता") && !w.equals("आता") && !w.equals("कोणता") && !w.equals("असता")) {
                return w.substring(0, w.length() - 2) + (woman ? "तेस" : "तोस");
            }
        }
        return null;
    }

    /** The word is followed only by punctuation, का/ना tags or the end of the text. */
    static boolean isClauseEnd(String s, int end) {
        int i = end;
        while (i < s.length() && s.charAt(i) == ' ') i++;
        if (i >= s.length()) return true;
        char c = s.charAt(i);
        if (c == '.' || c == '?' || c == '!' || c == ',' || c == '।' || c == ';') return true;
        if (s.startsWith("का", i) || s.startsWith("ना", i)) {
            int j = i + 2;
            return j >= s.length() || !CultureDictionary.isWordChar(s.charAt(j));
        }
        return false;
    }

    private static String mapWords(String s, Map<String, String> map) {
        StringBuilder out = new StringBuilder();
        int last = 0;
        for (int[] t : CultureDictionary.tokens(s)) {
            String w = s.substring(t[0], t[1]);
            String r = map.get(w);
            if (r == null && w.startsWith("तुमच्या")) r = "आपल्या" + w.substring("तुमच्या".length());
            out.append(s, last, t[0]).append(r != null ? r : w);
            last = t[1];
        }
        out.append(s.substring(last));
        return out.toString();
    }

    /**
     * Makes "I" verb forms match the English speaker's gender, in sentences with मी.
     * Masculine: गेलो, करतो, करतोय; feminine: गेले, करते, करतेय.
     */
    public static String speakerGender(String s, boolean woman) {
        if (s == null) return null;
        java.util.List<int[]> toks = CultureDictionary.tokens(s);
        // work clause by clause: only clauses whose subject is मी
        StringBuilder out = new StringBuilder();
        int last = 0;
        boolean inMi = false;
        for (int k = 0; k < toks.size(); k++) {
            int[] t = toks.get(k);
            // a clause boundary resets the subject
            String between = s.substring(last, t[0]);
            if (between.contains(".") || between.contains("?") || between.contains("!") || between.contains(",") || between.contains("।")) inMi = false;
            String w = s.substring(t[0], t[1]);
            String r = null;
            if (w.equals("मी")) inMi = true;
            else if (w.equals("तो") || w.equals("ती") || w.equals("ते") || w.equals("तुम्ही") || w.equals("तू") || w.equals("आम्ही") || w.equals("आपण")) inMi = false;
            else if (inMi) r = woman ? mascToFem(w) : femToMasc(w);
            out.append(s, last, t[0]).append(r != null ? r : w);
            last = t[1];
        }
        out.append(s.substring(last));
        return out.toString();
    }

    // Past tense agrees with the subject only for intransitive verbs (मी गेलो / गेले); transitive past
    // agrees with the object (मी केले, मी सांगितले), so only these stems are changed.
    private static final java.util.Set<String> INTRANSITIVE_PAST = new java.util.HashSet<>(java.util.Arrays.asList(
            "गे", "आ", "थक", "बस", "उठ", "झोप", "पोहोच", "पोचल", "निघा", "निघ", "राहि", "हस", "रड", "घाबर", "चुक", "विसर", "जेव",
            "पड", "फिर", "नाच", "धाव", "थांब", "भेट", "शिक", "जाग", "उतर", "चढ", "बोल", "समज", "दम", "हरव", "जिंक", "हर", "पळ",
            "खेळ", "झा", "रमल", "कंटाळ", "आजारी पड", "वाच", "लाज", "रागाव", "घाबर", "हरख", "पोहच", "निजल", "परत आ", "परत"));

    private static boolean intransitivePast(String w, String ending) {
        if (!w.endsWith(ending) || w.length() <= ending.length()) return false;
        return INTRANSITIVE_PAST.contains(w.substring(0, w.length() - ending.length()));
    }

    private static String mascToFem(String w) {
        if (intransitivePast(w, "लो")) return w.substring(0, w.length() - 2) + "ले";
        if (w.length() > 3 && w.endsWith("तोय")) return w.substring(0, w.length() - 3) + "तेय";
        if (w.length() > 2 && w.endsWith("तो") && !w.equals("तो")) return w.substring(0, w.length() - 2) + "ते";
        if (w.equals("होतो")) return "होते";
        return null;
    }

    private static String femToMasc(String w) {
        if (intransitivePast(w, "ले")) return w.substring(0, w.length() - 2) + "लो";
        if (w.length() > 3 && w.endsWith("तेय")) return w.substring(0, w.length() - 3) + "तोय";
        if (w.length() > 2 && w.endsWith("ते") && !w.equals("ते") && !w.equals("होते")) return w.substring(0, w.length() - 2) + "तो";
        if (w.equals("होते")) return "होतो";
        return null;
    }
}

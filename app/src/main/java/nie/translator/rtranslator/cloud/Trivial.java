/*
 * Gappa mr112 (Claude translates everything; the phone's own translator is the fallback): the few messages that
 * never need Claude. A fixed list BY WORD, not by length: "no", "नाही" and numbers are short but matter, so they
 * still go to Claude. Each entry has a fixed translation, so the offline model isn't asked either.
 * Licensed under the Apache License, Version 2.0.
 */
package nie.translator.rtranslator.cloud;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

public final class Trivial {
    private static final Map<String, String> EN_MR = new HashMap<>(), MR_EN = new HashMap<>();

    static {
        EN_MR.put("ok", "ठीक आहे");
        EN_MR.put("okay", "ठीक आहे");
        EN_MR.put("yes", "हो");
        EN_MR.put("thanks", "धन्यवाद");
        EN_MR.put("thank you", "धन्यवाद");
        MR_EN.put("हो", "Yes");
        MR_EN.put("ठीक आहे", "OK");
        MR_EN.put("ठीक", "OK");
        MR_EN.put("धन्यवाद", "Thank you");
    }

    private Trivial() {
    }

    /** The fixed translation of a trivial message, or null when the message needs a real translation. */
    public static String fixed(String source, boolean marathiSource) {
        if (source == null) return null;
        String s = source.trim();
        if (s.isEmpty()) return null;
        if (onlySymbols(s)) return s;   // 👍 🙏 ❤️ ... : nothing to translate
        String key = s.replaceAll("[.!\\s]+$", "").replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        if (key.isEmpty()) return null;
        return (marathiSource ? MR_EN : EN_MR).get(key);
    }

    /** True when there is no letter or digit at all (emoji, punctuation). A "?" alone is a question: not trivial. */
    static boolean onlySymbols(String s) {
        boolean emoji = false;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isLetterOrDigit(cp)) return false;
            int type = Character.getType(cp);
            if (type == Character.OTHER_SYMBOL || type == Character.SURROGATE || cp >= 0x1F000) emoji = true;
        }
        return emoji;
    }
}

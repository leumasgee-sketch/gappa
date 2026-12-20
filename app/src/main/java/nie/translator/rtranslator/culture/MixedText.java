package nie.translator.rtranslator.culture;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * mr23: typed or pasted text that mixes whole English and Marathi sentences (for example an
 * English message followed by its Marathi version). Each run of same-language sentences is
 * translated on its own, in its own direction. English words inside a Marathi sentence (WhatsApp,
 * app) stay part of that sentence, and runs shorter than 3 words join their neighbour.
 */
public final class MixedText {
    public static final class Part {
        public final String text;
        public final boolean marathi;

        Part(String text, boolean marathi) {
            this.text = text;
            this.marathi = marathi;
        }
    }

    private static final Pattern SENTENCE_END = Pattern.compile("(?<=[.?!।॥\\n])\\s+");
    private static final int MIN_WORDS = 3;

    private MixedText() {
    }

    public static List<Part> split(String text) {
        List<String> sentences = new ArrayList<>();
        for (String s : SENTENCE_END.split(text.trim())) if (!s.trim().isEmpty()) sentences.add(s.trim());
        // language of each sentence: Devanagari letters against Latin letters; neither = follow the previous one
        List<StringBuilder> texts = new ArrayList<>();
        List<Boolean> langs = new ArrayList<>();
        for (String s : sentences) {
            int dev = 0, lat = 0;
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c >= 'ऀ' && c <= 'ॿ' && Character.isLetter(c)) dev++;
                else if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) lat++;
            }
            Boolean mr = dev == 0 && lat == 0 ? null : dev >= lat;
            if (mr == null) mr = langs.isEmpty() ? Boolean.FALSE : langs.get(langs.size() - 1);
            add(texts, langs, s, mr);
        }
        // short runs join a neighbour: the shortest first (ties: the language with fewer words overall),
        // into the previous run, or the next one at the start
        while (texts.size() > 1) {
            int mrWords = 0, enWords = 0;
            for (int i = 0; i < texts.size(); i++) {
                if (langs.get(i)) mrWords += words(texts.get(i).toString());
                else enWords += words(texts.get(i).toString());
            }
            int pick = -1, pickWords = 0, pickTotal = 0;
            for (int i = 0; i < texts.size(); i++) {
                int w = words(texts.get(i).toString());
                if (w >= MIN_WORDS) continue;
                int total = langs.get(i) ? mrWords : enWords;
                if (pick < 0 || w < pickWords || (w == pickWords && total < pickTotal)) {
                    pick = i;
                    pickWords = w;
                    pickTotal = total;
                }
            }
            if (pick < 0) break;
            int j = pick > 0 ? pick - 1 : pick + 1;
            if (j < pick) texts.get(j).append(' ').append(texts.get(pick));
            else texts.get(j).insert(0, texts.get(pick) + " ");
            texts.remove(pick);
            langs.remove(pick);
            for (int k = texts.size() - 1; k > 0; k--) {
                if (langs.get(k).equals(langs.get(k - 1))) {
                    texts.get(k - 1).append(' ').append(texts.get(k));
                    texts.remove(k);
                    langs.remove(k);
                }
            }
        }
        List<Part> out = new ArrayList<>();
        for (int i = 0; i < texts.size(); i++) out.add(new Part(texts.get(i).toString(), langs.get(i)));
        return out;
    }

    private static void add(List<StringBuilder> texts, List<Boolean> langs, String s, boolean mr) {
        if (!langs.isEmpty() && langs.get(langs.size() - 1) == mr) {
            texts.get(texts.size() - 1).append(' ').append(s);
        } else {
            texts.add(new StringBuilder(s));
            langs.add(mr);
        }
    }

    private static int words(String s) {
        String t = s.trim();
        return t.isEmpty() ? 0 : t.split("\\s+").length;
    }
}

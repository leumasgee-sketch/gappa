package nie.translator.rtranslator.chat;

/**
 * Build 8 (review A1, owner 12-19): who may send whose words to Claude on a call. Plain rules, tested on their own.
 * "Translate offline only" is per person: a phone with it on never contacts Claude. The other phone sends that person's
 * words to Claude only after they accept a "translate both sides with my Claude" offer.
 */
final class CallPolicy {
    private CallPolicy() {
    }

    /** Their words leave for Claude from this phone only if I allow Claude and they allow it too or accepted my offer. */
    static boolean theirWordsToClaude(boolean myCloud, boolean theirCloud, boolean theyAccepted) {
        return myCloud && (theirCloud || theyAccepted);
    }

    /** Only a phone without Claude of its own is asked about an offer; one with Claude declines it quietly. */
    static boolean askAboutOffer(boolean myCloud, boolean alreadyAccepted) {
        return !myCloud && !alreadyAccepted;
    }

    /** build 9: a candidate as type/protocol/address family (never the address), for call logs. */
    static String candKind(String sdp) {
        if (sdp == null) return "?";
        String[] f = sdp.trim().split("\\s+");
        String proto = f.length > 2 ? f[2].toLowerCase(java.util.Locale.ROOT) : "?";
        String addr = f.length > 4 ? f[4] : "";
        String typ = "?";
        for (int i = 0; i + 1 < f.length; i++) if ("typ".equals(f[i])) typ = f[i + 1];
        String fam = addr.contains(":") ? "v6" : addr.endsWith(".local") ? "mdns" : addr.startsWith("100.") ? "v4-100" : "v4";
        return typ + "/" + proto + "/" + fam;
    }

    /** mr122: a word or short phrase repeated this many times in a row is a recogniser loop, not speech. */
    static final int LOOP_REPEATS = 4;

    /**
     * mr122 (Fire tests 12-20: room noise with nobody talking came out as "down, down, down…" ×12 and "D and D and D…"):
     * a run of one to three words repeated LOOP_REPEATS or more times in a row is cut to one. If the whole caption was
     * such a run, it's noise: "" (no caption). Ordinary repeats ("no no no") are left alone.
     */
    static String collapseLoops(String text) {
        if (text == null) return "";
        String[] w = text.trim().split("\\s+");
        if (w.length < LOOP_REPEATS) return text.trim();
        String[] key = new String[w.length];
        for (int i = 0; i < w.length; i++) key[i] = w[i].replaceAll("[\\p{P}\\p{S}]", "").toLowerCase(java.util.Locale.ROOT);
        java.util.List<String> out = new java.util.ArrayList<>();
        boolean looped = false;
        int loopedWords = 0, i = 0;
        while (i < w.length) {
            int bestUnit = 0, bestTimes = 0;
            for (int u = 1; u <= 3 && i + u <= w.length; u++) {
                int times = 1;
                while (i + (times + 1) * u <= w.length && same(key, i, i + times * u, u)) times++;
                if (times >= LOOP_REPEATS && times * u > bestTimes * Math.max(1, bestUnit)) {
                    bestUnit = u;
                    bestTimes = times;
                }
            }
            if (bestUnit > 0 && !key[i].isEmpty()) {
                for (int k = 0; k < bestUnit; k++) out.add(w[i + k].replaceAll("[,;]+$", ""));
                looped = true;
                loopedWords += bestUnit * bestTimes;
                i += bestUnit * bestTimes;
            } else out.add(w[i++]);
        }
        if (!looped) return text.trim();
        if (loopedWords >= w.length - 1) return "";   // the caption was nothing but the loop: noise
        return String.join(" ", out);
    }

    private static boolean same(String[] key, int a, int b, int n) {
        for (int k = 0; k < n; k++) if (!key[a + k].equals(key[b + k])) return false;
        return true;
    }
}

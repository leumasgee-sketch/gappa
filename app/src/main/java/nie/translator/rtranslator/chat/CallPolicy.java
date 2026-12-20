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
}

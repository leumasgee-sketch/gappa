/*
 * Public Gappa 1.0.1: what a phone WITHOUT a group relay (the public default) doesn't show.
 *
 * Kept as plain rules (no Android types) so they can be unit tested: NoRelayTest.
 *
 * Licensed under the Apache License, Version 2.0.
 */

package nie.translator.rtranslator.family;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

public final class NoRelay {
    private NoRelay() {
    }

    /** Settings that only do something through a relay; always hidden without one. */
    static final String[] RELAY_ONLY = {"claudeAccessRequest", "reportProblem", "setupHelp"};   // 1.0.2: problem reports and setup help go to a relay

    /**
     * Sharing switches that need a relay. Without one they're hidden only while OFF: a phone that once had a relay and
     * said yes must still be able to say no (same rule as "privacy switches never hide").
     */
    static final String[] SHARING = {"shareLogs", "shareTraining", "shareChatTraining", "shareVoice"};

    /** Keys of the Settings rows to hide. isOn tells whether a switch is on now. */
    public static List<String> settingsToHide(boolean hasRelay, Predicate<String> isOn) {
        List<String> out = new ArrayList<>();
        if (hasRelay) return out;
        for (String k : RELAY_ONLY) out.add(k);
        for (String k : SHARING) if (!isOn.test(k)) out.add(k);
        return out;
    }

    /**
     * Setup's battery step: with a relay (chat, calls) a phone that stops Gappa in the background misses messages,
     * so setup first asks the person to try the setting. Without a relay nothing important arrives in the background,
     * so "Skip for now" is there from the start (a stranger must never be stuck on this screen).
     */
    public static boolean batterySkipRightAway(boolean hasRelay) {
        return !hasRelay;
    }
}

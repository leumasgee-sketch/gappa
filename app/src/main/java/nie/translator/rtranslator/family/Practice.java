/*
 * Gappa mr93 (owner 12-14): Practice mode. the owner practises speaking Marathi into Gappa; a learner's
 * pronunciation must not teach the models. While Practice is on, nothing is saved for training: no corrections.csv
 * rows (Claude versions, speech/typing clean-ups that feed the shared mishearing list, hand corrections) and no
 * voice clips. Translation still works as normal, and the diagnostics (timings, no text) are still logged.
 * It lives only in memory, so it is off again whenever the app is closed or Android ends it.
 *
 * Licensed under the Apache License, Version 2.0.
 */

package nie.translator.rtranslator.family;

public final class Practice {
    private static volatile boolean on;

    private Practice() {
    }

    public static boolean on() {
        return on;
    }

    public static void set(boolean value) {
        if (on == value) return;
        on = value;
        try {
            new nie.translator.rtranslator.tools.Diagnostics.Row("practice").note(value ? "on" : "off").log();
        } catch (Throwable ignored) {   // no app yet (unit tests)
        }
    }
}

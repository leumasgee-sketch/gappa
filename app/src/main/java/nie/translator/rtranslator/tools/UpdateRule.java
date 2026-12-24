/*
 * mr131 (owner 12-26, Mira's and Maya's phones were still on
 * mr122): when PlayUpdate may ask about a newer Gappa. Pure, for tests. Licensed under the Apache License, Version 2.0.
 */
package nie.translator.rtranslator.tools;

public final class UpdateRule {
    /** "Update available?": every other day at most for the same version, so "No thanks" is respected for a while. */
    static final long ASK_EVERY_MS = 2 * 24 * 3600 * 1000L;
    /** "Downloaded. Restart now?": again after a few hours, because everything is ready by then. */
    static final long RESTART_EVERY_MS = 4 * 3600 * 1000L;

    private UpdateRule() {
    }

    /** A clock that was set back counts as "long ago": better one question too many than none for ever. */
    static boolean due(int version, int lastVersion, long lastAsked, long now, long every) {
        return version != lastVersion || lastAsked <= 0 || now < lastAsked || now - lastAsked >= every;
    }
}

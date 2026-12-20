/*
 * Gappa mr112 (owner 12-18): Hide, on the Translate screen. For handing the phone across a counter: the next
 * person to use the translator must not see or hear what was said before. While Hide is on: nothing is read aloud,
 * each line disappears when the next one starts, nothing from Translate is kept in History, and nothing is saved
 * for training or voice sharing. Translation itself works as usual (Claude online, the phone's translator offline).
 * It lives only in memory, so it is off again whenever the app is closed.
 * Licensed under the Apache License, Version 2.0.
 */
package nie.translator.rtranslator.family;

public final class Hide {
    private static volatile boolean on;
    /** Goes up every time Hide is switched on or off. A translation remembers the number it started under. */
    private static final java.util.concurrent.atomic.AtomicInteger session = new java.util.concurrent.atomic.AtomicInteger();
    private static volatile long changedAt;

    /**
     * The Hide session a piece of work starts in (review of mr112: a line spoken under Hide could finish after Hide
     * was switched off and then show up, be read aloud or land in History). Work whose session is no longer the
     * current one is thrown away: see stale().
     */
    public static int session() {
        return session.get();
    }

    /** True when Hide was switched on or off since this work started: its result must not be shown, spoken or kept. */
    public static boolean stale(int startedIn) {
        return startedIn != session.get();
    }

    /** True while Hide is on, and for a minute after a switch: nothing from around a switch is queued for later. */
    public static boolean quiet() {
        return on || changedAt != 0 && android.os.SystemClock.elapsedRealtime() - changedAt < 60_000;
    }


    /**
     * mr113 (review H1): what a piece of work carries from start to finish. Private when Hide was on as it started, or
     * was switched (or "Clear now" tapped) at any point since: then nothing of it is shown, spoken, kept in History,
     * saved for training or voice sharing, or queued for a later check, however late its parts arrive.
     */
    public static final class Job {
        public final int session;
        public final boolean hidden;

        public Job(int session) {
            this.session = session;
            this.hidden = on;
        }

        public boolean priv() {
            return hidden || stale(session);
        }
    }

    /** "Clear now": Hide stays as it is, but everything still being heard or translated is dropped when it arrives. */
    public static void bump() {
        session.incrementAndGet();
        try {
            changedAt = android.os.SystemClock.elapsedRealtime();
        } catch (Throwable ignored) {   // unit tests
        }
    }

    private Hide() {
    }

    public static boolean on() {
        return on;
    }

    public static void set(boolean value) {
        if (on == value) return;
        on = value;
        session.incrementAndGet();
        try {
            changedAt = android.os.SystemClock.elapsedRealtime();
        } catch (Throwable ignored) {   // unit tests
        }
        try {
            new nie.translator.rtranslator.tools.Diagnostics.Row("hide").note(value ? "on" : "off").log();
        } catch (Throwable ignored) {   // no app yet (unit tests)
        }
    }
}

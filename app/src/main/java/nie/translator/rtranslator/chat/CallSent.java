package nie.translator.rtranslator.chat;

/**
 * mr138 (owner 12-26: in the call, above all with read
 * aloud): what the hold-to-talk button says after it was let go. "Arrived" only once the other phone has confirmed every
 * line of that press. Pure, for tests; main thread only.
 */
final class CallSent {
    static final int NONE = 0, SENDING = 1, ARRIVED = 2, NOTHING = 3, LATE = 4;
    /** A phrase needs a moment to get from the button to the recogniser. */
    static final long SETTLE_MS = 500;
    /** No confirmation this long after the last words were written down: say so. */
    static final long LATE_MS = 10_000;
    static final long SHOW_MS = 4000;
    /** A shorter press is a slip, not an attempt to say something. */
    static final long PRESS_MS = 500;

    private int phase = NONE;
    private long pressedAt, releasedAt, phaseAt, writtenAt;

    void press(long now) {
        phase = NONE;
        releasedAt = writtenAt = 0;
        pressedAt = now;
    }

    /** canTell: this phone writes down what was said (a very small one doesn't, so it has nothing to be confirmed). */
    void release(long now, boolean canTell) {
        if (pressedAt == 0) return;
        boolean real = now - pressedAt >= PRESS_MS;
        pressedAt = 0;
        if (canTell && real) {
            releasedAt = now;
            phase = SENDING;
        }
    }

    void forget() {
        phase = NONE;
        pressedAt = releasedAt = writtenAt = 0;
    }

    int phase() {
        return phase;
    }

    /**
     * lines: written down since the press; open: those not confirmed yet; busy: speech still being written down;
     * confirms: their Gappa is new enough to confirm at once. True when the phase just changed.
     */
    boolean update(long now, int lines, int open, boolean busy, boolean confirms) {
        if (releasedAt == 0) return false;
        if (phase != SENDING) {
            if (now - phaseAt < SHOW_MS) return false;
            forget();
            return true;
        }
        if (busy || now - releasedAt < SETTLE_MS) {
            writtenAt = 0;
            return false;
        }
        if (open == 0) return set(lines > 0 ? ARRIVED : NOTHING, now);
        if (writtenAt == 0) writtenAt = now;
        if (now - writtenAt < LATE_MS) return false;
        if (confirms) return set(LATE, now);
        forget();   // an older Gappa may never confirm: say nothing rather than something wrong
        return true;
    }

    private boolean set(int p, long now) {
        phase = p;
        phaseAt = now;
        return true;
    }
}

package nie.translator.rtranslator.chat;

/**
 * mr131, low service mode (owner 12-26: automatic, plus a button): how good
 * the line is, from one measurement every few seconds. GOOD: nothing changes. WEAK: a smaller, slower picture, so voice
 * and captions go first. VERY_WEAK: no picture, voice and captions stay. Plain rules, tested on their own.
 *
 * The limits are starting values, not measured ones: until 12-26 a call logged its delay only once (632 and 1239 ms on
 * two calls to India) and no loss. Check them against the "net" lines in the logs and a slowed-down test call.
 */
final class CallNet {
    static final int GOOD = 0, WEAK = 1, VERY_WEAK = 2;
    static final long EVERY_MS = 3000;
    /** The first seconds say little: the estimate of what the line can carry starts low and climbs. */
    static final long WARM_UP_MS = 10_000;
    static final int BAD_IN_A_ROW = 3;
    static final long UP_AFTER_MS = 30_000, UP_AFTER_MAX_MS = 5 * 60_000, SETTLED_MS = 3 * 60_000;

    private int level = GOOD, run, runGrade;
    private long startedAt = -1, goodSince = -1, wentUpAt = -1, upAfter = UP_AFTER_MS;

    int level() {
        return level;
    }

    /** The call went live, came back after a drop, or the picture came back: measure afresh, at the level it was. */
    void restart(long now) {
        startedAt = now;
        run = 0;
        goodSince = -1;
    }

    /**
     * One measurement. rttMs, kbps: below 0 = unknown. loss: part of my sound that didn't arrive (0 to 1, below 0 =
     * unknown). kbps (what the line could carry) only counts while my picture goes out: without it the estimate just
     * follows the little that is sent. Returns the level to use from now on.
     */
    int add(long now, int rttMs, double loss, int kbps, boolean picture) {
        if (startedAt < 0) startedAt = now;
        if (now - startedAt < WARM_UP_MS) return level;
        int g = grade(rttMs, loss, kbps, picture, level);
        if (g > level) {
            goodSince = -1;
            runGrade = run == 0 ? g : Math.min(runGrade, g);
            if (++run >= BAD_IN_A_ROW) {
                // a picture that had just come back was too much: wait longer before the next try
                upAfter = wentUpAt >= 0 && now - wentUpAt < SETTLED_MS ? Math.min(upAfter * 2, UP_AFTER_MAX_MS) : UP_AFTER_MS;
                level = runGrade;
                run = 0;
            }
            return level;
        }
        run = 0;
        if (g == level) {
            goodSince = -1;
            return level;
        }
        if (goodSince < 0) goodSince = now;
        else if (now - goodSince >= upAfter) {
            level--;
            wentUpAt = now;
            restart(now);   // more goes out from now on: let the estimate climb first
        }
        return level;
    }

    static int grade(int rttMs, double loss, int kbps, boolean picture, int level) {
        boolean known = picture && kbps >= 0;
        if (rttMs >= 2000 || loss >= 0.15 || known && kbps < 60) return VERY_WEAK;
        // already sending the small picture: the estimate stays near its size, so it says nothing about more
        if (rttMs >= 900 || loss >= 0.05 || known && level == GOOD && kbps < 200) return WEAK;
        return GOOD;
    }

    /**
     * How long a live call keeps trying after its connection drops. mr131: 2 minutes (was 25 s; a 20-minute call to India
     * ended that way on 12-26). An older Gappa on the other phone still stops after 25 s and says so through the relay.
     */
    static final long LOST_MS = 120_000, LOST_REFUSED_MS = 25_000;

    /** Every 6 s at first, then every 12 s: two minutes of offers shouldn't use up a weak line. */
    static long restartEvery(int tries) {
        return tries < 4 ? 6000 : 12_000;
    }
}

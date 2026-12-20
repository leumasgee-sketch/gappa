package nie.translator.rtranslator.family;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import org.junit.Test;

/** mr106: when the model download leaves a source (GitHub or the relay) for the other one. */
public class StallWatchTest {

    @Test
    public void windowClosesEveryMinute() {
        ModelDownload.StallWatch w = new ModelDownload.StallWatch(0, 1000);
        assertEquals(-1, w.window(59_000, 5_000_000), 0);
        assertEquals((6_001_000 - 1000) / 60.0, w.window(60_000, 6_001_000), 0.01);
        assertEquals(-1, w.window(90_000, 7_000_000), 0);
    }

    @Test
    public void stuckSourceIsLeft() {
        expectStall(2_000 / 60.0, -1);          // 2 kB in a minute
        expectStall(2_000 / 60.0, 5_000);       // even when the other one was slow too
    }

    @Test
    public void slowSourceIsLeftOnlyIfTheOtherMightBeBetter() {
        expectStall(30_000, -1);                // 30 kB/s, other untried
        expectStall(30_000, 200_000);           // other was much faster
        noStall(30_000, 35_000);                // both slow: stay
        noStall(2_000_000, -1);                 // fast: stay
    }

    @Test
    public void singleSourceKeepsGoingWhileItMoves() {
        // public review S2: one source only (GitHub, no relay): 80 kB/s is slow but moving, so stay on it
        noStall(80_000, -1, false);
        noStall(30_000, -1, false);
        expectStall(2_000 / 60.0, -1, false);   // but a source that brings nothing is still left (and retried)
    }

    private static void expectStall(double rate, double other) {
        expectStall(rate, other, true);
    }

    private static void noStall(double rate, double other) {
        noStall(rate, other, true);
    }

    private static void expectStall(double rate, double other, boolean otherSource) {
        try {
            ModelDownload.StallWatch.verdict(rate, other, otherSource);
            fail("expected a stall at " + rate + " B/s");
        } catch (ModelDownload.Stalled expected) {
        }
    }

    private static void noStall(double rate, double other, boolean otherSource) {
        try {
            ModelDownload.StallWatch.verdict(rate, other, otherSource);
        } catch (ModelDownload.Stalled e) {
            fail("unexpected stall at " + rate + " B/s: " + e.getMessage());
        }
    }
}

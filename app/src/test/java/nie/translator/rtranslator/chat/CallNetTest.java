package nie.translator.rtranslator.chat;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** mr131: low service mode, when the picture shrinks, goes away and comes back. */
public class CallNetTest {
    private final CallNet n = new CallNet();
    private long t = 1_000_000;

    /** The same measurement for a while; the level after it. */
    private int feed(long ms, int rtt, double loss, int kbps, boolean picture) {
        for (long end = t + ms; t < end; t += CallNet.EVERY_MS) n.add(t, rtt, loss, kbps, picture);
        return n.level();
    }

    private void started() {
        n.restart(t);
        feed(CallNet.WARM_UP_MS, 300, 0, 100, true);   // a low estimate at the start doesn't count
        assertEquals(CallNet.GOOD, n.level());
    }

    @Test
    public void goodLineNeverChanges() {
        started();
        assertEquals(CallNet.GOOD, feed(30 * 60_000, 632, 0.02, 900, true));
    }

    @Test
    public void oneBadMomentIsIgnored() {
        started();
        feed(2 * CallNet.EVERY_MS, 3000, 0.5, 20, true);
        assertEquals(CallNet.GOOD, feed(60_000, 300, 0, 900, true));
    }

    @Test
    public void weakThenVeryWeak() {
        started();
        assertEquals(CallNet.WEAK, feed(3 * CallNet.EVERY_MS, 1239, 0, 900, true));
        assertEquals(CallNet.VERY_WEAK, feed(3 * CallNet.EVERY_MS, 2500, 0.2, 40, true));
    }

    @Test
    public void straightToNoPictureWhenItIsThatBad() {
        started();
        assertEquals(CallNet.VERY_WEAK, feed(3 * CallNet.EVERY_MS, 400, 0.3, 900, true));
    }

    @Test
    public void comesBackOneStepAtATime() {
        started();
        feed(9000, 2500, 0, 900, true);
        assertEquals(CallNet.VERY_WEAK, feed(27_000, 300, 0, 40, false));   // the estimate is ignored without a picture
        assertEquals(CallNet.WEAK, feed(9000, 300, 0, 40, false));
        assertEquals(CallNet.GOOD, feed(45_000, 300, 0, 150, true));   // a small picture's small estimate doesn't hold it back
    }

    @Test
    public void waitsLongerWhenThePictureWasTooMuch() {
        started();
        feed(9000, 300, 0.1, 900, true);
        assertEquals(CallNet.GOOD, feed(36_000, 300, 0, 900, true));
        assertEquals(CallNet.WEAK, feed(21_000, 300, 0.1, 900, true));
        assertEquals(CallNet.WEAK, feed(50_000, 300, 0, 900, true));   // 30 s was too soon: now a minute
        assertEquals(CallNet.GOOD, feed(18_000, 300, 0, 900, true));
    }

    @Test
    public void unknownNumbersChangeNothing() {
        started();
        assertEquals(CallNet.GOOD, feed(5 * 60_000, -1, -1, -1, true));
    }

    @Test
    public void newPathsForTwoMinutesWithoutFlooding() {
        long at = 2500;
        int offers = 0;
        for (; at < CallNet.LOST_MS; offers++) at += CallNet.restartEvery(offers + 1);
        assertEquals(12, offers, 1);
    }
}

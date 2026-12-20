package nie.translator.rtranslator.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** 12-20 Stay connected: the push-test decisions. */
public class StayConnectedTest {
    private static final long MIN = 60000L, EVERY = 360 * MIN, WAIT = 5 * MIN;

    @Test
    public void missesCountUpAndResetOnArrival() {
        assertEquals(1, StayConnected.afterTest(0, false));
        assertEquals(2, StayConnected.afterTest(1, false));
        assertEquals(0, StayConnected.afterTest(1, true));
    }

    @Test
    public void wantedFollowsMode() {
        assertFalse(StayConnected.wanted("auto", false));
        assertTrue(StayConnected.wanted("auto", true));
        assertTrue(StayConnected.wanted("on", false));
        assertFalse(StayConnected.wanted("off", true));   // the person said off: stays off even when push fails
    }

    @Test
    public void nextRunJudgesInFlightTestThenRetestsAfterMiss() {
        long now = 1_000_000_000L;
        assertEquals(3 * MIN, StayConnected.nextRun(now, now - 2 * MIN, now - 2 * MIN, 0, 2, EVERY, WAIT));   // test in flight
        assertEquals(0, StayConnected.nextRun(now, 0, now, 1, 2, EVERY, WAIT));                          // one miss: again now
        assertEquals(EVERY, StayConnected.nextRun(now, 0, now, 2, 2, EVERY, WAIT));                      // enough misses: regular test
        assertEquals(EVERY - 10 * MIN, StayConnected.nextRun(now, 0, now - 10 * MIN, 0, 2, EVERY, WAIT));    // all good: in 6 h
        assertEquals(0, StayConnected.nextRun(now, 0, 0, 0, 2, EVERY, WAIT));                               // never tested
    }
}

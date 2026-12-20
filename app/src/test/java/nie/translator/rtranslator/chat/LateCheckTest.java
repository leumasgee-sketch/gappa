package nie.translator.rtranslator.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.util.Arrays;

/** 12-20: the "not delivered after an hour" rule. */
public class LateCheckTest {
    private static final long H = 3600 * 1000L, NOW = 100 * H;

    @Test
    public void lateOnlyOnOneTickBetweenAnHourAndTwoDays() {
        assertFalse(LateCheck.late(5, NOW - 59 * 60 * 1000L, 1, NOW));
        assertTrue(LateCheck.late(5, NOW - H, 1, NOW));
        assertTrue(LateCheck.late(5, NOW - 47 * H, 1, NOW));
        assertFalse(LateCheck.late(5, NOW - 48 * H, 1, NOW));
        assertFalse(LateCheck.late(5, NOW - 2 * H, 2, NOW));   // delivered
        assertFalse(LateCheck.late(0, NOW - 2 * H, 1, NOW));   // not on the relay yet
    }

    @Test
    public void lastSeenOnlyFromThoseStillWaiting() throws Exception {
        JSONObject r = new JSONObject()
                .put("me", new JSONObject().put("d", 0).put("s", 99))
                .put("a", new JSONObject().put("d", 9).put("s", 50))    // has it
                .put("b", new JSONObject().put("d", 3).put("s", 20));   // waiting
        assertEquals(20, LateCheck.lastSeen(Arrays.asList("me", "a", "b"), "me", 5, r));
        r.put("b", new JSONObject().put("d", 3));                        // old relay: no s
        assertEquals(0, LateCheck.lastSeen(Arrays.asList("me", "a", "b"), "me", 5, r));
    }
}

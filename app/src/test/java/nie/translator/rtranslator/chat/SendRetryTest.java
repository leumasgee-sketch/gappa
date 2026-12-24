package nie.translator.rtranslator.chat;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** mr109 (review): which relay refusals stop the automatic retries. */
public class SendRetryTest {
    @Test
    public void permanentRefusals() {
        assertTrue(Chat.permanent(400));   // too long, bad message
        assertTrue(Chat.permanent(404));   // chat gone
        assertTrue(Chat.permanent(413));
    }

    @Test
    public void retriedLater() {
        assertFalse(Chat.permanent(0));     // offline
        assertFalse(Chat.permanent(401));   // approval can come back
        assertFalse(Chat.permanent(403));
        assertFalse(Chat.permanent(408));
        assertFalse(Chat.permanent(429));   // busy
        assertFalse(Chat.permanent(500));
        assertFalse(Chat.permanent(503));
    }

    /** mr131: these go by themselves once there is signal; a missing approval doesn't. */
    @Test
    public void waitsForSignal() {
        for (int st : new int[]{0, 408, 429, 500, 503}) assertTrue("" + st, Chat.tryLater(st));
        for (int st : new int[]{200, 400, 401, 403, 404, 413}) assertFalse("" + st, Chat.tryLater(st));
    }
}

package nie.translator.rtranslator.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** mr121 (review S1): live-link retries back off instead of every 15 s forever. */
public class LiveLinkBackoffTest {
    @Test
    public void doublesFromFifteenSeconds() {
        assertEquals(15_000, LiveLink.backoff(0, 0));
        assertEquals(30_000, LiveLink.backoff(1, 0));
        assertEquals(60_000, LiveLink.backoff(2, 0));
        assertEquals(480_000, LiveLink.backoff(5, 0));
    }

    @Test
    public void cappedAtTenMinutes() {
        assertEquals(LiveLink.MAX_RETRY_MS, LiveLink.backoff(6, 0));
        assertEquals(LiveLink.MAX_RETRY_MS, LiveLink.backoff(60, 0));
    }

    @Test
    public void jitterAddsAtMostAQuarter() {
        long d = LiveLink.backoff(3, 0.999);
        assertTrue(d >= 120_000 && d < 150_000);
    }
}

package nie.translator.rtranslator.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Calendar;

/** mr129: "3 days ago" in the language picked in Gappa, and which unsent text counts as sent. */
public class AgoTest {
    private static final long MIN = 60_000L, H = 60 * MIN;

    private static long at(int year, int month, int day, int hour) {
        Calendar c = Calendar.getInstance();
        c.clear();
        c.set(year, month - 1, day, hour, 0);
        return c.getTimeInMillis();
    }

    private static final long NOW = at(2026, 12, 25, 16);

    private static void both(long time, String en, String mr) {
        assertEquals(en, Ago.text(time, NOW, false));
        assertEquals(mr, Ago.text(time, NOW, true));
    }

    @Test
    public void minutesHoursDays() {
        both(NOW - 20_000, "just now", "आत्ताच");
        both(NOW + 5 * MIN, "just now", "आत्ताच");   // the sender's clock is ahead
        both(NOW - MIN, "1 minute ago", "1 मिनिटापूर्वी");
        both(NOW - 59 * MIN, "59 minutes ago", "59 मिनिटांपूर्वी");
        both(NOW - H, "1 hour ago", "1 तासापूर्वी");
        both(NOW - 23 * H, "23 hours ago", "23 तासांपूर्वी");
        both(at(2026, 12, 24, 9), "yesterday", "काल");
        both(at(2026, 12, 23, 23), "2 days ago", "2 दिवसांपूर्वी");
        both(at(2026, 12, 19, 1), "6 days ago", "6 दिवसांपूर्वी");
    }

    @Test
    public void olderIsADate() {
        both(at(2026, 12, 18, 9), "Dec 18", "18 डिसेंबर");
        both(at(2025, 12, 30, 9), "Dec 30, 2025", "30 डिसेंबर 2025");
    }

    @Test
    public void sentTextIsRecognised() {
        assertTrue(Drafts.isSent("  hello \n", "hello"));
        assertFalse(Drafts.isSent("hello and more", "hello"));
        assertFalse(Drafts.isSent("", "hello"));
    }

    @Test
    public void weekdayFollowsGappa() {
        assertEquals("Friday", Ago.weekday(NOW, false));
        assertEquals("शुक्रवार", Ago.weekday(NOW, true));
    }
}

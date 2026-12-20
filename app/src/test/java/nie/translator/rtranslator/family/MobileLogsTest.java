package nie.translator.rtranslator.family;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** mr111: the mobile-data report job only sends when nothing went out for 2 days. */
public class MobileLogsTest {
    private static final long H = 3600 * 1000L;

    @Test
    public void waitsWhileWifiReportsArrive() {
        long now = 1_000_000 * H;
        assertFalse(Privacy.dueOnMobile(now - 20 * H, now));
        assertFalse(Privacy.dueOnMobile(now - 47 * H, now));
    }

    @Test
    public void sendsAfterTwoDaysOrNever() {
        long now = 1_000_000 * H;
        assertTrue(Privacy.dueOnMobile(now - 48 * H, now));
        assertTrue(Privacy.dueOnMobile(0, now));
    }
}

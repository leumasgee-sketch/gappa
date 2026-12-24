package nie.translator.rtranslator.tools;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** mr131: how often Gappa may ask about an update. */
public class UpdateRuleTest {
    private static final long D = 24 * 3600 * 1000L;

    @Test
    public void asksOnceThenWaitsTwoDays() {
        long t = 1000 * D;
        assertTrue(UpdateRule.due(157, 0, 0, t, UpdateRule.ASK_EVERY_MS));
        assertFalse(UpdateRule.due(157, 157, t, t + 1, UpdateRule.ASK_EVERY_MS));
        assertFalse(UpdateRule.due(157, 157, t, t + 2 * D - 1, UpdateRule.ASK_EVERY_MS));
        assertTrue(UpdateRule.due(157, 157, t, t + 2 * D, UpdateRule.ASK_EVERY_MS));
    }

    @Test
    public void aNewerVersionAsksAtOnce() {
        long t = 1000 * D;
        assertTrue(UpdateRule.due(158, 157, t, t + 1, UpdateRule.ASK_EVERY_MS));
    }

    @Test
    public void aClockSetBackDoesNotSilenceIt() {
        long t = 1000 * D;
        assertTrue(UpdateRule.due(157, 157, t, t - D, UpdateRule.ASK_EVERY_MS));
    }
}

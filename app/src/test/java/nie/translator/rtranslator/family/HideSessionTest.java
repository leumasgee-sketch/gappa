package nie.translator.rtranslator.family;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** mr112 (review): a line that started before Hide was switched must not be shown, spoken or kept afterwards. */
public class HideSessionTest {
    @Test
    public void workFromBeforeASwitchIsStale() {
        Hide.set(false);
        int normal = Hide.session();
        assertFalse(Hide.stale(normal));
        Hide.set(true);
        assertTrue(Hide.stale(normal));          // said before Hide went on: gone with the cleared screen
        int hidden = Hide.session();
        assertFalse(Hide.stale(hidden));         // said under Hide, finished under Hide: shown (until the next line)
        Hide.set(true);                          // no change, no new session
        assertFalse(Hide.stale(hidden));
        Hide.set(false);
        assertTrue(Hide.stale(hidden));          // said under Hide, finished after it was switched off: dropped
        Hide.set(true);
        assertTrue(Hide.stale(hidden));          // and a later Hide session is not the same one
        Hide.set(false);
    }
}

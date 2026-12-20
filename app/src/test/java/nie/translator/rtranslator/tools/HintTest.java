package nie.translator.rtranslator.tools;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** mr86: routine toasts show only the first 3 times. */
public class HintTest {
    @Test
    public void firstThreeOnly() {
        assertTrue(Hint.shouldShow(0));
        assertTrue(Hint.shouldShow(2));
        assertFalse(Hint.shouldShow(3));
    }
}

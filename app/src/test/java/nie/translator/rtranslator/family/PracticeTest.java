package nie.translator.rtranslator.family;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** mr93: Practice mode is a plain in-memory switch (off by default, so a fresh start always learns again). */
public class PracticeTest {
    @Test
    public void offByDefaultAndToggles() {
        assertFalse(Practice.on());
        Practice.set(true);
        assertTrue(Practice.on());
        Practice.set(false);
        assertFalse(Practice.on());
    }
}

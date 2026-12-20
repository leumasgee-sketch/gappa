package nie.translator.rtranslator.culture;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** mr70: fixes replace whole words only. */
public class AsrFixesTest {
    @Test
    public void marathiWholeWords() {
        java.util.regex.Pattern p = AsrFixes.pattern("mr", "कमळ");
        assertTrue(p.matcher("हाय कमळ कसे आहात").find());
        assertTrue(p.matcher("कमळ, कसे").find());
        assertFalse(p.matcher("कमळाचे फूल").find());
        assertFalse(p.matcher("नवीनकमळ").find());
    }

    @Test
    public void englishWholeWordsIgnoreCase() {
        java.util.regex.Pattern p = AsrFixes.pattern("en", "bus stop");
        assertTrue(p.matcher("Bus stop at noon").find());
        assertFalse(p.matcher("minibus stop").find());
    }
}

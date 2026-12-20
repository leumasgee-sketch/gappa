package nie.translator.rtranslator.tools;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** mr92 (review of mr91): History lines are found by message id; by text only for lines from before mr92. */
public class HistoryIdTest {
    private static History.Item item(String id, String source) {
        History.Item i = new History.Item();
        i.id = id;
        i.source = source;
        return i;
    }

    @Test
    public void idWinsOverText() {
        assertTrue(History.matches(item("m1", "Yes"), "m1", "Yes"));
        assertFalse(History.matches(item("m2", "Yes"), "m1", "Yes"));      // same words, another message
        assertTrue(History.matches(item("m1", "original"), "m1", "fixed")); // typing fix changed the text Claude saw
        assertTrue(History.matches(item("", "Yes"), "m1", "Yes"));        // old line without an id
        assertFalse(History.matches(item("", "No"), "m1", "Yes"));
    }
}

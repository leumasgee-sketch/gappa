package nie.translator.rtranslator.cloud;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

/** mr44: reading the ruleset's JSON answer. */
public class ClaudeParseTest {
    @Test
    public void jsonAnswer() {
        ClaudeTranslator.Result r = ClaudeTranslator.parse("```json\n{\"direction\": \"en-mr\", \"source_clean\": \"How are you?\", "
                + "\"translation\": \"तुम्ही कसे आहात?\", \"romanized\": \"tumhi kase aahat?\", \"notes\": [], "
                + "\"flags\": [\"Mentions money; nothing is asked for\"]}\n```", "m", 5);
        assertEquals("तुम्ही कसे आहात?", r.text);
        assertEquals("tumhi kase aahat?", r.romanized);
        assertEquals(1, r.flags.size());
        assertEquals(0, r.notes.size());
    }

    @Test
    public void plainTextAndEmpty() {
        assertNull(ClaudeTranslator.parse("Okay.", "m", 1));   // mr80: not the JSON asked for -> offline stays
        assertNull(ClaudeTranslator.parse("I can't help with that.", "m", 1));
        assertNull(ClaudeTranslator.parse("{\"note\": \"no translation\"}", "m", 1));
        assertNull(ClaudeTranslator.parse("  ", "m", 1));
    }
}

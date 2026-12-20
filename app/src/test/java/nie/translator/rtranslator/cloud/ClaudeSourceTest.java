package nie.translator.rtranslator.cloud;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** mr76: Claude gets the draft the speaker approved, not what the mic first heard. */
public class ClaudeSourceTest {
    @Test
    public void editedDraftWins() {
        assertEquals("I will reach by seven", Router.claudeSource(" I will reach by seven ", "I will rich bye seven", "prepared"));
    }

    @Test
    public void heardTextWhenNoDraft() {
        assertEquals("मी येतो", Router.claudeSource(null, "मी येतो", "prepared"));
        assertEquals("मी येतो", Router.claudeSource("  ", "मी येतो", "prepared"));
    }

    @Test
    public void preparedWhenNothingElse() {
        assertEquals("prepared", Router.claudeSource(null, null, "prepared"));
    }
}

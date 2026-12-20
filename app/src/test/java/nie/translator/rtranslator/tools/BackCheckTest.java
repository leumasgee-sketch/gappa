package nie.translator.rtranslator.tools;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** mr86: History shows what each version says, offline only when it means something different. */
public class BackCheckTest {
    private static final String C = "Claude's version says: %s", O = "Offline would have said: %s";

    @Test
    public void claudeAlwaysOfflineOnlyWhenDifferent() {
        assertEquals("Claude's version says: Is it raining?", BackCheck.compose("Is it raining?", "Is it raining?", 100, C, O));
        assertEquals("Claude's version says: Is it raining?\nOffline would have said: It rains.",
                BackCheck.compose("Is it raining?", "It rains.", 30, C, O));
    }

    @Test
    public void readableClaudeShowsOnlyADifferentOffline() {
        assertEquals("", BackCheck.compose("", "same", 90, C, O));
        assertEquals("Offline would have said: It rains.", BackCheck.compose("", "It rains.", 30, C, O));
    }
}

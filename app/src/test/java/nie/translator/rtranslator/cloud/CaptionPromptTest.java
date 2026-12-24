package nie.translator.rtranslator.cloud;

import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** mr115: the short call-caption prompt for Haiku. */
public class CaptionPromptTest {
    @Test
    public void systemSaysTheDirectionAndPlainOutput() {
        String toEn = ClaudeTranslator.captionSystem(true);
        assertTrue(toEn.contains("from Marathi into English"));
        assertTrue(toEn.contains("translation only"));
        assertFalse(toEn.contains("Devanagari"));
        String toMr = ClaudeTranslator.captionSystem(false);
        assertTrue(toMr.contains("from English into Marathi"));
        assertTrue(toMr.contains("Devanagari"));
        assertTrue(toEn.contains("English words spelled in Marathi letters"));   // mr126
        assertTrue(toMr.contains("Marathi words spelled in English letters"));
        assertTrue("short prompt: " + toMr.length(), toMr.length() < 800);
    }

    @Test
    public void userPartHasSpeakerContextAndLine() {
        String u = ClaudeTranslator.captionUser(" did you eat? ", "the owner (the phone's owner), a man", "Maya",
                Arrays.asList("Listener: hi", "Speaker:   how   are you"));
        assertTrue(u.startsWith("Speaker: the owner"));
        assertTrue(u.contains("Listener: Maya"));
        assertTrue(u.contains("- Speaker: how are you"));
        assertTrue(u.endsWith("Line: did you eat?"));
    }

    @Test
    public void answersAreCleaned() {
        assertEquals("Have you eaten?", ClaudeTranslator.captionClean("  \"Have you eaten?\" "));
        assertEquals("जेवण झालं का?", ClaudeTranslator.captionClean("“जेवण झालं का?”"));
        assertEquals("", ClaudeTranslator.captionClean("```json\n{}\n```"));
        assertEquals("", ClaudeTranslator.captionClean(null));
        StringBuilder huge = new StringBuilder();
        for (int i = 0; i < 700; i++) huge.append('x');
        assertEquals("", ClaudeTranslator.captionClean(huge.toString()));
    }

    @Test
    public void meaningPromptAsksInTheReadersLanguage() {
        assertTrue(ClaudeTranslator.meaningSystem(true).contains("Marathi (Devanagari"));
        assertTrue(ClaudeTranslator.meaningSystem(false).contains("simple English"));
        String u = ClaudeTranslator.meaningUser("तो येईल का", "Will he come?", true, "Asha", "the owner");
        assertTrue(u.contains("They said (Marathi): तो येईल का"));
        assertTrue(u.contains("Caption shown: Will he come?"));
        assertTrue(u.contains("Speaker: Asha"));
        assertFalse(ClaudeTranslator.meaningUser("hi", "", false, "", "").contains("Caption shown"));
    }
}

package nie.translator.rtranslator.tools;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** mr92: words spoken with the reply box's 🎤 go after what's already typed. */
public class SpeakButtonTest {
    @Test
    public void spokenWordsFollowTypedText() {
        assertEquals("नमस्कार", SpeakButton.join("", " नमस्कार "));
        assertEquals("Hi there. See you at 10", SpeakButton.join("Hi there. ", "See you at 10"));
        assertEquals("Typed", SpeakButton.join("Typed", ""));
    }
}

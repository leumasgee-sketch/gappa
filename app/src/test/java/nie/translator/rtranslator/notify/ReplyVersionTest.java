package nie.translator.rtranslator.notify;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** mr77: a WhatsApp reply is sent only if the person tapped Send on the version that is still current. */
public class ReplyVersionTest {
    @Test
    public void sameVersionSends() {
        assertTrue(ReplyFlow.sendMatches(0, 0));
        assertTrue(ReplyFlow.sendMatches(1, 1));
    }

    @Test
    public void lateClaudeVersionHoldsTheSend() {
        assertFalse(ReplyFlow.sendMatches(0, 1));   // offline shown, Claude's arrived before the tap
    }

    @Test
    public void missingVersionNeverSends() {
        assertFalse(ReplyFlow.sendMatches(-1, 0));  // a button from before mr77
    }
}

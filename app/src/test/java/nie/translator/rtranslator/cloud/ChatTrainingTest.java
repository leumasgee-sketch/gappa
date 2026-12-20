package nie.translator.rtranslator.cloud;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** mr114 (self-review): only the chat messages you send can become training lines, and only with the chat yes. */
public class ChatTrainingTest {
    @Test
    public void receivedChatMessagesNeverTrain() {
        assertFalse(Router.trainingAllowed(false, true, true, true, true));
    }

    @Test
    public void sentChatMessagesNeedTheChatYes() {
        assertTrue(Router.trainingAllowed(false, true, false, true, true));
        assertFalse(Router.trainingAllowed(false, true, false, true, false));
    }

    @Test
    public void privateNeverTrains() {
        assertFalse(Router.trainingAllowed(true, false, false, true, true));
        assertFalse(Router.trainingAllowed(true, true, false, true, true));
    }

    @Test
    public void otherLinesFollowTheTrainingOptIn() {
        assertTrue(Router.trainingAllowed(false, false, false, true, false));
        assertFalse(Router.trainingAllowed(false, false, false, false, true));
    }
}

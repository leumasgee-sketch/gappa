package nie.translator.rtranslator.notify;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** mr92 (review of mr91): Send counts only for the same draft and the same version of it; re-posts vs repeats. */
public class ReplyDraftTest {
    @Test
    public void anEarlierDraftsSendNeverSendsANewOne() {
        assertTrue(ReplyFlow.sendMatches(5L, 0, 5L, 0));
        assertFalse(ReplyFlow.sendMatches(4L, 0, 5L, 0));   // both version 0, different drafts
        assertFalse(ReplyFlow.sendMatches(5L, 0, 5L, 1));   // Claude's version arrived
        assertFalse(ReplyFlow.sendMatches(-1L, 0, 5L, 0));  // a button from before mr92
    }

    @Test
    public void sameWordsLaterAreANewMessage() {
        long t = 1_700_000_000_000L;
        assertEquals(WhatsAppNotificationService.repeatKey("Aai", "Good morning", t), WhatsAppNotificationService.repeatKey("Aai", "Good morning", t));
        assertFalse(WhatsAppNotificationService.repeatKey("Aai", "Good morning", t).equals(WhatsAppNotificationService.repeatKey("Aai", "Good morning", t + 86_400_000L)));
        assertTrue(WhatsAppNotificationService.isRepeat(t, t + 7L * 3600 * 1000, true));    // a re-post hours later, same message time
        assertFalse(WhatsAppNotificationService.isRepeat(t, t + 5 * 60 * 1000, false));    // no message time: only 2 minutes
        assertTrue(WhatsAppNotificationService.isRepeat(t, t + 60 * 1000, false));
    }
}

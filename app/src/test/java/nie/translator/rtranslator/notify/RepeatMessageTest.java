package nie.translator.rtranslator.notify;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** mr84: an old message re-posted by WhatsApp after a reply is not translated again; the reply keeps its on-device check. */
public class RepeatMessageTest {
    @Test
    public void repostWithinWindowIsRepeat() {
        long seen = 1_000_000L;
        assertTrue(WhatsAppNotificationService.isRepeat(seen, seen + 7L * 3600 * 1000));   // 12:55 AM -> 8:05 AM
        assertFalse(WhatsAppNotificationService.isRepeat(seen, seen + WhatsAppNotificationService.REPEAT_MS));
        assertFalse(WhatsAppNotificationService.isRepeat(0, seen));
    }

    @Test
    public void changedNamesTheFieldsOnly() {
        assertEquals("time", WhatsAppNotificationService.changed("A\u001fS\u001f1\u001f9", "A\u001fS\u001f2\u001f9"));
        assertEquals("chat,time", WhatsAppNotificationService.changed("A\u001fS\u001f1\u001f9", "B\u001fS\u001f2\u001f9"));
        assertEquals("same", WhatsAppNotificationService.changed("A\u001fS\u001f1\u001f9", "A\u001fS\u001f1\u001f9"));
    }

    @Test
    public void replyInfoPutsCheckFirst() {
        assertEquals("On-device check: Hi\n🚩 x", ReplyFlow.replyInfo("Hi", "🚩 x"));
        assertEquals("🚩 x", ReplyFlow.replyInfo("", "🚩 x"));
        assertEquals("On-device check: Hi", ReplyFlow.replyInfo(" Hi ", null));
    }
}

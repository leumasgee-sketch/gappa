package nie.translator.rtranslator.notify;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** mr78: WhatsApp chats are told apart by WhatsApp's own id, not by display name. */
public class ChatKeyTest {
    @Test
    public void sameNameDifferentChatsStayApart() {
        String a = WhatsAppNotificationService.chatKey("com.whatsapp", "111@s.whatsapp.net", null, "Aai");
        String b = WhatsAppNotificationService.chatKey("com.whatsapp", "222@s.whatsapp.net", null, "Aai");
        assertNotEquals(a, b);
        assertTrue(WhatsAppNotificationService.reliableKey(a));
    }

    @Test
    public void businessAppIsAnotherChat() {
        assertNotEquals(WhatsAppNotificationService.chatKey("com.whatsapp", "111", null, "Aai"),
                WhatsAppNotificationService.chatKey("com.whatsapp.w4b", "111", null, "Aai"));
    }

    @Test
    public void tagWhenNoShortcutNameLast() {
        assertEquals("com.whatsapp|tag:t1", WhatsAppNotificationService.chatKey("com.whatsapp", "", "t1", "Aai"));
        String byName = WhatsAppNotificationService.chatKey("com.whatsapp", null, null, "Aai");
        assertFalse(WhatsAppNotificationService.reliableKey(byName));
        assertFalse(WhatsAppNotificationService.reliableKey(null));
    }

    @Test
    public void liveChatsNeverShareANotificationId() {
        java.util.Set<Integer> seen = new java.util.HashSet<>();
        for (int k = 0; k < 150; k++) assertTrue(seen.add(WhatsAppNotificationService.chatId("test-chat-" + k)));
        assertEquals(WhatsAppNotificationService.chatId("test-chat-3"), WhatsAppNotificationService.chatId("test-chat-3"));
    }
}

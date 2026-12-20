package nie.translator.rtranslator.notify;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Family version: which WhatsApp messages are translated, for each "My language". */
public class WorthTest {
    @Test
    public void englishUserGetsMarathiMessages() {
        assertTrue(WhatsAppNotificationService.worth("तुम्ही कसे आहात?", false));
        assertFalse(WhatsAppNotificationService.worth("How are you?", false));
    }

    @Test
    public void marathiUserGetsEnglishMessages() {
        assertTrue(WhatsAppNotificationService.worth("How are you doing today?", true));
        assertFalse(WhatsAppNotificationService.worth("तुम्ही कसे आहात?", true));
        assertFalse(WhatsAppNotificationService.worth("ok", true));          // one word: left alone
        assertFalse(WhatsAppNotificationService.worth("🎤 Voice message (0:12)", true));
        assertFalse(WhatsAppNotificationService.worth("📷 Photo", true));
    }
}

package nie.translator.rtranslator.notify;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;

import org.junit.Test;

/** mr56: WhatsApp group chats are left out of notification translation unless asked for. */
public class GroupFilterTest {
    @Test
    public void groupDetection() {
        assertTrue(WhatsAppNotificationService.isGroup(true, null));
        assertTrue(WhatsAppNotificationService.isGroup(false, "Patil family"));   // older Android: title only
        assertFalse(WhatsAppNotificationService.isGroup(false, null));
        assertFalse(WhatsAppNotificationService.isGroup(false, "  "));
    }

    @Test
    public void groupNameInContactListLetsItThrough() {
        assertTrue(WhatsAppNotificationService.allowedChat(Arrays.asList("patil family"), "Patil Family 🏡"));
        assertFalse(WhatsAppNotificationService.allowedChat(Arrays.asList("ravi"), "Good morning group"));
        assertFalse(WhatsAppNotificationService.allowedChat(Collections.<String>emptyList(), "Patil family"));
        assertFalse(WhatsAppNotificationService.allowedChat(Arrays.asList("ravi"), ""));
    }
}

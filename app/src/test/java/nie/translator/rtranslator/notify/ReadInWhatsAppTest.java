package nie.translator.rtranslator.notify;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.service.notification.NotificationListenerService;

import org.junit.Test;

/** mr88: only WhatsApp taking its own notification away (chat read) clears Gappa's translation; a swipe doesn't. */
public class ReadInWhatsAppTest {
    @Test
    public void appCancelClearsSwipeKeeps() {
        assertTrue(WhatsAppNotificationService.readInWhatsApp(NotificationListenerService.REASON_APP_CANCEL));
        assertTrue(WhatsAppNotificationService.readInWhatsApp(NotificationListenerService.REASON_APP_CANCEL_ALL));
        assertFalse(WhatsAppNotificationService.readInWhatsApp(NotificationListenerService.REASON_CANCEL));
        assertFalse(WhatsAppNotificationService.readInWhatsApp(NotificationListenerService.REASON_CLICK));
    }
}

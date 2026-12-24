package nie.translator.rtranslator.chat;

import androidx.annotation.NonNull;

import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;

import nie.translator.rtranslator.tools.Diagnostics;

/** mr101: receives the relay's wake-ups (chat id + number only) and runs one sync, which fetches and notifies. */
public class PushService extends FirebaseMessagingService {
    @Override
    public void onMessageReceived(@NonNull RemoteMessage msg) {
        // mr118 (review M4): only the relay's test push (with its id) counts for Stay connected; ordinary pushes don't
        if ("ping".equals(msg.getData().get("t"))) {
            try {
                StayConnected.pushArrived(getApplicationContext(), msg.getData().get("n"));
            } catch (Throwable ignored) {
            }
            return;
        }
        try {   // mr131: setup help
            if (SetupHelp.wake(getApplicationContext(), msg.getData().get("t"), msg.getData().get("name"))) return;
        } catch (Throwable e) {
            new Diagnostics.Row("setup_help").note("wake failed: " + e.getClass().getSimpleName()).log();
            return;
        }
        // mr115: a call ringing (or the caller giving up)
        if ("call".equals(msg.getData().get("t"))) {
            try {
                CallRing.push(getApplicationContext(), msg.getData());
            } catch (Throwable e) {
                new Diagnostics.Row("call").note("ring failed: " + e.getClass().getSimpleName()).log();
            }
            return;
        }
        // already on a background thread; a high-priority message gets about 20 s. 12-20: a failed sync no longer just
        // gives up (retry when online + "New message" notification at once; Chat.pushWake)
        try {
            long seq = 0;
            try {
                seq = Long.parseLong(String.valueOf(msg.getData().get("seq")));
            } catch (Exception ignored) {
            }
            Chat.pushWake(getApplicationContext(), msg.getData().get("chat"), seq);
        } catch (Throwable e) {
            new Diagnostics.Row("chat_push").note("wake failed: " + e.getClass().getSimpleName()).log();
        }
    }

    @Override
    public void onNewToken(@NonNull String token) {
        Push.newToken(this, token);
    }
}

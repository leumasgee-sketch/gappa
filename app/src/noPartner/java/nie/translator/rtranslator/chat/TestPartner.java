package nie.translator.rtranslator.chat;

import android.content.Context;

import java.nio.ByteBuffer;

/**
 * Release review A8 (ChatGPT build-7 review, 12-19): the test phone "test partner" (auto-answer, scripted Marathi
 * clips played into the call, the adb set-up receiver) is a test bypass and must not be in Gappa. Gappa builds
 * compile THIS empty stand-in instead (src/noPartner); the real one lives only in src/gappaTest (Gappa Test).
 */
final class TestPartner {
    static boolean on(Context c) {
        return false;
    }

    static boolean camera(Context c) {
        return false;
    }

    interface Voice {
        void said(String text, boolean marathi);

        void talking(boolean on);
    }

    int played, recordBuffers;

    TestPartner(Context c, Voice v) {
        throw new IllegalStateException("no test partner in Gappa");
    }

    void live() {
    }

    void theySaid() {
    }

    void again() {
    }

    void ended() {
    }

    void fill(ByteBuffer buf, int channels, int rate, int bytes) {
    }
}

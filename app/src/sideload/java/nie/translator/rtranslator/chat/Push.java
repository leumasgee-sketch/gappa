package nie.translator.rtranslator.chat;

import android.content.Context;

/** mr101: the sideload APK has no Firebase; chat there keeps its 15-minute check. */
public final class Push {
    private Push() {
    }

    public static boolean on(Context c) {
        return false;
    }

    public static void start(Context c) {
    }

    public static void boot(Context c) {
    }
}

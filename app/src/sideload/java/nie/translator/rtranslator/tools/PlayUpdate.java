package nie.translator.rtranslator.tools;

import android.app.Activity;

/** mr131: the sideload APK updates itself (AppUpdate); Google Play isn't asked. */
public final class PlayUpdate {
    private PlayUpdate() {
    }

    public static void resumed(Activity a) {
    }

    public static void paused(Activity a) {
    }

    public static boolean openStore(Activity a) {
        return false;
    }
}

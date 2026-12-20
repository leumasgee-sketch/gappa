package nie.translator.rtranslator.tools;

import android.content.Context;
import android.content.SharedPreferences;
import android.widget.Toast;

/**
 * mr86 (owner 12-13: toasts are annoying; fine if rare, or shown while getting used to the app and then gone):
 * a routine toast shows only its first SHOW_TIMES times, then stays quiet. Errors and rare, important notices keep
 * using Toast directly.
 */
public final class Hint {
    static final int SHOW_TIMES = 3;
    private static final String PREFS = "hints";

    private Hint() {
    }

    public static void toast(Context c, String key, CharSequence text, int length) {
        if (c == null) return;
        SharedPreferences sp = c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        int n = sp.getInt(key, 0);
        if (!shouldShow(n)) return;
        sp.edit().putInt(key, n + 1).apply();
        Toast.makeText(c, text, length).show();
    }

    public static void toast(Context c, String key, int textRes, int length) {
        if (c == null) return;
        toast(c, key, c.getString(textRes), length);
    }

    /** Pure, for tests. */
    static boolean shouldShow(int shownBefore) {
        return shownBefore < SHOW_TIMES;
    }
}

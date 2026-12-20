/*
 * RTranslator Marathi mr64 (pre-beta recheck, 2026-12-12): who the phone's owner is, for Claude.
 * Replies written from WhatsApp notifications used to go to Claude as "the owner" on every phone, so
 * Claude used the owner's gender and family relationships for everyone. Now each phone describes its
 * own owner: the name they gave when asking for Claude access (none if they never did) and the
 * "I am a woman" switch, only if they have set it.
 */
package nie.translator.rtranslator.family;

import android.content.Context;
import android.content.SharedPreferences;
import android.preference.PreferenceManager;

import nie.translator.rtranslator.culture.CultureStore;

public final class Me {
    public static final String PREF_NAME = "myName";

    private Me() {
    }

    public static void setName(Context context, String name) {
        if (name == null) return;
        PreferenceManager.getDefaultSharedPreferences(context).edit().putString(PREF_NAME, name.trim()).apply();
    }

    public static String name(Context context) {
        String n = PreferenceManager.getDefaultSharedPreferences(context).getString(PREF_NAME, "");
        return n == null ? "" : n.trim();
    }

    /** The "Sender" line for the owner's own messages: never another person's name. */
    public static String asSender(Context context) {
        SharedPreferences p = PreferenceManager.getDefaultSharedPreferences(context);
        String n = name(context);
        String who = n.isEmpty() ? "the phone's owner (name not given)" : n + " (the phone's owner)";
        if (p.contains(CultureStore.PREF_SPEAKER_WOMAN))
            who += p.getBoolean(CultureStore.PREF_SPEAKER_WOMAN, false) ? ", a woman" : ", a man";
        return who;
    }
}

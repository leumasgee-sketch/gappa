package nie.translator.rtranslator.tools;

import android.content.Context;

import nie.translator.rtranslator.R;
import nie.translator.rtranslator.culture.Annotator;
import nie.translator.rtranslator.culture.Romanizer;
import nie.translator.rtranslator.family.MyLanguage;

/**
 * mr86 (owner 12-13: two Marathi versions side by side don't help someone who can't read Marathi): instead of Claude's Marathi and the offline Marathi side by side, what each one SAYS, in the phone owner's
 * language, translated back on the phone (offline, no cost). "Claude's version says" always (when it isn't already
 * in the owner's language); "Offline would have said" only when the offline version means something different.
 * Background threads only (runs the offline model).
 */
public final class BackCheck {
    /** chrF (0-100) between the two readable versions at or above which they count as saying the same thing. */
    static final double SAME = 60;

    private BackCheck() {
    }

    public static String note(Context c, String claude, String offline) {
        if (claude == null || claude.trim().isEmpty()) return "";
        boolean claudeReadable = readable(c, claude);
        String cSays = claudeReadable ? claude.trim() : back(c, claude);
        String oSays = "";
        if (offline != null && !offline.trim().isEmpty() && !offline.trim().equals(claude.trim()))
            oSays = readable(c, offline) ? offline.trim() : back(c, offline);
        double sim = oSays.isEmpty() || cSays.isEmpty() ? 100 : Annotator.chrF(oSays, cSays);
        return compose(claudeReadable ? "" : cSays, oSays, sim,
                MyLanguage.str(c, R.string.check_claude_says, "%s"), MyLanguage.str(c, R.string.check_offline_said, "%s"));
    }

    /** mr91: a re-check found the meaning changed: Claude's version says (when needed) + always what offline would have said. */
    public static String changed(Context c, String claude, String offline) {
        if (claude == null || claude.trim().isEmpty()) return "";
        boolean claudeReadable = readable(c, claude);
        String cSays = claudeReadable ? "" : back(c, claude);
        String oSays = offline == null || offline.trim().isEmpty() ? "" : readable(c, offline) ? offline.trim() : back(c, offline);
        return compose(cSays, oSays, 0, MyLanguage.str(c, R.string.check_claude_says, "%s"), MyLanguage.str(c, R.string.check_offline_said, "%s"));
    }

    /** Pure, for tests. claudeSays empty = not shown (already readable). */
    static String compose(String claudeSays, String offlineSays, double sim, String claudeLabel, String offlineLabel) {
        StringBuilder b = new StringBuilder();
        if (claudeSays != null && !claudeSays.isEmpty()) b.append(claudeLabel.replace("%s", claudeSays));
        if (offlineSays != null && !offlineSays.isEmpty() && sim < SAME) {
            if (b.length() > 0) b.append('\n');
            b.append(offlineLabel.replace("%s", offlineSays));
        }
        return b.toString();
    }

    /** The text is already in the phone owner's language. */
    private static boolean readable(Context c, String text) {
        return Romanizer.hasDevanagari(text) == MyLanguage.isMarathi(c);
    }

    private static String back(Context c, String text) {
        try {
            return nie.translator.rtranslator.chats.ChatTranslate.translate(c, text, Romanizer.hasDevanagari(text)).trim();
        } catch (Throwable e) {
            return "";
        }
    }
}

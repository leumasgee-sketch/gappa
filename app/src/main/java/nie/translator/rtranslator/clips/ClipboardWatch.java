package nie.translator.rtranslator.clips;

import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Build;
import android.os.PersistableBundle;

import androidx.preference.PreferenceManager;

/**
 * mr25 (the owner's choice, 2026-12-11): copy a message in WhatsApp, open RT Marathi, and it is
 * translated straight away, with no paste step. WhatsApp text messages have no Share button, and
 * long-press selects the whole message, so the text-selection menu isn't offered there.
 *
 * When the Walkie Talkie screen gets focus, the clipboard is read once. Text is taken only if it is
 * new (not the last text handled, kept as a hash), was copied in the last 10 minutes, isn't marked
 * sensitive by the app it came from, and doesn't look like a password, code or link. Text the app
 * copies itself is remembered so it is never translated back.
 */
public final class ClipboardWatch {
    private static final String PREF = "clipboardLastHash";
    private static final long MAX_AGE_MS = 10 * 60 * 1000L;

    private ClipboardWatch() {
    }

    /** New copied text to translate, or null. Call only while the app's window has focus. */
    public static String takeNew(Context context) {
        try {
            ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null || !cm.hasPrimaryClip()) return null;
            ClipData clip = cm.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0) return null;
            ClipDescription d = clip.getDescription();
            if (d != null) {
                if (Build.VERSION.SDK_INT >= 26 && d.getTimestamp() > 0 && System.currentTimeMillis() - d.getTimestamp() > MAX_AGE_MS) return null;
                PersistableBundle extras = d.getExtras();
                if (extras != null && (extras.getBoolean("android.content.extra.IS_SENSITIVE", false))) return null;
            }
            CharSequence cs = clip.getItemAt(0).getText();
            String text = cs == null ? "" : cs.toString().trim();
            lastSkip = null;
            if (text.isEmpty() || looksPrivate(text)) return null;
            String h = hash(text);
            if (h.equals(PreferenceManager.getDefaultSharedPreferences(context).getString(PREF, ""))) return null;
            PreferenceManager.getDefaultSharedPreferences(context).edit().putString(PREF, h).apply();
            // mr27: a copied build message (commands, paths, code) ran 38 s as "Marathi" and looped: skip
            // code-like text, and very long text (copy a part instead)
            if (text.length() > MAX_CHARS) { lastSkip = "Copied text is too long (" + text.length() + " characters). Copy a smaller part."; return null; }
            if (looksLikeCode(text)) { lastSkip = "Copied text looks like code or commands: not translated."; return null; }
            return text;
        } catch (Throwable t) {
            return null;
        }
    }

    /** Longest copied text that is translated (a long WhatsApp message is about 600-1,000 characters). */
    static final int MAX_CHARS = 2000;
    /** Why the last new copied text was skipped, for a short notice; null if it was not. */
    public static volatile String lastSkip = null;

    /** Code fences, shell prompts, paths and many code symbols. */
    static boolean looksLikeCode(String t) {
        if (t.contains("```")) return true;
        int lines = 0, codeLines = 0;
        for (String line : t.split("\n")) {
            String l = line.trim();
            if (l.isEmpty()) continue;
            lines++;
            if (l.matches("^(\\$|#|cd |ls |cp |mv |rm |mkdir |tmux |ssh |scp |curl |wget |sudo |apt |git |\\./|adb |unzip |sha256sum |export |echo |cat ).*")
                    || l.matches(".*(&&|\\|\\s|~/|\\{\\s*$|;\\s*$|\\$\\(|\\$\\{|=>|\\(\\)\\s*\\{).*")) codeLines++;
        }
        if (lines >= 2 && codeLines * 4 >= lines) return true;
        if (lines == 1 && codeLines == 1) return true;   // mr30: one copied command line
        if (t.matches("(?s).*\\b([0-9A-Fa-f]{2}:){7,}[0-9A-Fa-f]{2}\\b.*")) return true;   // mr30: key fingerprints
        int sym = 0, letters = 0;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if ("{}[]<>|$~`\\;=/_*#@&^".indexOf(c) >= 0) sym++;
            else if (Character.isLetter(c)) letters++;
        }
        return letters > 0 && sym * 8 > letters;
    }

    /** mr34: hand the current copied text back, so the translator window picks it up when it next has focus. */
    public static void giveBack(Context context) {
        PreferenceManager.getDefaultSharedPreferences(context).edit().remove(PREF).apply();
    }

    /** Text the app copies itself (translations): never picked up again. */
    public static void remember(Context context, String text) {
        if (text == null) return;
        PreferenceManager.getDefaultSharedPreferences(context).edit().putString(PREF, hash(text.trim())).apply();
    }

    /** One "word" with no spaces that is a link, a code or a password-like mix; or only digits. */
    static boolean looksPrivate(String t) {
        if (t.matches("(?s).*\\s.*")) return t.matches("(?i)\\s*https?://\\S+\\s*");
        if (t.matches("(?i)(https?://|www\\.)\\S*")) return true;
        boolean letters = t.matches(".*\\p{L}.*"), digits = t.matches(".*\\d.*");
        return (letters && digits) || (!letters && t.length() >= 4) || t.length() >= 16;
    }

    private static String hash(String s) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] b = md.digest(s.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 12; i++) sb.append(String.format(java.util.Locale.US, "%02x", b[i]));
            return sb.toString();
        } catch (Exception e) {
            return String.valueOf(s.hashCode());
        }
    }
}

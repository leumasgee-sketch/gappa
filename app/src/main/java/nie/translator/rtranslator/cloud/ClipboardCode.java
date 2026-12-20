/*
 * RTranslator Marathi (mr61, pre-beta review item 8): a family code copied from WhatsApp is picked up by the app.
 *
 * the owner sends a relative their code (rtf-…) in a message. They tap and hold it, Copy, and open the app: when the
 * app has no Claude key yet and the clipboard holds exactly one family code, it asks "Use this family code?" once
 * for that code. Yes saves it (encrypted, ClaudeKey) and switches Claude mode on. Nothing else on the clipboard
 * is read or kept. Android only lets the app read the clipboard while it is on screen and focused.
 *
 * Licensed under the Apache License, Version 2.0.
 */

package nie.translator.rtranslator.cloud;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import nie.translator.rtranslator.R;
import nie.translator.rtranslator.family.MyLanguage;
import nie.translator.rtranslator.tools.Diagnostics;

public final class ClipboardCode {
    private static final String PREF_OFFERED = "clipboardCodeOffered";   // hash of the last code offered
    private static final Pattern CODE = Pattern.compile("(?<![a-z0-9-])(rtf-[a-z0-9]{12})(?![a-z0-9])");

    private ClipboardCode() {
    }

    /** The one family code in the text, or null (none, or more than one). Pure, for tests. */
    public static String find(CharSequence text) {
        if (text == null || text.length() > 2000) return null;
        Matcher m = CODE.matcher(text.toString().toLowerCase(java.util.Locale.ROOT));
        if (!m.find()) return null;
        String code = m.group(1);
        while (m.find()) if (!m.group(1).equals(code)) return null;
        return code;
    }

    /** Call from onWindowFocusChanged(true). done runs after a code was saved (may be null). */
    public static void offer(final Activity a, final Runnable done) {
        try {
            if (!ClaudeKey.get(a).isEmpty()) return;
            ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null || !cm.hasPrimaryClip()) return;
            ClipData clip = cm.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0) return;
            final String code = find(clip.getItemAt(0).coerceToText(a));
            if (code == null) return;
            final SharedPreferences p = androidx.preference.PreferenceManager.getDefaultSharedPreferences(a);
            String h = Integer.toHexString(code.hashCode());
            if (h.equals(p.getString(PREF_OFFERED, ""))) return;   // asked once per code
            p.edit().putString(PREF_OFFERED, h).apply();
            new AlertDialog.Builder(a)
                    .setTitle(MyLanguage.str(a, R.string.clip_code_title))
                    .setMessage(MyLanguage.str(a, R.string.clip_code_message))
                    .setPositiveButton(MyLanguage.str(a, R.string.clip_code_yes), (d, w) -> {
                        if (ClaudeKey.set(a, code)) {
                            p.edit().putBoolean(ClaudeTranslator.PREF_ON, true).apply();
                            new Diagnostics.Row("family_code").note("taken from clipboard").log();
                            android.widget.Toast.makeText(a, MyLanguage.str(a, R.string.clip_code_saved), android.widget.Toast.LENGTH_LONG).show();
                            if (done != null) done.run();
                        }
                    })
                    .setNegativeButton(MyLanguage.str(a, R.string.clip_code_no), null)
                    .show();
        } catch (RuntimeException ignored) {
            // clipboard not readable now: nothing to offer
        }
    }
}

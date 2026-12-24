/*
 * RTranslator Marathi (family version): "My language" (Marathi or English).
 *
 * the owner's phone stays on English: Marathi WhatsApp messages are shown in English and "Reply in
 * English" sends Marathi. A relative who picks Marathi gets the mirror image: English WhatsApp
 * messages are shown in Marathi, "Reply in Marathi" sends English, and the app's own screens and
 * notifications are in Marathi (values-mr), whatever language the phone itself is set to.
 *
 * Licensed under the Apache License, Version 2.0.
 */

package nie.translator.rtranslator.family;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.os.Build;
import android.os.LocaleList;

import androidx.preference.PreferenceManager;

import java.util.Locale;

public final class MyLanguage {
    public static final String PREF = "myLanguage";
    public static final String MARATHI = "mr", ENGLISH = "en";
    /** Set once the user has chosen (first-run screen or Settings). */
    public static final String PREF_CHOSEN = "myLanguageChosen";

    private MyLanguage() {
    }

    public static String get(Context context) {
        SharedPreferences p = PreferenceManager.getDefaultSharedPreferences(context);
        return MARATHI.equals(p.getString(PREF, ENGLISH)) ? MARATHI : ENGLISH;
    }

    /** True for a Marathi speaker: incoming English is translated to Marathi, replies go out in English. */
    public static boolean isMarathi(Context context) {
        return MARATHI.equals(get(context));
    }

    public static void set(Context context, String lang) {
        PreferenceManager.getDefaultSharedPreferences(context).edit()
                .putString(PREF, MARATHI.equals(lang) ? MARATHI : ENGLISH)
                .putBoolean(PREF_CHOSEN, true).apply();
    }

    /** mr126: written to storage before this returns (the app is about to restart). */
    public static void setNow(Context context, String lang) {
        PreferenceManager.getDefaultSharedPreferences(context).edit()
                .putString(PREF, MARATHI.equals(lang) ? MARATHI : ENGLISH)
                .putBoolean(PREF_CHOSEN, true).commit();
    }

    public static boolean chosen(Context context) {
        return PreferenceManager.getDefaultSharedPreferences(context).getBoolean(PREF_CHOSEN, false);
    }

    /**
     * A context whose resources follow "My language" (used by activities in attachBaseContext and by
     * services for notification text). English keeps the phone's own setting untouched.
     * mr112: the same context also carries Gappa's text size (Android's font size times Settings > Text size).
     */
    public static Context wrap(Context base) {
        if (base == null) return null;
        Locale want;
        float scale;
        try {
            want = isMarathi(base) ? new Locale("mr", "IN") : Locale.ENGLISH;
            scale = nie.translator.rtranslator.tools.Ui.fontScale(base);
        } catch (Throwable t) {
            return base;   // preferences not readable yet (very early start)
        }
        Configuration c = new Configuration(base.getResources().getConfiguration());
        Locale now = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N ? c.getLocales().get(0) : c.locale;
        boolean sameLocale = now != null && now.getLanguage().equals(want.getLanguage());
        boolean sameScale = Math.abs(c.fontScale - scale) < 0.01f;
        if (sameLocale && sameScale) return base;
        if (!sameLocale) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) c.setLocales(new LocaleList(want));
            else c.locale = want;
        }
        c.fontScale = scale;
        return base.createConfigurationContext(c);
    }

    /**
     * mr99: the same choice as a configuration override (only the locale set), for Activity.applyOverrideConfiguration.
     * Android keeps an override across configuration changes; a context made in attachBaseContext alone can fall back
     * to the phone's language after one (the main screen menu showed English on a Marathi phone). Null = no change.
     * mr112: also the text size.
     */
    public static Configuration overrideConfig(Context base) {
        if (base == null) return null;
        Locale want;
        float scale;
        try {
            want = isMarathi(base) ? new Locale("mr", "IN") : Locale.ENGLISH;
            scale = nie.translator.rtranslator.tools.Ui.fontScale(base);
        } catch (Throwable t) {
            return null;
        }
        Configuration sys = base.getResources().getConfiguration();
        Locale now = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N ? sys.getLocales().get(0) : sys.locale;
        boolean sameLocale = now != null && now.getLanguage().equals(want.getLanguage());
        boolean sameScale = Math.abs(android.content.res.Resources.getSystem().getConfiguration().fontScale - scale) < 0.01f;
        if (sameLocale && sameScale) return null;
        Configuration c = new Configuration();
        if (!sameLocale) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) c.setLocales(new LocaleList(want));
            else c.locale = want;
        }
        if (!sameScale) c.fontScale = scale;
        return c;
    }

    /** A string in "My language", for code that only has an application or service context. */
    public static String str(Context context, int id, Object... args) {
        Context c = wrap(context);
        return args.length == 0 ? c.getString(id) : c.getString(id, args);
    }

    /** mr88 (UI plan U1): an inline English/Marathi pair, for screen text that isn't a string resource. */
    public static String pick(Context context, String english, String marathi) {
        return context != null && isMarathi(context) ? marathi : english;
    }
}

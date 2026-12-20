/*
 * RTranslator Marathi mr66 (targetSdk 36): from Android 13 an app must ask before it may show
 * notifications. Without it the WhatsApp translations, the model download progress and Quick
 * translate are invisible. Asked once from the setup screen and once from the main screen; after
 * that the person can turn it on in Android's app settings.
 * mr72: also asks for the microphone in the same prompt (upstream only asked in automatic mic mode,
 * so a fresh install never asked and every mic button did nothing).
 */
package nie.translator.rtranslator.family;

import android.app.Activity;
import android.content.pm.PackageManager;
import android.os.Build;
import android.preference.PreferenceManager;

public final class NotifPermission {
    private static final String PERM = "android.permission.POST_NOTIFICATIONS";
    private static final String PREF_ASKED = "notifPermissionAsked";
    private static final String MIC = android.Manifest.permission.RECORD_AUDIO;
    private static final String PREF_MIC_ASKED = "micPermissionAsked72";
    // mr118 (12-20 test: answering a video call stalled behind Android's camera prompt until the caller gave up):
    // calls builds ask for the camera up front too, once, so answering is one tap
    private static final String CAM = android.Manifest.permission.CAMERA;
    private static final String PREF_CAM_ASKED = "camPermissionAsked118";
    public static final int REQUEST = 7466;

    private NotifPermission() {
    }

    public static boolean granted(Activity a) {
        return Build.VERSION.SDK_INT < 33 || a.checkSelfPermission(PERM) == PackageManager.PERMISSION_GRANTED;
    }

    /** Asks once per install (Android itself stops asking after two refusals). */
    public static void askOnce(Activity a) {
        android.content.SharedPreferences p = PreferenceManager.getDefaultSharedPreferences(a);
        java.util.ArrayList<String> ask = new java.util.ArrayList<>();
        if (!granted(a) && !p.getBoolean(PREF_ASKED, false)) ask.add(PERM);
        if (a.checkSelfPermission(MIC) != PackageManager.PERMISSION_GRANTED && !p.getBoolean(PREF_MIC_ASKED, false)) ask.add(MIC);
        if (nie.translator.rtranslator.BuildConfig.CALLS && a.checkSelfPermission(CAM) != PackageManager.PERMISSION_GRANTED
                && !p.getBoolean(PREF_CAM_ASKED, false)) ask.add(CAM);
        if (ask.isEmpty()) return;
        p.edit().putBoolean(PREF_ASKED, true).putBoolean(PREF_MIC_ASKED, true).putBoolean(PREF_CAM_ASKED, true).apply();
        a.requestPermissions(ask.toArray(new String[0]), REQUEST);
    }
}

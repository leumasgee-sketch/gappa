/*
 * RTranslator Marathi mr66 (targetSdk 36 for Google Play): from Android 15, apps targeting 35+ are
 * drawn edge to edge (behind the status and navigation bars) and from 36 there is no opt-out. Every
 * activity here has its own toolbar (NoActionBar themes), so one rule covers them all: pad each
 * activity's content by the system bars, display cutout and keyboard, once, when it starts.
 * Floating and translucent activities (dialogs, share trampolines) are left alone.
 */
package nie.translator.rtranslator.tools;

import android.app.Activity;
import android.app.Application;
import android.content.res.TypedArray;
import android.os.Build;
import android.os.Bundle;
import android.view.View;

import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

public final class EdgeToEdge implements Application.ActivityLifecycleCallbacks {
    private static final int TAG = nie.translator.rtranslator.R.id.edge_to_edge_done;   // marks "already done"

    public static void install(Application app) {
        if (Build.VERSION.SDK_INT >= 35) app.registerActivityLifecycleCallbacks(new EdgeToEdge());
    }

    @Override
    public void onActivityStarted(Activity a) {
        if (a.getWindow() == null || a.getWindow().isFloating() || translucent(a)) return;
        final View content = a.findViewById(android.R.id.content);
        if (content == null || content.getTag(TAG) != null) return;
        content.setTag(TAG, Boolean.TRUE);
        // Only a window-decor action bar already sits below the status bar. mr72: not getActionBar(), which is also
        // set by setActionBar(toolbar) (Settings and others), whose toolbar is inside the content and was hidden under
        // the status bar.
        // mr73: every screen gets the top padding (mr72's LAYOUT_FULLSCREEN exception hid the main screen's bar).
        final boolean frameworkBar = a.getWindow().hasFeature(android.view.Window.FEATURE_ACTION_BAR);
        ViewCompat.setOnApplyWindowInsetsListener(content, (v, insets) -> {
            Insets b = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout()
                    | WindowInsetsCompat.Type.ime());
            v.setPadding(b.left, frameworkBar ? 0 : b.top, b.right, b.bottom);
            return WindowInsetsCompat.CONSUMED;
        });
        ViewCompat.requestApplyInsets(content);
    }

    private static boolean translucent(Activity a) {
        TypedArray t = a.getTheme().obtainStyledAttributes(new int[]{android.R.attr.windowIsTranslucent});
        try {
            return t.getBoolean(0, false);
        } finally {
            t.recycle();
        }
    }

    @Override public void onActivityCreated(Activity a, Bundle b) { }
    @Override public void onActivityResumed(Activity a) { }
    @Override public void onActivityPaused(Activity a) { }
    @Override public void onActivityStopped(Activity a) { }
    @Override public void onActivitySaveInstanceState(Activity a, Bundle b) { }
    @Override public void onActivityDestroyed(Activity a) { }
}

/*
 * Gappa mr126 (testing: switching the language left menus in the old one until the app was closed; a clean restart
 * beats a flaky in-place switch): closes Gappa and opens
 * it again. It runs in its own small process (":restart" in the manifest), so it is still there to open Gappa once the
 * old process, with everything it holds in the old language, is gone.
 * Licensed under the Apache License, Version 2.0.
 */
package nie.translator.rtranslator.tools;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Process;

public final class RestartActivity extends Activity {
    private static final String EXTRA_PID = "pid";

    public static void restart(Activity from) {
        from.startActivity(new Intent(from, RestartActivity.class).putExtra(EXTRA_PID, Process.myPid())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
    }

    /** True in the helper's own process: the app's start-up work must not run there. */
    public static boolean isHelperProcess(Context c) {
        String name;
        if (android.os.Build.VERSION.SDK_INT >= 28) name = android.app.Application.getProcessName();
        else try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader("/proc/self/cmdline"))) {
            name = r.readLine();
        } catch (java.io.IOException e) {
            return false;
        }
        return name != null && name.trim().endsWith(":restart");
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        int old = getIntent().getIntExtra(EXTRA_PID, 0);
        if (old > 0 && old != Process.myPid()) Process.killProcess(old);   // Android only allows this for our own app
        Intent open = getPackageManager().getLaunchIntentForPackage(getPackageName());
        if (open != null) startActivity(open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        finish();
        Runtime.getRuntime().exit(0);
    }
}

/*
 * Gappa (mr13): records why the app stopped.
 *
 * 1. Java crash: the full error and stack trace go to
 *    Downloads/Gappa-crash-<date>-<time>.txt (written before the app closes), plus a
 *    "crash" row in the diagnostics CSV.
 * 2. Every start (Android 11+): Android's own record of how earlier runs ended (crash, native
 *    crash, low memory kill, freeze, user swipe...) is added to the diagnostics CSV as "last_exit"
 *    rows, with the memory the app used at that moment. Crashes, native crashes, freezes and low
 *    memory kills are also written in full to a crash file. This catches deaths a Java handler
 *    can't see, such as a crash inside the ONNX runtime or Android closing the app for memory.
 *
 * Nothing here contains recognised or translated text.
 *
 * Licensed under the Apache License, Version 2.0.
 */

package nie.translator.rtranslator.tools;

import nie.translator.rtranslator.R;
import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.Log;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public final class CrashRecorder {
    private static final String TAG = "CrashRecorder";
    private static final String PREFS = "crash_recorder";
    private static final String KEY_LAST_EXIT_SEEN = "lastExitTimestamp";

    private CrashRecorder() {
    }

    /** Call once from Application.onCreate, after Diagnostics.init. */
    public static void install(final Context context) {
        final Context app = context.getApplicationContext();
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override
            public void uncaughtException(Thread thread, Throwable error) {
                try {
                    StringWriter trace = new StringWriter();
                    error.printStackTrace(new PrintWriter(trace));
                    String text = app.getString(R.string.app_name) + " " + Diagnostics.appVersion(app) + " crash at " + now() + "\nThread: " + thread.getName()
                            + "\nMemory (PSS): " + (android.os.Debug.getPss() / 1024) + " MB\n\n" + trace + "\n";
                    new DownloadsFile(app, "Gappa-crash-", ".txt", "text/plain", "").append(text);
                    new Diagnostics.Row("crash").note(error.getClass().getSimpleName() + " in " + thread.getName()).logNow();
                } catch (Throwable ignored) {
                    // never hide the original crash
                }
                if (previous != null) {
                    previous.uncaughtException(thread, error);
                }
            }
        });
        new Thread(new Runnable() {
            @Override
            public void run() {
                recordPreviousExits(app);
            }
        }, "exitReasons").start();
    }

    private static void recordPreviousExits(Context app) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return;
        try {
            ActivityManager am = (ActivityManager) app.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return;
            List<ApplicationExitInfo> exits = am.getHistoricalProcessExitReasons(app.getPackageName(), 0, 10);
            SharedPreferences prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            long lastSeen = prefs.getLong(KEY_LAST_EXIT_SEEN, 0);
            long newest = lastSeen;
            StringBuilder details = new StringBuilder();
            // the list is newest first; log oldest first
            for (int i = exits.size() - 1; i >= 0; i--) {
                ApplicationExitInfo exit = exits.get(i);
                if (exit.getTimestamp() <= lastSeen) continue;
                newest = Math.max(newest, exit.getTimestamp());
                String when = format(exit.getTimestamp());
                String reason = reasonName(exit.getReason());
                String description = exit.getDescription() != null ? exit.getDescription() : "";
                new Diagnostics.Row("last_exit").engine(reason)
                        .note("at " + when + "; pss " + exit.getPss() / 1024 + " MB; rss " + exit.getRss() / 1024
                                + " MB; importance " + exit.getImportance() + "; status " + exit.getStatus() + "; " + description)
                        .log();
                int r = exit.getReason();
                if (r == ApplicationExitInfo.REASON_CRASH || r == ApplicationExitInfo.REASON_CRASH_NATIVE
                        || r == ApplicationExitInfo.REASON_ANR || r == ApplicationExitInfo.REASON_LOW_MEMORY
                        || r == ApplicationExitInfo.REASON_SIGNALED || r == ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE) {
                    details.append("Earlier run ended at ").append(when).append(": ").append(reason)
                            .append("\nDescription: ").append(description)
                            .append("\nMemory at the end: PSS ").append(exit.getPss() / 1024).append(" MB, RSS ").append(exit.getRss() / 1024)
                            .append(" MB\nImportance: ").append(exit.getImportance()).append(", status: ").append(exit.getStatus()).append("\n\n");
                }
            }
            if (details.length() > 0) {
                new DownloadsFile(app, "Gappa-crash-", ".txt", "text/plain", "")
                        .append(app.getString(R.string.app_name) + " " + Diagnostics.appVersion(app) + ": how earlier runs ended (recorded at " + now() + ")\n\n" + details);
            }
            prefs.edit().putLong(KEY_LAST_EXIT_SEEN, newest).apply();
        } catch (Throwable t) {
            Log.e(TAG, "Could not read exit reasons", t);
        }
    }

    private static String reasonName(int reason) {
        switch (reason) {
            case ApplicationExitInfo.REASON_EXIT_SELF: return "exit_self";
            case ApplicationExitInfo.REASON_SIGNALED: return "signaled";
            case ApplicationExitInfo.REASON_LOW_MEMORY: return "low_memory";
            case ApplicationExitInfo.REASON_CRASH: return "crash";
            case ApplicationExitInfo.REASON_CRASH_NATIVE: return "crash_native";
            case ApplicationExitInfo.REASON_ANR: return "not_responding";
            case ApplicationExitInfo.REASON_INITIALIZATION_FAILURE: return "init_failure";
            case ApplicationExitInfo.REASON_PERMISSION_CHANGE: return "permission_change";
            case ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE: return "excessive_resources";
            case ApplicationExitInfo.REASON_USER_REQUESTED: return "user_requested";
            case ApplicationExitInfo.REASON_USER_STOPPED: return "user_stopped";
            case ApplicationExitInfo.REASON_DEPENDENCY_DIED: return "dependency_died";
            case ApplicationExitInfo.REASON_OTHER: return "other";
            default: return "unknown_" + reason;
        }
    }

    private static String now() {
        return format(System.currentTimeMillis());
    }

    private static String format(long time) {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date(time));
    }
}

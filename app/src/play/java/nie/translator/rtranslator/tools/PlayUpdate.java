/*
 * mr131 (owner 12-26): asks Google Play for a newer Gappa when one of the three main screens opens, and shows Play's
 * own "Update available?" question. The download runs while Gappa stays usable; then Gappa asks to restart (Play
 * installs it). Never during a call. Gappa installed any other way (test APKs) gets no answer from Play: nothing shows.
 * https://developer.android.com/guide/playcore/in-app-updates/kotlin-java
 * Licensed under the Apache License, Version 2.0.
 */
package nie.translator.rtranslator.tools;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;

import com.google.android.play.core.appupdate.AppUpdateInfo;
import com.google.android.play.core.appupdate.AppUpdateManager;
import com.google.android.play.core.appupdate.AppUpdateManagerFactory;
import com.google.android.play.core.appupdate.AppUpdateOptions;
import com.google.android.play.core.install.InstallStateUpdatedListener;
import com.google.android.play.core.install.model.AppUpdateType;
import com.google.android.play.core.install.model.InstallStatus;
import com.google.android.play.core.install.model.UpdateAvailability;

import java.lang.ref.WeakReference;

import nie.translator.rtranslator.chat.CallSession;
import nie.translator.rtranslator.chat.ChatActivity;
import nie.translator.rtranslator.family.MyLanguage;

public final class PlayUpdate {
    private static final int REQUEST = 7531;
    private static AppUpdateManager manager;                       // main thread only, like everything here
    private static WeakReference<Activity> screen = new WeakReference<>(null);
    private static AlertDialog restart;

    /** The download finished while Gappa is open: ask right away, on whichever main screen is in front. */
    private static final InstallStateUpdatedListener listener = s -> {
        if (s.installStatus() == InstallStatus.DOWNLOADED) {
            log("downloaded");
            Activity a = screen.get();
            if (a != null) resumed(a);
        } else if (s.installStatus() == InstallStatus.FAILED) log("failed " + s.installErrorCode());
    };

    private PlayUpdate() {
    }

    /** From onResume of Chats, Translate and History. */
    public static void resumed(Activity a) {
        screen = new WeakReference<>(a);
        try {
            if (manager == null) {
                manager = AppUpdateManagerFactory.create(a.getApplicationContext());
                manager.registerListener(listener);
            }
            manager.getAppUpdateInfo().addOnSuccessListener(info -> {
                try {
                    answer(a, info);
                } catch (Throwable e) {
                    log("failed: " + e.getClass().getSimpleName());
                }
            });   // no answer (offline, not from Play): quiet, asked again next time
        } catch (Throwable e) {
            log("failed: " + e.getClass().getSimpleName());
        }
    }

    public static void paused(Activity a) {
        if (screen.get() == a) screen = new WeakReference<>(null);
    }

    private static void answer(Activity a, AppUpdateInfo info) throws android.content.IntentSender.SendIntentException {
        if (screen.get() != a || a.isFinishing() || a.isDestroyed() || CallSession.onCall()) return;
        SharedPreferences p = a.getSharedPreferences("play_update", Context.MODE_PRIVATE);
        int v = info.availableVersionCode();
        long now = System.currentTimeMillis();
        if (info.installStatus() == InstallStatus.DOWNLOADED) {
            if (restart != null && restart.isShowing()) return;
            if (!UpdateRule.due(v, p.getInt("restartV", 0), p.getLong("restartAt", 0), now, UpdateRule.RESTART_EVERY_MS)) return;
            p.edit().putInt("restartV", v).putLong("restartAt", now).apply();
            askRestart(a);
        } else if (info.updateAvailability() == UpdateAvailability.UPDATE_AVAILABLE && info.isUpdateTypeAllowed(AppUpdateType.FLEXIBLE)
                && info.installStatus() != InstallStatus.DOWNLOADING && info.installStatus() != InstallStatus.PENDING) {
            if (!UpdateRule.due(v, p.getInt("askV", 0), p.getLong("askAt", 0), now, UpdateRule.ASK_EVERY_MS)) return;
            p.edit().putInt("askV", v).putLong("askAt", now).apply();
            log("asked, version code " + v);
            manager.startUpdateFlowForResult(info, a, AppUpdateOptions.newBuilder(AppUpdateType.FLEXIBLE).build(), REQUEST);
        }
    }

    private static void askRestart(Activity a) {
        restart = new AlertDialog.Builder(a)
                .setTitle(MyLanguage.pick(a, "Gappa's update is ready", "गप्पाचे अपडेट तयार आहे"))
                .setMessage(MyLanguage.pick(a, "Gappa closes for a moment and opens again. Your messages and settings stay.",
                        "गप्पा क्षणभर बंद होऊन पुन्हा उघडेल. तुमचे संदेश आणि सेटिंग्ज तशाच राहतील."))
                .setPositiveButton(MyLanguage.pick(a, "Restart now", "आत्ता पुन्हा सुरू करा"), (d, w) -> {
                    if (CallSession.onCall()) return;   // a call came in while the question was open
                    ChatActivity.keepDrafts(a);
                    log("restart");
                    manager.completeUpdate();
                })
                .setNegativeButton(MyLanguage.pick(a, "Later", "नंतर"), null)
                .show();
    }

    /** Settings > Version: Gappa's page in Play, where "Update" shows when there is one. */
    public static boolean openStore(Activity a) {
        Uri page = Uri.parse("https://play.google.com/store/apps/details?id=" + a.getPackageName());
        try {
            a.startActivity(new Intent(Intent.ACTION_VIEW, page).setPackage("com.android.vending"));
            return true;
        } catch (Throwable e) {
            try {
                a.startActivity(new Intent(Intent.ACTION_VIEW, page));
                return true;
            } catch (Throwable ignored) {
                return false;
            }
        }
    }

    private static void log(String s) {
        new Diagnostics.Row("play_update").note(s).log();
    }
}

/*
 * Gappa (12-20, after a message sat on one tick because the phone held the app back):
 * Android never grants the background exemption by itself, so
 *  1. (not done: Android's one-tap "always run in background" popup is not allowed on Play for chat apps that use
 *     Firebase push; setup keeps its app-info steps);
 *  2. every main tab shows a "messages may arrive late" bar whenever the exemption is off (after setup), one tap
 *     to fix, gone the moment it's allowed.
 * Licensed under the Apache License, Version 2.0.
 */
package nie.translator.rtranslator.tools;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import nie.translator.rtranslator.family.MyLanguage;

public final class BatteryCheck {
    private BatteryCheck() {
    }

    /** True when the phone won't hold Gappa back in the background. */
    public static boolean free(Context c) {
        try {
            PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
            return pm == null || pm.isIgnoringBatteryOptimizations(c.getPackageName());
        } catch (Throwable t) {
            return true;
        }
    }

    /**
     * 12-20: what really stops messages and calls arriving. Stock "Optimized" battery (Pixel, Moto, Samsung) still
     * lets high-priority pushes through, so it only counts on makers known to kill optimized apps.
     * Returns null when nothing is wrong, else "restricted" | "notifications" | "optimized".
     */
    public static String problem(Context c) {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                android.app.ActivityManager am = (android.app.ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
                if (am != null && am.isBackgroundRestricted()) return "restricted";
            }
            if (!androidx.core.app.NotificationManagerCompat.from(c).areNotificationsEnabled()) return "notifications";
            if (!free(c) && killerMaker(android.os.Build.MANUFACTURER)) return "optimized";
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** Pure: phone makers whose battery saver stops "optimized" apps from getting pushes. */
    static boolean killerMaker(String maker) {
        String m = maker == null ? "" : maker.toLowerCase(java.util.Locale.ROOT);
        for (String k : new String[]{"xiaomi", "redmi", "poco", "oppo", "realme", "vivo", "iqoo", "oneplus", "huawei", "honor", "meizu", "asus", "tecno", "infinix", "itel"})
            if (m.contains(k)) return true;
        return false;
    }

    /**
     * Gappa's app info page (Battery > Unrestricted). Not Android's one-tap popup (REQUEST_IGNORE_BATTERY_OPTIMIZATIONS):
     * Android's rules list a chat/calling app that uses Firebase push as "Not acceptable" for it, so Play would refuse.
     */
    public static void ask(Activity a) {
        if ("notifications".equals(problem(a)) && android.os.Build.VERSION.SDK_INT >= 26) {
            try {
                a.startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, a.getPackageName()));
                new Diagnostics.Row("battery").note("asked: notifications").log();
                return;
            } catch (Throwable ignored) {
            }
        }
        try {
            a.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + a.getPackageName())));
            new Diagnostics.Row("battery").note("asked: app info").log();
        } catch (Throwable ignored) {
        }
    }

    /** The "messages may arrive late" bar, or null when nothing is wrong (or setup hasn't finished yet). */
    public static View bar(Activity a) {
        if (problem(a) == null) return null;
        try {
            if (nie.translator.rtranslator.family.SetupActivity.needed(a)) return null;
        } catch (Throwable ignored) {
        }
        LinearLayout row = Ui.row(a);
        row.setBackgroundColor(Ui.MARI_TINT);
        row.setPadding(Ui.dp(a, 16), Ui.dp(a, 10), Ui.dp(a, 8), Ui.dp(a, 10));
        TextView t = Ui.text(a, MyLanguage.pick(a,
                "This phone is holding Gappa back. Messages and calls may arrive late or not at all.",
                "फोन गप्पाला पार्श्वभूमीत थांबवतो. संदेश आणि कॉल उशिरा येऊ शकतात."), Ui.SMALL, Ui.INK, false);
        row.addView(t, Ui.weight());
        TextView go = Ui.pill(a, MyLanguage.pick(a, "Fix", "दुरुस्त करा"), Ui.TEAL, Ui.WHITE);
        go.setOnClickListener(v -> ask(a));
        LinearLayout.LayoutParams lp = Ui.wrap();
        lp.leftMargin = Ui.dp(a, 8);
        row.addView(go, lp);
        // goes away by itself once allowed (checked while the screen is showing)
        final Handler h = new Handler(Looper.getMainLooper());
        final Runnable tick = new Runnable() {
            @Override
            public void run() {
                if (problem(a) == null) {
                    row.setVisibility(View.GONE);
                    new Diagnostics.Row("battery").note("fixed").log();
                    return;
                }
                if (row.isAttachedToWindow()) h.postDelayed(this, 3000);
            }
        };
        row.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                h.removeCallbacks(tick);
                h.post(tick);
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                h.removeCallbacks(tick);
            }
        });
        return row;
    }

    // ---- 12-20 (the owner): Chats and calls stay locked while something blocks delivery, unless the person says
    // "use anyway" knowing messages and calls may be late or missed. Fixed later = the lock forgets that choice.
    private static final String PREF_ANYWAY = "chatUseAnyway";

    private static android.content.SharedPreferences prefs(Context c) {
        return androidx.preference.PreferenceManager.getDefaultSharedPreferences(c);
    }

    /** True when Chats / calls should show the lock card instead. */
    public static boolean locked(Context c) {
        if (problem(c) == null) {
            if (prefs(c).getBoolean(PREF_ANYWAY, false)) prefs(c).edit().remove(PREF_ANYWAY).apply();
            return false;
        }
        return !prefs(c).getBoolean(PREF_ANYWAY, false);
    }

    /** Pure: the lock card's main line for each problem. */
    static String why(String problem, boolean marathi) {
        if ("notifications".equals(problem))
            return marathi ? "गप्पाच्या सूचना बंद आहेत, त्यामुळे संदेश आणि कॉल कळणार नाहीत." : "Gappa's notifications are off, so you won't hear about messages and calls.";
        return marathi ? "हा फोन गप्पाला पार्श्वभूमीत थांबवतो, त्यामुळे संदेश आणि कॉल वेळेवर येणार नाहीत."
                : "This phone stops Gappa in the background, so messages and calls won't arrive on time.";
    }

    /** Pure: realme / OPPO (realme UI, ColorOS) call it "Battery usage > Allow background activity", not "Unrestricted". */
    public static boolean colorOs(String maker) {
        String m = maker == null ? "" : maker.toLowerCase(java.util.Locale.ROOT);
        return m.contains("realme") || m.contains("oppo");
    }

    /**
     * 12-21 (a realme RMX3627 tester couldn't find the battery setting from the generic steps): steps in this
     * phone's own words. Pure, for tests.
     */
    public static String steps(String maker, boolean marathi, boolean numbered) {
        if (colorOs(maker)) {
            return numbered
                    ? (marathi ? "1. खालचे बटण दाबा.\n2. \"Battery usage\" (बॅटरी वापर) दाबा.\n3. \"Allow background activity\" चालू करा. \"Allow auto launch\" असेल तर तेही चालू करा.\n4. इथे परत या. \"Clear data\" / \"Clear storage\" दाबू नका."
                               : "1. Tap the button below.\n2. Tap \"Battery usage\".\n3. Switch on \"Allow background activity\". If you see \"Allow auto launch\", switch that on too.\n4. Come back here. Don't tap \"Clear data\" or \"Clear storage\".")
                    : (marathi ? "मग \"Battery usage\" (बॅटरी वापर) दाबा आणि \"Allow background activity\" चालू करा. \"Clear data\" दाबू नका."
                               : "Then tap \"Battery usage\" and switch on \"Allow background activity\". Don't tap \"Clear data\".");
        }
        return numbered
                ? (marathi ? "1. खालचे बटण दाबा.\n2. \"Battery\" (बॅटरी) दाबा.\n3. \"Unrestricted\" (किंवा \"No restrictions\" / \"Don't optimise\") निवडा.\n4. इथे परत या."
                           : "1. Tap the button below.\n2. Tap \"Battery\" (or \"App battery usage\").\n3. Choose \"Unrestricted\" (or \"No restrictions\" / \"Don't optimise\").\n4. Come back here.")
                : (marathi ? "मग \"Battery\" (बॅटरी) दाबा आणि \"Unrestricted\" निवडा. Redmi / Xiaomi / Poco: \"Autostart\" पण चालू करा."
                           : "Then tap \"Battery\" (or \"App battery usage\") and choose \"Unrestricted\". Redmi / Xiaomi / Poco: also switch on \"Autostart\".");
    }

    /** The lock card: Fix (opens the exact setting) and a small "Use anyway" (asks once more). */
    public static View lockCard(Activity a, Runnable unlocked) {
        LinearLayout box = Ui.column(a);
        box.setPadding(Ui.dp(a, 20), Ui.dp(a, 24), Ui.dp(a, 20), Ui.dp(a, 24));
        box.setBackground(Ui.round(a, Ui.MARI_TINT, 16));
        box.addView(Ui.text(a, MyLanguage.pick(a, "Fix this phone first", "आधी हा फोन तयार करा"), Ui.TITLE, Ui.INK, true));
        boolean mr = "mr".equals(MyLanguage.get(a));
        TextView t = Ui.text(a, why(problem(a), mr), Ui.MESSAGE, Ui.INK, false);
        t.setPadding(0, Ui.dp(a, 10), 0, Ui.dp(a, 16));
        box.addView(t);
        TextView fix = Ui.pill(a, MyLanguage.pick(a, "Fix it", "दुरुस्त करा"), Ui.TEAL, Ui.WHITE);
        fix.setOnClickListener(v -> ask(a));
        box.addView(fix, Ui.wide());
        if ("restricted".equals(problem(a)) || "optimized".equals(problem(a))) {
            TextView how = Ui.text(a, steps(android.os.Build.MANUFACTURER, mr, false), Ui.SMALL, Ui.MUTED, false);
            how.setPadding(0, Ui.dp(a, 10), 0, 0);
            box.addView(how);
        }
        TextView anyway = Ui.text(a, MyLanguage.pick(a, "Use anyway (messages and calls may be late or missed)", "तरीही वापरा (संदेश आणि कॉल उशिरा येतील किंवा चुकतील)"), Ui.SMALL, Ui.TEAL, false);
        anyway.setPaintFlags(anyway.getPaintFlags() | android.graphics.Paint.UNDERLINE_TEXT_FLAG);
        anyway.setPadding(0, Ui.dp(a, 20), 0, Ui.dp(a, 8));
        anyway.setOnClickListener(v -> new android.app.AlertDialog.Builder(a)
                .setMessage(MyLanguage.pick(a, "Until this is fixed, messages and calls may arrive late or not at all, and the other person won't know. Use Gappa Chat anyway?",
                        "हे दुरुस्त होईपर्यंत संदेश आणि कॉल उशिरा येतील किंवा येणारच नाहीत, आणि समोरच्याला ते कळणार नाही. तरीही गप्पा चॅट वापरायचे?"))
                .setPositiveButton(MyLanguage.pick(a, "Use anyway", "तरीही वापरा"), (d, w) -> {
                    prefs(a).edit().putBoolean(PREF_ANYWAY, true).apply();
                    new Diagnostics.Row("battery").note("use anyway: " + problem(a)).log();
                    if (unlocked != null) unlocked.run();
                })
                .setNegativeButton(android.R.string.cancel, null).show());
        box.addView(anyway);
        return box;
    }
}

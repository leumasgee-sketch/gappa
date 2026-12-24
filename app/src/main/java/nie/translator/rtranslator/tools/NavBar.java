/*
 * Gappa mr111 (owner 12-18: easier navigation): one bottom bar on the three main screens (Chats · Translate · History), one
 * ⋮ menu with the same first items everywhere, and Back that stays inside Gappa:
 *   Translate / History  -> Chats (phones in Gappa Chat), else History -> Translate
 *   Chats (or Translate on a phone without chat) -> leaves the app (it keeps running in the background)
 * Licensed under the Apache License, Version 2.0.
 */
package nie.translator.rtranslator.tools;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import nie.translator.rtranslator.family.MyLanguage;

public final class NavBar {
    public static final int CHATS = 0, TRANSLATE = 1, HISTORY = 2;
    /** The bottom bar's view tag (Face to face hides the bar while it is open). */
    public static final String TAG = "g_navbar";

    private NavBar() {
    }

    /** True when this phone shows the Chats tab (it is on the family list). */
    public static boolean chats(Context c) {
        try {
            return nie.translator.rtranslator.chat.Chat.available(c);
        } catch (Throwable t) {
            return false;
        }
    }

    /** The screen's content above the bottom bar; the "download not finished" bar sits on top until the models are in. */
    public static LinearLayout wrap(Activity a, View content, int current) {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(Ui.GROUND);
        box.addView(nie.translator.rtranslator.chat.CallBar.make(a), Ui.wide());   // Gappa Test build 10: back to a call
        View nag = nag(a);
        if (nag != null) box.addView(nag, Ui.wide());
        View battery = BatteryCheck.bar(a);   // owner 12-20: held-back phones get messages late
        if (battery != null) box.addView(battery, Ui.wide());
        box.addView(content, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        box.addView(bar(a, current), Ui.wide());
        return box;
    }

    /**
     * mr112 (owner request): while the language files are missing, every tab says
     * so and one tap goes back to the download. Null once everything is in place.
     */
    public static View nag(Activity a) {
        boolean missing;
        try {
            missing = !ModelStore.problems(a).isEmpty();
        } catch (Throwable t) {
            missing = false;
        }
        if (!missing) return null;
        LinearLayout row = Ui.row(a);
        row.setBackgroundColor(Ui.MARI_TINT);
        row.setPadding(dp(a, 16), dp(a, 10), dp(a, 8), dp(a, 10));
        final TextView t = Ui.text(a, "", Ui.SMALL, Ui.INK, false);
        row.addView(t, Ui.weight());
        final TextView go = Ui.pill(a, "", Ui.TEAL, Ui.WHITE);
        go.setOnClickListener(v -> a.startActivity(new Intent(a, nie.translator.rtranslator.family.SetupActivity.class)));
        LinearLayout.LayoutParams lp = Ui.wrap();
        lp.leftMargin = dp(a, 8);
        row.addView(go, lp);
        // follows the download: the wording changes while it runs, and the bar goes the moment the files are in
        final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
        final Runnable tick = new Runnable() {
            @Override
            public void run() {
                boolean gone;
                try {
                    gone = ModelStore.problems(a).isEmpty();
                } catch (Throwable e) {
                    gone = false;
                }
                if (gone) {
                    row.setVisibility(View.GONE);
                    nie.translator.rtranslator.family.DownloadNag.stop(a);
                    return;
                }
                boolean running = nie.translator.rtranslator.family.ModelDownload.running();
                t.setText(running
                        ? MyLanguage.pick(a, "Still downloading the language files. Speech and offline translation start working when it finishes.",
                        "भाषेच्या फाइल्स अजून डाउनलोड होत आहेत. पूर्ण झाल्यावर बोलणे आणि ऑफलाइन भाषांतर सुरू होईल.")
                        : MyLanguage.pick(a, "Download not finished. Speech and offline translation won't work until it is.",
                        "डाउनलोड पूर्ण झाले नाही. तोपर्यंत बोलणे आणि ऑफलाइन भाषांतर चालणार नाही."));
                go.setText(running ? MyLanguage.pick(a, "See", "पाहा") : MyLanguage.pick(a, "Finish", "पूर्ण करा"));
                h.removeCallbacks(this);
                if (row.isAttachedToWindow()) h.postDelayed(this, 5000);
            }
        };
        tick.run();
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

    private static View bar(Activity a, int current) {
        LinearLayout bar = new LinearLayout(a);
        bar.setBackgroundColor(Ui.WHITE);
        bar.setPadding(dp(a, 4), dp(a, 4), dp(a, 4), dp(a, 4));
        bar.setElevation(dp(a, 8));
        bar.setTag(TAG);
        fill(a, bar, current);
        if (!chats(a)) watch(a, bar, current);
        return bar;
    }

    /**
     * mr133 (test tablets, 12-26): right after setup the family list isn't here yet, and the Chats tab stayed away until
     * Gappa was closed and opened again. The bar looks for it while it is on screen.
     */
    private static void watch(Activity a, LinearLayout bar, int current) {
        final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
        final Runnable look = new Runnable() {
            @Override
            public void run() {
                if (chats(a)) {
                    bar.removeAllViews();
                    fill(a, bar, current);
                } else h.postDelayed(this, 2000);
            }
        };
        bar.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                h.removeCallbacks(look);
                h.postDelayed(look, 1000);
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                h.removeCallbacks(look);
            }
        });
    }

    private static void fill(Activity a, LinearLayout bar, int current) {
        if (chats(a)) tab(a, bar, CHATS, current, nie.translator.rtranslator.R.drawable.ic_g_chats, MyLanguage.pick(a, "Chats", "गप्पा"));
        tab(a, bar, TRANSLATE, current, nie.translator.rtranslator.R.drawable.ic_g_translate, MyLanguage.pick(a, "Translate", "भाषांतर"));
        tab(a, bar, HISTORY, current, nie.translator.rtranslator.R.drawable.ic_g_history, MyLanguage.pick(a, "History", "इतिहास"));
    }

    private static void tab(Activity a, LinearLayout bar, int which, int current, int icon, String name) {
        boolean on = which == current;
        LinearLayout t = Ui.column(a);
        t.setGravity(Gravity.CENTER_HORIZONTAL);
        t.setPadding(dp(a, 2), dp(a, 6), dp(a, 2), dp(a, 6));
        t.setMinimumHeight(dp(a, 56));
        android.widget.ImageView i = new android.widget.ImageView(a);
        i.setImageResource(icon);
        i.setImageTintList(android.content.res.ColorStateList.valueOf(on ? Ui.TEAL_DARK : Ui.MUTED));
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(dp(a, 56), dp(a, 30));
        if (on) i.setBackground(Ui.round(a, Ui.TEAL_TINT, 15));
        i.setPadding(0, dp(a, 3), 0, dp(a, 3));
        t.addView(i, ip);
        TextView l = Ui.text(a, name, Ui.SMALL, on ? Ui.TEAL_DARK : Ui.MUTED, on);
        l.setGravity(Gravity.CENTER);
        t.addView(l, Ui.wide());
        if (!on) t.setOnClickListener(v -> go(a, which));
        t.setContentDescription(name);
        t.setSelected(on);
        bar.addView(t, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
    }

    public static void go(Activity a, int which) {
        Class<?> cls = which == CHATS ? nie.translator.rtranslator.chat.ChatsActivity.class
                : which == HISTORY ? TranscriptActivity.class
                : nie.translator.rtranslator.voice_translation.VoiceTranslationActivity.class;
        a.startActivity(new Intent(a, cls).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
        a.overridePendingTransition(0, 0);
    }

    /** Back on a main screen. */
    public static void back(Activity a, int current) {
        if (current != CHATS && chats(a)) go(a, CHATS);
        else if (current == HISTORY) go(a, TRANSLATE);
        else a.moveTaskToBack(true);
    }

    /** A title row with the three-dot menu (the same on Chats, Translate and History). */
    public static LinearLayout header(Activity a, String title, String[] extra, Runnable[] extraDo) {
        LinearLayout row = Ui.row(a);
        row.setPadding(dp(a, 20), dp(a, 10), dp(a, 4), dp(a, 6));
        TextView t = Ui.text(a, title, Ui.TITLE, Ui.INK, true);
        row.addView(t, Ui.weight());
        row.addView(more(a, extra, extraDo), Ui.iconSize(a));
        return row;
    }

    public static View more(Activity a, String[] extra, Runnable[] extraDo) {
        android.widget.ImageView more = Ui.icon(a, nie.translator.rtranslator.R.drawable.ic_g_more, Ui.INK, MyLanguage.pick(a, "More", "अधिक"));
        more.setOnClickListener(v -> menu(a, extra, extraDo));
        return more;
    }

    /** The shared menu items first (Settings, How to use Gappa, Send logs), then the screen's own. Build 10: Gappa's panel. */
    public static void menu(Activity a, String[] extra, Runnable[] extraDo) {
        java.util.List<Panel.Opt> o = new java.util.ArrayList<>();
        // mr113 (owner request): "Settings" findable whichever language the app is in
        o.add(new Panel.Opt(MyLanguage.pick(a, "Settings · सेटिंग्ज", "सेटिंग्ज · Settings"), null, null,
                () -> a.startActivity(new Intent(a, nie.translator.rtranslator.settings.SettingsActivity.class))));
        o.add(new Panel.Opt(MyLanguage.pick(a, "How to use Gappa", "गप्पा कसे वापरायचे"), MyLanguage.pick(a, "A short tour", "थोडक्यात माहिती"), null,
                () -> a.startActivity(new Intent(a, nie.translator.rtranslator.family.SetupActivity.class)
                        .putExtra(nie.translator.rtranslator.family.SetupActivity.EXTRA_TOUR, true))));
        o.add(new Panel.Opt(MyLanguage.pick(a, "Send logs", "लॉग पाठवा"), null, null,
                () -> LogSender.sendFrom(a)));
        if (extra != null) for (int i = 0; i < extra.length; i++) o.add(new Panel.Opt(extra[i], null, null, extraDo[i]));
        Panel.show(a, MyLanguage.pick(a, "Menu", "मेनू"), o, null);
    }

    private static int dp(Context c, int v) {
        return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f);
    }
}

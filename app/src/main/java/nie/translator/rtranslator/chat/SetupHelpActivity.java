/*
 * Setup help screen (owner 2026-12-26): ask for help, see every change made from the admin page, undo it, stop.
 * Licensed under the Apache License, Version 2.0.
 */
package nie.translator.rtranslator.chat;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.text.format.DateUtils;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import nie.translator.rtranslator.R;
import nie.translator.rtranslator.family.MyLanguage;
import nie.translator.rtranslator.tools.BatteryCheck;
import nie.translator.rtranslator.tools.RestartActivity;
import nie.translator.rtranslator.tools.Ui;

public class SetupHelpActivity extends Activity {
    private static final int PERMISSION = 7522;
    private LinearLayout body;
    private boolean asking;
    private final Runnable redraw = () -> {
        if (!isFinishing() && !isDestroyed()) draw();
    };

    private String t(String en, String mr) {
        return MyLanguage.pick(this, en, mr);
    }

    private int dp(float v) {
        return Ui.dp(this, v);
    }

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(MyLanguage.wrap(base));
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout root = Ui.column(this);
        root.setBackgroundColor(Ui.GROUND);
        LinearLayout head = Ui.row(this);
        head.setBackgroundColor(Ui.WHITE);
        head.setPadding(dp(4), dp(6), dp(12), dp(6));
        View back = Ui.icon(this, R.drawable.ic_g_back, Ui.INK, t("Back", "मागे"));
        back.setOnClickListener(v -> finish());
        head.addView(back, Ui.iconSize(this));
        head.addView(Ui.text(this, t("Setup help", "सेटअप मदत"), 20, Ui.INK, true), Ui.weight());
        root.addView(head);
        body = Ui.column(this);
        body.setPadding(dp(16), dp(8), dp(16), dp(24));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (Ui.stale(this)) {   // the text size was just changed from the admin page
            recreate();
            return;
        }
        SetupHelp.watch(redraw);
        SetupHelp.clearNotification(this);
        SetupHelp.checkAsks(this);
        draw();
        SetupHelp.syncSoon(this);
    }

    @Override
    protected void onPause() {
        super.onPause();
        SetupHelp.watch(null);
    }

    private void draw() {
        if (Ui.stale(this)) {
            recreate();
            return;
        }
        body.removeAllViews();
        boolean on = SetupHelp.active(this);
        if (on) {
            LinearLayout card = card();
            card.addView(Ui.text(this, t("Setup help is on", "सेटअप मदत चालू आहे"), Ui.MESSAGE, Ui.INK, true));
            long until = SetupHelp.until(this);
            String clock = DateUtils.formatDateTime(this, until, DateUtils.FORMAT_SHOW_TIME);
            card.addView(Ui.text(this, t("It ends by itself: " + Ago.weekday(until, false) + ", " + clock + ". The person who looks after Gappa for your family can change its settings on this phone until then.",
                    "ती आपोआप संपेल: " + Ago.weekday(until, true) + ", " + clock + ". तोपर्यंत तुमच्या कुटुंबासाठी गप्पा सांभाळणारी व्यक्ती या फोनवरील गप्पाच्या सेटिंग्ज बदलू शकते."), Ui.BODY, Ui.INK, false), Ui.wide(this, 6));
            card.addView(button(t("Stop now", "आत्ता थांबवा"), false, v -> SetupHelp.stop(this)), Ui.wide(this, 12));
        } else {
            LinearLayout card = card();
            card.addView(Ui.text(this, t("Want help setting up Gappa?", "गप्पा सेट करायला मदत हवी आहे?"), Ui.MESSAGE, Ui.INK, true));
            card.addView(Ui.text(this, t("If you tap Allow, the person who looks after Gappa for your family can change its settings on this phone for 24 hours, for example the text size, the language or the microphone.\n\n"
                            + "They see how Gappa is set up here now, and which permissions are missing. This doesn't show them your messages or your screen, and they can't change what you share.\n\n"
                            + "You'll see every change here. You can undo it, or stop at any time.",
                    "तुम्ही \"परवानगी द्या\" दाबल्यास, तुमच्या कुटुंबासाठी गप्पा सांभाळणारी व्यक्ती 24 तास या फोनवरील गप्पाच्या सेटिंग्ज बदलू शकते, उदा. अक्षरांचा आकार, भाषा किंवा मायक्रोफोन.\n\n"
                            + "गप्पा इथे आत्ता कसे सेट आहे आणि कोणत्या परवानग्या नाहीत हे त्यांना दिसते. तुमचे संदेश किंवा स्क्रीन त्यांना यातून दिसत नाही, आणि तुम्ही काय शेअर करता ते त्यांना बदलता येत नाही.\n\n"
                            + "प्रत्येक बदल तुम्हाला इथे दिसेल. तुम्ही तो परत करू शकता किंवा कधीही थांबवू शकता."), Ui.BODY, Ui.INK, false), Ui.wide(this, 6));
            TextView allow = button(asking ? t("Asking…", "विचारत आहे…") : t("Allow for 24 hours", "24 तासांसाठी परवानगी द्या"), true, v -> ask());
            allow.setEnabled(!asking);
            card.addView(allow, Ui.wide(this, 14));
        }
        JSONArray all = SetupHelp.items(this);
        boolean any = false;
        for (int i = all.length() - 1; on && i >= 0; i--) {
            JSONObject o = all.optJSONObject(i);
            if (o != null && SetupHelp.WAITING.equals(o.optString("state"))) {
                if (!any) title(t("Needs your OK", "तुमची संमती हवी"));
                any = true;
                question(o);
            }
        }
        any = false;
        for (int i = all.length() - 1; i >= 0; i--) {
            JSONObject o = all.optJSONObject(i);
            if (o == null || SetupHelp.WAITING.equals(o.optString("state")) || SetupHelp.FAILED.equals(o.optString("state"))) continue;
            if (!any) title(t("What changed", "काय बदलले"));
            any = true;
            done(all, o);
        }
    }

    private LinearLayout card() {
        LinearLayout c = Ui.column(this);
        c.setBackground(Ui.round(this, Ui.WHITE, 20));
        c.setPadding(dp(16), dp(14), dp(16), dp(14));
        body.addView(c, Ui.wide(this, 10));
        return c;
    }

    private void title(String s) {
        body.addView(Ui.text(this, s, Ui.BODY, Ui.MUTED, true), Ui.wide(this, 18));
    }

    private TextView button(String label, boolean filled, View.OnClickListener l) {
        TextView b = filled ? Ui.pill(this, label, Ui.TEAL, Ui.WHITE) : Ui.outline(this, label, Ui.TEAL);
        b.setOnClickListener(l);
        return b;
    }

    private void question(JSONObject o) {
        final int n = o.optInt("n");
        final String key = o.optString("key"), value = o.optString("value");
        LinearLayout c = card();
        boolean ask = SetupHelp.ASK.equals(key);
        c.addView(Ui.text(this, SetupHelp.name(this, key, value) + (ask ? "" : ": " + SetupHelp.value(this, key, value)), Ui.MESSAGE, Ui.INK, true));
        String why = "myLanguage".equals(key) ? t("Gappa will close and open again.", "गप्पा बंद होऊन पुन्हा उघडेल.")
                : ask ? t("Android only lets you do this yourself.", "Android मध्ये हे फक्त तुम्हीच करू शकता.")
                : t("Your messages will then be sent to Claude to be translated.", "मग तुमचे संदेश भाषांतरासाठी Claude कडे पाठवले जातील.");
        c.addView(Ui.text(this, why, Ui.BODY, Ui.INK, false), Ui.wide(this, 4));
        c.addView(button(ask ? t("Open", "उघडा") : t("Change it", "बदला"), true, v -> {
            if (ask) permission(value);
            else accept(n, key);
        }), Ui.wide(this, 12));
        c.addView(button(t("No, thanks", "नको"), false, v -> {
            SetupHelp.decline(this, n);
            draw();
        }), Ui.wide(this, 8));
    }

    private void done(JSONArray all, JSONObject o) {
        final int n = o.optInt("n");
        final String key = o.optString("key"), value = o.optString("value"), old = o.optString("old"), state = o.optString("state");
        LinearLayout c = card();
        c.addView(Ui.text(this, SetupHelp.name(this, key, value), Ui.BODY, Ui.INK, true));
        String line;
        if (SetupHelp.DECLINED.equals(state)) line = t("Not changed", "बदलले नाही");
        else if (SetupHelp.ASK.equals(key)) line = t("Done", "झाले");
        else if (SetupHelp.UNDONE.equals(state)) line = t("Back to: " + SetupHelp.value(this, key, old), "पुन्हा: " + SetupHelp.value(this, key, old));
        else if (old.equals(value)) line = t("It already was: " + SetupHelp.value(this, key, value), "आधीपासूनच: " + SetupHelp.value(this, key, value));
        else line = t("Now: " + SetupHelp.value(this, key, value) + ". Before: " + SetupHelp.value(this, key, old),
                    "आता: " + SetupHelp.value(this, key, value) + ". आधी: " + SetupHelp.value(this, key, old));
        c.addView(Ui.text(this, line, Ui.BODY, Ui.INK, false), Ui.wide(this, 2));
        if (SetupHelp.canUndo(all, o)) c.addView(button(t("Undo", "परत करा"), false, v -> {
            if (busyWithCall(key)) return;
            if (SetupHelp.undo(this, n)) afterChange(key);
        }), Ui.wide(this, 10));
    }

    private boolean busyWithCall(String key) {
        if (!"myLanguage".equals(key) || !CallSession.onCall()) return false;
        Toast.makeText(this, t("Finish the call first, then change the language.", "आधी कॉल संपवा, मग भाषा बदला."), Toast.LENGTH_LONG).show();
        return true;
    }

    private void accept(int n, String key) {
        if (busyWithCall(key)) return;
        if (SetupHelp.accept(this, n)) afterChange(key);
        else draw();
    }

    private void afterChange(String key) {
        if ("myLanguage".equals(key)) {   // as in Settings (mr126)
            ChatActivity.keepDrafts(this);
            RestartActivity.restart(this);
        } else draw();
    }

    private void ask() {
        asking = true;
        draw();
        new Thread(() -> {
            final int s = SetupHelp.request(this);
            runOnUiThread(() -> {
                asking = false;
                if (isFinishing() || isDestroyed()) return;
                if (s < 200 || s >= 300) Toast.makeText(this, s == 0 ? t("Couldn't ask. Check the internet and try again.", "विचारता आले नाही. इंटरनेट तपासा आणि पुन्हा प्रयत्न करा.")
                        : s == 401 || s == 403 ? t("This phone must be approved for the family first.", "आधी हा फोन कुटुंबासाठी मंजूर व्हायला हवा.")
                        : s == 429 ? t("You asked many times today. Try again tomorrow.", "आज बऱ्याच वेळा विचारले. उद्या पुन्हा प्रयत्न करा.")
                        : t("Setup help isn't available right now.", "सेटअप मदत आत्ता उपलब्ध नाही."), Toast.LENGTH_LONG).show();
                draw();
            });
        }, "setup-help").start();
    }

    private void permission(String what) {
        String perm = "mic".equals(what) ? android.Manifest.permission.RECORD_AUDIO : "camera".equals(what) ? android.Manifest.permission.CAMERA
                : "notifications".equals(what) && android.os.Build.VERSION.SDK_INT >= 33 ? "android.permission.POST_NOTIFICATIONS" : null;
        if ("battery".equals(what)) BatteryCheck.ask(this);
        else if (perm != null) requestPermissions(new String[]{perm}, PERMISSION);
        else openSettings(what);
    }

    /** Android shows its question at most twice; after that it answers "no" by itself, and only its settings page helps. */
    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (code != PERMISSION || perms.length == 0 || results.length == 0) return;
        if (results[0] != android.content.pm.PackageManager.PERMISSION_GRANTED && !shouldShowRequestPermissionRationale(perms[0]))
            openSettings(perms[0].endsWith("POST_NOTIFICATIONS") ? "notifications" : "");
    }

    private void openSettings(String what) {
        try {
            if ("notifications".equals(what) && android.os.Build.VERSION.SDK_INT >= 26)
                startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
            else startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
        } catch (Throwable ignored) {
        }
    }
}

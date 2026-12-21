/*
 * Gappa / RTranslator Marathi (family version): step-by-step setup (mr96, owner 2026-12-15).
 *
 * One question per screen, in plain words, with big buttons. Setup can't be skipped and it waits wherever it has to:
 *   1. Language (shown in both languages)      6. Notifications (Android 13+)
 *   2. Your name                               7. WhatsApp translation: Yes / No (Yes waits until access is on)
 *   3. Claude: request sent, waits for the owner 8. Help improve Gappa: Yes / No (logs + corrections)
 *   4. Download: starts by itself, waits       9. Voice clips: Yes / No (only if 8 is Yes)
 *   5. Microphone: "While using the app"      10. History on this phone: Yes / No
 *                                             11. Done: how to use it
 * the owner (12-15): every phone goes through it once after updating ("ask everything again"), so nothing has to be
 * set up by hand afterwards. Steps that are already done show ✓ and Next. The current step is saved, so the
 * person comes back to the same screen (for example after approval or a download finishes in the background).
 *
 * Later checks (hand-holding): if the microphone was allowed "Only this time" (allowed at setup, gone later), or
 * WhatsApp translation is on but its notification access went away, the app opens that one step again.
 *
 * Licensed under the Apache License, Version 2.0.
 */

package nie.translator.rtranslator.family;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.preference.PreferenceManager;

import java.util.List;

import nie.translator.rtranslator.Global;
import nie.translator.rtranslator.LoadingActivity;
import nie.translator.rtranslator.R;
import nie.translator.rtranslator.notify.WhatsAppNotificationService;
import nie.translator.rtranslator.tools.Diagnostics;
import nie.translator.rtranslator.tools.ModelStore;

public class SetupActivity extends Activity implements ModelDownload.Listener {
    private static final int PICK_PACK = 41;
    private static final int REQ_MIC = 7480, REQ_NOTIF = 7481;
    private static final int ACCENT = 0xFF10605F, ACCENT_LIGHT = 0xFFDDEDEA, TEXT = 0xFF1C2524, MUTED = 0xFF46514F,   // mr112: Gappa teal, ink, never pale grey
            GOOD = 0xFF137333, WARN = 0xFFB45309;

    /** The wizard's version. Raising it walks every phone through setup once more after updating. */
    public static final int WIZARD = 1;
    public static final String PREF_WIZARD = "setupWizard";
    public static final String PREF_STEP = "setupWizardStep";
    /** Set when the mic was allowed during setup; if it is gone later, it was "Only this time". */
    public static final String PREF_MIC_OK = "setupMicAllowed";
    /** Open only the download step (Settings > Download models, or models went missing after setup). */
    public static final String EXTRA_DOWNLOAD_ONLY = "downloadOnly";
    /** Only the feature tour (⋮ menu › How to use Gappa). */
    public static final String EXTRA_TOUR = "tour";
    /** The test notification was tapped. */
    public static final String EXTRA_TEST_TAPPED = "testTapped";
    private static final int TEST_NOTIF = 7482;
    /** mr97: the quick test's results are kept (value = WIZARD), so closing the app or a system screen doesn't lose them. */
    private static final String PREF_TEST_MIC = "setupTestMic", PREF_TEST_NOTIF = "setupTestNotif";
    /** mr97: loud enough to count as "heard" in the mic test (16-bit peak). the owner's first try peaked at 3304. */
    private static final int MIC_HEARD = 2500;
    /** mr90: approval arrived while models were missing: start the download (Wi-Fi). */
    public static final String PREF_AUTO_DOWNLOAD = "setupAutoDownload";
    /** mr90 (no longer used by setup: it can't be skipped now); AccessRequest still clears it. */
    public static final String PREF_LATER = "setupLater";

    enum Step {LANGUAGE, TEXT_SIZE, NAME, GENDER, NOTIF, CLAUDE, DOWNLOAD, MIC, WHATSAPP, BATTERY, LOGS, TRAINING, CHAT_TRAINING, VOICE, HISTORY, TEST,
        TOUR_SPEAK, TOUR_WHATSAPP, TOUR_REPLY, TOUR_HISTORY, DONE}

    private static boolean testSkipThisRun;

    private final Handler main = new Handler(Looper.getMainLooper());
    private Step step = Step.LANGUAGE;
    private boolean downloadOnly, tourOnly, importing, sending;
    private String sendResult = "", importResult = "";
    private LinearLayout body;
    private long lastAccessCheck;
    /** Set when the mic step was reopened because "Only this time" ran out. */
    private boolean micExpired;
    /** mr97: the Claude step showed "waiting for approval"; when the approval arrives it moves on by itself. */
    private boolean claudeWaiting;

    // ------------------------------------------------------------------ when setup is needed

    public static boolean needed(Context c) {
        if (testSkipThisRun) return false;
        Global g = (Global) c.getApplicationContext();
        // mr106: "Skip for now" on the download step: the app opens while the translator downloads in the background
        boolean later = PreferenceManager.getDefaultSharedPreferences(c).getBoolean(PREF_LATER, false);
        return g.isFirstStart() || wizardPending(c) || !later && !ModelStore.problems(c).isEmpty() || recheckStep(c) != null;
    }

    private static boolean wizardPending(Context c) {
        return PreferenceManager.getDefaultSharedPreferences(c).getInt(PREF_WIZARD, 0) < WIZARD;
    }

    /** After setup: a single step that needs doing again (mic "Only this time" ran out, WhatsApp access gone). */
    static Step recheckStep(Context c) {
        SharedPreferences p = PreferenceManager.getDefaultSharedPreferences(c);
        if (p.getInt(PREF_WIZARD, 0) < WIZARD) return null;
        if (p.getBoolean(PREF_MIC_OK, false) && c.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            return Step.MIC;
        if (p.getBoolean(WhatsAppNotificationService.PREF_ON, false) && !WhatsAppNotificationService.hasAccess(c))
            return Step.WHATSAPP;
        return null;
    }

    private SharedPreferences prefs() {
        return PreferenceManager.getDefaultSharedPreferences(this);
    }

    private String t(String english, String marathi) {
        return MyLanguage.pick(this, english, marathi);
    }

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(MyLanguage.wrap(base));
        android.content.res.Configuration o = MyLanguage.overrideConfig(base);   // mr99: survives rotation
        if (o != null) applyOverrideConfiguration(o);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTheme(R.style.Theme_Speech);
        boolean wizardDone = !wizardPending(this);
        Step again = recheckStep(this);
        if (getIntent().getBooleanExtra(EXTRA_TOUR, false)) {
            tourOnly = true;
            step = Step.TOUR_SPEAK;
        } else if (getIntent().getBooleanExtra(EXTRA_DOWNLOAD_ONLY, false) || wizardDone && again == null) {
            downloadOnly = true;
            step = Step.DOWNLOAD;
        } else if (wizardDone) {
            step = again;
            micExpired = again == Step.MIC;
            new Diagnostics.Row("setup").note("asked again: " + again + (micExpired ? " (mic was only allowed once)" : "")).log();
        } else {
            try {
                step = Step.valueOf(prefs().getString(PREF_STEP, Step.LANGUAGE.name()));
            } catch (Exception e) {
                step = Step.LANGUAGE;
            }
        }
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(nie.translator.rtranslator.tools.Ui.GROUND);
        scroll.setFitsSystemWindows(true);
        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(24), dp(24), dp(24), dp(32));
        scroll.addView(body);
        setContentView(scroll);
        if (getIntent().getBooleanExtra(EXTRA_TEST_TAPPED, false)) markTestTapped();   // mr97: app was closed meanwhile
        render();
    }

    private void markTestTapped() {
        prefs().edit().putInt(PREF_TEST_NOTIF, WIZARD).apply();
        new Diagnostics.Row("setup").note("test notification tapped").log();
    }

    /** mr61: a family code copied from WhatsApp is offered once (review item 8). */
    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && step == Step.CLAUDE) nie.translator.rtranslator.cloud.ClipboardCode.offer(this, this::render);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent != null && intent.getBooleanExtra(EXTRA_TEST_TAPPED, false)) {
            markTestTapped();
            render();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (nie.translator.rtranslator.tools.Ui.stale(this)) {   // mr112: text size changed
            recreate();
            return;
        }
        ModelDownload.listen(this);
        render();   // back from a system screen (permissions, notification access): show what really happened
        main.postDelayed(tick, 2000);
    }

    @Override
    protected void onPause() {
        super.onPause();
        ModelDownload.unlisten(this);
        main.removeCallbacks(tick);
    }

    /** The waiting steps follow what happens in the background (approval, download, Wi-Fi). */
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (step == Step.CLAUDE) {
                if ("pending".equals(AccessRequest.status(SetupActivity.this)) && System.currentTimeMillis() - lastAccessCheck > 30_000) {
                    lastAccessCheck = System.currentTimeMillis();
                    final Context app = getApplicationContext();
                    new Thread(() -> {
                        AccessRequest.poll(app);
                        main.post(SetupActivity.this::render);
                    }, "setup-access").start();
                }
                render();
            } else if (step == Step.DOWNLOAD) {
                render();
            }
            main.postDelayed(this, 2000);
        }
    };

    @Override
    public void onState(ModelDownload.State s) {
        if (step == Step.DOWNLOAD) main.post(this::render);
    }

    // ------------------------------------------------------------------ moving between steps

    private void go(Step s) {
        step = s;
        if (!downloadOnly && !tourOnly) prefs().edit().putString(PREF_STEP, s.name()).apply();
        new Diagnostics.Row("setup").note("step " + s).log();
        render();
    }

    private boolean skipped(Step s) {
        if (s == Step.NOTIF) return Build.VERSION.SDK_INT < 33;
        // public build: with no group relay there is nowhere to send logs, training lines or voice clips
        if (!Group.hasRelay(this) && (s == Step.LOGS || s == Step.TRAINING || s == Step.CHAT_TRAINING || s == Step.VOICE)) return true;
        if (s == Step.VOICE || s == Step.TRAINING) return !Privacy.shareLogs(this);
        if (s == Step.CHAT_TRAINING) return !Privacy.shareTraining(this);   // mr114: its own question, only after a training yes
        // mr97 (review): the tour shows only what this phone uses
        if (s == Step.TOUR_WHATSAPP || s == Step.TOUR_REPLY) return !prefs().getBoolean(WhatsAppNotificationService.PREF_ON, false);
        if (s == Step.TOUR_HISTORY) return !Privacy.keepHistory(this);
        return false;
    }

    private void next() {
        if (tourOnly && step == Step.DONE) {
            finish();
            return;
        }
        if (!tourOnly && (downloadOnly
            || micExpired || step != Step.DONE && recheckOnly())) {
            finishSetup();
            return;
        }
        Step[] all = Step.values();
        int i = step.ordinal() + 1;
        while (i < all.length && skipped(all[i])) i++;
        go(all[Math.min(i, all.length - 1)]);
    }

    /** Opened for one step only (WhatsApp access went away after setup). */
    private boolean recheckOnly() {
        return !wizardPending(this) && !downloadOnly && !tourOnly;
    }

    private void back() {
        if (tourOnly && step == Step.TOUR_SPEAK) {
            finish();
            return;
        }
        Step[] all = Step.values();
        int i = step.ordinal() - 1;
        while (i > 0 && skipped(all[i])) i--;
        if (i >= 0) go(all[i]);
    }

    @Override
    public void onBackPressed() {
        if (tourOnly || step.ordinal() > 0 && !downloadOnly && !recheckOnly()) back();
        else super.onBackPressed();
    }

    private void finishSetup() {
        if (tourOnly) {
            finish();
            return;
        }
        SharedPreferences.Editor e = prefs().edit();
        if (!downloadOnly) e.putInt(PREF_WIZARD, WIZARD).remove(PREF_STEP);
        e.apply();
        Privacy.markAsked(this);
        ((Global) getApplication()).setFirstStart(false);
        new Diagnostics.Row("setup").note(downloadOnly ? "download done" : "finished").log();
        Intent i = new Intent(this, LoadingActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        startActivity(i);
        finish();
    }

    // ------------------------------------------------------------------ layout helpers

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private TextView text(String s, float sp, boolean bold, int color) {
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(color);
        if (bold) tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(0, dp(6), 0, dp(6));
        body.addView(tv);
        return tv;
    }

    private Button button(String s, boolean primary) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, primary ? 19 : 16);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(28));
        bg.setColor(primary ? ACCENT : ACCENT_LIGHT);
        b.setBackground(bg);
        b.setTextColor(primary ? Color.WHITE : ACCENT);
        // mr112: grows with large text instead of cutting it off
        b.setMinHeight(dp(primary ? 60 : 52));
        b.setMinimumHeight(dp(primary ? 60 : 52));
        b.setPadding(dp(16), dp(10), dp(16), dp(10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(10);
        body.addView(b, lp);
        return b;
    }

    private void enable(Button b, boolean on) {
        b.setEnabled(on);
        b.setAlpha(on ? 1f : 0.35f);
    }

    /** The step header: "Step 3 of 10" and the question. */
    private void header(String title) {
        Step[] all = Step.values();
        int n = 0, at = 0;
        for (Step s : all) {
            if (skipped(s) || s.ordinal() >= Step.TOUR_SPEAK.ordinal()) continue;
            n++;
            if (s.ordinal() <= step.ordinal()) at = n;
        }
        if (!downloadOnly && !tourOnly && !recheckOnly() && step.ordinal() < Step.TOUR_SPEAK.ordinal())
            text(t("Step " + at + " of " + n, "पायरी " + at + " / " + n), 14, false, MUTED);
        text(title, 26, true, TEXT);
    }

    /** Next (primary) + Back. */
    private Button nextRow(boolean ready) {
        Button next = button(t("Next", "पुढे"), true);
        ((LinearLayout.LayoutParams) next.getLayoutParams()).topMargin = dp(28);
        enable(next, ready);
        next.setOnClickListener(v -> next());
        backButton();
        return next;
    }

    private void backButton() {
        if (step.ordinal() == 0 || downloadOnly || recheckOnly() || tourOnly && step == Step.TOUR_SPEAK) return;
        Button b = new Button(this, null, android.R.attr.borderlessButtonStyle);
        b.setText(t("‹ Back", "‹ मागे"));
        b.setAllCaps(false);
        b.setTextColor(MUTED);
        body.addView(b);
        b.setOnClickListener(v -> back());
    }

    /** Big Yes / No buttons; the answer is saved and setup moves on. */
    private void yesNo(String yes, String no, Runnable onYes, Runnable onNo) {
        yesNo(yes, no, onYes, onNo, null);
    }

    /**
     * mr114 (self-review): a privacy question asked again ("Run setup again", or after an update) says what is chosen
     * now and ticks that button, so tapping through doesn't quietly switch sharing off. current = null: first time.
     */
    private void yesNo(String yes, String no, Runnable onYes, Runnable onNo, Boolean current) {
        if (current != null) {
            text(t("Right now: ", "सध्या: ") + (current ? t("Yes", "हो") : t("No", "नाही")), 15, true, TEXT);
        }
        button((current != null && current ? "✓ " : "") + yes, true).setOnClickListener(v -> onYes.run());
        button((current != null && !current ? "✓ " : "") + no, false).setOnClickListener(v -> onNo.run());
        backButton();
    }

    /** mr114: the phone's current answer for a privacy question, or null when privacy was never asked. */
    private Boolean now(boolean value) {
        return Privacy.asked(this) ? value : null;
    }

    /** The automated launch check in the debug build can't be approved by the owner: let it reach the main screen. */
    private void testEscape() {
        if (!nie.translator.rtranslator.BuildConfig.DEBUG) return;
        Button b = new Button(this, null, android.R.attr.borderlessButtonStyle);
        b.setText("Open the app now (test build only)");
        b.setAllCaps(false);
        b.setTextColor(MUTED);
        body.addView(b);
        b.setOnClickListener(v -> {
            testSkipThisRun = true;
            ((Global) getApplication()).setFirstStart(false);
            startActivity(new Intent(this, LoadingActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
            finish();
        });
    }

    // ------------------------------------------------------------------ the steps

    private void render() {
        if (body == null) return;
        // keep a half-typed name when the screen is redrawn
        body.removeAllViews();
        switch (step) {
            case LANGUAGE: language(); break;
            case TEXT_SIZE: textSize(); break;
            case NAME: name(); break;
            case GENDER: gender(); break;
            case BATTERY: battery(); break;
            case TEST: test(); break;
            case TOUR_SPEAK: tourSpeak(); break;
            case TOUR_WHATSAPP: tourWhatsApp(); break;
            case TOUR_REPLY: tourReply(); break;
            case TOUR_HISTORY: tourHistory(); break;
            case CLAUDE: claude(); break;
            case DOWNLOAD: download(); break;
            case MIC: mic(); break;
            case NOTIF: notifications(); break;
            case WHATSAPP: whatsapp(); break;
            case LOGS: logs(); break;
            case TRAINING: training(); break;
            case CHAT_TRAINING: chatTraining(); break;
            case VOICE: voice(); break;
            case HISTORY: history(); break;
            case DONE: done(); break;
        }
        if (!tourOnly) testEscape();
    }

    private void language() {
        text(getApplicationInfo().loadLabel(getPackageManager()).toString(), 30, true, TEXT);   // "Gappa Test" in the test app
        text("तुमची भाषा निवडा\nChoose your language", 24, true, TEXT);
        text("ॲपचे सर्व स्क्रीन या भाषेत दिसतील. दुसऱ्या भाषेतले संदेश या भाषेत भाषांतरित होतील.\n"
                + "The app's screens will be in this language. Messages in the other language are translated into it.", 15, false, MUTED);
        boolean chosen = MyLanguage.chosen(this) && !wizardPending(this) || prefs().contains(PREF_STEP) && MyLanguage.chosen(this);
        boolean mr = chosen && MyLanguage.isMarathi(this), en = chosen && !MyLanguage.isMarathi(this);
        langButton("मराठी", "इंग्रजी संदेश मराठीत दिसतील", mr).setOnClickListener(v -> chooseLanguage(MyLanguage.MARATHI));
        langButton("English", "Marathi messages are shown in English", en).setOnClickListener(v -> chooseLanguage(MyLanguage.ENGLISH));
    }

    private Button langButton(String label, String sub, boolean selected) {
        Button b = new Button(this);
        b.setText(label + "\n" + sub);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(18));
        bg.setColor(selected ? ACCENT : Color.WHITE);
        bg.setStroke(dp(2), ACCENT);
        b.setBackground(bg);
        b.setTextColor(selected ? Color.WHITE : ACCENT);
        b.setMinHeight(dp(96));
        b.setMinimumHeight(dp(96));
        b.setPadding(dp(16), dp(12), dp(16), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(14);
        body.addView(b, lp);
        return b;
    }

    private void chooseLanguage(String lang) {
        boolean changed = !lang.equals(MyLanguage.get(this));
        MyLanguage.set(this, lang);
        new Diagnostics.Row("setup").note("language " + lang).log();
        step = Step.TEXT_SIZE;
        prefs().edit().putString(PREF_STEP, Step.TEXT_SIZE.name()).apply();
        if (changed) recreate();   // the screens switch language at once
        else render();
    }

    /** mr112: text size for low vision, on top of Android's own font size. The screen redraws in the chosen size. */
    private void textSize() {
        header(t("How big should the text be?", "अक्षरे किती मोठी हवीत?"));
        text(t("Pick the size that is easy for you to read. You can change it later in Settings.",
                "तुम्हाला सहज वाचता येईल तो आकार निवडा. नंतर सेटिंग्जमध्ये बदलता येतो."), 16, false, MUTED);
        TextView sample = text(t("Are you coming tomorrow?\nMessages will look like this.", "तुम्ही उद्या येणार आहात का?\nसंदेश असे दिसतील."), 18, false, TEXT);
        GradientDrawable sb = new GradientDrawable();
        sb.setCornerRadius(dp(16));
        sb.setColor(Color.WHITE);
        sb.setStroke(dp(1), nie.translator.rtranslator.tools.Ui.LINE);
        sample.setBackground(sb);
        sample.setPadding(dp(16), dp(14), dp(16), dp(14));
        String now = nie.translator.rtranslator.tools.Ui.textSize(this);
        String[][] sizes = {{"normal", t("Normal", "सामान्य")}, {"large", t("Large", "मोठा")}, {"xlarge", t("Extra large", "खूप मोठा")}};
        for (String[] z : sizes) {
            Button b = button(z[1], false);
            boolean sel = z[0].equals(now);
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(18));
            bg.setColor(sel ? ACCENT : Color.WHITE);
            bg.setStroke(dp(2), ACCENT);
            b.setBackground(bg);
            b.setTextColor(sel ? Color.WHITE : ACCENT);
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19);
            b.setOnClickListener(v -> {
                if (z[0].equals(nie.translator.rtranslator.tools.Ui.textSize(this))) return;
                nie.translator.rtranslator.tools.Ui.setTextSize(this, z[0]);
                new Diagnostics.Row("setup").note("text size " + z[0]).log();
                recreate();
            });
        }
        nextRow(true);
    }

    private EditText nameBox;

    private void name() {
        header(t("What is your name?", "तुमचे नाव काय?"));
        if (Group.hasRelay(this)) {
            text(t("Your group admin sees this name when you ask for Claude, and it goes with your logs if you share them. Your first name is enough.",
                    "Claude साठी विचारताना ॲडमिनना हे नाव दिसेल, आणि तुम्ही लॉग शेअर केल्यास ते लॉगसोबत जाते. पहिले नाव पुरेसे आहे."), 16, false, MUTED);
        } else {
            text(t("Used so translations know who is speaking. It stays on this phone; if you add a Claude key, Claude sees it with the text you translate. Your first name is enough.",
                    "भाषांतरात कोण बोलत आहे हे कळावे म्हणून. हे नाव या फोनवरच राहते; Claude की जोडल्यास, भाषांतराच्या मजकुरासोबत Claude ला ते दिसते. पहिले नाव पुरेसे आहे."), 16, false, MUTED);
        }
        String typed = nameBox != null ? nameBox.getText().toString() : Me.name(this);
        nameBox = new EditText(this);
        nameBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        nameBox.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        nameBox.setHint(t("Your name", "तुमचे नाव"));
        nameBox.setText(typed);
        nameBox.setSelection(nameBox.getText().length());
        body.addView(nameBox);
        final Button next = nextRow(!typed.trim().isEmpty());
        nameBox.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) {}
            public void afterTextChanged(Editable s) {
                enable(next, s.toString().trim().length() > 0);
            }
        });
        next.setOnClickListener(v -> {
            String n = nameBox.getText().toString().trim();
            if (n.isEmpty()) return;
            Me.setName(this, n);
            nameBox = null;
            next();
        });
    }

    private void claude() {
        header(t("Online translation with Claude", "Claude सह ऑनलाइन भाषांतर"));
        String key = nie.translator.rtranslator.cloud.ClaudeKey.get(this);
        String st = AccessRequest.status(this);
        boolean on = !key.isEmpty();
        if (!Group.hasRelay(this)) {   // public build without a group relay: own key, or offline only
            claudeOwnKey(on);
            return;
        }
        text(t("Gappa sends your messages online to Claude to translate them. That gives the best translation. Without a connection it translates on the phone, more roughly. With a group relay, the admin approves each phone once.",
                "गप्पा तुमचे संदेश भाषांतरासाठी इंटरनेटवरून Claude कडे पाठवते. त्यामुळे भाषांतर सर्वात चांगले होते. इंटरनेट नसताना भाषांतर फोनवरच होते, थोडे कमी अचूक. प्रत्येक फोनला ॲडमिनची एकदा मंजुरी लागते."), 16, false, MUTED);
        if (on) {
            text(t("✓ Claude is on for this phone.", "✓ या फोनवर Claude चालू आहे."), 20, true, GOOD);
            nextRow(true);
            if (claudeWaiting) {   // mr97: approval arrived while this screen waited: move on by itself
                claudeWaiting = false;
                new Diagnostics.Row("setup").note("approved while waiting; moving on").log();
                main.postDelayed(() -> { if (step == Step.CLAUDE && !isFinishing()) next(); }, 1500);
            }
            return;
        }
        if ("".equals(st) || "none".equals(st)) {
            // send the request by itself, with the name from the step before
            if (!sending && sendResult.isEmpty()) sendRequest();
        }
        if (sending) {
            text(t("Sending your request to the admin…", "तुमची विनंती ॲडमिनना पाठवत आहे…"), 18, false, TEXT);
            body.addView(new ProgressBar(this));
        } else if ("pending".equals(st)) {
            claudeWaiting = true;
            text(t("⏳ Waiting for the admin to approve this phone.", "⏳ ॲडमिनच्या मंजुरीची वाट पाहत आहे."), 20, true, TEXT);
            text(t("The admin gets an email now. This screen moves on by itself once they approve. You can close the app meanwhile: a notification will bring you back.",
                    "ॲडमिनना आत्ता ईमेल जातो. त्यांनी मंजुरी दिली की ही स्क्रीन आपोआप पुढे जाईल. तोपर्यंत ॲप बंद केले तरी चालेल: सूचना येऊन तुम्ही परत इथे याल."), 16, false, MUTED);
            ProgressBar pb = new ProgressBar(this);
            body.addView(pb);
            String last = AccessRequest.lastCheck(this);   // mr101: shows whether the re-checks get through
            if (!last.isEmpty()) text(t("Last check: ", "शेवटची तपासणी: ") + last, 13, false, MUTED);
        } else if ("denied".equals(st)) {
            text(t("The admin hasn't approved this phone. Please contact them, then ask again.",
                    "ॲडमिनने अजून मंजुरी दिलेली नाही. कृपया त्यांना फोन किंवा मेसेज करा आणि पुन्हा विचारा."), 18, true, WARN);
            button(t("Ask the admin again", "ॲडमिनना पुन्हा विचारा"), true).setOnClickListener(v -> sendRequest());
        } else if (!sendResult.isEmpty()) {
            text(sendResult, 16, false, WARN);
            text(t("Check that the phone is on Wi-Fi or mobile data, then try again.",
                    "फोनवर Wi-Fi किंवा मोबाइल डेटा चालू आहे का ते पाहा आणि पुन्हा प्रयत्न करा."), 16, false, MUTED);
            button(t("Try again", "पुन्हा प्रयत्न करा"), true).setOnClickListener(v -> sendRequest());
        }
        // own Anthropic key (rare): same dialog as Settings
        Button own = new Button(this, null, android.R.attr.borderlessButtonStyle);
        own.setText(t("I have my own Claude API key", "माझ्याकडे स्वतःची Claude API key आहे"));
        own.setAllCaps(false);
        own.setTextColor(MUTED);
        body.addView(own);
        own.setOnClickListener(v -> AccessRequest.showDialog(this, this::render));
        Button next = nextRow(false);
        next.setText(t("Next (after approval)", "पुढे (मंजुरीनंतर)"));
    }

    /** Public build, no relay: Claude needs the person's own Anthropic API key; without one Gappa translates offline. */
    private void claudeOwnKey(boolean on) {
        text(t("Gappa can send messages online to Claude, an AI model by Anthropic, for the best translation. That needs your own Claude API key "
                        + "(from platform.claude.com; you pay Anthropic for what you use). Without a key, Gappa translates on the phone, more roughly.",
                "गप्पा सर्वात चांगल्या भाषांतरासाठी संदेश इंटरनेटवरून Claude (Anthropic चे AI मॉडेल) कडे पाठवू शकते. त्यासाठी तुमची स्वतःची Claude API key लागते "
                        + "(platform.claude.com वरून; वापराचे पैसे Anthropic ला द्यावे लागतात). की नसेल तर गप्पा फोनवरच भाषांतर करते, थोडे कमी अचूक."), 16, false, MUTED);
        if (on) text(t("✓ Claude is on for this phone.", "✓ या फोनवर Claude चालू आहे."), 20, true, GOOD);
        Button own = button(on ? t("Change my Claude API key", "माझी Claude API key बदला") : t("Add my Claude API key", "माझी Claude API key टाका"), !on);
        own.setOnClickListener(v -> AccessRequest.showDialog(this, this::render));
        Button next = nextRow(true);
        if (!on) next.setText(t("Skip: translate offline only", "वगळा: फक्त ऑफलाइन भाषांतर"));
    }

    private void sendRequest() {
        sending = true;
        sendResult = "";
        render();
        final Context app = getApplicationContext();
        final String n = Me.name(this);
        new Thread(() -> {
            String msg = AccessRequest.send(app, n.isEmpty() ? "(no name)" : n, "from setup");
            main.post(() -> {
                sending = false;
                String st = AccessRequest.status(this);
                sendResult = "pending".equals(st) || "approved".equals(st) ? "" : msg;
                if (sendResult.isEmpty() && !"pending".equals(st) && !"approved".equals(st)) sendResult = msg;
                render();
            });
        }, "setup-access-send").start();
    }

    private ProgressBar progress;

    private void download() {
        header(downloadOnly ? t("Download the translator", "भाषांतर मॉडेल डाउनलोड करा") : t("Download the translator", "भाषांतर मॉडेल डाउनलोड"));
        List<String> problems = ModelStore.problems(this);
        boolean ready = problems.isEmpty();
        boolean running = ModelDownload.running() || importing;
        ModelDownload.State s = ModelDownload.state();
        boolean wifi = ModelDownload.onUnmeteredNetwork(this);
        if (ready) {
            text(t("✓ The translator is downloaded and checked.", "✓ भाषांतर मॉडेल डाउनलोड होऊन तपासले आहे."), 20, true, GOOD);
            nextRow(true);
            return;
        }
        text(t("A one-time download of " + ModelDownload.gb(ModelDownload.SIZE) + ". Keep the phone on Wi-Fi and plugged in if you can. It carries on if you leave this screen.",
                "एकदाच " + ModelDownload.gb(ModelDownload.SIZE) + " डाउनलोड. शक्य असल्यास फोन Wi-Fi वर आणि चार्जिंगला ठेवा. ही स्क्रीन सोडली तरी डाउनलोड चालू राहते."), 16, false, MUTED);
        if (!ModelDownload.available()) {
            text(t("This copy of the app has no download address built in. Get the model pack zip (see the project's docs/model-pack.md) and pick it below.",
                    "या ॲपमध्ये डाउनलोडचा पत्ता नाही. मॉडेल पॅक zip मिळवा (प्रकल्पातील docs/model-pack.md पाहा) आणि खाली निवडा."), 17, true, WARN);
        }
        long need = ModelDownload.spaceNeeded(this), free = ModelDownload.spaceFree(this);
        if (free < need && !running) {
            text(getString(R.string.download_no_space, ModelDownload.gb(need), ModelDownload.gb(free)), 17, true, WARN);
            button(t("Open storage settings", "स्टोरेज सेटिंग्ज उघडा"), false).setOnClickListener(v -> open(new Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS)));
        }
        // Wi-Fi + approved: start by itself
        if (!running && wifi && ModelDownload.available() && free >= need && s.phase != ModelDownload.Phase.FAILED) {
            prefs().edit().putBoolean(PREF_AUTO_DOWNLOAD, false).apply();
            ModelDownload.start(this, false);
            running = true;
        }
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(1000);
        progress.setProgress((int) (1000 * Math.min(1.0, s.done / (double) Math.max(1, s.total))));
        progress.setIndeterminate(s.phase == ModelDownload.Phase.UNPACKING || importing || running && s.total <= 0);
        body.addView(progress, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(14)));
        String pt = importing ? importResult : s.phase == ModelDownload.Phase.DOWNLOADING ? ModelDownload.progressText(this, s) : s.message;
        if (pt != null && !pt.isEmpty()) text(pt, 16, false, TEXT);
        // mr106: stays up while the download keeps trying, until real progress is made
        if (running && !importing && s.problem != null && !s.problem.isEmpty() && !s.problem.equals(pt)) text(s.problem, 16, true, WARN);
        if (!running) {
            if (!wifi) {
                text(t("Not on Wi-Fi. Connect to Wi-Fi and the download starts by itself.", "Wi-Fi नाही. Wi-Fi ला जोडा, डाउनलोड आपोआप सुरू होईल."), 17, true, WARN);
                button(t("Open Wi-Fi settings", "Wi-Fi सेटिंग्ज उघडा"), true).setOnClickListener(v -> open(new Intent(Settings.ACTION_WIFI_SETTINGS)));
                button(getString(R.string.setup_download_mobile), false).setOnClickListener(v -> new AlertDialog.Builder(this)
                        .setMessage(getString(R.string.setup_mobile_warning, ModelDownload.gb(ModelDownload.SIZE)))
                        .setPositiveButton(R.string.setup_mobile_yes, (d, w) -> {
                            ModelDownload.start(this, true);
                            main.postDelayed(this::render, 300);
                        })
                        .setNegativeButton(android.R.string.cancel, null).show());
            } else if (s.phase == ModelDownload.Phase.FAILED || s.done > 0) {
                button(t("Try the download again", "डाउनलोड पुन्हा सुरू करा"), true).setOnClickListener(v -> {
                    ModelDownload.start(this, false);
                    main.postDelayed(this::render, 300);
                });
            }
        }
        // mr106 (12-18): the file button is always there, also while a download is stuck. Picking a file
        // stops the download first (its .part file stays for later).
        if (!importing) {
            Button pick = new Button(this, null, android.R.attr.borderlessButtonStyle);
            pick.setText(R.string.setup_pick_file);
            pick.setAllCaps(false);
            pick.setTextColor(MUTED);
            body.addView(pick);
            pick.setOnClickListener(v -> startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), PICK_PACK));
        }
        Button next = nextRow(false);
        next.setText(t("Next (when the download is done)", "पुढे (डाउनलोड झाल्यावर)"));
        // mr106 (owner 12-18): "Skip for now": setup goes on and the app opens; the download carries on (or starts
        // when Wi-Fi comes) in the background, and offline translation switches on by itself when it's done.
        if (!importing) {
            Button skip = button(t("Skip for now (keeps downloading)", "आत्ता वगळा (डाउनलोड चालू राहील)"), false);
            body.removeView(skip);
            body.addView(skip, body.indexOfChild(next) + 1, skip.getLayoutParams());
            skip.setOnClickListener(v -> {
                prefs().edit().putBoolean(PREF_LATER, true).apply();
                if (!ModelDownload.running() && ModelDownload.available() && ModelDownload.state().phase != ModelDownload.Phase.FAILED)
                    ModelDownload.start(this, false);   // waits for Wi-Fi by itself
                new Diagnostics.Row("setup").note("download skipped for now (" + ModelDownload.state().phase + ")").log();
                next();
            });
        }
    }

    private boolean micGranted() {
        return checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    private void mic() {
        header(t("Microphone", "मायक्रोफोन"));
        if (micGranted()) {
            prefs().edit().putBoolean(PREF_MIC_OK, true).apply();
            text(t("✓ The microphone is allowed.", "✓ मायक्रोफोनला परवानगी आहे."), 20, true, GOOD);
            text(t("If Android ever asks again, choose \"While using the app\".", "Android ने पुन्हा विचारले तर \"ॲप वापरत असताना\" (While using the app) निवडा."), 15, false, MUTED);
            nextRow(true);
            return;
        }
        if (micExpired) {
            text(t("Last time the microphone was allowed \"Only this time\", so Android switched it off again. Please allow it once more, and this time choose \"While using the app\".",
                    "मागच्या वेळी मायक्रोफोनला \"फक्त या वेळी\" (Only this time) परवानगी दिली होती, म्हणून Android ने ती परत बंद केली. कृपया पुन्हा परवानगी द्या, आणि या वेळी \"ॲप वापरत असताना\" (While using the app) निवडा."), 17, true, WARN);
        }
        text(t("Gappa needs the microphone to hear you when you press a mic button. It only listens while you are using it.",
                "तुम्ही माइक बटण दाबल्यावर तुमचे बोलणे ऐकण्यासाठी गप्पाला मायक्रोफोन लागतो. तुम्ही वापरत असतानाच ते ऐकते."), 16, false, MUTED);
        text(t("On the next screen tap:\n➜  \"While using the app\"\nNot \"Only this time\" (it would ask again every day) and not \"Don't allow\".",
                "पुढच्या स्क्रीनवर हे दाबा:\n➜  \"ॲप वापरत असताना\" (While using the app)\n\"फक्त या वेळी\" (Only this time) नको, कारण ते रोज पुन्हा विचारेल. \"परवानगी देऊ नका\" (Don't allow) पण नको."), 18, true, TEXT);
        boolean blocked = prefs().getBoolean("setupMicAskedOnce", false) && !shouldShowRequestPermissionRationale(android.Manifest.permission.RECORD_AUDIO);
        if (blocked) {
            text(t("Android won't ask again. Open Gappa's settings, tap Permissions › Microphone › \"Allow only while using the app\", then come back.",
                    "Android आता पुन्हा विचारणार नाही. गप्पाची सेटिंग्ज उघडा, Permissions › Microphone › \"Allow only while using the app\" दाबा आणि परत या."), 16, true, WARN);
            button(t("Open Gappa's settings", "गप्पाची सेटिंग्ज उघडा"), true).setOnClickListener(v -> openAppInfo());
        } else {
            button(t("Allow the microphone", "मायक्रोफोनला परवानगी द्या"), true).setOnClickListener(v -> {
                prefs().edit().putBoolean("setupMicAskedOnce", true).apply();
                requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, REQ_MIC);
            });
        }
        nextRow(false);
    }

    private boolean notifGranted() {
        return Build.VERSION.SDK_INT < 33 || checkSelfPermission("android.permission.POST_NOTIFICATIONS") == PackageManager.PERMISSION_GRANTED;
    }

    private void notifications() {
        header(t("Notifications", "सूचना"));
        if (notifGranted()) {
            text(t("✓ Notifications are allowed.", "✓ सूचनांना परवानगी आहे."), 20, true, GOOD);
            nextRow(true);
            return;
        }
        text(t("Gappa shows translated WhatsApp messages, replies and download progress as notifications.",
                "गप्पा भाषांतर केलेले WhatsApp संदेश, उत्तरे आणि डाउनलोड सूचनांमध्ये दाखवते."), 16, false, MUTED);
        text(t("On the next screen tap \"Allow\".", "पुढच्या स्क्रीनवर \"Allow\" (परवानगी द्या) दाबा."), 18, true, TEXT);
        boolean blocked = prefs().getBoolean("setupNotifAskedOnce", false) && !shouldShowRequestPermissionRationale("android.permission.POST_NOTIFICATIONS");
        if (blocked) {
            text(t("Android won't ask again. Open Gappa's settings, tap Notifications and switch them on, then come back.",
                    "Android आता पुन्हा विचारणार नाही. गप्पाची सेटिंग्ज उघडा, Notifications चालू करा आणि परत या."), 16, true, WARN);
            button(t("Open Gappa's settings", "गप्पाची सेटिंग्ज उघडा"), true).setOnClickListener(v -> openAppInfo());
        } else {
            button(t("Allow notifications", "सूचनांना परवानगी द्या"), true).setOnClickListener(v -> {
                prefs().edit().putBoolean("setupNotifAskedOnce", true).apply();
                requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIF);
            });
        }
        nextRow(false);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        boolean ok = grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;
        new Diagnostics.Row("setup").note((requestCode == REQ_MIC ? "mic " : "notifications ") + (ok ? "allowed" : "refused")).log();
        if (requestCode == REQ_MIC && ok) prefs().edit().putBoolean(PREF_MIC_OK, true).apply();
        render();
    }

    private boolean whatsappAsked;

    private void whatsapp() {
        header(t("Translate WhatsApp messages?", "WhatsApp संदेशांचे भाषांतर करायचे?"));
        boolean on = prefs().getBoolean(WhatsAppNotificationService.PREF_ON, false);
        boolean access = WhatsAppNotificationService.hasAccess(this);
        text(getString(MyLanguage.isMarathi(this) ? R.string.setup_whatsapp_explain_mr : R.string.setup_whatsapp_explain_en), 16, false, MUTED);
        if (on && access) {
            text(t("✓ WhatsApp translation is on.", "✓ WhatsApp भाषांतर चालू आहे."), 20, true, GOOD);
            nextRow(true);
            return;
        }
        if (on || whatsappAsked) {
            // said Yes, access not on yet: show exactly what to do on Android's list
            text(t("One more step. On the list that opens, find \"Gappa: WhatsApp translations\", switch it on, and tap \"Allow\". Then come back here.",
                    "अजून एक पायरी. उघडणाऱ्या यादीत \"Gappa: WhatsApp translations\" शोधा, ते चालू करा, आणि \"Allow\" दाबा. मग इथे परत या."), 17, true, TEXT);
            text(t("If Android says \"Restricted setting\": tap \"Open Gappa's settings\" below, tap ⋮ at the top right, choose \"Allow restricted settings\", then try again.",
                    "Android ने \"Restricted setting\" असे सांगितले तर: खालचे \"गप्पाची सेटिंग्ज उघडा\" दाबा, वर उजवीकडे ⋮ दाबा, \"Allow restricted settings\" निवडा आणि पुन्हा प्रयत्न करा."), 15, false, MUTED);
            button(t("Open the list", "यादी उघडा"), true).setOnClickListener(v -> openListenerSettings());
            button(t("Open Gappa's settings", "गप्पाची सेटिंग्ज उघडा"), false).setOnClickListener(v -> openAppInfo());
            button(t("No, don't translate WhatsApp", "नको, WhatsApp चे भाषांतर नको"), false).setOnClickListener(v -> {
                prefs().edit().putBoolean(WhatsAppNotificationService.PREF_ON, false).apply();
                whatsappAsked = false;
                new Diagnostics.Row("setup").note("whatsapp no").log();
                next();
            });
            backButton();
            return;
        }
        text(getString(R.string.notify_access_message), 14, false, MUTED);
        yesNo(t("Yes, translate WhatsApp", "हो, WhatsApp चे भाषांतर करा"), t("No", "नको"), () -> {
            prefs().edit().putBoolean(WhatsAppNotificationService.PREF_ON, true).apply();
            whatsappAsked = true;
            new Diagnostics.Row("setup").note("whatsapp yes").log();
            if (WhatsAppNotificationService.hasAccess(this)) render();
            else openListenerSettings();
        }, () -> {
            prefs().edit().putBoolean(WhatsAppNotificationService.PREF_ON, false).apply();
            new Diagnostics.Row("setup").note("whatsapp no").log();
            next();
        });
    }

    /** mr97 (review): two separate questions, app reports first, then the sentences themselves. */
    private void logs() {
        header(t("Help make Gappa better for our family?", "आपल्या कुटुंबासाठी गप्पा अधिक चांगले करायला मदत करायची?"));
        text(t("Why the admin asks: the offline translator learned general Marathi, not the way your group talks. "
                        + "Gappa can learn our words, names and way of speaking, but only from the people who share. "
                        + "The admin uses what you share to find what goes wrong and to retrain the translator, and the improved version then comes to everyone's phone. "
                        + "The more of us who say yes, the better it understands all of us, also when there is no internet.",
                "ॲडमिन हे का विचारतात: फोनवरचे भाषांतर सामान्य मराठी शिकलेले आहे, आपल्या कुटुंबाची बोलण्याची पद्धत नाही. "
                        + "गप्पा आपले शब्द, नावे आणि बोलण्याची पद्धत शिकू शकते, पण फक्त जे शेअर करतात त्यांच्याकडूनच. "
                        + "तुम्ही शेअर केलेल्या माहितीवरून ॲडमिन काय चुकते ते शोधतात आणि भाषांतर पुन्हा शिकवतात, आणि सुधारलेली आवृत्ती सगळ्यांच्या फोनवर येते. "
                        + "जितके जास्त लोक हो म्हणतील, तितके ते आपल्या सगळ्यांना चांगले समजेल, इंटरनेट नसतानाही."), 16, false, TEXT);
        text(t("First question: may Gappa send app reports? Once a day on Wi-Fi (mobile data after 2 days without Wi-Fi), only to the admin's private store:\n"
                        + "• how the app is working: speed, errors, memory, battery\n"
                        + "No message text is in these reports. The sentences themselves are the next, separate question.\n"
                        + "You can change this any time in Settings › Privacy and logs.",
                "पहिला प्रश्न: गप्पा ॲपचे अहवाल पाठवू शकते का? दिवसातून एकदा Wi-Fi वर (2 दिवस Wi-Fi नसल्यास मोबाइल डेटावर), फक्त ॲडमिनच्या खाजगी जागेत:\n"
                        + "• ॲप कसे चालते: वेग, चुका, मेमरी, बॅटरी\n"
                        + "या अहवालांमध्ये संदेशांचा मजकूर नसतो. वाक्ये पाठवायची का, हा पुढचा, वेगळा प्रश्न आहे.\n"
                        + "हे कधीही सेटिंग्ज › Privacy and logs मध्ये बदलता येते."), 15, false, MUTED);
        yesNo(t("Yes, send app reports", "हो, अहवाल पाठवा"), t("No thanks", "नको"), () -> {
            Privacy.set(this, Privacy.PREF_LOGS, true);
            next();
        }, () -> {
            Privacy.set(this, Privacy.PREF_TRAINING, false);
            Privacy.set(this, Privacy.PREF_LOGS, false);
            next();
        }, now(Privacy.shareLogs(this)));
    }

    private void training() {
        header(t("Share the translated sentences too?", "भाषांतर झालेली वाक्येही शेअर करायची?"));
        text(t("This is what teaches the translator our family's way of talking, so it matters the most. "
                        + "The admin reads where the phone's translation and Claude's differ, fixes the mistakes, and retrains the translator with them.",
                "यामुळेच भाषांतराला आपल्या कुटुंबाची बोलण्याची पद्धत शिकता येते, म्हणून हे सगळ्यात महत्त्वाचे आहे. "
                        + "फोनचे भाषांतर आणि Claude चे भाषांतर जिथे वेगळे येते ते ॲडमिन पाहतात, चुका दुरुस्त करतात आणि त्यावरून भाषांतर पुन्हा शिकवतात."), 16, false, TEXT);
        text(t("What is sent, once a day on Wi-Fi (mobile data after 2 days without Wi-Fi), only to the admin's private store:\n"
                        + "• the sentences that were translated: what you type or say, and WhatsApp messages you receive, with the app's and Claude's translations\n"
                        + "• the corrections you make\n"
                        + "Only from now on: nothing from before you say yes. Not sent: your contacts, photos, other apps, or recordings of your voice.\n"
                        + "You can change this any time in Settings › Privacy and logs.",
                "काय पाठवले जाते, दिवसातून एकदा Wi-Fi वर (2 दिवस Wi-Fi नसल्यास मोबाइल डेटावर), फक्त ॲडमिनच्या खाजगी जागेत:\n"
                        + "• भाषांतर झालेली वाक्ये: तुम्ही लिहिलेले किंवा बोललेले, आणि तुम्हाला आलेले WhatsApp संदेश, ॲपच्या आणि Claude च्या भाषांतरासह\n"
                        + "• तुम्ही केलेल्या दुरुस्त्या\n"
                        + "फक्त आतापासूनचे: तुम्ही हो म्हणण्याआधीचे काहीही नाही. पाठवले जात नाही: तुमचे संपर्क, फोटो, इतर ॲप्स, किंवा तुमच्या आवाजाचे रेकॉर्डिंग.\n"
                        + "हे कधीही सेटिंग्ज › Privacy and logs मध्ये बदलता येते."), 15, false, MUTED);
        yesNo(t("Yes, share the sentences", "हो, वाक्ये शेअर करा"), t("No thanks", "नको"), () -> {
            Privacy.set(this, Privacy.PREF_TRAINING, true);
            next();
        }, () -> {
            Privacy.set(this, Privacy.PREF_TRAINING, false);
            next();
        }, now(Privacy.shareTraining(this)));
    }

    /** mr114 (reviews): chat messages are their own question, with their own yes; "No" is the safe answer. */
    private void chatTraining() {
        header(t("Your Gappa Chat messages too?", "तुमचे गप्पा चॅट संदेशही?"));
        text(t(ChatTrainingText.EN, ChatTrainingText.MR), 16, false, TEXT);
        yesNo(t("Yes, include my chat messages", "हो, माझे चॅट संदेशही"), t("No, not chats", "नको, चॅट नको"),
                () -> {
                    Privacy.setChatTraining(this, true);
                    next();
                },
                () -> {
                    Privacy.setChatTraining(this, false);
                    next();
                }, Privacy.chatTrainingAnswer(this));
    }

    private void voice() {
        header(t("Share your voice too?", "तुमचा आवाजही शेअर करायचा?"));
        text(getString(R.string.privacy_voice), 16, false, MUTED);
        yesNo(t("Yes, share my voice", "हो, माझा आवाज शेअर करा"), t("No", "नको"),
                () -> {
                    Privacy.set(this, VoiceShare.PREF, true);
                    next();
                },
                () -> {
                    Privacy.set(this, VoiceShare.PREF, false);
                    next();
                }, now(VoiceShare.on(this)));
    }

    private void history() {
        header(t("Keep a history on this phone?", "या फोनवर इतिहास ठेवायचा?"));
        text(t("Gappa keeps your translations and WhatsApp messages in History on this phone, so you can look back, correct them and reply from there. It is never sent anywhere.",
                "गप्पा तुमची भाषांतरे आणि WhatsApp संदेश या फोनवरच्या History मध्ये ठेवते, म्हणजे नंतर पाहता येतात, दुरुस्त करता येतात आणि तिथून उत्तर देता येते. हे कुठेही पाठवले जात नाही."), 16, false, MUTED);
        yesNo(t("Yes, keep a history", "हो, इतिहास ठेवा"), t("No", "नको"),
                () -> {
                    Privacy.set(this, Privacy.PREF_HISTORY, true);
                    next();
                },
                () -> {
                    if (!Privacy.keepHistory(this)) {
                        Privacy.set(this, Privacy.PREF_HISTORY, false);
                        next();
                        return;
                    }
                    // mr114 (review C4): switching History off deletes it, so ask first when there is one
                    new android.app.AlertDialog.Builder(this)
                            .setMessage(t("Turning History off deletes the History on this phone. Delete it?",
                                    "इतिहास बंद केल्यावर या फोनवरचा इतिहास हटवला जातो. हटवायचा?"))
                            .setPositiveButton(t("Delete History", "इतिहास हटवा"), (d, w) -> {
                                Privacy.set(this, Privacy.PREF_HISTORY, false);
                                next();
                            })
                            .setNegativeButton(t("Keep it", "ठेवा"), (d, w) -> next())
                            .show();
                }, now(Privacy.keepHistory(this)));
    }

    private void done() {
        // mr112: never "all set" while the offline translator is still downloading
        boolean modelsReady = ModelStore.problems(this).isEmpty();
        header(modelsReady ? t("All set!", "सगळे तयार आहे!") : t("Almost ready", "जवळजवळ तयार"));
        if (!modelsReady) text(t("The offline translator is still downloading. Until it finishes, Gappa needs the internet to translate and can't listen to speech. Gappa will remind you until it is done.",
                "ऑफलाइन भाषांतरकार अजून डाउनलोड होत आहे. ते पूर्ण होईपर्यंत गप्पाला भाषांतरासाठी इंटरनेट लागते आणि बोलणे ऐकता येत नाही. पूर्ण होईपर्यंत गप्पा आठवण करून देईल."), 17, true, WARN);
        boolean wa = prefs().getBoolean(WhatsAppNotificationService.PREF_ON, false);
        String mine = MyLanguage.isMarathi(this) ? "मराठी" : "English";
        String chats = nie.translator.rtranslator.tools.NavBar.chats(this) ? t("Chats: message your family inside Gappa. Each message arrives in the reader's language.\n\n",
                "चॅट: गप्पामध्येच कुटुंबाला संदेश पाठवा. प्रत्येक संदेश वाचणाऱ्याच्या भाषेत पोहोचतो.\n\n") : "";
        text(chats + t("Translate: tap the " + mine + " button, speak, then tap it again. Or write in the box and tap the arrow.\n\nListen reads a translation out loud, Slowly reads it slowly.",
                "भाषांतर: " + mine + " बटण दाबा, बोला, आणि तेच बटण पुन्हा दाबा. किंवा चौकटीत लिहा आणि बाण दाबा.\n\n\"ऐका\" दाबले की भाषांतर ऐकू येते, \"हळू\" दाबले की हळू."), 18, false, TEXT);
        if (wa) text(t("WhatsApp: messages in the other language get a translated notification from Gappa. Tap \"Reply\" on it to answer in your language.",
                "WhatsApp: दुसऱ्या भाषेतील संदेशांची गप्पाकडून भाषांतरासह सूचना येते. तुमच्या भाषेत उत्तर देण्यासाठी त्यावरचे \"उत्तर\" दाबा."), 17, false, TEXT);
        text(t("The tour is always in ⋮ › How to use Gappa.", "ही माहिती नेहमी ⋮ › गप्पा कसे वापरायचे मध्ये आहे."), 15, false, MUTED);
        Button start = button(t("Start using Gappa", "गप्पा वापरायला सुरुवात करा"), true);
        ((LinearLayout.LayoutParams) start.getLayoutParams()).topMargin = dp(28);
        start.setOnClickListener(v -> finishSetup());
        backButton();
    }

    private void gender() {
        header(t("Who speaks into this phone?", "या फोनवर कोण बोलते?"));
        text(t("Marathi words change for a man or a woman (आलो / आले). Gappa uses this so your sentences come out right.",
                "पुरुष आणि स्त्रीसाठी मराठी शब्द बदलतात (आलो / आले). तुमची वाक्ये बरोबर यावीत म्हणून गप्पा हे वापरते."), 16, false, MUTED);
        yesNo(t("A man", "पुरुष"), t("A woman", "स्त्री"), () -> {
            prefs().edit().putBoolean(nie.translator.rtranslator.culture.CultureStore.PREF_SPEAKER_WOMAN, false).apply();
            next();
        }, () -> {
            prefs().edit().putBoolean(nie.translator.rtranslator.culture.CultureStore.PREF_SPEAKER_WOMAN, true).apply();
            next();
        });
    }

    private boolean batteryFree() {
        android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
        return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
    }

    private boolean batteryOpened;

    private void battery() {
        header(t("Keep Gappa running", "गप्पा चालू ठेवा"));
        if (batteryFree()) {
            text(t("✓ The phone won't stop Gappa in the background.", "✓ फोन गप्पाला पार्श्वभूमीत बंद करणार नाही."), 20, true, GOOD);
            nextRow(true);
            return;
        }
        boolean relay = Group.hasRelay(this);
        if (relay) text(t("To save battery, many phones stop apps in the background. Then family messages and calls arrive late, WhatsApp messages stop being translated and downloads stop.",
                "बॅटरी वाचवण्यासाठी अनेक फोन पार्श्वभूमीतील ॲप्स बंद करतात. मग घरच्यांचे संदेश आणि कॉल उशिरा येतात, WhatsApp संदेशांचे भाषांतर आणि डाउनलोड थांबतात."), 16, false, MUTED);
        else text(t("To save battery, many phones stop apps in the background. Then WhatsApp messages stop being translated and the model download pauses. This step is optional.",
                "बॅटरी वाचवण्यासाठी अनेक फोन पार्श्वभूमीतील ॲप्स बंद करतात. मग WhatsApp संदेशांचे भाषांतर थांबते आणि मॉडेल डाउनलोड थांबते. ही पायरी ऐच्छिक आहे."), 16, false, MUTED);
        text(t("1. Tap the button below.\n2. Tap \"Battery\" (or \"App battery usage\").\n3. Choose \"Unrestricted\" (or \"No restrictions\" / \"Don't optimise\").\n4. Come back here.",
                "1. खालचे बटण दाबा.\n2. \"Battery\" (बॅटरी) दाबा.\n3. \"Unrestricted\" (किंवा \"No restrictions\" / \"Don't optimise\") निवडा.\n4. इथे परत या."), 18, true, TEXT);
        text(t("Redmi / Xiaomi / Poco: on the same screen also switch on \"Autostart\".", "Redmi / Xiaomi / Poco: त्याच स्क्रीनवर \"Autostart\" पण चालू करा."), 15, false, MUTED);
        button(t("Open Gappa's settings", "गप्पाची सेटिंग्ज उघडा"), true).setOnClickListener(v -> {
            batteryOpened = true;
            openAppInfo();
        });
        if (NoRelay.batterySkipRightAway(relay) && !batteryOpened) {
            // public 1.0.1: nobody may get stuck here (the Fire tablet test needed adb to get past this screen)
            button(t("Skip for now", "आत्ता वगळा"), false).setOnClickListener(v -> {
                new Diagnostics.Row("setup").note("battery step skipped").log();
                next();
            });
        }
        if (batteryOpened) {
            text(t("Not changed yet. Try again, or if your phone has no such setting, continue.", "अजून बदलले नाही. पुन्हा प्रयत्न करा, किंवा तुमच्या फोनवर असे सेटिंग नसेल तर पुढे जा."), 15, false, WARN);
            button(t("My phone doesn't have this, continue", "माझ्या फोनवर हे नाही, पुढे जा"), false).setOnClickListener(v -> {
                new Diagnostics.Row("setup").note("battery setting not found").log();
                next();
            });
        }
        nextRow(false);
    }

    // ---- final test: the mic hears you, and you can find Gappa's notifications
    private boolean micTesting;
    private ProgressBar micLevel;

    /** mr97: kept in prefs; the mic result counts only while the mic is still allowed. */
    private boolean micHeard() {
        return prefs().getInt(PREF_TEST_MIC, 0) == WIZARD && micGranted();
    }

    /** mr99 (a tester stuck on the notification test): set once a test has been tried; then it can be skipped. */
    private boolean micTried, notifTried;

    private boolean testNotifTapped() {
        return prefs().getInt(PREF_TEST_NOTIF, 0) == WIZARD;
    }

    private void test() {
        header(t("Quick test", "छोटी चाचणी"));
        text(t("Two quick checks, so we know everything works before you start.", "सुरू करण्याआधी सगळे चालते ना, हे पाहण्यासाठी दोन छोट्या चाचण्या."), 16, false, MUTED);
        text(t("1. Microphone", "1. मायक्रोफोन"), 20, true, TEXT);
        boolean micHeard = micHeard(), testNotifTapped = testNotifTapped();
        if (micHeard) {
            text(t("✓ Gappa hears you.", "✓ गप्पाला तुमचे बोलणे ऐकू येते."), 18, true, GOOD);
        } else if (micTesting) {
            text(t("Listening… say something now, like \"Namaskar\".", "ऐकत आहे… आता काहीतरी बोला, उदा. \"नमस्कार\"."), 18, true, TEXT);
            // mr97: a live level bar, so people see the phone hearing them
            micLevel = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
            micLevel.setMax(MIC_HEARD);
            body.addView(micLevel, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(24)));
        } else {
            button(t("Tap, then say \"Namaskar\"", "दाबा, मग \"नमस्कार\" म्हणा"), true).setOnClickListener(v -> micTest());
        }
        text(t("2. Notifications", "2. सूचना"), 20, true, TEXT);
        if (testNotifTapped) {
            text(t("✓ You found Gappa's notification. Translated WhatsApp messages arrive the same way.",
                    "✓ तुम्हाला गप्पाची सूचना सापडली. भाषांतर केलेले WhatsApp संदेश असेच येतात."), 18, true, GOOD);
        } else {
            text(t("Tap the button, swipe down from the top of the screen, and tap the notification \"Gappa test\".",
                    "बटण दाबा, स्क्रीनच्या वरून खाली ओढा, आणि \"गप्पा चाचणी\" ही सूचना दाबा."), 16, false, MUTED);
            button(t(notifTried ? "Send it again" : "Send me a test notification", notifTried ? "पुन्हा पाठवा" : "मला चाचणीची सूचना पाठवा"), false)
                    .setOnClickListener(v -> testNotification());
            if (notifTried && !notificationsOn()) {
                // notifications are switched off for Gappa: the test can't arrive
                text(t("Notifications are off for Gappa, so the test can't arrive. Switch them on in Gappa's settings, then come back.",
                        "गप्पाच्या सूचना बंद आहेत, त्यामुळे चाचणी येऊ शकत नाही. गप्पाच्या सेटिंग्जमध्ये सूचना चालू करा आणि परत या."), 16, false, MUTED);
                button(t("Open Gappa's settings", "गप्पाची सेटिंग्ज उघडा"), false).setOnClickListener(v -> openAppInfo());
            }
        }
        boolean ready = micHeard && testNotifTapped;
        if (!ready && (micTried || notifTried)) {
            // mr99: a test that doesn't pass must never trap anyone; Gappa still works, the test only checks the phone
            if (Group.hasRelay(this)) text(t("Stuck? You can skip the tests. Gappa works anyway; the admin sees in the logs that they were skipped.",
                    "अडकलात? चाचण्या वगळू शकता. गप्पा तरीही चालेल; चाचण्या वगळल्या हे ॲडमिनना लॉगमध्ये दिसेल."), 15, false, MUTED);
            else text(t("Stuck? You can skip the tests. Gappa works anyway.", "अडकलात? चाचण्या वगळू शकता. गप्पा तरीही चालेल."), 15, false, MUTED);
            button(t("Skip the tests", "चाचण्या वगळा"), false).setOnClickListener(v -> {
                new Diagnostics.Row("setup").note("tests skipped: mic " + micHeard + ", notification " + testNotifTapped
                        + ", notifications on " + notificationsOn()).log();
                next();
            });
        }
        nextRow(ready);
    }

    private void micTest() {
        if (!micGranted()) {
            go(Step.MIC);
            return;
        }
        micTesting = true;
        micTried = true;
        render();
        new Thread(() -> {
            int peak = 0;
            android.media.AudioRecord rec = null;
            try {
                int rate = 16000;
                int min = android.media.AudioRecord.getMinBufferSize(rate, android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT);
                rec = new android.media.AudioRecord(android.media.MediaRecorder.AudioSource.VOICE_RECOGNITION, rate,
                        android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT, Math.max(min, rate));
                rec.startRecording();
                short[] buf = new short[rate / 10];
                long end = System.currentTimeMillis() + 5000;
                while (System.currentTimeMillis() < end && peak < MIC_HEARD) {
                    int n = rec.read(buf, 0, buf.length);
                    int now = 0;
                    for (int i = 0; i < n; i++) now = Math.max(now, Math.abs((int) buf[i]));
                    peak = Math.max(peak, now);
                    final int level = now;
                    main.post(() -> { if (micLevel != null) micLevel.setProgress(Math.min(level, MIC_HEARD)); });
                }
            } catch (Throwable ignored) {
            } finally {
                try {
                    if (rec != null) {
                        rec.stop();
                        rec.release();
                    }
                } catch (Throwable ignored) {
                }
            }
            final int p = peak;
            main.post(() -> {
                micTesting = false;
                micLevel = null;
                boolean heard = p >= MIC_HEARD;
                if (heard) prefs().edit().putInt(PREF_TEST_MIC, WIZARD).apply();
                new Diagnostics.Row("setup").note("mic test peak " + p).log();
                if (!heard) android.widget.Toast.makeText(this, t("Didn't hear you. Hold the phone closer and try again.",
                        "ऐकू आले नाही. फोन जवळ धरा आणि पुन्हा प्रयत्न करा."), android.widget.Toast.LENGTH_LONG).show();
                render();
            });
        }, "setup-mic-test").start();
    }

    private boolean notificationsOn() {
        try {
            return androidx.core.app.NotificationManagerCompat.from(this).areNotificationsEnabled();
        } catch (Throwable e) {
            return true;
        }
    }

    private void testNotification() {
        notifTried = true;
        new Diagnostics.Row("setup").note("test notification sent, notifications on " + notificationsOn()).log();
        render();
        try {
            android.app.NotificationManager nm = (android.app.NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel("setup") == null)
                nm.createNotificationChannel(new android.app.NotificationChannel("setup", t("Setup", "सेटअप"),
                        android.app.NotificationManager.IMPORTANCE_HIGH));
            Intent back = new Intent(this, SetupActivity.class).putExtra(EXTRA_TEST_TAPPED, true)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            nm.notify(TEST_NOTIF, new androidx.core.app.NotificationCompat.Builder(this, "setup")
                    .setSmallIcon(R.drawable.mic_icon)
                    .setContentTitle(t("Gappa test", "गप्पा चाचणी"))
                    .setContentText(t("Tap me to finish the test.", "चाचणी पूर्ण करण्यासाठी मला दाबा."))
                    .setPriority(androidx.core.app.NotificationCompat.PRIORITY_HIGH)
                    .setAutoCancel(true)
                    .setContentIntent(android.app.PendingIntent.getActivity(this, TEST_NOTIF, back,
                            android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_IMMUTABLE))
                    .build());
        } catch (Throwable e) {
            new Diagnostics.Row("setup").note("test notification failed: " + e).log();
        }
    }

    // ---- feature tour (also ⋮ menu › How to use Gappa)

    /** The label of the reply button on Gappa's WhatsApp notification on this phone. */
    private String replyLabel() {
        return getString(MyLanguage.isMarathi(this) ? R.string.reply_in_marathi : R.string.reply_in_english);
    }

    /** A drawn example of Gappa's translated WhatsApp notification. */
    private void mockNotification(String sender, String translated, String original, String[] actions) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(12), dp(16), dp(12));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(18));
        bg.setColor(0xFFF1F3F4);
        bg.setStroke(dp(1), 0xFFDADCE0);
        card.setBackground(bg);
        TextView app = new TextView(this);
        app.setText("🔔 Gappa · WhatsApp");
        app.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        app.setTextColor(MUTED);
        card.addView(app);
        TextView who = new TextView(this);
        who.setText(sender);
        who.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        who.setTypeface(Typeface.DEFAULT_BOLD);
        who.setTextColor(TEXT);
        card.addView(who);
        TextView tr = new TextView(this);
        tr.setText(translated);
        tr.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        tr.setTextColor(TEXT);
        card.addView(tr);
        TextView or = new TextView(this);
        or.setText(original);
        or.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        or.setTextColor(MUTED);
        card.addView(or);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(8), 0, 0);
        for (String a : actions) {
            TextView chip = new TextView(this);
            chip.setText(a);
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            chip.setTypeface(Typeface.DEFAULT_BOLD);
            chip.setTextColor(ACCENT);
            chip.setPadding(0, 0, dp(22), 0);
            row.addView(chip);
        }
        card.addView(row);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        lp.bottomMargin = dp(12);
        body.addView(card, lp);
    }

    private void tourSpeak() {
        header(t("How to use Gappa: talking", "गप्पा कसे वापरायचे: बोलणे"));
        text(t("Talking face to face\nOpen the Translate tab. Tap the button of the language you speak (मराठी or English), say your sentence, then tap the same button again. "
                        + "The translation appears and is read out loud.\n\nTyping\nWrite in the box and tap the arrow. Marathi becomes English, English becomes Marathi.\n\n"
                        + "Listen reads a translation again, Slowly reads it slowly. Hide keeps the last lines off the screen for the next person.",
                "समोरासमोर बोलणे\n\"भाषांतर\" टॅब उघडा. तुम्ही बोलता त्या भाषेचे बटण दाबा (मराठी किंवा English), तुमचे वाक्य बोला, आणि तेच बटण पुन्हा दाबा. "
                        + "भाषांतर दिसते आणि मोठ्याने वाचले जाते.\n\nलिहिणे\nचौकटीत लिहा आणि बाण दाबा. मराठीचे इंग्रजी होते, इंग्रजीचे मराठी.\n\n"
                        + "\"ऐका\" दाबले की भाषांतर पुन्हा ऐकू येते, \"हळू\" दाबले की हळू. \"लपवा\" चालू केले की आधीच्या ओळी पुढच्या व्यक्तीला दिसत नाहीत."), 17, false, TEXT);
        nextRow(true);
    }

    private void tourWhatsApp() {
        header(t("How to use Gappa: WhatsApp", "गप्पा कसे वापरायचे: WhatsApp"));
        text(t("Keep using WhatsApp as usual. When a message comes in the other language, Gappa adds its own notification with the translation, next to WhatsApp's:",
                "WhatsApp नेहमीसारखे वापरा. दुसऱ्या भाषेत संदेश आला की गप्पा WhatsApp च्या सूचनेजवळ भाषांतरासह स्वतःची सूचना दाखवते:"), 16, false, TEXT);
        boolean mr = MyLanguage.isMarathi(this);
        mockNotification(mr ? "Alex" : "Aai",
                mr ? "तुम्ही उद्या येणार आहात का?" : "Are you coming tomorrow?",
                mr ? "Are you coming tomorrow?" : "तुम्ही उद्या येणार आहात का?",
                new String[]{replyLabel(), t("🎤 Speak reply", "🎤 बोलून उत्तर द्या")});
        text(t("Swipe down from the top of the screen to see it. Chats with one person are translated, not groups.",
                "पाहण्यासाठी स्क्रीनच्या वरून खाली ओढा. एका व्यक्तीबरोबरच्या चॅटचे भाषांतर होते, ग्रुपचे नाही."), 15, false, MUTED);
        // mr113 (owner 12-19)
        text(t("Voice notes: in WhatsApp, long-press a voice note › Share › Gappa. Gappa writes down what was said and translates it.",
                "व्हॉइस नोट: WhatsApp मध्ये व्हॉइस नोट दाबून धरा › शेअर › गप्पा. जे बोलले ते गप्पा लिहून त्याचे भाषांतर करते."), 15, false, TEXT);
        if (!prefs().getBoolean(WhatsAppNotificationService.PREF_ON, false))
            text(t("WhatsApp translation is off on this phone. You can switch it on in Settings › WhatsApp messages.",
                    "या फोनवर WhatsApp भाषांतर बंद आहे. ते सेटिंग्ज › WhatsApp संदेश मध्ये चालू करता येते."), 15, true, WARN);
        nextRow(true);
    }

    private void tourReply() {
        header(t("How to use Gappa: replying", "गप्पा कसे वापरायचे: उत्तर देणे"));
        String r = replyLabel();
        text(t("1. On Gappa's notification tap \"" + r + "\" and write your answer in your own language, or tap \"🎤 Speak reply\" and say it.\n"
                        + "2. Gappa translates it and shows \"It says: …\": your reply read back in your language, so you can check the meaning.\n"
                        + "3. If it's right, tap \"Send\". Gappa sends it into the WhatsApp chat in the other language.\n"
                        + "4. Want to change it? Tap the notification to edit before sending.",
                "1. गप्पाच्या सूचनेवर \"" + r + "\" दाबा आणि तुमच्या भाषेत उत्तर लिहा, किंवा \"🎤 बोलून उत्तर द्या\" दाबून बोला.\n"
                        + "2. गप्पा त्याचे भाषांतर करते आणि \"याचा अर्थ: …\" दाखवते: तुमचे उत्तर तुमच्या भाषेत परत, म्हणजे अर्थ तपासता येतो.\n"
                        + "3. बरोबर असेल तर \"पाठवा\" दाबा. गप्पा ते दुसऱ्या भाषेत WhatsApp चॅटमध्ये पाठवते.\n"
                        + "4. बदलायचे आहे? पाठवण्याआधी बदलण्यासाठी सूचना दाबा."), 17, false, TEXT);
        nextRow(true);
    }

    private void tourHistory() {
        header(t("How to use Gappa: History", "गप्पा कसे वापरायचे: इतिहास"));
        text(t("Missed a notification? Open Gappa, tap History at the bottom. The WhatsApp tab has every translated message, with a Reply button for each chat.\n\n"
                        + "Something translated wrong? Press and hold that line, tap \"Correct this\" and type how it should read. Your corrections are used to teach the translator.\n\n"
                        + "This tour is always in ⋮ › How to use Gappa.",
                "सूचना चुकली? गप्पा उघडा, खाली \"इतिहास\" दाबा. WhatsApp टॅबमध्ये भाषांतर झालेले सर्व संदेश आहेत, प्रत्येक चॅटसाठी उत्तर बटणासह.\n\n"
                        + "काही चुकीचे भाषांतर झाले? ती ओळ दाबून धरा, \"दुरुस्त करा\" दाबा आणि ते कसे असायला हवे ते लिहा. या दुरुस्त्यांनी भाषांतर शिकवले जाते.\n\n"
                        + "ही माहिती नेहमी ⋮ › गप्पा कसे वापरायचे मध्ये आहे."), 17, false, TEXT);
        nextRow(true);
    }

    // ------------------------------------------------------------------ system screens

    private void open(Intent i) {
        try {
            startActivity(i);
        } catch (Exception e) {
            openAppInfo();
        }
    }

    private void openAppInfo() {
        try {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
        } catch (Exception ignored) {
        }
    }

    private void openListenerSettings() {
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                // straight to Gappa's own switch where the phone supports it
                Intent i = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                        .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                                new android.content.ComponentName(this, WhatsAppNotificationService.class).flattenToString());
                if (i.resolveActivity(getPackageManager()) != null) {
                    startActivity(i);
                    return;
                }
            }
            startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != PICK_PACK || resultCode != RESULT_OK || data == null || data.getData() == null) return;
        final Uri uri = data.getData();
        final Context app = getApplicationContext();
        ModelDownload.Phase ph = ModelDownload.state().phase;
        if (ModelDownload.running() && (ph == ModelDownload.Phase.CHECKING || ph == ModelDownload.Phase.UNPACKING)) {
            // mr109 (review): the download is already installing; two installs at once could mix the files
            android.widget.Toast.makeText(this, t("The download is already being installed. Please wait for it to finish.",
                    "डाउनलोड आधीच इन्स्टॉल होत आहे. ते पूर्ण होईपर्यंत थांबा."), android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        if (ModelDownload.running()) ModelDownload.stop();   // mr106: the file replaces the stuck download
        importing = true;
        importResult = "";
        render();
        new Thread(() -> {
            String result;
            try {
                result = ModelStore.importPack(app, uri, msg -> main.post(() -> {
                    importResult = msg;
                    render();
                }));
            } catch (Exception e) {
                result = "✗ " + e.getMessage();
            }
            final String r = result;
            main.post(() -> {
                importing = false;
                importResult = r;
                render();
            });
        }, "PackImport").start();
    }
}

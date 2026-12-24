/*
 * Gappa mr112: the shared look. One palette (teal = English, marigold = मराठी), one set of text sizes, one kind of
 * button, tag and icon button, so every screen reads the same. Also the "Text size" setting (owner 12-18: the app
 * must be friendly to people who need larger text): Normal / Large / Extra large on top of Android's own font size,
 * capped at 2x together, applied to every screen through the activity's base context.
 * Licensed under the Apache License, Version 2.0.
 */
package nie.translator.rtranslator.tools;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Resources;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.preference.PreferenceManager;

import nie.translator.rtranslator.family.MyLanguage;

public final class Ui {
    public static final int TEAL = 0xFF10605F, TEAL_DARK = 0xFF0B4544, TEAL_TINT = 0xFFDDEDEA;
    public static final int MARI = 0xFFF6A235, MARI_TINT = 0xFFFDEBCB;
    public static final int GROUND = 0xFFF6F3EE, INK = 0xFF1C2524, MUTED = 0xFF46514F, LINE = 0xFFE4DFD6;
    public static final int WHITE = 0xFFFFFFFF, RED = 0xFFB3261E, TAG_BG = 0xFFECEAE5;

    /** Text sizes in sp. Message text is never under 18. */
    public static final float TITLE = 24, MESSAGE = 18, BODY = 16, SMALL = 14;

    public static final String PREF_TEXT = "textSize";
    public static final String NORMAL = "normal", LARGE = "large", XLARGE = "xlarge";
    public static final float MAX_SCALE = 2.0f;

    private Ui() {
    }

    // ---------------------------------------------------------------------------------------------- text size

    public static String textSize(Context c) {
        try {
            return PreferenceManager.getDefaultSharedPreferences(c).getString(PREF_TEXT, NORMAL);
        } catch (Throwable t) {
            return NORMAL;
        }
    }

    public static void setTextSize(Context c, String size) {
        PreferenceManager.getDefaultSharedPreferences(c).edit().putString(PREF_TEXT, size).apply();
    }

    public static float factor(String size) {
        return XLARGE.equals(size) ? 1.5f : LARGE.equals(size) ? 1.25f : 1f;
    }

    /** Android's font size times ours, at most 2x. */
    public static float combined(float system, String size) {
        float s = (system <= 0 ? 1f : system) * factor(size);
        return Math.min(MAX_SCALE, Math.max(system <= 0 ? 1f : Math.min(system, MAX_SCALE), s));
    }

    /** The font scale every Gappa screen should use right now (from the phone's own setting, never from a wrapped context). */
    public static float fontScale(Context c) {
        float system = 1f;
        try {
            system = Resources.getSystem().getConfiguration().fontScale;
        } catch (Throwable ignored) {
        }
        return combined(system, textSize(c));
    }

    /** Screens call this in onResume: true when the text size (or My language, mr126) changed since the screen was built (then recreate()). */
    private static final java.util.Map<String, String> staleTried = new java.util.HashMap<>();

    /** True once per screen and size: a screen that still doesn't match after its redraw is left alone (no redraw loop). */
    public static boolean stale(Activity a) {
        float want = fontScale(a);
        android.content.res.Configuration c = a.getResources().getConfiguration();
        java.util.Locale now = android.os.Build.VERSION.SDK_INT >= 24 ? c.getLocales().get(0) : c.locale;
        String lang = MyLanguage.get(a);
        if (Math.abs(c.fontScale - want) <= 0.01f && now != null && lang.equals(now.getLanguage())) return false;
        String k = a.getClass().getName(), target = String.format(java.util.Locale.US, "%.2f %s", want, lang);
        if (target.equals(staleTried.get(k))) return false;
        staleTried.put(k, target);
        return true;
    }

    // ---------------------------------------------------------------------------------------------- pieces

    /**
     * mr121 (the read-aloud switch was hard to see): a switch that reads clearly on a white
     * panel. On = Gappa teal thumb on a mid-teal track; off = dark grey thumb on a grey track (the old off state was
     * white on near-white). Slightly larger, too.
     */
    public static void styleSwitch(android.widget.Switch sw) {
        int[][] st = {{android.R.attr.state_checked}, {}};
        sw.setThumbTintList(new android.content.res.ColorStateList(st, new int[]{TEAL, 0xFF5F6B69}));
        sw.setTrackTintList(new android.content.res.ColorStateList(st, new int[]{0xFF5FA8A4, 0xFFB8B2A8}));
        sw.setTrackTintMode(android.graphics.PorterDuff.Mode.SRC_IN);
        sw.setScaleX(1.25f);
        sw.setScaleY(1.25f);
    }

    public static int dp(Context c, float v) {
        return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f);
    }

    public static GradientDrawable round(Context c, int color, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    public static GradientDrawable round(Context c, int color, float radiusDp, int stroke) {
        GradientDrawable g = round(c, color, radiusDp);
        g.setStroke(Math.max(1, dp(c, 1)), stroke);
        return g;
    }

    public static android.graphics.drawable.Drawable pressable(Context c, GradientDrawable shape) {
        return new RippleDrawable(ColorStateList.valueOf(0x33000000), shape, shape);
    }

    /**
     * mr112 (test phone test at Android's largest font): for the few places that must stay compact (a bar, a tab
     * label), a text size that grows with the font setting only up to cap times.
     */
    public static void capped(TextView t, float sp, float cap) {
        android.util.DisplayMetrics m = t.getResources().getDisplayMetrics();
        float scale = t.getResources().getConfiguration().fontScale;
        t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, sp * m.density * Math.min(scale <= 0 ? 1f : scale, cap));
    }

    /** mr114: TalkBack (or another spoken-feedback service) is on. */
    public static boolean talkBackOn(Context c) {
        android.view.accessibility.AccessibilityManager am = (android.view.accessibility.AccessibilityManager) c.getSystemService(Context.ACCESSIBILITY_SERVICE);
        return am != null && am.isEnabled() && am.isTouchExplorationEnabled();
    }

    public static TextView text(Context c, CharSequence s, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setLineSpacing(0, 1.15f);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    /** A filled, rounded button, at least 48 dp tall; the label wraps instead of being cut. */
    public static TextView pill(Context c, CharSequence label, int bg, int fg) {
        TextView t = text(c, label, BODY, fg, true);
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(dp(c, 48));
        t.setMinWidth(dp(c, 48));
        t.setPadding(dp(c, 18), dp(c, 10), dp(c, 18), dp(c, 10));
        t.setBackground(pressable(c, round(c, bg, 24)));
        t.setClickable(true);
        t.setFocusable(true);
        return t;
    }

    /** An outlined button on a white ground. */
    public static TextView outline(Context c, CharSequence label, int fg) {
        TextView t = pill(c, label, WHITE, fg);
        t.setBackground(pressable(c, round(c, WHITE, 24, LINE)));
        return t;
    }

    /** A line icon in a 48 dp touch target. */
    public static ImageView icon(Context c, int drawable, int tint, CharSequence description) {
        ImageView v = new ImageView(c);
        v.setImageResource(drawable);
        v.setImageTintList(ColorStateList.valueOf(tint));
        int p = dp(c, 12);
        v.setPadding(p, p, p, p);
        v.setMinimumWidth(dp(c, 48));
        v.setMinimumHeight(dp(c, 48));
        GradientDrawable mask = round(c, 0xFFFFFFFF, 24);
        v.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33000000), null, mask));
        v.setContentDescription(description);
        v.setClickable(true);
        v.setFocusable(true);
        return v;
    }

    public static LinearLayout.LayoutParams iconSize(Context c) {
        return new LinearLayout.LayoutParams(dp(c, 48), dp(c, 48));
    }

    /** The small neutral label that says what produced the text shown: Claude or the phone's offline translator. */
    public static TextView tag(Context c, boolean claude) {
        TextView t = text(c, claude ? "Claude" : MyLanguage.pick(c, "Offline", "ऑफलाइन"), 13, MUTED, false);
        t.setPadding(dp(c, 8), dp(c, 2), dp(c, 8), dp(c, 2));
        t.setBackground(round(c, TAG_BG, 8));
        return t;
    }

    public static LinearLayout column(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    public static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    public static LinearLayout.LayoutParams wide() {
        return new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    }

    public static LinearLayout.LayoutParams wide(Context c, int topDp) {
        LinearLayout.LayoutParams p = wide();
        p.topMargin = dp(c, topDp);
        return p;
    }

    public static LinearLayout.LayoutParams wrap() {
        return new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    }

    public static LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
    }

    /**
     * The two-way switch मराठी | EN: marigold with dark text for Marathi, teal with white text for English.
     * Stacks its halves side by side with equal weight, so it stays readable at the largest text.
     */
    public static final class LangSwitch {
        public final LinearLayout view;
        private final TextView mr, en;
        private boolean marathi, enabled = true;
        private Runnable changed;

        public LangSwitch(Context c, boolean marathi) {
            view = row(c);
            view.setBackground(round(c, WHITE, 24, LINE));
            int p = dp(c, 3);
            view.setPadding(p, p, p, p);
            mr = half(c, "मराठी");
            en = half(c, "EN");
            mr.setContentDescription("मराठी");
            en.setContentDescription("English");
            view.addView(mr, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT));
            view.addView(en, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT));
            mr.setOnClickListener(v -> pick(true));
            en.setOnClickListener(v -> pick(false));
            this.marathi = marathi;
            paint();
        }

        private static TextView half(Context c, String s) {
            TextView t = text(c, s, BODY, INK, true);
            t.setGravity(Gravity.CENTER);
            t.setMinHeight(dp(c, 42));
            t.setMinWidth(dp(c, 48));
            t.setPadding(dp(c, 12), dp(c, 6), dp(c, 12), dp(c, 6));
            return t;
        }

        private void pick(boolean m) {
            if (!enabled || m == marathi) return;
            marathi = m;
            paint();
            if (changed != null) changed.run();
        }

        private void paint() {
            Context c = view.getContext();
            mr.setBackground(marathi ? round(c, MARI, 21) : null);
            mr.setTextColor(marathi ? INK : MUTED);
            en.setBackground(marathi ? null : round(c, TEAL, 21));
            en.setTextColor(marathi ? MUTED : WHITE);
            mr.setSelected(marathi);
            en.setSelected(!marathi);
        }

        public boolean marathi() {
            return marathi;
        }

        public void set(boolean m) {
            marathi = m;
            paint();
        }

        /** Locked while recording: the language can't change under a recording. */
        public void setEnabled(boolean on) {
            enabled = on;
            view.setAlpha(on ? 1f : 0.5f);
        }

        public void onChange(Runnable r) {
            changed = r;
        }
    }

    /** m:ss for the recording timers. */
    public static String clock(long ms) {
        long s = Math.max(0, ms / 1000);
        return (s / 60) + ":" + (s % 60 < 10 ? "0" : "") + (s % 60);
    }
}

package nie.translator.rtranslator.tools;

import android.app.Activity;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

import nie.translator.rtranslator.family.MyLanguage;

/**
 * Build 10 (stock menus were hard to read and looked out of place): Gappa's own
 * menu panel, used by the main ⋯ menu and the call options. Rises from the bottom: warm ground, white cards like
 * the chat list, large dark text with a short line under it, and a teal On/Off switch for each setting.
 */
public final class Panel {
    private Panel() {
    }

    private static int dp(Activity a, float v) {
        return Ui.dp(a, v);
    }

    public static final class Opt {
        final String label, sub;
        final Boolean on;   // null: an action, not a setting
        final Runnable run;

        String[] choices;   // mr122: pick one of these (the current one filled), instead of a switch
        int chosen;
        java.util.function.IntConsumer pick;

        public Opt(String label, String sub, Boolean on, Runnable run) {
            this.label = label;
            this.sub = sub;
            this.on = on;
            this.run = run;
        }

        /**
         * mr122 (a tester tapped a row that flipped its value just to check it, and was switched to the other
         * language for the rest of the call): one button per choice, the current one
         * filled; tapping the current one changes nothing.
         */
        public static Opt choice(String label, String sub, String[] choices, int chosen, java.util.function.IntConsumer pick) {
            Opt o = new Opt(label, sub, null, null);
            o.choices = choices;
            o.chosen = chosen;
            o.pick = pick;
            return o;
        }
    }

    public static android.app.Dialog show(final Activity a, String title, java.util.List<Opt> opts, final Runnable after) {
        final android.app.Dialog d = new android.app.Dialog(a);
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        LinearLayout col = Ui.column(a);
        col.setPadding(dp(a, 16), dp(a, 18), dp(a, 16), dp(a, 20));
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(Ui.GROUND);
        float r = dp(a, 24);
        bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        col.setBackground(bg);
        // mr122 (owner 12-20; in landscape the sheet filled the screen and Close was
        // scrolled out of sight): a ✕ always at the top, and the sheet never covers the whole screen
        LinearLayout top = Ui.row(a);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView head = Ui.text(a, title == null ? "" : title, Ui.TITLE, Ui.INK, true);
        head.setPadding(dp(a, 4), 0, dp(a, 4), 0);
        top.addView(head, Ui.weight());
        TextView x = Ui.outline(a, "✕", Ui.INK);
        x.setContentDescription(MyLanguage.pick(a, "Close", "बंद करा"));
        x.setOnClickListener(v -> d.dismiss());
        top.addView(x, Ui.wrap());
        col.addView(top, Ui.wide());
        for (final Opt o : opts) {
            if (o.choices != null) {
                LinearLayout card = Ui.column(a);
                card.setPadding(dp(a, 16), dp(a, 12), dp(a, 12), dp(a, 12));
                card.setBackground(Ui.round(a, Ui.WHITE, 16, Ui.LINE));
                card.addView(Ui.text(a, o.label, Ui.MESSAGE, Ui.INK, true), Ui.wide());
                if (o.sub != null && !o.sub.isEmpty()) card.addView(Ui.text(a, o.sub, Ui.SMALL, Ui.MUTED, false), Ui.wide(a, 2));
                LinearLayout row = Ui.row(a);
                for (int i = 0; i < o.choices.length; i++) {
                    final int which = i;
                    boolean cur = i == o.chosen;
                    TextView b = cur ? Ui.pill(a, "✓ " + o.choices[i], Ui.TEAL, Ui.WHITE) : Ui.outline(a, o.choices[i], Ui.TEAL);
                    b.setContentDescription(o.choices[i] + (cur ? ", " + MyLanguage.pick(a, "selected", "निवडलेले") : ""));
                    b.setOnClickListener(v -> {
                        d.dismiss();
                        if (which != o.chosen) o.pick.accept(which);
                        if (after != null) after.run();
                    });
                    LinearLayout.LayoutParams bp = Ui.weight();
                    if (i > 0) bp.leftMargin = dp(a, 8);
                    row.addView(b, bp);
                }
                card.addView(row, Ui.wide(a, 10));
                col.addView(card, Ui.wide(a, 8));
                continue;
            }
            LinearLayout card = Ui.row(a);
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setMinimumHeight(dp(a, 64));
            card.setPadding(dp(a, 16), dp(a, 12), dp(a, 12), dp(a, 12));
            card.setBackground(Ui.pressable(a, Ui.round(a, Ui.WHITE, 16, Ui.LINE)));
            card.setClickable(true);
            LinearLayout words = Ui.column(a);
            words.addView(Ui.text(a, o.label, Ui.MESSAGE, Ui.INK, true), Ui.wide());
            if (o.sub != null && !o.sub.isEmpty()) words.addView(Ui.text(a, o.sub, Ui.SMALL, Ui.MUTED, false), Ui.wide(a, 2));
            card.addView(words, Ui.weight());
            if (o.on != null) {
                android.widget.Switch sw = new android.widget.Switch(a);
                sw.setChecked(o.on);
                sw.setClickable(false);   // the whole card is the button
                sw.setFocusable(false);
                Ui.styleSwitch(sw);
                LinearLayout.LayoutParams swp = Ui.wrap();
                swp.leftMargin = dp(a, 8);
                card.addView(sw, swp);
                card.setContentDescription(o.label + ", " + (o.on ? MyLanguage.pick(a, "on", "चालू") : MyLanguage.pick(a, "off", "बंद")));
            }
            card.setOnClickListener(v -> {
                d.dismiss();
                o.run.run();
                if (after != null) after.run();
            });
            col.addView(card, Ui.wide(a, 8));
        }
        TextView close = Ui.outline(a, MyLanguage.pick(a, "Close", "बंद करा"), Ui.TEAL);
        close.setOnClickListener(v -> d.dismiss());
        col.addView(close, Ui.wide(a, 14));
        final int maxH = (int) (a.getResources().getDisplayMetrics().heightPixels * 0.85f);
        android.widget.ScrollView sv = new android.widget.ScrollView(a) {
            @Override
            protected void onMeasure(int w, int h) {
                super.onMeasure(w, MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST));
            }
        };
        sv.addView(col);
        d.setContentView(sv);
        android.view.Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0));
            w.setLayout(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
            w.setGravity(Gravity.BOTTOM);
        }
        d.setCanceledOnTouchOutside(true);   // the dimmed strip above the sheet closes it
        d.show();
        return d;
    }

    /** A plain pick-one list in the same panel (replaces AlertDialog.setItems). onDismiss may be null. */
    public static android.app.Dialog list(Activity a, String title, String[] items, java.util.function.IntConsumer pick, Runnable onDismiss) {
        java.util.List<Opt> o = new java.util.ArrayList<>();
        for (int i = 0; i < items.length; i++) {
            final int w = i;
            o.add(new Opt(items[i], null, null, () -> pick.accept(w)));
        }
        android.app.Dialog d = show(a, title, o, null);
        if (onDismiss != null) d.setOnDismissListener(x -> onDismiss.run());
        return d;
    }
}

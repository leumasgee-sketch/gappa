/*
 * RTranslator Marathi (mr19): draws the culture layer under a message bubble: romanised Marathi,
 * cultural notes (i), warnings (!) in English and Marathi, and tappable options.
 *
 * Licensed under the Apache License, Version 2.0.
 */

package nie.translator.rtranslator.tools.gui.messages;

import nie.translator.rtranslator.tools.Ui;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.util.TypedValue;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import nie.translator.rtranslator.culture.Annotation;

public final class CultureViews {
    /** What the fragment does when the user taps an option or long-presses a message. */
    public interface Listener {
        void onOption(GuiMessage message, Annotation.Option option);

        void onLongPress(GuiMessage message);

        /** mr72: ▶ Play (slow = false) or 🐢 Slow under a finished translation. */
        default void onPlay(GuiMessage message, boolean slow) {
        }

        /** mr112: ✕ on a translation: off the Translate screen (History is not touched). */
        default void onDelete(GuiMessage message) {
        }
    }

    private CultureViews() {
    }

    /** Text with a smaller grey romanised line under it. */
    static CharSequence withRoman(CharSequence text, String roman) {
        if (roman == null || roman.isEmpty() || text == null) return text;
        SpannableStringBuilder b = new SpannableStringBuilder(text);
        int start = b.length();
        b.append('\n').append(roman);
        b.setSpan(new RelativeSizeSpan(0.8f), start, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        b.setSpan(new ForegroundColorSpan(Ui.MUTED), start, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        b.setSpan(new StyleSpan(Typeface.ITALIC), start, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return b;
    }

    static void bind(final GuiMessage message, final TextView original, final TextView translation, final LinearLayout extras, final View card, final Listener listener) {
        Message m = message.getMessage();
        Annotation a = Annotation.fromJson(m.getAnnotation());
        // the original is always shown: the speaker checks what was heard
        if (original != null) {
            original.setVisibility(m.getTextToTranslate() == null || m.getTextToTranslate().isEmpty() ? View.GONE : View.VISIBLE);
            original.setText(withRoman(nie.translator.rtranslator.tools.Unsure.mark(m.getTextToTranslate()), a.romanSource));   // mr123: words the phone wasn't sure of
            original.setTextIsSelectable(false);
            original.setTextColor(Ui.MUTED);
            original.setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.BODY);
        }
        if (translation != null) {
            translation.setText(withRoman(m.getText(), a.romanTarget));
            translation.setTextIsSelectable(false);
            translation.setTextColor(Ui.INK);
            translation.setTextSize(TypedValue.COMPLEX_UNIT_SP, 21);
        }
        // mr112: marigold = from मराठी, teal = from English; a header with the direction, what translated it, and ✕
        final boolean fromMarathi = nie.translator.rtranslator.culture.Romanizer.hasDevanagari(m.getTextToTranslate() == null ? "" : m.getTextToTranslate());
        if (card != null) card.setBackgroundTintList(android.content.res.ColorStateList.valueOf(fromMarathi ? Ui.MARI_TINT : Ui.TEAL_TINT));
        if (extras != null && extras.getParent() instanceof LinearLayout) {
            LinearLayout inner = (LinearLayout) extras.getParent();
            Context hc = inner.getContext();
            LinearLayout head = inner.findViewWithTag("g_head");
            if (head == null) {
                head = Ui.row(hc);
                head.setTag("g_head");
                head.setPadding(dp(hc, 16), dp(hc, 2), dp(hc, 2), 0);
                inner.addView(head, 0, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            }
            head.removeAllViews();
            TextView dir = Ui.text(hc, fromMarathi ? "मराठी → English" : "English → मराठी", Ui.SMALL, Ui.TEAL_DARK, true);
            dir.setSingleLine(true);
            dir.setEllipsize(android.text.TextUtils.TruncateAt.END);
            head.addView(dir, Ui.weight());
            boolean hasText = m.getText() != null && !m.getText().trim().isEmpty();
            if (message.isFinal() && hasText && !nie.translator.rtranslator.culture.Annotation.PENDING.equals(a.engine)) {   // mr122: no tag while translating
                LinearLayout.LayoutParams tp = Ui.wrap();
                tp.leftMargin = dp(hc, 8);
                head.addView(Ui.tag(hc, "claude".equals(a.engine)), tp);
            }
            android.widget.ImageView x = Ui.icon(hc, nie.translator.rtranslator.R.drawable.ic_g_close, Ui.INK,
                    nie.translator.rtranslator.family.MyLanguage.pick(hc, "Remove this translation", "हे भाषांतर काढा"));
            x.setOnClickListener(v -> {
                if (listener != null) listener.onDelete(message);
            });
            head.addView(x, Ui.iconSize(hc));
        }
        if (card != null) {
            card.setOnLongClickListener(v -> {
                if (listener != null) listener.onLongPress(message);
                return true;
            });
        }
        if (extras == null) return;
        extras.removeAllViews();
        Context c = extras.getContext();
        // mr72 (owner request): ▶ Play and 🐢 Slow on every finished translation
        // mr112: not while Hide is on (nothing is read aloud then)
        if (message.isFinal() && m.getText() != null && !m.getText().trim().isEmpty() && !nie.translator.rtranslator.family.Hide.on()) {
            // mr113: a flow row, so a short card never squeezes "Slowly" into an empty pill; it drops to a second line instead
            FlowRow row = new FlowRow(c);
            row.addView(chip(c, nie.translator.rtranslator.family.MyLanguage.pick(c, "Listen", "ऐका"), v -> {
                if (listener != null) listener.onPlay(message, false);
            }));
            row.addView(chip(c, nie.translator.rtranslator.family.MyLanguage.pick(c, "Slowly", "हळू"), v -> {
                if (listener != null) listener.onPlay(message, true);
            }));
            extras.addView(row, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        }
        // mr122 (the owner): Claude's notes stay in view, under the translation
        for (String n : a.claudeNotes) extras.addView(line(c, "💬 " + n, "#0D47A1"));
        // mr26: warnings stay in view; notes, scores, references and options go behind one "Details" tap
        for (int i = 0; i < a.warnings.size(); i++) {
            String w = a.warnings.get(i);
            String wm = i < a.warningsMarathi.size() ? a.warningsMarathi.get(i) : "";
            extras.addView(line(c, w + (wm.isEmpty() ? "" : "\n" + wm), "#8A4B00"));
        }
        int hidden = a.notes.size() + a.notesMarathi.size() + (message.isFinal() ? a.options.size() : 0);
        if (hidden > 0) {
            final boolean open = EXPANDED.contains(message.getMessageID());
            TextView toggle = line(c, nie.translator.rtranslator.family.MyLanguage.pick(c, "Details", "तपशील") + (open ? " ▴" : " ▾"), "#0D47A1");
            toggle.setOnClickListener(v -> {
                if (!EXPANDED.remove(message.getMessageID())) EXPANDED.add(message.getMessageID());
                bind(message, original, translation, extras, card, listener);
            });
            extras.addView(toggle);
            if (open) addDetails(c, a, message, extras, listener);
        }
        extras.setVisibility(extras.getChildCount() > 0 ? View.VISIBLE : View.GONE);
    }

    /** Message ids whose details are open (this app session). */
    private static final java.util.Set<Long> EXPANDED = java.util.Collections.synchronizedSet(new java.util.HashSet<Long>());

    private static void addDetails(Context c, Annotation a, final GuiMessage message, LinearLayout extras, final Listener listener) {
        for (String n : a.notes) extras.addView(line(c, "ⓘ " + n, "#455A64"));
        for (String n : a.notesMarathi) extras.addView(line(c, "ⓘ " + n, "#455A64"));
        if (!a.options.isEmpty() && message.isFinal()) {
            HorizontalScrollView scroll = new HorizontalScrollView(c);
            scroll.setHorizontalScrollBarEnabled(false);
            LinearLayout row = new LinearLayout(c);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (final Annotation.Option o : a.options) {
                TextView b = new TextView(c);
                b.setText(o.label);
                b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
                b.setTextColor(Ui.TEAL_DARK);
                int p = dp(c, 10);
                b.setPadding(p + 4, p, p + 4, p);
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(Ui.WHITE);
                bg.setCornerRadius(dp(c, 20));
                bg.setStroke(dp(c, 1), Ui.LINE);
                b.setBackground(bg);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                lp.setMarginEnd(dp(c, 6));
                lp.topMargin = dp(c, 4);
                b.setLayoutParams(lp);
                b.setOnClickListener(v -> {
                    if (listener != null) listener.onOption(message, o);
                });
                row.addView(b);
            }
            scroll.addView(row);
            extras.addView(scroll);
        }
    }

    private static TextView chip(Context c, String label, View.OnClickListener click) {
        TextView b = Ui.outline(c, label, Ui.TEAL_DARK);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.BODY);
        android.graphics.drawable.Drawable d = c.getDrawable(nie.translator.rtranslator.R.drawable.ic_g_listen).mutate();
        d.setTint(Ui.TEAL_DARK);
        d.setBounds(0, 0, dp(c, 20), dp(c, 20));
        b.setCompoundDrawables(d, null, null, null);
        b.setCompoundDrawablePadding(dp(c, 6));
        b.setSingleLine(true);
        android.view.ViewGroup.MarginLayoutParams lp = new android.view.ViewGroup.MarginLayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMarginEnd(dp(c, 8));
        lp.topMargin = dp(c, 4);
        b.setLayoutParams(lp);
        b.setOnClickListener(click);
        return b;
    }

    private static TextView line(Context c, String text, String color) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.SMALL);
        t.setTextColor("#0D47A1".equals(color) ? Ui.TEAL_DARK : "#455A64".equals(color) ? Ui.MUTED : Color.parseColor(color));
        t.setPadding(0, dp(c, 4), 0, dp(c, 4));
        if ("#0D47A1".equals(color)) t.setMinHeight(dp(c, 40));
        return t;
    }

    static int dp(Context c, int v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }
}

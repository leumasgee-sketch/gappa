package nie.translator.rtranslator.voice_translation._walkie_talkie_mode._walkie_talkie;

import android.content.Context;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.constraintlayout.widget.ConstraintLayout;

import nie.translator.rtranslator.R;
import nie.translator.rtranslator.culture.CultureStore;
import nie.translator.rtranslator.culture.Romanizer;
import nie.translator.rtranslator.family.MyLanguage;
import nie.translator.rtranslator.tools.Ui;
import nie.translator.rtranslator.tools.gui.messages.GuiMessage;

/**
 * mr19: face-to-face view. The phone lies flat between two people: the far half is turned upside down for the other
 * person, the near half is for the phone's owner, with Close. Covers the normal Translate screen.
 * mr112: the owner's language is the near half (a Marathi owner gets Marathi at the bottom, English upside down on
 * top); marigold = मराठी, teal = English; the bottom bar is hidden while it is open; a bigger Close; a timer on the
 * speak button while it listens.
 */
public class FaceToFace {
    public interface Callbacks {
        void onMarathiMic(boolean start);

        void onEnglishMic(boolean start);

        void onClose();
    }

    private final ConstraintLayout root;
    private final Callbacks callbacks;
    private final LinearLayout overlay;
    private final TextView marathiText, marathiSmall, englishText, englishSmall;
    private final TextView marathiMic, englishMic;
    private final TextView ownerNotes;   // mr122: Claude's notes, on the owner's half
    private boolean marathiOn, englishOn;
    private long startedAt;
    private View navBar;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!marathiOn && !englishOn) return;
            String clock = Ui.clock(SystemClock.elapsedRealtime() - startedAt);
            if (marathiOn) marathiMic.setText("थांबा  " + clock);
            if (englishOn) englishMic.setText("Stop  " + clock);
            main.postDelayed(this, 500);
        }
    };

    public FaceToFace(ConstraintLayout root, Callbacks callbacks) {
        this.root = root;
        this.callbacks = callbacks;
        Context c = root.getContext();
        boolean ownerMarathi = MyLanguage.isMarathi(c);
        overlay = new LinearLayout(c);
        overlay.setOrientation(LinearLayout.VERTICAL);
        overlay.setBackgroundColor(Ui.GROUND);
        overlay.setClickable(true);   // block touches to the screen below

        marathiText = bigText(c);
        marathiSmall = smallText(c);
        marathiMic = micButton(c);
        englishText = bigText(c);
        englishSmall = smallText(c);
        englishMic = micButton(c);
        ownerNotes = smallText(c);
        ownerNotes.setTextColor(0xFF0D47A1);
        ownerNotes.setVisibility(View.GONE);
        paint(marathiMic, true, false);
        paint(englishMic, false, false);

        ImageView close = Ui.icon(c, R.drawable.ic_g_close, Ui.INK, MyLanguage.pick(c, "Close face to face", "समोरासमोर बंद करा"));
        close.setBackground(Ui.round(c, Ui.WHITE, 24, Ui.LINE));
        close.setPadding(dp(c, 18), dp(c, 18), dp(c, 18), dp(c, 18));
        close.setOnClickListener(v -> close());

        LinearLayout marathiHalf = half(c, Ui.MARI_TINT, marathiText, marathiSmall, ownerMarathi ? ownerNotes : null, marathiMic, ownerMarathi ? close : null);
        LinearLayout englishHalf = half(c, Ui.TEAL_TINT, englishText, englishSmall, ownerMarathi ? null : ownerNotes, englishMic, ownerMarathi ? null : close);
        LinearLayout far = ownerMarathi ? englishHalf : marathiHalf, near = ownerMarathi ? marathiHalf : englishHalf;
        far.setRotation(180f);

        overlay.addView(far, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        View line = new View(c);
        line.setBackgroundColor(Ui.TEAL_DARK);
        overlay.addView(line, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(c, 3)));
        overlay.addView(near, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        marathiMic.setOnClickListener(v -> {
            if (englishOn) setEnglish(false, true);
            setMarathi(!marathiOn, true);
        });
        englishMic.setOnClickListener(v -> {
            if (marathiOn) setMarathi(false, true);
            setEnglish(!englishOn, true);
        });
        marathiText.setText("नमस्कार! बोलण्यासाठी मराठी बटण दाबा.");
        englishText.setText("Tap English to speak. The other person reads the other half.");

        ConstraintLayout.LayoutParams lp = new ConstraintLayout.LayoutParams(0, 0);
        lp.topToTop = ConstraintLayout.LayoutParams.PARENT_ID;
        lp.bottomToBottom = ConstraintLayout.LayoutParams.PARENT_ID;
        lp.startToStart = ConstraintLayout.LayoutParams.PARENT_ID;
        lp.endToEnd = ConstraintLayout.LayoutParams.PARENT_ID;
        overlay.setElevation(dp(c, 24));
        root.addView(overlay, lp);
        // mr112: the Chats / Translate / History bar would sit under the near half: hidden until Close
        try {
            navBar = root.getRootView().findViewWithTag(nie.translator.rtranslator.tools.NavBar.TAG);
            if (navBar != null) navBar.setVisibility(View.GONE);
        } catch (Throwable ignored) {
        }
    }

    /** Shows the latest finished message: each language in its own half. */
    public void show(GuiMessage message) {
        if (message == null || message.getMessage() == null) return;
        String original = message.getMessage().getTextToTranslate() == null ? "" : message.getMessage().getTextToTranslate();
        String translation = message.getMessage().getText() == null ? "" : message.getMessage().getText();
        boolean originalMarathi = Romanizer.hasDevanagari(original);
        String marathi = originalMarathi ? original : translation;
        String english = originalMarathi ? translation : original;
        marathiText.setText(marathi);
        englishText.setText(english);
        boolean roman = false;
        try {
            roman = CultureStore.get(root.getContext()).showRomanised();
        } catch (Exception ignored) {
        }
        // each side also sees, small, what the other side said in its own words
        marathiSmall.setText(english);
        // the English speaker can read the Marathi aloud from the romanised line
        englishSmall.setText(roman && !marathi.isEmpty() ? Romanizer.romanize(marathi) : "");
        englishSmall.setVisibility(roman ? View.VISIBLE : View.GONE);
        // mr122 (the owner): Claude's notes for the phone's owner
        nie.translator.rtranslator.culture.Annotation a = nie.translator.rtranslator.culture.Annotation.fromJson(message.getMessage().getAnnotation());
        StringBuilder nb = new StringBuilder();
        if (a != null) for (String n : a.claudeNotes) nb.append(nb.length() > 0 ? "\n" : "").append("💬 ").append(n);
        ownerNotes.setText(nb);
        ownerNotes.setVisibility(nb.length() > 0 ? View.VISIBLE : View.GONE);
        // recognition has ended for this utterance
        setMarathi(false, false);
        setEnglish(false, false);
    }

    public void close() {
        if (marathiOn) setMarathi(false, true);
        if (englishOn) setEnglish(false, true);
        main.removeCallbacks(tick);
        root.removeView(overlay);
        if (navBar != null) navBar.setVisibility(View.VISIBLE);
        callbacks.onClose();
    }

    private void setMarathi(boolean on, boolean notify) {
        marathiOn = on;
        paint(marathiMic, true, on);
        timer(on);
        if (notify) callbacks.onMarathiMic(on);
    }

    private void setEnglish(boolean on, boolean notify) {
        englishOn = on;
        paint(englishMic, false, on);
        timer(on);
        if (notify) callbacks.onEnglishMic(on);
    }

    private void timer(boolean on) {
        main.removeCallbacks(tick);
        if (on) startedAt = SystemClock.elapsedRealtime();
        if (marathiOn || englishOn) main.post(tick);
    }

    /** Marigold with dark text = मराठी, teal with white text = English; red with a timer while listening. */
    private static void paint(TextView b, boolean marathi, boolean on) {
        Context c = b.getContext();
        int bg = on ? Ui.RED : marathi ? Ui.MARI : Ui.TEAL, fg = on || !marathi ? Ui.WHITE : Ui.INK;
        b.setBackground(Ui.round(c, bg, 28));
        b.setTextColor(fg);
        if (!on) b.setText(marathi ? "मराठी" : "English");
        android.graphics.drawable.Drawable d = c.getDrawable(on ? R.drawable.ic_g_stop : R.drawable.ic_g_mic).mutate();
        d.setTint(fg);
        d.setBounds(0, 0, dp(c, 28), dp(c, 28));
        b.setCompoundDrawables(d, null, null, null);
        b.setContentDescription(on ? (marathi ? "थांबा" : "Stop") : (marathi ? "मराठीत बोला" : "Speak English"));
    }

    private static LinearLayout half(Context c, int color, TextView big, TextView small, TextView notes, TextView mic, View close) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackgroundColor(color);
        int p = dp(c, 16);
        l.setPadding(p, p, p, p);
        ScrollView s = new ScrollView(c);
        LinearLayout t = new LinearLayout(c);
        t.setOrientation(LinearLayout.VERTICAL);
        t.addView(big);
        t.addView(small);
        if (notes != null) t.addView(notes);
        s.addView(t);
        l.addView(s, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        LinearLayout buttons = new LinearLayout(c);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setGravity(Gravity.CENTER_VERTICAL);
        buttons.addView(mic, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (close != null) {
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(dp(c, 72), dp(c, 72));
            cp.leftMargin = dp(c, 12);
            buttons.addView(close, cp);
        }
        l.addView(buttons);
        return l;
    }

    private static TextView bigText(Context c) {
        TextView t = new TextView(c);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30);
        t.setTextColor(Ui.INK);
        t.setLineSpacing(0, 1.15f);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private static TextView smallText(Context c) {
        TextView t = new TextView(c);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        t.setTextColor(Ui.MUTED);
        t.setPadding(0, dp(c, 10), 0, 0);
        return t;
    }

    private static TextView micButton(Context c) {
        TextView b = new TextView(c);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setGravity(Gravity.CENTER_VERTICAL);
        b.setMinHeight(dp(c, 72));
        b.setPadding(dp(c, 24), dp(c, 12), dp(c, 24), dp(c, 12));
        b.setCompoundDrawablePadding(dp(c, 12));
        b.setClickable(true);
        b.setFocusable(true);
        return b;
    }

    private static int dp(Context c, int v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }
}

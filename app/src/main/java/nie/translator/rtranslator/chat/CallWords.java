package nie.translator.rtranslator.chat;

import android.annotation.SuppressLint;
import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import nie.translator.rtranslator.family.MyLanguage;
import nie.translator.rtranslator.tools.Ui;

/**
 * mr131 (owner 12-26: a longer running transcript in large letters, without tapping through history): everything said in this call, both people, each line in the reader's language, newest
 * at the bottom. Dragging back keeps the place; a button shows how many lines came meanwhile. In memory only, like before:
 * it goes when the call ends.
 */
@SuppressLint("ViewConstructor")
final class CallWords extends FrameLayout {
    private static final class Row {
        CallSession.Line line;
        LinearLayout box;
        TextView who, text;
        boolean first;   // the speaker changed here: the name is shown
    }

    private final ScrollView scroll;
    private final LinearLayout col;
    private final TextView fresh, empty;
    private final List<Row> rows = new ArrayList<>();
    private final Consumer<CallSession.Line> onHold;
    private final Runnable onTap;
    private boolean following = true, byHand;
    private int missed;
    private float sp = 24;

    @SuppressLint("ClickableViewAccessibility")
    CallWords(Context c, Runnable onTap, Consumer<CallSession.Line> onHold) {
        super(c);
        this.onTap = onTap;
        this.onHold = onHold;
        scroll = new ScrollView(c);
        scroll.setFillViewport(true);
        scroll.setScrollbarFadingEnabled(false);
        col = Ui.column(c);
        col.setGravity(Gravity.BOTTOM);
        col.setPadding(0, 0, dp(10), dp(4));
        empty = Ui.text(c, MyLanguage.pick(c, "Say a sentence, then pause", "एक वाक्य बोला, मग थांबा"), 20, 0xFFDDE6E4, false);
        col.addView(empty, Ui.wide());
        col.setOnClickListener(v -> onTap.run());
        scroll.addView(col, new LayoutParams(-1, -2));
        addView(scroll, new LayoutParams(-1, -1));
        fresh = Ui.pill(c, "", Ui.WHITE, Ui.TEAL_DARK);
        fresh.setMinHeight(dp(48));
        fresh.setElevation(dp(4));
        fresh.setVisibility(GONE);
        fresh.setOnClickListener(v -> toNewest());
        LayoutParams f = new LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        f.bottomMargin = dp(6);
        addView(fresh, f);
        scroll.setOnTouchListener((v, e) -> {
            byHand = true;   // from here on (also while it coasts) the person decides where the list is
            return false;
        });
        scroll.setOnScrollChangeListener((v, x, y, ox, oy) -> {
            if (!byHand) return;
            following = left() < dp(24);
            if (following) caughtUp();
        });
        // a new line, or the words' part made bigger or smaller: stay at the newest line, or where the person was reading
        OnLayoutChangeListener stay = (v, l, t, r, b, ol, ot, or, ob) -> {
            if (following && (b - t != ob - ot || r - l != or - ol)) scroll.post(this::bottom);
        };
        scroll.addOnLayoutChangeListener(stay);
        col.addOnLayoutChangeListener(stay);
    }

    private int dp(float v) {
        return Ui.dp(getContext(), v);
    }

    /** How far below the visible part the list still goes. */
    private int left() {
        return col.getHeight() - scroll.getHeight() - scroll.getScrollY();
    }

    private void bottom() {
        if (!following) return;
        byHand = false;
        scroll.scrollTo(0, Math.max(0, col.getHeight() - scroll.getHeight()));
    }

    private void caughtUp() {
        missed = 0;
        fresh.setVisibility(GONE);
    }

    private void toNewest() {
        following = true;
        caughtUp();
        byHand = false;
        // mr135: this also stops a list that is still coasting. fling(0) did too, but put the old place back a moment later (030H, 12-26)
        scroll.smoothScrollTo(0, Math.max(0, col.getHeight() - scroll.getHeight()));
        scroll.postDelayed(this::bottom, 400);   // a line that came in meanwhile
    }

    void setSize(float size) {
        if (size == sp) return;
        sp = size;
        for (Row r : rows) r.text.setTextSize(sp);
    }

    /** A new call on the same screen. */
    void clear() {
        for (Row r : rows) col.removeView(r.box);
        rows.clear();
        following = true;
        caughtUp();
        empty.setVisibility(VISIBLE);
    }

    /** Several times a second: only what changed is touched. confirms: their Gappa answers every line that arrives. */
    void show(List<CallSession.Line> lines, boolean marathi, long now, boolean careful, String peer, boolean confirms) {
        while (!rows.isEmpty() && (lines.isEmpty() || rows.get(0).line != lines.get(0)) && !lines.contains(rows.get(0).line)) {
            col.removeView(rows.remove(0).box);   // the oldest line fell out of the call's memory
            if (!rows.isEmpty()) name(rows.get(0), true, peer);
        }
        for (int i = rows.size(); i < lines.size(); i++) {
            add(lines.get(i), peer);
            if (!following) missed++;
        }
        empty.setVisibility(rows.isEmpty() ? VISIBLE : GONE);
        Row lastMine = null;
        for (Row r : rows) {
            String t = words(r.line, marathi, now, careful);
            if (t == null) t = MyLanguage.pick(getContext(), "Couldn't translate that. Ask them to say it again.", "भाषांतर झाले नाही. त्यांना पुन्हा सांगायला सांगा.");
            if (r.line.mine && r.line.got) t += " ✓";   // stays for the whole call, also when scrolling back
            if (!t.contentEquals(r.text.getText())) r.text.setText(t);
            if (r.line.mine) lastMine = r;
        }
        String you = MyLanguage.pick(getContext(), "You", "तुम्ही");
        for (Row r : rows) {
            if (!r.line.mine) continue;
            // in words for the newest line, and for any older one their phone hasn't confirmed
            String w = r == lastMine || !r.line.got ? you + " · " + state(getContext(), r.line, now, confirms) : you;
            if (!w.contentEquals(r.who.getText())) r.who.setText(w);
            r.who.setVisibility(r.first || w.length() > you.length() ? VISIBLE : GONE);
        }
        if (missed > 0) {
            String n = "↓ " + missed + " " + MyLanguage.pick(getContext(), missed == 1 ? "new line" : "new lines", missed == 1 ? "नवीन ओळ" : "नवीन ओळी");
            if (!n.contentEquals(fresh.getText())) fresh.setText(n);
            fresh.setVisibility(VISIBLE);
        }
    }

    private static String state(Context c, CallSession.Line l, long now, boolean confirms) {
        switch (state(l, now, confirms)) {
            case TRANSLATING: return MyLanguage.pick(c, "arrived, translating…", "पोहोचले, भाषांतर होत आहे…");
            case ARRIVED: return MyLanguage.pick(c, "arrived", "पोहोचले");
            case SHOWN: return MyLanguage.pick(c, "shown on their screen", "त्यांच्या स्क्रीनवर दाखवले");
            case UNSURE: return MyLanguage.pick(c, "not confirmed", "पोहोचल्याची खात्री नाही");
            default: return MyLanguage.pick(c, "sent", "पाठवले");
        }
    }

    static final int SENT = 0, TRANSLATING = 1, ARRIVED = 2, SHOWN = 3, UNSURE = 4;

    /** How far one of my lines has got. Only what their phone confirmed: never that they read or understood it. Pure, for tests. */
    static int state(CallSession.Line l, long now, boolean confirms) {
        if (l.read) return SHOWN;
        if (!l.got) return confirms && now - l.saidAt >= CallSent.LATE_MS ? UNSURE : SENT;   // an older Gappa may never answer
        return l.translated.isEmpty() && !l.asSaid ? TRANSLATING : ARRIVED;
    }

    private void add(CallSession.Line l, String peer) {
        Row r = new Row();
        r.line = l;
        r.box = Ui.column(getContext());
        r.who = Ui.text(getContext(), "", 15, l.mine ? 0xFF8FD3CC : 0xFFDDE6E4, true);
        r.text = Ui.text(getContext(), "…", sp, l.mine ? 0xFF8FD3CC : Ui.WHITE, !l.mine);
        r.box.addView(r.who, Ui.wide());
        r.box.addView(r.text, Ui.wide());
        r.box.setOnClickListener(v -> onTap.run());
        if (!l.mine) r.box.setOnLongClickListener(v -> {
            onHold.accept(l);
            return true;
        });
        name(r, rows.isEmpty() || rows.get(rows.size() - 1).line.mine != l.mine, peer);
        rows.add(r);
        col.addView(r.box, Ui.wide(getContext(), 8));
    }

    /** The name only where the speaker changes, so more words fit. */
    private void name(Row r, boolean first, String peer) {
        r.who.setText(r.line.mine ? MyLanguage.pick(getContext(), "You", "तुम्ही") : peer);
        r.first = first;
        r.who.setVisibility(first ? View.VISIBLE : View.GONE);
    }

    /**
     * What one line says on this screen: in the reader's language, "…" while it's being translated (owner 12-25: never the
     * other language meanwhile), null when no translation will come. My own words stand in for a missing translation of mine.
     * Pure, for tests.
     */
    static String words(CallSession.Line l, boolean marathi, long now, boolean careful) {
        String t = CallActivity.readerFirst(l, marathi)[0];
        if (!t.isEmpty()) return t;
        if (!CallActivity.gaveUp(l, now, careful)) return "…";
        return l.mine ? l.said : null;
    }
}

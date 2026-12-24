/*
 * RTranslator Marathi: History (mr46 running transcript; owner 2026-12-12 replaced the chats screen with a plain,
 * read-only log kept only on the phone, only when "Keep a history" is on). Three tabs:
 * WhatsApp (one thread per chat, named from the notification), Quick translate, and Conversation (one block per session,
 * a new one after 10 minutes of quiet). Each line: time, both sides, Claude's notes. Long-press copies. No editing.
 *
 * Licensed under the Apache License, Version 2.0.
 */

package nie.translator.rtranslator.tools;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.format.DateUtils;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class TranscriptActivity extends Activity {
    static final long SESSION_GAP_MS = 10 * 60 * 1000L;
    /** mr91: open on the tab (and WhatsApp chat) holding the line with this source text (re-check notification). */
    public static final String EXTRA_FIND = "find";
    /** mr92: open the reply box for this chat with Gappa's 🎤 already listening (WhatsApp notification "Speak reply"). */
    public static final String EXTRA_SPEAK_REPLY = "speakReply";
    /** mr92: open the reply box for this chat with this English (tap on the reply notification = edit before Send). */
    public static final String EXTRA_EDIT_CHAT = "editChat", EXTRA_EDIT_TEXT = "editText";
    // mr114 (owner 12-19): Quick translate retired; its old lines now show under Conversation (History.Item.tab)
    private static final String[] TABS = {"whatsapp", "conversation"};
    private static final String[] TAB_NAMES = {"WhatsApp", "Conversation"};
    private static final String[] TAB_NAMES_MR = {"WhatsApp", "संभाषण"};
    private LinearLayout list;
    private ScrollView scroll;
    private final TextView[] tabButtons = new TextView[TABS.length];
    private int tab = 0;
    /** mr105: the WhatsApp chat open in the WhatsApp tab (null = the list of chats). */
    private String openChat;
    /** mr113 (the owner): select mode. Long-press a line, tap more, then Delete. Identity set: lines can be equal. */
    private boolean selecting;
    private final java.util.Set<History.Item> selected = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<History.Item, Boolean>());
    private LinearLayout selectBar;
    private TextView selectCount, selectCopy, selectCorrect;
    private final Runnable changed = () -> runOnUiThread(this::refresh);

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(nie.translator.rtranslator.family.MyLanguage.wrap(base));   // mr112: Gappa's text size
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (Ui.stale(this)) recreate();   // text size changed in Settings
        else PlayUpdate.resumed(this);   // mr131
    }

    @Override
    protected void onPause() {
        super.onPause();
        PlayUpdate.paused(this);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle(nie.translator.rtranslator.family.MyLanguage.pick(this, "History", "इतिहास"));
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.GROUND);
        // mr86: the title is a row inside the screen. Edge to edge (mr66, targetSdk 36) the window's own title bar
        // covered the tab buttons, so History looked like one long list.
        // mr111: shared ⋮; mr113: plus Select, Clear this tab, Clear all History
        root.addView(NavBar.header(this, nie.translator.rtranslator.family.MyLanguage.pick(this, "History", "इतिहास"),
                new String[]{pick("Select lines", "ओळी निवडा"), pick("Clear this tab", "हा टॅब रिकामा करा"), pick("Clear all History", "सर्व इतिहास हटवा")},
                new Runnable[]{() -> startSelecting(null), this::confirmClearTab, this::confirmClearAll}));
        LinearLayout bar = new LinearLayout(this);
        bar.setPadding(dp(4), dp(4), dp(4), dp(4));
        bar.setBackground(Ui.round(this, Ui.WHITE, 26, Ui.LINE));
        for (int k = 0; k < TABS.length; k++) {
            final int t = k;
            TextView b = Ui.pill(this, nie.translator.rtranslator.family.MyLanguage.pick(this, TAB_NAMES[k], TAB_NAMES_MR[k]), Ui.WHITE, Ui.INK);   // mr88
            Ui.capped(b, Ui.SMALL, 1.3f);   // a tab label must not break mid-word ("WhatsAp / p" at the largest font)
            b.setPadding(dp(4), dp(8), dp(4), dp(8));
            b.setOnClickListener(v -> {
                if (tab == t) openChat = null;   // mr105: tapping WhatsApp again goes back to the chat list
                if (tab != t) stopSelecting(false);
                tab = t;
                refresh();
            });
            bar.addView(b, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));
            tabButtons[k] = b;
        }
        LinearLayout.LayoutParams barLp = Ui.wide();
        barLp.setMargins(dp(12), 0, dp(12), dp(4));
        root.addView(bar, barLp);
        root.addView(buildSelectBar(), Ui.wide());
        scroll = new ScrollView(this);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(12), dp(8), dp(12), dp(12));
        scroll.addView(list);
        root.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(NavBar.wrap(this, root, NavBar.HISTORY));   // mr111: bottom bar
        find(getIntent());
        refresh();
        History.addListener(changed);
        speakReply(getIntent());
    }

    @Override
    protected void onNewIntent(android.content.Intent intent) {
        super.onNewIntent(intent);
        find(intent);
        refresh();
        speakReply(intent);
    }

    private void speakReply(android.content.Intent intent) {
        String edit = intent == null ? null : intent.getStringExtra(EXTRA_EDIT_CHAT);
        if (edit != null && !edit.trim().isEmpty()) {
            String text = intent.getStringExtra(EXTRA_EDIT_TEXT);
            intent.removeExtra(EXTRA_EDIT_CHAT);
            tab = 0;
            openChat = edit;
            refresh();
            String label = nie.translator.rtranslator.family.MyLanguage.str(this, nie.translator.rtranslator.family.MyLanguage.isMarathi(this)
                    ? nie.translator.rtranslator.R.string.reply_in_marathi : nie.translator.rtranslator.R.string.reply_in_english);
            typeReply(edit, label, text == null ? "" : text, false);
            return;
        }
        String chat = intent == null ? null : intent.getStringExtra(EXTRA_SPEAK_REPLY);
        if (chat == null || chat.trim().isEmpty()) return;
        intent.removeExtra(EXTRA_SPEAK_REPLY);
        tab = 0;   // WhatsApp
        openChat = chat;
        refresh();
        String label = nie.translator.rtranslator.family.MyLanguage.str(this, nie.translator.rtranslator.family.MyLanguage.isMarathi(this)
                ? nie.translator.rtranslator.R.string.reply_in_marathi : nie.translator.rtranslator.R.string.reply_in_english);
        typeReply(chat, label, "", true);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == SpeakButton.MIC_REQUEST && speaking != null && grantResults.length > 0
                && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) speaking.start();
    }

    private SpeakButton speaking;

    private void find(android.content.Intent intent) {
        String f = intent == null ? null : intent.getStringExtra(EXTRA_FIND);
        if (f == null || f.trim().isEmpty()) return;
        List<History.Item> all = History.all(this);
        for (int k = all.size() - 1; k >= 0; k--) {
            History.Item i = all.get(k);
            if (!f.trim().equals(i.id) && !i.source.equals(f.trim())) continue;   // mr92: by message id
            for (int t = 0; t < TABS.length; t++) if (TABS[t].equals(i.tab())) tab = t;
            if (tab == 0) openChat = i.thread().isEmpty() ? "WhatsApp" : i.thread();
            return;
        }
    }

    @Override
    protected void onDestroy() {
        History.removeListener(changed);
        super.onDestroy();
    }

    private int dp(int v) {
        return Ui.dp(this, v);
    }

    /** mr112: every line on the shared sizes and colours: nothing under 14, message text 18, no pale grey. */
    private TextView text(String s, int sp, int color, boolean bold) {
        float size = sp <= 13 ? Ui.SMALL : sp <= 15 ? Ui.BODY : sp <= 17 ? Ui.MESSAGE : sp;
        int c = color == 0xFF8A4B00 ? color
                : color == 0xFF1A5C8A || color == 0xFF6A4C93 ? Ui.TEAL_DARK
                : color == Color.BLACK || color == 0xFF202124 || color == 0xFF1A2A3A || color == 0xFF333333 ? Ui.INK : Ui.MUTED;
        return Ui.text(this, s, size, c, bold);
    }

    private View tagFor(History.Item i) {
        String h = i.how.toLowerCase(java.util.Locale.ROOT);
        if (i.translation.isEmpty()) return null;
        if (h.contains("claude")) return Ui.tag(this, true);
        if (h.contains("offline")) return Ui.tag(this, false);
        return null;
    }

    private void addTag(LinearLayout to, History.Item i) {
        View tag = tagFor(i);
        if (tag == null) return;
        LinearLayout.LayoutParams lp = Ui.wrap();
        lp.topMargin = dp(4);
        to.addView(tag, lp);
    }

    /** mr112 (F2): one line out of History on this phone. WhatsApp itself is never touched. */
    // ------------------------------------------------------------------ mr113: select mode and clearing

    private LinearLayout buildSelectBar() {
        selectBar = Ui.row(this);
        selectBar.setPadding(dp(8), dp(2), dp(4), dp(2));
        selectBar.setBackgroundColor(Ui.TEAL_TINT);
        android.widget.ImageView close = Ui.icon(this, nie.translator.rtranslator.R.drawable.ic_g_close, Ui.INK, pick("Stop selecting", "निवड थांबवा"));
        close.setOnClickListener(v -> stopSelecting(true));
        selectBar.addView(close, Ui.iconSize(this));
        selectCount = Ui.text(this, "", Ui.BODY, Ui.INK, true);
        selectCount.setSingleLine(true);
        selectBar.addView(selectCount, Ui.weight());
        FlowLike actions = new FlowLike();
        selectCopy = actions.add(pick("Copy", "कॉपी करा"), v -> {
            if (selected.size() == 1) copy(selected.iterator().next());
        });
        selectCorrect = actions.add(pick("Correct", "दुरुस्त करा"), v -> {
            if (selected.size() == 1) {
                History.Item one = selected.iterator().next();
                stopSelecting(true);
                correct(one);
            }
        });
        actions.add(pick("All", "सर्व"), v -> {
            selected.addAll(visibleLines());
            redrawInPlace();
        });
        actions.add(pick("Delete", "हटवा"), v -> {
            if (selected.isEmpty()) return;
            confirmDeleteLines(new ArrayList<>(selected), selected.size() == 1
                    ? pick("Delete this line from Gappa's History? Nothing changes in WhatsApp.", "ही ओळ गप्पाच्या इतिहासातून हटवायची? WhatsApp मध्ये काही बदलत नाही.")
                    : pick("Delete " + selected.size() + " lines from Gappa's History? Nothing changes in WhatsApp.", selected.size() + " ओळी गप्पाच्या इतिहासातून हटवायच्या? WhatsApp मध्ये काही बदलत नाही."));
        });
        LinearLayout box = Ui.column(this);
        box.addView(selectBar, Ui.wide());
        android.widget.HorizontalScrollView hs = new android.widget.HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.addView(actions.row);
        hs.setPadding(dp(8), 0, dp(8), dp(6));
        hs.setBackgroundColor(Ui.TEAL_TINT);
        box.addView(hs, Ui.wide());
        box.setVisibility(View.GONE);
        selectBox = box;
        return box;
    }

    private View selectBox;

    /** A row of outlined buttons for the select bar. */
    private final class FlowLike {
        final LinearLayout row = new LinearLayout(TranscriptActivity.this);

        TextView add(String label, View.OnClickListener click) {
            TextView b = Ui.outline(TranscriptActivity.this, label, Ui.TEAL_DARK);
            b.setSingleLine(true);
            b.setOnClickListener(click);
            LinearLayout.LayoutParams lp = Ui.wrap();
            lp.setMarginEnd(dp(8));
            row.addView(b, lp);
            return b;
        }
    }

    private void paintSelectBar() {
        if (selectBox == null) return;
        selectBox.setVisibility(selecting ? View.VISIBLE : View.GONE);
        if (!selecting) return;
        selectCount.setText(selected.size() + pick(" selected", " निवडल्या"));
        boolean one = selected.size() == 1;
        selectCopy.setVisibility(one ? View.VISIBLE : View.GONE);
        selectCorrect.setVisibility(one && !selected.iterator().next().translation.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private void startSelecting(History.Item first) {
        selecting = true;
        if (first != null) selected.add(first);
        refresh();
    }

    private void stopSelecting(boolean redraw) {
        if (!selecting && selected.isEmpty()) return;
        selecting = false;
        selected.clear();
        if (redraw) refresh();
    }

    /** The lines on screen now: an open WhatsApp chat, or the whole tab. */
    private List<History.Item> visibleLines() {
        List<History.Item> mine = History.ofTab(this, TABS[tab]);
        if (tab != 0 || openChat == null) return mine;
        List<History.Item> l = byChat(mine).get(openChat);
        return l == null ? new ArrayList<History.Item>() : l;
    }

    /** Long-press selects (or toggles in select mode); a tap toggles in select mode. Selected lines get a teal ring. */
    private void selectable(View v, final History.Item i, int radius) {
        v.setOnLongClickListener(x -> {
            if (!selecting) {
                selecting = true;
                selected.add(i);
                redrawInPlace();
            } else toggle(i);
            return true;
        });
        if (selecting) {
            v.setOnClickListener(x -> toggle(i));
            if (selected.contains(i)) {
                android.graphics.drawable.GradientDrawable ring = Ui.round(this, 0x2210605F, radius, Ui.TEAL);
                ring.setStroke(dp(3), Ui.TEAL);
                v.setForeground(ring);
            }
        }
    }

    private void toggle(History.Item i) {
        if (!selected.remove(i)) selected.add(i);
        redrawInPlace();
    }

    /** Redraw without the jump to the newest line refresh() makes (selecting in a long list). */
    private void redrawInPlace() {
        final int y = scroll.getScrollY();
        refresh();
        scroll.post(() -> scroll.scrollTo(0, y));
    }

    private void confirmDeleteLines(final List<History.Item> lines, String question) {
        new android.app.AlertDialog.Builder(this)
                .setMessage(question)
                .setPositiveButton(pick("Delete", "हटवा"), (x, w) -> {
                    selecting = false;
                    selected.clear();
                    History.removeAll(this, lines);
                    refresh();
                })
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    private void confirmClearTab() {
        List<History.Item> l = History.ofTab(this, TABS[tab]);
        String name = pick(TAB_NAMES[tab], TAB_NAMES_MR[tab]);
        if (l.isEmpty()) {
            android.widget.Toast.makeText(this, pick("Nothing to clear here.", "इथे हटवण्यासारखे काही नाही."), android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        confirmDeleteLines(l, pick("Delete all " + l.size() + " lines in " + name + " History? Only this phone's Gappa History changes; nothing in WhatsApp or anyone else's phone.",
                name + " इतिहासातील सर्व " + l.size() + " ओळी हटवायच्या? फक्त या फोनवरचा गप्पा इतिहास बदलतो; WhatsApp किंवा दुसऱ्या कोणाच्या फोनवर काही नाही."));
    }

    private void confirmClearAll() {
        int n = History.all(this).size();
        if (n == 0) {
            android.widget.Toast.makeText(this, pick("Nothing to clear here.", "इथे हटवण्यासारखे काही नाही."), android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        new android.app.AlertDialog.Builder(this)
                .setMessage(pick("Delete ALL " + n + " lines of History, in every tab? Only this phone's Gappa History changes; nothing in WhatsApp or anyone else's phone. History stays switched on.",
                        "सर्व टॅबमधील सर्व " + n + " ओळी हटवायच्या? फक्त या फोनवरचा गप्पा इतिहास बदलतो; WhatsApp किंवा दुसऱ्या कोणाच्या फोनवर काही नाही. इतिहास चालूच राहतो."))
                .setPositiveButton(pick("Delete all", "सर्व हटवा"), (x, w) -> {
                    selecting = false;
                    selected.clear();
                    openChat = null;
                    History.clear(this);
                    refresh();
                })
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    private String when(long t) {
        return DateUtils.formatDateTime(this, t, DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_SHOW_TIME | DateUtils.FORMAT_ABBREV_MONTH);
    }

    /** Conversation sessions: consecutive lines with less than SESSION_GAP_MS between them. Pure, for tests. */
    static List<List<History.Item>> sessions(List<History.Item> items) {
        List<List<History.Item>> out = new ArrayList<>();
        List<History.Item> cur = null;
        long last = Long.MIN_VALUE / 2;
        for (History.Item i : items) {
            if (cur == null || i.time - last > SESSION_GAP_MS) {
                cur = new ArrayList<>();
                out.add(cur);
            }
            cur.add(i);
            last = i.time;
        }
        return out;
    }

    /** WhatsApp lines by chat, most recently active chat first. Pure, for tests. */
    static Map<String, List<History.Item>> byChat(List<History.Item> items) {
        Map<String, List<History.Item>> m = new LinkedHashMap<>();
        Map<String, String> names = new java.util.HashMap<>();   // mr105: "Maya" and "maya" are one chat
        for (int k = items.size() - 1; k >= 0; k--) {
            History.Item i = items.get(k);
            String c = i.thread().isEmpty() ? "WhatsApp" : i.thread();
            String low = c.toLowerCase(java.util.Locale.ROOT);
            if (names.containsKey(low)) c = names.get(low); else names.put(low, c);
            List<History.Item> l = m.get(c);
            if (l == null) m.put(c, l = new ArrayList<>());
            l.add(0, i);
        }
        return m;
    }

    private void refresh() {
        if (!selected.isEmpty()) {   // mr113: lines deleted elsewhere leave the selection
            java.util.Set<History.Item> still = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<History.Item, Boolean>());
            still.addAll(History.all(this));
            selected.retainAll(still);
        }
        paintSelectBar();
        for (int k = 0; k < TABS.length; k++) {
            tabButtons[k].setBackground(k == tab ? Ui.round(this, Ui.TEAL, 22) : null);
            tabButtons[k].setTextColor(k == tab ? Ui.WHITE : Ui.INK);
            tabButtons[k].setSelected(k == tab);
        }
        list.removeAllViews();
        if (!nie.translator.rtranslator.family.Privacy.keepHistory(this)) {
            list.addView(text(nie.translator.rtranslator.family.MyLanguage.pick(this, "History is off on this phone. Switch on \"Keep translation history\" in Settings > Privacy and logs to keep one here. It never leaves the phone.", "या फोनवर इतिहास बंद आहे. इथे ठेवायचा असेल तर Settings > गोपनीयता आणि लॉग मध्ये \"भाषांतरांचा इतिहास ठेवा\" चालू करा. तो फोनबाहेर कधीच जात नाही."), 15, 0xFF555555, false));
        }
        List<History.Item> mine = new ArrayList<>();
        for (History.Item i : History.all(this)) if (TABS[tab].equals(i.tab())) mine.add(i);
        if (mine.isEmpty()) {
            list.addView(text(nie.translator.rtranslator.family.MyLanguage.pick(this, "Nothing here yet.", "इथे अजून काही नाही."), 15, 0xFF555555, false));
            return;
        }
        if (tab == 0) {
            whatsApp(mine);
            return;
        }
        if ("conversation".equals(TABS[tab])) {
            for (List<History.Item> s : sessions(mine)) {
                TextView h = text(nie.translator.rtranslator.family.MyLanguage.pick(this, "Session", "सत्र") + "  ·  " + when(s.get(0).time) + "  ·  " + s.size() + nie.translator.rtranslator.family.MyLanguage.pick(this, " lines", " ओळी"), 13, 0xFF333333, true);
                h.setPadding(dp(4), dp(12), dp(4), dp(4));
                list.addView(h);
                for (History.Item i : s) card(i);
            }
        } else {
            for (History.Item i : mine) card(i);
        }
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
    }

    @Override
    public void onBackPressed() {
        if (selecting) {   // mr113: Back leaves select mode first
            stopSelecting(true);
            return;
        }
        if (tab == 0 && openChat != null) {   // mr105: back from a WhatsApp chat goes to the chat list
            openChat = null;
            refresh();
            return;
        }
        NavBar.back(this, NavBar.HISTORY);   // mr111: back to Chats (or Translate), not out of the app
    }

    /**
     * mr105 (owner 12-18): "WhatsApp chat history". The list shows each chat with its newest line, most recent chat
     * first; a chat shows both sides as bubbles (theirs left, mine right) in time order and opens at the newest line.
     */
    private void whatsApp(List<History.Item> mine) {
        Map<String, List<History.Item>> chats = byChat(mine);
        if (openChat != null && !chats.containsKey(openChat)) {
            for (String c : chats.keySet()) if (c.equalsIgnoreCase(openChat)) openChat = c;
        }
        if (openChat == null || !chats.containsKey(openChat)) {
            openChat = null;
            TextView h = text(pick("WhatsApp chat history", "WhatsApp गप्पांचा इतिहास"), 18, 0xFF202124, true);
            h.setPadding(dp(4), dp(4), dp(4), dp(2));
            list.addView(h);
            TextView sub = text(pick("Kept only on this phone. Replies you type inside WhatsApp show here only when WhatsApp lists them in a notification.",
                    "फक्त या फोनवर. WhatsApp मध्येच लिहिलेली उत्तरे, WhatsApp ने सूचनेत दाखवली तरच इथे दिसतात."), 12, 0xFF888888, false);
            sub.setPadding(dp(4), 0, dp(4), dp(10));
            list.addView(sub);
            for (Map.Entry<String, List<History.Item>> e : chats.entrySet()) chatRow(e.getKey(), e.getValue());
            scroll.post(() -> scroll.scrollTo(0, 0));
            return;
        }
        final String chat = openChat;
        TextView back = Ui.outline(this, "‹  " + pick("WhatsApp chats", "WhatsApp गप्पा"), Ui.TEAL_DARK);
        LinearLayout backBox = Ui.column(this);
        backBox.addView(back, Ui.wrap());
        back.setOnClickListener(v -> {
            openChat = null;
            refresh();
        });
        list.addView(backBox);
        TextView h = text(chat, 20, 0xFF202124, true);
        h.setPadding(dp(4), dp(8), dp(4), dp(10));
        list.addView(h);
        for (History.Item i : inOrder(chats.get(chat))) bubble(i);
        replyButton(chat);   // mr87
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
    }

    /** A chat's lines by time (my own lines from WhatsApp carry WhatsApp's time, so they can land between). Pure. */
    static List<History.Item> inOrder(List<History.Item> l) {
        List<History.Item> out = new ArrayList<>(l);
        java.util.Collections.sort(out, (a, b) -> Long.compare(a.time, b.time));   // stable
        return out;
    }

    /** The line as this phone reads it: my own words for my lines, the translation for theirs. Pure. */
    static String readable(History.Item i) {
        if (i.mine()) return i.source;
        return i.translation.isEmpty() ? i.source : i.translation;
    }

    /** Group lines: who said it ("WhatsApp from Asha · Claude" -> Asha); "" for my lines. Pure. */
    static String speaker(History.Item i) {
        String pre = "WhatsApp from ";
        if (!i.how.startsWith(pre)) return "";
        String h = i.how.substring(pre.length());
        int dot = h.indexOf(" · ");
        return (dot >= 0 ? h.substring(0, dot) : h).trim();
    }

    private void chatRow(final String chat, List<History.Item> l) {
        History.Item last = inOrder(l).get(l.size() - 1);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(14), dp(12), dp(14), dp(12));
        row.setBackground(Ui.round(this, Ui.WHITE, 16, Ui.LINE));
        LinearLayout top = new LinearLayout(this);
        TextView name = text(chat, 19, Color.BLACK, true);
        top.addView(name, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(top);
        String who = last.mine() ? pick("You: ", "तुम्ही: ") : "";
        TextView prev = text(who + readable(last), 14, 0xFF555555, false);
        prev.setMaxLines(2);
        prev.setEllipsize(android.text.TextUtils.TruncateAt.END);
        row.addView(prev);
        row.addView(text(when(last.time), 12, 0xFF888888, false));
        row.setOnClickListener(v -> {
            openChat = chat;
            refresh();
        });
        row.setOnLongClickListener(v -> {   // mr113: a whole WhatsApp chat at once
            confirmDeleteLines(l, pick("Delete the whole \"" + chat + "\" chat from Gappa's History (" + l.size() + " lines)? Nothing changes in WhatsApp.",
                    "\"" + chat + "\" ही पूर्ण गप्पा गप्पाच्या इतिहासातून हटवायची (" + l.size() + " ओळी)? WhatsApp मध्ये काही बदलत नाही."));
            return true;
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, 0, dp(8));
        list.addView(row, lp);
    }

    private void bubble(final History.Item i) {
        final boolean me = i.mine();
        LinearLayout b = new LinearLayout(this);
        b.setOrientation(LinearLayout.VERTICAL);
        b.setPadding(dp(14), dp(10), dp(14), dp(8));
        b.setBackground(me ? Ui.round(this, Ui.TEAL_TINT, 18) : Ui.round(this, Ui.WHITE, 18, Ui.LINE));
        String who = speaker(i);
        if (!me && !who.isEmpty() && !who.equalsIgnoreCase(i.thread())) b.addView(text(who, 12, 0xFF6A4C93, true));
        if ("changed".equals(i.check)) {
            String tag = nie.translator.rtranslator.family.MyLanguage.str(this, nie.translator.rtranslator.R.string.recheck_tag_changed);
            b.addView(text(tag + (i.alt.isEmpty() ? "" : " · " + i.alt), 12, 0xFF8A4B00, true));
        }
        b.addView(text(readable(i), 16, me ? Color.BLACK : (i.unsure ? 0xFF8A4B00 : 0xFF1A2A3A), false));
        String other = me ? i.translation : (i.translation.isEmpty() ? "" : i.source);
        if (!other.isEmpty()) b.addView(text(other, 13, 0xFF6F737A, false));
        if (!me && !i.info.isEmpty()) b.addView(text(i.info, 12, 0xFF6A4C93, false));
        if ("same".equals(i.check)) {
            final TextView same = text(nie.translator.rtranslator.family.MyLanguage.str(this, nie.translator.rtranslator.R.string.recheck_tag_same), 12, 0xFF888888, false);
            final TextView alt = text(i.alt, 13, 0xFF555555, false);
            alt.setVisibility(View.GONE);
            same.setOnClickListener(v -> alt.setVisibility(alt.getVisibility() == View.GONE ? View.VISIBLE : View.GONE));
            b.addView(same);
            b.addView(alt);
        }
        String status = !me ? "" : i.how.contains(" · copied") ? pick(" · copied", " · कॉपी") : i.how.contains(" · sent") ? " ✓" : "";
        addTag(b, i);
        TextView t = text(DateUtils.formatDateTime(this, i.time, DateUtils.FORMAT_SHOW_TIME | DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_ABBREV_MONTH) + status, 11, 0xFF888888, false);
        t.setGravity(android.view.Gravity.END);
        b.addView(t);
        selectable(b, i, 18);   // mr113: long-press selects; Copy / Correct / Delete are on the select bar
        android.widget.FrameLayout row = new android.widget.FrameLayout(this);
        // mr113 (the owner's screenshot 12-18): a short received line ("But") made a narrow bubble, and the longer lines
        // under it were then cut off mid-word ("Now try sen"). Full width less the indent, like the chat bubbles.
        android.widget.FrameLayout.LayoutParams lp = new android.widget.FrameLayout.LayoutParams(android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT, me ? android.view.Gravity.END : android.view.Gravity.START);
        lp.leftMargin = me ? dp(40) : 0;
        lp.rightMargin = me ? 0 : dp(40);
        row.addView(b, lp);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rp.setMargins(0, 0, 0, dp(10));
        list.addView(row, rp);
    }

    /**
     * mr87 (owner 12-13): reply from History, so a cleared notification doesn't lose the Reply button. Same flow:
     * type, then check the translation (with its on-device "It says" line) in the notification, then Send.
     */
    private void replyButton(final String chat) {
        final String label = nie.translator.rtranslator.family.MyLanguage.str(this, nie.translator.rtranslator.family.MyLanguage.isMarathi(this)
                ? nie.translator.rtranslator.R.string.reply_in_marathi : nie.translator.rtranslator.R.string.reply_in_english);
        TextView b = Ui.pill(this, label, Ui.TEAL, Ui.WHITE);
        b.setOnClickListener(v -> typeReply(chat, label, ""));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, 0, dp(12));
        list.addView(b, lp);
    }

    /** mr91: a normal text box (capitals, autocorrect, suggestions), then the draft right here to check and Send. */
    private void typeReply(final String chat, final String label, String start) {
        typeReply(chat, label, start, false);
    }

    private void typeReply(final String chat, final String label, String start, final boolean listenNow) {
        final android.widget.EditText in = new android.widget.EditText(this);
        in.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                | android.text.InputType.TYPE_TEXT_FLAG_AUTO_CORRECT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        in.setMinLines(3);
        in.setText(start);
        in.setSelection(in.getText().length());
        LinearLayout box = new LinearLayout(this);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(in, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        // mr92: Gappa's own speech model, so a phone without keyboard voice typing (or offline) can still speak a reply
        final SpeakButton mic = new SpeakButton(this, in);
        speaking = mic;
        // mr112 (F1): the same speaking-language switch as in a chat (not while recording)
        final Ui.LangSwitch speakIn = new Ui.LangSwitch(this, mic.marathi());
        speakIn.onChange(() -> {
            if (!mic.setMarathi(speakIn.marathi())) speakIn.set(mic.marathi());
        });
        mic.onState(() -> speakIn.setEnabled(!mic.busy()));
        LinearLayout tools = Ui.row(this);
        tools.setPadding(0, dp(8), 0, 0);
        tools.addView(speakIn.view, Ui.wrap());
        LinearLayout.LayoutParams mp = Ui.wrap();
        mp.leftMargin = dp(8);
        tools.addView(mic.button(), mp);
        box.addView(tools);
        android.app.AlertDialog d = new android.app.AlertDialog.Builder(this)
                .setTitle(chat)
                .setView(box)
                .setPositiveButton(label, (x, w) -> {
                    String t = in.getText().toString().trim();
                    if (!t.isEmpty()) review(chat, label, t);
                })
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        d.setOnShowListener(x -> {
            in.requestFocus();
            if (listenNow) mic.start();
            else if (d.getWindow() != null) d.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        });
        d.setOnDismissListener(x -> {
            mic.release();
            if (speaking == mic) speaking = null;
        });
        d.show();
    }

    /** mr91: the draft (and its "It says" line) in the app, updated if Claude's version arrives; Send, Edit or Cancel. */
    private void review(final String chat, final String label, final String typed) {
        final TextView draft = text(nie.translator.rtranslator.family.MyLanguage.pick(this, "Translating…", "भाषांतर होत आहे…"), 17, 0xFF1A5C8A, true);
        final TextView says = text("", 14, 0xFF6F737A, false);
        final TextView note = text("", 13, 0xFF8A4B00, false);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(22), dp(8), dp(22), 0);
        box.addView(draft);
        box.addView(says);
        box.addView(note);
        final int[] version = {-1};
        final int[] id = {0};
        final long[] draftId = {-1};
        final boolean[] sent = {false};
        final android.app.AlertDialog d = new android.app.AlertDialog.Builder(this)
                .setTitle(nie.translator.rtranslator.family.MyLanguage.pick(this, "Reply to ", "उत्तर: ") + chat)
                .setView(box)
                .setPositiveButton(nie.translator.rtranslator.family.MyLanguage.str(this, nie.translator.rtranslator.R.string.reply_send), null)
                .setNeutralButton(nie.translator.rtranslator.family.MyLanguage.pick(this, "Edit", "बदला"), null)
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        d.setOnShowListener(x -> {
            d.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setEnabled(false);
            d.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                if (nie.translator.rtranslator.notify.ReplyFlow.sendFromApp(this, id[0], draftId[0], version[0])) {
                    sent[0] = true;
                    d.dismiss();
                }
                else Toast.makeText(this, nie.translator.rtranslator.family.MyLanguage.pick(this, "Updated: check it again", "बदलले: पुन्हा तपासा"), Toast.LENGTH_SHORT).show();
            });
            d.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
                d.dismiss();
                typeReply(chat, label, typed);
            });
        });
        // mr92 (review of mr91): Cancel, Edit or Back drop this draft (and its notification); only Send keeps it going out
        d.setOnDismissListener(x -> {
            if (!sent[0]) nie.translator.rtranslator.notify.ReplyFlow.cancel(this, id[0], draftId[0]);
            else nie.translator.rtranslator.notify.ReplyFlow.watch(id[0], null);
        });
        d.show();
        id[0] = nie.translator.rtranslator.notify.ReplyFlow.replyFromHistory(this, chat, typed, (dr, v, t, back, n) -> runOnUiThread(() -> {
            if (!d.isShowing()) return;
            draftId[0] = dr;
            version[0] = v;
            if (t == null || t.isEmpty()) {
                draft.setText(nie.translator.rtranslator.family.MyLanguage.str(this, nie.translator.rtranslator.R.string.reply_failed));
                return;
            }
            draft.setText(t);
            says.setText(back == null || back.isEmpty() ? "" : nie.translator.rtranslator.family.MyLanguage.str(this, nie.translator.rtranslator.R.string.reply_it_says, back));
            note.setText(n == null ? "" : n);
            d.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setEnabled(true);
        }));
    }

    private void card(final History.Item i) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        card.setBackground(Ui.round(this, "mr".equals(i.from) ? Ui.MARI_TINT : Ui.TEAL_TINT, 16));
        String dir = "mr".equals(i.from) ? "मराठी → English" : "English → मराठी";
        card.addView(text(dir + " · " + when(i.time), 11, 0xFF888888, true));
        card.addView(text(i.source, 15, Color.BLACK, false));
        if ("changed".equals(i.check)) {   // mr91: Claude's re-check found the offline version meant something else
            String tag = nie.translator.rtranslator.family.MyLanguage.str(this, nie.translator.rtranslator.R.string.recheck_tag_changed);
            card.addView(text(tag + (i.alt.isEmpty() ? "" : " · " + i.alt), 12, 0xFF8A4B00, true));
        }
        card.addView(text(i.translation, 17, i.unsure ? 0xFF8A4B00 : 0xFF1A5C8A, true));
        if (!i.info.isEmpty()) card.addView(text(i.info, 12, 0xFF6A4C93, false));
        addTag(card, i);
        if ("same".equals(i.check)) {   // mr91: one light line; tap shows Claude's wording
            final TextView same = text(nie.translator.rtranslator.family.MyLanguage.str(this, nie.translator.rtranslator.R.string.recheck_tag_same), 12, 0xFF888888, false);
            final TextView alt = text(i.alt, 13, 0xFF555555, false);
            alt.setVisibility(View.GONE);
            same.setOnClickListener(v -> alt.setVisibility(alt.getVisibility() == View.GONE ? View.VISIBLE : View.GONE));
            card.addView(same);
            card.addView(alt);
        }
        selectable(card, i, 16);   // mr92 Copy / Correct this, mr113 on the select bar after a long-press
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, 0, dp(10));
        list.addView(card, lp);
    }

    private void copy(History.Item i) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            nie.translator.rtranslator.clips.ClipboardWatch.remember(this, i.translation);
            cm.setPrimaryClip(ClipData.newPlainText("translation", i.source + "\n" + i.translation));
            Hint.toast(this, "copied", nie.translator.rtranslator.family.MyLanguage.pick(this, "Copied", "कॉपी झाले"), Toast.LENGTH_SHORT);   // mr86
        }
    }

    /**
     * mr92: type the whole line as it should read. Saved to files/corrections.csv (goes with Send logs only when
     * "share for training" is on) as a confirmed reference for the weekly retrain; Claude checks it there first.
     * What went wrong: the translation, the words heard (speech lines only), or a name.
     */
    private void correct(final History.Item i) {
        final boolean speech = !"whatsapp".equals(i.tab());
        final String[] kinds = speech
                ? new String[]{CorrectionsLog.TRANSLATION, CorrectionsLog.RECOGNITION, CorrectionsLog.NAME}
                : new String[]{CorrectionsLog.TRANSLATION, CorrectionsLog.NAME};
        final String[] labels = speech
                ? new String[]{pick("The translation was wrong", "भाषांतर चुकले"), pick("The words heard were wrong", "ऐकलेले शब्द चुकले"), pick("A name was wrong", "नाव चुकले")}
                : new String[]{pick("The translation was wrong", "भाषांतर चुकले"), pick("A name was wrong", "नाव चुकले")};
        nie.translator.rtranslator.tools.Panel.list(this, pick("What was wrong?", "काय चुकले?"), labels, w -> correctText(i, kinds[w]), null);
    }

    private String pick(String en, String mr) {
        return nie.translator.rtranslator.family.MyLanguage.pick(this, en, mr);
    }

    private void correctText(final History.Item i, final String kind) {
        final boolean heard = CorrectionsLog.RECOGNITION.equals(kind);
        final String before = heard ? i.source : i.translation;
        final android.widget.EditText in = new android.widget.EditText(this);
        in.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                | android.text.InputType.TYPE_TEXT_FLAG_AUTO_CORRECT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        in.setMinLines(2);
        in.setText(before);
        in.setSelection(in.getText().length());
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(text(heard ? i.translation : i.source, 13, 0xFF888888, false));
        box.addView(in, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        final android.app.AlertDialog d = new android.app.AlertDialog.Builder(this)
                .setTitle(heard ? pick("What was actually said", "खरे काय बोलले") : pick("The whole line as it should read", "पूर्ण ओळ, बरोबर अशी"))
                .setView(box)
                .setPositiveButton(pick("Save", "जतन करा"), (x, w) -> {
                    String after = in.getText().toString().trim();
                    if (after.isEmpty() || after.equals(before)) return;
                    CorrectionsLog.get(this).log(kind, i.from, before, after, heard ? after : i.source,
                            heard ? "" : after, "history " + i.tab() + (i.id.isEmpty() ? "" : " id " + i.id));
                    Toast.makeText(this, pick("Saved for the next model update", "पुढच्या सुधारणेसाठी जतन केले"), Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        d.setOnShowListener(x -> {
            in.requestFocus();
            if (d.getWindow() != null) d.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        });
        d.show();
    }
}

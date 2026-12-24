/*
 * Gappa Chat (mr100): the list of chats. Gappa opens here (owner 12-18); the translator is one tap
 * away. One-on-one chats with everyone approved, then the groups this person is in. Licensed under the Apache License, Version 2.0.
 */
package nie.translator.rtranslator.chat;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import nie.translator.rtranslator.family.MyLanguage;
import nie.translator.rtranslator.tools.Ui;

public class ChatsActivity extends Activity {
    private LinearLayout list;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable changed = () -> main.post(this::refresh);
    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            Chat.requestSync(getApplicationContext());   // mr109: one at a time
            main.postDelayed(this, Chat.screenPoll(ChatsActivity.this, false));   // mr101: push brings new ones; mr123: so does the live link
        }
    };

    private String t(String en, String mr) {
        return MyLanguage.pick(this, en, mr);
    }

    @Override
    protected void attachBaseContext(android.content.Context base) {
        super.attachBaseContext(MyLanguage.wrap(base));   // mr112: Gappa's text size (and My language)
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.GROUND);
        // mr111: title row with the shared menu; mr112: New group lives in that menu's row as a + button
        LinearLayout head = nie.translator.rtranslator.tools.NavBar.header(this, t("Chats", "गप्पा"),
                new String[]{t("Delete all chats on this phone", "या फोनवरील सर्व गप्पा हटवा")},
                new Runnable[]{() -> new AlertDialog.Builder(this)   // mr112: out of the main list, into the menu
                        .setMessage(t("Delete every chat message on this phone? The others keep their copies. This can't be undone.",
                                "या फोनवरील सर्व संदेश हटवायचे? इतरांकडे त्यांच्या प्रती राहतील. हे परत आणता येणार नाही."))
                        .setPositiveButton(t("Delete all", "सर्व हटवा"), (d, w) -> Chat.deleteAll(this))
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()});
        android.widget.ImageView plus = Ui.icon(this, nie.translator.rtranslator.R.drawable.ic_g_plus, Ui.INK, t("New group", "नवीन गट"));
        plus.setOnClickListener(v -> newGroup());
        head.addView(plus, head.getChildCount() - 1, Ui.iconSize(this));
        root.addView(head);
        ScrollView scroll = new ScrollView(this);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(12), dp(4), dp(12), dp(12));
        scroll.addView(list);
        root.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(nie.translator.rtranslator.tools.NavBar.wrap(this, root, nie.translator.rtranslator.tools.NavBar.CHATS));
        refresh();
    }

    @Override
    public void onBackPressed() {
        nie.translator.rtranslator.tools.NavBar.back(this, nie.translator.rtranslator.tools.NavBar.CHATS);   // mr111: leaves the app
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (nie.translator.rtranslator.BuildConfig.CALLS && !CallRing.showIfRinging(this)) CallRing.askFullScreenIfBlocked(this);
        if (Ui.stale(this)) {   // text size changed in Settings
            recreate();
            return;
        }
        Chat.addListener(changed);
        Chat.lastActive = android.os.SystemClock.elapsedRealtime();
        main.post(poll);
        refresh();
        askChatTraining();
        nie.translator.rtranslator.tools.PlayUpdate.resumed(this);   // mr131
    }

    /** mr114: one question for phones that agreed to training before chats were included. */
    private boolean chatAskShown;

    private void askChatTraining() {
        if (chatAskShown || notNow || !nie.translator.rtranslator.family.Privacy.chatTrainingUnasked(this)) return;
        chatAskShown = true;
        // mr114 (reviews): says plainly where the messages go and who reads them; "Not now" collects nothing
        new android.app.AlertDialog.Builder(this)
                .setTitle(nie.translator.rtranslator.family.MyLanguage.pick(this, "Your Gappa Chat messages too?", "तुमचे गप्पा चॅट संदेशही?"))
                .setMessage(nie.translator.rtranslator.family.ChatTraining.questionText(this))
                .setPositiveButton(nie.translator.rtranslator.family.MyLanguage.pick(this, "Yes, include chats", "हो, चॅटही"), (d, w) -> nie.translator.rtranslator.family.Privacy.setChatTraining(this, true))
                .setNegativeButton(nie.translator.rtranslator.family.MyLanguage.pick(this, "No, not chats", "नको, चॅट नको"), (d, w) -> nie.translator.rtranslator.family.Privacy.setChatTraining(this, false))
                .setNeutralButton(nie.translator.rtranslator.family.MyLanguage.pick(this, "Not now", "आता नाही"), (d, w) -> notNow = true)
                .setOnCancelListener(d -> notNow = true)
                .show();
    }

    /** mr114: "Not now" (or Back) = nothing collected, asked again next time the app starts. */
    private static boolean notNow;

    @Override
    protected void onPause() {
        super.onPause();
        Chat.removeListener(changed);
        main.removeCallbacks(poll);
        nie.translator.rtranslator.tools.PlayUpdate.paused(this);
    }

    private void refresh() {
        list.removeAllViews();
        // 12-20 (owner request): locked while this phone would miss messages and calls (until fixed or "use anyway")
        if (Chat.available(this) && nie.translator.rtranslator.tools.BatteryCheck.locked(this)) {
            list.addView(nie.translator.rtranslator.tools.BatteryCheck.lockCard(this, this::refresh), Ui.wide());
            return;
        }
        if (!Chat.available(this)) {
            list.addView(Ui.text(this, t("Gappa Chat isn't on for this phone yet.\n\nIt works once this phone is approved on the family list (the same approval as Claude). If it was just approved, tap Try again.",
                    "या फोनसाठी गप्पा चॅट अजून सुरू नाही.\n\nहा फोन कुटुंबाच्या यादीत मंजूर झाल्यावर (Claude सारखीच मंजुरी) ते चालेल. आत्ताच मंजूर झाले असेल तर पुन्हा प्रयत्न करा दाबा."), Ui.BODY, Ui.INK, false));
            list.addView(button(t("Try again", "पुन्हा प्रयत्न करा"), v -> Chat.io.execute(() -> {
                int s = Chat.refreshMe(getApplicationContext());
                main.post(() -> {
                    if (!Chat.available(this)) Toast.makeText(this, s == 0 ? t("No connection", "नेटवर्क नाही") : t("Not approved yet", "अजून मंजूर नाही"), Toast.LENGTH_SHORT).show();
                    else {
                        recreate();   // mr111: the bottom bar gains its Chats tab
                        return;
                    }
                    refresh();
                });
            })));
            return;
        }
        String lang = Chat.myLang(this);
        List<Chat.Room> rooms = Chat.rooms(this);
        final List<Object[]> rows = new ArrayList<>();
        for (Chat.Room r : rooms) {
            ChatDb.Msg last = ChatDb.get(this).last(r.id);
            rows.add(new Object[]{r, last});
        }
        // chats with messages first (newest on top), then everyone else by name
        Collections.sort(rows, (a, b) -> {
            ChatDb.Msg x = (ChatDb.Msg) a[1], y = (ChatDb.Msg) b[1];
            if (x != null && y != null) return Long.compare(y.time, x.time);
            if (x != null) return -1;
            if (y != null) return 1;
            return ((Chat.Room) a[0]).name.compareToIgnoreCase(((Chat.Room) b[0]).name);
        });
        if (rows.isEmpty()) list.addView(Ui.text(this, t("Nobody else is on the family list yet.", "कुटुंबाच्या यादीत अजून इतर कोणी नाही."), Ui.BODY, Ui.INK, false));
        for (Object[] row : rows) {
            final Chat.Room r = (Chat.Room) row[0];
            ChatDb.Msg last = (ChatDb.Msg) row[1];
            LinearLayout card = Ui.row(this);
            card.setPadding(dp(12), dp(12), dp(12), dp(12));
            card.setBackground(Ui.round(this, Ui.WHITE, 16, Ui.LINE));
            card.setMinimumHeight(dp(72));
            int unread = Chat.unread(this, r.id);
            // a round badge with the first letter (two people for a group)
            android.view.View face;
            if (r.group()) {
                android.widget.ImageView iv = new android.widget.ImageView(this);
                iv.setImageResource(nie.translator.rtranslator.R.drawable.ic_g_people);
                iv.setImageTintList(android.content.res.ColorStateList.valueOf(Ui.TEAL_DARK));
                iv.setPadding(dp(10), dp(10), dp(10), dp(10));
                face = iv;
            } else {
                TextView in = Ui.text(this, r.name.isEmpty() ? "?" : r.name.substring(0, r.name.offsetByCodePoints(0, 1)).toUpperCase(), 20, Ui.TEAL_DARK, true);
                in.setGravity(Gravity.CENTER);
                face = in;
            }
            face.setBackground(Ui.round(this, Ui.TEAL_TINT, 24));
            LinearLayout.LayoutParams fp = new LinearLayout.LayoutParams(dp(48), dp(48));
            fp.rightMargin = dp(12);
            card.addView(face, fp);
            LinearLayout mid = Ui.column(this);
            LinearLayout top = Ui.row(this);
            top.addView(Ui.text(this, r.name, 19, Ui.INK, true), Ui.weight());
            if (unread > 0) {
                TextView b = Ui.text(this, String.valueOf(unread), Ui.SMALL, Ui.INK, true);
                b.setGravity(Gravity.CENTER);
                b.setMinWidth(dp(26));
                b.setPadding(dp(7), dp(2), dp(7), dp(2));
                b.setBackground(Ui.round(this, Ui.MARI, 13));
                b.setContentDescription(unread + " " + t("new", "नवीन"));
                LinearLayout.LayoutParams lp = Ui.wrap();
                lp.leftMargin = dp(8);
                top.addView(b, lp);
            }
            mid.addView(top);
            String preview = last == null ? (r.group() ? t("Group", "गट") : t("Say hello", "नमस्कार म्हणा"))
                    : CallLog.KIND.equals(last.kind) ? CallLog.label(this, last)
                    : (last.mine ? t("You: ", "तुम्ही: ") : r.group() ? Chat.nameOf(this, last.sender) + ": " : "") + last.shown(lang);
            TextView pv = Ui.text(this, preview, Ui.BODY, unread > 0 ? Ui.INK : Ui.MUTED, unread > 0);
            pv.setMaxLines(2);
            pv.setEllipsize(android.text.TextUtils.TruncateAt.END);
            mid.addView(pv);
            if (last != null) mid.addView(Ui.text(this, Ago.label(last.time, MyLanguage.isMarathi(this)), Ui.SMALL, Ui.MUTED, false));
            card.addView(mid, Ui.weight());
            card.setOnClickListener(v -> startActivity(new Intent(this, ChatActivity.class).putExtra(ChatActivity.EXTRA_CHAT, r.id)));
            final boolean hasMessages = last != null;
            card.setOnLongClickListener(v -> {   // mr101: groups get their options; every chat can be deleted from this phone
                if (r.group()) ChatActivity.groupMenu(this, r, this::refresh);
                else if (hasMessages) ChatActivity.confirmDeleteChat(this, r);
                return true;
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(8);
            list.addView(card, lp);
        }
    }

    private void newGroup() {
        if (!Chat.available(this)) return;
        final List<String[]> people = Chat.people(this);
        if (people.isEmpty()) return;
        final EditText name = new EditText(this);
        name.setHint(t("Group name", "गटाचे नाव"));
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(name);
        final List<android.widget.CheckBox> boxes = new ArrayList<>();
        for (String[] p : people) {
            android.widget.CheckBox cb = new android.widget.CheckBox(this);
            cb.setText(p[1]);
            cb.setTextSize(16);
            boxes.add(cb);
            box.addView(cb);
        }
        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        new AlertDialog.Builder(this)
                .setTitle(t("New group", "नवीन गट"))
                .setView(sv)
                .setPositiveButton(t("Make group", "गट बनवा"), (d, w) -> {
                    final String n = name.getText().toString().trim();
                    final List<String> ids = new ArrayList<>();
                    for (int i = 0; i < boxes.size(); i++) if (boxes.get(i).isChecked()) ids.add(people.get(i)[0]);
                    if (n.isEmpty() || ids.isEmpty()) {
                        Toast.makeText(this, t("Give it a name and pick people", "नाव द्या आणि लोक निवडा"), Toast.LENGTH_SHORT).show();
                        return;
                    }
                    Chat.io.execute(() -> {
                        String id = Chat.makeGroup(getApplicationContext(), n, ids);
                        main.post(() -> {
                            if (id == null) Toast.makeText(this, t("Couldn't make the group (no connection?)", "गट बनला नाही (नेटवर्क?)"), Toast.LENGTH_SHORT).show();
                            else startActivity(new Intent(this, ChatActivity.class).putExtra(ChatActivity.EXTRA_CHAT, id));
                            refresh();
                        });
                    });
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private android.view.View button(String s, android.view.View.OnClickListener l) {
        TextView b = Ui.pill(this, s, Ui.TEAL, Ui.WHITE);
        b.setOnClickListener(l);
        LinearLayout box = Ui.column(this);
        box.setPadding(0, dp(12), 0, 0);
        box.addView(b, Ui.wrap());
        return box;
    }

    private int dp(int v) {
        return Ui.dp(this, v);
    }
}

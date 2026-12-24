/*
 * Gappa Chat (mr100): one chat. Messages from others show in this phone's language, with the original under it when
 * tapped. To send: type (or speak with Gappa's mic) in either language; Gappa translates on this phone (offline first,
 * Claude for hard lines) and shows what the others will read, which can be edited before Send.
 * Licensed under the Apache License, Version 2.0.
 */
package nie.translator.rtranslator.chat;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.format.DateUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import nie.translator.rtranslator.cloud.Router;
import nie.translator.rtranslator.family.Me;
import nie.translator.rtranslator.family.MyLanguage;
import nie.translator.rtranslator.chats.ChatTranslate;
import nie.translator.rtranslator.tools.SpeakButton;
import nie.translator.rtranslator.tools.Ui;

public class ChatActivity extends Activity {
    public static final String EXTRA_CHAT = "chat";
    private String chat = "";
    private LinearLayout list;
    private ScrollView scroll;
    private TextView title, subtitle;
    private android.widget.ImageView videoCall, voiceCall;   // mr115
    private EditText input;
    private android.widget.ImageView send;
    private SpeakButton mic;
    private Ui.LangSwitch speakIn;
    private LinearLayout correctionBar;
    private boolean correcting;
    /** mr113 (owner 12-18): the check sits in a strip above the box, not a full-screen sheet. */
    private LinearLayout checkStrip;
    private Pending pending;

    /** What the strip showed, frozen: Send ✓ sends exactly this. */
    private static final class Pending {
        String toChat, body, text, lang, translation, route;
        boolean wasCorrection, done;
        int rev;   // mr114 (review): the composer revision it was made from
        Router.Routed res;   // mr114: its training rows are written only once this is really sent
    }
    public static final String PREF_CHECK = "checkBeforeSend", PREF_BOTH = "showBothLanguages";
    private final Set<Long> showOriginal = new HashSet<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable changed = () -> main.post(this::refresh);
    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            // mr109 (review): one sync at a time (a slow network used to stack them up), and slower after failures
            Chat.requestSync(getApplicationContext());
            long every = Chat.screenPoll(ChatActivity.this, true);   // mr101: push brings new ones; mr123: so does the live link
            main.postDelayed(this, Math.min(60000, every << Math.min(4, Chat.failedSyncs)));
        }
    };
    private int shownCount = -1;
    /** mr114 (ChatGPT review MUST 4): bumped by every edit, correction switch, mic start or chat switch. */
    private int composerRev;
    private boolean busy;
    private boolean resumed;
    /** mr130: chats with a message on its way out, also from a screen that was left meanwhile. Main thread only. */
    private static final java.util.Set<String> SENDING = new java.util.HashSet<>();

    /** mr126: the open chat screen, so a restart (language change) can keep what is typed in it. */
    private static java.lang.ref.WeakReference<ChatActivity> open = new java.lang.ref.WeakReference<>(null);

    /** Before Gappa restarts itself: what is in the open chat's box goes to storage. */
    public static void keepDrafts(Context c) {
        ChatActivity a = open.get();
        if (a != null) a.keepDraft();
        Drafts.flush(c);
    }

    /** mr129: every chat keeps its own unsent text (Drafts). */
    private void keepDraft() {
        if (input != null) Drafts.keep(this, chat, input.getText().toString());
    }

    private String t(String en, String mr) {
        return MyLanguage.pick(this, en, mr);
    }

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(MyLanguage.wrap(base));   // mr112: Gappa's text size (and My language)
    }

    private android.content.SharedPreferences prefs() {
        return androidx.preference.PreferenceManager.getDefaultSharedPreferences(this);
    }

    /** mr112: the language spoken into this chat's mic, remembered per chat; a new chat starts on My language. */
    private boolean speakMarathi(String forChat) {
        String v = prefs().getString("chatSpeak:" + forChat, "");
        return v.isEmpty() ? MyLanguage.isMarathi(this) : "mr".equals(v);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        chat = getIntent().getStringExtra(EXTRA_CHAT);
        if (chat == null) chat = "";
        LinearLayout root = Ui.column(this);
        root.setBackgroundColor(Ui.GROUND);
        root.addView(CallBar.make(this), Ui.wide());   // Gappa Test build 10: back to a call

        // header: back, name, what the screen does, group options
        LinearLayout headRow = Ui.row(this);
        headRow.setBackgroundColor(Ui.WHITE);
        headRow.setPadding(dp(4), dp(6), dp(4), dp(6));
        android.widget.ImageView backArrow = Ui.icon(this, nie.translator.rtranslator.R.drawable.ic_g_back, Ui.INK, t("Back to chats", "गप्पांकडे परत"));
        backArrow.setOnClickListener(v -> onBackPressed());
        headRow.addView(backArrow, Ui.iconSize(this));
        LinearLayout head = Ui.column(this);
        head.setPadding(dp(4), 0, dp(8), 0);
        title = Ui.text(this, "", 20, Ui.INK, true);
        subtitle = Ui.text(this, "", Ui.SMALL, Ui.MUTED, false);
        head.addView(title);
        head.addView(subtitle);
        head.setOnClickListener(v -> {
            Chat.Room r = Chat.room(this, chat);
            if (r != null && r.group()) groupMenu(this, r, this::refresh);
        });
        headRow.addView(head, Ui.weight());
        // mr115: video and voice calls with live captions (one-to-one chats only)
        videoCall = Ui.icon(this, nie.translator.rtranslator.R.drawable.ic_g_videocam, Ui.TEAL, t("Video call with captions", "मथळ्यांसह व्हिडिओ कॉल"));
        voiceCall = Ui.icon(this, nie.translator.rtranslator.R.drawable.ic_g_call, Ui.TEAL, t("Voice call with captions", "मथळ्यांसह व्हॉइस कॉल"));
        videoCall.setOnClickListener(v -> call(true));
        voiceCall.setOnClickListener(v -> call(false));
        headRow.addView(voiceCall, Ui.iconSize(this));
        headRow.addView(videoCall, Ui.iconSize(this));
        root.addView(headRow);
        View line = new View(this);
        line.setBackgroundColor(Ui.LINE);
        root.addView(line, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(1))));

        scroll = new ScrollView(this);
        list = Ui.column(this);
        list.setPadding(dp(12), dp(12), dp(12), dp(12));
        scroll.addView(list);
        // 12-18 (the owner: the keyboard hid the newest messages): when the list gets shorter (keyboard up), keep the
        // newest message just above the box if you were at (or near) the bottom.
        scroll.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int oldH = ob - ot, newH = b - t;
            if (oldH <= 0 || newH >= oldH) return;
            int below = list.getHeight() - (scroll.getScrollY() + oldH);
            if (below <= dp(80)) scroll.post(() -> scroll.scrollTo(0, list.getBottom()));   // not fullScroll: it moves focus off the box
        });
        root.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        // "Correction" strip (only while a correction is being written)
        correctionBar = Ui.row(this);
        correctionBar.setBackgroundColor(Ui.MARI_TINT);
        correctionBar.setPadding(dp(16), dp(4), dp(4), dp(4));
        correctionBar.addView(Ui.text(this, t("Writing a correction. It goes as a new message marked \"Correction\".",
                "दुरुस्ती लिहित आहात. ती \"दुरुस्ती\" अशी खूण असलेला नवीन संदेश म्हणून जाईल."), Ui.SMALL, Ui.INK, false), Ui.weight());
        android.widget.ImageView noCorr = Ui.icon(this, nie.translator.rtranslator.R.drawable.ic_g_close, Ui.INK, t("Not a correction", "दुरुस्ती नाही"));
        noCorr.setOnClickListener(v -> setCorrecting(false));
        correctionBar.addView(noCorr, Ui.iconSize(this));
        correctionBar.setVisibility(View.GONE);
        root.addView(correctionBar);

        // mr113: the "check before sending" strip (filled by review(), hidden until then)
        checkStrip = Ui.column(this);
        checkStrip.setVisibility(View.GONE);
        root.addView(checkStrip, Ui.wide());

        // composer: the box on its own line; under it the speaking-language switch, the mic and Send. Two lines so
        // nothing is squeezed at the largest text size.
        LinearLayout composer = Ui.column(this);
        composer.setBackgroundColor(Ui.WHITE);
        composer.setPadding(dp(12), dp(8), dp(12), dp(8));
        input = new EditText(this);
        input.setHint(t("Message (English or मराठी)", "संदेश (मराठी किंवा English)"));
        input.setHintTextColor(Ui.MUTED);
        input.setTextColor(Ui.INK);
        input.setTextSize(Ui.MESSAGE);
        input.setBackground(Ui.round(this, Ui.GROUND, 24));
        input.setPadding(dp(18), dp(12), dp(18), dp(12));
        input.setMinHeight(dp(52));
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES | InputType.TYPE_TEXT_FLAG_AUTO_CORRECT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setMaxLines(5);
        input.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(Chat.MAX_TEXT - 16)});   // mr109: the relay's limit; mr113: room for "Correction: "
        composer.addView(input, Ui.wide());
        LinearLayout tools = Ui.row(this);
        speakIn = new Ui.LangSwitch(this, speakMarathi(chat));
        speakIn.view.setContentDescription(t("Language you will speak", "तुम्ही बोलणार ती भाषा"));
        tools.addView(speakIn.view, Ui.wrap());
        mic = new SpeakButton(this, input);   // Gappa's own speech model, as in History replies
        mic.setMarathi(speakIn.marathi());
        speakIn.onChange(() -> {
            // F1: speak English in a Marathi chat or Marathi in an English one; remembered for this chat
            if (!mic.setMarathi(speakIn.marathi())) {
                speakIn.set(mic.marathi());
                return;
            }
            prefs().edit().putString("chatSpeak:" + chat, speakIn.marathi() ? "mr" : "en").apply();
        });
        mic.onState(() -> {
            speakIn.setEnabled(!mic.busy());   // never changes under a recording
            if (mic.busy()) {   // mr114: a dictation starting makes any check stale
                composerRev++;
                if (pending != null) dismissCheck();
            }
        });
        LinearLayout.LayoutParams mp = Ui.wrap();
        mp.leftMargin = dp(8);
        tools.addView(mic.button(), mp);
        View gap = new View(this);
        tools.addView(gap, new LinearLayout.LayoutParams(0, 1, 1f));
        send = Ui.icon(this, nie.translator.rtranslator.R.drawable.ic_g_send, Ui.WHITE, t("Send", "पाठवा"));
        send.setBackground(Ui.round(this, Ui.TEAL, 26));
        send.setOnClickListener(v -> {
            if (pending != null) confirmSend();   // mr113: Send ✓, in the same spot
            else translateThenReview();
        });
        // mr113: changing the message after the check throws the check away; the next tap checks again
        input.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence a, int b, int c, int d) {
            }

            public void onTextChanged(CharSequence a, int b, int c, int d) {
            }

            public void afterTextChanged(android.text.Editable e) {
                composerRev++;
                if (pending != null && !Chat.stripWhatsAppHeaders(e.toString()).trim().equals(pending.body)) dismissCheck();
                if (!resumed && open.get() == ChatActivity.this) keepDraft();   // mr129: a dictation finishing after the screen was left
            }
        });
        tools.addView(send, new LinearLayout.LayoutParams(dp(64), dp(52)));
        composer.addView(tools, Ui.wide(this, 8));
        root.addView(composer);
        setContentView(root);
        open = new java.lang.ref.WeakReference<>(this);
        showDraft();
        nie.translator.rtranslator.tools.Listen.warm(this);   // mr126: the first tap on Listen shouldn't wait for the voice
        refresh();
    }

    private void showDraft() {
        input.setText(Drafts.get(this, chat));
        input.setSelection(input.getText().length());
    }

    /** mr115: the other person in a one-to-one chat, or null (groups, or a chat with only yourself). Pure, for tests. */
    static String peerOf(Chat.Room r, String me) {
        if (r == null || r.group() || r.members.size() != 2 || me == null || !r.members.contains(me)) return null;
        for (String id : r.members) if (!id.equals(me)) return id;
        return null;
    }

    private void call(boolean video) {
        Chat.Room r = Chat.room(this, chat);
        String peer = peerOf(r, Chat.myId(this));
        if (peer == null) return;
        if (nie.translator.rtranslator.tools.BatteryCheck.locked(this)) {   // 12-20 (the owner): fix the phone first
            final android.app.AlertDialog[] dlg = new android.app.AlertDialog[1];
            dlg[0] = new android.app.AlertDialog.Builder(this)
                    .setView(nie.translator.rtranslator.tools.BatteryCheck.lockCard(this, () -> { if (dlg[0] != null) dlg[0].dismiss(); }))
                    .create();
            dlg[0].show();
            return;
        }
        if (!nie.translator.rtranslator.cloud.ClaudeTranslator.online(this)) {
            android.widget.Toast.makeText(this, t("Calls need the internet.", "कॉलसाठी इंटरनेट लागते."), android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        if (mic.busy()) mic.cancel();   // the call needs the microphone
        CallActivity.dial(this, chat, peer, Chat.nameOf(this, peer), video);
    }

    private void setCorrecting(boolean on) {
        if (correcting != on) {
            composerRev++;
            if (pending != null) dismissCheck();
        }
        correcting = on;
        correctionBar.setVisibility(on ? View.VISIBLE : View.GONE);
        if (on) {
            input.requestFocus();
            android.view.inputmethod.InputMethodManager im = (android.view.inputmethod.InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (im != null) im.showSoftInput(input, 0);
        }
    }

    private void sendLook(boolean working) {
        send.setEnabled(!working && Chat.room(this, chat) != null);
        send.setAlpha(send.isEnabled() ? 1f : 0.45f);
        boolean confirm = pending != null && !working;
        send.setImageResource(confirm ? nie.translator.rtranslator.R.drawable.ic_g_check : nie.translator.rtranslator.R.drawable.ic_g_send);
        send.setImageTintList(android.content.res.ColorStateList.valueOf(confirm ? Ui.INK : Ui.WHITE));
        send.setBackground(Ui.round(this, confirm ? Ui.MARI : Ui.TEAL, 26));
        send.setContentDescription(working ? t("Translating…", "भाषांतर…") : confirm ? t("Send as shown", "दाखवल्याप्रमाणे पाठवा") : t("Send", "पाठवा"));
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        String c = intent.getStringExtra(EXTRA_CHAT);
        if (c != null && !c.equals(chat)) {
            // mr109 (review): each chat keeps its own unsent text, and a dictation for the old chat stops here
            if (mic != null) mic.cancel();
            keepDraft();
            chat = c;
            showDraft();
            shownCount = -1;
            showOriginal.clear();
            setCorrecting(false);
            dismissCheck();
            speakIn.set(speakMarathi(chat));   // each chat remembers its own speaking language
            mic.setMarathi(speakIn.marathi());
            Chat.openChat = chat;
            refresh();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        if (Ui.stale(this)) {   // text size changed in Settings
            recreate();
            return;
        }
        Chat.openChat = chat;
        Chat.addListener(changed);
        Chat.markRead(this, chat);
        Chat.lastActive = android.os.SystemClock.elapsedRealtime();
        main.post(poll);
        refresh();
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;
        keepDraft();
        if (chat.equals(Chat.openChat)) Chat.openChat = null;
        Chat.removeListener(changed);
        main.removeCallbacks(poll);
    }

    @Override
    public void onBackPressed() {
        // mr111: opened from a notification there is nothing under this screen: go to the chat list instead of leaving
        if (isTaskRoot()) startActivity(new Intent(this, ChatsActivity.class));
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        if (open.get() == this) open.clear();
        if (mic != null) mic.release();
        dismissCheck();
        nie.translator.rtranslator.tools.Listen.stop();
        super.onDestroy();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == SpeakButton.MIC_REQUEST && mic != null && grantResults.length > 0
                && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) mic.start();
    }

    private void refresh() {
        Chat.Room r = Chat.room(this, chat);
        if (r == null) {
            title.setText(t("Chat", "गप्पा"));
            subtitle.setText(t("This chat isn't available any more.", "ही गप्पा आता उपलब्ध नाही."));
        } else {
            title.setText(r.name);
            if (r.group()) {
                List<String> names = new ArrayList<>();
                for (String id : r.members) names.add(Chat.nameOf(this, id));
                subtitle.setText(android.text.TextUtils.join(", ", names) + t(" · tap for group options", " · गटाचे पर्याय: दाबा"));
            } else subtitle.setText(t("Each of you reads in your own language", "प्रत्येक जण आपल्या भाषेत वाचतो"));
        }
        sendLook(busy);
        String peer = r == null || !nie.translator.rtranslator.BuildConfig.CALLS ? null : peerOf(r, Chat.myId(this));   // calls: Gappa Test only for now
        videoCall.setVisibility(peer == null ? View.GONE : View.VISIBLE);
        voiceCall.setVisibility(peer == null ? View.GONE : View.VISIBLE);
        List<ChatDb.Msg> msgs = ChatDb.get(this).messages(chat, 300);
        String lang = Chat.myLang(this);
        String me = Chat.myId(this);
        JSONObject receipts = Chat.receipts(this, chat);
        list.removeAllViews();
        if (msgs.isEmpty()) {
            TextView hint = text(t("No messages yet. Write in English or Marathi: Gappa translates it, and you see what they'll read before it goes.",
                    "अजून संदेश नाहीत. मराठी किंवा इंग्रजीत लिहा: गप्पा भाषांतर करते, आणि पाठवण्यापूर्वी ते काय वाचतील ते तुम्हाला दिसते."), 16, Ui.MUTED, false);
            hint.setPadding(dp(12), dp(24), dp(12), dp(12));
            hint.setGravity(Gravity.CENTER);
            list.addView(hint);
        }
        for (ChatDb.Msg m : msgs) list.addView(CallLog.KIND.equals(m.kind) ? callLine(m) : bubble(m, r, lang, me, receipts));
        if (msgs.size() != shownCount) scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
        shownCount = msgs.size();
    }

    /** Claude, Offline or nothing: what made the translation shown with this message. */
    private View tagFor(String via) {
        if (via == null) return null;
        if (via.startsWith("claude")) return Ui.tag(this, true);
        if (via.startsWith("offline")) return Ui.tag(this, false);
        return null;
    }

    private View secondLine(String label, String body, int labelColor) {
        LinearLayout box = Ui.column(this);
        View rule = new View(this);
        rule.setBackgroundColor(0x33000000);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
        rp.topMargin = dp(6);
        rp.bottomMargin = dp(6);
        box.addView(rule, rp);
        box.addView(Ui.text(this, label, Ui.SMALL, labelColor, true));
        box.addView(Ui.text(this, body, Ui.BODY, Ui.INK, false));
        return box;
    }

    /** Build 8 (owner 12-19): a call in the chat: one centred line; a missed one in red. Tap to call back. */
    private View callLine(final ChatDb.Msg m) {
        boolean missed = CallLog.missed(m.text);
        String when = android.text.format.DateUtils.formatDateTime(this, m.time, android.text.format.DateUtils.FORMAT_SHOW_TIME);
        TextView v = Ui.text(this, CallLog.label(this, m) + " · " + when, Ui.SMALL, missed ? Ui.RED : Ui.MUTED, missed);
        v.setGravity(Gravity.CENTER);
        v.setPadding(dp(12), dp(6), dp(12), dp(6));
        v.setBackground(Ui.round(this, missed ? 0xFFFBE9E7 : Ui.TAG_BG, 14));
        boolean canCall = nie.translator.rtranslator.BuildConfig.CALLS && peerOf(Chat.room(this, chat), Chat.myId(this)) != null;
        if (canCall) {
            v.setContentDescription(CallLog.label(this, m) + ". " + t("Tap to call back", "परत कॉल करण्यासाठी टॅप करा"));
            v.setOnClickListener(x -> call(CallLog.video(m.text)));
        }
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_HORIZONTAL);
        row.setPadding(0, dp(6), 0, dp(6));
        row.addView(v, Ui.wrap());
        return row;
    }

    private View bubble(final ChatDb.Msg m, Chat.Room r, String lang, String me, JSONObject receipts) {
        LinearLayout b = Ui.column(this);
        b.setPadding(dp(14), dp(10), dp(10), dp(4));
        b.setBackground(m.mine ? Ui.round(this, Ui.TEAL_TINT, 18) : Ui.round(this, Ui.WHITE, 18, Ui.LINE));
        final String sender = Chat.nameOf(this, m.sender);
        if (!m.mine && r != null && r.group()) b.addView(Ui.text(this, sender, Ui.SMALL, Ui.TEAL_DARK, true));
        final boolean failed = m.mine && (m.state == ChatDb.FAILED || m.state == ChatDb.STUCK);
        final String shown = m.mine ? m.text : m.shown(lang);
        final boolean translated = !m.mine && m.translated(lang);
        TextView main = Ui.text(this, shown, Ui.MESSAGE, Ui.INK, false);
        main.setPadding(0, 0, dp(4), 0);
        b.addView(main);
        View tag = null;
        if (m.mine) {
            String other = m.otherSide();
            if (other != null && !other.trim().isEmpty() && !other.equals(m.text)) {
                String who = r != null && !r.group() ? t(r.name + " reads", r.name + " हे वाचतील") : t("They read", "ते हे वाचतील");
                b.addView(secondLine(who, other, Ui.TEAL_DARK));
                tag = "edited".equals(m.via) ? null : tagFor(m.via);
            }
        } else if (translated) {
            boolean both = prefs().getBoolean(PREF_BOTH, false) || showOriginal.contains(m.row);   // F4
            if (both) b.addView(secondLine(t(sender + " wrote", sender + " यांनी लिहिले"), m.text, Ui.MUTED));
            else {
                TextView more = Ui.text(this, t("Show the original", "मूळ संदेश दाखवा"), Ui.SMALL, Ui.MUTED, false);
                more.setPadding(0, dp(4), 0, 0);
                b.addView(more);
            }
            if ("offline_unsure".equals(m.via)) b.addView(Ui.text(this, MyLanguage.pick(this, Router.UNSURE_NOTE, Router.UNSURE_NOTE_MR), Ui.SMALL, Router.UNSURE_COLOR, false));
            tag = tagFor(m.via);
        }
        // bottom row: Listen (received), what translated it, time and ticks
        LinearLayout foot = Ui.row(this);
        foot.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        if (!m.mine) {
            android.widget.ImageView listen = Ui.icon(this, nie.translator.rtranslator.R.drawable.ic_g_listen, Ui.TEAL_DARK, t("Listen", "ऐका"));
            listen.setOnClickListener(v -> nie.translator.rtranslator.tools.Listen.say(this, shown, ChatTranslate.mostlyMarathi(shown)));
            foot.addView(listen, Ui.iconSize(this));
            foot.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        }
        if (tag != null) {
            LinearLayout.LayoutParams tp = Ui.wrap();
            tp.rightMargin = dp(8);
            foot.addView(tag, tp);
        }
        String when = m.time > 0 ? DateUtils.formatDateTime(this, m.time, DateUtils.FORMAT_SHOW_TIME) : "";
        String status = when;
        // mr131 (weak signal): it goes by itself, so it isn't shown as an error
        final boolean waiting = m.mine && m.state == ChatDb.FAILED && Chat.noLine;
        if (waiting) status = t("Waiting for signal. It goes by itself.", "सिग्नलची वाट पाहत आहे. आपोआप जाईल.");
        else if (m.mine && failed) status = t("Not sent. Tap to try again", "पाठवला नाही. पुन्हा प्रयत्नासाठी दाबा");
        int tk = r == null ? (m.seq > 0 ? 1 : 0) : Chat.ticks(m.seq, me, r.members, receipts);
        if (m.mine && !failed) status = when + "  " + Chat.tickText(tk);
        // 12-20 (the owner): a message still on one tick after an hour says so
        boolean late = m.mine && !failed && LateCheck.late(m.seq, m.time, tk, System.currentTimeMillis());
        if (late) status = status + "  " + t("Not delivered yet", "अजून पोहोचला नाही");
        TextView st = Ui.text(this, status, Ui.SMALL, failed && !waiting ? Ui.RED : late || waiting ? Ui.INK : Ui.MUTED, failed || late);
        // mr114 (review U5): TalkBack read the ticks as "check mark check mark eye"
        if (m.mine && !failed) st.setContentDescription(when + ", " + (tk == 0 ? t("sending", "पाठवत आहे") : tk == 1 ? t("sent", "पाठवला")
                : tk == 2 ? t("delivered", "पोहोचला") : t("read", "वाचला")));
        st.setPadding(0, dp(6), dp(6), dp(6));
        foot.addView(st);
        b.addView(foot, Ui.wide());
        b.setOnClickListener(v -> {
            if (failed) {
                ChatDb.get(this).setState(m.row, ChatDb.SENDING, 0, null);
                Chat.requestSync(getApplicationContext());
                refresh();
            } else if (translated) {
                if (!showOriginal.remove(m.row)) showOriginal.add(m.row);
                refresh();
            }
        });
        b.setOnLongClickListener(v -> {   // copy, delete for me (this phone only), or correct my own message
            final List<String> items = new ArrayList<>();
            items.add(t("Copy", "कॉपी करा"));
            items.add(t("Delete for me", "माझ्यासाठी हटवा"));
            if (m.mine) items.add(t("Send a correction", "दुरुस्ती पाठवा"));
            nie.translator.rtranslator.tools.Panel.list(this, null, items.toArray(new String[0]), which -> {
                if (which == 0) {
                    ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("Gappa", shown));
                    Toast.makeText(this, t("Copied", "कॉपी केले"), Toast.LENGTH_SHORT).show();
                } else if (which == 1) {
                    // F2: gone from this phone only, and it stays gone when the chat syncs again (ChatDb "gone")
                    new AlertDialog.Builder(this)
                            .setMessage(t("Delete this message from this phone? The others keep their copy.", "हा संदेश या फोनवरून हटवायचा? इतरांकडे त्यांची प्रत राहील."))
                            .setPositiveButton(t("Delete for me", "माझ्यासाठी हटवा"), (x, y) -> Chat.deleteMessage(this, m.row))
                            .setNegativeButton(android.R.string.cancel, null).show();
                } else {
                    setCorrecting(true);
                }
            }, null);
            return true;
        });
        FrameLayout row = new FrameLayout(this);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                m.mine ? Gravity.END : Gravity.START);
        lp.leftMargin = m.mine ? dp(40) : 0;
        lp.rightMargin = m.mine ? 0 : dp(40);
        lp.bottomMargin = dp(10);
        row.addView(b, lp);
        return row;
    }

    /** Translate on this phone, then show what the others will read (editable) before it goes. */
    private void translateThenReview() {
        // mr107: a line copied from WhatsApp starts "[12/18, 7:37 AM] Name: ": that header isn't part of the message
        final String body = Chat.stripWhatsAppHeaders(input.getText().toString()).trim();
        if (body.isEmpty() || busy || Chat.room(this, chat) == null) return;
        if (mic != null && mic.busy()) {   // mr109 (review): don't send half a dictation; the rest would land in the next message
            Toast.makeText(this, t("Still writing down what you said…", "तुम्ही जे बोललात ते अजून लिहित आहे…"), Toast.LENGTH_SHORT).show();
            return;
        }
        // mr109 (review): the chat this message is for, fixed now: a notification can switch the screen to another chat
        // while it translates
        final String toChat = chat;
        if (SENDING.contains(toChat)) {   // mr130: left and opened again: the first tap is still working on it
            Toast.makeText(this, t("Still sending…", "अजून पाठवत आहे…"), Toast.LENGTH_SHORT).show();
            return;
        }
        final int rev = composerRev;
        busy = true;
        SENDING.add(toChat);
        sendLook(true);
        input.setHint(t("Translating…", "भाषांतर होत आहे…"));
        final String lang = Chat.langOf(this, body);
        // mr112: a correction is a NEW message that says so at its start (the first one stays as it was sent)
        final boolean wasCorrection = correcting;
        final String text = wasCorrection ? ("mr".equals(lang) ? "दुरुस्ती: " : "Correction: ") + body : body;
        final Chat.Room r = Chat.room(this, toChat);
        final Context app = getApplicationContext();
        new Thread(() -> {
            // 12-18: fresh profile first, so a language the others changed a minute ago counts (was up to 10 min stale)
            try {
                Chat.refreshMe(app);
            } catch (Throwable ignored) {
            }
            if (!Chat.needsTranslation(lang, Chat.myId(app), r.members, Chat.langs(app))) {
                // everyone else reads this language too: no translation, nothing to review
                final boolean saved = Chat.send(app, toChat, text, lang, "", "same");
                main.post(() -> {
                    SENDING.remove(toChat);
                    busy = false;                       // 12-18: this path used to leave the button on "Translating…"
                    idleComposer();
                    if (saved) sent(toChat, body, wasCorrection); else notSaved();
                });
                return;
            }
            Router.Routed out;
            try {
                out = Router.translateChat(app, text, "mr".equals(lang), Chat.earlier(app, toChat), Me.asSender(app), r.name);
            } catch (Throwable e) {
                out = null;
            }
            final Router.Routed res = out;
            main.post(() -> {
                SENDING.remove(toChat);
                busy = false;
                idleComposer();
                boolean translatedOk = res != null && res.text != null && !res.text.trim().isEmpty();
                if (isFinishing() || isDestroyed() || !toChat.equals(chat)) {
                    sendAfterLeaving(toChat, body, text, lang, translatedOk ? res : null, wasCorrection);
                    return;
                }
                // mr114 (ChatGPT review MUST 4): the message changed while it was translating (typed, dictated, correction
                // switched, other chat): this result is for old text, so nothing is shown or sent from it
                if (rev != composerRev) {
                    Toast.makeText(this, t("The message changed while translating. Tap Send again.", "भाषांतर होत असताना संदेश बदलला. पुन्हा पाठवा दाबा."), Toast.LENGTH_SHORT).show();
                    return;
                }
                // mr112 (F6): "Check before sending" is on for everyone unless switched off in Settings. Off: a good
                // translation goes straight out. A failed translation always asks.
                if (translatedOk && !prefs().getBoolean(PREF_CHECK, false)) {
                    if (Chat.send(app, toChat, text, lang, res.text.trim(), res.route, res.rowsFor(res.text))) {
                        sent(toChat, body, wasCorrection);
                    } else notSaved();
                } else review(toChat, body, text, lang, res, wasCorrection);
            });
        }).start();
    }

    /**
     * mr130 (owner 12-26): Send was tapped and the chat was left before the translation came back. A good translation
     * still goes out. Not when it failed, when "Check before sending" is on, or when the text was changed since: then
     * it stays in that chat's box and a short note says so.
     */
    private void sendAfterLeaving(String toChat, String body, String text, String lang, Router.Routed good, boolean wasCorrection) {
        ChatActivity now = open.get();
        boolean shown = now != null && now != this && toChat.equals(now.chat);
        String box = shown ? now.input.getText().toString() : Drafts.get(this, toChat);
        if (!Drafts.isSent(box, body)) return;   // changed or emptied meanwhile: that is the newer wish
        if (good != null && !prefs().getBoolean(PREF_CHECK, false)
                && Chat.send(getApplicationContext(), toChat, text, lang, good.text.trim(), good.route, good.rowsFor(good.text))) {
            sent(toChat, body, wasCorrection);
            return;
        }
        Toast.makeText(getApplicationContext(), t("Message not sent yet. It's still in the chat's box.",
                "संदेश अजून पाठवला नाही. तो त्या गप्पेच्या बॉक्समध्ये आहे."), Toast.LENGTH_LONG).show();
    }

    private void idleComposer() {
        sendLook(false);
        input.setHint(t("Message (English or मराठी)", "संदेश (मराठी किंवा English)"));
    }

    private void sent(String toChat, String body, boolean wasCorrection) {
        clearDraft(toChat, body);
        if (wasCorrection && toChat.equals(chat)) setCorrecting(false);
    }

    /** mr109: the sent text leaves the box (or the saved draft, if the screen moved to another chat meanwhile). */
    private void notSaved() {
        Toast.makeText(this, t("Couldn't save the message on this phone (storage full?). It's still in the box.",
                "संदेश या फोनवर जतन झाला नाही (जागा भरली?). तो बॉक्समध्ये आहे."), Toast.LENGTH_LONG).show();
    }

    private void clearDraft(String forChat, String sent) {
        Drafts.sent(this, forChat, sent);
        if (forChat.equals(chat)) clearBox(sent);
        // mr129: the chat was left and opened again while this went out: the new screen shows the same text
        ChatActivity now = open.get();
        if (now != null && now != this && forChat.equals(now.chat)) now.clearBox(sent);
    }

    /** Only if the box still holds what was sent (words typed meanwhile stay). */
    private void clearBox(String sent) {
        if (Drafts.isSent(input.getText().toString(), sent)) input.setText("");
    }

    private TextView label(String s) {
        TextView t = Ui.text(this, s, Ui.SMALL, Ui.MUTED, true);
        t.setPadding(0, dp(14), 0, dp(2));
        return t;
    }

    /**
     * mr112 (F6) "Check before sending", mr113 as a strip above the box (the owner: the sheet was clunky). The keyboard
     * and the chat stay. It shows the approximate meaning in the writer's language (this phone's OFFLINE translator
     * reading the outgoing text back: no cost), the tag of what translated it, the translation itself behind
     * "Show …" (open for Marathi readers), and "Ask Claude" (one Claude request, only when tapped). Send turns into
     * ✓ in the same place: it sends exactly what the strip shows (frozen). Typing in the box throws the check away.
     */
    private void review(final String toChat, final String body, final String text, final String lang, final Router.Routed res, final boolean wasCorrection) {
        final String translation = res == null || res.text == null ? "" : res.text.trim();
        final boolean byClaude = res != null && "claude".equals(res.route);
        final Context app = getApplicationContext();
        dismissCheck();
        final Pending p = new Pending();
        p.toChat = toChat;
        p.body = body;
        p.text = text;
        p.lang = lang;
        p.translation = translation;
        p.route = res == null ? "none" : translation.isEmpty() ? "none" : res.route;
        p.wasCorrection = wasCorrection;
        p.res = res;
        p.rev = composerRev;
        pending = p;

        LinearLayout box = Ui.column(this);
        box.setPadding(dp(16), dp(10), dp(8), dp(8));
        final TextView meaning = Ui.text(this, "", Ui.MESSAGE, Ui.INK, false);
        final TextView claudeSays = Ui.text(this, "", Ui.BODY, Ui.INK, false);
        claudeSays.setVisibility(View.GONE);
        // mr114 (review U3): TalkBack hears the read-back and Claude's answer when they arrive
        meaning.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        claudeSays.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        LinearLayout head = Ui.row(this);
        if (translation.isEmpty()) {
            head.addView(Ui.text(this, t("Couldn't translate it (no connection, and the language files aren't on this phone yet?). Tap ✓ to send it as written.",
                    "भाषांतर झाले नाही (नेटवर्क नाही, आणि भाषेच्या फाइल्स अजून या फोनवर नाहीत?). जसे लिहिले तसे पाठवायला ✓ दाबा."), Ui.BODY, Router.UNSURE_COLOR, false), Ui.weight());
        } else {
            head.addView(Ui.text(this, t("They'll read it as:", "ते असे वाचतील:"), Ui.SMALL, Ui.MUTED, true), Ui.weight());
            head.addView(Ui.tag(this, byClaude), Ui.wrap());
        }
        android.widget.ImageView close = Ui.icon(this, nie.translator.rtranslator.R.drawable.ic_g_close, Ui.INK, t("Close the check, don't send", "तपासणी बंद करा, पाठवू नका"));
        close.setOnClickListener(v -> dismissCheck());
        head.addView(close, Ui.iconSize(this));
        box.addView(head);
        if (!translation.isEmpty()) {
            meaning.setText(t("Working it out…", "काढत आहे…"));
            meaning.setTextColor(Ui.MUTED);
            box.addView(meaning);
            if (res.unsure()) box.addView(Ui.text(this, res.unsureNote(this), Ui.SMALL, Router.UNSURE_COLOR, false));
            String note = t("Rough read-back by this phone: check the meaning, not the grammar.", "या फोनने केलेले अंदाजे उलट-वाचन: अर्थ तपासा, व्याकरण नाही.");
            if (!byClaude) note += " " + t("(Same offline translator, so not an independent check.)", "(तोच ऑफलाइन अनुवादक, त्यामुळे स्वतंत्र तपासणी नाही.)");
            TextView n = Ui.text(this, note, Ui.SMALL, Ui.MUTED, false);
            n.setPadding(0, dp(2), 0, 0);
            box.addView(n);
            // the translation itself, open for people who read Marathi, behind "Show …" for the others
            final TextView target = Ui.text(this, translation, Ui.MESSAGE, Ui.INK, false);
            target.setBackground(Ui.round(this, Ui.TEAL_TINT, 14));
            target.setPadding(dp(12), dp(8), dp(12), dp(8));
            final boolean open = MyLanguage.isMarathi(this);
            target.setVisibility(open ? View.VISIBLE : View.GONE);
            box.addView(target, Ui.wide(this, 6));
            box.addView(claudeSays, Ui.wide(this, 6));

            // mr114 (self-review): a flow row, so "Ask Claude" drops to a second line at the largest text instead of
            // being cut off at the edge of a sideways scroller
            nie.translator.rtranslator.tools.gui.messages.FlowRow links = new nie.translator.rtranslator.tools.gui.messages.FlowRow(this);
            final boolean toMarathi = !"mr".equals(lang);
            final String showLabel = toMarathi ? t("Show Marathi", "मराठी दाखवा") : t("Show English", "English दाखवा");
            final String hideLabel = toMarathi ? t("Hide Marathi", "मराठी लपवा") : t("Hide English", "English लपवा");
            final TextView show = Ui.outline(this, open ? hideLabel : showLabel, Ui.TEAL_DARK);
            show.setOnClickListener(v -> {
                boolean nowOpen = target.getVisibility() != View.VISIBLE;
                target.setVisibility(nowOpen ? View.VISIBLE : View.GONE);
                show.setText(nowOpen ? hideLabel : showLabel);
            });
            links.addView(show, new android.view.ViewGroup.MarginLayoutParams(Ui.wrap()));
            if (nie.translator.rtranslator.cloud.ClaudeTranslator.enabled(this) && !"offline".equals(Router.route(this))) {
                final TextView ask = Ui.outline(this, t("Ask Claude", "Claude ला विचारा"), Ui.TEAL_DARK);
                ask.setOnClickListener(v -> {
                    ask.setEnabled(false);
                    ask.setText(t("Asking Claude…", "Claude ला विचारत आहे…"));
                    new Thread(() -> {
                        final nie.translator.rtranslator.cloud.SendCheck.Answer a = nie.translator.rtranslator.cloud.SendCheck.ask(app, text, translation, "mr".equals(lang), "mr".equals(lang));   // explained in the language the message was written in
                        main.post(() -> {
                            if (pending != p) return;
                            claudeSays.setVisibility(View.VISIBLE);
                            claudeSays.setBackground(Ui.round(this, a != null && !a.same ? Ui.MARI_TINT : Ui.GROUND, 14));
                            claudeSays.setPadding(dp(12), dp(8), dp(12), dp(8));
                            if (a == null) {
                                claudeSays.setText(t("Couldn't reach Claude just now.", "आत्ता Claude शी संपर्क झाला नाही."));
                                ask.setEnabled(true);
                                ask.setText(t("Ask Claude", "Claude ला विचारा"));
                            } else {
                                claudeSays.setText(t("Claude reads it as: ", "Claude च्या मते याचा अर्थ: ") + a.says + "\n"
                                        + (a.same ? t("Claude thinks the meaning is the same.", "Claude च्या मते अर्थ तोच आहे.")
                                        : t("Different from what you wrote", "तुम्ही लिहिलेल्यापेक्षा वेगळे") + (a.why.isEmpty() ? "." : ": " + a.why)));
                                ask.setVisibility(View.GONE);
                            }
                            claudeSays.post(() -> claudeSays.requestRectangleOnScreen(new android.graphics.Rect(0, 0, claudeSays.getWidth(), claudeSays.getHeight()), false));
                        });
                    }, "ask-claude").start();
                });
                android.view.ViewGroup.MarginLayoutParams ap = new android.view.ViewGroup.MarginLayoutParams(Ui.wrap());
                ap.leftMargin = dp(8);
                ap.topMargin = dp(4);
                links.addView(ask, ap);
            }
            box.addView(links, Ui.wide(this, 8));
            // the read-back: this phone's offline translator, off the main thread; never holds up Send ✓
            new Thread(() -> {
                String back;
                try {
                    back = nie.translator.rtranslator.tools.ModelStore.problems(app).isEmpty()
                            ? ChatTranslate.translate(app, translation, !"mr".equals(lang)) : null;
                } catch (Throwable e) {
                    back = "";
                }
                final String shown = back;
                main.post(() -> {
                    if (pending != p) return;
                    if (shown == null) meaning.setText(t("Not available until the language files finish downloading. You can still send.",
                            "भाषेच्या फाइल्स डाउनलोड होईपर्यंत उपलब्ध नाही. तरीही पाठवू शकता."));
                    else if (shown.trim().isEmpty()) meaning.setText(t("Couldn't read it back this time. You can still send.", "या वेळी उलट वाचता आले नाही. तरीही पाठवू शकता."));
                    else {
                        meaning.setText(shown.trim());
                        meaning.setTextColor(Ui.INK);
                    }
                });
            }, "read-back").start();
        }

        // never more than ~40 % of the screen: at the largest text it scrolls inside itself and never covers the box
        final int cap = (int) (getResources().getDisplayMetrics().heightPixels * 0.4f);
        ScrollView sv = new ScrollView(this) {
            @Override
            protected void onMeasure(int w, int h) {
                int size = View.MeasureSpec.getSize(h);
                int mode = View.MeasureSpec.getMode(h);
                // mr114 (self-review): with the keyboard up at XL text, 40 % of the whole screen pushed the message box
                // off screen; now also at most 30 % of what is visible right now
                android.graphics.Rect vis = new android.graphics.Rect();
                getWindowVisibleDisplayFrame(vis);
                int capNow = vis.height() > 0 ? Math.min(cap, (int) (vis.height() * 0.3f)) : cap;
                int max = mode == View.MeasureSpec.UNSPECIFIED ? capNow : Math.min(capNow, size);
                super.onMeasure(w, View.MeasureSpec.makeMeasureSpec(max, View.MeasureSpec.AT_MOST));
            }
        };
        sv.addView(box);
        checkStrip.removeAllViews();
        checkStrip.setBackgroundColor(Ui.WHITE);
        View line = new View(this);
        line.setBackgroundColor(Ui.LINE);
        checkStrip.addView(line, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)));
        checkStrip.addView(sv, Ui.wide());
        checkStrip.setVisibility(View.VISIBLE);
        if (Ui.talkBackOn(this)) checkStrip.announceForAccessibility(translation.isEmpty()
                ? t("Couldn't translate. Tap Send again to send it as written.", "भाषांतर झाले नाही. जसे लिहिले तसे पाठवायला पुन्हा पाठवा दाबा.")
                : t("Check before sending. Tap Send again to send.", "पाठवण्याआधी तपासा. पाठवायला पुन्हा पाठवा दाबा."));
        sendLook(false);
        new nie.translator.rtranslator.tools.Diagnostics.Row("chat_check").note(translation.isEmpty() ? "no translation" : byClaude ? "claude" : "offline").log();
    }

    /** Send ✓: exactly what the strip showed, once. */
    private void confirmSend() {
        final Pending p = pending;
        if (p == null || p.done) return;   // one tap, one message
        if (mic != null && mic.busy()) return;   // mr114: never while a dictation is still being written down
        if (p.rev != composerRev || !Chat.stripWhatsAppHeaders(input.getText().toString()).trim().equals(p.body)) {   // stale
            dismissCheck();
            return;
        }
        p.done = true;
        dismissCheck();
        if (!p.toChat.equals(chat)) return;   // mr109: the screen moved to another chat: don't send
        if (Chat.send(this, p.toChat, p.text, p.lang, p.translation, p.route, p.res == null ? null : p.res.rowsFor(p.translation))) {
            sent(p.toChat, p.body, p.wasCorrection);
        } else notSaved();
    }

    /** Closes the strip; nothing is sent and the message stays in the box. */
    private void dismissCheck() {
        pending = null;
        if (checkStrip != null) {
            checkStrip.removeAllViews();
            checkStrip.setVisibility(View.GONE);
        }
        if (send != null) sendLook(busy);
    }

    /** mr101: deletes this chat's messages from this phone only, after a check. */
    static void confirmDeleteChat(final Activity a, final Chat.Room r) {
        new AlertDialog.Builder(a)
                .setMessage(MyLanguage.pick(a, "Delete the messages with " + r.name + " from this phone? The others keep their copies.",
                        r.name + " यांच्यासोबतचे संदेश या फोनवरून हटवायचे? इतरांकडे त्यांच्या प्रती राहतील."))
                .setPositiveButton(MyLanguage.pick(a, "Delete", "हटवा"), (d, w) -> Chat.deleteChat(a, r.id))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /** Group options: rename, add people, remove people (the maker only), leave, delete messages here. */
    static void groupMenu(final Activity a, final Chat.Room r, final Runnable done) {
        final Handler main = new Handler(Looper.getMainLooper());
        final String me = Chat.myId(a);
        final boolean maker = me.equals(r.by);
        List<String> items = new ArrayList<>();
        items.add(MyLanguage.pick(a, "Rename the group", "गटाचे नाव बदला"));
        items.add(MyLanguage.pick(a, "Add people", "लोक जोडा"));
        if (maker) items.add(MyLanguage.pick(a, "Remove people", "लोक काढा"));
        items.add(MyLanguage.pick(a, "Leave the group", "गट सोडा"));
        final int deleteAt = items.size();
        items.add(MyLanguage.pick(a, "Delete the messages on this phone", "या फोनवरील संदेश हटवा"));
        nie.translator.rtranslator.tools.Panel.list(a, r.name, items.toArray(new String[0]), which -> {
                    String chosen = items.get(which);
                    if (which == deleteAt) {
                        confirmDeleteChat(a, r);
                    } else if (which == 0) {
                        final EditText name = new EditText(a);
                        name.setText(r.name);
                        new AlertDialog.Builder(a).setTitle(chosen).setView(name)
                                .setPositiveButton(android.R.string.ok, (x, y) -> run(a, main, done, () -> Chat.editGroup(a, r.id, name.getText().toString().trim(), null, null)))
                                .setNegativeButton(android.R.string.cancel, null).show();
                    } else if (which == 1 || (maker && which == 2)) {
                        final boolean adding = which == 1;
                        final List<String[]> pick = new ArrayList<>();
                        for (String[] p : Chat.people(a)) if (r.members.contains(p[0]) != adding) pick.add(p);
                        if (pick.isEmpty()) {
                            Toast.makeText(a, MyLanguage.pick(a, "Nobody to pick", "कोणीही नाही"), Toast.LENGTH_SHORT).show();
                            return;
                        }
                        String[] names = new String[pick.size()];
                        for (int i = 0; i < names.length; i++) names[i] = pick.get(i)[1];
                        final boolean[] on = new boolean[names.length];
                        new AlertDialog.Builder(a).setTitle(chosen).setMultiChoiceItems(names, on, (x, i, c) -> on[i] = c)
                                .setPositiveButton(android.R.string.ok, (x, y) -> {
                                    List<String> ids = new ArrayList<>();
                                    for (int i = 0; i < on.length; i++) if (on[i]) ids.add(pick.get(i)[0]);
                                    if (ids.isEmpty()) return;
                                    run(a, main, done, () -> Chat.editGroup(a, r.id, null, adding ? ids : null, adding ? null : ids));
                                })
                                .setNegativeButton(android.R.string.cancel, null).show();
                    } else {
                        new AlertDialog.Builder(a).setMessage(MyLanguage.pick(a, "Leave \"" + r.name + "\"? Its messages stay on this phone.", "\"" + r.name + "\" सोडायचा? संदेश या फोनवर राहतील."))
                                .setPositiveButton(chosen, (x, y) -> run(a, main, () -> {
                                    if (a instanceof ChatActivity) a.finish();
                                    else done.run();
                                }, () -> Chat.editGroup(a, r.id, null, null, java.util.Collections.singletonList(me))))
                                .setNegativeButton(android.R.string.cancel, null).show();
                    }
                }, null);
    }

    private interface Job {
        boolean run();
    }

    private static void run(final Activity a, final Handler main, final Runnable done, final Job job) {
        final Context app = a.getApplicationContext();
        Chat.io.execute(() -> {
            boolean ok = job.run();
            main.post(() -> {
                if (!ok) Toast.makeText(a, MyLanguage.pick(app, "That didn't work (no connection?)", "झाले नाही (नेटवर्क?)"), Toast.LENGTH_SHORT).show();
                done.run();
            });
        });
    }

    private int dp(int v) {
        return Ui.dp(this, v);
    }

    private TextView text(String s, int sp, int color, boolean bold) {
        return Ui.text(this, s, sp, color, bold);
    }
}

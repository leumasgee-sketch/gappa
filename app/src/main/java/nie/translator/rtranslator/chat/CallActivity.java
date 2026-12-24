package nie.translator.rtranslator.chat;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.webrtc.RendererCommon;
import org.webrtc.RendererCommon.RendererEvents;
import org.webrtc.SurfaceViewRenderer;

import java.util.ArrayList;
import java.util.List;

import nie.translator.rtranslator.R;
import nie.translator.rtranslator.family.MyLanguage;
import nie.translator.rtranslator.tools.Ui;

/**
 * mr131 (owner 12-26): their whole picture on top (left when sideways), everything said under it (right), a bar between
 * them to drag; see place(), CallWords and CallSplit. Before that:
 * mr115: the call screen. Their video fills the screen (a big name for voice calls). Build 4 (owner 12-19: only what the reader can
 * read): one caption strip at the bottom with only their newest line in the reader's language (at
 * most 3 lines, phrase captions, not word by word), small chips for cues, five equal button slots with hang-up centred;
 * on video the buttons hide after 4 s and come back on a tap. Speaking cues (owner 12-19):
 *   - "Maya is speaking …" while the other person talks, before their caption arrives;
 *   - this person's own talk bar fills while they speak and turns marigold at 8 s: "Pause so they can read";
 *   - "Your turn" for a few seconds after their caption lands and they've stopped;
 *   - optional hold-to-talk (in ⋯);
 *   - a one-time tip before the first call;
 *   - this person sees one small status line for their own words (translating / sent / ✓ shown; build 8: "read" overclaimed).
 */
public class CallActivity extends Activity {
    static final String EXTRA_CHAT = "chat", EXTRA_CALL = "call", EXTRA_PEER = "peer", EXTRA_NAME = "name", EXTRA_VIDEO = "video",
            EXTRA_INCOMING = "incoming", EXTRA_ANSWER = "answer";
    private static final int PERMS = 41;
    private static final String PREF_TIP = "callTipSeen", PREF_COACH = "callCoachShown";
    private static final int COACH_TIMES = 3;   // "Short sentences translate better": the first few long phrases only

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable refresher = () -> main.post(this::refresh);
    private CallSession s;
    private boolean begun;

    private FrameLayout root, stage;
    private LinearLayout panel;
    private CallWords words;
    private FrameLayout handle;
    private View grip;
    private CallSession wordsOf;
    private SurfaceViewRenderer remoteView, localView;
    private boolean renderersReady;
    private TextView nameView, statusView, bigInitial, theyTalkView, theirMain, mineView, nudgeView, turnView, noteView;
    private View talkFill;
    private LinearLayout top, talkTrack, controls, incomingBox, captionsBox, holdBox, talkModeRow;
    private TextView openMicB, holdModeB, holdB;
    private ImageView muteB, camB, speakerB;
    // build 3: one-tap replies, their reply, overlap, earlier captions, coaching
    private TextView reactionView, overlapView, carefulView, mutedBar, levelView, readingView;
    private long lastTouch = SystemClock.elapsedRealtime();
    private boolean coachingThisPhrase, phraseCounted;

    // ------------------------------------------------------------------------------------------- intents

    /** Calling out from a chat. */
    static void dial(Activity from, String chat, String peerId, String peerName, boolean video) {
        CallSession s = CallSession.dial(from, chat, peerId, peerName, video);
        if (s == null) {
            CallSession cur = CallSession.current();
            if (cur != null) from.startActivity(returnIntent(from));   // already on a call: show it
            return;
        }
        from.startActivity(new Intent(from, CallActivity.class).putExtra(EXTRA_CALL, s.call));
    }

    static Intent incomingIntent(Context c, String chat, String call, String from, String name, boolean video, boolean answer) {
        return new Intent(c, CallActivity.class).putExtra(EXTRA_CHAT, chat).putExtra(EXTRA_CALL, call).putExtra(EXTRA_PEER, from)
                .putExtra(EXTRA_NAME, name).putExtra(EXTRA_VIDEO, video).putExtra(EXTRA_INCOMING, true).putExtra(EXTRA_ANSWER, answer)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .setData(android.net.Uri.parse("gappa-call:" + call + (answer ? "/answer" : "")));   // distinct PendingIntents
    }

    static Intent returnIntent(Context c) {
        return new Intent(c, CallActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
    }

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(MyLanguage.wrap(base));
    }

    private String t(String en, String mr) {
        return MyLanguage.pick(this, en, mr);
    }

    private int dp(float v) {
        return Ui.dp(this, v);
    }

    // ------------------------------------------------------------------------------------------- set-up

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (!nie.translator.rtranslator.BuildConfig.CALLS) {   // review A8: no calls in this build
            finish();
            return;
        }
        setVolumeControlStream(android.media.AudioManager.STREAM_VOICE_CALL);   // build 8: volume keys = their voice
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true);   // answer without unlocking, like a phone call
            setTurnScreenOn(true);
        } else {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        build();
        take(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        take(intent);
    }

    private void take(Intent i) {
        final CallSession before = s;
        if (i.getBooleanExtra(EXTRA_INCOMING, false)) {
            String call = i.getStringExtra(EXTRA_CALL);
            CallSession cur = CallSession.current();
            if (cur != null && cur.state() != CallSession.State.ENDED && !cur.call.equals(call)) {
                s = cur;   // another call is on: stay on it
            } else {
                s = CallSession.incoming(this, i.getStringExtra(EXTRA_CHAT), call, i.getStringExtra(EXTRA_PEER), i.getStringExtra(EXTRA_NAME),
                        i.getBooleanExtra(EXTRA_VIDEO, true));
                if (s != before) begun = false;   // mr118 (review M2): this screen is reused (singleTask) for a NEW call
                if (s != null && i.getBooleanExtra(EXTRA_ANSWER, false) && s.state() == CallSession.State.RINGING_IN) answer();
            }
        } else {
            s = CallSession.current();
        }
        if (s != before) {
            begun = false;
            if (before != null) {
                try {
                    before.detach(refresher, localView, remoteView);
                } catch (Throwable ignored) {
                }
            }
        }
        if (s == null) {
            finish();
            return;
        }
        s.listen(refresher);
        if (s.started()) {   // the screen was closed and opened again during the call
            begun = true;
            main.removeCallbacks(ticker);
            main.post(ticker);
        } else if (s.outgoing && !begun && s.state() == CallSession.State.RINGING_OUT) start();
        refresh();
    }

    private void answer() {
        CallRing.cancel(this, s.call);
        start();
    }

    /** Ask for the microphone (and camera for video), then ring out or join. */
    private void start() {
        if (begun) return;
        begun = true;
        List<String> need = new ArrayList<>();
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) need.add(Manifest.permission.RECORD_AUDIO);
        if (s.video() && checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) need.add(Manifest.permission.CAMERA);
        if (need.isEmpty()) go();
        else requestPermissions(need.toArray(new String[0]), PERMS);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code == PERMS) go();
    }

    private void go() {
        boolean mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
        boolean cam = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
        boolean partner = TestPartner.on(this);   // Gappa Test partner phone: no camera, no tip (nobody is looking at it)
        s.begin(cam && (!partner || TestPartner.camera(this)), mic);
        if (!partner && !androidx.preference.PreferenceManager.getDefaultSharedPreferences(this).getBoolean(PREF_TIP, false)) tip();
        main.removeCallbacks(ticker);
        main.post(ticker);
        refresh();
    }

    /** First call only: how captions work (and why pausing matters). */
    private void tip() {
        if (isFinishing() || isDestroyed()) return;   // mr118: a closing screen leaked this dialog (test phone 17:52)
        androidx.preference.PreferenceManager.getDefaultSharedPreferences(this).edit().putBoolean(PREF_TIP, true).apply();
        new AlertDialog.Builder(this, nie.translator.rtranslator.R.style.GappaDialog)
                .setTitle(t("Captions on Gappa calls", "गप्पा कॉलवरील मथळे"))
                .setMessage(t("Say a sentence, then pause. After each pause your words appear on their screen in their language. "
                                + "Their words appear here the same way.\n\nA thin bar fills while you talk. When it turns orange, pause so they can read.\n\n"
                                + "\"✓ shown\" above your words means their screen has shown them for a few seconds. "
                                + "Drag the words to read back. Drag the bar above them to give the words or the picture more room. "
                                + "Long-press their words to ask what they meant. On video calls the buttons hide after "
                                + "a few seconds: tap the screen to bring them back.\n\n"
                                + "🧠 Hard topic (in ⋯): for medical, money, land or plans with numbers. Captions use the fuller Claude model "
                                + "and are slower; both people should speak slowly. Tap it again when the hard part is over. Captions can still be wrong: "
                                + "check names, numbers and \"not\" out loud.\n\n"
                                + (CallMemory.tiny(this) ? "This device has too little memory to write down your words. Theirs are written down on their phone; to translate" : "Your words are written down on your phone; to translate")
                                + " them they go through Gappa's server to Claude, unless "
                                + "\"Translate offline only\" is on. Then they stay on the phones, unless you accept an offer to translate both sides. "
                                + "Gappa doesn't save the call or its captions.",
                        "एक वाक्य बोला, मग थांबा. प्रत्येक थांब्यानंतर तुमचे शब्द त्यांच्या भाषेत त्यांच्या स्क्रीनवर दिसतात. "
                                + "त्यांचे शब्द इथे तसेच दिसतात.\n\nतुम्ही बोलताना एक पातळ पट्टी भरते. ती केशरी झाली की थांबा, म्हणजे त्यांना वाचता येईल.\n\n"
                                + "तुमच्या शब्दांवर \"✓ दाखवले\" म्हणजे त्यांच्या स्क्रीनवर ते काही सेकंद दिसले. "
                                + "मागचे वाचण्यासाठी शब्द वर-खाली सरकवा. शब्दांना किंवा चित्राला जास्त जागा देण्यासाठी मधली पट्टी सरकवा. "
                                + "त्यांना काय म्हणायचे होते हे विचारण्यासाठी त्यांच्या शब्दांवर दाबून ठेवा. व्हिडिओ कॉलवर बटणे "
                                + "काही सेकंदांनी लपतात: परत आणण्यासाठी स्क्रीनवर टॅप करा.\n\n"
                                + "🧠 अवघड विषय (⋯ मध्ये): औषध, पैसे, जमीन किंवा आकड्यांच्या योजना यांसाठी. मथळे मोठे Claude मॉडेल वापरतात "
                                + "आणि उशिरा येतात; दोघांनीही हळू बोलावे. अवघड भाग संपल्यावर पुन्हा टॅप करा. मथळे तरीही चुकू शकतात: "
                                + "नावे, आकडे आणि \"नाही\" मोठ्याने तपासा.\n\n"
                                + (CallMemory.tiny(this) ? "या फोनमध्ये मेमरी कमी असल्यामुळे तुमचे शब्द लिहिले जात नाहीत. त्यांचे शब्द त्यांच्या फोनवर लिहिले जातात; भाषांतरासाठी" : "तुमचे शब्द तुमच्या फोनवर लिहिले जातात; भाषांतरासाठी")
                                + " ते गप्पा सर्व्हरमार्फत Claude कडे जातात, "
                                + "\"Translate offline only\" चालू असल्यास नाही. तेव्हा ते फोनवरच राहतात, जोपर्यंत तुम्ही दोन्ही बाजूंच्या भाषांतराची ऑफर स्वीकारत नाही. "
                                + "गप्पा कॉल किंवा त्याचे मथळे जतन करत नाही."))
                .setPositiveButton(t("OK", "ठीक आहे"), null)
                .show();
    }

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (s == null || isFinishing()) return;
            s.tick();
            refreshCues();
            if (s.state() != CallSession.State.ENDED) main.postDelayed(this, 200);
        }
    };

    // ------------------------------------------------------------------------------------------- views

    private void build() {
        root = new FrameLayout(this);
        root.setBackgroundColor(0xFF101615);

        stage = new FrameLayout(this);   // their picture, my small one and the name; the words never lie on it
        root.addView(stage, new FrameLayout.LayoutParams(-1, -1));
        remoteView = new SurfaceViewRenderer(this);
        stage.addView(remoteView, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        bigInitial = Ui.text(this, "", 72, Ui.WHITE, true);
        bigInitial.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams bi = new FrameLayout.LayoutParams(dp(140), dp(140), Gravity.CENTER_HORIZONTAL | Gravity.TOP);
        bi.topMargin = dp(150);
        bigInitial.setBackground(Ui.round(this, Ui.TEAL, 70));
        stage.addView(bigInitial, bi);

        localView = new SurfaceViewRenderer(this);
        localView.setZOrderMediaOverlay(true);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(96), dp(128), Gravity.TOP | Gravity.END);
        lp.topMargin = dp(84);
        lp.rightMargin = dp(12);
        stage.addView(localView, lp);

        // top: who, and how the call is going (small; hides with the buttons on video calls)
        top = Ui.column(this);
        top.setPadding(dp(18), dp(14), dp(18), dp(10));
        top.setBackground(new android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x99000000, 0x00000000}));
        nameView = Ui.text(this, "", 22, Ui.WHITE, true);
        statusView = Ui.text(this, "", Ui.SMALL, 0xFFDDE6E4, false);
        nameView.setShadowLayer(4, 0, 1, 0xFF000000);
        statusView.setShadowLayer(4, 0, 1, 0xFF000000);
        top.addView(nameView);
        top.addView(statusView);
        stage.addView(top, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        // bottom (owner 12-19 build 3 test): one short caption strip,
        // small chips, one row of buttons. No other-language line, no previous line, no "You:" block.
        LinearLayout bottom = Ui.column(this);
        bottom.setPadding(dp(12), dp(8), dp(12), dp(12));
        panel = bottom;
        words = new CallWords(this, this::poke, this::meaning);
        words.setVisibility(View.GONE);
        bottom.addView(words, new LinearLayout.LayoutParams(-1, 0, 1f));

        captionsBox = Ui.column(this);
        // chips: "Maya is speaking" / "Translating", "Your turn", "Pause so they can read", "One at a time", their 👍
        LinearLayout chips = Ui.row(this);
        chips.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.CENTER_VERTICAL);
        chips.setMinimumHeight(dp(30));   // mr131: chips come and go without moving the words
        theyTalkView = chip(0xCC000000, Ui.WHITE);
        turnView = chip(Ui.TEAL, Ui.WHITE);
        turnView.setText(t("Your turn", "तुमची पाळी"));
        nudgeView = chip(Ui.MARI, Ui.INK);
        overlapView = chip(Ui.MARI, Ui.INK);
        overlapView.setText(t("One at a time 🙂", "एका वेळी एक 🙂"));
        carefulView = chip(Ui.TEAL, Ui.WHITE);
        carefulView.setSingleLine(false);
        carefulView.setMaxLines(2);
        carefulView.setGravity(Gravity.CENTER);
        carefulView.setOnClickListener(v -> {
            if (s == null) return;
            if (s.careful()) s.setCareful(false);
            else if (s.sharing() || s.sharedByThem()) s.stopShare();   // build 8: the chip also shows "translating both sides"
            refresh();
        });
        // build 8 (owner 12-19): the volume keys show their voice's level
        levelView = chip(0xCC000000, Ui.WHITE);
        levelView.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        // mr131: the phone is reading their words; a tap stops it (so does the talk button)
        readingView = chip(Ui.MARI, Ui.INK);
        readingView.setText(t("🔊 Reading. Tap to stop", "🔊 वाचत आहे. थांबवण्यासाठी टॅप करा"));
        readingView.setMinHeight(dp(44));
        readingView.setGravity(Gravity.CENTER);
        readingView.setOnClickListener(v -> {
            if (s != null) s.stopReading();
        });
        reactionView = chip(Ui.MARI, Ui.INK);
        reactionView.setTextSize(18);
        reactionView.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        for (TextView c : new TextView[]{readingView, levelView, carefulView, reactionView, theyTalkView, overlapView, nudgeView, turnView}) {
            LinearLayout.LayoutParams cp = Ui.wrap();
            cp.leftMargin = dp(3);
            cp.rightMargin = dp(3);
            chips.addView(c, cp);
        }
        // build 8: a red strip while muted, so it can't be missed (tap to turn the mic back on)
        mutedBar = Ui.text(this, t("🔇 You're muted. They can't hear you and no captions are sent. Tap to turn the mic on.",
                "🔇 तुमचा माइक बंद आहे. त्यांना तुमचे ऐकू येत नाही आणि मथळे जात नाहीत. माइक चालू करण्यासाठी टॅप करा."), 17, Ui.WHITE, true);
        mutedBar.setBackground(Ui.round(this, Ui.RED, 14));
        mutedBar.setPadding(dp(14), dp(10), dp(14), dp(10));
        mutedBar.setGravity(Gravity.CENTER);
        mutedBar.setVisibility(View.GONE);
        mutedBar.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        mutedBar.setOnClickListener(v -> {
            if (s != null) s.setMuted(false);
            refresh();
        });
        LinearLayout.LayoutParams mp = Ui.wide();
        mp.bottomMargin = dp(6);
        captionsBox.addView(mutedBar, mp);
        captionsBox.addView(chips, Ui.wide());

        // the small window's caption (the call screen itself has `words`): only their newest line, in the reader's language, at most 3 short lines on a dark band
        theirMain = Ui.text(this, "", 24, Ui.WHITE, true);
        theirMain.setGravity(Gravity.CENTER);
        theirMain.setMaxLines(3);
        theirMain.setEllipsize(android.text.TextUtils.TruncateAt.END);
        theirMain.setBackground(Ui.round(this, 0xB3000000, 14));
        theirMain.setPadding(dp(14), dp(8), dp(14), dp(8));
        theirMain.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);   // TalkBack reads new captions
        captionsBox.addView(theirMain, Ui.wide(this, 6));
        // my own line's status, one small line: Translating… / On their screen / ✓ Read
        mineView = Ui.text(this, "", 14, 0xFFDDE6E4, false);
        mineView.setGravity(Gravity.CENTER);
        mineView.setShadowLayer(4, 0, 1, 0xFF000000);
        captionsBox.addView(mineView, Ui.wide(this, 4));
        // the talk bar: fills while this person speaks, marigold from 8 s (only shown while they talk)
        talkTrack = new LinearLayout(this);
        talkTrack.setBackground(Ui.round(this, 0x33FFFFFF, 2));
        talkFill = new View(this);
        talkFill.setBackground(Ui.round(this, Ui.TEAL_TINT, 2));
        talkTrack.addView(talkFill, new LinearLayout.LayoutParams(0, -1));
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(-1, dp(4));
        tp.topMargin = dp(4);
        captionsBox.addView(talkTrack, tp);
        noteView = Ui.text(this, "", Ui.SMALL, Ui.MARI, false);
        noteView.setGravity(Gravity.CENTER);
        noteView.setShadowLayer(4, 0, 1, 0xFF000000);
        captionsBox.addView(noteView, Ui.wide(this, 2));
        bottom.addView(captionsBox, Ui.wide());

        // mr122 (owner request: a prominent switch, open mic by default): the talk mode is on the call screen itself
        talkModeRow = Ui.row(this);
        talkModeRow.setGravity(Gravity.CENTER);
        openMicB = Ui.pill(this, t("Open mic", "माइक चालू"), Ui.WHITE, Ui.INK);
        holdModeB = Ui.pill(this, t("Hold to talk", "दाबून बोला"), Ui.WHITE, Ui.INK);
        openMicB.setOnClickListener(v -> { if (s != null && s.holdMode()) s.setHoldMode(false); });
        holdModeB.setOnClickListener(v -> { if (s != null && !s.holdMode()) s.setHoldMode(true); });
        LinearLayout.LayoutParams tm = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        tm.leftMargin = dp(4);
        tm.rightMargin = dp(4);
        talkModeRow.addView(openMicB, tm);
        talkModeRow.addView(holdModeB, new LinearLayout.LayoutParams(tm));
        bottom.addView(talkModeRow, Ui.wide(this, 8));

        // hold-to-talk (optional)
        holdBox = Ui.column(this);
        holdB = Ui.pill(this, "", Ui.TEAL, Ui.WHITE);
        holdB.setOnTouchListener((v, e) -> {
            if (s == null) return false;
            if (e.getAction() == MotionEvent.ACTION_DOWN) {
                s.hold(true);
                paintHold();
            } else if (e.getAction() == MotionEvent.ACTION_UP || e.getAction() == MotionEvent.ACTION_CANCEL) {
                s.hold(false, e.getAction() == MotionEvent.ACTION_CANCEL);   // build 8 (B4): an interrupted press isn't sent
                paintHold();
                if (e.getAction() == MotionEvent.ACTION_UP) v.performClick();
            }
            return true;
        });
        holdBox.addView(holdB, Ui.wide(this, 8));
        bottom.addView(holdBox, Ui.wide());

        // answer / decline (incoming, not answered yet)
        incomingBox = Ui.row(this);
        incomingBox.setGravity(Gravity.CENTER);
        TextView decline = roundButton(t("Decline", "नाकारा"), R.drawable.ic_g_call_end, Ui.RED);
        TextView answerB = roundButton(t("Answer", "उत्तर द्या"), R.drawable.ic_g_call, Ui.TEAL);
        decline.setOnClickListener(v -> {
            if (s != null) s.hangUp();
        });
        answerB.setOnClickListener(v -> answer());
        LinearLayout.LayoutParams dp1 = Ui.weight();
        dp1.rightMargin = dp(8);
        incomingBox.addView(decline, dp1);
        incomingBox.addView(answerB, Ui.weight());
        bottom.addView(incomingBox, Ui.wide(this, 8));

        // controls (build 4): five equal slots, so the red hang-up is always in the middle on every screen size and
        // text size (large system text pushed it to the edge). Mute | speaker or camera | HANG UP | ⋯ (build 10: 👍 quick replies removed)
        controls = Ui.row(this);
        controls.setGravity(Gravity.CENTER_VERTICAL);
        muteB = control(R.drawable.ic_g_mic_fill, t("Mic on. Tap to mute", "माइक चालू. बंद करण्यासाठी टॅप करा"));
        muteB.setOnClickListener(v -> {
            if (s != null) s.setMuted(!s.muted());
        });
        camB = control(R.drawable.ic_g_videocam, t("Camera off", "कॅमेरा बंद"));
        camB.setOnClickListener(v -> {
            if (s != null) s.setCameraOff(!s.cameraOff());
        });
        speakerB = control(R.drawable.ic_g_speaker, t("Speaker", "स्पीकर"));
        speakerB.setOnClickListener(v -> {
            if (s != null) s.setSpeaker(!s.speaker());
        });
        ImageView hang = control(R.drawable.ic_g_call_end, t("Hang up", "कॉल बंद करा"));
        hang.setImageTintList(android.content.res.ColorStateList.valueOf(Ui.WHITE));
        hang.setBackground(Ui.round(this, Ui.RED, 28));
        hang.setPadding(dp(14), dp(14), dp(14), dp(14));
        hang.setOnClickListener(v -> {
            if (s != null) s.hangUp();
        });
        ImageView more = control(R.drawable.ic_g_more, t("More", "अधिक"));
        more.setOnClickListener(this::more);
        slot(muteB, 52);
        FrameLayout second = slot(speakerB, 52);
        second.addView(camB, new FrameLayout.LayoutParams(dp(52), dp(52), Gravity.CENTER));
        slot(hang, 60);
        slot(more, 52);
        bottom.addView(controls, Ui.wide(this, 10));

        root.addView(bottom, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        buildHandle();
        root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != or - ol || b - t != ob - ot) root.post(this::place);
        });
        // the buttons or the red "muted" strip came: the words keep room for at least two lines
        panel.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (split && fixedParts() != placedFor) root.post(this::place);
        });
        // video calls: buttons and name fade after a few seconds; a tap anywhere brings them back
        root.setOnClickListener(v -> poke());
        remoteView.setOnClickListener(v -> poke());
        setContentView(root);
        applyOrientation(getResources().getConfiguration());
    }

    /**
     * mr121 (tablets in landscape): sideways, the captions get bigger text and a nearly solid dark band,
     * and the small lines (status, my line, chips) get larger and brighter, so they read from arm's length over video.
     */
    private void applyOrientation(android.content.res.Configuration c) {
        boolean wide = c.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        theirMain.setTextSize(wide ? 32 : 24);
        theirMain.setBackground(Ui.round(this, wide ? 0xEB000000 : 0xB3000000, 14));
        theirMain.setPadding(dp(wide ? 20 : 14), dp(wide ? 12 : 8), dp(wide ? 20 : 14), dp(wide ? 12 : 8));
        words.setSize(wordSize(this) + (wide ? 4 : 0));
        mineView.setTextSize(wide ? 19 : 14);
        mineView.setTextColor(wide ? Ui.WHITE : 0xFFDDE6E4);
        mineView.setShadowLayer(wide ? 6 : 4, 0, 1, 0xFF000000);
        statusView.setTextSize(wide ? 19 : Ui.SMALL);
        statusView.setTextColor(wide ? Ui.WHITE : 0xFFDDE6E4);
        nameView.setTextSize(wide ? 26 : 22);
        noteView.setTextSize(wide ? 18 : Ui.SMALL);
        for (TextView chip : new TextView[]{theyTalkView, turnView, nudgeView, overlapView, carefulView, levelView, readingView})
            chip.setTextSize(wide ? 19 : 15);
        top.setBackground(new android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{wide ? 0xCC000000 : 0x99000000, 0x00000000}));
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        if (theirMain != null) {
            applyOrientation(c);
            root.post(this::place);
        }
    }

    /** One of the five equal button slots; the button sits centred in it. */
    private FrameLayout slot(View b, int sizeDp) {
        FrameLayout f = new FrameLayout(this);
        f.addView(b, new FrameLayout.LayoutParams(dp(sizeDp), dp(sizeDp), Gravity.CENTER));
        controls.addView(f, new LinearLayout.LayoutParams(0, dp(64), 1f));
        return f;
    }

    private TextView chip(int bg, int fg) {
        TextView c = Ui.text(this, "", 15, fg, true);
        c.setBackground(Ui.round(this, bg, 14));
        c.setPadding(dp(12), dp(4), dp(12), dp(4));
        c.setSingleLine(true);
        c.setEllipsize(android.text.TextUtils.TruncateAt.END);
        c.setVisibility(View.GONE);
        return c;
    }

    /** Show the buttons again (video calls hide them after a few seconds of no touches). */
    private void poke() {
        lastTouch = SystemClock.elapsedRealtime();
        if (s != null) refreshChrome();
    }

    private static final long CHROME_MS = 4000;

    /** mr122: the chosen talk mode is filled teal with a tick; the other is outlined. */
    private void paintTalkMode(TextView b, boolean chosen) {
        String label = b == openMicB ? t("Open mic", "माइक चालू") : t("Hold to talk", "दाबून बोला");
        b.setText(chosen ? "✓ " + label : label);
        b.setBackground(chosen ? Ui.round(this, Ui.TEAL, 24) : Ui.round(this, Ui.WHITE, 24, Ui.LINE));
        b.setTextColor(chosen ? Ui.WHITE : Ui.INK);
    }

    private void refreshChrome() {
        if (s == null) return;
        CallSession.State st = s.state();
        boolean incomingWaiting = st == CallSession.State.RINGING_IN && !begun;
        boolean hide = s.video() && st == CallSession.State.LIVE && !s.pushToTalk() && !Ui.talkBackOn(this)
                && !s.reconnecting()   // mr131: two minutes of a frozen picture need an explanation
                && SystemClock.elapsedRealtime() - lastTouch > CHROME_MS;
        boolean show = !incomingWaiting && st != CallSession.State.ENDED && !hide && !inPip;
        if (inPip) {   // mr121: the small window shows only their video / their words
            controls.setVisibility(View.GONE);
            top.setVisibility(View.GONE);
            return;
        }
        if ((controls.getVisibility() == View.VISIBLE) != show) {
            controls.setVisibility(show ? View.VISIBLE : View.GONE);
            top.setVisibility(show || st != CallSession.State.LIVE ? View.VISIBLE : View.GONE);
        }
    }

    // ------------------------------------------------------------------------------------------- small window (mr121)

    /**
     * mr121 (stress test: a 3 GB tablet killed Gappa mid-call when Chrome came to the front, because a foreground
     * service alone ranks below a visible app): leaving a live call shrinks it to a small floating window
     * (picture-in-picture), like WhatsApp. A visible window keeps the call far safer from Android's low-memory killer,
     * and the person still sees their video or words. Phones without picture-in-picture keep the old behaviour
     * (green Return-to-call strip + ongoing notification).
     */
    private boolean inPip;

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        enterSmallWindow();
    }

    private void enterSmallWindow() {
        if (Build.VERSION.SDK_INT < 26 || s == null || isFinishing()) return;
        CallSession.State st = s.state();
        if (st != CallSession.State.LIVE && st != CallSession.State.CONNECTING) return;
        if (!getPackageManager().hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return;
        try {
            android.app.PictureInPictureParams.Builder b = new android.app.PictureInPictureParams.Builder()
                    .setAspectRatio(new android.util.Rational(3, 4));
            enterPictureInPictureMode(b.build());
        } catch (Throwable e) {   // turned off for Gappa in Settings, or the phone refuses
            new nie.translator.rtranslator.tools.Diagnostics.Row("call").note("small window refused: " + e.getClass().getSimpleName()).log();
        }
    }

    @Override
    public void onPictureInPictureModeChanged(boolean pip, android.content.res.Configuration config) {
        super.onPictureInPictureModeChanged(pip, config);
        inPip = pip;
        new nie.translator.rtranslator.tools.Diagnostics.Row("call").note(pip ? "call in small window" : "call back to full screen").log();
        if (!pip) poke();
        refresh();
        place();
    }

    @Override
    public void onUserInteraction() {
        super.onUserInteraction();
        if (!inWords) poke();
    }

    /** mr131: reading back or dragging the bar doesn't bring the buttons up (they would push the words around); a tap does. */
    private boolean inWords;

    @Override
    public boolean dispatchTouchEvent(MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) inWords = split && (hit(words, e) || hit(handle, e));
        return super.dispatchTouchEvent(e);
    }

    private static boolean hit(View v, MotionEvent e) {
        int[] at = new int[2];
        v.getLocationInWindow(at);
        return v.getVisibility() == View.VISIBLE && e.getX() >= at[0] && e.getX() < at[0] + v.getWidth() && e.getY() >= at[1] && e.getY() < at[1] + v.getHeight();
    }

    private void more(View anchor) {
        if (s == null) return;
        java.util.List<nie.translator.rtranslator.tools.Panel.Opt> o = new java.util.ArrayList<>();
        if (s.video()) {
            o.add(new nie.translator.rtranslator.tools.Panel.Opt(t("Speaker", "स्पीकर"), t("Off uses the earpiece", "बंद असल्यास इअरपीस"), s.speaker(), () -> s.setSpeaker(!s.speaker())));
            if (!s.cameraOff()) o.add(new nie.translator.rtranslator.tools.Panel.Opt(t("Switch camera", "कॅमेरा बदला"), null, null, () -> s.switchCamera()));
        }
        // mr131 (owner 12-26): "the toggle for read aloud would be on that accessibility menu"; first, so it's easy to find
        o.add(new nie.translator.rtranslator.tools.Panel.Opt(t("Accessibility", "सुलभता"), t("Bigger words, read their words aloud", "मोठी अक्षरे, त्यांचे शब्द वाचून दाखवा"),
                null, this::accessibility));
        o.add(nie.translator.rtranslator.tools.Panel.Opt.choice(t("I'm speaking", "मी बोलतो"), null,
                new String[]{t("English", "इंग्रजी"), t("Marathi", "मराठी")}, s.meMarathi() ? 1 : 0, w -> s.setMeMarathi(w == 1)));
        // mr131 (owner 12-26): Gappa does this by itself on a weak line; the button is for when it doesn't, or to save data
        if (s.state() == CallSession.State.LIVE && (s.video() || s.showTheirVideo() || s.lowMode()))
            o.add(new nie.translator.rtranslator.tools.Panel.Opt(t("Low service mode", "कमी सिग्नल मोड"), t("No picture on both phones: voice and captions only",
                    "दोन्ही फोनवर चित्र नाही: फक्त आवाज आणि मथळे"), s.lowMode(), () -> s.setLow(!s.lowMode())));
        // build 10 (owner request: quick replies dropped): the 👍 button is gone; what
        // was behind it that matters lives here. Hard topic (owner 12-19): each person's own Claude model.
        if (s.myCloud() || s.careful())
            o.add(new nie.translator.rtranslator.tools.Panel.Opt(t("Hard topic", "अवघड विषय"), t("Slower, more accurate captions for medical, money or plans",
                    "औषध, पैसे किंवा योजनांसाठी हळू, अधिक अचूक मथळे"), s.careful(), () -> s.setCareful(!s.careful())));
        // build 8 (owner 12-19): they use offline only, I have Claude
        if (s.canOfferShare())
            o.add(new nie.translator.rtranslator.tools.Panel.Opt(t("Translate both sides with my Claude", "माझ्या Claude ने दोन्ही बाजू भाषांतरित करा"),
                    t("They have to say yes", "त्यांनी हो म्हणायला हवे"), null, () -> {
                s.offerShare();
                android.widget.Toast.makeText(this, t("Asked them. Their words go to Claude only if they say yes.",
                        "त्यांना विचारले. त्यांनी हो म्हटल्यासच त्यांचे शब्द Claude कडे जातील."), android.widget.Toast.LENGTH_LONG).show();
            }));
        if (s.sharing() || s.sharedByThem())
            o.add(new nie.translator.rtranslator.tools.Panel.Opt(t("Translate both sides", "दोन्ही बाजू भाषांतरित करा"), t("Tap to stop", "थांबवण्यासाठी टॅप करा"), true, () -> s.stopShare()));
        o.add(new nie.translator.rtranslator.tools.Panel.Opt(t("Hold to talk", "बोलण्यासाठी दाबून ठेवा"), t("Your mic sends only while you hold the button", "बटण दाबून ठेवल्यावरच माइक पाठवतो"),
                s.holdMode(), () -> s.setHoldMode(!s.holdMode())));
        o.add(new nie.translator.rtranslator.tools.Panel.Opt(t("Wait longer before sending", "पाठवण्याआधी जास्त थांबा"), t("For slow speakers", "हळू बोलणाऱ्यांसाठी"),
                s.waitLonger(), () -> s.setWaitLonger(!s.waitLonger())));
        // owner 12-20: Android turns full-screen ringing off on every app update,
        // so it is never nagged about after the first time; it's offered here while it's off
        if (CallRing.fullScreenBlocked(this))
            o.add(new nie.translator.rtranslator.tools.Panel.Opt(t("Allow full-screen ring", "पूर्ण स्क्रीन रिंग चालू करा"),
                    t("Calls fill the lock screen (Android turns this off after updates)", "कॉल लॉक स्क्रीनवर पूर्ण दिसतो (अपडेटनंतर Android हे बंद करतो)"), null,
                    () -> CallRing.openFullScreenSetting(this)));
        o.add(new nie.translator.rtranslator.tools.Panel.Opt(t("How captions work", "मथळे कसे काम करतात"), null, null, this::tip));
        // mr119 (owner 12-20): an easy problem report that goes to "Gappa Help"
        o.add(new nie.translator.rtranslator.tools.Panel.Opt(t("Report a problem", "समस्या कळवा"), t("Goes to Gappa Help", "गप्पा मदतकडे जाते"), null,
                () -> ReportProblem.open(this, "call")));
        nie.translator.rtranslator.tools.Panel.show(this, t("Call options", "कॉलचे पर्याय"), o, this::refresh);
    }

    private ImageView control(int icon, String label) {
        ImageView b = Ui.icon(this, icon, Ui.WHITE, label);
        b.setPadding(dp(11), dp(11), dp(11), dp(11));
        return b;
    }

    private TextView roundButton(String label, int icon, int color) {
        TextView b = Ui.pill(this, label, color, Ui.WHITE);
        b.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0);
        b.setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(Ui.WHITE));
        b.setCompoundDrawablePadding(dp(10));
        b.setMinHeight(dp(64));
        b.setTextSize(20);
        LinearLayout.LayoutParams p = Ui.weight();
        b.setLayoutParams(p);
        b.setPadding(dp(16), dp(12), dp(16), dp(12));
        return b;
    }

    /**
     * The hold-to-talk button. While their words are read aloud (mr131) it's for someone who may not read: a tall button
     * with a big microphone, teal at rest, marigold with a thick white edge while they are heard (and a buzz at each end).
     */
    private void paintHold() {
        if (s == null) return;
        boolean big = s.talkOnly(), live = s.holding();
        boolean wide = getResources().getConfiguration().orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        boolean arrived = s.sentPhase() == CallSent.ARRIVED;
        int ink = live ? Ui.INK : arrived ? Ui.TEAL_DARK : Ui.WHITE;
        holdB.setMinHeight(dp(!big ? 60 : wide ? 96 : 132));
        int sent = s.sentPhase();   // mr138: what became of the last thing said with it
        String label;
        int icon = R.drawable.ic_g_mic_fill;
        switch (sent) {
            case CallSent.SENDING:
                label = t("Sending…", "पाठवत आहे…");
                icon = R.drawable.ic_g_send;
                break;
            case CallSent.ARRIVED:
                label = (big ? "" : "✓ ") + t("Arrived", "पोहोचले");   // the tall button has the big check mark
                icon = R.drawable.ic_g_check;
                break;
            case CallSent.NOTHING:
                label = t("No words heard. Hold and try again", "शब्द ऐकू आले नाहीत. दाबून पुन्हा बोला");
                break;
            case CallSent.LATE:
                label = t("Not confirmed. Hold and say it again", "पोहोचल्याची खात्री नाही. दाबून पुन्हा बोला");
                break;
            default:
                label = live && big ? t("They hear you", "त्यांना ऐकू येत आहे") : t("Hold to talk", "बोलण्यासाठी दाबून ठेवा");
        }
        holdB.setText(label);
        holdB.setTextSize(big ? 20 : Ui.BODY);
        holdB.setTextColor(ink);
        android.graphics.drawable.GradientDrawable bg = Ui.round(this, live ? Ui.MARI : arrived ? Ui.WHITE : Ui.TEAL, big ? 32 : 24);
        if (big) bg.setStroke(dp(live ? 6 : 2), Ui.WHITE);
        holdB.setBackground(bg);
        android.graphics.drawable.Drawable mic = null;
        if (big) {
            mic = getDrawable(icon).mutate();
            mic.setTint(ink);
            mic.setBounds(0, 0, dp(wide ? 40 : 64), dp(wide ? 40 : 64));
        }
        holdB.setCompoundDrawables(null, mic, null, null);
        holdB.setCompoundDrawablePadding(dp(6));
    }

    /** The screen went away with the button down (a call, the lock key): nobody is left on an open mic. */
    @Override
    protected void onPause() {
        super.onPause();
        if (s != null && s.holding()) {
            s.hold(false, true);
            paintHold();
        }
    }

    // ------------------------------------------------------------------------------------------- refresh

    private void refresh() {
        if (s == null) return;
        CallSession.State st = s.state();
        String name = s.peerName.isEmpty() ? t("Gappa call", "गप्पा कॉल") : s.peerName;
        nameView.setText(name);
        bigInitial.setText(name.isEmpty() ? "?" : name.substring(0, name.offsetByCodePoints(0, 1)).toUpperCase());
        boolean incomingWaiting = st == CallSession.State.RINGING_IN && !begun;
        incomingBox.setVisibility(incomingWaiting ? View.VISIBLE : View.GONE);
        refreshChrome();
        captionsBox.setVisibility(st == CallSession.State.LIVE ? View.VISIBLE : View.GONE);
        holdBox.setVisibility(st == CallSession.State.LIVE && s.pushToTalk() && !inPip ? View.VISIBLE : View.GONE);
        paintHold();
        talkModeRow.setVisibility(st == CallSession.State.LIVE && !inPip && !s.talkOnly() ? View.VISIBLE : View.GONE);
        paintTalkMode(openMicB, !s.holdMode());
        paintTalkMode(holdModeB, s.holdMode());

        // video views (the EGL context exists once the call is set up)
        if (!renderersReady && s.eglContext() != null) {
            remoteView.init(s.eglContext(), new RendererEvents() {
                @Override
                public void onFirstFrameRendered() {
                }

                @Override
                public void onFrameResolutionChanged(int w, int h, int rotation) {   // their phone was turned, or the picture got smaller
                    if (w <= 0 || h <= 0) return;
                    final float a = rotation % 180 == 0 ? w / (float) h : h / (float) w;
                    main.post(() -> {
                        if (Math.abs(a - aspect) < 0.02f) return;
                        aspect = a;
                        place();
                    });
                }
            });
            remoteView.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FILL);
            localView.init(s.eglContext(), null);
            localView.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FILL);
            s.showRemote(remoteView);
            s.showLocal(localView);
            renderersReady = true;
            fitted = null;
        }
        boolean video = s.video();
        localView.setMirror(s.frontCamera());
        localView.setVisibility(!inPip && video && !s.cameraOff() && st != CallSession.State.ENDED ? View.VISIBLE : View.GONE);
        boolean theirs = s.showTheirVideo() && st == CallSession.State.LIVE;
        remoteView.setVisibility(theirs ? View.VISIBLE : View.INVISIBLE);
        bigInitial.setVisibility(theirs ? View.GONE : View.VISIBLE);

        String status;
        switch (st) {
            case RINGING_OUT:
                status = t("Ringing…", "रिंग होत आहे…");
                break;
            case RINGING_IN:
                status = begun ? t("Connecting…", "जोडत आहे…") : (video ? t("Gappa video call, with captions", "गप्पा व्हिडिओ कॉल, मथळ्यांसह")
                        : t("Gappa voice call, with captions", "गप्पा व्हॉइस कॉल, मथळ्यांसह"));
                break;
            case CONNECTING:
                status = t("Connecting…", "जोडत आहे…");
                break;
            case LIVE:
                status = s.reconnecting() ? t("Reconnecting…", "पुन्हा जोडत आहे…") : liveStatus();
                break;
            default:
                status = s.endReason();
                break;
        }
        statusView.setText(status);
        if (st == CallSession.State.ENDED) {
            statusView.setTextSize(20);
            main.postDelayed(this::finish, 2200);
        }

        muteB.setImageResource(s.muted() ? R.drawable.ic_g_mic_off : R.drawable.ic_g_mic_fill);
        muteB.setContentDescription(s.muted() ? t("Mic off. Tap to turn it on", "माइक बंद. चालू करण्यासाठी टॅप करा") : t("Mic on. Tap to mute", "माइक चालू. बंद करण्यासाठी टॅप करा"));
        muteB.setBackground(s.muted() ? Ui.round(this, Ui.RED, 24) : null);   // build 8: red, like the strip
        muteB.setImageTintList(android.content.res.ColorStateList.valueOf(Ui.WHITE));
        mutedBar.setVisibility(s.muted() && st == CallSession.State.LIVE ? View.VISIBLE : View.GONE);
        muteB.setVisibility(s.pushToTalk() ? View.GONE : View.VISIBLE);
        camB.setVisibility(video ? View.VISIBLE : View.GONE);
        speakerB.setVisibility(video ? View.GONE : View.VISIBLE);   // video: speaker is in ⋯
        camB.setImageResource(s.cameraOff() ? R.drawable.ic_g_videocam_off : R.drawable.ic_g_videocam);
        camB.setContentDescription(s.cameraOff() ? t("Camera on", "कॅमेरा चालू") : t("Camera off", "कॅमेरा बंद"));
        speakerB.setImageResource(s.speaker() ? R.drawable.ic_g_speaker : R.drawable.ic_g_earpiece);
        speakerB.setContentDescription(s.speaker() ? t("Speaker on: tap for the earpiece", "स्पीकर चालू: इअरपीससाठी टॅप करा")
                : t("Earpiece: tap for the speaker", "इअरपीस: स्पीकरसाठी टॅप करा"));

        showCaptions();
        refreshCues();
        place();
    }

    private String liveStatus() {
        return Ui.clock(SystemClock.elapsedRealtime() - s.liveSince()) + (s.signal() == CallNet.GOOD ? "" : " · " + t("Weak signal", "सिग्नल कमकुवत"));
    }

    private void showCaptions() {
        CallSession.Line theirs = toShow(s.lines(), MyLanguage.isMarathi(this), SystemClock.elapsedRealtime(), s.careful());
        List<CallSession.Line> ls = s.lines();
        if (theirs == null || !inPip) {
            theirMain.setText("");
            theirMain.setVisibility(View.GONE);
        } else {
            String shown = readerFirst(theirs, MyLanguage.isMarathi(this))[0];
            theirMain.setText(!shown.isEmpty() ? shown
                    : gaveUp(theirs, SystemClock.elapsedRealtime(), s.careful()) ? t("Couldn't translate that. Ask them to say it again.", "भाषांतर झाले नाही. त्यांना पुन्हा सांगायला सांगा.") : "…");
            theirMain.setVisibility(View.VISIBLE);
        }
        mineView.setVisibility(View.GONE);   // mr131: it stands next to "You", above the words themselves
        if (wordsOf != s) {
            wordsOf = s;
            words.clear();
        }
        words.show(ls, MyLanguage.isMarathi(this), SystemClock.elapsedRealtime(), s.careful(), s.peerName.isEmpty() ? t("They", "ते") : s.peerName, s.theyConfirm());
        noteView.setText(s.note());
        noteView.setVisibility(s.note().isEmpty() ? View.GONE : View.VISIBLE);
    }

    /** {the line in the reader's language ("" until it's translated), the other language}. Pure, for tests. */
    static String[] readerFirst(CallSession.Line l, boolean readerMarathi) {
        return l.marathi == readerMarathi ? new String[]{l.said, l.translated} : new String[]{l.translated, l.said};
    }

    /** After this long without a translation nobody is going to send one (Hard topic waits longer). */
    static final long GIVE_UP_MS = 20_000, GIVE_UP_CAREFUL_MS = 40_000;

    static boolean gaveUp(CallSession.Line l, long now, boolean careful) {
        return now - l.saidAt >= (careful ? GIVE_UP_CAREFUL_MS : GIVE_UP_MS);
    }

    /**
     * mr126 (testing: the untranslated words briefly flashed on the reader's screen before the translation): their newest line that can be read in this person's language. While a newer one is still being
     * translated the last one stays up; the original words never stand in for it. Pure, for tests.
     */
    static CallSession.Line toShow(List<CallSession.Line> ls, boolean readerMarathi, long now, boolean careful) {
        CallSession.Line newest = null;
        for (int i = ls.size() - 1; i >= 0; i--) {
            CallSession.Line l = ls.get(i);
            if (l.mine) continue;
            if (!readerFirst(l, readerMarathi)[0].isEmpty()) return l;
            if (newest == null) {
                newest = l;
                if (gaveUp(l, now, careful)) return l;   // the screen says it couldn't be translated
            }
        }
        return newest;
    }

    private void refreshCues() {
        if (s == null || s.state() != CallSession.State.LIVE) return;
        String who = s.peerName.isEmpty() ? t("They", "ते") : s.peerName;
        boolean theyTalk = s.theyTalk();
        CallSession.Line last = latestTheirs(0);
        boolean translating = !theyTalk && last != null && last.translated.isEmpty() && last.marathi != MyLanguage.isMarathi(this)
                && SystemClock.elapsedRealtime() - last.saidAt < 15_000;
        theyTalkView.setText(theyTalk ? who + t(" is speaking", " बोलत आहेत") + dots() : translating ? t("Translating", "भाषांतर करत आहे") + dots() : "");
        theyTalkView.setVisibility(theyTalk || translating ? View.VISIBLE : View.GONE);
        readingView.setVisibility(s.readingNow() ? View.VISIBLE : View.GONE);
        overlapView.setVisibility(View.GONE);   // mr122 (owner request: no "one person at a time" banner)
        // build 8: the same chip says when captions are translated both sides by one person's Claude, or offline for them
        String note = "";
        if (s.careful()) note = s.carefulByThem()
                ? "🧠 " + who + t(" turned on Hard topic: speak slowly, captions are slower", " यांनी अवघड विषय चालू केला: हळू बोला, मथळे उशिरा येतात")
                : t("🧠 Hard topic on: captions are slower · tap to turn off", "🧠 अवघड विषय चालू: मथळे उशिरा येतात · बंद करण्यासाठी टॅप करा");
        else if (s.sharing()) note = t("🤝 Your Claude translates both sides · tap to stop", "🤝 तुमचा Claude दोन्ही बाजू भाषांतरित करतो · थांबवण्यासाठी टॅप करा");
        else if (s.sharedByThem()) note = "🤝 " + who + t("'s Claude translates both sides · tap to stop", " यांचा Claude दोन्ही बाजू भाषांतरित करतो · थांबवण्यासाठी टॅप करा");
        // mr131: why a picture went away, and that the talking goes on
        else if (s.lowMode() && (s.cameraOff() || !s.video())) note = t("📶 Low service mode: voice and captions only (⋯ to turn off)", "📶 कमी सिग्नल मोड: फक्त आवाज आणि मथळे (बंद करण्यासाठी ⋯)");
        else if (s.pictureOff()) note = t("📶 Weak signal: your picture is paused, voice and captions go on", "📶 सिग्नल कमकुवत: तुमचे चित्र थांबवले आहे, आवाज आणि मथळे चालू आहेत");
        else if (s.theirSignalWeak()) note = "📶 " + who + t("'s signal is weak: their picture is paused", " यांचा सिग्नल कमकुवत आहे: त्यांचे चित्र थांबवले आहे");
        else if (s.theyUseOfflineOnly() && s.myCloud()) note = who + t("'s words: offline translation (⋯ to offer yours)", " यांचे शब्द: ऑफलाइन भाषांतर (तुमचा देण्यासाठी ⋯)");
        else if (s.theirAppOld()) note = who + t("'s Gappa needs updating: their words are translated offline", " यांचे गप्पा अपडेट करायला हवे: त्यांचे शब्द ऑफलाइन भाषांतरित होतात");
        carefulView.setVisibility(note.isEmpty() ? View.GONE : View.VISIBLE);
        carefulView.setText(note);
        askShareIfOffered(who);
        if (s.shareJustDeclined() && !declineShown) {
            declineShown = true;
            android.widget.Toast.makeText(this, who + t(" said no: their words stay offline.", " यांनी नाही म्हटले: त्यांचे शब्द ऑफलाइन राहतील."), android.widget.Toast.LENGTH_LONG).show();
        } else if (!s.shareJustDeclined()) declineShown = false;
        String r = s.reaction();
        reactionView.setVisibility(r.isEmpty() ? View.GONE : View.VISIBLE);
        if (!r.isEmpty()) reactionView.setText(who + ": " + reactionText(r));
        int ms = s.talkMs();
        float frac = Math.min(1f, ms / (float) CallCutter.NUDGE_MS);
        LinearLayout.LayoutParams p = (LinearLayout.LayoutParams) talkFill.getLayoutParams();
        p.weight = 0;
        p.width = (int) (talkTrack.getWidth() * frac);
        talkFill.setLayoutParams(p);
        talkTrack.setVisibility(ms > 0 ? View.VISIBLE : View.INVISIBLE);
        boolean nudge = ms >= CallCutter.NUDGE_MS;
        talkFill.setBackground(Ui.round(this, nudge ? Ui.MARI : Ui.TEAL_TINT, 3));
        // short-sentence coaching: the first few long phrases get a gentler, more useful line than "pause"
        android.content.SharedPreferences sp = androidx.preference.PreferenceManager.getDefaultSharedPreferences(this);
        if (nudge && !phraseCounted) {
            phraseCounted = true;
            int shown = sp.getInt(PREF_COACH, 0);
            coachingThisPhrase = shown < COACH_TIMES;
            if (coachingThisPhrase) sp.edit().putInt(PREF_COACH, shown + 1).apply();
        } else if (ms == 0) {
            phraseCounted = false;
            coachingThisPhrase = false;
        }
        nudgeView.setText(coachingThisPhrase ? t("Pause now: short sentences translate better", "आता थांबा: छोटी वाक्ये चांगली भाषांतरित होतात")
                : t("Pause so they can read", "थांबा, म्हणजे त्यांना वाचता येईल"));
        nudgeView.setVisibility(View.GONE);   // mr122: the "Pause now" coaching banner is gone too (busy screen)
        long since = SystemClock.elapsedRealtime() - s.theirLastLineAt();
        CallSession.Line onScreen = toShow(s.lines(), MyLanguage.isMarathi(this), SystemClock.elapsedRealtime(), s.careful());
        long readFor = onScreen == null ? 2000 : CallFlow.readMs(readerFirst(onScreen, MyLanguage.isMarathi(this))[0]);
        // "Your turn": once they've stopped and you've had time to read their words
        boolean turn = s.theirLastLineAt() > 0 && since > readFor && since < readFor + 5000 && !theyTalk && !translating && ms == 0;
        turnView.setVisibility(turn ? View.VISIBLE : View.GONE);
        if (s.state() == CallSession.State.LIVE && !s.reconnecting())
            statusView.setText(liveStatus());   // mr131: this line, 5 times a second, used to wipe "Weak signal"
        showCaptions();   // "✓ read" arrives and fades on the clock
        refreshChrome();
    }

    /** Their newest line (0) or the one before (1), or null. */
    private CallSession.Line latestTheirs(int back) {
        if (s == null) return null;
        List<CallSession.Line> ls = s.lines();
        for (int i = ls.size() - 1; i >= 0; i--) {
            CallSession.Line l = ls.get(i);
            if (!l.mine && back-- == 0) return l;
        }
        return null;
    }

    private String reactionText(String r) {
        switch (r) {
            case "ok":
                return t("👍 Got it", "👍 समजलं");
            case "again":
                return t("🔁 Say that again", "🔁 पुन्हा सांगा");
            default:
                return t("🐢 Slower, please", "🐢 जरा हळू बोला");
        }
    }

    /** "What did they mean?" (long-press a caption): Claude explains it simply in this person's language. */
    private boolean declineShown;
    private AlertDialog shareDialog;

    /** Build 8: they offered to translate both sides with their Claude; ask this person once. */
    private void askShareIfOffered(String who) {
        if (s == null || !s.shareOffered() || shareDialog != null && shareDialog.isShowing()) return;
        shareDialog = new AlertDialog.Builder(this, nie.translator.rtranslator.R.style.GappaDialog)
                .setTitle(t("Claude captions for you too?", "तुमच्यासाठीही Claude मथळे?"))
                .setMessage(who + t(" offers to translate your words with their Claude, on their account. Your words would go from their phone "
                                + "to Claude for translation. You can stop it any time.",
                        " त्यांच्या Claude ने, त्यांच्या खात्यावर, तुमचे शब्द भाषांतरित करण्याची ऑफर देत आहेत. भाषांतरासाठी तुमचे शब्द त्यांच्या फोनवरून "
                                + "Claude कडे जातील. तुम्ही हे कधीही थांबवू शकता."))
                .setPositiveButton(t("Yes", "हो"), (d, w) -> s.answerShare(true))
                .setNegativeButton(t("No, keep offline", "नाही, ऑफलाइन ठेवा"), (d, w) -> s.answerShare(false))
                .setOnCancelListener(d -> s.answerShare(false))
                .show();
    }

    private void meaning(CallSession.Line l) {
        if (s == null || l == null || l.said.isEmpty()) return;
        if (!s.meaningAllowed(l)) {   // build 8 (A1): their words stay off Claude unless they allow it
            android.widget.Toast.makeText(this, t("Not available: their words are translated offline only.", "उपलब्ध नाही: त्यांचे शब्द फक्त ऑफलाइन भाषांतरित होतात."),
                    android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        AlertDialog d = new AlertDialog.Builder(this, nie.translator.rtranslator.R.style.GappaDialog)
                .setTitle(t("What did they mean?", "त्यांना काय म्हणायचे होते?"))
                .setMessage(t("Asking Claude…", "Claude ला विचारत आहे…"))
                .setPositiveButton(t("OK", "ठीक आहे"), null)
                .show();
        s.meaning(l, m -> {
            if (!d.isShowing()) return;
            d.setMessage(m == null ? t("Claude couldn't be reached. Try 🔁 Say again instead.", "Claude शी संपर्क झाला नाही. त्याऐवजी 🔁 पुन्हा सांगा वापरा.")
                    : m + "\n\n" + t("They said: ", "ते म्हणाले: ") + l.said);
        });
    }

    // ------------------------------------------------------------------------------------------- picture and words (mr131)

    private static final String PREF_SPLIT = "callSplit";
    public static final String PREF_WORDS = "callWords";
    /** Transcript letters, on top of the phone's and Gappa's text size. */
    public static final String[] WORD_SIZES = {"large", "larger", "largest"};
    private boolean split;
    private float aspect = 0.75f;   // their picture, width / height, once a frame has come
    private int placedFor = -1;
    private Boolean fitted;

    static float wordSize(Context c) {
        String v = androidx.preference.PreferenceManager.getDefaultSharedPreferences(c).getString(PREF_WORDS, WORD_SIZES[0]);
        return WORD_SIZES[2].equals(v) ? 36 : WORD_SIZES[1].equals(v) ? 30 : 24;
    }

    private boolean sideways() {
        return root.getWidth() > root.getHeight();
    }

    /** Remembered per person called, else the last place it was dragged to. */
    private float chosen() {
        android.content.SharedPreferences p = androidx.preference.PreferenceManager.getDefaultSharedPreferences(this);
        String k = PREF_SPLIT + (sideways() ? "Side" : "Up");
        return p.getFloat(k + ":" + s.chat, p.getFloat(k, -1f));
    }

    /** A strip across the whole border, 48 dp to the finger, with a thick light bar in the middle to see. */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private void buildHandle() {
        handle = new FrameLayout(this);
        grip = new View(this);
        grip.setBackground(Ui.round(this, Ui.WHITE, 5, 0xFF000000));
        handle.addView(grip, new FrameLayout.LayoutParams(dp(96), dp(10), Gravity.CENTER));
        handle.setContentDescription(t("Drag to make the picture or the words bigger", "चित्र किंवा शब्द मोठे करण्यासाठी सरकवा"));
        handle.setVisibility(View.GONE);
        handle.setOnTouchListener(new View.OnTouchListener() {
            private float grab;
            private boolean moved;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                if (s == null || !split) return false;
                boolean side = sideways();
                float at = side ? e.getRawX() : e.getRawY();
                int all = side ? root.getWidth() : root.getHeight();
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        grab = at - (side ? stage.getWidth() : stage.getHeight());
                        moved = false;
                        grip.setBackground(Ui.round(CallActivity.this, Ui.MARI, 5, 0xFF000000));
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        if (!moved && Math.abs(at - grab - (side ? stage.getWidth() : stage.getHeight())) < dp(6)) return true;
                        moved = true;
                        dragged = Math.max(0f, Math.min(1f, (at - grab) / Math.max(1, all)));
                        place();
                        return true;
                    default:
                        grip.setBackground(Ui.round(CallActivity.this, Ui.WHITE, 5, 0xFF000000));
                        if (moved && all > 0) {   // where it ended up, not where the finger went past the smallest size
                            float f = (side ? stage.getLayoutParams().width : stage.getLayoutParams().height) / (float) all;
                            String k = PREF_SPLIT + (side ? "Side" : "Up");
                            androidx.preference.PreferenceManager.getDefaultSharedPreferences(CallActivity.this).edit().putFloat(k, f).putFloat(k + ":" + s.chat, f).apply();
                            new nie.translator.rtranslator.tools.Diagnostics.Row("call").note("picture part " + Math.round(f * 100) + " %" + (side ? " sideways" : "")).log();
                        } else poke();
                        dragged = -1;
                        return true;
                }
            }
        });
        root.addView(handle, new FrameLayout.LayoutParams(-1, dp(48)));
    }

    private float dragged = -1;

    /** Everything under the words: buttons, chips, the red strip. */
    private int fixedParts() {
        return panel.getHeight() - words.getHeight();
    }

    /**
     * Shares the screen. In a live call: their whole picture (never cropped, so bars can show beside it) and the words each
     * have their own part. Before and after the call, and in the small window, the picture's part is the whole screen.
     */
    private void place() {
        if (s == null || root == null || root.getWidth() == 0) return;
        boolean live = s.state() == CallSession.State.LIVE && !inPip, side = sideways(), picture = s.video() || s.showTheirVideo();
        int w = root.getWidth(), h = root.getHeight();
        split = live;
        words.setVisibility(live ? View.VISIBLE : View.GONE);
        handle.setVisibility(live && picture ? View.VISIBLE : View.GONE);
        panel.setBackgroundColor(live ? 0xFF000000 : 0);
        FrameLayout.LayoutParams sp, pp;
        int stageH = h;
        if (!live) {
            sp = new FrameLayout.LayoutParams(-1, -1);
            pp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        } else {
            boolean measured = panel.getHeight() > 0 && words.getHeight() > 0;
            placedFor = measured ? fixedParts() : placedFor;
            int line = Math.round(android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, wordSize(this) * 1.3f, getResources().getDisplayMetrics()));
            int minWords = side ? Math.min(w * 2 / 3, dp(300)) : Math.min(h * 3 / 4, Math.max(placedFor, dp(150)) + 2 * line);
            int at = picture ? CallSplit.picture(side, w, h, dragged >= 0 ? dragged : chosen(), aspect, dp(side ? 140 : 120), minWords)
                    : side ? Math.min(w / 3, dp(240)) : Math.min(h / 4, dp(190));   // voice call: just the name
            if (side) {
                sp = new FrameLayout.LayoutParams(at, -1, Gravity.LEFT);
                pp = new FrameLayout.LayoutParams(w - at, -1, Gravity.RIGHT);
            } else {
                sp = new FrameLayout.LayoutParams(-1, at, Gravity.TOP);
                pp = new FrameLayout.LayoutParams(-1, h - at, Gravity.BOTTOM);
                stageH = at;
            }
            FrameLayout.LayoutParams hp = side ? new FrameLayout.LayoutParams(dp(48), -1, Gravity.LEFT) : new FrameLayout.LayoutParams(-1, dp(48), Gravity.TOP);
            if (side) hp.leftMargin = at - dp(24);
            else hp.topMargin = at - dp(24);
            set(handle, hp);
            FrameLayout.LayoutParams gp = (FrameLayout.LayoutParams) grip.getLayoutParams();
            int gw = dp(side ? 10 : 96), gh = dp(side ? 96 : 10);
            if (gp.width != gw) grip.setLayoutParams(new FrameLayout.LayoutParams(gw, gh, Gravity.CENTER));
        }
        set(stage, sp);
        set(panel, pp);
        int pl = dp(live && side && picture ? 22 : 12), pt = dp(live && !side && picture ? 14 : 8);   // clear of the bar
        if (panel.getPaddingLeft() != pl || panel.getPaddingTop() != pt) panel.setPadding(pl, pt, dp(12), dp(12));
        // my own small picture and the big letter shrink with a small part
        int mh = live ? Math.max(dp(56), Math.min(dp(128), stageH * 3 / 10)) : dp(128);
        FrameLayout.LayoutParams me = new FrameLayout.LayoutParams(mh * 3 / 4, mh, Gravity.TOP | Gravity.END);
        me.topMargin = dp(live ? 12 : 84);
        me.rightMargin = dp(12);
        set(localView, me);
        int big = live ? Math.max(dp(56), Math.min(dp(140), stageH / 2)) : dp(140);
        FrameLayout.LayoutParams bi = new FrameLayout.LayoutParams(big, big, live ? Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM : Gravity.CENTER_HORIZONTAL | Gravity.TOP);
        if (live) bi.bottomMargin = dp(20);
        else bi.topMargin = dp(150);
        if (set(bigInitial, bi)) bigInitial.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, big / 2f);
        // the whole picture, scaled; only the small floating window still fills itself and crops
        if (renderersReady && (fitted == null || fitted != !inPip)) {
            fitted = !inPip;
            remoteView.setScalingType(inPip ? RendererCommon.ScalingType.SCALE_ASPECT_FILL : RendererCommon.ScalingType.SCALE_ASPECT_FIT);
            int size = inPip ? -1 : -2;   // the renderer only keeps the picture's own shape when its size is left open
            remoteView.setLayoutParams(new FrameLayout.LayoutParams(size, size, Gravity.CENTER));
        }
    }

    /** Only when something changed: this runs on every refresh. */
    private static boolean set(View v, FrameLayout.LayoutParams p) {
        FrameLayout.LayoutParams o = (FrameLayout.LayoutParams) v.getLayoutParams();
        if (o != null && o.width == p.width && o.height == p.height && o.gravity == p.gravity && o.topMargin == p.topMargin && o.leftMargin == p.leftMargin
                && o.rightMargin == p.rightMargin && o.bottomMargin == p.bottomMargin) return false;
        v.setLayoutParams(p);
        return true;
    }

    // ------------------------------------------------------------------------------------------- Accessibility (mr131)

    /** ⋯ › Accessibility, in the call; the same choices are in Settings › Accessibility. */
    private void accessibility() {
        if (s == null) return;
        android.content.SharedPreferences p = androidx.preference.PreferenceManager.getDefaultSharedPreferences(this);
        List<nie.translator.rtranslator.tools.Panel.Opt> o = new ArrayList<>();
        int now = Math.max(0, java.util.Arrays.asList(WORD_SIZES).indexOf(p.getString(PREF_WORDS, WORD_SIZES[0])));
        o.add(nie.translator.rtranslator.tools.Panel.Opt.choice(t("Words in calls", "कॉलमधील अक्षरे"), null,
                new String[]{t("Large", "मोठी"), t("Larger", "आणखी मोठी"), t("Largest", "सर्वात मोठी")}, now, i -> {
                    p.edit().putString(PREF_WORDS, WORD_SIZES[i]).apply();
                    applyOrientation(getResources().getConfiguration());
                }));
        o.add(new nie.translator.rtranslator.tools.Panel.Opt(t("Read their words aloud", "त्यांचे शब्द वाचून दाखवा"),
                t("After they stop talking. Hold the big microphone to talk; let go and they don't hear you.",
                        "ते बोलायचे थांबल्यावर. बोलण्यासाठी मोठा माइक दाबून ठेवा; सोडल्यावर त्यांना ऐकू येत नाही."),
                s.readAloudOn(), () -> s.setReadAloud(!s.readAloudOn())));
        o.add(new nie.translator.rtranslator.tools.Panel.Opt(t("Get the voice", "आवाज मिळवा"), t("If nothing is read, or to pick another voice", "वाचले जात नसल्यास, किंवा दुसरा आवाज निवडण्यासाठी"),
                null, () -> getVoice(this)));
        nie.translator.rtranslator.tools.Panel.show(this, t("Accessibility", "सुलभता"), o, this::refresh);
    }

    /** Opens the page where the voice can be downloaded; says so when the phone has none. */
    public static void getVoice(Activity a) {
        android.widget.Toast.makeText(a, CallVoice.install(a)
                ? MyLanguage.pick(a, "Pick your language there and download its voice.", "तिथे तुमची भाषा निवडा आणि तिचा आवाज डाउनलोड करा.")
                : MyLanguage.pick(a, "This phone has no page for voices.", "या फोनवर आवाजांचे पान नाही."), android.widget.Toast.LENGTH_LONG).show();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (s != null) s.recheckVoice();
    }

    /** Build 8: the volume keys change their voice (the call's own volume); show where it is now. */
    @Override
    public boolean dispatchKeyEvent(android.view.KeyEvent e) {
        boolean handled = super.dispatchKeyEvent(e);
        int k = e.getKeyCode();
        if (e.getAction() == android.view.KeyEvent.ACTION_UP && (k == android.view.KeyEvent.KEYCODE_VOLUME_UP || k == android.view.KeyEvent.KEYCODE_VOLUME_DOWN))
            showLevel();
        return handled;
    }

    private final Runnable hideLevel = () -> levelView.setVisibility(View.GONE);

    private void showLevel() {
        android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
        if (am == null || levelView == null) return;
        int max = Math.max(1, am.getStreamMaxVolume(android.media.AudioManager.STREAM_VOICE_CALL));
        int pct = Math.round(100f * am.getStreamVolume(android.media.AudioManager.STREAM_VOICE_CALL) / max);
        levelView.setText(t("🔊 Their voice: ", "🔊 त्यांचा आवाज: ") + pct + " %");
        levelView.setVisibility(View.VISIBLE);
        main.removeCallbacks(hideLevel);
        main.postDelayed(hideLevel, 2500);
    }

    private static String dots() {
        int n = (int) (SystemClock.elapsedRealtime() / 400 % 3) + 1;
        return " " + "•••".substring(0, n);
    }

    @Override
    protected void onDestroy() {
        main.removeCallbacksAndMessages(null);
        if (shareDialog != null && shareDialog.isShowing()) shareDialog.dismiss();   // a recreated screen asks again
        if (s != null) {
            s.detach(refresher, localView, remoteView);
        }
        if (renderersReady) {
            remoteView.release();
            localView.release();
        }
        super.onDestroy();
    }
}

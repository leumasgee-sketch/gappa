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
import org.webrtc.SurfaceViewRenderer;

import java.util.ArrayList;
import java.util.List;

import nie.translator.rtranslator.R;
import nie.translator.rtranslator.family.MyLanguage;
import nie.translator.rtranslator.tools.Ui;

/**
 * mr115: the call screen. Their video fills the screen (a big name for voice calls). Build 4 (owner 12-19): one caption strip at the bottom with only their newest line in the reader's language (at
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

    private FrameLayout root;
    private SurfaceViewRenderer remoteView, localView;
    private boolean renderersReady;
    private TextView nameView, statusView, bigInitial, theyTalkView, theirMain, mineView, nudgeView, turnView, noteView;
    private View talkFill;
    private LinearLayout top, talkTrack, controls, incomingBox, captionsBox, holdBox;
    private ImageView muteB, camB, speakerB;
    // build 3: one-tap replies, their reply, overlap, earlier captions, coaching
    private TextView reactionView, overlapView, carefulView, mutedBar, levelView;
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
        s.begin(cam && !partner, mic);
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
                                + "\"Your words: ✓ shown\" means their screen has shown them for a few seconds. "
                                + "Tap their words for earlier captions; long-press them to ask what they meant. On video calls the buttons hide after "
                                + "a few seconds: tap the screen to bring them back. With a headset, their words can be read aloud to you (⋯ menu).\n\n"
                                + "🧠 Hard topic (in ⋯): for medical, money, land or plans with numbers. Captions use the fuller Claude model "
                                + "and are slower; both people should speak slowly. Tap it again when the hard part is over. Captions can still be wrong: "
                                + "check names, numbers and \"not\" out loud.\n\n"
                                + "Your words are written down on your phone; to translate them they go through Gappa's server to Claude, unless "
                                + "\"Translate offline only\" is on. Then they stay on the phones, unless you accept an offer to translate both sides. "
                                + "Gappa doesn't save the call or its captions.",
                        "एक वाक्य बोला, मग थांबा. प्रत्येक थांब्यानंतर तुमचे शब्द त्यांच्या भाषेत त्यांच्या स्क्रीनवर दिसतात. "
                                + "त्यांचे शब्द इथे तसेच दिसतात.\n\nतुम्ही बोलताना एक पातळ पट्टी भरते. ती केशरी झाली की थांबा, म्हणजे त्यांना वाचता येईल.\n\n"
                                + "\"तुमचे शब्द: ✓ दाखवले\" म्हणजे त्यांच्या स्क्रीनवर ते काही सेकंद दिसले. "
                                + "आधीचे मथळे पाहण्यासाठी त्यांच्या शब्दांवर टॅप करा; त्यांना काय म्हणायचे होते हे विचारण्यासाठी दाबून ठेवा. व्हिडिओ कॉलवर बटणे "
                                + "काही सेकंदांनी लपतात: परत आणण्यासाठी स्क्रीनवर टॅप करा. हेडसेट असल्यास त्यांचे शब्द तुम्हाला मोठ्याने वाचून दाखवता येतात (⋯ मेनू).\n\n"
                                + "🧠 अवघड विषय (⋯ मध्ये): औषध, पैसे, जमीन किंवा आकड्यांच्या योजना यांसाठी. मथळे मोठे Claude मॉडेल वापरतात "
                                + "आणि उशिरा येतात; दोघांनीही हळू बोलावे. अवघड भाग संपल्यावर पुन्हा टॅप करा. मथळे तरीही चुकू शकतात: "
                                + "नावे, आकडे आणि \"नाही\" मोठ्याने तपासा.\n\n"
                                + "तुमचे शब्द तुमच्या फोनवर लिहिले जातात; भाषांतरासाठी ते गप्पा सर्व्हरमार्फत Claude कडे जातात, "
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

        remoteView = new SurfaceViewRenderer(this);
        root.addView(remoteView, new FrameLayout.LayoutParams(-1, -1));
        bigInitial = Ui.text(this, "", 72, Ui.WHITE, true);
        bigInitial.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams bi = new FrameLayout.LayoutParams(dp(140), dp(140), Gravity.CENTER_HORIZONTAL | Gravity.TOP);
        bi.topMargin = dp(150);
        bigInitial.setBackground(Ui.round(this, Ui.TEAL, 70));
        root.addView(bigInitial, bi);

        localView = new SurfaceViewRenderer(this);
        localView.setZOrderMediaOverlay(true);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(96), dp(128), Gravity.TOP | Gravity.END);
        lp.topMargin = dp(84);
        lp.rightMargin = dp(12);
        root.addView(localView, lp);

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
        root.addView(top, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        // bottom (owner 12-19 build 3 test): one short caption strip,
        // small chips, one row of buttons. No other-language line, no previous line, no "You:" block.
        LinearLayout bottom = Ui.column(this);
        bottom.setPadding(dp(12), dp(8), dp(12), dp(12));

        captionsBox = Ui.column(this);
        // chips: "Maya is speaking" / "Translating", "Your turn", "Pause so they can read", "One at a time", their 👍
        LinearLayout chips = Ui.row(this);
        chips.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.CENTER_VERTICAL);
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
        reactionView = chip(Ui.MARI, Ui.INK);
        reactionView.setTextSize(18);
        reactionView.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        for (TextView c : new TextView[]{levelView, carefulView, reactionView, theyTalkView, overlapView, nudgeView, turnView}) {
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

        // the caption strip: only their newest line, in the reader's language, at most 3 short lines on a dark band
        theirMain = Ui.text(this, "", 24, Ui.WHITE, true);
        theirMain.setGravity(Gravity.CENTER);
        theirMain.setMaxLines(3);
        theirMain.setEllipsize(android.text.TextUtils.TruncateAt.END);
        theirMain.setBackground(Ui.round(this, 0xB3000000, 14));
        theirMain.setPadding(dp(14), dp(8), dp(14), dp(8));
        theirMain.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);   // TalkBack reads new captions
        theirMain.setOnLongClickListener(v -> {   // "What did they mean?" (one Claude request, only when asked)
            meaning(latestTheirs(0));
            return true;
        });
        theirMain.setOnClickListener(v -> earlier());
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
        // swipe up on the captions: earlier captions
        final android.view.GestureDetector swipe = new android.view.GestureDetector(this, new android.view.GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onFling(MotionEvent a, MotionEvent b, float vx, float vy) {
                if (a != null && vy < -800 && Math.abs(vy) > Math.abs(vx)) {
                    earlier();
                    return true;
                }
                return false;
            }
        });
        theirMain.setOnTouchListener((v, e) -> {
            swipe.onTouchEvent(e);
            return false;   // taps and long-presses still reach the caption
        });
        bottom.addView(captionsBox, Ui.wide());

        // hold-to-talk (optional)
        holdBox = Ui.column(this);
        TextView holdB = Ui.pill(this, t("Hold to talk", "बोलण्यासाठी दाबून ठेवा"), Ui.TEAL, Ui.WHITE);
        holdB.setMinHeight(dp(60));
        holdB.setOnTouchListener((v, e) -> {
            if (s == null) return false;
            if (e.getAction() == MotionEvent.ACTION_DOWN) {
                s.hold(true);
                v.setBackground(Ui.round(this, Ui.MARI, 24));
                ((TextView) v).setTextColor(Ui.INK);
            } else if (e.getAction() == MotionEvent.ACTION_UP || e.getAction() == MotionEvent.ACTION_CANCEL) {
                s.hold(false, e.getAction() == MotionEvent.ACTION_CANCEL);   // build 8 (B4): an interrupted press isn't sent
                v.setBackground(Ui.round(this, Ui.TEAL, 24));
                ((TextView) v).setTextColor(Ui.WHITE);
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
        mineView.setTextSize(wide ? 19 : 14);
        mineView.setTextColor(wide ? Ui.WHITE : 0xFFDDE6E4);
        mineView.setShadowLayer(wide ? 6 : 4, 0, 1, 0xFF000000);
        statusView.setTextSize(wide ? 19 : Ui.SMALL);
        statusView.setTextColor(wide ? Ui.WHITE : 0xFFDDE6E4);
        nameView.setTextSize(wide ? 26 : 22);
        noteView.setTextSize(wide ? 18 : Ui.SMALL);
        for (TextView chip : new TextView[]{theyTalkView, turnView, nudgeView, overlapView, carefulView, levelView})
            chip.setTextSize(wide ? 19 : 15);
        top.setBackground(new android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{wide ? 0xCC000000 : 0x99000000, 0x00000000}));
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        if (theirMain != null) applyOrientation(c);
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

    private void refreshChrome() {
        if (s == null) return;
        CallSession.State st = s.state();
        boolean incomingWaiting = st == CallSession.State.RINGING_IN && !begun;
        boolean hide = s.video() && st == CallSession.State.LIVE && !s.holdMode() && !Ui.talkBackOn(this)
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
    }

    @Override
    public void onUserInteraction() {
        super.onUserInteraction();
        poke();
    }

    private void more(View anchor) {
        if (s == null) return;
        java.util.List<nie.translator.rtranslator.tools.Panel.Opt> o = new java.util.ArrayList<>();
        if (s.video()) {
            o.add(new nie.translator.rtranslator.tools.Panel.Opt(t("Speaker", "स्पीकर"), t("Off uses the earpiece", "बंद असल्यास इअरपीस"), s.speaker(), () -> s.setSpeaker(!s.speaker())));
            if (!s.cameraOff()) o.add(new nie.translator.rtranslator.tools.Panel.Opt(t("Switch camera", "कॅमेरा बदला"), null, null, () -> s.switchCamera()));
        }
        o.add(new nie.translator.rtranslator.tools.Panel.Opt(s.meMarathi() ? t("I'm speaking Marathi", "मी मराठी बोलतो") : t("I'm speaking English", "मी इंग्रजी बोलतो"),
                s.meMarathi() ? t("Tap to switch to English", "इंग्रजीसाठी टॅप करा") : t("Tap to switch to Marathi", "मराठीसाठी टॅप करा"),
                null, () -> s.setMeMarathi(!s.meMarathi())));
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
        o.add(new nie.translator.rtranslator.tools.Panel.Opt(t("Read their words aloud", "त्यांचे शब्द मोठ्याने वाचा"), t("Volume and test", "आवाज आणि चाचणी"),
                s.readAloudOn(), this::readAloudSettings));
        // owner 12-20: Android turns full-screen ringing off on every app update,
        // so it is never nagged about after the first time; it's offered here while it's off
        if (CallRing.fullScreenBlocked(this))
            o.add(new nie.translator.rtranslator.tools.Panel.Opt(t("Allow full-screen ring", "पूर्ण स्क्रीन रिंग चालू करा"),
                    t("Calls fill the lock screen (Android turns this off after updates)", "कॉल लॉक स्क्रीनवर पूर्ण दिसतो (अपडेटनंतर Android हे बंद करतो)"), null,
                    () -> CallRing.openFullScreenSetting(this)));
        o.add(new nie.translator.rtranslator.tools.Panel.Opt(t("Earlier captions", "आधीचे मथळे"), null, null, this::earlier));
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
        holdBox.setVisibility(st == CallSession.State.LIVE && s.holdMode() ? View.VISIBLE : View.GONE);

        // video views (the EGL context exists once the call is set up)
        if (!renderersReady && s.eglContext() != null) {
            remoteView.init(s.eglContext(), null);
            remoteView.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FILL);
            localView.init(s.eglContext(), null);
            localView.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FILL);
            s.showRemote(remoteView);
            s.showLocal(localView);
            renderersReady = true;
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
                status = s.reconnecting() ? t("Reconnecting…", "पुन्हा जोडत आहे…") : Ui.clock(SystemClock.elapsedRealtime() - s.liveSince());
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
        muteB.setVisibility(s.holdMode() ? View.GONE : View.VISIBLE);
        camB.setVisibility(video ? View.VISIBLE : View.GONE);
        speakerB.setVisibility(video ? View.GONE : View.VISIBLE);   // video: speaker is in ⋯
        camB.setImageResource(s.cameraOff() ? R.drawable.ic_g_videocam_off : R.drawable.ic_g_videocam);
        camB.setContentDescription(s.cameraOff() ? t("Camera on", "कॅमेरा चालू") : t("Camera off", "कॅमेरा बंद"));
        speakerB.setImageResource(s.speaker() ? R.drawable.ic_g_speaker : R.drawable.ic_g_earpiece);
        speakerB.setContentDescription(s.speaker() ? t("Speaker on: tap for the earpiece", "स्पीकर चालू: इअरपीससाठी टॅप करा")
                : t("Earpiece: tap for the speaker", "इअरपीस: स्पीकरसाठी टॅप करा"));

        showCaptions();
        refreshCues();
    }

    private void showCaptions() {
        CallSession.Line theirs = latestTheirs(0), mine = null;
        List<CallSession.Line> ls = s.lines();
        for (int i = ls.size() - 1; i >= 0 && mine == null; i--) if (ls.get(i).mine) mine = ls.get(i);
        if (theirs == null) {
            theirMain.setText("");
            theirMain.setVisibility(View.GONE);
        } else {
            String shown = readerFirst(theirs, MyLanguage.isMarathi(this))[0];
            theirMain.setText(shown.isEmpty() ? "…" : shown);
            theirMain.setVisibility(View.VISIBLE);
        }
        // my own line: only its status, so I know what their screen is doing (the words themselves are on theirs)
        String status = "";
        if (mine == null) status = t("Say a sentence, then pause", "एक वाक्य बोला, मग थांबा");
        else if (mine.translated.isEmpty() && !mine.asSaid && !mine.read) status = t("Your words: translating…", "तुमचे शब्द: भाषांतर होत आहे…");
        // build 8 (review B3): we only know their screen showed it for a while, not that they read or understood it
        else if (!mine.read) status = t("Your words: sent", "तुमचे शब्द: पाठवले");
        else if (SystemClock.elapsedRealtime() - mine.saidAt < 20_000) status = t("Your words: ✓ shown", "तुमचे शब्द: ✓ दाखवले");
        mineView.setText(status);
        mineView.setVisibility(inPip || status.isEmpty() ? View.GONE : View.VISIBLE);
        noteView.setText(s.note());
        noteView.setVisibility(s.note().isEmpty() ? View.GONE : View.VISIBLE);
    }

    /** {the line in the reader's language, the other language}. Pure, for tests. */
    static String[] readerFirst(CallSession.Line l, boolean readerMarathi) {
        boolean saidInReaderLang = l.marathi == readerMarathi;
        if (saidInReaderLang || l.translated.isEmpty()) return new String[]{l.said, saidInReaderLang ? l.translated : ""};
        return new String[]{l.translated, l.said};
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
        overlapView.setVisibility(s.overlapping() ? View.VISIBLE : View.GONE);
        // build 8: the same chip says when captions are translated both sides by one person's Claude, or offline for them
        String note = "";
        if (s.careful()) note = s.carefulByThem()
                ? "🧠 " + who + t(" turned on Hard topic: speak slowly, captions are slower", " यांनी अवघड विषय चालू केला: हळू बोला, मथळे उशिरा येतात")
                : t("🧠 Hard topic on: captions are slower · tap to turn off", "🧠 अवघड विषय चालू: मथळे उशिरा येतात · बंद करण्यासाठी टॅप करा");
        else if (s.sharing()) note = t("🤝 Your Claude translates both sides · tap to stop", "🤝 तुमचा Claude दोन्ही बाजू भाषांतरित करतो · थांबवण्यासाठी टॅप करा");
        else if (s.sharedByThem()) note = "🤝 " + who + t("'s Claude translates both sides · tap to stop", " यांचा Claude दोन्ही बाजू भाषांतरित करतो · थांबवण्यासाठी टॅप करा");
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
        nudgeView.setVisibility(nudge ? View.VISIBLE : View.GONE);
        long since = SystemClock.elapsedRealtime() - s.theirLastLineAt();
        long readFor = last == null ? 2000 : CallFlow.readMs(readerFirst(last, MyLanguage.isMarathi(this))[0]);
        // "Your turn": once they've stopped and you've had time to read their words
        boolean turn = s.theirLastLineAt() > 0 && since > readFor && since < readFor + 5000 && !theyTalk && ms == 0;
        turnView.setVisibility(turn ? View.VISIBLE : View.GONE);
        if (s.state() == CallSession.State.LIVE && !s.reconnecting())
            statusView.setText(Ui.clock(SystemClock.elapsedRealtime() - s.liveSince()));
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

    /** Earlier captions of this call (memory only; gone when the call ends). */
    private void earlier() {
        if (s == null || s.lines().isEmpty()) return;
        boolean readMarathi = MyLanguage.isMarathi(this);
        String who = s.peerName.isEmpty() ? t("They", "ते") : s.peerName;
        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        LinearLayout col = Ui.column(this);
        col.setPadding(dp(20), dp(8), dp(20), dp(8));
        for (CallSession.Line l : s.lines()) {
            String[] two = l.mine ? new String[]{l.said, l.translated} : readerFirst(l, readMarathi);
            TextView a = Ui.text(this, (l.mine ? t("You", "तुम्ही") : who) + ": " + two[0], 19, Ui.INK, !l.mine);
            col.addView(a, Ui.wide(this, 10));
            if (!two[1].isEmpty()) col.addView(Ui.text(this, two[1], 15, Ui.MUTED, false), Ui.wide(this, 2));
            if (!l.mine) a.setOnLongClickListener(v -> {
                meaning(l);
                return true;
            });
        }
        sv.addView(col);
        sv.post(() -> sv.fullScroll(View.FOCUS_DOWN));
        new AlertDialog.Builder(this, nie.translator.rtranslator.R.style.GappaDialog).setTitle(t("Earlier in this call", "या कॉलमध्ये आधी")).setView(sv)
                .setPositiveButton(t("Close", "बंद करा"), null).show();
    }

    /** How loud their real voice stays while a translation is read aloud (per person). */
    /**
     * Build 8 (owner 12-19): one place for reading their words aloud: on/off, how
     * loud the reading is, how far their real voice drops while it reads, and a Test button. It plays wherever the call's
     * sound goes (speaker, earpiece or headset).
     */
    private void readAloudSettings() {
        if (s == null) return;
        LinearLayout col = Ui.column(this);
        col.setPadding(dp(24), dp(8), dp(24), dp(4));
        android.widget.Switch on = new android.widget.Switch(this);
        on.setText(t("Read their words aloud", "त्यांचे शब्द मोठ्याने वाचा"));
        on.setTextSize(18);
        // owner 12-20: the switch label came out white on the white panel (the call screen's dark theme): Gappa colours
        on.setTextColor(Ui.INK);
        Ui.styleSwitch(on);
        on.setScaleX(1f);   // the label is part of this switch: keep the text its normal size
        on.setScaleY(1f);
        on.setSwitchMinWidth(dp(56));
        on.setChecked(s.readAloudOn());
        col.addView(on, Ui.wide());
        TextView rv = Ui.text(this, "", Ui.BODY, Ui.INK, false);
        android.widget.SeekBar read = new android.widget.SeekBar(this);
        read.setMax(100);
        read.setProgress(s.readVolume());
        TextView bv = Ui.text(this, "", Ui.BODY, Ui.INK, false);
        android.widget.SeekBar bal = new android.widget.SeekBar(this);
        bal.setMax(100);
        bal.setProgress(s.balance());
        Runnable show = () -> {
            rv.setText(t("Reading volume: ", "वाचनाचा आवाज: ") + read.getProgress() + " %");
            bv.setText(t("Their real voice while it reads: ", "वाचताना त्यांचा खरा आवाज: ") + bal.getProgress() + " %"
                    + (bal.getProgress() == 0 ? t(" (only the reading)", " (फक्त वाचन)") : ""));
        };
        show.run();
        android.widget.SeekBar.OnSeekBarChangeListener l = new android.widget.SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(android.widget.SeekBar b, int p, boolean user) {
                show.run();
            }

            public void onStartTrackingTouch(android.widget.SeekBar b) {
            }

            public void onStopTrackingTouch(android.widget.SeekBar b) {
                s.setReadVolume(read.getProgress());
                s.setBalance(bal.getProgress());
            }
        };
        read.setOnSeekBarChangeListener(l);
        bal.setOnSeekBarChangeListener(l);
        for (android.widget.SeekBar b : new android.widget.SeekBar[]{read, bal}) {   // Gappa teal, not the dark theme's pale blue
            b.setProgressTintList(android.content.res.ColorStateList.valueOf(Ui.TEAL));
            b.setThumbTintList(android.content.res.ColorStateList.valueOf(Ui.TEAL));
            b.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(Ui.LINE));
        }
        col.addView(rv, Ui.wide(this, 14));
        col.addView(read, Ui.wide(this, 4));
        col.addView(bv, Ui.wide(this, 14));
        col.addView(bal, Ui.wide(this, 4));
        TextView test = Ui.pill(this, t("▶ Test", "▶ चाचणी"), Ui.TEAL, Ui.WHITE);
        test.setOnClickListener(v -> {
            s.setReadVolume(read.getProgress());
            s.testReadAloud();
        });
        LinearLayout.LayoutParams tp = Ui.wrap();
        tp.topMargin = dp(14);
        col.addView(test, tp);
        col.addView(Ui.text(this, t("It reads every caption of theirs. It plays where the call's sound goes: the speaker, the earpiece or a headset. On the speaker, your mic "
                        + "pauses while it reads so the reading isn't captioned as you.",
                "त्यांचा प्रत्येक मथळा वाचला जातो. "
                        + "कॉलचा आवाज जिथे जातो तिथे हे वाजते: स्पीकर, इअरपीस किंवा हेडसेट. स्पीकरवर वाचताना तुमचा माइक थांबतो, म्हणजे वाचन "
                        + "तुमचे बोलणे म्हणून मथळ्यात जात नाही."), Ui.SMALL, Ui.MUTED, false), Ui.wide(this, 12));
        Runnable label = () -> on.setText(t("Read their words aloud: ", "त्यांचे शब्द मोठ्याने वाचा: ") + (on.isChecked() ? t("ON", "चालू") : t("OFF", "बंद")));
        label.run();
        on.setOnCheckedChangeListener((b, c) -> {
            s.setReadAloud(c);
            label.run();
        });
        new AlertDialog.Builder(this, nie.translator.rtranslator.R.style.GappaDialog).setTitle(t("Read their words aloud", "त्यांचे शब्द मोठ्याने वाचा"))
                .setView(col).setPositiveButton(t("Done", "झाले"), (x, y) -> {
                    s.setReadVolume(read.getProgress());
                    s.setBalance(bal.getProgress());
                    refresh();
                }).show();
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

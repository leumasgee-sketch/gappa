/*
 * Gappa mr92 (owner 12-14): the reply boxes only had the keyboard's dictation, so a
 * phone whose keyboard has no Marathi voice typing couldn't speak a reply. This 🎤 button records with Gappa's own
 * speech model (the one the main screen uses, in the owner's language) and adds the words to the text box, so the
 * reply can still be read and edited before it is translated. Tap 🎤 to start, tap ■ when finished.
 *
 * Licensed under the Apache License, Version 2.0.
 */

package nie.translator.rtranslator.tools;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.widget.TextView;
import android.widget.EditText;
import android.widget.Toast;

import androidx.annotation.NonNull;

import nie.translator.rtranslator.Global;
import nie.translator.rtranslator.R;
import nie.translator.rtranslator.family.MyLanguage;
import nie.translator.rtranslator.voice_translation.neural_networks.NeuralNetworkApi;
import nie.translator.rtranslator.voice_translation.neural_networks.voice.Recognizer;
import nie.translator.rtranslator.voice_translation.neural_networks.voice.RecognizerListener;
import nie.translator.rtranslator.voice_translation.neural_networks.voice.Recorder;

public final class SpeakButton {
    public static final int MIC_REQUEST = 7492;

    private final Activity activity;
    private final EditText box;
    private final TextView button;
    /** mr112: the language being spoken. It can be switched (मराठी | EN by the mic) but never during a dictation. */
    private boolean marathi;
    private long startedAt;
    private Runnable stateChanged;
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!listening || released) return;
            String clock = Ui.clock(android.os.SystemClock.elapsedRealtime() - startedAt);
            button.setText(clock);
            button.setContentDescription(pick("Stop, " + clock, "थांबा, " + clock));
            box.setHint(pick("Listening… " + clock + ". Tap the red button when you're done", "ऐकत आहे… " + clock + ". झाल्यावर लाल बटण दाबा"));
            main.postDelayed(this, 500);
        }
    };
    private final Handler main = new Handler(Looper.getMainLooper());
    private Recorder recorder;
    private Recognizer recognizer;
    private RecognizerListener listener;
    private volatile boolean waiting;
    private boolean listening, released;
    /**
     * mr108 (12-18 logs: dictations of 25-28 s): the recorder hands over a piece every 29 s while you keep talking.
     * Pieces are recognised one at a time, in order, and each one's words go into the box; listening carries on
     * until ■ (or MAX_PIECES pieces, about 3 minutes). Before, the first piece ended the mic and the rest was lost.
     */
    private final java.util.ArrayDeque<float[]> pieces = new java.util.ArrayDeque<>();
    private int piecesThisTurn;
    static final int MAX_PIECES = 6;
    /** mr109 (review): bumped when a dictation is dropped, so a waiting "model still loading" retry stops. */
    private int generation;
    /**
     * mr126: the piece being recognised, kept for "Share my voice" (off unless switched on). Requests
     * and answers are counted: an answer left over from a dropped dictation must not be saved with the next one's audio.
     */
    private float[] clip;
    private int hideSession;
    private final java.util.concurrent.atomic.AtomicInteger asked = new java.util.concurrent.atomic.AtomicInteger(),
            answered = new java.util.concurrent.atomic.AtomicInteger();
    private CharSequence hint;   // the box's own hint, put back when not listening

    public SpeakButton(Activity activity, EditText box) {
        this.activity = activity;
        this.box = box;
        this.marathi = MyLanguage.isMarathi(activity);
        Unsure.clearOnEdit(box);
        button = Ui.pill(activity, "", Ui.TEAL, Ui.WHITE);
        button.setPadding(Ui.dp(activity, 12), Ui.dp(activity, 8), Ui.dp(activity, 12), Ui.dp(activity, 8));
        button.setCompoundDrawablePadding(0);
        idle();
        button.setOnClickListener(v -> {
            if (listening) finish(); else start();
        });
    }

    public TextView button() {
        return button;
    }

    public boolean marathi() {
        return marathi;
    }

    /** Switches the spoken language. Returns false (and changes nothing) while a dictation is running. */
    public boolean setMarathi(boolean m) {
        if (busy()) return false;
        marathi = m;
        idle();
        return true;
    }

    /** Called whenever listening starts or everything is written down (the language switch locks meanwhile). */
    public void onState(Runnable r) {
        stateChanged = r;
    }

    private void look(int icon, int bg, int fg, String label, String description) {
        android.graphics.drawable.Drawable d = icon == 0 ? null : activity.getDrawable(icon);
        if (d != null) {
            d = d.mutate();
            d.setTint(fg);
            int size = Ui.dp(activity, 24);
            d.setBounds(0, 0, size, size);
        }
        button.setCompoundDrawables(d, null, null, null);
        button.setCompoundDrawablePadding(label.isEmpty() ? 0 : Ui.dp(activity, 6));
        button.setText(label);
        button.setTextColor(fg);
        button.setBackground(Ui.round(activity, bg, 24));
        button.setContentDescription(description);
    }

    private String pick(String en, String mr) {
        return MyLanguage.pick(activity, en, mr);
    }

    /** 12-18 (owner request): the speech model only
     *  works on the whole clip, so words can't appear live; the box says what's happening instead. */
    private void status(String en, String mr) {
        if (hint == null) hint = box.getHint();
        box.setHint(en == null ? hint : pick(en, mr));
    }

    private void idle() {
        listening = false;
        main.removeCallbacks(tick);
        if (hint != null) box.setHint(hint);
        button.setEnabled(true);
        // marigold with dark ink = मराठी, teal with white = English (the same colours as the language switch)
        look(R.drawable.ic_g_mic, marathi ? Ui.MARI : Ui.TEAL, marathi ? Ui.INK : Ui.WHITE, "",
                marathi ? pick("Speak Marathi", "मराठीत बोला") : pick("Speak English", "इंग्रजीत बोला"));
        if (stateChanged != null) stateChanged.run();
    }

    /** Starts listening now (the "Speak reply" notification button opens the box with this). */
    public void start() {
        if (released || listening) return;
        if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            activity.requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, MIC_REQUEST);
            Toast.makeText(activity, pick("Allow the microphone, then tap the mic again", "मायक्रोफोनला परवानगी द्या, मग पुन्हा माइक दाबा"), Toast.LENGTH_LONG).show();
            return;
        }
        if (!ModelStore.problems(activity).isEmpty()) {
            Toast.makeText(activity, pick("The speech model isn't downloaded yet. Use the keyboard's mic for now.",
                    "आवाज मॉडेल अजून डाउनलोड झाले नाही. सध्या कीबोर्डचा माइक वापरा."), Toast.LENGTH_LONG).show();
            return;
        }
        final Global global = (Global) activity.getApplication();
        if (recorder == null) {
            recorder = new Recorder(global, new Recorder.SimpleCallback() {
                @Override
                public void onVoice(@NonNull float[] data, int size) {
                    super.onVoice(data, size);
                    main.post(() -> piece(data));
                }
            });
            recorder.setManualMode(true);
        }
        recorder.startRecording();
        listening = true;
        piecesThisTurn = 0;
        hideSession = nie.translator.rtranslator.family.Hide.session();
        startedAt = android.os.SystemClock.elapsedRealtime();
        if (hint == null) hint = box.getHint();
        look(R.drawable.ic_g_stop, Ui.RED, Ui.WHITE, "0:00", pick("Stop", "थांबा"));
        main.removeCallbacks(tick);
        main.post(tick);   // mr112: a running timer on the button and in the box
        if (stateChanged != null) stateChanged.run();
        String lang = marathi ? Global.MARATHI : Global.ENGLISH;
        if (global.getSpeechRecognizer() == null) {   // the model loads while they speak
            global.initializeSpeechRecognizer(new NeuralNetworkApi.InitListener() {
                @Override
                public void onInitializationFinished() {
                    Recognizer r = global.getSpeechRecognizer();
                    if (r != null) r.preload(lang);
                }

                @Override
                public void onError(int[] reasons, long value) {
                    main.post(() -> {
                        stopAll();
                        failed(pick("The speech model could not load.", "आवाज मॉडेल लोड झाले नाही."));
                    });
                }
            });
        } else {
            global.getSpeechRecognizer().preload(lang);
        }
        if (marathi) nie.translator.rtranslator.culture.PhraseFix.preload(activity);
        new Diagnostics.Row("reply_mic").note("start " + (marathi ? "mr" : "en")).log();
    }

    /** mr108: one piece of audio (29 s cap while still talking, or the rest after ■), in order. */
    private void piece(float[] data) {
        if (released) return;
        piecesThisTurn++;
        if (listening && piecesThisTurn >= MAX_PIECES) finish();   // about 3 minutes: stop here
        new Diagnostics.Row("reply_mic").note("piece " + piecesThisTurn + (listening ? " (still listening)" : "")).log();
        pieces.addLast(data);
        if (!waiting) recognise(pieces.pollFirst());
    }

    private void finish() {
        listening = false;
        main.removeCallbacks(tick);
        button.setEnabled(false);
        look(0, Ui.TAG_BG, Ui.MUTED, "…", pick("Writing down what you said", "तुम्ही जे बोललात ते लिहित आहे"));
        status("Writing down what you said…", "तुम्ही जे बोललात ते लिहित आहे…");
        if (recorder != null) recorder.stopRecording();   // hands the audio to onVoice
        // mr108: ■ right after a 29 s piece can leave no audio at all: don't sit on "Recognising…"
        main.postDelayed(() -> {
            if (!released && !listening && !waiting && pieces.isEmpty()) idle();
        }, 3000);
    }

    /** mr108: ends a dictation that can't go on (model didn't load). */
    /** mr109 (review): true while words may still arrive in the box (listening, or pieces not written down yet). */
    public boolean busy() {
        return listening || waiting || !pieces.isEmpty();
    }

    /** mr109 (review): drops the dictation (the chat changed): nothing more is written into the box. */
    public void cancel() {
        if (released) return;
        stopAll();
        idle();
    }

    private void stopAll() {
        generation++;
        if (listening && recorder != null) {
            try {
                recorder.stopRecording();
            } catch (Throwable ignored) {
            }
        }
        listening = false;
        waiting = false;
        pieces.clear();
    }

    private void failed(String why) {
        if (released) return;
        if (listening || !pieces.isEmpty()) {   // mr108: one bad piece doesn't end the dictation
            next();
            return;
        }
        Toast.makeText(activity, why, Toast.LENGTH_SHORT).show();
        idle();
    }

    /** mr108: after a piece is written down: the next piece, or back to idle once ■ was tapped and all are done. */
    private void next() {
        if (!pieces.isEmpty()) recognise(pieces.pollFirst());
        else if (!listening) idle();
    }

    private void recognise(float[] data) {
        recognise(data, generation, 0);
    }

    private void recognise(float[] data, int gen, int tries) {
        if (released || gen != generation) return;   // mr109: dropped meanwhile (model failed to load, chat changed)
        waiting = true;   // mr108: also while the model is still loading, so pieces stay in order
        Global global = (Global) activity.getApplication();
        recognizer = global.getSpeechRecognizer();
        if (recognizer == null) {   // still loading
            if (tries >= 240) {   // mr109 (review): 2 minutes and still no model: stop instead of retrying forever
                stopAll();
                failed(pick("The speech model could not load.", "आवाज मॉडेल लोड झाले नाही."));
                return;
            }
            main.postDelayed(() -> recognise(data, gen, tries + 1), 500);
            return;
        }
        if (listener == null) {
            listener = new RecognizerListener() {
                @Override
                public void onSpeechRecognizedResult(String text, String languageCode, double confidenceScore, boolean isFinal) {
                    boolean own = answered.incrementAndGet() == asked.get();
                    if (!waiting) return;
                    waiting = false;
                    main.post(() -> recognised(text, own));
                }

                @Override
                public void onError(int[] reasons, long value) {
                    answered.incrementAndGet();
                    if (!waiting) return;
                    waiting = false;
                    main.post(() -> failed(pick("Didn't catch that.", "नीट ऐकू आले नाही.")));
                }
            };
            // ChatGPT build-12 review A5: owned requests (below), so this mic never takes a call's speech or the reverse
        }
        waiting = true;
        // mr107 (12-18 logs): a message box is messaging, so the 1.4 GB speech model unloads after the short
        // messaging idle time (2 min), not the 10-minute in-person one
        recognizer.setMessagingUse(true);
        clip = data;
        asked.incrementAndGet();
        recognizer.recognizeFor(listener, data, 1, marathi ? Global.MARATHI : Global.ENGLISH);
    }

    private void recognised(String text, boolean own) {
        float[] audio = own ? clip : null;
        clip = null;
        if (released) return;
        String raw = text == null ? "" : text.trim();
        if (raw.isEmpty() || raw.equals(Recognizer.UNDEFINED_TEXT)) {
            failed(pick("Didn't catch that.", "नीट ऐकू आले नाही."));
            return;
        }
        share(audio, raw);
        String t = nie.translator.rtranslator.culture.AsrFixes.apply(activity, raw, marathi ? "mr" : "en");   // known mishearings
        // mr123: words the model wasn't sure of are underlined; what was in the box keeps its own underlines
        box.setText(Unsure.join(box.getText(), join(box.getText().toString(), t), t));
        box.setSelection(box.getText().length());
        int unsure = Unsure.count(t);
        if (unsure > 0) Hint.toast(activity, "unsure", pick("Underlined: Gappa isn't sure it heard that right. Check before you send.",
                "अधोरेखित शब्द नीट ऐकू आले नसतील. पाठवण्याआधी तपासा."), Toast.LENGTH_LONG);
        new Diagnostics.Row("reply_mic").note("heard " + t.length() + " chars, " + unsure + " unsure words").log();
        next();
    }

    /** mr126: a no-op unless "Share my voice" is on. Whatever goes wrong here, the words still reach the box. */
    private void share(float[] audio, String raw) {
        if (audio == null || nie.translator.rtranslator.family.Hide.stale(hideSession)) return;
        try {
            nie.translator.rtranslator.family.VoiceShare.keep(activity, audio, raw, marathi ? "mr" : "en",
                    nie.translator.rtranslator.family.VoiceShare.MESSAGE);
        } catch (Throwable e) {   // also out of memory while copying the audio
            new Diagnostics.Row("reply_mic").note("voice clip not kept: " + e.getClass().getSimpleName()).log();
        }
    }

    /** The spoken words go after what's already typed. Pure, for tests. */
    static String join(String typed, String spoken) {
        String a = typed == null ? "" : typed.trim(), b = spoken == null ? "" : spoken.trim();
        if (a.isEmpty()) return b;
        if (b.isEmpty()) return a;
        return a + " " + b;
    }

    /** Call when the box closes: stops the mic and lets the model go. */
    public void release() {
        released = true;
        waiting = false;
        main.removeCallbacks(tick);
        if (recorder != null) {
            try {
                recorder.stop();
            } catch (Throwable ignored) {
            }
            try {
                recorder.destroy();
            } catch (Throwable ignored) {
            }
            recorder = null;
        }
        if (recognizer != null && listener != null) recognizer.removeCallback(listener);
    }
}

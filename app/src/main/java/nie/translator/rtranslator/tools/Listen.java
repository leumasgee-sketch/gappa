/*
 * Gappa mr112 (owner 12-18): reads one piece of text aloud with the phone's own voice, for
 * the Listen button on chat messages. One voice for the whole app run; a second tap on the same text stops it.
 * mr126 (testing on a slow tablet): the voice took 8 s to start, and taps meanwhile started and
 * stopped a clip under a second long. The voice now starts when a chat opens, and taps too close together do nothing.
 * Licensed under the Apache License, Version 2.0.
 */
package nie.translator.rtranslator.tools;

import android.content.Context;
import android.os.SystemClock;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.widget.Toast;

import java.util.Locale;

import nie.translator.rtranslator.family.MyLanguage;

public final class Listen {
    /** A tap on the same text this soon after it became audible is the same tap again, not "stop". */
    static final long REPEAT_MS = 1500;
    /** Asked for but silent this long: the next tap asks again. */
    static final long SILENT_MS = 10_000;

    private static TextToSpeech tts;
    private static boolean ready;
    private static String speaking = "";
    /** When the current text was asked for, and when it was first heard (0 = not yet). */
    private static long askedAt, heardAt;
    private static int asked;
    /** Tapped before the voice was ready: only the last one is read. */
    private static String waitingText;
    private static boolean waitingMarathi;

    public enum Tap {READ, STOP, IGNORE}

    private Listen() {
    }

    /** What a tap means. Pure, for tests. */
    public static Tap tap(boolean sameText, boolean busy, long askedAt, long heardAt, long now) {
        if (!sameText || askedAt == 0) return Tap.READ;
        if (heardAt == 0) return now - askedAt < SILENT_MS ? Tap.IGNORE : Tap.READ;
        if (now - heardAt < REPEAT_MS) return Tap.IGNORE;
        return busy ? Tap.STOP : Tap.READ;
    }

    /** Starts the phone's voice ahead of the first tap (a chat opened). Says nothing. */
    public static synchronized void warm(Context context) {
        if (tts == null) start(context.getApplicationContext());
    }

    public static synchronized void say(Context context, final String text, final boolean marathi) {
        final Context app = context.getApplicationContext();
        if (text == null || text.trim().isEmpty()) return;
        if (tts == null || !ready) {
            if (!text.equals(waitingText)) Toast.makeText(app, MyLanguage.pick(app, "Getting the voice ready…", "आवाज तयार होत आहे…"), Toast.LENGTH_SHORT).show();
            waitingText = text;
            waitingMarathi = marathi;
            if (tts == null) start(app);
            return;
        }
        long now = SystemClock.elapsedRealtime();
        switch (tap(text.equals(speaking), tts.isSpeaking(), askedAt, heardAt, now)) {
            case IGNORE:
                return;
            case STOP:
                stop();
                return;
            default:
                speak(app, text, marathi);
        }
    }

    private static void start(final Context app) {
        ready = false;
        tts = new TextToSpeech(app, status -> {
            synchronized (Listen.class) {
                String text = waitingText;
                waitingText = null;
                ready = status == TextToSpeech.SUCCESS && tts != null;
                if (ready) {
                    tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                        @Override
                        public void onStart(String id) {
                            synchronized (Listen.class) {
                                if (id != null && id.equals("listen" + asked)) heardAt = SystemClock.elapsedRealtime();
                            }
                        }

                        @Override
                        public void onDone(String id) {
                        }

                        @Override
                        public void onError(String id) {
                            synchronized (Listen.class) {
                                if (id != null && id.equals("listen" + asked)) speaking = "";   // the next tap tries again
                            }
                        }
                    });
                    if (text != null) speak(app, text, waitingMarathi);
                } else {
                    tts = null;
                    if (text != null) Toast.makeText(app, MyLanguage.pick(app, "This phone has no voice for reading aloud", "या फोनवर मोठ्याने वाचण्यासाठी आवाज नाही"), Toast.LENGTH_LONG).show();
                }
            }
        });
    }

    /** True, with a message on screen, when the phone has no voice for this language (r = what setLanguage said). */
    public static boolean noVoice(Context app, int r, boolean marathi) {
        if (r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED) return false;
        Toast.makeText(app, marathi
                ? MyLanguage.pick(app, "This phone has no Marathi voice installed", "या फोनवर मराठी आवाज नाही")
                : MyLanguage.pick(app, "This phone has no English voice installed", "या फोनवर इंग्रजी आवाज नाही"), Toast.LENGTH_LONG).show();
        return true;
    }

    private static void speak(Context app, String text, boolean marathi) {
        try {
            int r = tts.setLanguage(marathi ? new Locale("mr", "IN") : Locale.US);
            if (noVoice(app, r, marathi)) return;
            speaking = text;
            askedAt = SystemClock.elapsedRealtime();
            heardAt = 0;
            asked++;
            if (tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "listen" + asked) != TextToSpeech.SUCCESS) speaking = "";
            new Diagnostics.Row("listen").note((marathi ? "mr " : "en ") + text.length() + " chars").log();
        } catch (Throwable t) {
            speaking = "";
        }
    }

    public static synchronized void stop() {
        waitingText = null;
        try {
            if (tts != null && ready) tts.stop();
        } catch (Throwable ignored) {
        }
        speaking = "";
        askedAt = 0;
    }
}

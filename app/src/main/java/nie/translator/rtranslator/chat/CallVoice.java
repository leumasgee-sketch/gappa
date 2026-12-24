package nie.translator.rtranslator.chat;

import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;

import java.util.Locale;
import java.util.function.IntConsumer;

import nie.translator.rtranslator.tools.Diagnostics;

/**
 * mr131: the phone's own voice for reading aloud in calls. Only a voice installed on the phone: Android's default can be an
 * online one, which would send the words away even for someone on "offline only" (review B3 of build 12). Main thread.
 */
public final class CallVoice {
    public static final int READY = 0, NO_ENGINE = 1, NO_VOICE = 2;

    private TextToSpeech tts;
    private boolean ready;
    private final Context app;
    private android.content.ServiceConnection hold;

    interface Lines {
        void started(int n);

        void done(int n);

        /** The voice app failed at line n, or stopped it by itself. */
        void failed(int n);

        /** Android stopped the voice app: this CallVoice says nothing any more. */
        void gone();
    }

    /** Starts the voice. result (main thread): READY, NO_ENGINE or NO_VOICE. */
    CallVoice(Context c, boolean marathi, IntConsumer result, Lines lines) {
        app = c.getApplicationContext();
        final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
        tts = new TextToSpeech(c.getApplicationContext(), status -> main.post(() -> {
            if (tts == null) return;   // closed while it was starting
            int r = status != TextToSpeech.SUCCESS ? NO_ENGINE : pick(marathi) ? READY : NO_VOICE;
            ready = r == READY;
            if (ready && lines != null) {
                tts.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());   // follows the call: speaker, earpiece or headset
                hold(lines);
                tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                    private void tell(String id, IntConsumer what) {
                        try {
                            final int n = Integer.parseInt(id);
                            main.post(() -> {
                                if (tts != null) what.accept(n);   // closed: a new voice may be reading this line by now
                            });
                        } catch (NumberFormatException ignored) {
                        }
                    }

                    @Override
                    public void onStart(String id) {
                        tell(id, lines::started);
                    }

                    @Override
                    public void onDone(String id) {
                        tell(id, lines::done);
                    }

                    @Override
                    public void onError(String id) {
                        tell(id, lines::failed);
                    }

                    @Override
                    public void onStop(String id, boolean interrupted) {
                        tell(id, lines::failed);   // our own stops are over for the reader before this arrives
                    }
                });
            }
            new Diagnostics.Row("call_voice").note((marathi ? "mr " : "en ") + (r == READY ? "ready" : r == NO_VOICE ? "not installed" : "no voice engine")).log();
            result.accept(r);
        }));
    }

    private boolean pick(boolean marathi) {
        try {
            Locale want = marathi ? new Locale("mr", "IN") : Locale.US;
            int r = tts.setLanguage(want);
            if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) return false;
            Voice now = tts.getVoice();
            if (now != null && installed(now, want)) return true;   // the voice the person chose in Android's settings
            Voice best = null;
            for (Voice v : tts.getVoices()) if (v != null && installed(v, want) && (best == null || v.getQuality() > best.getQuality())) best = v;
            return best != null && tts.setVoice(best) == TextToSpeech.SUCCESS;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean installed(Voice v, Locale want) {
        return !v.isNetworkConnectionRequired() && v.getLocale().getLanguage().equals(want.getLanguage())
                && (v.getFeatures() == null || !v.getFeatures().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED));
    }

    boolean speak(String text, int id) {
        try {
            return ready && tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, String.valueOf(id)) == TextToSpeech.SUCCESS;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * mr136: a second connection to the voice app, for two things. BIND_IMPORTANT tells Android that it matters as much as
     * the call on the screen: on a 2.9 GB test tablet it was stopped for memory again and again. And it reports when the
     * voice app is stopped all the same, which TextToSpeech keeps to itself. (Asking isSpeaking() instead was wrong: it says
     * no while a voice that has just started is still loading, for longer than 6 s there.)
     */
    private void hold(Lines lines) {
        String engine = tts.getDefaultEngine();
        if (engine == null) return;
        android.content.ServiceConnection s = new android.content.ServiceConnection() {
            @Override
            public void onServiceConnected(android.content.ComponentName n, android.os.IBinder b) {
            }

            @Override
            public void onServiceDisconnected(android.content.ComponentName n) {   // main thread
                if (hold == this) lines.gone();
            }
        };
        try {
            hold = s;
            if (!app.bindService(new Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE).setPackage(engine), s,
                    Context.BIND_AUTO_CREATE | Context.BIND_IMPORTANT)) letGo();
        } catch (Throwable t) {
            letGo();
        }
        if (hold == null) new Diagnostics.Row("call_voice").note("no second connection").log();
    }

    private void letGo() {
        android.content.ServiceConnection s = hold;
        hold = null;
        try {
            if (s != null) app.unbindService(s);
        } catch (Throwable ignored) {
        }
    }

    void silence() {
        try {
            if (tts != null) tts.stop();
        } catch (Throwable ignored) {
        }
    }

    void close() {
        TextToSpeech t = tts;
        tts = null;
        ready = false;
        letGo();
        try {
            if (t != null) {
                t.stop();
                t.shutdown();
            }
        } catch (Throwable ignored) {
        }
    }

    /** Asks once whether this phone has an installed voice for the language. */
    public static void check(Context c, boolean marathi, IntConsumer result) {
        final CallVoice[] v = new CallVoice[1];
        v[0] = new CallVoice(c, marathi, r -> {
            v[0].close();
            result.accept(r);
        }, null);
    }

    /** Opens the voice engine's download page, else Android's text-to-speech settings. False: neither opens. */
    public static boolean install(Context c) {
        for (Intent i : new Intent[]{new Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA).setPackage("com.google.android.tts"),
                new Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA), new Intent("com.android.settings.TTS_SETTINGS")}) {
            try {
                c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return true;
            } catch (Throwable ignored) {
            }
        }
        return false;
    }
}

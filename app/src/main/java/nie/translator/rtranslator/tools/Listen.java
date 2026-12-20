/*
 * Gappa mr112 (owner 12-18): reads one piece of text aloud with the phone's own voice, for
 * the Listen button on chat messages. One voice for the whole app run; a second tap on the same text stops it.
 * Licensed under the Apache License, Version 2.0.
 */
package nie.translator.rtranslator.tools;

import android.content.Context;
import android.speech.tts.TextToSpeech;
import android.widget.Toast;

import java.util.Locale;

import nie.translator.rtranslator.family.MyLanguage;

public final class Listen {
    private static TextToSpeech tts;
    private static boolean ready;
    private static String speaking = "";

    private Listen() {
    }

    public static synchronized void say(Context context, final String text, final boolean marathi) {
        final Context app = context.getApplicationContext();
        if (text == null || text.trim().isEmpty()) return;
        if (tts != null && ready && tts.isSpeaking() && text.equals(speaking)) {   // second tap: stop
            tts.stop();
            speaking = "";
            return;
        }
        if (tts == null) {
            tts = new TextToSpeech(app, status -> {
                synchronized (Listen.class) {
                    ready = status == TextToSpeech.SUCCESS;
                    if (ready) speak(app, text, marathi);
                    else {
                        tts = null;
                        Toast.makeText(app, MyLanguage.pick(app, "This phone has no voice for reading aloud", "या फोनवर मोठ्याने वाचण्यासाठी आवाज नाही"), Toast.LENGTH_LONG).show();
                    }
                }
            });
            return;
        }
        if (ready) speak(app, text, marathi);
    }

    private static void speak(Context app, String text, boolean marathi) {
        try {
            int r = tts.setLanguage(marathi ? new Locale("mr", "IN") : Locale.US);
            if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                Toast.makeText(app, marathi
                        ? MyLanguage.pick(app, "This phone has no Marathi voice installed", "या फोनवर मराठी आवाज नाही")
                        : MyLanguage.pick(app, "This phone has no English voice installed", "या फोनवर इंग्रजी आवाज नाही"), Toast.LENGTH_LONG).show();
                return;
            }
            speaking = text;
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "listen");
            new Diagnostics.Row("listen").note((marathi ? "mr " : "en ") + text.length() + " chars").log();
        } catch (Throwable t) {
            speaking = "";
        }
    }

    public static synchronized void stop() {
        try {
            if (tts != null && ready) tts.stop();
        } catch (Throwable ignored) {
        }
        speaking = "";
    }
}

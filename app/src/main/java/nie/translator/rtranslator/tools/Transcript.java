/*
 * RTranslator Marathi (mr13): saved transcript of every translation.
 *
 * Writes one CSV file per app session to the phone's Downloads folder
 * (Downloads/Gappa-transcript-<date>-<time>.csv) with the original text and its
 * translation, so a conversation survives a crash and can be checked later, by a person or an AI.
 * Each row is written and the file closed straight away, so a crash loses at most the sentence
 * being translated. It can be switched off in Settings ("Save transcript").
 *
 * Columns: time, from, to, engine, work_ms, original, translation, note. Text columns are quoted
 * (RFC 4180), so commas and line breaks in the text are safe. A translation cut short by the loop
 * guard ends with the warning sign, as on screen.
 *
 * Licensed under the Apache License, Version 2.0.
 */

package nie.translator.rtranslator.tools;

import android.content.Context;
import android.util.Log;

import androidx.preference.PreferenceManager;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class Transcript {
    private static final String TAG = "Transcript";
    public static final String PREF_SAVE_TRANSCRIPT = "saveTranscript";
    private static final String HEADER = "time,from,to,engine,work_ms,original,translation,note\n";
    private static Transcript instance;

    private final Context context;
    private final DownloadsFile file;
    private final ExecutorService writer = Executors.newSingleThreadExecutor();
    private final SimpleDateFormat timeFormat = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);
    private boolean failed = false;

    private Transcript(Context context) {
        this.context = context.getApplicationContext();
        this.file = new DownloadsFile(this.context, "Gappa-transcript-", ".csv", "text/csv", HEADER);
    }

    public static synchronized void init(Context context) {
        if (instance == null) {
            instance = new Transcript(context);
        }
    }

    /** Records one finished translation (no-op when switched off or not initialised). */
    public static void record(final String from, final String to, final String engine, final long workMs,
                              final String original, final String translation, final String note) {
        final Transcript t = instance;
        if (t == null || !t.isEnabled()) return;
        final long now = System.currentTimeMillis();
        t.writer.execute(new Runnable() {
            @Override
            public void run() {
                if (t.failed) return;
                try {
                    String line = t.timeFormat.format(new Date(now)) + "," + from + "," + to + "," + engine + ","
                            + (workMs < 0 ? "" : Long.toString(workMs)) + "," + quote(original) + ","
                            + quote(translation) + "," + quote(note) + "\n";
                    t.file.append(line);
                } catch (Throwable e) {
                    t.failed = true;   // the transcript must never break the app
                    Log.e(TAG, "Transcript disabled", e);
                }
            }
        });
    }

    private boolean isEnabled() {
        try {
            return nie.translator.rtranslator.family.Privacy.keepHistory(context)   // mr57: each person's choice
                    && PreferenceManager.getDefaultSharedPreferences(context).getBoolean(PREF_SAVE_TRANSCRIPT, true);
        } catch (RuntimeException e) {
            return true;
        }
    }

    public static String quote(String text) {
        if (text == null) return "";
        return "\"" + text.replace("\"", "\"\"") + "\"";
    }
}

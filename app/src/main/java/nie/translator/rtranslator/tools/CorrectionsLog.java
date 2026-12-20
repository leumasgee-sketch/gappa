/*
 * RTranslator Marathi (mr19): corrections saved for the next retraining, by type.
 *
 *   recognition  - the recogniser wrote the wrong Marathi (or English) words  -> speech recognition
 *   translation  - the meaning in the other language was wrong                -> translator
 *   name         - a family name or place was wrong                           -> personal vocabulary
 *
 * Every correction goes to two places: a private file inside the app (files/corrections.csv, all
 * sessions, never leaves the phone by itself) and a per-session CSV in Downloads
 * (Gappa-corrections-<date>-<time>.csv) that can be copied to the build machine.
 * Columns: time, type, language, before, after, original, translation, how.
 *
 * Licensed under the Apache License, Version 2.0.
 */

package nie.translator.rtranslator.tools;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class CorrectionsLog {
    public static final String RECOGNITION = "recognition";
    public static final String TRANSLATION = "translation";
    public static final String NAME = "name";
    private static final String TAG = "CorrectionsLog";
    private static final String HEADER = "time,type,language,before,after,original,translation,how\n";
    private static CorrectionsLog instance;

    private final Context context;
    private final DownloadsFile downloads;
    private final ExecutorService writer = Executors.newSingleThreadExecutor();
    private final SimpleDateFormat timeFormat = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);

    private CorrectionsLog(Context context) {
        this.context = context.getApplicationContext();
        this.downloads = new DownloadsFile(this.context, "Gappa-corrections-", ".csv", "text/csv", HEADER);
    }

    public static synchronized CorrectionsLog get(Context context) {
        if (instance == null) instance = new CorrectionsLog(context);
        return instance;
    }

    /** Number of corrections saved in the private file (for the settings screen). */
    public int count() {
        File f = new File(context.getFilesDir(), "corrections.csv");
        if (!f.isFile()) return 0;
        int n = -1;   // header
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(new java.io.FileInputStream(f), StandardCharsets.UTF_8))) {
            while (r.readLine() != null) n++;
        } catch (Exception e) {
            return 0;
        }
        return Math.max(0, n);
    }

    /** mr114 (review C2): runs after every row already queued is written (the training cut-off is measured here). */
    public void afterQueued(Runnable r) {
        writer.execute(r);
    }

    public void log(final String type, final String language, final String before, final String after,
                    final String original, final String translation, final String how) {
        if (nie.translator.rtranslator.family.Practice.on() || nie.translator.rtranslator.family.Hide.on()) return;   // mr93: practice sessions teach nothing
        final long now = System.currentTimeMillis();
        writer.execute(new Runnable() {
            @Override
            public void run() {
                String line = timeFormat.format(new Date(now)) + "," + type + "," + language + "," + Transcript.quote(before) + ","
                        + Transcript.quote(after) + "," + Transcript.quote(original) + "," + Transcript.quote(translation) + ","
                        + Transcript.quote(how) + "\n";
                try {
                    File f = new File(context.getFilesDir(), "corrections.csv");
                    boolean first = !f.isFile();
                    try (OutputStream out = new FileOutputStream(f, true)) {
                        if (first) out.write(HEADER.getBytes(StandardCharsets.UTF_8));
                        out.write(line.getBytes(StandardCharsets.UTF_8));
                    }
                } catch (Throwable e) {
                    Log.e(TAG, "Private corrections file failed", e);
                }
                // mr42: no copy in Downloads any more; files/corrections.csv goes with every Send logs
                new Diagnostics.Row("correction").note(type).log();
            }
        });
    }
}

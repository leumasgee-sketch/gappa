/*
 * RTranslator Marathi (mr6): performance diagnostics.
 *
 * Writes one CSV file per app session to the phone's Downloads folder
 * (Downloads/Gappa-diagnostics-<date>-<time>.csv) so test results can be shared
 * without adb. It records timings, queue depth, engine, memory, battery level and temperature.
 * It never records recognised or translated text, only character counts.
 *
 * Licensed under the Apache License, Version 2.0.
 */

package nie.translator.rtranslator.tools;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.util.Log;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class Diagnostics {
    private static final String TAG = "Diagnostics";
    private static final String HEADER = "time,event,engine,audio_ms,queue_wait_ms,queue_waiting,work_ms,chars,lid_mr,lid_other,pss_mb,battery_pct,battery_temp_c,lid_ms,backlog_ms,note,version\n";   // mr17: version column
    private static Diagnostics instance;

    private final Context context;
    private final ExecutorService writer = Executors.newSingleThreadExecutor();
    private final SimpleDateFormat timeFormat = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US);
    private final DownloadsFile file;
    private boolean failed = false;

    private Diagnostics(Context context) {
        this.context = context.getApplicationContext();
        this.file = new DownloadsFile(this.context, "Gappa-diagnostics-", ".csv", "text/csv", HEADER);
        this.version = appVersion(this.context);
    }

    private final String version;

    /** mr17: the app's versionName (for example 2.1.5-mr.17), so every report can be tied to a build. */
    public static String appVersion(Context context) {
        try {
            String v = context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionName;
            return v != null ? v.replace(',', ';') : "";
        } catch (Throwable t) {
            return "";
        }
    }

    public static synchronized void init(Context context) {
        if (instance == null) {
            instance = new Diagnostics(context);
        }
    }

    /** Builder for one CSV row; unset fields stay empty. */
    public static final class Row {
        private final String event;
        private String engine = "";
        private long audioMs = -1, queueWaitMs = -1, workMs = -1, lidMs = -1, backlogMs = -1;
        private int queueWaiting = -1, chars = -1;
        private String lidMr = "", lidOther = "", note = "";

        public Row(String event) { this.event = event; }
        public Row engine(String v) { engine = v; return this; }
        public Row audioMs(long v) { audioMs = v; return this; }
        public Row queueWaitMs(long v) { queueWaitMs = v; return this; }
        public Row queueWaiting(int v) { queueWaiting = v; return this; }
        public Row workMs(long v) { workMs = v; return this; }
        public Row chars(int v) { chars = v; return this; }
        /** mr11: Whisper pre-ops + encoder + language check, i.e. what Marathi-only listening skips. */
        public Row lidMs(long v) { lidMs = v; return this; }
        /** mr11: how far behind live speech the queue is (age of the oldest waiting utterance). */
        public Row backlogMs(long v) { backlogMs = v; return this; }
        public Row lid(float mr, float other) { lidMr = String.format(Locale.US, "%.2f", mr); lidOther = String.format(Locale.US, "%.2f", other); return this; }
        public Row note(String v) { note = v.replace(',', ';').replace('\n', ' '); return this; }

        public void log() {
            Diagnostics d = instance;
            if (d != null) {
                d.write(this);
            }
        }

        /** mr13: writes on the calling thread, for the crash handler (the process is about to end). */
        public void logNow() {
            Diagnostics d = instance;
            if (d != null) {
                d.writeRow(this, System.currentTimeMillis());
            }
        }
    }

    private void write(final Row row) {
        final long now = System.currentTimeMillis();
        writer.execute(new Runnable() {
            @Override
            public void run() {
                writeRow(row, now);
            }
        });
    }

    private void writeRow(Row row, long now) {
        if (failed) return;
        try {
            String line;
            synchronized (timeFormat) {
                line = timeFormat.format(new Date(now)) + "," + row.event + "," + row.engine + ","
                        + num(row.audioMs) + "," + num(row.queueWaitMs) + "," + num(row.queueWaiting) + ","
                        + num(row.workMs) + "," + num(row.chars) + "," + row.lidMr + "," + row.lidOther + ","
                        + pssMb() + "," + battery() + "," + num(row.lidMs) + "," + num(row.backlogMs) + "," + row.note + "," + version + "\n";
            }
            append(line);
            // mr122: call rows (timings, languages, routes; never caption text) also go to logcat, so the replay test on
            // unrooted test tablets can read them with adb logcat -s GappaDiag
            if (row.event != null && row.event.startsWith("call")) Log.i("GappaDiag", line.trim());
        } catch (Throwable t) {
            failed = true;   // diagnostics must never break the app
            Log.e(TAG, "Diagnostics disabled", t);
        }
    }

    private static String num(long v) {
        return v < 0 ? "" : Long.toString(v);
    }

    private String pssMb() {
        return Long.toString(android.os.Debug.getPss() / 1024);
    }

    private String battery() {
        Intent status = context.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (status == null) return ",";
        int level = status.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = status.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
        int temp = status.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE);
        String pct = (level >= 0 && scale > 0) ? Integer.toString(level * 100 / scale) : "";
        String celsius = temp != Integer.MIN_VALUE ? String.format(Locale.US, "%.1f", temp / 10f) : "";
        return pct + "," + celsius;
    }

    private void append(String line) throws Exception {
        file.append(line);   // mr13: shared writer, opens and closes the file on every row
    }

}

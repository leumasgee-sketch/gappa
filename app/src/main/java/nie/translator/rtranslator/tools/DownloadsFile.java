/*
 * RTranslator Marathi (mr13): one append-only log file (diagnostics, transcript, chats, clips, crashes).
 *
 * Every append opens the file, writes and closes it, so whatever was written before a crash or a
 * low-memory kill is already on storage.
 *
 * mr42 (owner 2026-12-11): the files no longer go to the phone's Downloads folder. They live in the
 * app's private storage (files/logs/) until Send logs uploads them to the private logs repo, which then
 * deletes the sent files (rotate() first, so new lines go to a new file). The class keeps its old name.
 *
 * Licensed under the Apache License, Version 2.0.
 */

package nie.translator.rtranslator.tools;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Set;

public final class DownloadsFile {
    private static final Set<DownloadsFile> all = java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());

    private final Context context;
    private final String prefix;     // e.g. "Gappa-transcript-"
    private final String extension;  // e.g. ".csv"
    private final String header;     // written once at the top, may be empty
    private File file;

    public DownloadsFile(Context context, String prefix, String extension, String mimeType, String header) {
        this.context = context.getApplicationContext();
        this.prefix = prefix;
        this.extension = extension;
        this.header = header;
        synchronized (all) {
            all.add(this);
        }
    }

    /** The private folder all log files are written to. */
    public static File dir(Context context) {
        File d = new File(context.getFilesDir(), "logs");
        d.mkdirs();
        return d;
    }

    /** Appends text; the file is created (with the header) on the first call. Throws on failure. */
    public synchronized void append(String text) throws Exception {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        boolean first = false;
        if (file == null || !file.isFile()) {
            file = new File(dir(context), prefix + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date()) + extension);
            first = !file.isFile();
        }
        try (OutputStream out = new FileOutputStream(file, true)) {
            if (first && !header.isEmpty()) out.write(header.getBytes(StandardCharsets.UTF_8));
            out.write(bytes);
        }
    }

    /** Starts new files for everything written from now on (before sent files are deleted). */
    public static void rotateAll() {
        synchronized (all) {
            for (DownloadsFile f : all) {
                synchronized (f) {
                    f.file = null;
                }
            }
        }
    }
}

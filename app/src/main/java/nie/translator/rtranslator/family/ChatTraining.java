package nie.translator.rtranslator.family;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import nie.translator.rtranslator.tools.Diagnostics;
import nie.translator.rtranslator.tools.Transcript;

/**
 * mr114 (owner chose chat training; fixed from three reviews): training pairs from Gappa Chat messages YOU SEND, kept
 * apart from everything else so the chat answer can be changed on its own.
 * - Router builds the rows when it translates an outgoing message but never writes them.
 * - Chat.send stages them under the message id (memory only); they are written to files/chat_training.csv only when
 *   the relay has ACCEPTED that message (a cancelled, edited, failed or never-sent draft leaves nothing), once.
 * - Only with the chat yes (Privacy.shareChatTraining) at that moment; saying no deletes everything not yet uploaded.
 * - LogSender takes the file only if the chat yes still holds, and checks again just before uploading.
 * Messages other people send you are never here.
 */
public final class ChatTraining {
    public static final String FILE = "chat_training.csv";
    public static final String SENDING = "chat_training.sending.csv";
    private static final String HEADER = "time,type,language,before,after,original,translation,how\n";
    private static final Map<String, List<String[]>> STAGED = new ConcurrentHashMap<>();
    private static final Object LOCK = new Object();

    private ChatTraining() {
    }

    /** The question, in the phone's language. */
    public static String questionText(Context c) {
        return MyLanguage.pick(c, ChatTrainingText.EN, ChatTrainingText.MR);
    }

    /** A message was saved to go: remember its rows until the relay takes it (or forget them, see accepted()). */
    public static void stage(String cid, List<String[]> rows) {
        if (cid == null || rows == null || rows.isEmpty()) return;
        if (STAGED.size() > 200) STAGED.clear();   // never grows without end (unsent drafts across a long session)
        STAGED.put(cid, rows);
    }

    /** The relay accepted this message: its rows are saved now, if the chat yes holds. Once per message. */
    public static void accepted(Context c, String cid) {
        List<String[]> rows = cid == null ? null : STAGED.remove(cid);
        if (rows == null) return;
        Context app = c.getApplicationContext();
        if (!Privacy.shareChatTraining(app) || Practice.on()) return;
        String now = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
        StringBuilder b = new StringBuilder();
        for (String[] w : rows) b.append(line(now, w));
        synchronized (LOCK) {
            try {
                File f = new File(app.getFilesDir(), FILE);
                boolean first = !f.isFile();
                try (OutputStream out = new FileOutputStream(f, true)) {
                    if (first) out.write(HEADER.getBytes(StandardCharsets.UTF_8));
                    out.write(b.toString().getBytes(StandardCharsets.UTF_8));
                }
            } catch (Throwable e) {
                new Diagnostics.Row("chat_training").note("save failed: " + e.getClass().getSimpleName()).log();
                return;
            }
        }
        new Diagnostics.Row("chat_training").note("saved " + rows.size()).log();
    }

    static String line(String time, String[] w) {
        StringBuilder b = new StringBuilder(time);
        for (String x : w) b.append(',').append(Transcript.quote(x == null ? "" : x));
        return b.append('\n').toString();
    }

    /** The chat answer is no (or training/logs went off): everything not yet uploaded is deleted, staged rows too. */
    public static void purge(Context c) {
        STAGED.clear();
        synchronized (LOCK) {
            new File(c.getFilesDir(), FILE).delete();
            new File(c.getFilesDir(), SENDING).delete();
        }
        new Diagnostics.Row("chat_training").note("purged").log();
    }

    /**
     * For an upload: the rows to send (earlier unsent ones first), moved aside so rows saved meanwhile aren't lost when
     * the upload succeeds. null when there is nothing or the chat yes doesn't hold.
     */
    public static File takeForUpload(Context c) {
        if (!Privacy.shareChatTraining(c)) return null;
        synchronized (LOCK) {
            File f = new File(c.getFilesDir(), FILE), s = new File(c.getFilesDir(), SENDING);
            if (f.isFile()) {
                if (!s.isFile()) {
                    if (!f.renameTo(s)) return null;
                } else {
                    try {   // an earlier upload failed: add the new rows (without their header) to the waiting file
                        byte[] all = java.nio.file.Files.readAllBytes(f.toPath());
                        int nl = 0;
                        while (nl < all.length && all[nl] != '\n') nl++;
                        try (OutputStream out = new FileOutputStream(s, true)) {
                            if (nl + 1 < all.length) out.write(all, nl + 1, all.length - nl - 1);
                        }
                        f.delete();
                    } catch (Throwable e) {
                        return null;
                    }
                }
            }
            return s.isFile() ? s : null;
        }
    }

    /** The upload went through: those rows are gone from the phone. */
    public static void uploaded(Context c) {
        synchronized (LOCK) {
            new File(c.getFilesDir(), SENDING).delete();
        }
    }
}

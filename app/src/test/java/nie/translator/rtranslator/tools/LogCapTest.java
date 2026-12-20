package nie.translator.rtranslator.tools;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;

import org.junit.Test;

/** mr114 (review P9): old diagnostics logs are dropped; transcripts are never touched. */
public class LogCapTest {
    @Test
    public void dropsOldDiagnosticsOnly() throws Exception {
        File dir = Files.createTempDirectory("logs").toFile();
        long now = System.currentTimeMillis();
        File oldDiag = make(dir, "Gappa-diagnostics-20261101-000000.csv", now - 20L * 24 * 3600 * 1000);
        File newDiag = make(dir, "Gappa-diagnostics-20261218-000000.csv", now - 3600 * 1000);
        File oldTranscript = make(dir, "Gappa-transcript-20261101-000000.csv", now - 20L * 24 * 3600 * 1000);
        File[] kept = LogSender.capLogs(new File[]{oldDiag, newDiag, oldTranscript}, now);
        assertEquals(2, kept.length);
        assertFalse(oldDiag.exists());
        assertTrue(newDiag.exists());
        assertTrue(oldTranscript.exists());
    }

    private static File make(File dir, String name, long time) throws Exception {
        File f = new File(dir, name);
        try (FileOutputStream o = new FileOutputStream(f)) {
            o.write("x\n".getBytes());
        }
        f.setLastModified(time);
        return f;
    }
}

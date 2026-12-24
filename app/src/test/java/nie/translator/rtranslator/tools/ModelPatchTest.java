package nie.translator.rtranslator.tools;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** mr123: a small update replaces only its own files, and a bad one changes nothing. */
public class ModelPatchTest {
    private static final String DIR = "indic_mr600";
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();
    private File files, live;

    @Before
    public void phone() throws Exception {
        files = tmp.newFolder("files");
        live = new File(files, DIR);
        assertTrue(live.mkdirs());
        for (String f : ModelStore.find(DIR).files) put(new File(live, f), "old " + f);
        StringBuilder v = new StringBuilder();
        for (String f : ModelStore.find(DIR).files) v.append(f).append(' ').append(("old " + f).length()).append('\n');
        put(new File(live, ModelStore.VERIFIED_FILE), v.toString());
    }

    private static void put(File f, String s) throws Exception {
        Files.write(f.toPath(), s.getBytes(StandardCharsets.UTF_8));
    }

    private static String get(File f) throws Exception {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    private static String sha(String s) throws Exception {
        StringBuilder b = new StringBuilder();
        for (byte x : MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8))) b.append(String.format("%02x", x));
        return b.toString();
    }

    /** entries: name, text, name, text... */
    private File zip(String... entries) throws Exception {
        File z = tmp.newFile();
        try (ZipOutputStream o = new ZipOutputStream(new FileOutputStream(z))) {
            for (int i = 0; i < entries.length; i += 2) {
                o.putNextEntry(new ZipEntry(entries[i]));
                o.write(entries[i + 1].getBytes(StandardCharsets.UTF_8));
            }
        }
        return z;
    }

    private void refused(File z) throws Exception {
        try {
            ModelStore.importPatch(files, z, DIR, "p1");
            fail("should be refused");
        } catch (java.io.IOException expected) {
            for (String f : ModelStore.find(DIR).files) assertEquals("old " + f, get(new File(live, f)));
            assertEquals("", ModelStore.patchId(live));
            assertFalse(new File(files, DIR + ".patch").exists());
        }
    }

    @Test
    public void replacesOnlyItsFiles() throws Exception {
        String sums = sha("new joint") + "  rnnt_joint.onnx\n" + sha("new pred, longer than before") + "  rnnt_pred.onnx\n";
        ModelStore.importPatch(files, zip(DIR + "/rnnt_joint.onnx", "new joint", DIR + "/rnnt_pred.onnx", "new pred, longer than before", DIR + "/SHA256SUMS.txt", sums), DIR, "p1");
        assertEquals("new joint", get(new File(live, "rnnt_joint.onnx")));
        assertEquals("new pred, longer than before", get(new File(live, "rnnt_pred.onnx")));
        assertEquals("old encoder.int8.onnx", get(new File(live, "encoder.int8.onnx")));
        assertEquals("p1", ModelStore.patchId(live));
        assertTrue(get(new File(live, ModelStore.VERIFIED_FILE)).contains("rnnt_pred.onnx 28\n"));
        assertTrue(get(new File(live, ModelStore.VERIFIED_FILE)).contains("encoder.int8.onnx "));
        assertFalse(new File(files, DIR + ".patch").exists());
    }

    @Test
    public void damagedOrOddUpdatesChangeNothing() throws Exception {
        refused(zip(DIR + "/rnnt_joint.onnx", "damaged", DIR + "/SHA256SUMS.txt", sha("new joint") + "  rnnt_joint.onnx\n"));
        refused(zip(DIR + "/rnnt_joint.onnx", "new joint"));                                       // no list to check it with
        refused(zip(DIR + "/SHA256SUMS.txt", ""));                                                  // nothing in it
        refused(zip("../x/rnnt_joint.onnx", "new joint"));                                          // outside the folder
        refused(zip(DIR + "/other.bin", "x", DIR + "/SHA256SUMS.txt", sha("x") + "  other.bin\n"));   // not a model file
        refused(zip(DIR + "/rnnt_joint.onnx", "new joint", DIR + "/SHA256SUMS.txt",
                sha("new joint") + "  rnnt_joint.onnx\n" + sha("y") + "  rnnt_pred.onnx\n"));         // a listed file is missing
    }

    @Test
    public void finishesAfterTheAppStoppedHalfway() throws Exception {
        File stage = new File(files, DIR + ".patch");
        assertTrue(stage.mkdirs());
        put(new File(live, "rnnt_joint.onnx"), "new joint");   // this one had already moved
        put(new File(stage, "rnnt_pred.onnx"), "new pred");
        put(new File(stage, "READY"), "p1");
        ModelStore.finishPatch(files, DIR);
        assertEquals("new pred", get(new File(live, "rnnt_pred.onnx")));
        assertEquals("p1", ModelStore.patchId(live));
        assertTrue(get(new File(live, ModelStore.VERIFIED_FILE)).contains("rnnt_joint.onnx 9\n"));
        assertFalse(stage.exists());
    }
}

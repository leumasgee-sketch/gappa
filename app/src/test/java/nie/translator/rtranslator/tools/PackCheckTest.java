package nie.translator.rtranslator.tools;

import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;

import org.junit.Test;

/** Picked packs: every unpacked file must be listed in SHA256SUMS.txt and match it. */
public class PackCheckTest {
    private static final String A = "aaaa", B = "bbbb";

    private static File dirWithSums(String sums) throws Exception {
        File d = Files.createTempDirectory("pack").toFile();
        try (FileOutputStream o = new FileOutputStream(new File(d, "SHA256SUMS.txt"))) {
            o.write(sums.getBytes(StandardCharsets.UTF_8));
        }
        return d;
    }

    @Test
    public void listedFilesPass() throws Exception {
        File d = dirWithSums(A + "  model.onnx\n");
        Map<String, String> got = new HashMap<>();
        got.put("model.onnx", A);
        got.put("SHA256SUMS.txt", "x");
        got.put("LICENSE_Model.txt", "y");
        assertNull(ModelStore.check(d, "SHA256SUMS.txt", got, new String[]{"model.onnx"}));
    }

    @Test
    public void unlistedFileFails() throws Exception {
        File d = dirWithSums(A + "  model.onnx\n");
        Map<String, String> got = new HashMap<>();
        got.put("model.onnx", A);
        got.put("extra.bin", B);
        assertTrue(ModelStore.check(d, "SHA256SUMS.txt", got, new String[]{"model.onnx"}).contains("extra.bin"));
    }

    @Test
    public void wrongChecksumFails() throws Exception {
        File d = dirWithSums(A + "  model.onnx\n");
        Map<String, String> got = new HashMap<>();
        got.put("model.onnx", B);
        assertTrue(ModelStore.check(d, "SHA256SUMS.txt", got, new String[]{"model.onnx"}).contains("damaged"));
    }
}

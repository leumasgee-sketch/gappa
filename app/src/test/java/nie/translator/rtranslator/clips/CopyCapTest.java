package nie.translator.rtranslator.clips;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;

/** mr112 (review): audio shared into Gappa has a size limit. */
public class CopyCapTest {
    @Test
    public void copiesUpToTheLimitAndStopsOneByteOver() throws Exception {
        byte[] data = new byte[200_000];
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ClipStore.copy(new ByteArrayInputStream(data), out, 200_000);
        assertEquals(200_000, out.size());
        try {
            ClipStore.copy(new ByteArrayInputStream(data), new ByteArrayOutputStream(), 199_999);
            fail("should have stopped");
        } catch (ClipStore.TooBig expected) {
        }
        assertEquals(40L * 1024 * 1024, ClipStore.MAX_SHARED_BYTES);
    }
}

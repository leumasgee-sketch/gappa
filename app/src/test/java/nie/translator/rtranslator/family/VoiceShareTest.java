package nie.translator.rtranslator.family;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

/** mr126: which clips "Share my voice" keeps, and what is written beside them. */
public class VoiceShareTest {
    private static final float[] SECOND = new float[16000];

    @Test
    public void onlyTheOwnersLanguage() {
        assertTrue(VoiceShare.worth(SECOND, "नमस्कार", "mr", "mr"));
        assertTrue(VoiceShare.worth(SECOND, "hello", "en-US", "en"));
        assertFalse(VoiceShare.worth(SECOND, "नमस्कार", "mr", "en"));
        assertFalse(VoiceShare.worth(SECOND, "hello", "en", "mr"));
        assertFalse(VoiceShare.worth(SECOND, "hello", null, "en"));
    }

    @Test
    public void nothingShortOrEmpty() {
        assertFalse(VoiceShare.worth(new float[7999], "हो", "mr", "mr"));
        assertTrue(VoiceShare.worth(new float[8000], "हो", "mr", "mr"));
        assertFalse(VoiceShare.worth(null, "हो", "mr", "mr"));
        assertFalse(VoiceShare.worth(SECOND, "  ", "mr", "mr"));
        assertFalse(VoiceShare.worth(SECOND, null, "mr", "mr"));
    }

    @Test
    public void noteSaysWhichMic() throws Exception {
        JSONObject o = VoiceShare.note("mr", " नमस्कार ", VoiceShare.MESSAGE, 5L, 24000);
        assertEquals("message", o.getString("from"));
        assertEquals("नमस्कार", o.getString("heard"));
        assertEquals("", o.getString("clean"));
        assertEquals(1.5, o.getDouble("seconds"), 1e-9);
        assertFalse(o.has("checked"));   // Claude hasn't seen it
    }

    @Test
    public void claudesAnswer() throws Exception {
        for (String same : new String[]{"", null, " नमस्कार "}) {
            JSONObject o = VoiceShare.note("mr", "नमस्कार", VoiceShare.TRANSLATE, 5L, 16000);
            VoiceShare.claudeSaid(o, "नमस्कार", same);
            assertTrue(o.getBoolean("checked"));
            assertEquals("", o.getString("clean"));
        }
        JSONObject o = VoiceShare.note("mr", "नमसकार", VoiceShare.TRANSLATE, 5L, 16000);
        VoiceShare.claudeSaid(o, "नमसकार", "नमस्कार");
        assertEquals("नमस्कार", o.getString("clean"));
        assertFalse(o.has("checked"));
    }
}

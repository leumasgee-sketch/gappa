package nie.translator.rtranslator.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** mr131: how the call screen is shared between the picture and the words, and what the running transcript shows. */
public class CallSplitTest {
    private static final int W = 1080, H = 2400, MIN_P = 360, MIN_T = 900;

    @Test
    public void neverDragged() {
        // a sideways picture upright: just as tall as the whole picture is, so no bars
        assertEquals(1080 * 3 / 4, CallSplit.picture(false, W, H, -1, 4 / 3f, MIN_P, MIN_T));
        // an upright picture would take the whole screen: it stops where the words need their part
        assertEquals(Math.round(CallSplit.AUTO_UP * H), CallSplit.picture(false, W, H, -1, 9 / 16f, MIN_P, MIN_T));
        // phone sideways: width
        assertEquals(810, CallSplit.picture(true, H, W, -1, 3 / 4f, MIN_P, MIN_T));
    }

    @Test
    public void draggedStaysWithinSensibleSizes() {
        assertEquals(1200, CallSplit.picture(false, W, H, 0.5f, 0.75f, MIN_P, MIN_T));
        assertEquals(MIN_P, CallSplit.picture(false, W, H, 0f, 0.75f, MIN_P, MIN_T));
        assertEquals(H - MIN_T, CallSplit.picture(false, W, H, 1f, 0.75f, MIN_P, MIN_T));
        assertEquals(H - MIN_T, CallSplit.picture(true, H, W, 1f, 0.75f, MIN_P, MIN_T));
    }

    @Test
    public void tooSmallForBoth() {
        assertEquals("the words win", 100, CallSplit.picture(false, 400, 1000, 0.8f, 0.75f, 360, 900));
        assertEquals(0, CallSplit.picture(false, 400, 800, 0.8f, 0.75f, 360, 900));
        assertEquals(0, CallSplit.picture(false, 0, 0, -1, 0.75f, 360, 900));
        assertTrue(CallSplit.picture(false, W, H, -1, 0f, MIN_P, MIN_T) > 0);   // no frame yet
    }

    private static CallSession.Line line(boolean mine, boolean marathi, String said, String translated) {
        CallSession.Line l = new CallSession.Line("x", mine, marathi);
        l.said = said;
        l.translated = translated;
        l.saidAt = 1000;
        return l;
    }

    @Test
    public void transcriptWords() {
        long soon = 1500, late = 10 * 60_000;
        assertEquals("hello", CallWords.words(line(false, true, "नमस्कार", "hello"), false, soon, false));
        assertEquals("never the other language while it's being translated", "…", CallWords.words(line(false, true, "नमस्कार", ""), false, soon, false));
        assertNull("no translation came", CallWords.words(line(false, true, "नमस्कार", ""), false, late, false));
        assertEquals("said in my language", "hello", CallWords.words(line(false, false, "hello", ""), false, soon, false));
    }
}

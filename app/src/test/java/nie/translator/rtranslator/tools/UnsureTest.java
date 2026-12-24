package nie.translator.rtranslator.tools;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** mr123: which heard words get an underline. */
public class UnsureTest {
    @Test
    public void punctuationDoesNotMoveTheMarks() {
        Unsure.heard("एक दोन तीन", new float[]{.9f, .3f, .8f});
        assertArrayEquals(new boolean[]{false, true, false}, Unsure.flags("एक, दोन तीन?"));
        assertEquals(1, Unsure.count("एक दोन तीन."));
    }

    @Test
    public void sureLinesAndOtherLinesHaveNone() {
        Unsure.heard("चार पाच", new float[]{.9f, .5f});
        assertNull(Unsure.flags("चार पाच"));
        assertNull(Unsure.flags("never heard"));
        assertNull(Unsure.flags(null));
        Unsure.heard("सहा सात", new float[]{.1f});   // counts differ: no marks rather than wrong ones
        assertNull(Unsure.flags("सहा सात"));
    }

    @Test
    public void heardAgainClearly() {
        Unsure.heard("आठ नऊ", new float[]{.2f, .9f});
        Unsure.heard("आठ नऊ", new float[]{.9f, .9f});
        assertNull(Unsure.flags("आठ नऊ"));
    }

    @Test
    public void marksFollowAChange() {
        Unsure.heard("क ख ग", new float[]{.9f, .2f, .3f});
        Unsure.changed("क ख ग", "क घ ग", false);          // a known mishearing: the fixed word is trusted
        assertArrayEquals(new boolean[]{false, false, true}, Unsure.flags("क घ ग"));
        Unsure.changed("क घ ग", "क च छ", true);           // the app's guess: its new words are marked
        assertArrayEquals(new boolean[]{false, true, true}, Unsure.flags("क च छ"));
    }

    @Test
    public void editingAWordClearsIt() {
        assertTrue(Unsure.touches(4, 8, 6, 0));
        assertTrue(Unsure.touches(4, 8, 7, 1));
        assertTrue(Unsure.touches(4, 8, 0, 20));
        assertFalse(Unsure.touches(4, 8, 8, 0));
        assertFalse(Unsure.touches(4, 8, 8, 3));
        assertFalse(Unsure.touches(4, 8, 0, 4));
    }
}

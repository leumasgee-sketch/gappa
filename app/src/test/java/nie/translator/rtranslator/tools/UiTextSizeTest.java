package nie.translator.rtranslator.tools;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** mr112 (F8): the Text size setting multiplies Android's own font size, and the two together stop at 2x. */
public class UiTextSizeTest {
    @Test
    public void sizesMultiplyAndStopAtTwo() {
        assertEquals(1f, Ui.combined(1f, "normal"), 0.001f);
        assertEquals(1.25f, Ui.combined(1f, "large"), 0.001f);
        assertEquals(1.5f, Ui.combined(1f, "xlarge"), 0.001f);
        assertEquals(1.95f, Ui.combined(1.3f, "xlarge"), 0.001f);
        assertEquals(2f, Ui.combined(2f, "xlarge"), 0.001f);     // Android's largest + Extra large
        assertEquals(2f, Ui.combined(1.8f, "large"), 0.001f);
        assertEquals(2f, Ui.combined(2f, "normal"), 0.001f);
        assertEquals(1f, Ui.combined(0f, "normal"), 0.001f);     // a broken system value counts as 1
        assertEquals(1f, Ui.combined(1f, "nonsense"), 0.001f);
        assertEquals(0.85f, Ui.combined(0.85f, "normal"), 0.001f);   // someone who chose small text keeps it
    }

    @Test
    public void clockReadsMinutesAndSeconds() {
        assertEquals("0:00", Ui.clock(0));
        assertEquals("0:07", Ui.clock(7_400));
        assertEquals("1:05", Ui.clock(65_000));
        assertEquals("12:00", Ui.clock(720_000));
    }
}

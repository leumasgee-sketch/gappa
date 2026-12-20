package nie.translator.rtranslator.clips;

import static org.junit.Assert.*;
import org.junit.Test;

/** mr113 (review H3): the decoder never holds more than MAX_MONO_SAMPLES, whatever the clip says about itself. */
public class ClipDecoderLimitTest {
    @Test
    public void voiceNoteRateGetsTheFullTenMinutes() {
        assertEquals(600 * 16000, ClipDecoder.capFor(16000));
    }

    @Test
    public void highRatesAreCappedBySamples() {
        assertEquals(ClipDecoder.MAX_MONO_SAMPLES, ClipDecoder.capFor(48000));
        assertEquals(ClipDecoder.MAX_MONO_SAMPLES, ClipDecoder.capFor(44100));
        assertTrue(ClipDecoder.capFor(48000) / 48000 >= 240);   // still four minutes
        assertTrue((long) ClipDecoder.MAX_MONO_SAMPLES * 4 <= 64L * 1024 * 1024);
    }

    @Test
    public void bufferNeverGrowsPastTheCap() {
        float[] a = new float[1000];
        a = ClipDecoder.ensure(a, 1200, 1300);
        assertEquals(1300, a.length);                      // +50 % would be 1500: held at the cap
        a = new float[1000];
        assertEquals(1500, ClipDecoder.ensure(a, 1001, 10000).length);
        assertSame(a, ClipDecoder.ensure(a, 900, 10000));
    }

    @Test
    public void oddRateIsSafe() {
        assertTrue(ClipDecoder.capFor(0) > 0);
    }
}

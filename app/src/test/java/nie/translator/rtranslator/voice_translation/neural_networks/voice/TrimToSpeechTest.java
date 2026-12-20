package nie.translator.rtranslator.voice_translation.neural_networks.voice;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.Random;

import org.junit.Test;

/** mr98: the Marathi recogniser gets only the speech, with 50 ms either side. */
public class TrimToSpeechTest {
    private static float[] clip(double quietBefore, double word, double quietAfter) {
        Random r = new Random(1);
        int a = (int) (quietBefore * 16000), b = (int) (word * 16000), c = (int) (quietAfter * 16000);
        float[] x = new float[a + b + c];
        for (int i = 0; i < x.length; i++) x[i] = (float) (r.nextGaussian() * 0.002);
        for (int i = 0; i < b; i++) x[a + i] += (float) (0.3 * Math.sin(2 * Math.PI * 220 * i / 16000.0));
        return x;
    }

    @Test
    public void shortWordInLongPressIsCut() {
        float[] x = clip(0.8, 0.4, 0.9);
        float[] t = IndicConformerRecognizer.trimToSpeech(x);
        // 0.4 s of speech + about 50 ms on each side (rounded to 20 ms frames)
        assertTrue("trimmed " + t.length, t.length >= 6400 && t.length <= 6400 + 2 * 800 + 640);
    }

    @Test
    public void alreadyTightIsUnchanged() {
        float[] x = clip(0.0, 1.0, 0.0);
        assertSame(x, IndicConformerRecognizer.trimToSpeech(x));
    }

    @Test
    public void tinyClipIsUnchanged() {
        float[] x = new float[1000];
        assertEquals(1000, IndicConformerRecognizer.trimToSpeech(x).length);
    }
}

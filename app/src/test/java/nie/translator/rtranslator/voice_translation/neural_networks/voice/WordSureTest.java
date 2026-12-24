package nie.translator.rtranslator.voice_translation.neural_networks.voice;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

/** mr123: a word is as sure as its least sure piece. */
public class WordSureTest {
    @Test
    public void perWord() {
        assertArrayEquals(new float[]{.4f, .9f}, IndicConformerRecognizer.wordSure(Arrays.asList("▁सम", "ज", "▁का"), Arrays.asList(.8f, .4f, .9f)), 0);
        // a word start on its own belongs to the word after it; two in a row make no empty word
        assertArrayEquals(new float[]{.7f, .3f}, IndicConformerRecognizer.wordSure(Arrays.asList("▁हो", "▁", "▁", "ना"), Arrays.asList(.7f, .2f, .6f, .3f)), 0);
        assertArrayEquals(new float[]{.5f}, IndicConformerRecognizer.wordSure(Arrays.asList("हो"), Arrays.asList(.5f)), 0);
        assertEquals(0, IndicConformerRecognizer.wordSure(Collections.<String>emptyList(), Collections.<Float>emptyList()).length);
    }
}

package nie.translator.rtranslator.culture;

import static org.junit.Assert.*;

import java.io.FileInputStream;
import java.util.List;

import org.junit.BeforeClass;
import org.junit.Test;

/**
 * mr30: rule tests that CI runs before publishing an APK (review item: "require regression tests").
 * Plain Java, no models: the text rules around the translator. Only made-up sentences here, never family text.
 */
public class RulesTest {
    private static Annotator annotator;

    @BeforeClass
    public static void load() throws Exception {
        CultureDictionary d = new CultureDictionary();
        d.load(new FileInputStream("src/main/assets/culture/dictionary.tsv"), "dictionary.tsv");
        d.loadCommonWords(new FileInputStream("src/main/assets/culture/common_mr.txt"));
        d.loadCommonEnglish(new FileInputStream("src/main/assets/culture/common_en.txt"));
        annotator = new Annotator(d);
    }

    private static String mr(String s) {
        return annotator.prepareSource(s, true, Annotator.QUESTION_AUTO).text;
    }

    private static String en(String s) {
        return annotator.prepareSource(s, false, Annotator.QUESTION_AUTO).text;
    }

    @Test
    public void whatsAppDatedLines() {
        List<WhatsAppText.Message> m = WhatsAppText.parse("[12/10, 9:26 AM] Ram: नमस्कार\n[12/10, 9:27 AM] Sam: Hello there");
        assertEquals(2, m.size());
        assertEquals("Ram", m.get(0).sender);
        assertEquals("Hello there", m.get(1).text);
    }

    @Test
    public void whatsAppNameLines() {
        List<WhatsAppText.Message> m = WhatsAppText.parse("Ram: नमस्कार\nSam: Hello\nRam: कसे आहात?");
        assertEquals(3, m.size());
        assertEquals("Sam", m.get(1).sender);
        // joined by the copy: split again at known names
        m = WhatsAppText.parse("Ram: ठीक आहे Ram: उद्या भेटू\nSam: OK\nRam: बरं");
        assertEquals(4, m.size());
        // ordinary text with one "Note:" is not a chat
        assertTrue(WhatsAppText.parse("Note: this is fine\nNote: again").isEmpty());
        assertTrue(WhatsAppText.parse("Hello there. Ram: hi").isEmpty());
    }

    @Test
    public void linksAreNotTranslated() {
        Annotator.Prepared p = new Annotator.Prepared();
        assertEquals("Video call. see this", Annotator.takeUrls("Video call. https://photos.app.goo.gl/abc123 see this", p));
        assertEquals(1, p.urls.size());
        String out = annotator.finishTarget("व्हिडिओ कॉल. हे बघा", true, Annotator.QUESTION_AUTO, p);
        assertTrue(out.endsWith("https://photos.app.goo.gl/abc123"));
        Annotator.Prepared q = new Annotator.Prepared();
        assertEquals("https://x.y/z", Annotator.takeUrls("https://x.y/z", q));   // a bare link stays as it is
    }

    @Test
    public void marathiSpellingSlips() {
        assertTrue(mr("तुमचं घर सर्वांपेशा मोठं आहे").contains("पेक्षा"));
        assertTrue(mr("त्यांचं उपन्न कमी आहे").contains("उत्पन्न"));
        assertTrue(mr("मी सुध्या येणार आहे").contains("सुद्धा"));
    }

    @Test
    public void marathiColloquialRewrites() {
        assertTrue(mr("मगाशी मी फोन केला होता").contains("थोड्या वेळापूर्वी"));
        assertTrue(mr("एरवी आम्ही लवकर झोपतो").contains("सहसा"));
        assertTrue(mr("हो तुम्ही महेश हाशाची बोला").contains("महेशशी"));   // mr39
    }

    @Test
    public void englishFillersDropped() {
        assertFalse(en("um I will uh call you tomorrow").matches("(?i).*\\b(um|uh)\\b.*"));
    }

    @Test
    public void exclusiveWe() {
        assertEquals("आम्ही मॉलमध्ये गेलो.", Annotator.exclusiveWe("We went to the mall.", "आपण मॉलमध्ये गेलो."));
        assertEquals("आपण वाटून खाऊया.", Annotator.exclusiveWe("Let's share.", "आपण वाटून खाऊया."));
        assertEquals("आपण कधी येणार?", Annotator.exclusiveWe("When will you come?", "आपण कधी येणार?"));
    }

    @Test
    public void clockTimesJoined() {
        assertEquals("It's 8:08 a.m. here now.", Annotator.tidyEnglish("It's 8: 08 a.m. here now."));
    }

    @Test
    public void questionMarkKept() {
        assertTrue(Annotator.applyQuestionMode("तुम्ही जेवलात का", "question").endsWith("?"));
    }
}

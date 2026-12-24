package nie.translator.rtranslator.culture;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.BeforeClass;
import org.junit.Test;

import java.io.BufferedReader;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/** mr123: a common phrase said nearly right. Same results as the Python version the settings were tested with. */
public class PhraseFixTest {
    private static PhraseFix fix;

    @BeforeClass
    public static void load() throws Exception {
        try (InputStream in = new FileInputStream("src/main/assets/" + PhraseFix.ASSET)) {
            fix = new PhraseFix(in);
        }
    }

    @Test
    public void sameAsThePythonVersion() throws Exception {
        int fixed = 0, lines = 0;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(PhraseFixTest.class.getResourceAsStream("/phrase_fix.tsv"), StandardCharsets.UTF_8))) {
            String l;
            while ((l = r.readLine()) != null) {
                String[] p = l.split("\t");
                String got = fix.phraseFor(p[0]);
                assertEquals(p[0], p[1], got == null ? p[0] : got);
                lines++;
                if (got != null) fixed++;
            }
        }
        assertEquals(60, lines);
        assertEquals(22, fixed);
    }

    @Test
    public void theUnderstoodExample() {
        assertEquals("मला समजलं नाही", fix.phraseFor("मला समाजला नाही."));
    }

    @Test
    public void usualLinesStay() {
        for (String s : new String[]{"मला समजलं नाही", "आज कुठे जायचं?", "गाडी आली", "आता तुम्ही काय करत आहात?", "", "...",
                "हा खूप मोठा प्रश्न आहे आणि त्याचं उत्तर मला माहीत नाही"}) assertNull(s, fix.phraseFor(s));
    }

    @Test
    public void keepsTheEndMark() {
        String out = fix.fix("मला समाजला नाही");
        assertEquals("मला समजलं नाही", String.join(" ", PhraseFix.words(out)));
        assertEquals("गाडी आली.", fix.fix("गाडी आली."));
    }
}

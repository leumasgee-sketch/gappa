package nie.translator.rtranslator.cloud;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** mr112: the fixed list of messages that skip Claude, and the "Ask Claude to check" answer. */
public class Mr112Test {
    @Test
    public void trivialIsByWordNotByLength() {
        assertEquals("ठीक आहे", Trivial.fixed("OK", false));
        assertEquals("ठीक आहे", Trivial.fixed(" okay. ", false));
        assertEquals("धन्यवाद", Trivial.fixed("Thank  you!", false));
        assertEquals("Yes", Trivial.fixed("हो", true));
        assertEquals("OK", Trivial.fixed("ठीक आहे.", true));
        assertEquals("👍", Trivial.fixed("👍", true));
        assertEquals("🙏🙏", Trivial.fixed("🙏🙏", false));
        // short but they matter: these still go to Claude
        for (String s : new String[]{"no", "No.", "ok?", "10", "5 pm", "yes but late", "?", "...", ""}) assertNull(s, Trivial.fixed(s, false));
        for (String s : new String[]{"नाही", "हो?", "१०", "हो पण उशीर", "10 वाजता"}) assertNull(s, Trivial.fixed(s, true));
        assertNull(Trivial.fixed("हो", false));    // wrong direction: not in the English list
        assertNull(Trivial.fixed(null, true));
    }

    @Test
    public void sendCheckAnswerIsStrict() {
        SendCheck.Answer a = SendCheck.parse("{\"says\":\"I will come at 5\",\"same_meaning\":true,\"why\":\"ignored\"}");
        assertNotNull(a);
        assertTrue(a.same);
        assertEquals("I will come at 5", a.says);
        assertEquals("", a.why);
        a = SendCheck.parse("Here you go: {\"says\":\"I will not come\",\"same_meaning\":false,\"why\":\"the not was added\"} ");
        assertNotNull(a);
        assertFalse(a.same);
        assertEquals("the not was added", a.why);
        assertNull(SendCheck.parse("It means the same."));
        assertNull(SendCheck.parse("{\"says\":\"\",\"same_meaning\":true}"));
        assertNull(SendCheck.parse("{\"says\":\"x\",\"same_meaning\":\"true\"}"));
        assertNull(SendCheck.parse("{\"says\":\"x\"}"));
        assertNull(SendCheck.parse(null));
    }

    @Test
    public void sendCheckPromptNamesBothLanguages() {
        String p = SendCheck.prompt("See you\ntomorrow", "उद्या भेटू", false, false);
        assertTrue(p.contains("wrote it in English"));
        assertTrue(p.contains("translation in Marathi"));
        assertTrue(p.contains("See you / tomorrow"));
        assertTrue(p.contains("in plain English"));
    }
}

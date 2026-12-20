package nie.translator.rtranslator.cloud;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/** mr91: offline lines re-checked by Claude in one batch when the network returns. */
public class RecheckTest {
    private static Recheck.Item item(long time, String source, boolean mr) {
        Recheck.Item i = new Recheck.Item();
        i.time = time;
        i.mid = "";
        i.source = source;
        i.offline = "off " + source;
        i.marathiSource = mr;
        i.sender = "Aai";
        i.chat = "Aai";
        return i;
    }

    @Test
    public void parsesOnlyWellFormedAnswers() {
        String a = "```json\n{\"items\":[{\"n\":1,\"translation\":\"Don't come tomorrow\",\"same_meaning\":false,\"why\":\"missed the not\"},"
                + "{\"n\":2,\"translation\":\"I'm at the market\",\"same_meaning\":true,\"why\":\"ignored\"},"
                + "{\"n\":2,\"translation\":\"dup\",\"same_meaning\":false},"
                + "{\"translation\":\"no number\",\"same_meaning\":true},"
                + "{\"n\":3,\"translation\":\"string verdict\",\"same_meaning\":\"true\"},"
                + "{\"n\":3,\"translation\":\"\",\"same_meaning\":true},"
                + "{\"n\":4,\"translation\":\"no verdict\"},"
                + "{\"n\":9,\"translation\":\"out of range\",\"same_meaning\":true}]}\n```";
        List<Recheck.Answer> r = Recheck.parse(a, 4);
        assertEquals(2, r.size());
        assertEquals(1, r.get(0).n);
        assertFalse(r.get(0).same);
        assertEquals("missed the not", r.get(0).why);
        assertTrue(r.get(1).same);
        assertEquals("", r.get(1).why);
        assertTrue(Recheck.parse("Sorry, I can't", 3).isEmpty());
        assertTrue(Recheck.parse(null, 3).isEmpty());
    }

    @Test
    public void queueDropsOldAndRepeatsAndKeepsNewest() {
        long now = 100L * 24 * 3600 * 1000;
        List<Recheck.Item> q = new ArrayList<>();
        q.add(item(now - Recheck.KEEP_MS - 1, "old", true));
        q.add(item(now - 1000, "same", true));
        q = Recheck.withAdded(q, item(now, "same", true), now);
        assertEquals(1, q.size());
        assertEquals(now, q.get(0).time);
        q = Recheck.withAdded(q, item(now, "same", false), now);   // other direction is another line
        assertEquals(2, q.size());
        for (int k = 0; k < 150; k++) q = Recheck.withAdded(q, item(now, "line " + k, true), now);
        assertEquals(Recheck.MAX_QUEUE, q.size());
        assertEquals("line 149", q.get(q.size() - 1).source);
    }

    @Test
    public void sameMessageIsByIdNotText() {
        long now = 100L * 24 * 3600 * 1000;
        Recheck.Item a = item(now, "Yes, tomorrow", false), b = item(now, "Yes, tomorrow", false);
        a.mid = "m1";
        b.mid = "m2";
        List<Recheck.Item> q = Recheck.withAdded(new ArrayList<>(), a, now);
        q = Recheck.withAdded(q, b, now);
        assertEquals(2, q.size());   // two chats, same words: both kept
        Recheck.Item a2 = item(now, "Yes, tomorrow", false);
        a2.mid = "m1";
        assertEquals(2, Recheck.withAdded(q, a2, now).size());
        assertTrue(Recheck.same(a, a2));
        assertFalse(Recheck.same(a, b));
    }

    @Test
    public void promptNumbersLinesWithBothTranslations() {
        List<Recheck.Item> b = new ArrayList<>();
        b.add(item(1, "उद्या येऊ नका", true));
        b.add(item(2, "Tell Ravi\nto bring the papers", false));
        String p = Recheck.prompt(b, false);
        assertTrue(p.contains("1. Direction: mr-en"));
        assertTrue(p.contains("Message: उद्या येऊ नका"));
        assertTrue(p.contains("Offline translation: off उद्या येऊ नका"));
        assertTrue(p.contains("2. Direction: en-mr"));
        assertTrue(p.contains("Message: Tell Ravi / to bring the papers"));
        assertTrue(p.contains("a few words in English"));
        assertTrue(Recheck.prompt(b, true).contains("a few words in Marathi"));
    }
}

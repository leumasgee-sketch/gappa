package nie.translator.rtranslator.cloud;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** mr43: which lines count as hard (go to Claude when Claude mode is on). */
public class RouterTest {
    @Test
    public void easyLinesStayOffline() {
        assertEquals("", Router.hardReason("मी ठीक आहे", "I am fine", 62, 12, 30));
        assertEquals("", Router.hardReason("ok", "ठीक आहे", -1, 12, 30));   // too short for a round trip
    }

    @Test
    public void longOrDoubtfulLinesGoToClaude() {
        assertTrue(Router.hardReason("one two three four five six seven eight nine ten eleven twelve thirteen", "x", -1, 12, 30).startsWith("long"));
        assertTrue(Router.hardReason("तुम्ही कसे पोहोचलात घरी", "How did you reach", 18, 12, 30).startsWith("round trip"));
        assertEquals("no offline translation", Router.hardReason("काहीतरी", "", -1, 12, 30));
    }

    @Test
    public void shortIncomingMarathiMessagesGoToClaude() {   // mr92: "10 वाजता" came out offline as "Wasant 10 spring"
        String easy = Router.hardReason("10 वाजता", "Wasant 10 spring", -1, 2, 50);
        assertEquals("", easy);
        assertTrue(Router.alwaysClaude(true, easy));
        assertTrue(!Router.alwaysClaude(false, easy));   // main screen and English messages keep the word rule
        assertTrue(!Router.alwaysClaude(true, "long (5 words)"));   // already going to Claude for its own reason
    }
}

package nie.translator.rtranslator.tools;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** mr105: WhatsApp chat history holds both sides, grouped by chat (not by sender), in time order. */
public class WhatsAppHistoryTest {
    private static History.Item item(long min, String how, String chat, String source, String translation) {
        History.Item i = new History.Item();
        i.time = min * 60_000L;
        i.how = how;
        i.chat = chat;
        i.source = source;
        i.translation = translation;
        return i;
    }

    @Test
    public void groupLinesStayInTheGroup() {
        History.Item a = item(1, "WhatsApp from Asha · Claude", "Family", "नमस्कार", "Hello");
        assertEquals("Family", a.thread());
        assertEquals("Asha", TranscriptActivity.speaker(a));
        assertFalse(a.mine());
        History.Item old = item(1, "WhatsApp from Asha · Claude", "", "x", "y");   // before mr105: by sender
        assertEquals("Asha", old.thread());
    }

    @Test
    public void bothSidesOneChatInTimeOrder() {
        List<History.Item> l = new ArrayList<>();
        l.add(item(1, "WhatsApp from Maya · Claude", "Maya", "कसा आहेस?", "How are you?"));
        l.add(item(5, "WhatsApp reply to maya · sent", "maya", "Good, you?", "छान, तू?"));
        l.add(item(3, "WhatsApp mine in Maya", "Maya", "Just woke up", ""));
        Map<String, List<History.Item>> m = TranscriptActivity.byChat(l);
        assertEquals(1, m.size());
        List<History.Item> c = TranscriptActivity.inOrder(m.values().iterator().next());
        assertEquals("How are you?", TranscriptActivity.readable(c.get(0)));
        assertEquals("Just woke up", TranscriptActivity.readable(c.get(1)));
        assertEquals("Good, you?", TranscriptActivity.readable(c.get(2)));
        assertTrue(c.get(1).mine());
        assertTrue(c.get(2).mine());
    }

    @Test
    public void ownLineNotAddedTwice() {
        List<History.Item> l = new ArrayList<>();
        l.add(item(5, "WhatsApp reply to Maya · sent", "Maya", "Good, you?", "छान, तू?"));
        assertTrue(History.alreadyHas(l, "Maya", "छान, तू?"));   // the Marathi WhatsApp shows as mine
        assertTrue(History.alreadyHas(l, "maya", "Good, you?"));
        assertFalse(History.alreadyHas(l, "Maya", "See you"));
        assertFalse(History.alreadyHas(l, "Asha", "छान, तू?"));
    }
}

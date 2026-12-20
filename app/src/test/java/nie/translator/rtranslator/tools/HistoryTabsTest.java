package nie.translator.rtranslator.tools;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** History tabs: tab and chat from "how", sessions split on 10 minutes of quiet, chats newest first. */
public class HistoryTabsTest {
    private static History.Item item(long min, String how) {
        History.Item i = new History.Item();
        i.time = min * 60_000L;
        i.how = how;
        return i;
    }

    @Test
    public void tabsAndThreads() {
        assertEquals("whatsapp", item(0, "WhatsApp from Aai · Claude").tab());
        assertEquals("Aai", item(0, "WhatsApp from Aai · Claude").thread());
        assertEquals("Family group", item(0, "WhatsApp reply to Family group · sent").thread());
        assertEquals("conversation", item(0, "Quick translate · offline").tab());
        assertEquals("conversation", item(0, "Main screen · offline").tab());
        assertEquals("", item(0, "Main screen · offline").thread());
    }

    @Test
    public void sessionsSplitOnGap() {
        List<History.Item> l = new ArrayList<>();
        l.add(item(0, "Main screen"));
        l.add(item(5, "Main screen"));
        l.add(item(14, "Main screen"));
        l.add(item(30, "Main screen"));
        List<List<History.Item>> s = TranscriptActivity.sessions(l);
        assertEquals(2, s.size());
        assertEquals(3, s.get(0).size());
        assertEquals(1, s.get(1).size());
    }

    @Test
    public void chatsNewestFirst() {
        List<History.Item> l = new ArrayList<>();
        l.add(item(0, "WhatsApp from A · offline"));
        l.add(item(1, "WhatsApp from B · offline"));
        l.add(item(2, "WhatsApp from A · Claude"));
        Map<String, List<History.Item>> m = TranscriptActivity.byChat(l);
        assertEquals("A", m.keySet().iterator().next());
        assertEquals(2, m.get("A").size());
        assertEquals(0L, m.get("A").get(0).time);
    }
}

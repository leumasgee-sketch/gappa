package nie.translator.rtranslator.chat;

import static org.junit.Assert.*;

import org.json.JSONObject;
import org.junit.Test;

import java.util.Arrays;
import java.util.List;

/** mr100 Gappa Chat: ticks, message ids, chat list parsing and which text a reader sees. */
public class ChatLogicTest {
    private static final List<String> DM = Arrays.asList("malex", "mmira");
    private static final List<String> GROUP = Arrays.asList("malex", "mmira", "msan");

    @Test
    public void receiptsBehindUntilEveryoneRead() throws Exception {
        java.util.List<String> dm = java.util.Arrays.asList("malex", "msan");
        assertTrue(Chat.receiptsBehind(5, "malex", dm, new org.json.JSONObject()));
        assertTrue(Chat.receiptsBehind(5, "malex", dm, new org.json.JSONObject("{\"msan\":{\"d\":5,\"r\":4}}")));
        assertFalse(Chat.receiptsBehind(5, "malex", dm, new org.json.JSONObject("{\"msan\":{\"d\":5,\"r\":5}}")));
        assertFalse(Chat.receiptsBehind(0, "malex", dm, new org.json.JSONObject()));
        assertFalse(Chat.receiptsBehind(5, "malex", null, new org.json.JSONObject()));
    }

    @Test
    public void ticks() throws Exception {
        JSONObject none = new JSONObject();
        assertEquals(0, Chat.ticks(0, "malex", DM, none));   // not on the relay yet
        assertEquals(1, Chat.ticks(5, "malex", DM, none));   // sent
        JSONObject got = new JSONObject("{\"mmira\":{\"d\":5,\"r\":4}}");
        assertEquals(2, Chat.ticks(5, "malex", DM, got));    // delivered, not read
        assertEquals(3, Chat.ticks(4, "malex", DM, got));    // read
        // a group: delivered only when EVERY other member has it
        JSONObject half = new JSONObject("{\"mmira\":{\"d\":5,\"r\":5},\"msan\":{\"d\":3,\"r\":3}}");
        assertEquals(1, Chat.ticks(5, "malex", GROUP, half));
        JSONObject all = new JSONObject("{\"mmira\":{\"d\":5,\"r\":5},\"msan\":{\"d\":5,\"r\":2}}");
        assertEquals(2, Chat.ticks(5, "malex", GROUP, all));
        // my own receipt never counts
        assertEquals(1, Chat.ticks(5, "malex", Arrays.asList("malex"), none));
    }

    @Test
    public void messageIdsFitTheRelay() {
        for (int i = 0; i < 50; i++) assertTrue(Chat.newCid().matches("^[A-Za-z0-9_-]{8,64}$"));
        assertNotEquals(Chat.newCid(), Chat.newCid());
    }

    @Test
    public void otherLanguage() {
        assertEquals("en", Chat.other("mr"));
        assertEquals("mr", Chat.other("en"));
    }

    @Test
    public void parsesChats() throws Exception {
        JSONObject me = new JSONObject("{\"me\":{\"id\":\"malex\",\"name\":\"the owner\"},\"members\":[{\"id\":\"mmira\",\"name\":\"Mira\"}],"
                + "\"chats\":[{\"id\":\"g-0123456789abcdef\",\"kind\":\"group\",\"name\":\"Nashik\",\"members\":[\"malex\",\"mmira\"],\"by\":\"mmira\"},"
                + "{\"id\":\"dm-malex-mmira\",\"kind\":\"direct\",\"name\":\"Mira\",\"members\":[\"malex\",\"mmira\"]}]}");
        List<Chat.Room> rooms = Chat.parseRooms(me);
        assertEquals(2, rooms.size());
        assertTrue(rooms.get(0).group());
        assertEquals("mmira", rooms.get(0).by);
        assertFalse(rooms.get(1).group());
        assertEquals(2, rooms.get(1).members.size());
        assertTrue(Chat.parseRooms(null).isEmpty());
    }

    @Test
    public void readerSeesOwnLanguageWithOriginalBehind() throws Exception {
        JSONObject j = new JSONObject("{\"seq\":3,\"cid\":\"abcdefgh\",\"from\":\"mmira\",\"lang\":\"mr\",\"text\":\"उद्या भेटू\",\"tr\":{\"en\":\"See you tomorrow\"},\"via\":\"claude\"}");
        ChatDb.Msg m = ChatDb.Msg.fromServer("dm-malex-mmira", j, "malex");
        assertFalse(m.mine);
        assertEquals("See you tomorrow", m.shown("en"));
        assertTrue(m.translated("en"));
        assertEquals("उद्या भेटू", m.shown("mr"));   // a Marathi reader sees the original
        assertFalse(m.translated("mr"));
        assertEquals("उद्या भेटू", m.mr);
        // no translation came with it: the original is shown, not an empty line
        ChatDb.Msg n = ChatDb.Msg.fromServer("c", new JSONObject("{\"seq\":4,\"cid\":\"abcdefgh2\",\"from\":\"malex\",\"lang\":\"en\",\"text\":\"Hi\"}"), "malex");
        assertTrue(n.mine);
        assertEquals("Hi", n.shown("mr"));
        assertFalse(n.translated("mr"));
        assertEquals("", n.otherSide());
    }

    @Test
    public void sameLanguageChatsSkipTranslation() {
        java.util.Map<String, String> langs = new java.util.HashMap<>();
        langs.put("mmira", "en");
        langs.put("msan", "mr");
        assertFalse(Chat.needsTranslation("en", "malex", DM, langs));        // the owner and Mira both read English
        assertTrue(Chat.needsTranslation("mr", "malex", DM, langs));         // the owner writes Marathi to Mira
        assertTrue(Chat.needsTranslation("en", "malex", GROUP, langs));      // Ravi reads Marathi
        langs.put("mmira", "");
        assertTrue(Chat.needsTranslation("en", "malex", DM, langs));         // unknown (older app): translate
        langs.remove("mmira");
        assertTrue(Chat.needsTranslation("en", "malex", DM, langs));
    }
}

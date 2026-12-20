package nie.translator.rtranslator.chat;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** mr107: WhatsApp copy headers are removed before a chat message is translated and sent. */
public class WhatsAppHeaderTest {

    @Test
    public void usHeader() {
        assertEquals("I'm learning Marathi.", Chat.stripWhatsAppHeaders("[12/18, 7:37 AM] Sam Example: I'm learning Marathi."));
    }

    @Test
    public void indiaHeader24hAndSeveralLines() {
        assertEquals("हो\nठीक आहे", Chat.stripWhatsAppHeaders("[18/12/26, 19:05] काका: हो\n[18/12/26, 19:06] काका: ठीक आहे"));
        assertEquals("ok", Chat.stripWhatsAppHeaders("[18/12/2026, 7:05 pm] Aai: ok"));
    }

    @Test
    public void ordinaryTextUntouched() {
        String s = "Meet at [the farm] at 7:30: bring tea";
        assertEquals(s, Chat.stripWhatsAppHeaders(s));
        assertEquals("Time: 7:30", Chat.stripWhatsAppHeaders("Time: 7:30"));
    }

    /** mr109: newer WhatsApp puts a narrow no-break space (U+202F) before AM/PM; Marathi phones can show Devanagari digits. */
    @Test
    public void unicodeSpacesAndDigits() {
        assertEquals("hi", Chat.stripWhatsAppHeaders("[12/18, 7:37\u202fAM] Sam: hi"));
        assertEquals("hi", Chat.stripWhatsAppHeaders("[12/18,\u00a07:37 AM] Sam: hi"));
        assertEquals("हो", Chat.stripWhatsAppHeaders("[१८/१२/२६, ७:०५ PM] काका: हो"));
    }
}

package nie.translator.rtranslator.chat;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** mr114: the background chat check is a 3-hour backstop once push works, 15 minutes without push. */
public class PollEveryTest {
    @Test
    public void periods() {
        assertEquals(3 * 60 * 60 * 1000L, Chat.pollEvery(true));
        assertEquals(15 * 60 * 1000L, Chat.pollEvery(false));
    }
}

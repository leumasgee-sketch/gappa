package nie.translator.rtranslator.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** mr138: "arrived" is only said when the other phone confirmed everything from that press. */
public class CallSentTest {
    private static CallSent said() {
        CallSent c = new CallSent();
        c.press(1000);
        c.release(3000, true);
        return c;
    }

    @Test
    public void arrivedOnlyWhenConfirmed() {
        CallSent c = said();
        assertEquals(CallSent.SENDING, c.phase());
        assertFalse("still writing it down", c.update(5000, 0, 0, true, true));
        assertFalse("one of two confirmed", c.update(6000, 2, 1, false, true));
        assertEquals(CallSent.SENDING, c.phase());
        assertTrue(c.update(6400, 2, 0, false, true));
        assertEquals(CallSent.ARRIVED, c.phase());
        assertFalse(c.update(7000, 2, 0, false, true));
        assertTrue(c.update(6400 + CallSent.SHOW_MS, 2, 0, false, true));
        assertEquals(CallSent.NONE, c.phase());
    }

    @Test
    public void earlierPartOfALongPressDoesntCountAsAll() {
        CallSent c = said();
        assertFalse("the last phrase may not be with the recogniser yet", c.update(3100, 1, 0, false, true));
        assertFalse(c.update(3700, 1, 0, true, true));
        assertTrue(c.update(5000, 2, 0, false, true));
        assertEquals(CallSent.ARRIVED, c.phase());
    }

    @Test
    public void nothingHeard() {
        CallSent c = said();
        assertTrue(c.update(4000, 0, 0, false, true));
        assertEquals(CallSent.NOTHING, c.phase());
    }

    @Test
    public void notConfirmed() {
        CallSent c = said();
        assertFalse(c.update(4000, 1, 1, false, true));
        assertFalse(c.update(4000 + CallSent.LATE_MS - 1, 1, 1, false, true));
        assertTrue(c.update(4000 + CallSent.LATE_MS, 1, 1, false, true));
        assertEquals(CallSent.LATE, c.phase());
        c = said();   // an older Gappa on the other side: no false alarm
        c.update(4000, 1, 1, false, false);
        assertTrue(c.update(4000 + CallSent.LATE_MS, 1, 1, false, false));
        assertEquals(CallSent.NONE, c.phase());
    }

    @Test
    public void slipsAndSmallPhonesSayNothing() {
        CallSent c = new CallSent();
        c.press(1000);
        c.release(1200, true);
        assertEquals(CallSent.NONE, c.phase());
        c.press(1000);
        c.release(3000, false);
        assertEquals(CallSent.NONE, c.phase());
        assertFalse(c.update(9000, 0, 0, false, true));
        c = said();
        c.press(3500);   // pressed again: the talking goes first
        assertEquals(CallSent.NONE, c.phase());
        assertFalse(c.update(3600, 1, 0, false, true));
    }

    @Test
    public void markPerLine() {
        CallSession.Line l = new CallSession.Line("c1", true, false);
        l.said = "hello";
        l.saidAt = 1000;
        assertEquals(CallWords.SENT, CallWords.state(l, 2000, true));
        l.translated = "नमस्कार";
        assertEquals("translated here says nothing about their phone", CallWords.SENT, CallWords.state(l, 2000, true));
        assertEquals("never arrived: it must not go on saying sent", CallWords.UNSURE, CallWords.state(l, 1000 + CallSent.LATE_MS, true));
        assertEquals("an older Gappa may never answer", CallWords.SENT, CallWords.state(l, 1000 + CallSent.LATE_MS, false));
        l.got = true;
        assertEquals(CallWords.ARRIVED, CallWords.state(l, 2000, true));
        l.translated = "";
        assertEquals(CallWords.TRANSLATING, CallWords.state(l, 2000, true));
        l.asSaid = true;
        assertEquals(CallWords.ARRIVED, CallWords.state(l, 2000, true));
        l.read = true;
        assertEquals(CallWords.SHOWN, CallWords.state(l, 2000, true));
    }
}

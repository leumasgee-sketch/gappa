package nie.translator.rtranslator.tools;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** mr126: quick repeat taps on Listen don't chop the clip. */
public class ListenTest {
    @Test
    public void taps() {
        assertEquals(Listen.Tap.READ, Listen.tap(false, true, 1000, 1100, 1200));   // another line: read it now
        assertEquals(Listen.Tap.READ, Listen.tap(true, false, 0, 0, 5000));
        assertEquals(Listen.Tap.IGNORE, Listen.tap(true, false, 1000, 0, 4000));   // asked for, not heard yet
        assertEquals(Listen.Tap.READ, Listen.tap(true, false, 1000, 0, 11_000));   // never came: ask again
        assertEquals(Listen.Tap.IGNORE, Listen.tap(true, true, 1000, 1500, 2000));
        assertEquals(Listen.Tap.STOP, Listen.tap(true, true, 1000, 1500, 3100));   // a long line: stop
        assertEquals(Listen.Tap.READ, Listen.tap(true, false, 1000, 1500, 3100));   // finished: read again
    }
}

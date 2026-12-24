package nie.translator.rtranslator.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** mr131: reading aloud in calls, with hold-to-talk. The first version (12-20) stuck when it was switched off mid-sentence. */
public class CallReaderTest {
    private static CallReader on() {
        CallReader r = new CallReader();
        r.setOn(true);
        return r;
    }

    /** What the call does with it: the mic, for someone who isn't muted and didn't choose Hold to talk themselves. */
    private static boolean mic(CallReader r, boolean holding) {
        return CallReader.micOpen(true, r.on(), false, holding, false);
    }

    @Test
    public void switchedOffMidSentence() {
        CallReader r = on();
        r.add("one", 0);
        r.add("two", 0);
        assertEquals("one", r.next(1000, false, false));
        assertTrue(r.reading());
        r.setOn(false);
        assertFalse(r.reading());
        assertTrue("mic open again at once, so captions go on", mic(r, false));
        assertNull("what waited isn't read", r.next(2000, false, false));
        r.done(1);   // the voice engine's late news
        assertFalse(r.reading());
        r.add("three", 3000);
        assertNull(r.next(9000, false, false));
        // and on again later: it works from the start
        r.setOn(true);
        r.add("four", 10_000);
        assertEquals("four", r.next(11_000, false, false));
        r.done(1);
        assertTrue("late news about the old line doesn't end the new one", r.reading());
        r.done(r.id());
        assertFalse(r.reading());
    }

    @Test
    public void engineNeverReportsTheEnd() {
        CallReader r = on();
        r.add("one", 0);
        r.next(1000, false, false);
        r.add("two", 1500);
        assertTrue("the button works meanwhile", mic(r, true));
        assertFalse(r.overdue(2000));
        assertNull(r.next(2000, false, false));
        long late = 1000 + CallReader.START_MS;
        assertFalse("a voice app that is still starting gets time", r.overdue(late - 1));
        assertTrue(r.overdue(late));
        assertTrue(r.failed(r.id()));
        assertFalse(r.overdue(late + 200));
        assertEquals("the same line again, not the next one", "one", r.next(late + 200, false, false));
        r.started(r.id(), late + 3000);
        assertFalse(r.overdue(late + 3000 + CallReader.limitMs("one") - 1));
        assertTrue(r.overdue(late + 3000 + CallReader.limitMs("one")));
        r.done(r.id());
        assertEquals("two", r.next(late + 9000, false, false));
        assertEquals(1, r.again());
        assertEquals(0, r.dropped());
    }

    /** A 2.9 GB test tablet: Android stopped the voice app three times in one call; 5 of 12 lines were never heard. */
    @Test
    public void voiceAppKilledForMemory() {
        CallReader r = on();
        for (int i = 0; i < 3; i++) r.add("line " + i, 0);
        StringBuilder heard = new StringBuilder();
        boolean[] killed = {false, true, true, false, true, false};
        for (int i = 0; i < killed.length; i++) {
            String t = r.next(1000 + i * 5000, false, false);
            if (killed[i]) assertTrue(r.failed(r.id()));
            else {
                heard.append(t).append(';');
                r.done(r.id());
            }
        }
        assertEquals("line 0;line 1;line 2;", heard.toString());
        assertEquals(0, r.dropped());
        assertEquals(3, r.again());
    }

    @Test
    public void aLineTheVoiceCantSayIsGivenUp() {
        CallReader r = on();
        r.add("bad", 0);
        r.add("good", 0);
        for (int i = 1; i <= CallReader.TRIES; i++) {
            assertEquals("bad", r.next(i * 1000, false, false));
            assertEquals(i < CallReader.TRIES, r.failed(r.id()));
        }
        assertEquals("good", r.next(9000, false, false));
        assertEquals(1, r.dropped());
        assertFalse("old news", r.failed(r.id() - 1));
        r.stop();   // the button: this line isn't read again
        assertFalse(r.failed(r.id()));
        assertNull(r.next(20_000, false, false));
    }

    @Test
    public void onlyWhenTheyStopTalking() {
        CallReader r = on();
        assertNull(r.next(0, true, false));
        r.add("one", 100);
        assertNull(r.next(200, true, false));
        assertNull(r.next(200 + CallReader.QUIET_MS - 1, false, false));
        assertEquals("one", r.next(200 + CallReader.QUIET_MS, false, false));
    }

    @Test
    public void someoneWhoNeverPausesIsReadInFull() {
        CallReader r = on();
        for (int i = 0; i < 5; i++) r.add("line " + i, i * 3000);
        assertNull(r.next(CallReader.MAX_WAIT_MS - 1, true, false));
        long now = CallReader.MAX_WAIT_MS;
        for (int i = 0; i < 5; i++) {
            assertEquals("line " + i, r.next(now, true, false));
            r.done(r.id());
            now += 1000;
        }
        assertEquals(0, r.dropped());
    }

    @Test
    public void tooManyWaiting() {
        CallReader r = on();
        for (int i = 0; i < CallReader.MOST + 2; i++) r.add("line " + i, 0);
        assertEquals(2, r.dropped());
        assertEquals("line 2", r.next(5000, false, false));
    }

    @Test
    public void holdingTheButtonStopsTheReading() {
        CallReader r = on();
        r.add("one", 0);
        r.add("two", 0);
        r.next(1000, false, false);
        r.stop();   // the button goes down
        assertFalse(r.reading());
        assertTrue(mic(r, true));
        r.add("three", 1500);
        assertNull("nothing is read into an open mic", r.next(60_000, false, true));
        assertFalse(mic(r, false));
        assertEquals("what they hadn't heard yet comes after", "two", r.next(61_000, false, false));
    }

    @Test
    public void micRule() {
        // reading aloud: the button alone decides, also for someone who was muted or likes Hold to talk
        for (boolean hold : new boolean[]{false, true})
            for (boolean muted : new boolean[]{false, true}) {
                assertFalse(CallReader.micOpen(true, true, hold, false, muted));
                assertTrue(CallReader.micOpen(true, true, hold, true, muted));
            }
        // off: as before
        assertTrue(CallReader.micOpen(true, false, false, false, false));
        assertFalse(CallReader.micOpen(true, false, false, false, true));
        assertFalse(CallReader.micOpen(true, false, true, false, false));
        assertTrue(CallReader.micOpen(true, false, true, true, false));
        assertFalse("no permission", CallReader.micOpen(false, true, false, true, false));
    }

    @Test
    public void nothingWhenOffOrEmpty() {
        CallReader r = new CallReader();
        r.add("one", 0);
        assertNull(r.next(5000, false, false));
        r.setOn(true);
        r.add("  ", 0);
        r.add(null, 0);
        assertNull(r.next(9000, false, false));
    }

    @Test
    public void readInTheOrderTheyWereSaid() {
        CallReader r = on();
        r.expect("1", 10_000);
        r.expect("2", 13_000);
        r.expect("3", 16_000);
        r.ready("2", "two", 3600);
        assertNull("line 1 is still being translated", r.next(5000, false, false));
        r.ready("1", "one", 6800);
        assertEquals("one", r.next(7000, false, false));
        r.done(r.id());
        assertEquals("two", r.next(8000, false, false));
        r.done(r.id());
        // a line that is never translated holds the next one back only for a while
        r.expect("4", 19_000);
        r.ready("4", "four", 12_000);
        assertNull(r.next(15_900, false, false));
        assertEquals("four", r.next(16_000, false, false));
        r.done(r.id());
        r.ready("3", "three", 17_000);   // late after all: better out of order than never
        assertEquals("three", r.next(18_000, false, false));
        assertEquals(0, r.dropped());
        // switched on in the middle of a call: an older line is simply read
        r.setOn(false);
        r.expect("5", 99_000);
        r.setOn(true);
        r.ready("5", "five", 20_000);
        assertEquals("five", r.next(21_000, false, false));
    }
}

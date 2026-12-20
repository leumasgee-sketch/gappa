package nie.translator.rtranslator.family;

import static org.junit.Assert.*;
import org.junit.After;
import org.junit.Test;

/** mr113 (review H1): a job is private when Hide was on at its start, or was switched or cleared at any time since. */
public class HideJobTest {
    @After
    public void off() {
        Hide.set(false);
    }

    @Test
    public void openJobStaysOpenUntilSomethingChanges() {
        Hide.set(false);
        Hide.Job j = new Hide.Job(Hide.session());
        assertFalse(j.priv());
    }

    @Test
    public void startedUnderHideIsPrivateEvenAfterHideGoesOff() {
        Hide.set(true);
        Hide.Job j = new Hide.Job(Hide.session());
        assertTrue(j.priv());
        Hide.set(false);
        assertTrue("still private once Hide is off", j.priv());
        Hide.set(true);
        Hide.set(false);
        assertTrue(j.priv());
    }

    @Test
    public void startedOpenThenHideSwitchedOnIsPrivate() {
        Hide.set(false);
        Hide.Job j = new Hide.Job(Hide.session());
        Hide.set(true);
        assertTrue(j.priv());
    }

    @Test
    public void clearNowInvalidatesWorkInFlightButKeepsHideOn() {
        Hide.set(true);
        int s = Hide.session();
        assertFalse(Hide.stale(s));
        Hide.bump();
        assertTrue(Hide.on());
        assertTrue("work started before Clear now is dropped", Hide.stale(s));
        assertFalse("work started after it is not", Hide.stale(Hide.session()));
    }

    @Test
    public void aJobMadeFromAnOldSessionIsPrivate() {
        Hide.set(false);
        int old = Hide.session();
        Hide.set(true);
        Hide.set(false);
        assertTrue(new Hide.Job(old).priv());
    }
}

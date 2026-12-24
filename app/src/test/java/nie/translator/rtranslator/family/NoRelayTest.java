package nie.translator.rtranslator.family;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

/** Public Gappa 1.0.1: what a phone without a group relay hides. */
public class NoRelayTest {

    @Test
    public void withRelayNothingIsHidden() {
        assertTrue(NoRelay.settingsToHide(true, k -> false).isEmpty());
        assertFalse(NoRelay.batterySkipRightAway(true));
    }

    @Test
    public void withoutRelayRelayRowsAndOffSwitchesHide() {
        List<String> h = NoRelay.settingsToHide(false, k -> false);
        assertEquals(Arrays.asList("claudeAccessRequest", "reportProblem", "setupHelp", "shareLogs", "shareTraining", "shareChatTraining", "shareVoice"), h);
        assertTrue(NoRelay.batterySkipRightAway(false));
    }

    @Test
    public void aSharingSwitchThatIsOnStaysVisible() {
        List<String> h = NoRelay.settingsToHide(false, k -> k.equals("shareVoice"));
        assertFalse(h.contains("shareVoice"));
        assertTrue(h.contains("shareLogs"));
    }

    @Test
    public void everydaySettingsNeverHide() {
        List<String> h = NoRelay.settingsToHide(false, k -> false);
        for (String k : Collections.unmodifiableList(Arrays.asList("keepHistory", "claudeKeyEntry", "offlineOnly", "sendLogs", "modelFiles")))
            assertFalse(k, h.contains(k));
    }
}

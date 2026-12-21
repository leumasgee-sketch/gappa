package nie.translator.rtranslator.tools;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** 12-21: realme / OPPO phones get their own battery wording (a tester's realme had no "Unrestricted"). */
public class BatteryStepsTest {
    @Test
    public void realmeAndOppoGetAllowBackgroundActivity() {
        for (String maker : new String[]{"realme", "OPPO"}) {
            assertTrue(BatteryCheck.steps(maker, false, true).contains("Allow background activity"));
            assertTrue(BatteryCheck.steps(maker, false, false).contains("Allow background activity"));
            assertTrue(BatteryCheck.steps(maker, true, true).contains("Allow background activity"));
            assertFalse(BatteryCheck.steps(maker, false, true).contains("Unrestricted"));
        }
    }

    @Test
    public void otherPhonesKeepUnrestricted() {
        for (String maker : new String[]{"Google", "samsung", "Xiaomi", null}) {
            assertTrue(BatteryCheck.steps(maker, false, true).contains("Unrestricted"));
            assertFalse(BatteryCheck.steps(maker, false, true).contains("Allow background activity"));
        }
    }
}

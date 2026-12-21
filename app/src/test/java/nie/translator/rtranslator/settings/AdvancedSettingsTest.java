package nie.translator.rtranslator.settings;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.List;

/** mr111: the hidden settings exist and no privacy choice is ever hidden. mr122: offline only, speech check, mic, gender, model download and call settings moved to Advanced. */
public class AdvancedSettingsTest {
    @Test
    public void advancedKeysExistAndKeepPrivacyVisible() throws Exception {
        String xml = new String(Files.readAllBytes(Paths.get("src/main/res/xml/preferences.xml")), StandardCharsets.UTF_8);
        // mr122: "callWaitLonger" and Stay connected are added in code (calls builds)
        List<String> dynamic = Arrays.asList("callWaitLonger", nie.translator.rtranslator.chat.StayConnected.PREF_MODE);
        for (String k : SettingsFragment.ADVANCED) assertTrue(k, dynamic.contains(k) || xml.contains("android:key=\"" + k + "\""));
        assertTrue(xml.contains("android:key=\"" + SettingsFragment.PREF_SHOW_ADVANCED + "\""));
        List<String> adv = Arrays.asList(SettingsFragment.ADVANCED);
        for (String k : new String[]{"shareLogs", "shareTraining", "shareVoice", "keepHistory", "sendLogs",
                "myLanguage", "textSize", "checkBeforeSend", "showBothLanguages", "claudeAccessRequest", "notifyAccess", "notifyTranslate"})
            assertFalse(k, adv.contains(k));
        // mr112: "Claude only for longer or harder messages" is one of the advanced route choices
        String arrays = new String(Files.readAllBytes(Paths.get("src/main/res/values/claude_arrays.xml")), StandardCharsets.UTF_8);
        assertTrue(arrays.contains("<item>" + nie.translator.rtranslator.cloud.Router.ROUTE_LONG + "</item>"));
        assertTrue(adv.contains("claudeRoute"));
        // mr112: no Claude on/off switch in the everyday view; "Translate offline only" is the everyday control
        assertTrue(adv.contains("claudeMode"));
        for (String k : new String[]{"textSize", "checkBeforeSend", "showBothLanguages", "offlineOnly"}) assertTrue(k, xml.contains("android:key=\"" + k + "\""));
    }
}

package nie.translator.rtranslator.settings;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.List;

/** mr111: the hidden settings exist, and no privacy choice or the owner's speech check is ever hidden. */
public class AdvancedSettingsTest {
    @Test
    public void advancedKeysExistAndKeepPrivacyVisible() throws Exception {
        String xml = new String(Files.readAllBytes(Paths.get("src/main/res/xml/preferences.xml")), StandardCharsets.UTF_8);
        for (String k : SettingsFragment.ADVANCED) assertTrue(k, xml.contains("android:key=\"" + k + "\""));
        assertTrue(xml.contains("android:key=\"" + SettingsFragment.PREF_SHOW_ADVANCED + "\""));
        List<String> adv = Arrays.asList(SettingsFragment.ADVANCED);
        for (String k : new String[]{"shareLogs", "shareTraining", "shareVoice", "keepHistory", "sendLogs", "checkBeforeTranslating",
                "myLanguage", "textSize", "checkBeforeSend", "showBothLanguages", "offlineOnly", "claudeAccessRequest", "notifyAccess", "notifyTranslate", "speakerIsWoman", "modelDownload"})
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

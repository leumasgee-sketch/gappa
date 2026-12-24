package nie.translator.rtranslator.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** mr131: what setup help may change, for how long, and that the relay's list is the same as the phone's. */
public class SetupHelpTest {
    private static final long H = 3600_000L;

    @Test
    public void onlyTheListedSettingsAndValues() {
        assertTrue(SetupHelp.allowed("textSize", "large"));
        assertFalse(SetupHelp.allowed("textSize", "huge"));
        assertTrue(SetupHelp.allowed("micSensibility", "0"));
        assertTrue(SetupHelp.allowed("micSensibility", "100"));
        for (String bad : new String[]{"101", "-1", "", "5.5", "999999999999", "१"}) assertFalse(bad, SetupHelp.allowed("micSensibility", bad));
        assertTrue(SetupHelp.allowed(SetupHelp.ASK, "mic"));
        assertFalse(SetupHelp.allowed(SetupHelp.ASK, "location"));
        assertFalse(SetupHelp.allowed(null, "true"));
    }

    @Test
    public void whatAPersonSharesIsNeverInTheList() {
        for (String k : new String[]{"shareLogs", "shareTraining", "shareChatTraining", "shareVoice", "keepHistory", "notifyTranslate", "notifyContacts",
                "notifyGroups", "claudeKeyEntry", "claudeRelayUrl", "claudeRules", "logsRepo", "logsGithubToken"})
            assertFalse(k, SetupHelp.allowed(k, "true"));
    }

    @Test
    public void moreTextOnlineNeedsATap() {
        assertTrue(SetupHelp.needsTap("offlineOnly", "false"));
        assertFalse(SetupHelp.needsTap("offlineOnly", "true"));
        assertTrue(SetupHelp.needsTap("claudeMode", "true"));
        assertFalse(SetupHelp.needsTap("claudeMode", "false"));
        assertTrue(SetupHelp.needsTap("myLanguage", "mr"));
        assertTrue(SetupHelp.needsTap(SetupHelp.ASK, "mic"));
        assertFalse(SetupHelp.needsTap("textSize", "large"));
    }

    @Test
    public void openForADayAtMost() {
        long at = 100 * H;
        assertTrue(SetupHelp.open("x", at, at + 24 * H, at));
        assertTrue(SetupHelp.open("x", at, at + 24 * H, at + 24 * H - 1));
        assertFalse(SetupHelp.open("x", at, at + 24 * H, at + 24 * H));
        assertFalse("a later end from the relay doesn't count", SetupHelp.open("x", at, at + 100 * H, at + 25 * H));
        assertFalse("an earlier one does", SetupHelp.open("x", at, at + H, at + 2 * H));
        assertFalse("clock set back", SetupHelp.open("x", at, at + 24 * H, at - H));
        assertFalse(SetupHelp.open("", at, at + 24 * H, at));
    }

    @Test
    public void onlyTheNewestChangeCanBeUndone() throws Exception {
        JSONArray all = new JSONArray()
                .put(new JSONObject().put("n", 1).put("key", "textSize").put("value", "large").put("old", "normal").put("state", "applied"))
                .put(new JSONObject().put("n", 2).put("key", "textSize").put("value", "xlarge").put("old", "large").put("state", "applied"))
                .put(new JSONObject().put("n", 3).put("key", "roundTripCheck").put("value", "true").put("old", "true").put("state", "applied"))
                .put(new JSONObject().put("n", 4).put("key", "ask").put("value", "mic").put("old", "").put("state", "applied"));
        assertFalse(SetupHelp.canUndo(all, all.getJSONObject(0)));
        assertTrue(SetupHelp.canUndo(all, all.getJSONObject(1)));
        assertFalse(SetupHelp.canUndo(all, all.getJSONObject(2)));
        assertFalse(SetupHelp.canUndo(all, all.getJSONObject(3)));
        all.getJSONObject(1).put("state", "undone");
        assertTrue(SetupHelp.canUndo(all, all.getJSONObject(0)));
    }

    /** relay/help.js and this app must allow exactly the same things. */
    @Test
    public void sameListAsTheRelay() throws Exception {
        File f = new File("../relay/help.js");
        if (!f.exists()) f = new File("relay/help.js");
        String js = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
        String block = js.substring(js.indexOf("HELP_SETTINGS = {"), js.indexOf("export const HELP_ASKS"));
        Matcher m = Pattern.compile("(?m)^  (\\w+): \\{ label: \"[^\"]*\", (?:values: (YES_NO|\\[[^\\]]*\\])|min: (\\d+), max: (\\d+))").matcher(block);
        List<String> relay = new ArrayList<>(), app = new ArrayList<>();
        while (m.find()) relay.add(m.group(1) + " " + (m.group(2) == null ? m.group(3) + "-" + m.group(4)
                : "YES_NO".equals(m.group(2)) ? "[true, false]" : m.group(2).replace("\"", "")));
        for (java.util.Map.Entry<String, SetupHelp.Setting> e : SetupHelp.SETTINGS.entrySet())
            app.add(e.getKey() + " " + (e.getValue().values == null ? e.getValue().min + "-" + e.getValue().max : Arrays.toString(e.getValue().values)));
        assertEquals(app, relay);
        for (String a : SetupHelp.ASKS) assertTrue(a, js.substring(js.indexOf("HELP_ASKS")).split("\n")[0].contains(a + ":"));
    }
}

package nie.translator.rtranslator.cloud;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import nie.translator.rtranslator.tools.AppUpdate;

/** mr61: family code from the clipboard, and which app version counts as newer. */
public class PreBetaFixesTest {
    @Test
    public void findsOneFamilyCode() {
        assertEquals("rtf-abcdefgh2345", ClipboardCode.find("rtf-abcdefgh2345"));
        assertEquals("rtf-abcdefgh2345", ClipboardCode.find("Your code: RTF-ABCDEFGH2345 (paste in the app)"));
        assertEquals("rtf-abcdefgh2345", ClipboardCode.find("rtf-abcdefgh2345 rtf-abcdefgh2345"));
        assertNull(ClipboardCode.find("rtf-abcdefgh2345 and rtf-zzzzzzzz2345"));
        assertNull(ClipboardCode.find("rtf-short"));
        assertNull(ClipboardCode.find("xrtf-abcdefgh2345"));
        assertNull(ClipboardCode.find("rtf-abcdefgh23456"));
        assertNull(ClipboardCode.find("sk-ant-api03-something"));
        assertNull(ClipboardCode.find(null));
    }

    @Test
    public void appVersionsCompareByBuildNumber() {
        assertEquals(61, AppUpdate.mrNumber("2.1.5-mr.61"));
        assertEquals(-1, AppUpdate.mrNumber("2.1.5"));
        assertTrue(AppUpdate.newer("2.1.5-mr.62", "2.1.5-mr.61"));
        assertTrue(AppUpdate.newer("2.1.5-mr.100", "2.1.5-mr.99"));
        assertFalse(AppUpdate.newer("2.1.5-mr.61", "2.1.5-mr.61"));
        assertFalse(AppUpdate.newer("2.1.5-mr.60", "2.1.5-mr.61"));
        assertFalse(AppUpdate.newer("2.1.5", "2.1.5-mr.61"));
    }
}

package nie.translator.rtranslator.family;

import static org.junit.Assert.*;

import org.junit.Test;

/** mr99: the access token survives reinstalls because it is derived from ANDROID_ID. */
public class StableTokenTest {
    @Test
    public void sameIdSameToken() {
        assertEquals(AccessRequest.stableToken("3f2a9c81d0e4b765"), AccessRequest.stableToken("3f2a9c81d0e4b765"));
    }

    @Test
    public void differentIdDifferentToken() {
        assertNotEquals(AccessRequest.stableToken("3f2a9c81d0e4b765"), AccessRequest.stableToken("3f2a9c81d0e4b766"));
    }

    @Test
    public void tokenFitsRelayRule() {
        String t = AccessRequest.stableToken("3f2a9c81d0e4b765");
        assertTrue(t, t.matches("^[A-Za-z0-9_-]{32,80}$"));   // relay: /^[A-Za-z0-9_-]{32,80}$/
        assertFalse(t.contains("3f2a9c81"));
    }

    @Test
    public void badIdsFallBack() {
        assertNull(AccessRequest.stableToken((String) null));
        assertNull(AccessRequest.stableToken(""));
        assertNull(AccessRequest.stableToken("9774d56d682e549c"));
    }
}

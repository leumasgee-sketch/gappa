package nie.translator.rtranslator.chat;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** mr120 low-memory call mode: which phones count as small. */
public class CallMemoryTest {
    @Test
    public void threeAndFourGbPhonesAreSmallSixGbAreNot() {
        assertTrue(CallMemory.small(2_800_000_000L, false));    // Fire HD 8 Plus (reports ~2.8 GB)
        assertTrue(CallMemory.small(3_900_000_000L, false));    // a "4 GB" phone
        assertTrue(CallMemory.small(4_800_000_000L, false));    // a "5 GB" phone
        assertFalse(CallMemory.small(5_600_000_000L, false));   // a "6 GB" phone
        assertFalse(CallMemory.small(7_500_000_000L, false));
        assertTrue(CallMemory.small(7_500_000_000L, true));     // Android says low-RAM device
        assertFalse(CallMemory.small(0, false));                // unknown: leave it alone
    }

    @Test
    public void onlyTwoGbPhonesAreTooSmallForSpeechInACall() {
        assertTrue(CallMemory.tiny(1_850_000_000L));     // Fire HD 8 2020 (030H)
        assertFalse(CallMemory.tiny(2_800_000_000L));    // the 3 GB Fires do calls with captions
        assertFalse(CallMemory.tiny(0));                 // unknown
    }
}

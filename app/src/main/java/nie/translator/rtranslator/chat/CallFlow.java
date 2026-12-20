package nie.translator.rtranslator.chat;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/** Gappa Test build 3: the pure rules behind the call's flow cues (no Android, for tests). */
final class CallFlow {
    private CallFlow() {
    }

    /** Both talking this long counts as talking over each other ("One at a time"). */
    static final long OVERLAP_MS = 800;

    /** One-tap replies: Got it, Say again, Slower. */
    static final Set<String> REACTIONS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList("ok", "again", "slow")));

    /**
     * How long a caption needs on screen before it counts as read ("✓ Read", and when "Your turn" shows): 1.5 s plus
     * about 55 ms a letter (a slow reader, large text), 2 to 9 s.
     */
    static long readMs(String text) {
        int n = text == null ? 0 : text.trim().length();
        return Math.max(2000, Math.min(9000, 1500 + 55L * n));
    }
}

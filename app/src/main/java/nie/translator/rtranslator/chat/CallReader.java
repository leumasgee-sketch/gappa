package nie.translator.rtranslator.chat;

import java.util.ArrayDeque;

/**
 * mr131 (owner 12-26: read aloud should go with hold-to-talk): when
 * their translated words are read aloud in a call, and when this person's mic is open. Rules only; CallVoice does the
 * speaking. Main thread, except micOpen() and on().
 *
 * The first version (removed in mr122) had a "reading" flag that only the voice engine could clear, and both the captions
 * and the volume of the other voice hung on it. Switched off in the middle of a line it stayed on, for the rest of the call.
 * So here the mic never depends on whether something is being read: only on the button (micOpen), and nothing touches the
 * volume. A line whose end is never reported runs out by the clock.
 *
 * mr135 (a 2.9 GB test tablet): Android stopped the voice app three times in one call to free memory, and 5 of 12 lines
 * were never heard. A line that failed goes back to the front and is read again from its start.
 */
final class CallReader {
    /** Their voice has been quiet this long: they've stopped talking. */
    static final long QUIET_MS = 700;
    /** Someone who never pauses (or a lost "stopped talking" message): read anyway after this long. */
    static final long MAX_WAIT_MS = 20_000;
    /** More than this waiting: the oldest is dropped. Room for a long story: this person can't read what isn't read out. */
    static final int MOST = 12;
    /** A voice app that has just started loads its voice before the first sound: over 6 s on a 2.9 GB tablet short of memory. */
    static final long START_MS = 40_000;
    static final int TRIES = 3;

    private final ArrayDeque<String> waiting = new ArrayDeque<>();
    // mr137: lines are read in the order they were said, also when the translation of an earlier one is late (a 2.9 GB test tablet:
    // line 1 took 6.8 s, line 2 3.6 s, and 2 was read before 1). Line id -> when to stop holding the others back for it.
    private final java.util.LinkedHashMap<String, Long> expected = new java.util.LinkedHashMap<>();
    private final java.util.HashMap<String, String> early = new java.util.HashMap<>();
    private volatile boolean on;
    private boolean reading, going;
    private int id, dropped, again, tries;
    private String current;
    private long lastTalk, waitingSince, endsAt;

    /** Longest one line may take from its first sound: well under 10 letters a second. */
    static long limitMs(String text) {
        return Math.min(45_000, 4000 + 120L * (text == null ? 0 : text.length()));
    }

    /**
     * Is this person heard, and written down? While reading aloud is on: only with the button held (the phone would hear its
     * own voice otherwise), whatever was muted before. Else as always: not muted, and held if they chose Hold to talk.
     */
    static boolean micOpen(boolean allowed, boolean readAloud, boolean holdMode, boolean holding, boolean muted) {
        if (!allowed) return false;
        if (readAloud) return holding;
        return !muted && (!holdMode || holding);
    }

    /** Any thread. */
    boolean on() {
        return on;
    }

    boolean reading() {
        return reading;
    }

    int id() {
        return id;
    }

    /** Lines this person never heard: too many waiting, or the voice failed every time. */
    int dropped() {
        return dropped;
    }

    /** Times a line had to be read again because the voice failed. */
    int again() {
        return again;
    }

    /** Off: nothing waits any more, nothing is being read. */
    void setOn(boolean o) {
        on = o;
        if (o) return;
        waiting.clear();
        expected.clear();
        early.clear();
        reading = going = false;
        current = null;
        tries = 0;
    }

    /** They said something whose translation isn't here yet: later lines wait for it, but not past "until". */
    void expect(String line, long until) {
        if (on) expected.put(line, until);
    }

    /** Its translation is here. */
    void ready(String line, String text, long now) {
        if (!on) return;
        if (!expected.containsKey(line)) {   // said before this was switched on, or waited for too long
            add(text, now);
            return;
        }
        early.put(line, text);
        release(now);
    }

    private void release(long now) {
        java.util.Iterator<java.util.Map.Entry<String, Long>> i = expected.entrySet().iterator();
        while (i.hasNext()) {
            java.util.Map.Entry<String, Long> first = i.next();
            String text = early.remove(first.getKey());
            if (text == null && now < first.getValue()) return;
            i.remove();
            if (text != null) add(text, now);
        }
    }

    void add(String text, long now) {
        if (!on || text == null || text.trim().isEmpty()) return;
        if (waiting.isEmpty()) waitingSince = now;
        waiting.addLast(text.trim());
        while (waiting.size() > MOST) {
            waiting.pollFirst();
            tries = 0;
            dropped++;
        }
    }

    /** The next line to read now, or null. Once it has started it goes on until nothing waits, or this person talks. */
    String next(long now, boolean theyTalk, boolean iTalk) {
        release(now);
        if (theyTalk) lastTalk = now;
        if (iTalk) going = false;
        if (!on || reading || iTalk) return null;
        if (waiting.isEmpty()) {
            going = false;
            return null;
        }
        if (!going && now - lastTalk < QUIET_MS && now - waitingSince < MAX_WAIT_MS) return null;
        String text = waiting.pollFirst();
        going = reading = true;
        id++;
        current = text;
        endsAt = now + START_MS;
        return text;
    }

    /** Its first sound: from here on the length of the line sets the limit. */
    void started(int n, long now) {
        if (n == id && reading) endsAt = now + limitMs(current);
    }

    /** The voice finished line n. Late news about an older line changes nothing. */
    void done(int n) {
        if (n != id || !reading) return;
        reading = false;
        current = null;
        tries = 0;
    }

    /** The voice failed at line n: read again from its start, a few times. False: old news, or this line was given up. */
    boolean failed(int n) {
        if (n != id || !reading) return false;
        reading = false;
        String text = current;
        current = null;
        if (++tries >= TRIES) {
            tries = 0;
            dropped++;
            return false;
        }
        again++;
        waiting.addFirst(text);
        return true;
    }

    /** A line ran past its limit: the caller reports it as failed. */
    boolean overdue(long now) {
        return reading && now >= endsAt;
    }

    /** The button went down, or a tap on "Reading": this line ends here. What still waits is read once they let go. */
    void stop() {
        reading = going = false;
        current = null;
        tries = 0;
    }
}

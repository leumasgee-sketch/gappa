package nie.translator.rtranslator.chat;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.*;

/** mr123: a phone without push left on a chat screen must not use up the relay's daily limit. */
public class ScreenPollTest {
    @Test
    public void slowWhenMessagesArriveByThemselves() {
        assertEquals(60_000, Chat.screenPoll(false, true, 0));
        assertEquals(30_000, Chat.screenPoll(true, true, 0));
    }

    @Test
    public void withoutPushOrLinkItSlowsDownAfterFiveQuietMinutes() {
        assertEquals(10_000, Chat.screenPoll(false, false, 0));
        assertEquals(4_000, Chat.screenPoll(true, false, Chat.IDLE_MS - 1));
        assertEquals(60_000, Chat.screenPoll(false, false, Chat.IDLE_MS));
        assertEquals(60_000, Chat.screenPoll(true, false, Chat.IDLE_MS));
    }

    @Test
    public void everyChatMustBeLinkedOrJustLost() {
        Map<String, Long> lost = new HashMap<>();
        assertFalse(LiveLink.covers(Collections.emptyList(), Collections.emptyList(), lost, 0));
        assertTrue(LiveLink.covers(Arrays.asList("a", "b"), Arrays.asList("a", "b"), lost, 0));
        assertFalse(LiveLink.covers(Arrays.asList("a", "b"), Collections.singletonList("a"), lost, 0));
        lost.put("b", 1_000L);
        assertTrue(LiveLink.covers(Arrays.asList("a", "b"), Collections.singletonList("a"), lost, 1_000 + LiveLink.GRACE_MS - 1));
        assertFalse(LiveLink.covers(Arrays.asList("a", "b"), Collections.singletonList("a"), lost, 1_000 + LiveLink.GRACE_MS));
    }
}

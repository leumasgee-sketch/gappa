package nie.translator.rtranslator.chat;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** mr115: video-call captions: cutting speech into phrases, and what each screen shows. */
public class CallLogicTest {
    private static final int R = CallCutter.RATE;

    /** ms of a tone (speech stand-in) or silence (low noise) at 16 kHz. */
    private static float[] tone(int ms, float amp) {
        float[] a = new float[R * ms / 1000];
        for (int i = 0; i < a.length; i++) a[i] = (float) (amp * Math.sin(2 * Math.PI * 220 * i / R));
        return a;
    }

    private static float[] quiet(int ms) {
        float[] a = new float[R * ms / 1000];
        java.util.Random r = new java.util.Random(1);
        for (int i = 0; i < a.length; i++) a[i] = (float) (r.nextGaussian() * 0.001);
        return a;
    }

    private static List<float[]> feed(float[]... parts) {
        List<float[]> out = new ArrayList<>();
        CallCutter c = new CallCutter(out::add);
        for (float[] p : parts) {
            for (int i = 0; i < p.length; i += 160) {   // 10 ms chunks, like WebRTC
                float[] chunk = java.util.Arrays.copyOfRange(p, i, Math.min(p.length, i + 160));
                c.samples(chunk, R);
            }
        }
        return out;
    }

    @Test
    public void aSentenceThenAPauseIsOnePhrase() {
        List<float[]> got = feed(quiet(500), tone(2000, 0.2f), quiet(2000));
        assertEquals(1, got.size());
        double secs = got.get(0).length / (double) R;
        assertTrue("about 2 s of speech plus a little either side: " + secs, secs > 1.9 && secs < 2.9);
    }

    @Test
    public void faintBackgroundSoundIsNotAPhrase() {
        // mr122 (owner 12-20): a faint steady sound below the speech level isn't captioned
        List<float[]> got = feed(quiet(300), tone(2000, 0.015f), quiet(2000));
        assertEquals(0, got.size());
    }

    @Test
    public void shortGapsInsideASentenceDontCutIt() {
        List<float[]> got = feed(quiet(300), tone(800, 0.2f), quiet(300), tone(800, 0.2f), quiet(2000));
        assertEquals(1, got.size());
    }

    @Test
    public void twoSentencesWithAPauseAreTwoPhrases() {
        List<float[]> got = feed(quiet(300), tone(1500, 0.2f), quiet(2000), tone(1500, 0.2f), quiet(2000));
        assertEquals(2, got.size());
    }

    @Test
    public void aThinkingPauseEarlyInASentenceDoesntCutIt() {
        // owner 12-19: slow, choppy speech was cut into pieces at 0.65 s pauses
        List<float[]> got = feed(quiet(300), tone(1200, 0.2f), quiet(900), tone(1500, 0.2f), quiet(2000));
        assertEquals(1, got.size());
    }

    @Test
    public void theNeededPauseShrinksAsThePhraseGrowsAndWaitLongerAddsMore() {
        assertTrue(CallCutter.pauseFor(1000, 0) > CallCutter.pauseFor(4000, 0));
        assertTrue(CallCutter.pauseFor(4000, 0) > CallCutter.pauseFor(8000, 0));
        assertEquals(CallCutter.pauseFor(4000, 0) + CallCutter.LONGER_MS, CallCutter.pauseFor(4000, CallCutter.LONGER_MS));
    }

    @Test
    public void aClickIsDropped() {
        assertEquals(0, feed(quiet(300), tone(100, 0.3f), quiet(1000)).size());
    }

    @Test
    public void silenceGivesNothing() {
        assertEquals(0, feed(quiet(5000)).size());
    }

    @Test
    public void talkingWithoutPausingIsCutAt12Seconds() {
        List<float[]> got = feed(quiet(200), tone(13000, 0.2f));
        assertEquals(1, got.size());
        assertTrue(got.get(0).length / (double) R <= 12.3);
    }

    @Test
    public void theTalkBarCountsWhileSpeakingAndClearsAfter() {
        List<float[]> out = new ArrayList<>();
        CallCutter c = new CallCutter(out::add);
        c.samples(quiet(200), R);
        c.samples(tone(3000, 0.2f), R);
        assertTrue(c.talkMs() >= 2900);
        assertTrue(c.speaking());
        c.samples(quiet(1500), R);
        assertEquals(0, c.talkMs());
        assertEquals(1, out.size());
    }

    @Test
    public void theOtherPersonsVoiceFromTheSpeakerIsNotSpeech() {
        List<float[]> out = new ArrayList<>();
        CallCutter c = new CallCutter(out::add);
        float[] echo = tone(2000, 0.05f);   // their voice, quieter, picked up from this phone's speaker
        for (int i = 0; i < echo.length; i += 160) {
            c.playback(0.2f);   // what the speaker is playing
            c.samples(java.util.Arrays.copyOfRange(echo, i, i + 160), R);
        }
        c.samples(quiet(1000), R);
        assertEquals(0, out.size());
    }

    @Test
    public void flushEndsAHeldPhraseAtOnce() {
        List<float[]> out = new ArrayList<>();
        CallCutter c = new CallCutter(out::add);
        c.samples(tone(1500, 0.2f), R);
        c.flush();
        assertEquals(1, out.size());
        c.samples(tone(1500, 0.2f), R);
        c.drop();
        assertEquals(1, out.size());
    }

    @Test
    public void pcm48kStereoIsMixedAndResampledTo16k() {
        int n = 48000;   // one second
        byte[] pcm = new byte[n * 2 * 2];
        for (int i = 0; i < n; i++) {
            short v = (short) (0.2 * 32767 * Math.sin(2 * Math.PI * 220 * i / 48000.0));
            for (int ch = 0; ch < 2; ch++) {
                int k = (i * 2 + ch) * 2;
                pcm[k] = (byte) v;
                pcm[k + 1] = (byte) (v >> 8);
            }
        }
        List<float[]> out = new ArrayList<>();
        CallCutter c = new CallCutter(out::add);
        for (int off = 0; off < pcm.length; off += 480 * 4) c.pcm16(java.util.Arrays.copyOfRange(pcm, off, off + 480 * 4), 2, 48000);
        c.flush();
        assertEquals(1, out.size());
        int len = out.get(0).length;
        assertTrue("about 16,000 samples: " + len, len > 15500 && len <= 16100);
    }

    @Test
    public void rmsOfPcm() {
        byte[] pcm = new byte[]{0, 0x40, 0, (byte) 0xC0};   // +0.5, -0.5
        assertEquals(0.5f, CallCutter.rms16(pcm), 0.001f);
    }

    @Test
    public void readerSeesTheirOwnLanguageBig() {
        CallSession.Line l = new CallSession.Line("c1", false, true);
        l.said = "जेवण झालं का?";
        l.translated = "Have you eaten?";
        String[] en = CallActivity.readerFirst(l, false);
        assertEquals("Have you eaten?", en[0]);
        assertEquals("जेवण झालं का?", en[1]);
        String[] mr = CallActivity.readerFirst(l, true);
        assertEquals("जेवण झालं का?", mr[0]);
        assertEquals("Have you eaten?", mr[1]);
    }

    private static CallSession.Line line(String id, boolean mine, boolean marathi, String said, String translated, long at) {
        CallSession.Line l = new CallSession.Line(id, mine, marathi);
        l.said = said;
        l.translated = translated;
        l.saidAt = at;
        return l;
    }

    @Test
    public void theOtherLanguageNeverShowsWhileTranslating() {
        java.util.List<CallSession.Line> ls = new java.util.ArrayList<>();
        ls.add(line("c1", false, true, "जेवण झालं का?", "", 1000));
        assertEquals("", CallActivity.readerFirst(CallActivity.toShow(ls, false, 2000, false), false)[0]);   // first line: dots
        ls.get(0).translated = "Have you eaten?";
        ls.add(line("c2", false, true, "मी येतो", "", 5000));
        ls.add(line("c3", true, false, "ok", "", 5500));
        assertEquals("c1", CallActivity.toShow(ls, false, 6000, false).id);   // the last translated line stays up
        ls.get(1).translated = "I'm coming";
        assertEquals("c2", CallActivity.toShow(ls, false, 7000, false).id);
    }

    @Test
    public void aLineNobodyTranslatesIsGivenUp() {
        java.util.List<CallSession.Line> ls = new java.util.ArrayList<>();
        ls.add(line("c1", false, true, "हो", "Yes", 1000));
        ls.add(line("c2", false, true, "मी येतो", "", 5000));
        assertEquals("c1", CallActivity.toShow(ls, false, 24_999, false).id);
        CallSession.Line l = CallActivity.toShow(ls, false, 25_000, false);
        assertEquals("c2", l.id);
        assertTrue(CallActivity.gaveUp(l, 25_000, false));
        assertEquals("", CallActivity.readerFirst(l, false)[0]);   // still not the original words
        assertEquals("c1", CallActivity.toShow(ls, false, 25_000, true).id);   // Hard topic waits longer
    }

    @Test
    public void saidInTheReadersLanguageShowsAtOnce() {
        java.util.List<CallSession.Line> ls = new java.util.ArrayList<>();
        ls.add(line("c1", false, false, "Hello there", "", 1000));
        assertEquals("Hello there", CallActivity.readerFirst(CallActivity.toShow(ls, false, 1001, false), false)[0]);
    }

    @Test
    public void theOtherRecogniserOnlyWinsWhenItIsSurer() {
        assertTrue(CallPolicy.doubtful(-0.24));
        assertTrue(CallPolicy.doubtful(Double.NEGATIVE_INFINITY));
        assertFalse(CallPolicy.doubtful(-0.09));
        assertTrue(CallPolicy.otherWins(-0.33, -0.02));
        assertFalse(CallPolicy.otherWins(-0.22, -0.28));   // first one surer
        assertFalse(CallPolicy.otherWins(-0.9, -0.5));   // noise: neither is sure
        assertFalse(CallPolicy.otherWins(Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY));
        assertTrue(CallPolicy.otherWins(Double.NEGATIVE_INFINITY, -0.05));
    }

    @Test
    public void callsAreOneToOne() {
        Chat.Room r = new Chat.Room();
        r.members.add("me");
        r.members.add("maya");
        assertEquals("maya", ChatActivity.peerOf(r, "me"));
        r.kind = "group";
        assertNull(ChatActivity.peerOf(r, "me"));
        Chat.Room three = new Chat.Room();
        three.members.add("me");
        three.members.add("a");
        three.members.add("b");
        assertNull(ChatActivity.peerOf(three, "me"));
        assertNull(ChatActivity.peerOf(null, "me"));
    }

    @Test
    public void callIdsAreValidForTheRelay() {
        for (int i = 0; i < 50; i++) assertTrue(CallSignal.newCallId().matches("[A-Za-z0-9_-]{8,64}"));
    }

    @Test
    public void readingTimeGrowsWithLengthWithinLimits() {
        assertEquals(2000, CallFlow.readMs(""));
        assertEquals(2000, CallFlow.readMs(null));
        assertEquals(2000, CallFlow.readMs("हो"));
        long mid = CallFlow.readMs("I will come to Pune next month with the kids.");
        assertTrue(mid > 2000 && mid < 9000);
        StringBuilder longer = new StringBuilder();
        for (int i = 0; i < 400; i++) longer.append('a');
        assertEquals(9000, CallFlow.readMs(longer.toString()));
        assertTrue(CallFlow.readMs("a short one") < CallFlow.readMs("a much longer sentence that takes longer to read"));
    }

    @Test
    public void onlyKnownOneTapReplies() {
        assertTrue(CallFlow.REACTIONS.contains("ok"));
        assertTrue(CallFlow.REACTIONS.contains("again"));
        assertTrue(CallFlow.REACTIONS.contains("slow"));
        assertFalse(CallFlow.REACTIONS.contains("<b>"));
        assertEquals(3, CallFlow.REACTIONS.size());
    }

    // build 8 (A1, owner 12-19): "Translate offline only" is per person; "translate both sides" only when they accept
    @Test
    public void theirWordsReachClaudeOnlyWithTheirOkAndMine() {
        assertTrue(CallPolicy.theirWordsToClaude(true, true, false));    // both allow Claude
        assertFalse(CallPolicy.theirWordsToClaude(true, false, false));  // they use offline only, no offer accepted
        assertTrue(CallPolicy.theirWordsToClaude(true, false, true));    // they accepted my offer
        assertFalse(CallPolicy.theirWordsToClaude(false, true, true));   // I use offline only: this phone never calls Claude
        assertFalse(CallPolicy.theirWordsToClaude(false, false, false));
    }

    @Test
    public void onlyAPhoneWithoutClaudeIsAskedAboutAnOffer() {
        assertTrue(CallPolicy.askAboutOffer(false, false));
        assertFalse(CallPolicy.askAboutOffer(true, false));   // has its own Claude: declines quietly
        assertFalse(CallPolicy.askAboutOffer(false, true));   // already accepted
    }

    // build 8 (owner 12-19): call log lines in the chat
    @Test
    public void callLogCodeRoundTrips() {
        String c = CallLog.code(true, 245, false, "missed");
        assertEquals("v=1;s=245;out=0;r=missed", c);
        assertTrue(CallLog.video(c));
        assertTrue(CallLog.missed(c));
        assertEquals("245", CallLog.field(c, "s"));
        assertEquals("", CallLog.field(c, "nope"));
        assertFalse(CallLog.missed(CallLog.code(false, 10, true, "ok")));
        assertEquals("v=0;s=0;out=1;r=noanswer", CallLog.code(false, -5, true, "noanswer"));
    }

    @Test
    public void callLengthsReadNaturally() {
        assertEquals("45 s", CallLog.length(45, false));
        assertEquals("4 min", CallLog.length(245, false));
        assertEquals("1 h 5 min", CallLog.length(3900, false));
        assertEquals("4 मि.", CallLog.length(245, true));
    }

    @org.junit.Test
    public void candidateKindsNeverHoldAnAddress() {
        org.junit.Assert.assertEquals("host/udp/v4", CallPolicy.candKind("candidate:1 1 udp 2122260223 192.168.1.5 54321 typ host generation 0"));
        org.junit.Assert.assertEquals("relay/tcp/v4", CallPolicy.candKind("candidate:9 1 tcp 24 104.30.1.2 443 typ relay raddr 0.0.0.0 rport 0"));
        org.junit.Assert.assertEquals("srflx/udp/v6", CallPolicy.candKind("candidate:3 1 UDP 1686052607 2600:1014::1 4000 typ srflx raddr :: rport 0"));
        org.junit.Assert.assertEquals("host/udp/v4-100", CallPolicy.candKind("candidate:4 1 udp 2122 100.64.0.10 5000 typ host"));
        org.junit.Assert.assertEquals("?", CallPolicy.candKind(null));
    }
}

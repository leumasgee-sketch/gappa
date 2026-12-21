package nie.translator.rtranslator.chat;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** mr122: recogniser loops on room noise ("down, down, down…") are cut or dropped; real speech is left alone. */
public class CallLoopTest {
    @Test
    public void wholeCaptionLoopIsDropped() {
        assertEquals("", CallPolicy.collapseLoops("down, down, down, down, down, down, down, down, down, down, down, down."));
        assertEquals("", CallPolicy.collapseLoops("D and D and D and D and D and D and"));
    }

    @Test
    public void loopInsideSpeechIsCutToOne() {
        assertEquals("I said the the plan is fine", CallPolicy.collapseLoops("I said the the plan is fine"));
        assertEquals("we went down to the farm", CallPolicy.collapseLoops("we went down down down down down to the farm"));
    }

    @Test
    public void ordinaryRepeatsStay() {
        assertEquals("no no no, not today", CallPolicy.collapseLoops("no no no, not today"));
        assertEquals("हो हो हो", CallPolicy.collapseLoops("हो हो हो"));
        assertEquals("okay okay", CallPolicy.collapseLoops("okay okay"));
    }

    @Test
    public void marathiLoopIsDropped() {
        assertEquals("", CallPolicy.collapseLoops("आणि आणि आणि आणि आणि आणि"));
    }
}

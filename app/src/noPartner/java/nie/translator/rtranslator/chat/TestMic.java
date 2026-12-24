package nie.translator.rtranslator.chat;

import java.nio.ByteBuffer;

/** The empty stand-in for Gappa: recorded speech as the microphone and the pretend weak signal are in Gappa Test only. */
final class TestMic {
    static boolean on() {
        return false;
    }

    static void fill(ByteBuffer buf, int channels, int rate, int bytes) {
    }

    interface Sound {
        void heard(byte[] data, int channels, int rate);
    }

    static void deadMic(Sound s) {
    }

    static void played(float loud) {
    }

    static int[] net() {
        return null;
    }
}

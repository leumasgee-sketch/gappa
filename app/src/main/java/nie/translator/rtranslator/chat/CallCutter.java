package nie.translator.rtranslator.chat;

/**
 * mr115: turns the call's microphone audio into phrases for captions. Pure Java (no Android), for tests.
 *
 * Audio arrives as 16-bit PCM chunks (WebRTC records 10 ms at a time, usually 48 kHz mono). It is mixed to mono,
 * resampled to the speech model's 16 kHz, and cut at pauses (owner 12-19: phrase captions, not word by word,
 * because Marathi and English word order differ):
 *   - a phrase starts on speech (with a little audio from just before it);
 *   - it ends after a pause once it is at least MIN_MS long. Build 5 (owner 12-19):
 *     the pause needed depends on how long the phrase is so far (pauseFor): a short start needs a long pause (people stop
 *     to think mid-sentence), a long phrase a shorter one (so the other person can start reading); "Wait longer" adds more;
 *   - it is cut anyway at HARD_MS (the speaker is nudged to pause at about 8 s, see talkMs());
 *   - a "phrase" with under VOICED_MIN_MS of speech in it (a cough, a click) is dropped.
 * The other person's voice coming out of this phone's speaker is not counted as speech (echo guard).
 */
public final class CallCutter {
    public static final int RATE = 16000;
    static final int FRAME = 160;              // 10 ms at 16 kHz
    // mr122 (owner 12-20): VOICED_MIN_MS 300 -> 400, MIN_SPEECH 0.012 -> 0.02, noise x3 -> x4
    static final int PAUSE_MS = 650, MIN_MS = 900, LONGER_MS = 500, HARD_MS = 12000, VOICED_MIN_MS = 400, PRE_MS = 200;
    public static final int NUDGE_MS = 8000;   // the talk bar turns marigold: "pause so they can read"
    static final float MIN_SPEECH = 0.02f;    // RMS of a quiet voice close to the phone

    public interface Sink {
        void phrase(float[] audio16k);
    }

    private final Sink sink;
    // resampler state
    private double pos;          // position in input samples of the next output sample, relative to the current chunk
    private float last;          // the previous chunk's last sample (for interpolation across chunks)
    private boolean primed;
    // framing
    private final float[] frame = new float[FRAME];
    private int inFrame;
    // VAD state
    private float floor = 0.004f;
    private volatile float echo;  // recent loudness of the other person's voice from this phone's speaker
    private final float[] pre = new float[RATE * PRE_MS / 1000];
    private int preLen;
    private float[] phrase = new float[RATE * 4];
    private int len, voicedMs, quietMs;
    private boolean inPhrase;
    private volatile int talkMs;
    private volatile int extraMs;

    /** The quiet that ends a phrase that is phraseMs long so far (pure, tested). */
    static int pauseFor(int phraseMs, int extraMs) {
        // mr122 (owner 12-20): +300 ms each
        // (was 1300 / 1000 / 750)
        int base = phraseMs < 2500 ? 1600 : phraseMs < 6000 ? 1300 : 1050;
        return base + Math.max(0, extraMs);
    }

    /** "Wait longer before sending" (⋯ menu): extra quiet needed before a phrase ends. */
    public void setExtraPause(int ms) {
        extraMs = ms;
    }

    public CallCutter(Sink sink) {
        this.sink = sink;
    }

    /** Milliseconds of the phrase being spoken now (0 when quiet): the speaker's talk bar. */
    public int talkMs() {
        return talkMs;
    }

    public boolean speaking() {
        return inPhrase && voicedMs >= 150;
    }

    /** The other person's voice as played on this phone (RMS 0..1), for the echo guard. */
    public void playback(float rms) {
        echo = Math.max(rms, echo * 0.9f);
    }

    /** One chunk of 16-bit little-endian PCM from the microphone. */
    // review 12-19: the audio thread (pcm16/samples) and the screen (flush/drop) share the phrase state: one at a time
    public synchronized void pcm16(byte[] data, int channels, int rate) {
        if (data == null || channels < 1 || rate < 8000) return;
        int n = data.length / 2 / channels;
        float[] mono = new float[n];
        for (int i = 0; i < n; i++) {
            float sum = 0;
            for (int ch = 0; ch < channels; ch++) {
                int k = (i * channels + ch) * 2;
                sum += (short) ((data[k] & 0xff) | (data[k + 1] << 8)) / 32768f;
            }
            mono[i] = sum / channels;
        }
        samples(mono, rate);
    }

    /** Mono float samples at any rate: resampled to 16 kHz (linear) and fed on in 10 ms frames. */
    public synchronized void samples(float[] in, int rate) {
        if (in.length == 0) return;
        if (rate == RATE) {
            for (float v : in) push(v);
            return;
        }
        double step = (double) rate / RATE;
        if (!primed) {
            last = in[0];
            primed = true;
            pos = 0;
        }
        // positions are relative to the chunk: -1 is the previous chunk's last sample
        while (pos < in.length - 1 + 1e-9) {
            int i = (int) Math.floor(pos);
            double f = pos - i;
            float a = i < 0 ? last : in[i];
            float b = i + 1 < 0 ? last : in[Math.min(i + 1, in.length - 1)];
            push((float) (a + (b - a) * f));
            pos += step;
        }
        pos -= in.length;
        last = in[in.length - 1];
    }

    private void push(float v) {
        frame[inFrame++] = v;
        if (inFrame == FRAME) {
            inFrame = 0;
            frame(frame);
        }
    }

    private void frame(float[] f) {
        double e = 0;
        for (float v : f) e += v * v;
        float rms = (float) Math.sqrt(e / f.length);
        // the noise floor follows the quietest level quickly and rises only slowly
        floor = rms < floor ? Math.max(0.0005f, floor * 0.7f + rms * 0.3f) : Math.min(0.05f, floor * 1.002f);
        float threshold = Math.max(MIN_SPEECH, floor * 4f);
        float ec = echo;
        echo = ec * 0.97f;
        boolean speech = rms > threshold && rms > ec * 0.6f;
        if (!inPhrase) {
            if (speech) {
                inPhrase = true;
                len = 0;
                voicedMs = 10;
                quietMs = 0;
                append(pre, preLen);   // the start of the first word
                append(f, f.length);
                talkMs = 10;
            } else {
                keepPre(f);
            }
            return;
        }
        append(f, f.length);
        int ms = len * 1000 / RATE;
        talkMs = ms;
        if (speech) {
            voicedMs += 10;
            quietMs = 0;
        } else {
            quietMs += 10;
        }
        int pause = pauseFor(ms - quietMs, extraMs);
        if (quietMs >= pause && ms >= MIN_MS) end(true);
        else if (quietMs >= PAUSE_MS && voicedMs < VOICED_MIN_MS) end(false);   // a click: drop it soon
        else if (ms >= HARD_MS) end(true);
    }

    /** Ends the phrase now (hold-to-talk released, mute, call ending). */
    public synchronized void flush() {
        if (inPhrase) end(true);
    }

    /** Drops what was being spoken (muted mid-phrase). */
    public synchronized void drop() {
        if (inPhrase) end(false);
    }

    private void end(boolean keep) {
        inPhrase = false;
        talkMs = 0;
        preLen = 0;
        if (keep && voicedMs >= VOICED_MIN_MS && len > 0) {
            int trim = Math.max(0, quietMs - 150) * RATE / 1000;   // most of the closing silence
            int n = Math.max(1, len - trim);
            float[] out = new float[n];
            System.arraycopy(phrase, 0, out, 0, n);
            sink.phrase(out);
        }
        len = 0;
        voicedMs = 0;
        quietMs = 0;
    }

    private void append(float[] src, int n) {
        if (len + n > phrase.length) {
            float[] bigger = new float[Math.max(phrase.length * 2, len + n)];
            System.arraycopy(phrase, 0, bigger, 0, len);
            phrase = bigger;
        }
        System.arraycopy(src, 0, phrase, len, n);
        len += n;
    }

    private void keepPre(float[] f) {
        if (preLen + f.length > pre.length) {
            int drop = preLen + f.length - pre.length;
            System.arraycopy(pre, drop, pre, 0, preLen - drop);
            preLen -= drop;
        }
        System.arraycopy(f, 0, pre, preLen, f.length);
        preLen += f.length;
    }

    /** RMS of 16-bit PCM (the playback side, for the echo guard). */
    public static float rms16(byte[] data) {
        if (data == null || data.length < 2) return 0;
        double e = 0;
        int n = data.length / 2;
        for (int i = 0; i < n; i++) {
            float v = (short) ((data[2 * i] & 0xff) | (data[2 * i + 1] << 8)) / 32768f;
            e += v * v;
        }
        return (float) Math.sqrt(e / n);
    }
}

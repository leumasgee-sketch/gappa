package nie.translator.rtranslator.clips;

import java.util.ArrayList;
import java.util.List;

/**
 * mr21: plain-Java audio helpers for shared voice clips: mono mix, resampling to the recognisers'
 * 16 kHz, and splitting long clips at quiet moments (the recognisers were tuned on pieces of up to
 * about 30 s, the length the mic used to send).
 */
public final class ClipAudio {
    public static final int RATE = 16000;
    public static final int MAX_PIECE_S = 15;
    public static final int MIN_PIECE_S = 4;

    private ClipAudio() {
    }

    /** Interleaved samples (any channel count) to mono. */
    public static float[] toMono(float[] interleaved, int channels) {
        if (channels <= 1) return interleaved;
        int n = interleaved.length / channels;
        float[] out = new float[n];
        for (int i = 0; i < n; i++) {
            float s = 0;
            for (int c = 0; c < channels; c++) s += interleaved[i * channels + c];
            out[i] = s / channels;
        }
        return out;
    }

    /** Windowed-sinc (Blackman) resampler with an anti-alias cut-off at 95 % of the lower Nyquist. */
    public static float[] resample(float[] in, int inRate, int outRate) {
        if (inRate == outRate || in.length == 0) return in;
        final int halfZeros = 16;
        if (inRate % outRate == 0) return decimate(in, inRate / outRate, halfZeros);
        double step = (double) inRate / outRate;                 // input samples per output sample
        double scale = Math.min(1.0, (double) outRate / inRate) * 0.95;
        double reach = halfZeros / scale;                         // input samples each side
        int outLen = (int) Math.floor(in.length / step);
        float[] out = new float[outLen];
        for (int n = 0; n < outLen; n++) {
            double center = n * step;
            int k0 = (int) Math.ceil(center - reach);
            int k1 = (int) Math.floor(center + reach);
            if (k0 < 0) k0 = 0;
            if (k1 > in.length - 1) k1 = in.length - 1;
            double sum = 0, wsum = 0;
            for (int k = k0; k <= k1; k++) {
                double x = (center - k) * scale;
                double sinc = x == 0 ? 1.0 : Math.sin(Math.PI * x) / (Math.PI * x);
                double u = (x / halfZeros + 1) / 2;               // 0..1 across the window
                double w = 0.42 - 0.5 * Math.cos(2 * Math.PI * u) + 0.08 * Math.cos(4 * Math.PI * u);
                double h = sinc * w;
                sum += in[k] * h;
                wsum += h;
            }
            out[n] = wsum == 0 ? 0f : (float) (sum / wsum);
        }
        return out;
    }

    /** Fast path for whole-number ratios (Opus decodes at 48 kHz: 48000 / 16000 = 3): one fixed filter. */
    private static float[] decimate(float[] in, int factor, int halfZeros) {
        double scale = 0.95 / factor;
        int reach = (int) Math.floor(halfZeros / scale);
        float[] taps = new float[2 * reach + 1];
        double sumTaps = 0;
        for (int k = -reach; k <= reach; k++) {
            double x = k * scale;
            double sinc = x == 0 ? 1.0 : Math.sin(Math.PI * x) / (Math.PI * x);
            double u = (x / halfZeros + 1) / 2;
            double w = 0.42 - 0.5 * Math.cos(2 * Math.PI * u) + 0.08 * Math.cos(4 * Math.PI * u);
            taps[k + reach] = (float) (sinc * w);
            sumTaps += sinc * w;
        }
        for (int i = 0; i < taps.length; i++) taps[i] /= (float) sumTaps;
        int outLen = in.length / factor;
        float[] out = new float[outLen];
        for (int n = 0; n < outLen; n++) {
            int c = n * factor;
            float acc = 0;
            int k0 = Math.max(-reach, -c), k1 = Math.min(reach, in.length - 1 - c);
            for (int k = k0; k <= k1; k++) acc += in[c + k] * taps[k + reach];
            out[n] = acc;
        }
        return out;
    }

    /**
     * Splits 16 kHz audio into pieces at pauses: a cut goes in the middle of the first pause of at
     * least 0.3 s once a piece is MIN_PIECE_S long; a piece that reaches MAX_PIECE_S without a pause
     * is cut at its quietest 200 ms. Short pieces gave the 600M recogniser far fewer dropped phrases
     * than 18 to 24 s pieces in the cloud test (2026-12-10).
     */
    public static List<float[]> split(float[] audio) {
        List<float[]> pieces = new ArrayList<>();
        final int frame = RATE / 50;                       // 20 ms
        int frames = audio.length / frame;
        if (audio.length <= MAX_PIECE_S * RATE || frames < 10) {
            pieces.add(audio);
            return pieces;
        }
        double[] db = new double[frames];
        for (int f = 0; f < frames; f++) {
            double e = 1e-10;
            for (int i = f * frame; i < (f + 1) * frame; i++) e += audio[i] * audio[i];
            db[f] = 10 * Math.log10(e / frame);
        }
        double[] sorted = db.clone();
        java.util.Arrays.sort(sorted);
        double floor = sorted[frames / 10], loud = sorted[(int) (frames * 0.9)];
        double quiet = Math.max(floor + 6, loud - 25);       // below this a frame counts as pause
        int minF = MIN_PIECE_S * 50, maxF = MAX_PIECE_S * 50, pauseF = 15;
        int start = 0, run = 0;
        for (int f = 0; f < frames; f++) {
            run = db[f] < quiet ? run + 1 : 0;
            int len = f - start;
            if (len >= minF && run >= pauseF && (f + 1 >= frames || db[f + 1] >= quiet)) {
                int cut = f - run / 2;
                pieces.add(java.util.Arrays.copyOfRange(audio, start * frame, cut * frame));
                start = cut;
                run = 0;
            } else if (len >= maxF) {
                int best = start + minF;
                double bestE = Double.MAX_VALUE;
                for (int g = start + minF; g + 10 <= f; g++) {
                    double e = 0;
                    for (int k = g; k < g + 10; k++) e += db[k];
                    if (e < bestE) {
                        bestE = e;
                        best = g + 5;
                    }
                }
                pieces.add(java.util.Arrays.copyOfRange(audio, start * frame, best * frame));
                start = best;
                run = 0;
            }
        }
        if (audio.length - start * frame > RATE / 4) pieces.add(java.util.Arrays.copyOfRange(audio, start * frame, audio.length));
        else if (!pieces.isEmpty()) {
            float[] last = pieces.remove(pieces.size() - 1);
            pieces.add(java.util.Arrays.copyOfRange(audio, audio.length - last.length - (audio.length - start * frame), audio.length));
        }
        return pieces;
    }

    /** Peak normalisation to about -3 dBFS when the clip is quiet (WhatsApp clips are often low). */
    public static float[] normalise(float[] a) {
        float peak = 0;
        for (float v : a) peak = Math.max(peak, Math.abs(v));
        if (peak <= 0 || peak >= 0.5f) return a;
        float g = Math.min(8f, 0.7f / peak);
        float[] out = new float[a.length];
        for (int i = 0; i < a.length; i++) out[i] = a[i] * g;
        return out;
    }
}

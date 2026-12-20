package nie.translator.rtranslator.clips;

import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;

/**
 * mr21: decodes a shared voice clip (WhatsApp sends Ogg Opus; MP3, AAC/M4A and WAV also work)
 * with Android's own decoders, then mixes to mono and resamples to 16 kHz.
 */
public final class ClipDecoder {
    public static final int MAX_SECONDS = 600;
    /**
     * mr113 (review H3): the most mono samples kept while decoding (48 MB of floats). The old code kept every
     * channel at the file's own rate and doubled its buffer as it grew: ten minutes of 48 kHz stereo came to
     * 220 MB plus a 350 MB doubling plus copies, enough to get Gappa killed on a 3-4 GB phone. Now channels are
     * mixed down as they are decoded and the buffer never passes this size: 10 minutes of a 16 kHz voice note
     * (what WhatsApp sends), a little over 4 minutes of 44.1/48 kHz audio. Longer clips are cut there and
     * {@link #lastTruncated} says so, so the screen can tell the person.
     */
    static final int MAX_MONO_SAMPLES = 12_000_000;
    /** True when the last decode on this thread stopped at the limit before the clip's end. */
    private static final ThreadLocal<Boolean> truncated = new ThreadLocal<>();

    public static boolean lastTruncated() {
        return Boolean.TRUE.equals(truncated.get());
    }

    /** The most mono samples to keep for audio at this rate: MAX_SECONDS of it, within MAX_MONO_SAMPLES. */
    static int capFor(int rate) {
        return (int) Math.min((long) MAX_SECONDS * Math.max(1, rate), MAX_MONO_SAMPLES);
    }

    private ClipDecoder() {
    }

    public static float[] decode(File file) throws IOException {
        truncated.set(false);
        MediaExtractor ex = new MediaExtractor();
        MediaCodec codec = null;
        try {
            ex.setDataSource(file.getAbsolutePath());
            int track = -1;
            MediaFormat format = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    track = i;
                    format = f;
                    break;
                }
            }
            if (track < 0) throw new IOException("no audio track");
            ex.selectTrack(track);
            int rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE);
            int channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
            int encoding = AudioFormat.ENCODING_PCM_16BIT;
            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME));
            codec.configure(format, null, null, 0);
            codec.start();
            // sized from the clip's stated length when it has one, so a normal clip never needs to grow
            long durUs = format.containsKey(MediaFormat.KEY_DURATION) ? format.getLong(MediaFormat.KEY_DURATION) : 0;
            long guess = durUs > 0 ? durUs * rate / 1_000_000L + rate : 48000L * 30;
            float[] out = new float[(int) Math.max(16000, Math.min(guess, capFor(rate)))];
            int n = 0;
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false, outputDone = false;
            long idleLoops = 0;
            while (!outputDone) {
                if (!inputDone) {
                    int in = codec.dequeueInputBuffer(10000);
                    if (in >= 0) {
                        ByteBuffer buf = codec.getInputBuffer(in);
                        int size = buf == null ? -1 : ex.readSampleData(buf, 0);
                        if (size < 0) {
                            codec.queueInputBuffer(in, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            codec.queueInputBuffer(in, 0, size, ex.getSampleTime(), 0);
                            ex.advance();
                        }
                    }
                }
                int o = codec.dequeueOutputBuffer(info, 10000);
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat of = codec.getOutputFormat();
                    rate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    if (of.containsKey(MediaFormat.KEY_PCM_ENCODING)) encoding = of.getInteger(MediaFormat.KEY_PCM_ENCODING);
                } else if (o >= 0) {
                    idleLoops = 0;
                    ByteBuffer ob = codec.getOutputBuffer(o);
                    if (ob != null && info.size > 0) {
                        ob.position(info.offset);
                        ob.limit(info.offset + info.size);
                        ByteBuffer b = ob.slice().order(ByteOrder.nativeOrder());
                        // mixed down to mono here, one frame at a time: only mono is ever kept
                        final int ch = Math.max(1, channels);
                        final int cap = capFor(rate);
                        int frames;
                        if (encoding == AudioFormat.ENCODING_PCM_FLOAT) {
                            FloatBuffer fb = b.asFloatBuffer();
                            frames = Math.min(fb.remaining() / ch, cap - n);
                            out = ensure(out, n + frames, cap);
                            for (int i = 0; i < frames; i++) {
                                float sum = 0;
                                for (int c = 0; c < ch; c++) sum += fb.get(i * ch + c);
                                out[n + i] = sum / ch;
                            }
                            if (fb.remaining() / ch > frames) truncated.set(true);
                        } else {
                            ShortBuffer sb = b.asShortBuffer();
                            frames = Math.min(sb.remaining() / ch, cap - n);
                            out = ensure(out, n + frames, cap);
                            for (int i = 0; i < frames; i++) {
                                float sum = 0;
                                for (int c = 0; c < ch; c++) sum += sb.get(i * ch + c) / 32768f;
                                out[n + i] = sum / ch;
                            }
                            if (sb.remaining() / ch > frames) truncated.set(true);
                        }
                        n += frames;
                        if (n >= cap) {
                            if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) == 0) truncated.set(true);
                            outputDone = true;
                        }
                    }
                    codec.releaseOutputBuffer(o, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true;
                } else if (inputDone && ++idleLoops > 300) {
                    outputDone = true;   // decoder stalled: keep what we have
                }
            }
            float[] mono = n == out.length ? out : java.util.Arrays.copyOf(out, n);
            out = null;
            return ClipAudio.resample(mono, rate, ClipAudio.RATE);
        } finally {
            if (codec != null) {
                try {
                    codec.stop();
                } catch (Exception ignored) {
                }
                codec.release();
            }
            ex.release();
        }
    }

    /** Grows by half (not double), never past cap. */
    static float[] ensure(float[] a, int size, int cap) {
        if (size <= a.length) return a;
        return java.util.Arrays.copyOf(a, (int) Math.min(cap, Math.max(size, a.length + (long) a.length / 2)));
    }
}

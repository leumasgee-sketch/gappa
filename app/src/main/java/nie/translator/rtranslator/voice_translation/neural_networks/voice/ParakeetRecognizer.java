/*
 * Copyright 2026 RTranslator Marathi contributors
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */

package nie.translator.rtranslator.voice_translation.neural_networks.voice;

import android.content.Context;
import android.content.res.AssetManager;
import android.util.Log;

import org.json.JSONArray;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;

/**
 * mr19: English speech recognition with NVIDIA Parakeet TDT 0.6B v2 (CC-BY-4.0), int8 ONNX export from
 * sherpa-onnx (encoder, decoder = prediction network, joiner). Replaces Whisper small for English: about
 * 30 % fewer word errors on table-mic meeting speech and several times faster. Whisper stays as the
 * fallback when these files are missing.
 *
 * Features follow the NeMo preprocessor: pre-emphasis 0.97, 25 ms Hann window centred in a 512 FFT,
 * 10 ms hop, zero padding, power spectrum, 128 Slaney mel bands, log(x + 2^-24), per-feature
 * normalisation over the valid frames. Decoding is greedy TDT: every joiner call predicts a token and
 * how many encoder frames to skip (0-4).
 */
public class ParakeetRecognizer {
    public static final String LANGUAGE_CODE = "en";
    private static final String TAG = "Parakeet";
    private static final String ASSET_DIR = "parakeet_en";
    public static final String[] FILES = {"encoder.int8.onnx", "decoder.int8.onnx", "joiner.int8.onnx", "tokens.txt",
            "mel_filters_128.json", "hann_400.json"};
    private static final int N_FFT = 512;
    private static final int HOP = 160;
    private static final int N_MELS = 128;
    private static final int N_BINS = N_FFT / 2 + 1;
    private static final float PREEMPH = 0.97f;
    private static final double LOG_GUARD = Math.pow(2, -24);
    private static final int ENC_DIM = 1024;
    private static final int PRED_DIM = 640;
    private static final int PRED_LAYERS = 2;
    private static final int[] DURATIONS = {0, 1, 2, 3, 4};
    private static final int MAX_SYMBOLS_PER_FRAME = 10;

    private final OrtEnvironment env;
    private final OrtSession encoder, decoder, joiner;
    private final String[] vocab;
    private final int blankId;
    private final float[] window = new float[N_FFT];
    private final float[][] melFilters;   // [N_BINS][N_MELS]
    private final int[] bitReverse = new int[N_FFT];
    private final double[] cosTable = new double[N_FFT / 2];
    private final double[] sinTable = new double[N_FFT / 2];

    /** Returns null when the model is not bundled or fails to load (the app then uses Whisper for English). */
    public static ParakeetRecognizer create(Context context, OrtEnvironment env) {
        try {
            File dir = prepareFiles(context);
            if (dir == null) {
                Log.w(TAG, "Parakeet not bundled; using Whisper for English");
                return null;
            }
            long start = System.currentTimeMillis();
            ParakeetRecognizer r = new ParakeetRecognizer(env, dir);
            Log.i("performance", "Parakeet loaded in " + (System.currentTimeMillis() - start) + "ms");
            return r;
        } catch (Throwable t) {
            Log.e(TAG, "Could not load Parakeet; using Whisper for English", t);
            nie.translator.rtranslator.tools.ModelStore.loadFailed(ASSET_DIR, t);
            return null;
        }
    }

    private static File prepareFiles(Context context) throws IOException {
        AssetManager assets = context.getAssets();
        String[] listed = assets.list(ASSET_DIR);
        File dir = new File(context.getFilesDir(), ASSET_DIR);
        java.util.List<String> bundled = listed != null ? java.util.Arrays.asList(listed) : java.util.Collections.<String>emptyList();
        if (!bundled.containsAll(java.util.Arrays.asList(FILES))) {
            return allPresent(dir) ? dir : null;
        }
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("Cannot create " + dir);
        }
        for (String name : FILES) {
            File out = new File(dir, name);
            long expected = assetLength(assets, ASSET_DIR + "/" + name);
            if (out.isFile() && (expected < 0 || out.length() == expected)) {
                continue;
            }
            File tmp = new File(dir, name + ".tmp");
            try (InputStream in = assets.open(ASSET_DIR + "/" + name); OutputStream os = new FileOutputStream(tmp)) {
                byte[] buffer = new byte[1 << 16];
                int n;
                while ((n = in.read(buffer)) != -1) {
                    os.write(buffer, 0, n);
                }
            }
            if (out.exists()) {
                out.delete();
            }
            if (!tmp.renameTo(out)) {
                throw new IOException("Cannot move " + tmp + " to " + out);
            }
        }
        return allPresent(dir) ? dir : null;
    }

    private static long assetLength(AssetManager assets, String path) {
        try (android.content.res.AssetFileDescriptor fd = assets.openFd(path)) {
            return fd.getLength();
        } catch (IOException e) {
            return -1;
        }
    }

    private static boolean allPresent(File dir) {
        for (String name : FILES) {
            if (!new File(dir, name).isFile()) {
                return false;
            }
        }
        return true;
    }

    private ParakeetRecognizer(OrtEnvironment env, File dir) throws IOException, OrtException, org.json.JSONException {
        this.env = env;
        ArrayList<String> tokens = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(new java.io.FileInputStream(new File(dir, "tokens.txt")), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isEmpty()) continue;
                int space = line.lastIndexOf(' ');
                tokens.add(space > 0 ? line.substring(0, space) : line);
            }
        }
        vocab = tokens.toArray(new String[0]);
        blankId = vocab.length - 1;   // "<blk>" is the last entry

        JSONArray win = new JSONArray(readText(new File(dir, "hann_400.json")));
        int offset = (N_FFT - win.length()) / 2;
        for (int i = 0; i < win.length(); i++) {
            window[offset + i] = (float) win.getDouble(i);
        }
        JSONArray mel = new JSONArray(readText(new File(dir, "mel_filters_128.json")));
        if (mel.length() != N_BINS) {
            throw new IOException("Unexpected mel filter shape: " + mel.length());
        }
        melFilters = new float[N_BINS][N_MELS];
        for (int b = 0; b < N_BINS; b++) {
            JSONArray row = mel.getJSONArray(b);
            for (int m = 0; m < N_MELS; m++) {
                melFilters[b][m] = (float) row.getDouble(m);
            }
        }
        int bits = Integer.numberOfTrailingZeros(N_FFT);
        for (int i = 0; i < N_FFT; i++) {
            bitReverse[i] = Integer.reverse(i) >>> (32 - bits);
        }
        for (int i = 0; i < N_FFT / 2; i++) {
            cosTable[i] = Math.cos(2 * Math.PI * i / N_FFT);
            sinTable[i] = Math.sin(2 * Math.PI * i / N_FFT);
        }

        OrtSession.SessionOptions options = new OrtSession.SessionOptions();
        options.setCPUArenaAllocator(false);
        options.setMemoryPatternOptimization(false);
        options.addConfigEntry("session.intra_op.allow_spinning", "0");
        OrtSession.SessionOptions small = new OrtSession.SessionOptions();
        small.setIntraOpNumThreads(1);
        small.addConfigEntry("session.intra_op.allow_spinning", "0");
        OrtSession enc = env.createSession(new File(dir, "encoder.int8.onnx").getPath(), options);
        OrtSession dec = null;
        try {
            dec = env.createSession(new File(dir, "decoder.int8.onnx").getPath(), small);
            joiner = env.createSession(new File(dir, "joiner.int8.onnx").getPath(), small);
        } catch (OrtException | RuntimeException e) {
            enc.close();
            if (dec != null) dec.close();
            throw e;
        }
        encoder = enc;
        decoder = dec;
    }

    private static String readText(File file) throws IOException {
        try (InputStream in = new java.io.FileInputStream(file)) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[1 << 14];
            int n;
            while ((n = in.read(buffer)) != -1) {
                out.write(buffer, 0, n);
            }
            return out.toString("UTF-8");
        }
    }

    /** Text plus the mean log-probability of the emitted tokens (higher = more sure). */
    public static class Result {
        public final String text;
        public final double score;

        Result(String text, double score) {
            this.text = text;
            this.score = score;
        }
    }

    private boolean closed;

    /** mr57: gives the model's memory back (idle unload). The object can't be used afterwards. */
    public synchronized void close() {
        if (closed) return;
        closed = true;
        for (OrtSession x : new OrtSession[]{encoder, decoder, joiner}) {
            if (x == null) continue;
            try {
                x.close();
            } catch (OrtException | RuntimeException ignored) {
            }
        }
    }

    /** Transcribes 16 kHz mono float audio. */
    public synchronized Result transcribe(float[] audio) throws OrtException {
        long start = System.currentTimeMillis();
        int frames = 1 + audio.length / HOP;
        int valid = Math.max(1, Math.min(frames, audio.length / HOP));
        float[] features = computeFeatures(audio, frames, valid);
        Map<String, OnnxTensor> inputs = new HashMap<>();
        float[][] enc;
        try (OnnxTensor signal = OnnxTensor.createTensor(env, FloatBuffer.wrap(features), new long[]{1, N_MELS, frames});
             OnnxTensor length = OnnxTensor.createTensor(env, LongBuffer.wrap(new long[]{valid}), new long[]{1})) {
            inputs.put("audio_signal", signal);
            inputs.put("length", length);
            try (OrtSession.Result result = encoder.run(inputs)) {
                float[][][] out = (float[][][]) result.get(0).getValue();   // [1, 1024, T]
                long[] encLen = (long[]) result.get(1).getValue();
                int t = (int) Math.min(out[0][0].length, encLen[0]);
                enc = new float[t][ENC_DIM];
                for (int d = 0; d < ENC_DIM; d++) {
                    float[] row = out[0][d];
                    for (int f = 0; f < t; f++) {
                        enc[f][d] = row[f];
                    }
                }
            }
        }
        Result r = decodeTdt(enc);
        Log.i("performance", "Parakeet: " + (audio.length / 16) + "ms of audio in " + (System.currentTimeMillis() - start) + "ms");
        return r;
    }

    private Result decodeTdt(float[][] enc) throws OrtException {
        float[] h = new float[PRED_LAYERS * PRED_DIM];
        float[] c = new float[PRED_LAYERS * PRED_DIM];
        float[] g = predict(blankId, h, c);
        StringBuilder text = new StringBuilder();
        double scoreSum = 0;
        int emitted = 0;
        int t = 0;
        int symbolsThisFrame = 0;
        while (t < enc.length) {
            float[] logits = joint(enc[t], g);
            int best = 0;
            for (int i = 1; i <= blankId; i++) {
                if (logits[i] > logits[best]) best = i;
            }
            int bestDur = 0;
            for (int i = 1; i < DURATIONS.length; i++) {
                if (logits[blankId + 1 + i] > logits[blankId + 1 + bestDur]) bestDur = i;
            }
            int skip = DURATIONS[bestDur];
            if (best != blankId) {
                // log-softmax over the token part for a confidence score
                double max = logits[best];
                double sum = 0;
                for (int i = 0; i <= blankId; i++) sum += Math.exp(logits[i] - max);
                scoreSum += -Math.log(sum);
                emitted++;
                if (best > 0) text.append(vocab[best]);   // 0 is <unk>
                g = predict(best, h, c);
                symbolsThisFrame++;
            }
            if (skip > 0) {
                symbolsThisFrame = 0;
            }
            if (symbolsThisFrame >= MAX_SYMBOLS_PER_FRAME) {
                symbolsThisFrame = 0;
                skip = 1;
            }
            if (best == blankId && skip == 0) {
                symbolsThisFrame = 0;
                skip = 1;
            }
            t += skip;
        }
        String result = text.toString().replace('▁', ' ').trim().replaceAll(" +", " ");
        return new Result(result, emitted > 0 ? scoreSum / emitted : Double.NEGATIVE_INFINITY);
    }

    /** One prediction-network step; h and c ([2, 640] each) are updated in place. */
    private float[] predict(int token, float[] h, float[] c) throws OrtException {
        Map<String, OnnxTensor> in = new HashMap<>();
        try (OnnxTensor tokenTensor = OnnxTensor.createTensor(env, IntBuffer.wrap(new int[]{token}), new long[]{1, 1});
             OnnxTensor lenTensor = OnnxTensor.createTensor(env, IntBuffer.wrap(new int[]{1}), new long[]{1});
             OnnxTensor hTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(h), new long[]{PRED_LAYERS, 1, PRED_DIM});
             OnnxTensor cTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(c), new long[]{PRED_LAYERS, 1, PRED_DIM})) {
            in.put("targets", tokenTensor);
            in.put("target_length", lenTensor);
            in.put("states.1", hTensor);
            in.put("onnx::Slice_3", cTensor);
            try (OrtSession.Result out = decoder.run(in)) {
                float[][][] o = (float[][][]) out.get(0).getValue();   // [1, 640, 1]
                float[] g = new float[PRED_DIM];
                for (int d = 0; d < PRED_DIM; d++) g[d] = o[0][d][0];
                float[][][] hNew = (float[][][]) out.get(2).getValue();
                float[][][] cNew = (float[][][]) out.get(3).getValue();
                for (int l = 0; l < PRED_LAYERS; l++) {
                    System.arraycopy(hNew[l][0], 0, h, l * PRED_DIM, PRED_DIM);
                    System.arraycopy(cNew[l][0], 0, c, l * PRED_DIM, PRED_DIM);
                }
                return g;
            }
        }
    }

    private float[] joint(float[] encoderFrame, float[] g) throws OrtException {
        Map<String, OnnxTensor> in = new HashMap<>();
        try (OnnxTensor fTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(encoderFrame), new long[]{1, ENC_DIM, 1});
             OnnxTensor gTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(g), new long[]{1, PRED_DIM, 1})) {
            in.put("encoder_outputs", fTensor);
            in.put("decoder_outputs", gTensor);
            try (OrtSession.Result out = joiner.run(in)) {
                return ((float[][][][]) out.get(0).getValue())[0][0][0];
            }
        }
    }

    /** Features as [N_MELS][frames], row-major; frames at or after valid are zero (NeMo pad value). */
    private float[] computeFeatures(float[] audio, int frames, int valid) {
        int pad = N_FFT / 2;
        float[] padded = new float[audio.length + 2 * pad];
        if (audio.length > 0) {
            padded[pad] = audio[0];
            for (int i = 1; i < audio.length; i++) {
                padded[pad + i] = audio[i] - PREEMPH * audio[i - 1];
            }
        }
        float[] features = new float[N_MELS * frames];
        double[] re = new double[N_FFT];
        double[] im = new double[N_FFT];
        float[] power = new float[N_BINS];
        for (int f = 0; f < frames; f++) {
            int base = f * HOP;
            for (int i = 0; i < N_FFT; i++) {
                int idx = base + i;
                re[i] = idx < padded.length ? padded[idx] * window[i] : 0;
                im[i] = 0;
            }
            fft(re, im);
            for (int b = 0; b < N_BINS; b++) {
                power[b] = (float) (re[b] * re[b] + im[b] * im[b]);
            }
            for (int m = 0; m < N_MELS; m++) {
                double sum = 0;
                for (int b = 0; b < N_BINS; b++) {
                    float w = melFilters[b][m];
                    if (w != 0f) sum += power[b] * w;
                }
                features[m * frames + f] = (float) Math.log(sum + LOG_GUARD);
            }
        }
        int n = Math.max(2, valid);
        for (int m = 0; m < N_MELS; m++) {
            int row = m * frames;
            double mean = 0;
            for (int f = 0; f < n && f < frames; f++) mean += features[row + f];
            mean /= n;
            double var = 0;
            for (int f = 0; f < n && f < frames; f++) {
                double d = features[row + f] - mean;
                var += d * d;
            }
            double std = Math.sqrt(var / (n - 1)) + 1e-5;
            for (int f = 0; f < frames; f++) {
                features[row + f] = f < valid ? (float) ((features[row + f] - mean) / std) : 0f;
            }
        }
        return features;
    }

    private void fft(double[] re, double[] im) {
        int n = N_FFT;
        for (int i = 0; i < n; i++) {
            int j = bitReverse[i];
            if (j > i) {
                double t = re[i]; re[i] = re[j]; re[j] = t;
                t = im[i]; im[i] = im[j]; im[j] = t;
            }
        }
        for (int size = 2; size <= n; size <<= 1) {
            int half = size >> 1;
            int step = n / size;
            for (int start = 0; start < n; start += size) {
                for (int k = 0; k < half; k++) {
                    double cs = cosTable[k * step];
                    double sn = -sinTable[k * step];
                    int a = start + k;
                    int b = a + half;
                    double tr = re[b] * cs - im[b] * sn;
                    double ti = re[b] * sn + im[b] * cs;
                    re[b] = re[a] - tr;
                    im[b] = im[a] - ti;
                    re[a] += tr;
                    im[a] += ti;
                }
            }
        }
    }
}

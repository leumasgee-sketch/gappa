/*
 * RTranslator Marathi (mr5): Marathi speech recognition with AI4Bharat IndicConformer.
 *
 * Model: per-language CTC export of AI4Bharat IndicConformer (MIT), packaged as ONNX by
 * nmukthap/vertexvoice-indic (Apache-2.0), files under "mr/". The files are downloaded by the
 * Gradle task "downloadIndicMarathi" into app/src/main/assets/indic_mr and copied to internal
 * storage on first start, so recognition runs fully offline.
 *
 * Feature extraction mirrors NeMo's AudioToMelSpectrogramPreprocessor: 16 kHz audio,
 * pre-emphasis 0.97, 512-point FFT, 400-sample window (hanning_window.json), 160-sample hop,
 * centred frames with zero padding, power spectrum, 80 mel bins (mel_filters.json),
 * log(x + 2^-24) and per-feature normalisation. This was checked against FLEURS Marathi clips.
 *
 * mr11: RNNT decoding. The same model also has an RNNT (transducer) decoder, which the CTC export
 * leaves out. On 400 IndicVoices Marathi clips it cut word errors from 19.4 % to 17.9 % (conversation
 * 26.3 % to 24.3 %) with the same encoder. The committed files in assets/indic_mr_rnnt are:
 * model.int8.opt.rnnt.onnx (the vertexvoice graph, unchanged except that it also outputs the encoder
 * states; it reads the same model.int8.opt.onnx.data), and three small int8 parts exported from
 * ai4bharat/indicconformer_stt_mr_hybrid_rnnt_large (MIT): rnnt_enc (encoder projection),
 * rnnt_pred (prediction network, an LSTM written as matrix products) and rnnt_joint (Marathi output
 * head with log-softmax). If any of them is missing or fails, CTC decoding is used as before.
 *
 * mr17: the bigger AI4Bharat IndicConformer 600M multilingual model (MIT) is used when its files are
 * in assets/indic_mr600 (not in git; from the mr17 model pack). Its encoder was shrunk to int8 with
 * per-channel weights on the matrix products (656 MB); the 1x1 convolutions were first rewritten as
 * matrix products, while the other convolutions stay full precision. The Marathi RNNT parts were joined into the
 * same three small graphs as mr11 (rnnt_enc, rnnt_pred with a 2-layer LSTM state, rnnt_joint). Features
 * are the same as the large Marathi model (checked against its TorchScript preprocessor), except that the
 * frame padding at both ends is reflected, as in that preprocessor. On 400 IndicVoices Marathi clips this
 * Java code gave 15.3 % word errors (conversation 20.7 %) against 17.9 % (24.6 %) for the mr11 model.
 * When the 600M files are present the old indic_mr files are not needed and are removed from internal
 * storage to free space.
 *
 * Licensed under the Apache License, Version 2.0.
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
import java.nio.LongBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;

public class IndicConformerRecognizer {
    public static final String LANGUAGE_CODE = "mr";
    private static final String TAG = "IndicConformer";
    private static final String ASSET_DIR = "indic_mr";
    private static final String MODEL_FILE = "model.int8.opt.onnx";
    private static final String[] FILES = {MODEL_FILE, "model.int8.opt.onnx.data", "vocab.txt"};
    // mr11: RNNT decoder files, committed to git (about 5 MB), copied next to the model files above
    private static final String RNNT_ASSET_DIR = "indic_mr_rnnt";
    private static final String RNNT_MODEL_FILE = "model.int8.opt.rnnt.onnx";
    private static final String[] RNNT_FILES = {RNNT_MODEL_FILE, "rnnt_enc.int8.onnx", "rnnt_pred.int8.onnx", "rnnt_joint.int8.onnx"};
    private static final int RNNT_HIDDEN = 640;
    // mr17: the 600M multilingual model
    private static final String BIG_ASSET_DIR = "indic_mr600";
    private static final String BIG_ENCODER_FILE = "encoder.int8.onnx";
    public static final String[] BIG_FILES = {BIG_ENCODER_FILE, "rnnt_enc.onnx", "rnnt_pred.onnx", "rnnt_joint.onnx", "vocab.txt"};
    private static final int BIG_RNNT_STATE = 2 * 640;   // two LSTM layers
    private static final int BIG_MAX_SYMBOLS_PER_FRAME = 10;
    // mr11: the mel filters and window the model was trained with (NeMo: Slaney mel scale with Slaney
    // normalisation, symmetric Hann window), taken from the .nemo checkpoint. The vertexvoice JSON files
    // used up to mr10 are HTK-scale mel filters without normalisation, which the model never saw.
    // mr15: those old files and the fallback to them are gone; these two are required.
    private static final String[] NEMO_FEATURE_FILES = {"mel_filters_nemo.json", "hanning_window_nemo.json"};
    private static final int RNNT_MAX_SYMBOLS_PER_FRAME = 5;

    private static final int N_FFT = 512;
    private static final int HOP = 160;
    private static final int N_MELS = 80;
    private static final int N_BINS = N_FFT / 2 + 1;
    private static final float PREEMPH = 0.97f;
    private static final double LOG_GUARD = Math.pow(2, -24);

    private final OrtEnvironment env;
    private final OrtSession session;
    // mr11: null when RNNT files are missing or failed to load (CTC decoding then)
    private OrtSession rnntEnc, rnntPred, rnntJoint;
    private final boolean big;           // mr17: 600M model loaded
    private final int stateSize;         // prediction network state per tensor (h and c)
    private final int maxSymbolsPerFrame;
    private final String[] vocab;
    private final int blankId;
    private final float[] window = new float[N_FFT];   // 400-sample window centred in 512
    private final float[][] melFilters;                 // [N_BINS][N_MELS]
    // FFT tables
    private final int[] bitReverse = new int[N_FFT];
    private final double[] cosTable = new double[N_FFT / 2];
    private final double[] sinTable = new double[N_FFT / 2];

    /**
     * Copies the model out of the APK (first start only) and loads it.
     * Returns null if the model is missing or fails to load; the caller then falls back to Whisper.
     */
    public static IndicConformerRecognizer create(Context context, OrtEnvironment env) {
        try {
            File bigDir = null;
            try {
                bigDir = prepareBigFiles(context);
            } catch (Throwable t) {
                Log.e(TAG, "Could not prepare the 600M Marathi model; trying the smaller one", t);
            }
            if (bigDir != null) {
                try {
                    long start = System.currentTimeMillis();
                    IndicConformerRecognizer recognizer;
                    synchronized (nie.translator.rtranslator.tools.ModelStore.SWAP) {   // mr123: never half old, half new files
                        recognizer = new IndicConformerRecognizer(env, bigDir, true);
                    }
                    Log.i("performance", "IndicConformer 600M loaded in " + (System.currentTimeMillis() - start) + "ms");
                    deleteOldFiles(context);
                    return recognizer;
                } catch (Throwable t) {
                    Log.e(TAG, "Could not load the 600M Marathi model; trying the smaller one", t);
                }
            }
            File dir = prepareFiles(context);
            if (dir == null) {
                Log.w(TAG, "Marathi model not bundled; using Whisper for Marathi");
                return null;
            }
            long start = System.currentTimeMillis();
            IndicConformerRecognizer recognizer = new IndicConformerRecognizer(env, dir, false);
            Log.i("performance", "IndicConformer loaded in " + (System.currentTimeMillis() - start) + "ms");
            return recognizer;
        } catch (Throwable t) {
            Log.e(TAG, "Could not load the Marathi model; using Whisper for Marathi", t);
            nie.translator.rtranslator.tools.ModelStore.loadFailed(BIG_ASSET_DIR, t);
            return null;
        }
    }

    private static File prepareFiles(Context context) throws IOException {
        AssetManager assets = context.getAssets();
        String[] bundled = assets.list(ASSET_DIR);
        File dir = new File(context.getFilesDir(), ASSET_DIR);
        if (bundled == null || bundled.length == 0) {
            // no bundled copy: accept files already in internal storage (e.g. from an earlier install)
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
            long start = System.currentTimeMillis();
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
            Log.i("performance", "Copied " + name + " in " + (System.currentTimeMillis() - start) + "ms");
        }
        copyAssets(assets, RNNT_ASSET_DIR, RNNT_FILES, dir);
        copyAssets(assets, RNNT_ASSET_DIR, NEMO_FEATURE_FILES, dir);
        return dir;
    }

    /**
     * mr17: copies the 600M model out of the APK (first start only, about 700 MB) together with the
     * feature files. Returns null when it is not bundled and not already in internal storage.
     */
    private static File prepareBigFiles(Context context) throws IOException {
        AssetManager assets = context.getAssets();
        String[] listed = assets.list(BIG_ASSET_DIR);
        File dir = new File(context.getFilesDir(), BIG_ASSET_DIR);
        java.util.List<String> bundled = listed != null ? java.util.Arrays.asList(listed) : java.util.Collections.<String>emptyList();
        if (!bundled.containsAll(java.util.Arrays.asList(BIG_FILES))) {
            // mr24: models are no longer in the APK; an imported 600M model gets the small feature files from it
            if (allPresent(dir, BIG_FILES)) copyAssets(assets, RNNT_ASSET_DIR, NEMO_FEATURE_FILES, dir);
            return allPresent(dir, BIG_FILES) && allPresent(dir, NEMO_FEATURE_FILES) ? dir : null;
        }
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("Cannot create " + dir);
        }
        long start = System.currentTimeMillis();
        copyAssets(assets, BIG_ASSET_DIR, BIG_FILES, dir);
        copyAssets(assets, RNNT_ASSET_DIR, NEMO_FEATURE_FILES, dir);
        Log.i("performance", "600M Marathi model ready in " + (System.currentTimeMillis() - start) + "ms");
        return allPresent(dir, BIG_FILES) && allPresent(dir, NEMO_FEATURE_FILES) ? dir : null;
    }

    /** mr17: the mr5-mr16 model files are not needed once the 600M model loads. */
    private static void deleteOldFiles(Context context) {
        File dir = new File(context.getFilesDir(), ASSET_DIR);
        String[][] groups = {FILES, RNNT_FILES, NEMO_FEATURE_FILES};
        for (String[] names : groups) {
            for (String name : names) {
                File f = new File(dir, name);
                if (f.isFile() && f.delete()) {
                    Log.i(TAG, "Removed old " + name);
                }
            }
        }
    }

    /** mr11: copies optional files; a failure only means CTC decoding is used. */
    private static void copyAssets(AssetManager assets, String assetDir, String[] names, File dir) {
        java.util.List<String> bundled;
        try {
            String[] listed = assets.list(assetDir);
            bundled = listed != null ? java.util.Arrays.asList(listed) : java.util.Collections.<String>emptyList();
        } catch (IOException e) {
            bundled = java.util.Collections.emptyList();
        }
        for (String name : names) {
            if (!bundled.contains(name)) {
                continue;   // not bundled
            }
            File out = new File(dir, name);
            // length is known only for uncompressed assets (.onnx); compressed ones (.json) are copied once
            long expected = assetLength(assets, assetDir + "/" + name);
            if (out.isFile() && (expected < 0 || out.length() == expected)) {
                continue;
            }
            File tmp = new File(dir, name + ".tmp");
            try (InputStream in = assets.open(assetDir + "/" + name); OutputStream os = new FileOutputStream(tmp)) {
                byte[] buffer = new byte[1 << 16];
                int n;
                while ((n = in.read(buffer)) != -1) {
                    os.write(buffer, 0, n);
                }
            } catch (IOException e) {
                Log.w(TAG, "Could not copy " + name, e);
                tmp.delete();
                continue;
            }
            if (out.exists()) {
                out.delete();
            }
            if (!tmp.renameTo(out)) {
                Log.w(TAG, "Cannot move " + tmp + " to " + out);
            }
        }
    }

    private static long assetLength(AssetManager assets, String path) {
        try (android.content.res.AssetFileDescriptor fd = assets.openFd(path)) {
            return fd.getLength();   // works only for uncompressed assets (see noCompress in app/build.gradle)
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

    private IndicConformerRecognizer(OrtEnvironment env, File dir, boolean big) throws IOException, OrtException, org.json.JSONException {
        this.env = env;
        this.big = big;
        this.stateSize = big ? BIG_RNNT_STATE : RNNT_HIDDEN;
        this.maxSymbolsPerFrame = big ? BIG_MAX_SYMBOLS_PER_FRAME : RNNT_MAX_SYMBOLS_PER_FRAME;
        // vocabulary: one "<token> <id>" per line, "<blk>" is the last entry
        ArrayList<String> tokens = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(new java.io.FileInputStream(new File(dir, "vocab.txt")), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isEmpty()) continue;
                int space = line.lastIndexOf(' ');
                tokens.add(space > 0 ? line.substring(0, space) : line);
            }
        }
        vocab = tokens.toArray(new String[0]);
        blankId = big ? 256 : vocab.length - 1;   // mr17: 600M vocab has 257 entries, blank is 256

        if (!allPresent(dir, NEMO_FEATURE_FILES)) {
            throw new IOException("Marathi feature files (mel_filters_nemo.json, hanning_window_nemo.json) are missing");
        }
        JSONArray win = new JSONArray(readText(new File(dir, "hanning_window_nemo.json")));
        int offset = (N_FFT - win.length()) / 2;
        for (int i = 0; i < win.length(); i++) {
            window[offset + i] = (float) win.getDouble(i);
        }
        JSONArray mel = new JSONArray(readText(new File(dir, "mel_filters_nemo.json")));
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
        // FFT tables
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
        options.addConfigEntry("session.intra_op.allow_spinning", "0");   // mr7: idle threads sleep, leaving CPU for audio
        // mr11: load the encoder graph that also outputs encoder states, plus the RNNT parts. Only one
        // encoder graph is loaded, so memory use stays the same as mr10 (plus about 5 MB).
        if (big) {
            OrtSession.SessionOptions small = new OrtSession.SessionOptions();
            small.setIntraOpNumThreads(1);
            small.addConfigEntry("session.intra_op.allow_spinning", "0");
            OrtSession encoder = env.createSession(new File(dir, BIG_ENCODER_FILE).getPath(), options);
            try {
                rnntEnc = env.createSession(new File(dir, "rnnt_enc.onnx").getPath(), small);
                rnntPred = env.createSession(new File(dir, "rnnt_pred.onnx").getPath(), small);
                rnntJoint = env.createSession(new File(dir, "rnnt_joint.onnx").getPath(), small);
            } catch (OrtException | RuntimeException e) {
                closeQuietly(encoder);
                closeQuietly(rnntEnc);
                closeQuietly(rnntPred);
                throw e;
            }
            session = encoder;
            Log.i(TAG, "Marathi decoder: " + getDecoderName());
            return;
        }
        OrtSession rnntSession = null;
        if (allPresent(dir, RNNT_FILES)) {
            try {
                rnntSession = env.createSession(new File(dir, RNNT_MODEL_FILE).getPath(), options);
                OrtSession.SessionOptions small = new OrtSession.SessionOptions();
                small.setIntraOpNumThreads(1);
                small.addConfigEntry("session.intra_op.allow_spinning", "0");
                rnntEnc = env.createSession(new File(dir, "rnnt_enc.int8.onnx").getPath(), small);
                rnntPred = env.createSession(new File(dir, "rnnt_pred.int8.onnx").getPath(), small);
                rnntJoint = env.createSession(new File(dir, "rnnt_joint.int8.onnx").getPath(), small);
            } catch (OrtException | RuntimeException e) {
                Log.e(TAG, "RNNT decoder failed to load; using CTC", e);
                closeQuietly(rnntSession);
                closeQuietly(rnntEnc);
                closeQuietly(rnntPred);
                closeQuietly(rnntJoint);
                rnntSession = null;
                rnntEnc = rnntPred = rnntJoint = null;
            }
        }
        session = rnntSession != null ? rnntSession : env.createSession(new File(dir, MODEL_FILE).getPath(), options);
        Log.i(TAG, "Marathi decoder: " + getDecoderName());
    }

    private static boolean allPresent(File dir, String[] names) {
        for (String name : names) {
            if (!new File(dir, name).isFile()) {
                return false;
            }
        }
        return true;
    }

    private static void closeQuietly(OrtSession s) {
        if (s == null) return;
        try {
            s.close();
        } catch (OrtException ignored) {
        }
    }

    private boolean closed;

    /** mr57: gives the model's memory back (idle unload). The object can't be used afterwards. */
    public synchronized void close() {
        if (closed) return;
        closed = true;
        java.util.Set<OrtSession> all = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (OrtSession x : new OrtSession[]{session, rnntEnc, rnntPred, rnntJoint}) if (x != null) all.add(x);
        for (OrtSession x : all) {
            try {
                x.close();
            } catch (OrtException | RuntimeException ignored) {
            }
        }
    }

    /** mr11: "RNNT" when the transducer decoder is loaded, otherwise "CTC". */
    public String getDecoderName() {
        if (big) return "600M RNNT";
        return rnntJoint != null ? "RNNT" : "CTC";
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

    /** Result of a transcription: text plus the mean log-probability of the emitted frames. */
    public static class Result {
        public final String text;
        public final double score;
        /** mr123: how sure the model was of each word (its least sure piece, 0 to 1), or null. */
        public final float[] sure;

        Result(String text, double score) {
            this(text, score, null);
        }

        Result(String text, double score, float[] sure) {
            this.text = text;
            this.score = score;
            this.sure = sure;
        }
    }

    /** Transcribes 16 kHz mono float audio. Thread-safe only when called from one thread at a time. */
    public synchronized Result transcribe(float[] audio) throws OrtException {
        if (!big) return transcribeAll(audio);
        // mr98: only the speech; if that comes back blank, try once more with the whole clip
        float[] speech = trimToSpeech(audio);
        Result r = transcribeAll(speech);
        if (r.text.isEmpty() && speech != audio) {
            Result whole = transcribeAll(audio);
            new nie.translator.rtranslator.tools.Diagnostics.Row("asr_trim").note("blank after trim; whole clip " + (whole.text.isEmpty() ? "blank too" : "gave text")).log();
            return whole;
        }
        return r;
    }

    private Result transcribeAll(float[] audio) throws OrtException {
        long start = System.currentTimeMillis();
        int frames = 1 + audio.length / HOP;
        float[] features = computeFeatures(audio, frames);
        long featuresTime = System.currentTimeMillis() - start;

        Map<String, OnnxTensor> inputs = new HashMap<>();
        try (OnnxTensor signal = OnnxTensor.createTensor(env, FloatBuffer.wrap(features), new long[]{1, N_MELS, frames});
             OnnxTensor length = OnnxTensor.createTensor(env, LongBuffer.wrap(new long[]{frames}), new long[]{1})) {
            inputs.put("audio_signal", signal);
            inputs.put("length", length);
            try (OrtSession.Result result = session.run(inputs)) {
                if (big) {
                    // mr17: the 600M encoder outputs encoder states [1, 1024, T]; RNNT only
                    Result decoded = decodeRnnt((OnnxTensor) result.get(0));
                    Log.i("performance", "IndicConformer 600M: " + (audio.length / 16) + "ms of audio, features " + featuresTime
                            + "ms, total " + (System.currentTimeMillis() - start) + "ms");
                    return decoded;
                }
                float[][][] logprobs = (float[][][]) result.get(0).getValue();
                Result decoded = null;
                String decoder = "CTC";
                if (rnntJoint != null && result.size() > 1) {
                    try {
                        decoded = decodeRnnt((OnnxTensor) result.get(1));
                        decoder = "RNNT";
                    } catch (OrtException | RuntimeException e) {
                        Log.e(TAG, "RNNT decoding failed; using CTC for this utterance", e);
                    }
                }
                if (decoded == null) {
                    decoded = decode(logprobs[0]);
                }
                Log.i("performance", "IndicConformer (" + decoder + "): " + (audio.length / 16) + "ms of audio, features " + featuresTime
                        + "ms, total " + (System.currentTimeMillis() - start) + "ms");
                return decoded;
            }
        }
    }

    private Result decode(float[][] logprobs) {
        StringBuilder text = new StringBuilder();
        int previous = -1;
        double scoreSum = 0;
        int emitted = 0;
        for (int f = 0; f < logprobs.length; f++) {
            float[] frame = logprobs[f];
            int best = 0;
            for (int i = 1; i < frame.length; i++) {
                if (frame[i] > frame[best]) best = i;
            }
            if (best != blankId && best != previous) {
                scoreSum += frame[best];
                emitted++;
                if (best > 0 && best < vocab.length) {   // index 0 is <unk>
                    String piece = vocab[best];
                    text.append(piece);
                }
            }
            previous = best;
        }
        String result = text.toString().replace('▁', ' ').trim().replaceAll(" +", " ");
        return new Result(result, emitted > 0 ? scoreSum / emitted : Double.NEGATIVE_INFINITY);
    }

    /**
     * mr11: greedy RNNT (transducer) decoding over the encoder states, Marathi output head.
     * Token 256 (blank) also serves as the start symbol, whose embedding is zero (blank_as_pad).
     * At most RNNT_MAX_SYMBOLS_PER_FRAME tokens are emitted per encoder frame, as in NeMo.
     */
    private Result decodeRnnt(OnnxTensor encoderStates) throws OrtException {
        float[][] projected;
        try (OrtSession.Result encResult = rnntEnc.run(java.util.Collections.singletonMap("enc", encoderStates))) {
            projected = (float[][]) encResult.get(0).getValue();
        }
        float[] h = new float[stateSize];
        float[] c = new float[stateSize];
        float[] g = predict(blankId, h, c);
        StringBuilder text = new StringBuilder();
        java.util.ArrayList<String> pieces = new java.util.ArrayList<>();   // mr123: for the per-word certainty
        java.util.ArrayList<Float> pieceSure = new java.util.ArrayList<>();
        double scoreSum = 0;
        int emitted = 0;
        for (int f = 0; f < projected.length; f++) {
            for (int s = 0; s < maxSymbolsPerFrame; s++) {
                float[] logp = joint(projected[f], g);
                int best = 0;
                for (int i = 1; i < logp.length; i++) {
                    if (logp[i] > logp[best]) best = i;
                }
                if (best == blankId) {
                    break;
                }
                scoreSum += logp[best];
                emitted++;
                if (best > 0 && best < vocab.length) {   // index 0 is <unk>
                    String piece = vocab[best];
                    text.append(piece);
                    pieces.add(piece);
                    pieceSure.add((float) Math.exp(logp[best]));
                }
                g = predict(best, h, c);
            }
        }
        String result = text.toString().replace('▁', ' ').trim().replaceAll(" +", " ");
        return new Result(result, emitted > 0 ? scoreSum / emitted : Double.NEGATIVE_INFINITY, wordSure(pieces, pieceSure));
    }

    /** mr123: one certainty per word, that of its least sure piece ("▁" starts a word). Pure, for tests. */
    static float[] wordSure(java.util.List<String> pieces, java.util.List<Float> sure) {
        java.util.ArrayList<Float> out = new java.util.ArrayList<>();
        boolean open = false;   // letters of the current word were already seen
        float low = 1;
        for (int i = 0; i < pieces.size(); i++) {
            String p = pieces.get(i);
            if (p.startsWith("▁")) {
                if (open) out.add(low);
                open = false;
                low = 1;
            }
            low = Math.min(low, sure.get(i));
            if (!p.replace("▁", "").isEmpty()) open = true;
        }
        if (open) out.add(low);
        float[] r = new float[out.size()];
        for (int i = 0; i < r.length; i++) r[i] = out.get(i);
        return r;
    }

    /** One prediction-network step. Updates h and c in place and returns the projected output. */
    private float[] predict(int token, float[] h, float[] c) throws OrtException {
        Map<String, OnnxTensor> in = new HashMap<>();
        try (OnnxTensor tokenTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(new long[]{token}), new long[]{1});
             OnnxTensor hTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(h), new long[]{1, stateSize});
             OnnxTensor cTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(c), new long[]{1, stateSize})) {
            in.put("token", tokenTensor);
            in.put("h", hTensor);
            in.put("c", cTensor);
            try (OrtSession.Result out = rnntPred.run(in)) {
                float[] g = ((float[][]) out.get(0).getValue())[0];
                float[] hNew = ((float[][]) out.get(1).getValue())[0];
                float[] cNew = ((float[][]) out.get(2).getValue())[0];
                System.arraycopy(hNew, 0, h, 0, stateSize);
                System.arraycopy(cNew, 0, c, 0, stateSize);
                return g;
            }
        }
    }

    private float[] joint(float[] encoderFrame, float[] g) throws OrtException {
        Map<String, OnnxTensor> in = new HashMap<>();
        try (OnnxTensor fTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(encoderFrame), new long[]{1, RNNT_HIDDEN});
             OnnxTensor gTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(g), new long[]{1, RNNT_HIDDEN})) {
            in.put("f", fTensor);
            in.put("g", gTensor);
            try (OrtSession.Result out = rnntJoint.run(in)) {
                return ((float[][]) out.get(0).getValue())[0];
            }
        }
    }

    /**
     * mr98 (owner 12-15: a single "हो" came out blank about half the time): the quiet before and after
     * a short word ruins the per-feature normalisation, and the model then hears nothing. Cut the audio
     * to the speech, keeping 50 ms either side. Checked on 60 one-word IndicVoices Marathi clips with
     * 0.8 s of background before and after: correct 16 untrimmed, 38 trimmed (35 for the clips as cut
     * by hand); on 40 longer clips word errors 27.2 % untrimmed, 20.5 % trimmed (20.1 % as cut).
     * Speech = 20 ms frames louder than 3x the quietest fifth of the clip and 10 % of the loudest frame.
     */
    static float[] trimToSpeech(float[] a) {
        final int frame = 320, margin = 800;
        int n = a.length / frame;
        if (n < 10) return a;
        double[] rms = new double[n];
        for (int f = 0; f < n; f++) {
            double sum = 0;
            for (int i = f * frame; i < (f + 1) * frame; i++) sum += a[i] * a[i];
            rms[f] = Math.sqrt(sum / frame);
        }
        double[] sorted = rms.clone();
        java.util.Arrays.sort(sorted);
        double threshold = Math.max(3 * sorted[(int) (0.2 * (n - 1))], 0.10 * sorted[n - 1]);
        int first = -1, last = -1;
        for (int f = 0; f < n; f++) {
            if (rms[f] > threshold) {
                if (first < 0) first = f;
                last = f;
            }
        }
        if (first < 0) return a;
        int from = Math.max(0, first * frame - margin);
        int to = Math.min(a.length, (last + 1) * frame + margin);
        if (from == 0 && to == a.length) return a;
        new nie.translator.rtranslator.tools.Diagnostics.Row("asr_trim")
                .note("mr speech " + ((to - from) / 16) + " ms of " + (a.length / 16) + " ms").log();
        return java.util.Arrays.copyOfRange(a, from, to);
    }

    /** Returns features laid out as [N_MELS][frames] in row-major order. */
    private float[] computeFeatures(float[] audio, int frames) {
        int pad = N_FFT / 2;
        float[] padded = new float[audio.length + 2 * pad];
        if (audio.length > 0) {
            padded[pad] = audio[0];
            for (int i = 1; i < audio.length; i++) {
                padded[pad + i] = audio[i] - PREEMPH * audio[i - 1];
            }
            if (big && audio.length > pad) {
                // mr17: reflect padding at both ends, as in the 600M model's preprocessor
                for (int i = 1; i <= pad; i++) {
                    padded[pad - i] = padded[pad + i];
                    padded[pad + audio.length - 1 + i] = padded[pad + audio.length - 1 - i];
                }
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
        // per-feature normalisation over the valid frames
        int valid = Math.max(2, Math.min(frames, big ? audio.length / HOP + 1 : audio.length / HOP));
        for (int m = 0; m < N_MELS; m++) {
            int row = m * frames;
            double mean = 0;
            for (int f = 0; f < valid; f++) mean += features[row + f];
            mean /= valid;
            double var = 0;
            for (int f = 0; f < valid; f++) {
                double d = features[row + f] - mean;
                var += d * d;
            }
            double std = Math.sqrt(var / (valid - 1)) + 1e-5;
            for (int f = 0; f < frames; f++) {
                features[row + f] = (float) ((features[row + f] - mean) / std);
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
                    double c = cosTable[k * step];
                    double s = -sinTable[k * step];
                    int a = start + k;
                    int b = a + half;
                    double tr = re[b] * c - im[b] * s;
                    double ti = re[b] * s + im[b] * c;
                    re[b] = re[a] - tr;
                    im[b] = im[a] - ti;
                    re[a] += tr;
                    im[a] += ti;
                }
            }
        }
    }
}

/*
 * RTranslator Marathi (mr12): Marathi to English translation with AI4Bharat IndicTrans2.
 *
 * Model: ai4bharat/indictrans2-indic-en-dist-200M (MIT), exported to ONNX and quantised to int8 with
 * marathi_tools/export_indictrans2.py. Two graphs:
 *   it2_encoder.int8.onnx  input_ids [1,S] -> cross_kv [18,2,1,8,S,64] (encoder output already projected
 *                          to every decoder layer's cross-attention keys and values)
 *   it2_decoder.int8.onnx  input_ids [1,1], past_kv [18,2,1,8,L,64], cross_kv -> logits [1,32296],
 *                          present_kv [18,2,1,8,L+1,64]   (one greedy step with a self-attention cache)
 * Tokenizer: the model's own SentencePiece model (it2_model.SRC) for pieces, then the fairseq
 * dictionaries (it2_src_vocab.txt, it2_tgt_vocab.txt, one piece per line, line number = id).
 *
 * Pre-processing follows IndicTransToolkit's IndicProcessor for Marathi: Indic digits to ASCII,
 * nukta letters decomposed, ॲ written as ए, ZWJ/ZWNJ removed, punctuation split off as separate
 * tokens, then the tags "mar_Deva eng_Latn". Post-processing joins Moses-style tokens back
 * ("word ." -> "word.").
 *
 * mr16: the same class also runs ai4bharat/indictrans2-en-indic-dist-200M (MIT) for English to
 * Marathi (Direction.EN_MR, files in assets/indictrans2_en_mr, target vocabulary 122,672 pieces).
 * English input gets the same punctuation split; Marathi output only has the spaces before
 * punctuation removed.
 *
 * The files are bundled in assets/indictrans2 and assets/indictrans2_en_mr (not in git; see
 * MARATHI_BUILD.md) and copied to internal storage on first start. If a direction's files are
 * missing, the caller falls back to NLLB for that direction (if NLLB was downloaded).
 *
 * Licensed under the Apache License, Version 2.0.
 */

package nie.translator.rtranslator.voice_translation.neural_networks.translation;

import android.content.Context;
import android.content.res.AssetManager;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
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
import java.util.regex.Pattern;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;

public class IndicTransTranslator {
    private static final String TAG = "IndicTrans2";
    /** mr16: one model per direction. */
    public enum Direction {
        MR_EN("indictrans2", "mar_Deva", "eng_Latn"),
        EN_MR("indictrans2_en_mr", "eng_Latn", "mar_Deva");

        public final String assetDir, srcCode, tgtCode;

        Direction(String assetDir, String srcCode, String tgtCode) {
            this.assetDir = assetDir;
            this.srcCode = srcCode;
            this.tgtCode = tgtCode;
        }
    }
    public static final String[] FILES = {"it2_encoder.int8.onnx", "it2_decoder.int8.onnx", "it2_model.SRC", "it2_src_vocab.txt", "it2_tgt_vocab.txt"};

    private static final int LAYERS = 18, HEADS = 8, HEAD_DIM = 64;
    private static final int BOS = 0, PAD = 1, EOS = 2, UNK = 3;
    /** The model was trained with at most 256 source tokens. */
    public static final int MAX_SOURCE_TOKENS = 250;

    /** Called with the text so far after every generated token. Return false to stop. */
    public interface PartialListener {
        boolean onPartial(String textSoFar);
    }

    public static class Result {
        public final String text;
        public final boolean cutShort;   // stopped by the loop guard or the length cap
        public final int sourceTokens, outputTokens;

        Result(String text, boolean cutShort, int sourceTokens, int outputTokens) {
            this.text = text;
            this.cutShort = cutShort;
            this.sourceTokens = sourceTokens;
            this.outputTokens = outputTokens;
        }
    }

    private final OrtEnvironment env;
    private final OrtSession encoder, decoder;
    private final SentencePieceProcessorJava spm;
    private final HashMap<String, Integer> srcVocab = new HashMap<>(200000);
    private final String[] tgtVocab;
    private final int srcTag, tgtTag;
    public final Direction direction;

    /** mr120 (low-memory calls): frees the two ONNX sessions. Not usable afterwards. */
    public void close() {
        try {
            encoder.close();
        } catch (Throwable ignored) {
        }
        try {
            decoder.close();
        } catch (Throwable ignored) {
        }
    }

    public static IndicTransTranslator create(Context context, OrtEnvironment env, Direction direction) {
        try {
            File dir = prepareFiles(context, direction.assetDir);
            if (dir == null) {
                Log.i(TAG, "IndicTrans2 " + direction + " not bundled");
                return null;
            }
            long start = System.currentTimeMillis();
            IndicTransTranslator t = new IndicTransTranslator(env, dir, new SentencePieceProcessorJava(), direction);
            Log.i("performance", "IndicTrans2 " + direction + " loaded in " + (System.currentTimeMillis() - start) + "ms");
            return t;
        } catch (Throwable t) {
            Log.e(TAG, "Could not load IndicTrans2 " + direction, t);
            nie.translator.rtranslator.tools.ModelStore.loadFailed(direction.assetDir, t);
            return null;
        }
    }

    private static File prepareFiles(Context context, String ASSET_DIR) throws IOException {
        AssetManager assets = context.getAssets();
        File dir = new File(context.getFilesDir(), ASSET_DIR);
        String[] bundled = assets.list(ASSET_DIR);
        if (bundled == null || bundled.length == 0) {
            return allPresent(dir) ? dir : null;
        }
        java.util.List<String> names = java.util.Arrays.asList(bundled);
        for (String name : FILES) {
            if (!names.contains(name)) {
                return allPresent(dir) ? dir : null;
            }
        }
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("Cannot create " + dir);
        }
        // mr18: an optional MODEL_VERSION.txt in the asset folder. When it differs from the copy in internal
        // storage, every file is copied again, because a retrained model can have exactly the same file sizes.
        String bundledVersion = names.contains(VERSION_FILE) ? readAsset(assets, ASSET_DIR + "/" + VERSION_FILE) : "";
        File versionFile = new File(dir, VERSION_FILE);
        String copiedVersion = versionFile.isFile() ? readFile(versionFile) : "";
        boolean forceCopy = !bundledVersion.equals(copiedVersion);
        if (forceCopy) {
            Log.i(TAG, ASSET_DIR + ": model version changed from '" + copiedVersion + "' to '" + bundledVersion + "', copying again");
            versionFile.delete();
        }
        for (String name : FILES) {
            File out = new File(dir, name);
            long expected = -1;
            try (android.content.res.AssetFileDescriptor fd = assets.openFd(ASSET_DIR + "/" + name)) {
                expected = fd.getLength();   // only for uncompressed assets (.onnx, .SRC, .txt are in noCompress)
            } catch (IOException ignored) {
            }
            if (!forceCopy && out.isFile() && (expected < 0 || out.length() == expected)) {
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
        if (forceCopy && !bundledVersion.isEmpty()) {
            try (OutputStream os = new FileOutputStream(versionFile)) {
                os.write(bundledVersion.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
        }
        return dir;
    }

    static final String VERSION_FILE = "MODEL_VERSION.txt";

    private static String readAsset(AssetManager assets, String path) throws IOException {
        try (InputStream in = assets.open(path)) {
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[4096]; int n;
            while ((n = in.read(b)) != -1) bos.write(b, 0, n);
            return bos.toString("UTF-8").trim();
        }
    }

    private static String readFile(File f) throws IOException {
        return new String(java.nio.file.Files.readAllBytes(f.toPath()), java.nio.charset.StandardCharsets.UTF_8).trim();
    }

    /** mr18: "IndicTrans2" or, when MODEL_VERSION.txt names a family-tuned model, "IndicTrans2 family-tuned". */
    public static String engineLabel(Context context, Direction direction) {
        File v = new File(new File(context.getFilesDir(), direction.assetDir), VERSION_FILE);
        try {
            if (!v.isFile()) return "IndicTrans2";
            String t = readFile(v);
            if (t.contains("casual")) return "IndicTrans2 casual";   // mr31: English->Marathi tuned on everyday Marathi
            return t.contains("family") ? "IndicTrans2 family-tuned" : "IndicTrans2";
        } catch (IOException e) {
            return "IndicTrans2";
        }
    }

    private static boolean allPresent(File dir) {
        for (String name : FILES) {
            if (!new File(dir, name).isFile()) return false;
        }
        return true;
    }

    /** Package-private so a desktop test can build one from a folder. */
    IndicTransTranslator(OrtEnvironment env, File dir, SentencePieceProcessorJava spm, Direction direction) throws IOException, OrtException {
        this.env = env;
        this.direction = direction;
        this.spm = spm;
        spm.Load(new File(dir, "it2_model.SRC").getPath());
        ArrayList<String> src = readLines(new File(dir, "it2_src_vocab.txt"));
        for (int i = 0; i < src.size(); i++) {
            srcVocab.put(src.get(i), i);
        }
        tgtVocab = readLines(new File(dir, "it2_tgt_vocab.txt")).toArray(new String[0]);
        Integer srcCode = srcVocab.get(direction.srcCode), tgtCode = srcVocab.get(direction.tgtCode);
        if (srcCode == null || tgtCode == null) {
            throw new IOException("Language tags missing from the IndicTrans2 vocabulary");
        }
        srcTag = srcCode;
        tgtTag = tgtCode;
        OrtSession.SessionOptions options = new OrtSession.SessionOptions();
        options.setCPUArenaAllocator(false);
        options.setMemoryPatternOptimization(false);
        options.addConfigEntry("session.intra_op.allow_spinning", "0");
        encoder = env.createSession(new File(dir, "it2_encoder.int8.onnx").getPath(), options);
        decoder = env.createSession(new File(dir, "it2_decoder.int8.onnx").getPath(), options);
    }

    private static ArrayList<String> readLines(File file) throws IOException {
        ArrayList<String> lines = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                lines.add(line);
            }
        }
        return lines;
    }

    // ---------------------------------------------------------------- text processing

    private static final String PUNCTUATION = "!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~।॥";

    /** Marathi text as IndicProcessor prepares it, without the language tags. */
    static String preprocess(String text) {
        StringBuilder b = new StringBuilder(text.length() + 16);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '\r': case '‌': case '‍': continue;
                case '`': case '´': case '‘': case '‚': case '’': c = '\''; break;
                case '„': case '“': case '”': case '«': case '»': c = '"'; break;
                case '–': case '—': c = '-'; break;
                case 'ॲ': c = 'ए'; break;                      // ॲ -> ए
                case 'ऩ': b.append('न').append('़'); continue;   // ऩ
                case 'ऱ': b.append('र').append('़'); continue;   // ऱ
                case 'ऴ': b.append('ळ').append('़'); continue;   // ऴ
                default:
                    break;
            }
            if (c >= 'क़' && c <= 'य़') {   // क़ to य़
                final String base = "कखगजडढफय";
                b.append(base.charAt(c - 'क़')).append('़');
                continue;
            }
            if (c >= '०' && c <= '९') {
                c = (char) ('0' + (c - '०'));
            }
            if (PUNCTUATION.indexOf(c) >= 0) {
                b.append(' ').append(c).append(' ');
            } else {
                b.append(c);
            }
        }
        return b.toString().trim().replaceAll("\\s+", " ");
    }

    private static final Pattern[] DETOK = {
            Pattern.compile("(\\w) ' (t|s|re|ve|ll|d|m)\\b"),   // mr19: family-tuned model writes "won ' t"
            Pattern.compile(" ([.,!?;:%)\\]}])"), Pattern.compile("([(\\[{$]) "),
            Pattern.compile(" (n't|'s|'re|'ve|'ll|'d|'m)\\b"), Pattern.compile("n '(t)\\b"),
            Pattern.compile(" '(s|re|ve|ll|d|m)\\b"), Pattern.compile("\" (.*?) \"")};
    private static final String[] DETOK_REPLACEMENT = {"$1'$2", "$1", "$1", "$1", "n'$1", "'$1", "\"$1\""};

    private static final Pattern MARATHI_DETOK_BEFORE = Pattern.compile(" ([.,!?;:%)\\]}।॥])");
    private static final Pattern MARATHI_DETOK_AFTER = Pattern.compile("([(\\[{]) ");

    /** mr16: Marathi output only needs the spaces before and after brackets and punctuation removed. */
    static String detokenizeMarathi(String s) {
        s = s.trim().replaceAll("\\s+", " ");
        s = MARATHI_DETOK_BEFORE.matcher(s).replaceAll("$1");
        return MARATHI_DETOK_AFTER.matcher(s).replaceAll("$1");
    }

    /** Joins Moses-style English tokens back together. */
    static String detokenize(String s) {
        s = s.trim().replaceAll("\\s+", " ");
        for (int i = 0; i < DETOK.length; i++) {
            s = DETOK[i].matcher(s).replaceAll(DETOK_REPLACEMENT[i]);
        }
        return s;
    }

    /** Source ids: tags, pieces, end of sentence. */
    public int[] encode(String marathi) {
        String prepared = preprocess(marathi);
        ArrayList<Integer> ids = new ArrayList<>();
        ids.add(srcTag);
        ids.add(tgtTag);
        if (!prepared.isEmpty()) {
            for (int id : spm.encode(prepared)) {
                Integer v = srcVocab.get(spm.IDToPiece(id));
                ids.add(v != null ? v : UNK);
            }
        }
        ids.add(EOS);
        int[] out = new int[ids.size()];
        for (int i = 0; i < out.length; i++) out[i] = ids.get(i);
        return out;
    }

    /** Number of model tokens a text would use (for deciding how much to translate at once). */
    public int countTokens(String marathi) {
        return encode(marathi).length;
    }

    String decodeTokens(ArrayList<Integer> ids) {
        StringBuilder b = new StringBuilder();
        for (int id : ids) {
            if (id > UNK && id < tgtVocab.length) b.append(tgtVocab[id]);
        }
        String joined = b.toString().replace('▁', ' ');
        return direction == Direction.EN_MR ? detokenizeMarathi(joined) : detokenize(joined);
    }

    // ---------------------------------------------------------------- inference

    /** Greedy translation of one piece of text (up to MAX_SOURCE_TOKENS tokens) in this direction. */
    public synchronized Result translate(String marathi, PartialListener listener) throws OrtException {
        int[] src = encode(marathi);
        if (src.length > MAX_SOURCE_TOKENS) {
            int[] cut = new int[MAX_SOURCE_TOKENS];
            System.arraycopy(src, 0, cut, 0, MAX_SOURCE_TOKENS - 1);
            cut[MAX_SOURCE_TOKENS - 1] = EOS;
            src = cut;
        }
        long[] srcLong = new long[src.length];
        for (int i = 0; i < src.length; i++) srcLong[i] = src[i];
        int maxLength = Math.min(256, 2 * src.length + 10);
        ArrayList<Integer> out = new ArrayList<>();
        boolean cutShort = false;
        long start = System.currentTimeMillis();
        try (OnnxTensor ids = OnnxTensor.createTensor(env, LongBuffer.wrap(srcLong), new long[]{1, src.length});
             OrtSession.Result encoded = encoder.run(java.util.Collections.singletonMap("input_ids", ids))) {
            OnnxTensor cross = (OnnxTensor) encoded.get(0);
            OnnxTensor past = OnnxTensor.createTensor(env, FloatBuffer.allocate(0), new long[]{LAYERS, 2, 1, HEADS, 0, HEAD_DIM});
            OrtSession.Result previous = null;
            int token = EOS;   // decoder start token
            try {
                for (int step = 0; step < maxLength; step++) {
                    Map<String, OnnxTensor> in = new HashMap<>();
                    try (OnnxTensor tok = OnnxTensor.createTensor(env, LongBuffer.wrap(new long[]{token}), new long[]{1, 1})) {
                        in.put("input_ids", tok);
                        in.put("past_kv", past);
                        in.put("cross_kv", cross);
                        OrtSession.Result result = decoder.run(in);
                        float[] logits = ((float[][]) result.get(0).getValue())[0];
                        if (previous != null) {
                            previous.close();   // frees the old cache
                        } else {
                            past.close();
                        }
                        previous = result;
                        past = (OnnxTensor) result.get(1);
                        int best = 0;
                        for (int i = 1; i < logits.length; i++) {
                            if (logits[i] > logits[best]) best = i;
                        }
                        token = best;
                    }
                    if (token == EOS) {
                        break;
                    }
                    out.add(token);
                    if (Translator.trimRepetition(out)) {
                        cutShort = true;
                        break;
                    }
                    if (listener != null && !listener.onPartial(decodeTokens(out))) {
                        break;
                    }
                    if (step == maxLength - 1) {
                        cutShort = true;
                    }
                }
            } finally {
                if (previous != null) previous.close(); else past.close();
            }
        }
        Log.i("performance", "IndicTrans2 " + direction + ": " + src.length + " source tokens, " + out.size() + " output tokens in "
                + (System.currentTimeMillis() - start) + "ms");
        return new Result(decodeTokens(out), cutShort, src.length, out.size());
    }
}

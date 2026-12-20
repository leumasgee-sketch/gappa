/*
 * RTranslator Marathi (mr17): adds full stops, commas and question marks to recognised Marathi
 * before it is translated. The recogniser outputs words only, and IndicTrans2 translates much better
 * with sentence ends and question marks (trip-chat test: chrF++ 35.3 without, 38.5 with this step,
 * 40.7 with the speaker's own punctuation; questions kept 18 -> 40 of 74).
 *
 * Model: ai4bharat/Cadence-Fast (MIT), a Gemma-3-270M token classifier with bidirectional attention.
 * For the phone its vocabulary was cut from 262,144 to the 66,116 pieces needed for Marathi and
 * English (vocab_keep.txt lists the original id of each kept piece, in order), it was exported to ONNX
 * and shrunk to int8 (138 MB). Text is split into pieces with the Gemma 3 SentencePiece model
 * (gemma3_tokenizer.model, Gemma Terms of Use); pieces outside the kept list become <unk>.
 * Each word is encoded on its own (with a leading space after the first word), which gives exactly the
 * same pieces as encoding the whole line, so the label of each word's last piece can be put after it.
 *
 * Files in assets/punct_mr (not in git; from the mr17 model pack) are copied to internal storage on
 * first start. If anything is missing or fails, the text is passed on unchanged.
 *
 * Licensed under the Apache License, Version 2.0.
 */

package nie.translator.rtranslator.voice_translation.neural_networks.voice;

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
import java.nio.LongBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import nie.translator.rtranslator.voice_translation.neural_networks.translation.SentencePieceProcessorJava;

public class PunctuationRestorer {
    private static final String TAG = "Punctuation";
    private static final String ASSET_DIR = "punct_mr";
    private static final String MODEL_FILE = "cadence_fast.int8.onnx";
    private static final String TOKENIZER_FILE = "gemma3_tokenizer.model";
    private static final String KEEP_FILE = "vocab_keep.txt";
    private static final String LABELS_FILE = "labels.txt";
    public static final String[] FILES = {MODEL_FILE, TOKENIZER_FILE, KEEP_FILE, LABELS_FILE};
    private static final int BOS = 2;
    private static final int UNK = 3;
    private static final int MAX_PIECES = 1000;

    private final OrtEnvironment env;
    private final OrtSession session;
    private final SentencePieceProcessorJava spm;
    private final int[] remap;          // original Gemma id -> kept id, or UNK
    private final String[] marks;       // label id -> mark to append ("" for none)

    /** Returns null if the model is not bundled or fails to load; text then goes on unchanged. */
    public static PunctuationRestorer create(Context context, OrtEnvironment env) {
        try {
            File dir = prepareFiles(context);
            if (dir == null) {
                Log.w(TAG, "Punctuation model not bundled");
                return null;
            }
            long start = System.currentTimeMillis();
            PunctuationRestorer restorer = new PunctuationRestorer(env, dir);
            Log.i("performance", "Punctuation model loaded in " + (System.currentTimeMillis() - start) + "ms");
            return restorer;
        } catch (Throwable t) {
            Log.e(TAG, "Could not load the punctuation model", t);
            nie.translator.rtranslator.tools.ModelStore.loadFailed(ASSET_DIR, t);
            return null;
        }
    }

    private static File prepareFiles(Context context) throws IOException {
        AssetManager assets = context.getAssets();
        String[] listed = assets.list(ASSET_DIR);
        List<String> bundled = listed != null ? Arrays.asList(listed) : Collections.<String>emptyList();
        File dir = new File(context.getFilesDir(), ASSET_DIR);
        if (!bundled.containsAll(Arrays.asList(FILES))) {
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
        return dir;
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

    PunctuationRestorer(OrtEnvironment env, File dir) throws IOException, OrtException {
        this.env = env;
        List<String> keep = readLines(new File(dir, KEEP_FILE));
        int maxId = 0;
        int[] kept = new int[keep.size()];
        for (int i = 0; i < kept.length; i++) {
            kept[i] = Integer.parseInt(keep.get(i).trim());
            maxId = Math.max(maxId, kept[i]);
        }
        remap = new int[Math.max(maxId + 1, 262144)];
        Arrays.fill(remap, UNK);
        for (int i = 0; i < kept.length; i++) {
            remap[kept[i]] = i;
        }
        List<String> labels = readLines(new File(dir, LABELS_FILE));
        marks = new String[labels.size()];
        for (int i = 0; i < marks.length; i++) {
            marks[i] = markFor(labels.get(i));
        }
        spm = new SentencePieceProcessorJava();
        spm.Load(new File(dir, TOKENIZER_FILE).getPath());
        OrtSession.SessionOptions options = new OrtSession.SessionOptions();
        options.setCPUArenaAllocator(false);
        options.setMemoryPatternOptimization(false);
        options.setIntraOpNumThreads(2);
        options.addConfigEntry("session.intra_op.allow_spinning", "0");
        session = env.createSession(new File(dir, MODEL_FILE).getPath(), options);
    }

    /** Only sentence ends, commas and question marks are kept; quotes and brackets are dropped. */
    static String markFor(String label) {
        if (label.contains("?") || label.contains("؟")) return "?";
        if (label.contains("।")) return "।";
        if (label.equals("...")) return "";
        if (label.contains(".")) return ".";
        if (label.contains(",")) return ",";
        if (label.equals("!")) return "!";
        return "";
    }

    private static List<String> readLines(File file) throws IOException {
        ArrayList<String> lines = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (!line.isEmpty()) lines.add(line);
            }
        }
        return lines;
    }

    /** Counts of what the last call added, for the diagnostics file (no text). */
    public int lastQuestions, lastStops;

    /**
     * Returns the text with punctuation added after words. Existing punctuation is removed first so the
     * model sees the same kind of input it was tested on. Returns the input unchanged on any error.
     */
    private boolean closed;

    /** mr114 (review P6): frees the model (~150-250 MB) with the speech models when idle. Safe during a restore (same lock). */
    public synchronized void close() {
        if (closed) return;
        closed = true;
        try {
            session.close();
        } catch (Throwable ignored) {
        }
    }

    public synchronized String restore(String text) {
        if (closed) return text;   // mr114: unloaded meanwhile; the caller's next getPunctuation() loads it again
        lastQuestions = 0;
        lastStops = 0;
        if (text == null) return null;
        String clean = text.replaceAll("[.,?!।]", " ").trim().replaceAll("\\s+", " ");
        if (clean.isEmpty()) return text;
        try {
            String[] words = clean.split(" ");
            ArrayList<Long> ids = new ArrayList<>();
            ids.add((long) BOS);
            int[] ends = new int[words.length];
            int count = 0;
            for (int w = 0; w < words.length; w++) {
                int[] pieces = spm.encode(w == 0 ? words[w] : " " + words[w]);
                for (int id : pieces) {
                    ids.add((long) (id >= 0 && id < remap.length ? remap[id] : UNK));
                }
                ends[w] = ids.size() - 1;
                count = w + 1;
                if (ids.size() >= MAX_PIECES) break;
            }
            long[] input = new long[ids.size()];
            for (int i = 0; i < input.length; i++) input[i] = ids.get(i);
            float[][] logits;
            try (OnnxTensor tensor = OnnxTensor.createTensor(env, LongBuffer.wrap(input), new long[]{1, input.length});
                 OrtSession.Result result = session.run(Collections.singletonMap("input_ids", tensor))) {
                logits = ((float[][][]) result.get(0).getValue())[0];
            }
            StringBuilder out = new StringBuilder();
            for (int w = 0; w < words.length; w++) {
                if (w > 0) out.append(' ');
                out.append(words[w]);
                if (w < count) {
                    float[] row = logits[ends[w]];
                    int best = 0;
                    for (int k = 1; k < row.length; k++) {
                        if (row[k] > row[best]) best = k;
                    }
                    String mark = best < marks.length ? marks[best] : "";
                    out.append(mark);
                    if (mark.equals("?")) lastQuestions++;
                    else if (mark.equals(".") || mark.equals("।") || mark.equals("!")) lastStops++;
                }
            }
            return out.toString();
        } catch (Throwable t) {
            Log.e(TAG, "Punctuation failed; text left unchanged", t);
            return text;
        }
    }
}

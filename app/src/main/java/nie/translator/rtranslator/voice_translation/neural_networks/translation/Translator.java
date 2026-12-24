/*
 * Copyright 2016 Luca Martino.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copyFile of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package nie.translator.rtranslator.voice_translation.neural_networks.translation;

import android.content.Context;
import android.content.SharedPreferences;
import android.icu.text.BreakIterator;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.collection.ArraySet;


import org.w3c.dom.Document;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OnnxValue;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import nie.translator.rtranslator.Global;
import nie.translator.rtranslator.R;
import nie.translator.rtranslator.tools.gui.messages.Message;
import nie.translator.rtranslator.tools.CustomLocale;
import nie.translator.rtranslator.tools.ErrorCodes;
import nie.translator.rtranslator.tools.FileTools;
import nie.translator.rtranslator.tools.gui.messages.GuiMessage;
import nie.translator.rtranslator.tools.nn.CacheContainerNative;
import nie.translator.rtranslator.tools.nn.TensorUtils;
import nie.translator.rtranslator.tools.nn.Utils;
import nie.translator.rtranslator.voice_translation.neural_networks.NeuralNetworkApi;
import nie.translator.rtranslator.voice_translation.neural_networks.NeuralNetworkApiResult;


public class Translator extends NeuralNetworkApi {
    public static final int NLLB = 0;
    public static final int NLLB_CACHE = 6;
    private final int mode;
    private Tokenizer tokenizer;
    private OrtEnvironment onnxEnv;
    // mr12: Marathi to English with IndicTrans2 (null if not bundled; NLLB is used then)
    private volatile IndicTransTranslator indicTrans;
    // mr16: English to Marathi with IndicTrans2 too; NLLB is only loaded if a direction has no IndicTrans2 model
    private volatile IndicTransTranslator indicTransEnMr;
    /** mr12: IndicTrans2 gets the whole utterance when it fits in this many tokens (model limit 256). */
    static final int INDICTRANS_MAX_JOINED_TOKENS = 200;
    /**
     * mr27: long messages go to IndicTrans2 in pieces of whole sentences up to about 40 words. On 40 long
     * family messages this scored better than one block in both directions (chrF++ mr>en 52.7 -> 53.5,
     * en>mr 36.2 -> 37.5) and stopped context from one sentence bleeding into the next ("सांगाल का?"
     * read as "Can I tell you").
     */
    static final int INDICTRANS_MAX_JOINED_WORDS = 40;
    private OrtSession encoderSession;
    private OrtSession decoderSession;
    private OrtSession cacheInitSession;
    private OrtSession embedAndLmHeadSession;
    private Map<String, String> nllbLanguagesCodes = new HashMap<String, String>();
    private static final double EOS_PENALTY = 0.9;
    @Nullable
    private GuiMessage lastInputText;
    @Nullable
    private GuiMessage lastOutputText;
    private long currentResultID = 0;
    private ArrayList<TranslateListener> callbacks = new ArrayList<>();
    private android.os.Handler mainHandler;   // handler that can be used to post to the main thread
    private final Object lock = new Object();
    private final int EMPTY_BATCH_SIZE = 1;
    private boolean translating = false;


    public Translator(@NonNull Global global, int mode, InitListener initListener) {
        this.global = global;
        this.mode = mode;
        mainHandler = new android.os.Handler(Looper.getMainLooper());
        initializeNllbLanguagesCodes(global);

        String encoderPath = global.getFilesDir().getPath() + "/NLLB_encoder.onnx";
        String decoderPath = global.getFilesDir().getPath() + "/NLLB_decoder.onnx";
        String embedAndLmHeadPath = global.getFilesDir().getPath() + "/NLLB_embed_and_lm_head.onnx";
        String cacheInitializerPath = global.getFilesDir().getPath() + "/NLLB_cache_initializer.onnx";

        this.encoderPath = encoderPath;
        this.decoderPath = decoderPath;
        this.vocabPath = null;   // public build: no NLLB tokenizer
        this.embedAndLmHeadPath = embedAndLmHeadPath;
        this.cacheInitializerPath = cacheInitializerPath;

        final Thread t = new Thread("textTranslation") {
            public void run() {
                onnxEnv = OrtEnvironment.getEnvironment();
                // mr122 (owner 12-21: messages need signal anyway, so with Claude on they never use the phone's
                // translator; a 3 GB realme test phone went from about 415 to 704 MB when it loaded at start): with Claude on,
                // the models load only when something needs them (the Translate screen preloads, a Claude failure loads).
                if (deferLoad(global)) {
                    new nie.translator.rtranslator.tools.Diagnostics.Row("translation_engine").note("deferred: Claude on").log();
                    initListener.onInitializationFinished();
                    return;
                }
                try {
                    loadModels();
                    initListener.onInitializationFinished();
                } catch (OrtException e) {
                    e.printStackTrace();
                    mainHandler.post(() -> initListener.onError(new int[]{ErrorCodes.ERROR_LOADING_MODEL},0));
                }
            }
        };
        t.start();
    }

    private final String encoderPath, decoderPath, vocabPath, embedAndLmHeadPath, cacheInitializerPath;
    private final Object loadLock = new Object();
    private volatile boolean modelsLoaded = false;
    private volatile boolean released = false;

    /** mr122: Claude on and not "Offline only": the models wait until something needs them. */
    static boolean deferLoad(Global global) {
        try {
            return nie.translator.rtranslator.cloud.ClaudeTranslator.enabled(global)
                    && !"offline".equals(nie.translator.rtranslator.cloud.Router.route(global));
        } catch (Throwable e) {
            return false;
        }
    }

    /** mr122: loads the models now if they were deferred (blocking; never call on the main thread). */
    public void ensureLoaded() {
        if (modelsLoaded || released) return;
        try {
            loadModels();
        } catch (Throwable e) {
            new nie.translator.rtranslator.tools.Diagnostics.Row("translation_engine").note("late load failed: " + e.getClass().getSimpleName()).log();
        }
    }

    /**
     * mr123: on a small phone with Claude on, only the direction that is needed is loaded. Device test 12-23: opening the
     * Translate screen loaded both beside the Marathi speech model (1.8-1.9 GB) and Android killed Gappa on the 3 GB Fires.
     */
    private void ensureLoaded(boolean marathiToEnglish) {
        if (modelsLoaded || released) return;
        if (!nie.translator.rtranslator.chat.CallMemory.small(global) || !deferLoad(global)) {
            ensureLoaded();
            return;
        }
        synchronized (loadLock) {
            if (modelsLoaded || released || (marathiToEnglish ? indicTrans : indicTransEnMr) != null) return;
            if (onnxEnv == null) onnxEnv = OrtEnvironment.getEnvironment();
            IndicTransTranslator.Direction d = marathiToEnglish ? IndicTransTranslator.Direction.MR_EN : IndicTransTranslator.Direction.EN_MR;
            long start = android.os.SystemClock.elapsedRealtime();
            IndicTransTranslator m = IndicTransTranslator.create(global, onnxEnv, d);
            if (m != null) {
                if (marathiToEnglish) indicTrans = m; else indicTransEnMr = m;
                new nie.translator.rtranslator.tools.Diagnostics.Row("translation_engine").engine(IndicTransTranslator.engineLabel(global, d))
                        .workMs(android.os.SystemClock.elapsedRealtime() - start).note((marathiToEnglish ? "mr>en" : "en>mr") + " only (small phone)").log();
                return;
            }
        }
        ensureLoaded();   // this direction's model is missing: the usual load, with its fallback
    }

    private void ensureLoaded(CustomLocale in, CustomLocale out) {
        String a = in == null ? "" : in.getLocale().getLanguage(), b = out == null ? "" : out.getLocale().getLanguage();
        if ("mr".equals(a) && "en".equals(b)) ensureLoaded(true);
        else if ("en".equals(a) && "mr".equals(b)) ensureLoaded(false);
        else ensureLoaded();
    }

    /**
     * mr123: a line Claude translates first: it gets its message number in the same queue, but no offline model runs.
     * The listener gets an empty translation.
     */
    public void skipToClaude(final String text, final CustomLocale languageOutput, final TranslateListener listener) {
        textWorker.execute(() -> {
            final long id = currentResultID++;
            mainHandler.post(() -> listener.onTranslatedText(text, "", id, true, languageOutput));
        });
    }

    /** mr122: starts loading in the background (Translate screen opened), queued ahead of any translation. */
    public void preload() {
        if (modelsLoaded || released) return;
        if (nie.translator.rtranslator.chat.CallMemory.small(global) && deferLoad(global)) return;   // mr123: only if Claude fails
        textWorker.execute(() -> ensureLoaded());
    }

    private void loadModels() throws OrtException {
        synchronized (loadLock) {
            if (modelsLoaded || released) return;
            if (onnxEnv == null) onnxEnv = OrtEnvironment.getEnvironment();
            // IndicTrans2 in both directions (about 230 MB + 265 MB on disk), from the model pack.
            long itStart = android.os.SystemClock.elapsedRealtime();
            if (indicTrans == null) indicTrans = IndicTransTranslator.create(global, onnxEnv, IndicTransTranslator.Direction.MR_EN);
            new nie.translator.rtranslator.tools.Diagnostics.Row("translation_engine").engine(indicTrans != null ? IndicTransTranslator.engineLabel(global, IndicTransTranslator.Direction.MR_EN) : "NLLB")
                    .workMs(android.os.SystemClock.elapsedRealtime() - itStart).note("mr>en").log();
            itStart = android.os.SystemClock.elapsedRealtime();
            if (indicTransEnMr == null) indicTransEnMr = IndicTransTranslator.create(global, onnxEnv, IndicTransTranslator.Direction.EN_MR);
            new nie.translator.rtranslator.tools.Diagnostics.Row("translation_engine").engine(indicTransEnMr != null ? IndicTransTranslator.engineLabel(global, IndicTransTranslator.Direction.EN_MR) : "NLLB")
                    .workMs(android.os.SystemClock.elapsedRealtime() - itStart).note("en>mr").log();

            if (indicTrans == null || indicTransEnMr == null) {
                // Public build: no NLLB fallback. The old NLLB tokenizer (CC BY-NC 4.0) is not
                // shipped, so both IndicTrans2 folders must come from the model pack.
                // Settings > Model files shows which folder is missing and how to re-import it.
                throw new OrtException("IndicTrans2 missing for one direction: re-import the model pack (Settings > Model files)");
            }
            modelsLoaded = true;
        }
    }


    private void loadNllb(String encoderPath, String decoderPath, String cacheInitializerPath, String embedAndLmHeadPath) throws OrtException {
        OrtSession.SessionOptions decoderOptions = new OrtSession.SessionOptions();
        decoderOptions.setMemoryPatternOptimization(false);
        decoderOptions.setCPUArenaAllocator(false);
        decoderOptions.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.NO_OPT);
        decoderSession = onnxEnv.createSession(decoderPath, decoderOptions);

        OrtSession.SessionOptions encoderOptions = new OrtSession.SessionOptions();
        encoderOptions.setMemoryPatternOptimization(false);
        encoderOptions.setCPUArenaAllocator(false);
        encoderOptions.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.NO_OPT);
        encoderSession = onnxEnv.createSession(encoderPath, encoderOptions);

        OrtSession.SessionOptions cacheInitOptions = new OrtSession.SessionOptions();
        cacheInitOptions.setMemoryPatternOptimization(false);
        cacheInitOptions.setCPUArenaAllocator(false);
        cacheInitOptions.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.NO_OPT);
        cacheInitSession = onnxEnv.createSession(cacheInitializerPath, cacheInitOptions);

        OrtSession.SessionOptions embedAndLmHeadOptions = new OrtSession.SessionOptions();
        embedAndLmHeadOptions.setMemoryPatternOptimization(false);
        embedAndLmHeadOptions.setCPUArenaAllocator(false);
        embedAndLmHeadOptions.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.NO_OPT);
        embedAndLmHeadSession = onnxEnv.createSession(embedAndLmHeadPath, embedAndLmHeadOptions);

        decoderOptions.close();
        encoderOptions.close();
        cacheInitOptions.close();
    }

    // mr6: text translations run one at a time, in the order requested. Upstream started a thread
    // per request; with continuous listening two could overlap, share the same result ID and
    // overwrite each other's message on screen.
    private final java.util.concurrent.ExecutorService textWorker = java.util.concurrent.Executors.newSingleThreadExecutor();

    /**
     * mr120 (12-20 stress test: a 3 GB Fire was killed 8 s into a call): frees the translation models. Global drops its
     * reference first; this runs after any translation already queued, so nothing is closed under a running one.
     */
    public void release() {
        released = true;
        textWorker.execute(() -> {
            IndicTransTranslator a = indicTrans, b = indicTransEnMr;
            indicTrans = null;
            indicTransEnMr = null;
            if (a != null) a.close();
            if (b != null) b.close();
            for (OrtSession s : new OrtSession[]{encoderSession, decoderSession, cacheInitSession, embedAndLmHeadSession}) {
                try {
                    if (s != null) s.close();
                } catch (Throwable ignored) {
                }
            }
        });
    }

    public void translate(final String textToTranslate, final CustomLocale languageInput, final CustomLocale languageOutput, int beamSize, boolean saveResults) {
        textWorker.execute(new Runnable() {
            public void run() {
                translating = true;
                ensureLoaded(languageInput, languageOutput);   // mr122
                performTextTranslation(textToTranslate, languageInput, languageOutput, beamSize, saveResults, null);
                translating = false;
            }
        });
    }

    public void translate(final String textToTranslate, final CustomLocale languageInput, final CustomLocale languageOutput, int beamSize, boolean saveResults, final TranslateListener responseListener) {
        final long queuedAt = android.os.SystemClock.elapsedRealtime();
        textWorker.execute(new Runnable() {
            public void run() {
                ensureLoaded(languageInput, languageOutput);   // mr122: after the wait, so the first line's load shows as queue time, not work
                final long start = android.os.SystemClock.elapsedRealtime();
                final String engine = usesIndicTrans(languageInput, languageOutput) ? "IndicTrans2" : "NLLB";
                // mr13: the final text also goes to the saved transcript (Downloads), with the original
                TranslateListener recording = responseListener == null ? null : new TranslateListener() {
                    @Override
                    public void onTranslatedText(String text, String translatedText, long resultID, boolean isFinal, CustomLocale languageOfText) {
                        if (isFinal) {
                            nie.translator.rtranslator.tools.Transcript.record(languageInput.getCode(), languageOutput.getCode(), engine,
                                    android.os.SystemClock.elapsedRealtime() - start, text, translatedText, "");
                        }
                        responseListener.onTranslatedText(text, translatedText, resultID, isFinal, languageOfText);
                    }

                    @Override
                    public void onFailure(int[] reasons, long value) {
                        nie.translator.rtranslator.tools.Transcript.record(languageInput.getCode(), languageOutput.getCode(), engine,
                                android.os.SystemClock.elapsedRealtime() - start, textToTranslate, "", "translation failed");
                        responseListener.onFailure(reasons, value);
                    }
                };
                performTextTranslation(textToTranslate, languageInput, languageOutput, beamSize, saveResults, recording);
                new nie.translator.rtranslator.tools.Diagnostics.Row("translation").engine(engine)
                        .queueWaitMs(start - queuedAt).workMs(android.os.SystemClock.elapsedRealtime() - start)
                        .chars(textToTranslate.length()).note(languageInput.getCode() + ">" + languageOutput.getCode()).log();
            }
        });
    }

    /**
     * mr19: translation for the round-trip check: same queue, but not saved to the transcript and
     * not logged as a user translation.
     */
    public void translateQuiet(final String textToTranslate, final CustomLocale languageInput, final CustomLocale languageOutput, final TranslateListener responseListener) {
        textWorker.execute(new Runnable() {
            public void run() {
                ensureLoaded(languageInput, languageOutput);   // mr122
                final long start = android.os.SystemClock.elapsedRealtime();
                performTextTranslation(textToTranslate, languageInput, languageOutput, 1, false, responseListener);
                new nie.translator.rtranslator.tools.Diagnostics.Row("round_trip").workMs(android.os.SystemClock.elapsedRealtime() - start)
                        .chars(textToTranslate.length()).note(languageInput.getCode() + ">" + languageOutput.getCode()).log();
            }
        });
    }

    public interface TranslateListener extends TranslatorListener {
        void onTranslatedText(String textToTranslate, String TranslatedText, long resultID, boolean isFinal, CustomLocale languageOfText);
    }

    public void setLastInputText(@Nullable GuiMessage lastInputText){
        this.lastInputText = lastInputText;
    }

    @Nullable
    public GuiMessage getLastInputText() {
        return lastInputText;
    }

    @Nullable
    public GuiMessage getLastOutputText() {
        return lastOutputText;
    }

    public void resetLastOutput(){
        lastOutputText = null;
    }

    public void resetLastInputOutput(){
        lastInputText = null;
        lastOutputText = null;
    }

    public boolean isTranslating(){
        return translating;
    }






    public void addCallback(final TranslateListener callback) {
        callbacks.add(callback);
    }

    public void removeCallback(TranslateListener callback) {
        callbacks.remove(callback);
    }

    private void notifyResult(String textToTranslate, String text, long resultID, boolean isFinal, CustomLocale languageOfText) {
        for (int i = 0; i < callbacks.size(); i++) {
            callbacks.get(i).onTranslatedText(textToTranslate, text, resultID, isFinal, languageOfText);
        }
    }

    private void notifyError(int[] reasons, long value) {
        for (int i = 0; i < callbacks.size(); i++) {
            callbacks.get(i).onFailure(reasons, value);
        }
    }

    private static final int MAX_JOINED_TOKENS = 60;   // mr8
    // mr11: set when the last greedy generation was cut by the loop guard or the length cap, so the
    // translation can be marked as possibly unreliable on screen
    private volatile boolean lastGenerationLooped = false;
    static final String UNRELIABLE_MARK = " \u26A0";

    /**
     * mr8: detects a generation loop at the end of the output (one token 4 times in a row, or a
     * 2 to 8 token phrase 3 times in a row). If found, removes the repeats, keeping one copy, and returns true.
     */
    static boolean trimRepetition(ArrayList<Integer> out) {
        int size = out.size();
        if (size >= 4) {
            int t = out.get(size - 1);
            if (out.get(size - 2) == t && out.get(size - 3) == t && out.get(size - 4) == t) {
                while (out.size() >= 2 && out.get(out.size() - 2) == t) {
                    out.remove(out.size() - 1);
                }
                return true;
            }
        }
        for (int n = 2; n <= 8; n++) {
            if (size < 3 * n + 1) break;   // keep the start token out of the comparison
            boolean repeated = true;
            for (int k = 0; k < n && repeated; k++) {
                int a = out.get(size - 1 - k);
                if (out.get(size - 1 - k - n) != a || out.get(size - 1 - k - 2 * n) != a) {
                    repeated = false;
                }
            }
            if (repeated) {
                for (int k = 0; k < 2 * n; k++) {
                    out.remove(out.size() - 1);
                }
                return true;
            }
        }
        return false;
    }

    /** mr16: the IndicTrans2 model for this direction, or null (NLLB then translates). */
    @Nullable
    /** mr24: the loaded IndicTrans2 model for one direction (null if not loaded), for the text-selection popup. */
    public IndicTransTranslator loadedIndicTrans(boolean marathiToEnglish) {
        ensureLoaded(marathiToEnglish);   // mr122: deferred models load here (callers are off the main thread), so there is only one copy
        return marathiToEnglish ? indicTrans : indicTransEnMr;
    }

    private IndicTransTranslator indicTransFor(CustomLocale input, CustomLocale output) {
        if (input == null || output == null) return null;
        String in = input.getLocale().getLanguage(), out = output.getLocale().getLanguage();
        if ("mr".equals(in) && "en".equals(out)) return indicTrans;
        if ("en".equals(in) && "mr".equals(out)) return indicTransEnMr;
        return null;
    }

    /** mr12: true when this direction goes to IndicTrans2. */
    public boolean usesIndicTrans(CustomLocale input, CustomLocale output) {
        return indicTransFor(input, output) != null;
    }

    /** mr12: "IndicTrans2" or "NLLB", for the engine notice. */
    public String getMarathiToEnglishEngineName() {
        return indicTrans != null || !modelsLoaded ? IndicTransTranslator.engineLabel(global, IndicTransTranslator.Direction.MR_EN) : "NLLB";   // mr122: not loaded yet = the pack's model
    }

    /** mr16: "IndicTrans2" or "NLLB", for the engine notice. */
    public String getEnglishToMarathiEngineName() {
        return indicTransEnMr != null || !modelsLoaded ? IndicTransTranslator.engineLabel(global, IndicTransTranslator.Direction.EN_MR) : "NLLB";
    }

    /**
     * mr12: Marathi to English with IndicTrans2. Marathi puts the verb at the end, so the whole
     * utterance is translated at once whenever it fits (INDICTRANS_MAX_JOINED_TOKENS); only longer
     * text is split, at sentence ends, into the largest pieces that fit.
     */
    private static int words(String s) {
        String t = s.trim();
        return t.isEmpty() ? 0 : t.split("\\s+").length;
    }

    private void performIndicTransTranslation(final IndicTransTranslator indicTrans, final String textToTranslate, final CustomLocale inputLanguage, final CustomLocale outputLanguage, boolean saveResults, @Nullable final TranslateListener responseListener) {
        long initTime = System.currentTimeMillis();
        if (saveResults) {
            lastInputText = new GuiMessage(new Message(textToTranslate), false, true);
        }
        ArrayList<String> pieces = new ArrayList<>();
        if (indicTrans.countTokens(textToTranslate) <= INDICTRANS_MAX_JOINED_TOKENS && words(textToTranslate) <= INDICTRANS_MAX_JOINED_WORDS) {
            pieces.add(textToTranslate);
        } else {
            BreakIterator iterator = BreakIterator.getSentenceInstance(inputLanguage.getLocale());
            iterator.setText(textToTranslate);
            int start = iterator.first();
            String current = "";
            for (int end = iterator.next(); end != BreakIterator.DONE; start = end, end = iterator.next()) {
                String sentence = textToTranslate.substring(start, end);
                String candidate = current + sentence;
                if (!current.isEmpty() && (indicTrans.countTokens(candidate) > INDICTRANS_MAX_JOINED_TOKENS || words(candidate) > INDICTRANS_MAX_JOINED_WORDS)) {
                    pieces.add(current);
                    current = sentence;
                } else {
                    current = candidate;
                }
            }
            if (!current.trim().isEmpty()) pieces.add(current);
        }
        android.util.Log.i("result", "IndicTrans2 input: " + textToTranslate.length() + " chars in " + pieces.size() + " piece(s)");
        final StringBuilder done = new StringBuilder();
        final long resultID = currentResultID;
        try {
            for (String piece : pieces) {
                if (piece.trim().isEmpty()) continue;
                final String prefix = done.length() == 0 ? "" : done + " ";
                IndicTransTranslator.Result result = indicTrans.translate(piece, textSoFar -> {
                    final String partial = prefix + textSoFar;
                    if (saveResults) {
                        lastOutputText = new GuiMessage(new Message(partial), resultID, false, false);
                    }
                    if (responseListener != null) {
                        mainHandler.post(() -> responseListener.onTranslatedText(textToTranslate, partial, resultID, false, outputLanguage));
                    } else {
                        mainHandler.post(() -> notifyResult(textToTranslate, partial, resultID, false, outputLanguage));
                    }
                    return true;
                });
                String text = result.text;
                if (result.cutShort) {
                    text = text + UNRELIABLE_MARK;   // mr11: visible warning sign
                    new nie.translator.rtranslator.tools.Diagnostics.Row("translation_loop").engine("IndicTrans2")
                            .chars(piece.length()).note("cut short at " + result.outputTokens + " tokens").log();
                }
                if (done.length() > 0) done.append(' ');
                done.append(text);
            }
        } catch (OrtException | RuntimeException e) {
            e.printStackTrace();
            if (responseListener != null) {
                mainHandler.post(() -> responseListener.onFailure(new int[]{ErrorCodes.ERROR_EXECUTING_MODEL}, 0));
            } else {
                mainHandler.post(() -> notifyError(new int[]{ErrorCodes.ERROR_EXECUTING_MODEL}, 0));
            }
            return;
        }
        final String finalResult = done.toString();
        android.util.Log.i("performance", "TRANSLATION (IndicTrans2) DONE IN: " + (System.currentTimeMillis() - initTime) + "ms");
        if (saveResults) {
            lastOutputText = new GuiMessage(new Message(finalResult), resultID, false, true);
        }
        if (responseListener != null) {
            mainHandler.post(() -> responseListener.onTranslatedText(textToTranslate, finalResult, resultID, true, outputLanguage));
        } else {
            mainHandler.post(() -> notifyResult(textToTranslate, finalResult, resultID, true, outputLanguage));
        }
        currentResultID++;
    }

    private void performTextTranslation(final String textToTranslate, final CustomLocale inputLanguage, final CustomLocale outputLanguage, int beamSize, boolean saveResults, @Nullable final TranslateListener responseListener) {
        IndicTransTranslator it2 = indicTransFor(inputLanguage, outputLanguage);
        if (it2 != null) {
            performIndicTransTranslation(it2, textToTranslate, inputLanguage, outputLanguage, saveResults, responseListener);
            return;
        }
        long initTime = System.currentTimeMillis();
        android.util.Log.i("result", "Translation input: " + textToTranslate.length() + " chars");
        if(saveResults) {
            lastInputText = new GuiMessage(new Message(textToTranslate), false, true);
        }

        //we split the input text in sentences
        ArrayList<String> textSplit = new ArrayList<>();
        BreakIterator iterator = BreakIterator.getSentenceInstance(inputLanguage.getLocale());
        iterator.setText(textToTranslate);
        int start = iterator.first();
        for (int end = iterator.next(); end != BreakIterator.DONE; start = end, end = iterator.next()) {
            textSplit.add(textToTranslate.substring(start,end));
        }
        //we rejoin separated substrings whose union does not exceed the maximum input size
        boolean joined = true;
        while (joined) {
            joined = false;
            for (int i = 1; i < textSplit.size(); i++) {
                int numTokens = tokenizer.tokenize(getNllbLanguageCode(inputLanguage.getCode()), getNllbLanguageCode(outputLanguage.getCode()), textSplit.get(i-1)).getInputIDs().length;
                int numTokens2 = tokenizer.tokenize(getNllbLanguageCode(inputLanguage.getCode()), getNllbLanguageCode(outputLanguage.getCode()), textSplit.get(i)).getInputIDs().length;
                // mr8: join sentences only up to ~60 tokens (upstream: 200). NLLB-600M degrades on long
                // multi-sentence input (repeated words, rows of dots) once passive listening sends 28 s chunks.
                if ((numTokens + numTokens2 < MAX_JOINED_TOKENS) || (numTokens2 < 5)) {
                    textSplit.set(i-1, textSplit.get(i-1) + textSplit.get(i));
                    textSplit.remove(i);
                    i = i - 1;
                    joined = true;
                }
            }
        }
        android.util.Log.i("result", "Input text splitted in "+textSplit.size()+" subtexts:");
        for (String subtext : textSplit) {
            android.util.Log.i("result", "subtext: " + subtext.length() + " chars");
        }
        android.util.Log.i("performance", "Text split done in: " + (System.currentTimeMillis() - initTime) + "ms");

        final String[] joinedStringOutput = {""};
        for(int i=0; i<textSplit.size(); i++) {
            ArrayList<Integer>[] completeBeamOutput = new ArrayList[beamSize];  //contains the "beamSize" strings produced by the decoder
            for (int j = 0; j < beamSize; j++) {
                completeBeamOutput[j] = new ArrayList<Integer>();
            }
            double[] beamsOutputsProbabilities = new double[beamSize];  //contains for each of the "beamSize" strings produced by the decoder its overall probability
            //tokenization
            long time = System.currentTimeMillis();
            TokenizerResult input = null;
            String correctedSubText = correctText(textSplit.get(i), inputLanguage.getLocale());
            input = tokenizer.tokenize(getNllbLanguageCode(inputLanguage.getCode()), getNllbLanguageCode(outputLanguage.getCode()), correctedSubText);

            android.util.Log.i("performance", "Tokenization done in: " + (System.currentTimeMillis() - time) + "ms");
            //encoder execution
            time = System.currentTimeMillis();
            OnnxTensor encoderResult = executeEncoder(input.getInputIDs(), input.getAttentionMask());
            android.util.Log.i("performance", "Encoder done in: " + (System.currentTimeMillis() - time) + "ms");
            if(encoderResult == null){
                if (responseListener != null) {
                    mainHandler.post(() -> responseListener.onFailure(new int[]{ErrorCodes.ERROR_EXECUTING_MODEL}, 0));
                } else {
                    mainHandler.post(() -> notifyError(new int[]{ErrorCodes.ERROR_EXECUTING_MODEL}, 0));
                }
                return;
            }
            //decoder execution
            final int eos = tokenizer.PieceToID("</s>");
            ArrayList<Integer> completeOutput = new ArrayList<Integer>();
            completeOutput.add(0);   //tokenizer.PieceToID("<s>")
            TranslateListener translateListener = new TranslateListener() {
                @Override
                public void onTranslatedText(String textToTranslate, String text, long resultID, boolean isFinal, CustomLocale languageOfText) {
                    //we return the partial results
                    String outputText;
                    if(joinedStringOutput[0].equals("")){
                        outputText = joinedStringOutput[0] + text;
                    } else {
                        outputText = joinedStringOutput[0] + " " + text;
                    }
                    if (saveResults) {
                        lastOutputText = new GuiMessage(new Message(outputText), currentResultID, false, false);
                    }
                    final long currentResultIDCopy = currentResultID;  //we do a copy because otherwise the currentResultID is incremented before notifying the message (due to the notification being executed in the mainThread)
                    if (responseListener != null) {
                        mainHandler.post(() -> responseListener.onTranslatedText(textToTranslate, outputText, currentResultIDCopy, false, outputLanguage));
                    } else {
                        mainHandler.post(() -> notifyResult(textToTranslate, outputText, currentResultIDCopy, false, outputLanguage));
                    }
                }

                @Override
                public void onFailure(int[] reasons, long value) {
                    //we do not return the partial results and notify an error
                    if (responseListener != null) {
                        mainHandler.post(() -> responseListener.onFailure(reasons, value));
                    } else {
                        mainHandler.post(() -> notifyError(reasons, value));
                    }
                }
            };
            if (beamSize > 1) {  //beam search
                executeCacheDecoderBeam(textToTranslate, input, encoderResult, completeBeamOutput, beamsOutputsProbabilities, outputLanguage, beamSize, translateListener);
            } else if (beamSize == 1) {  //greedy search (with kv cache)
                executeCacheDecoderGreedy(textToTranslate, input, encoderResult, completeOutput, outputLanguage, translateListener);
            }
            //we convert the ids of completeOutputs into a string and return it
            encoderResult.close();
            int[] completeOutputArray;
            if (beamSize > 1) {
                int indexMax = 0;
                for (int j = 0; j < beamSize; j++) {
                    indexMax = Utils.getIndexOfLargest(beamsOutputsProbabilities);
                }
                completeOutputArray = completeBeamOutput[indexMax].stream().mapToInt(k -> k).toArray();
            } else {
                completeOutputArray = completeOutput.stream().mapToInt(k -> k).toArray();  //converte completeOutput in un array di int
            }
            String finalSplitResult = tokenizer.decode(completeOutputArray);
            if (beamSize == 1 && lastGenerationLooped) {
                finalSplitResult = finalSplitResult + UNRELIABLE_MARK;   // mr11: visible warning sign
            }
            if(joinedStringOutput[0].equals("")){
                joinedStringOutput[0] = joinedStringOutput[0] + finalSplitResult;
            }else {
                joinedStringOutput[0] = joinedStringOutput[0] + " " + finalSplitResult;
            }
        }
        long time = System.currentTimeMillis();
        //String finalResult = tokenizer.decode(completeOutputArray);
        String finalResult = joinedStringOutput[0];
        android.util.Log.i("performance", "Detokenization done in: " + (System.currentTimeMillis() - time) + "ms");
        android.util.Log.i("performance", "TRANSLATION DONE IN: " + (System.currentTimeMillis() - initTime) + "ms");
        if (saveResults) {
            lastOutputText = new GuiMessage(new Message(finalResult), currentResultID, false, true);
        }
        final long currentResultIDCopy = currentResultID;  //we do a copy because otherwise the currentResultID is incremented before notifying the message (due to the notification being executed in the mainThread)
        if (responseListener != null) {
            mainHandler.post(() -> responseListener.onTranslatedText(textToTranslate, finalResult, currentResultIDCopy, true, outputLanguage));
        } else {
            mainHandler.post(() -> notifyResult(textToTranslate, finalResult, currentResultIDCopy, true, outputLanguage));
        }
        currentResultID++;
    }

    @Nullable
    private OnnxTensor executeEncoder(int[] inputIDs, int[] attentionMask){
        try {
            OnnxTensor inputIDsTensor = TensorUtils.convertIntArrayToTensor(onnxEnv, inputIDs);
            OnnxTensor attentionMaskTensor = TensorUtils.convertIntArrayToTensor(onnxEnv, attentionMask);
            Map<String,OnnxTensor> input = new HashMap<String,OnnxTensor>();
            OrtSession.Result embedResult = null;
            //we do the embedding separately and then we pass the result to the encoder
            Map<String,OnnxTensor> embedInput = new HashMap<String,OnnxTensor>();
            embedInput.put("input_ids", inputIDsTensor);
            embedInput.put("pre_logits", TensorUtils.createFloatTensorWithSingleValue(onnxEnv, 0, new long[]{EMPTY_BATCH_SIZE, 1, 1024}));
            embedInput.put("use_lm_head", TensorUtils.convertBooleanToTensor(onnxEnv, false));
            ArraySet<String> requestedOutputs = new ArraySet<>();
            requestedOutputs.add("embed_matrix");
            embedResult = embedAndLmHeadSession.run(embedInput, requestedOutputs);

            input.put("input_ids",inputIDsTensor);
            input.put("attention_mask",attentionMaskTensor);
            input.put("embed_matrix", (OnnxTensor) embedResult.get(0));

            OrtSession.Result result = encoderSession.run(input);
            if(embedResult != null){
                embedResult.close();
            }
            Optional<OnnxValue> output = result.get("last_hidden_state");
            //Object value = output.get().getValue();   //utile solo per il debug
            return (OnnxTensor) output.get();
        } catch (OrtException e) {
            e.printStackTrace();
            return null;
        }
    }

    public void executeCacheDecoderGreedy(String textToTranslate, TokenizerResult input, OnnxTensor encoderResult, ArrayList<Integer> completeOutput, final CustomLocale outputLanguage, @Nullable final TranslateListener responseListener){
        lastGenerationLooped = false;   // mr11
        try {
            long time = System.currentTimeMillis();
            long initialTime;
            final int eos = tokenizer.PieceToID("</s>");
            int nLayers;
            int hiddenSize;
            nLayers = 12;
            hiddenSize = 64;


            int[] input_ids;
            input_ids = new int[]{2};

            OnnxTensor inputIDsTensor = TensorUtils.convertIntArrayToTensor(onnxEnv, input_ids);
            OnnxTensor encoderAttentionMaskTensor = TensorUtils.convertIntArrayToTensor(onnxEnv, input.getAttentionMask());
            OnnxTensor decoderOutput = null;
            Map<String,OnnxTensor> decoderInput = new HashMap<String,OnnxTensor>();
            float[][][] value = null;
            float [] outputValues = null;
            int[] outputIDs = null;
            //we prepare the input of the cache initializer
            Map<String,OnnxTensor> initInput = new HashMap<String,OnnxTensor>();
            initInput.put("encoder_hidden_states", encoderResult);
            //cache initializer execution
            OrtSession.Result initResult = null;
                initResult = cacheInitSession.run(initInput);
            android.util.Log.i("performance", "Cache initialization done in: " + (System.currentTimeMillis()-time) + "ms");

            //we begin the iterative execution of the decoder
            OrtSession.Result result = null;
            OrtSession.Result oldResult = null;
            OnnxTensor emptyPreLogits = TensorUtils.createFloatTensorWithSingleValue(onnxEnv, 0, new long[]{EMPTY_BATCH_SIZE, 1, 1024});
            OnnxTensor emptyInputIds = TensorUtils.createInt64TensorWithSingleValue(onnxEnv, 0, new long[]{EMPTY_BATCH_SIZE, 2});
            int max = -1;
            int j = 1;
            while(max != eos){
                initialTime = System.currentTimeMillis();
                time = System.currentTimeMillis();
                //we prepare the decoder input
                decoderInput = new HashMap<String,OnnxTensor>();
                decoderInput.put("input_ids", inputIDsTensor);
                decoderInput.put("encoder_attention_mask", encoderAttentionMaskTensor);
                OrtSession.Result embedResult = null;
                //we do the embedding separately and then we pass the result to the encoder
                Map<String,OnnxTensor> embedInput = new HashMap<String,OnnxTensor>();
                embedInput.put("input_ids", inputIDsTensor);
                embedInput.put("pre_logits", emptyPreLogits);
                embedInput.put("use_lm_head", TensorUtils.convertBooleanToTensor(onnxEnv, false));
                ArraySet<String> requestedOutputs = new ArraySet<>();
                requestedOutputs.add("embed_matrix");
                embedResult = embedAndLmHeadSession.run(embedInput, requestedOutputs);

                decoderInput.put("embed_matrix", (OnnxTensor) embedResult.get(0));

                if(j == 1){
                    long[] shape = {1, 16, 0, hiddenSize};
                    OnnxTensor decoderPastTensor = TensorUtils.createFloatTensorWithSingleValue(onnxEnv, 0, shape);
                    for (int i = 0; i < nLayers; i++) {
                        decoderInput.put("past_key_values." + i + ".decoder.key", decoderPastTensor);
                        decoderInput.put("past_key_values." + i + ".decoder.value", decoderPastTensor);
                        decoderInput.put("past_key_values." + i + ".encoder.key", (OnnxTensor) initResult.get("present." + i + ".encoder.key").get());
                        decoderInput.put("past_key_values." + i + ".encoder.value", (OnnxTensor) initResult.get("present." + i + ".encoder.value").get());
                    }
                }else {
                    for (int i = 0; i < nLayers; i++) {
                        decoderInput.put("past_key_values." + i + ".decoder.key", (OnnxTensor) result.get("present." + i + ".decoder.key").get());
                        decoderInput.put("past_key_values." + i + ".decoder.value", (OnnxTensor) result.get("present." + i + ".decoder.value").get());
                        decoderInput.put("past_key_values." + i + ".encoder.key", (OnnxTensor) initResult.get("present." + i + ".encoder.key").get());
                        decoderInput.put("past_key_values." + i + ".encoder.value", (OnnxTensor) initResult.get("present." + i + ".encoder.value").get());
                    }
                }
                oldResult = result;
                android.util.Log.i("performance", "pre-execution of"+j+"th word done in: " + (System.currentTimeMillis()-time) + "ms");
                time = System.currentTimeMillis();
                //decoder execution (with cache)
                result = decoderSession.run(decoderInput);

                android.util.Log.i("performance", "execution of"+j+"th word done in: " + (System.currentTimeMillis()-time) + "ms");
                time = System.currentTimeMillis();

                if(oldResult != null) {
                    oldResult.close(); //serves to release the memory occupied by the result (otherwise it accumulates and increases a lot)
                    android.util.Log.i("performance", "release RAM of"+j+"th word done in: " + (System.currentTimeMillis()-time) + "ms");
                }
                if(embedResult != null) {
                    embedResult.close();
                }
                //we take the logits and the max value
                OrtSession.Result lmHeadResult = null;
                //we execute the lmHead separately to get the logits
                Map<String, OnnxTensor> lmHeadInput = new HashMap<String, OnnxTensor>();
                lmHeadInput.put("input_ids", emptyInputIds);
                lmHeadInput.put("pre_logits", (OnnxTensor) result.get("pre_logits").get());
                lmHeadInput.put("use_lm_head", TensorUtils.convertBooleanToTensor(onnxEnv, true));
                ArraySet<String> lmHeadOutputs = new ArraySet<>();
                lmHeadOutputs.add("logits");
                lmHeadResult = embedAndLmHeadSession.run(lmHeadInput, lmHeadOutputs);
                decoderOutput = (OnnxTensor) lmHeadResult.get(0);

                value = (float[][][]) decoderOutput.getValue();
                outputValues = value[0][0];
                max = Utils.getIndexOfLargest(outputValues);
                completeOutput.add(max);
                if(lmHeadResult != null){
                    lmHeadResult.close();
                }
                // mr8: stop a generation loop instead of repeating a word until the length limit
                if (trimRepetition(completeOutput)) {
                    android.util.Log.i("result", "Generation loop stopped at token " + j);
                    lastGenerationLooped = true;   // mr11
                    new nie.translator.rtranslator.tools.Diagnostics.Row("translation_loop").engine("NLLB")
                            .chars(textToTranslate.length()).note("repetition removed").log();
                    break;
                }
                //we prepare the inputs of the next iteration
                if(j == 1) {
                    input_ids[0] = tokenizer.getLanguageID(getNllbLanguageCode(outputLanguage.getCode()));
                }else{
                    input_ids[0] = max;
                }
                inputIDsTensor = TensorUtils.convertIntArrayToTensor(onnxEnv, input_ids);
                android.util.Log.i("performance", "post-execution of"+j+"th word done in: " + (System.currentTimeMillis()-time) + "ms");
                android.util.Log.i("performance", "Generation of"+j+"th word done in: " + (System.currentTimeMillis() - initialTime) + "ms");
                //we return the partial result
                outputIDs = completeOutput.stream().mapToInt(i -> i).toArray();
                String partialResult = tokenizer.decode(outputIDs);
                if(responseListener != null) {
                    responseListener.onTranslatedText(textToTranslate, partialResult, currentResultID, false, outputLanguage);
                }else{
                    notifyResult(textToTranslate, partialResult, currentResultID, false, outputLanguage);
                }
                android.util.Log.i("result", "partial result: " + partialResult.length() + " chars");
                j++;
                //early stop if the decoder is generating in loop
                if(input.getInputIDs().length > 30){  //if the input is long
                    if(j > 3*input.getInputIDs().length) {
                        lastGenerationLooped = true;   // mr11: hit the length cap
                        break;
                    }
                }else if(input.getInputIDs().length > 20){  //if the input is medium length
                    if(j > 4*input.getInputIDs().length){
                        lastGenerationLooped = true;   // mr11: hit the length cap
                        break;
                    }
                }else if(input.getInputIDs().length > 10){  //if the input is short
                    if(j > 5*input.getInputIDs().length){
                        lastGenerationLooped = true;   // mr11: hit the length cap
                        break;
                    }
                }else if(input.getInputIDs().length > 5){  //if the input is very short
                    if(j > 8*input.getInputIDs().length){
                        lastGenerationLooped = true;   // mr11: hit the length cap
                        break;
                    }
                }
            }
            if(result != null) {
                result.close();
            }
            initResult.close();

        } catch (OrtException e) {
            if(responseListener != null) {
                responseListener.onFailure(new int[]{ErrorCodes.ERROR_EXECUTING_MODEL}, 0);
            }else{
                notifyError(new int[]{ErrorCodes.ERROR_EXECUTING_MODEL}, 0);
            }
        }
    }

    // for now beam search is not included (and not updated, so it won't work with the final models) because with this implementation we have random crashes
    public void executeCacheDecoderBeam(String textToTranslate, TokenizerResult input, OnnxTensor encoderResult, ArrayList<Integer>[] completeBeamOutput, double[] beamsOutputsProbabilities, final CustomLocale outputLanguage, int beamSize, @Nullable final TranslateListener responseListener) {
        final int eos = tokenizer.PieceToID("</s>");
        int nLayers;
        int hiddenSize;
        nLayers = 12;
        hiddenSize = 64;


        try {
            long initialTime;
            long time = System.currentTimeMillis();
            int[] input_ids = new int[beamSize];
            OnnxTensor inputIDsTensor;
            inputIDsTensor = TensorUtils.convertIntArrayToTensor(onnxEnv, new int[]{2});  //for the first iteration we use input_ids = 2, with batch_size = 1

            OnnxTensor encoderAttentionMaskTensor = TensorUtils.convertIntArrayToTensor(onnxEnv, input.getAttentionMask());
            int encoderInputIdsLength = input.getInputIDs().length;
            CacheContainerNative cacheContainer = null;
            OnnxTensor decoderOutput = null;
            Map<String,OnnxTensor> decoderInput = new HashMap<String,OnnxTensor>();
            float [][][] outputValues = null;

            time = System.currentTimeMillis();
            //preparing cache initializer input
            Map<String,OnnxTensor> initInput = new HashMap<String,OnnxTensor>();
            initInput.put("encoder_hidden_states", encoderResult);
            //execution of the cache initializer
            OrtSession.Result initResult = cacheInitSession.run(initInput);
            android.util.Log.i("performance", "Cache initialization done in: " + (System.currentTimeMillis()-time) + "ms");

            time = System.currentTimeMillis();
            //we convert the fixed decoder inputs to have batch_size==beamSize
            OnnxTensor encoderResultBatched = null;
            time = System.currentTimeMillis();
            OnnxTensor encoderAttentionMaskTensorBatched;
            int[] encoderMaskFlatBatched = TensorUtils.flattenIntArrayBatched(input.getAttentionMask(), beamSize);
            encoderAttentionMaskTensorBatched = TensorUtils.createIntTensor(onnxEnv, encoderMaskFlatBatched, new long[]{beamSize, input.getAttentionMask().length});
            encoderMaskFlatBatched = null;  //free the memory
            //System.gc();
            android.util.Log.i("performance", "Mask batch initialization done in: " + (System.currentTimeMillis()-time) + "ms");
            time = System.currentTimeMillis();
            OrtSession.Result initResultBatched;
            String[] names = new String[2*nLayers];
            OnnxValue[] values = new OnnxValue[2*nLayers];
            boolean[] ownedByResult = new boolean[2*nLayers];
            Arrays.fill(ownedByResult, true);
            String[] suffixes = {"key", "value"};
            long timeExtract = 0;
            long timeBatch = 0;
            long timeCreate = 0;
            int count = 0;
            for (int i = 0; i < nLayers; i++) {
                for (String suffix: suffixes) {
                    //System.gc();
                    names[count] = "present." + i + ".encoder."+suffix;
                    long timeInner = System.currentTimeMillis();
                    float[][][] keyValue = ((float[][][][]) TensorUtils.extractValue(initResult, "present." + i + ".encoder."+suffix))[0];
                    timeExtract += System.currentTimeMillis() - timeInner;
                    timeInner = System.currentTimeMillis();
                    float[][][][] keyValueFlatBatched = TensorUtils.batchTensor(keyValue, beamSize);
                    timeBatch += System.currentTimeMillis() - timeInner;
                    timeInner = System.currentTimeMillis();
                    values[count] = TensorUtils.createFloatTensorOptimized(onnxEnv, keyValueFlatBatched, new long[]{beamSize, keyValue.length, keyValue[0].length, keyValue[0][0].length});;
                    timeCreate += System.currentTimeMillis() - timeInner;
                    count++;
                }
            }
            //the Result constructor is private but this way we can use it anyway
            Constructor<OrtSession.Result> constructor = OrtSession.Result.class.getDeclaredConstructor(names.getClass(), values.getClass(), ownedByResult.getClass());
            constructor.setAccessible(true);
            initResultBatched = constructor.newInstance(names, values, ownedByResult);
            android.util.Log.i("performance", "InitResult extract done in: " + timeExtract + "ms");
            android.util.Log.i("performance", "InitResult batch done in: " + timeBatch + "ms");
            android.util.Log.i("performance", "InitResult create done in: " + timeCreate + "ms");
            android.util.Log.i("performance", "InitResult batch initialization done in: " + (System.currentTimeMillis()-time) + "ms");

            //we begin the iterative execution of the decoder
            String[] partialResults = new String[beamSize];  //used for log
            OrtSession.Result result = null;
            OrtSession.Result oldResult = null;
            int[] max = new int[beamSize];
            int[][] beamMax = new int[beamSize][beamSize];
            int j = 1;
            OnnxTensor emptyPreLogits = TensorUtils.createFloatTensorWithSingleValue(onnxEnv, 0, new long[]{EMPTY_BATCH_SIZE, 1, 1024});
            OnnxTensor emptyPreLogitsBatch = TensorUtils.createFloatTensorWithSingleValue(onnxEnv, 0, new long[]{beamSize, 1, 1024});
            OnnxTensor emptyInputIds = TensorUtils.createInt64TensorWithSingleValue(onnxEnv, 0, new long[]{EMPTY_BATCH_SIZE, 2});
            OnnxTensor emptyInputIdsBatch = TensorUtils.createInt64TensorWithSingleValue(onnxEnv, 0, new long[]{beamSize, 2});

            while(input_ids[0] != eos){   //input_ids[0] should always contain the ultimate value generated from the text with highest probability (to be verified)
                initialTime = System.currentTimeMillis();
                time = System.currentTimeMillis();
                //we prepare the decoder input
                decoderInput = new HashMap<String,OnnxTensor>();
                OrtSession.Result embedResult = null;
                //we do the embedding separately and then we pass the result to the encoder
                Map<String,OnnxTensor> embedInput = new HashMap<String,OnnxTensor>();
                embedInput.put("input_ids", inputIDsTensor);
                embedInput.put("pre_logits", j == 1 ? emptyPreLogits : emptyPreLogitsBatch);
                embedInput.put("use_lm_head", TensorUtils.convertBooleanToTensor(onnxEnv, false));
                ArraySet<String> requestedOutputs = new ArraySet<>();
                requestedOutputs.add("embed_matrix");
                embedResult = embedAndLmHeadSession.run(embedInput, requestedOutputs);

                decoderInput.put("embed_matrix", (OnnxTensor) embedResult.get(0));

                decoderInput.put("input_ids", inputIDsTensor);
                if(j == 1){  //se è la prima iterazione
                    //we run the decoder with a batch_size = 1
                    decoderInput.put("encoder_attention_mask", encoderAttentionMaskTensor);
                    long[] shape = {1, 16, 0, hiddenSize};
                    OnnxTensor decoderPastTensor = TensorUtils.createFloatTensorWithSingleValue(onnxEnv,0, shape);
                    for (int i = 0; i < nLayers; i++) {
                        decoderInput.put("past_key_values." + i + ".decoder.key", decoderPastTensor);
                        decoderInput.put("past_key_values." + i + ".decoder.value", decoderPastTensor);
                        decoderInput.put("past_key_values." + i + ".encoder.key", (OnnxTensor) initResult.get("present." + i + ".encoder.key").get());
                        decoderInput.put("past_key_values." + i + ".encoder.value", (OnnxTensor) initResult.get("present." + i + ".encoder.value").get());
                    }
                }else {
                    if(j == 2) {
                        encoderAttentionMaskTensor.close();   //we close it because from now on we only need encoderAttentionMaskTensorBatched
                        encoderResult.close();  //we close it because from now on we only need encoderResultBatched
                        initResult.close();     //we close it because from now on we only need initResultBatched
                    }
                    //we run the decoder with batch_size = beamSize
                    decoderInput.put("encoder_attention_mask", encoderAttentionMaskTensorBatched);
                    for (int i = 0; i < nLayers; i++) {
                        decoderInput.put("past_key_values." + i + ".decoder.key", (OnnxTensor) result.get("present." + i + ".decoder.key").get());
                        decoderInput.put("past_key_values." + i + ".decoder.value", (OnnxTensor) result.get("present." + i + ".decoder.value").get());
                        decoderInput.put("past_key_values." + i + ".encoder.key", (OnnxTensor) initResultBatched.get("present." + i + ".encoder.key").get());
                        decoderInput.put("past_key_values." + i + ".encoder.value", (OnnxTensor) initResultBatched.get("present." + i + ".encoder.value").get());
                    }
                }
                oldResult = result;
                android.util.Log.i("performance", "pre-execution of"+j+"th word done in: " + (System.currentTimeMillis()-time) + "ms");
                time = System.currentTimeMillis();
                //decoder execution (with cache)
                result = decoderSession.run(decoderInput);
                android.util.Log.i("performance", "execution of"+j+"th word done in: " + (System.currentTimeMillis()-time) + "ms");
                time = System.currentTimeMillis();

                if(oldResult != null) {
                    oldResult.close(); //serves to release the memory occupied by the result (otherwise it accumulates and increases a lot)
                }
                if(embedResult != null) {
                    embedResult.close();
                }
                android.util.Log.i("performance", "release RAM of"+j+"th word done in: " + (System.currentTimeMillis()-time) + "ms");
                //we take the logits and the max value
                OrtSession.Result lmHeadResult = null;
                //we execute the lmHead separately to get the logits
                Map<String, OnnxTensor> lmHeadInput = new HashMap<String, OnnxTensor>();
                lmHeadInput.put("input_ids", j==1 ? emptyInputIds : emptyInputIdsBatch);
                lmHeadInput.put("pre_logits", (OnnxTensor) result.get("pre_logits").get());
                lmHeadInput.put("use_lm_head", TensorUtils.convertBooleanToTensor(onnxEnv, true));
                ArraySet<String> lmHeadOutputs = new ArraySet<>();
                lmHeadOutputs.add("logits");
                lmHeadResult = embedAndLmHeadSession.run(lmHeadInput, lmHeadOutputs);
                decoderOutput = (OnnxTensor) lmHeadResult.get(0);

                //we take the logits and the larger "beamSize" values
                if(j == 1) {  //if we are at the first iteration
                    //decoderOutput = (OnnxTensor) result.get("logits").get();
                    outputValues = (float[][][]) decoderOutput.getValue();
                    //the "beamSize" words with highest probability are inserted into max and added to completeBeamOutput
                    ArrayList<Integer> indexesToAvoid = new ArrayList<>();
                    for (int i = 0; i < beamSize; i++) {
                        max[i] = Utils.getIndexOfLargest(outputValues[0][0], indexesToAvoid);
                        indexesToAvoid.add(max[i]);
                        completeBeamOutput[i].add(max[i]);
                    }
                    //we insert the initial probabilities of the "beamSize" output strings into beamsOutputsProbabilities
                    for (int i = 0; i < beamSize; i++) {
                        float maxLogit = outputValues[0][0][max[i]];
                        //old version of probability calculation (softmax)
                        //beamsOutputsProbabilities[i] = Math.log(Utils.softmax(maxLogit, outputValues[0][0]));
                        //new version of probability calculation (logSumExp)
                        beamsOutputsProbabilities[i] = maxLogit - Utils.logSumExpFast(outputValues[0][0]);
                    }
                    //we prepare the inputs of the next iteration
                    for(int i=0; i<input_ids.length; i++){
                        input_ids[i] = tokenizer.getLanguageID(getNllbLanguageCode(outputLanguage.getCode()));
                    }

                    inputIDsTensor = TensorUtils.createIntTensor(onnxEnv, input_ids, new long[]{beamSize,1});
                    //we convert the cache making it have a batch_size=beamSize ("beamSize" copies of the same cache)
                    names = new String[2*nLayers+1];
                    values = new OnnxValue[2*nLayers+1];
                    ownedByResult = new boolean[2*nLayers+1];
                    Arrays.fill(ownedByResult, true);
                    names[0] = "logits";
                    values[0] = decoderOutput;  //result.get("logits").get();
                    suffixes = new String[]{"key", "value"};
                    count = 1;
                    for (int i = 0; i < nLayers; i++) {
                        for (String suffix: suffixes) {
                            names[count] = "present." + i + ".decoder."+suffix;
                            float[][][] keyValue = ((float[][][][]) TensorUtils.extractValue(result, "present." + i + ".decoder."+suffix))[0];
                            float[] keyValueFlatBatched = TensorUtils.flattenFloatArrayBatched(keyValue, beamSize);
                            values[count] = TensorUtils.createFloatTensor(onnxEnv, keyValueFlatBatched, new long[]{beamSize, keyValue.length, keyValue[0].length, keyValue[0][0].length});;
                            count++;
                        }
                    }
                    result.close();
                    //the Result constructor is private but this way we can use it anyway
                    constructor = OrtSession.Result.class.getDeclaredConstructor(names.getClass(), values.getClass(), ownedByResult.getClass());
                    constructor.setAccessible(true);
                    result = constructor.newInstance(names, values, ownedByResult);

                }else{
                    //decoderOutput = (OnnxTensor) result.get("logits").get();
                    outputValues = (float[][][]) decoderOutput.getValue();
                    //for each of the "beamSize" decoder outputs, the "beamSize" words with the highest probability are inserted into beamMax
                    for(int k=0; k < beamSize; k++) {
                        ArrayList<Integer> indexesToAvoid = new ArrayList<>();
                        for (int i = 0; i < beamSize; i++) {
                            beamMax[k][i] = Utils.getIndexOfLargest(outputValues[k][0], indexesToAvoid);
                            indexesToAvoid.add(beamMax[k][i]);
                        }
                    }
                    //Now beamMax will contain for each decoder output ("beamSize" outputs) the "beamSize" words with highest probability,
                    // so for each output we calculate its overall probability for each of its "beamSize" words with highest probability
                    long timeSoftmax = System.currentTimeMillis();
                    double[] beamsOutputsProbabilitiesTemp = new double[beamSize*beamSize];
                    for(int k=0; k < beamSize; k++) {
                        //old version of probability calculation (softmax)
                        /*for (int i = 0; i < beamSize; i++) {
                            beamsOutputsProbabilitiesTemp[(k*beamSize)+i] = beamsOutputsProbabilities[k] + Math.log(Utils.softmax(outputValues[k][0][beamMax[k][i]], outputValues[k][0]));
                            if(beamMax[k][i] == eos){
                                beamsOutputsProbabilitiesTemp[(k*beamSize)+i] = beamsOutputsProbabilitiesTemp[(k*beamSize)+i]/EOS_PENALTY;
                            }
                        }*/
                        //new version of probability calculation (logSumExp)
                        double logSumExp = Utils.logSumExpFast(outputValues[k][0]);
                        for (int i = 0; i < beamSize; i++) {
                            float maxLogit = outputValues[k][0][beamMax[k][i]];
                            beamsOutputsProbabilitiesTemp[(k*beamSize)+i] = beamsOutputsProbabilities[k] + maxLogit - logSumExp;
                            if(beamMax[k][i] == eos){
                                beamsOutputsProbabilitiesTemp[(k*beamSize)+i] = beamsOutputsProbabilitiesTemp[(k*beamSize)+i]/EOS_PENALTY;
                            }
                        }
                    }
                    android.util.Log.i("performance", "softmax done in: " + (System.currentTimeMillis()-timeSoftmax) + "ms");
                    // Now we save in maxProbabilities the indices of the "beamSize" words generated by the decoder that have the
                    // highest overall probability with their respective output sentences and then we will use them as the next inputs
                    ArrayList<Integer> indexesToAvoid = new ArrayList<>();
                    int[] maxProbabilities = new int[beamSize];
                    for(int i=0; i<beamSize; i++){
                        maxProbabilities[i] = Utils.getIndexOfLargest(beamsOutputsProbabilitiesTemp, indexesToAvoid);
                        indexesToAvoid.add(maxProbabilities[i]);
                    }
                    // we update the probabilities of the "beamSize" output strings in beamsOutputsProbabilities,
                    // and add the "beamSize" words with higher probability (each to its own output string) to completeBeamOutput
                    ArrayList<Integer>[]  oldCompleteBeamOutput = completeBeamOutput.clone();
                    for (int i = 0; i < beamSize; i++) {
                        beamsOutputsProbabilities[i] = beamsOutputsProbabilitiesTemp[maxProbabilities[i]];
                        completeBeamOutput[i] = (ArrayList<Integer>) oldCompleteBeamOutput[maxProbabilities[i]/beamSize].clone();
                        completeBeamOutput[i].add(beamMax[maxProbabilities[i]/beamSize][maxProbabilities[i]%beamSize]);
                    }
                    //we prepare the inputs of the next iteration
                    for (int i = 0; i < beamSize; i++) {
                        input_ids[i] = beamMax[maxProbabilities[i]/beamSize][maxProbabilities[i]%beamSize];
                    }
                    inputIDsTensor = TensorUtils.createIntTensor(onnxEnv, input_ids, new long[]{beamSize,1});
                    long timeCache = System.currentTimeMillis();
                    CacheContainerNative oldCache = cacheContainer;
                    cacheContainer = new CacheContainerNative(onnxEnv, result, nLayers, beamSize, 16, j, hiddenSize);
                    if(oldCache != null){
                        oldCache.close();
                    }
                    android.util.Log.i("performance", "cache creation done in: " + (System.currentTimeMillis()-timeCache) + "ms");
                    int[] indexes = new int[beamSize];
                    for(int i=0; i<beamSize; i++){
                        indexes[i] = maxProbabilities[i]/beamSize;
                    }
                    timeCache = System.currentTimeMillis();
                    cacheContainer.reorder(indexes);
                    android.util.Log.i("performance", "cache reorder done in: " + (System.currentTimeMillis()-timeCache) + "ms");
                }
                android.util.Log.i("performance", "post-execution of" + j + "th word done in: " + (System.currentTimeMillis() - time) + "ms");
                android.util.Log.i("performance", "Generation of" + j + "th word done in: " + (System.currentTimeMillis() - initialTime) + "ms");
                // we return the partial result with the highest probability
                int indexMax = 0;
                for(int i=0; i<beamSize; i++){
                    indexMax = Utils.getIndexOfLargest(beamsOutputsProbabilities);
                }
                int [] outputIDs = completeBeamOutput[indexMax].stream().mapToInt(k -> k).toArray();
                String partialResult = tokenizer.decode(outputIDs);
                if(responseListener != null) {
                    responseListener.onTranslatedText(textToTranslate, partialResult, currentResultID, false, outputLanguage);
                }else {
                    notifyResult(textToTranslate, partialResult, currentResultID, false, outputLanguage);
                }
                j++;
                for(int i=0; i<beamSize; i++){
                    partialResults[i] = tokenizer.decode(completeBeamOutput[i].stream().mapToInt(k -> k).toArray());
                    android.util.Log.i("result "+i, partialResults[i].length() + " chars");
                }
            }

            if(result != null) {
                result.close();
            }
            initResult.close();
            if(cacheContainer != null) {
                cacheContainer.close();
            }
            if (encoderAttentionMaskTensorBatched != null) {
                encoderAttentionMaskTensorBatched.close();
            }
            if(encoderResultBatched != null) {
                encoderResultBatched.close();
            }
            initResultBatched.close();

        } catch (OrtException | InvocationTargetException | NoSuchMethodException |
                 IllegalAccessException | InstantiationException e) {
            e.printStackTrace();
            if(responseListener != null) {
                mainHandler.post(() -> responseListener.onFailure(new int[]{ErrorCodes.ERROR_EXECUTING_MODEL}, 0));
            }else{
                mainHandler.post(() -> notifyError(new int[]{ErrorCodes.ERROR_EXECUTING_MODEL}, 0));
            }
        }
    }

    public long incrementCurrentResultID(){
        currentResultID++;
        return currentResultID-1;
    }

    public long getCurrentResultID(){
        return currentResultID;
    }

    private String correctText(String text, Locale locale){
        String correctedText = text;
        String language = locale.getLanguage();
        //we add an eventual period if missing (or in general a terminator symbol)
        if(!language.equals("th")) {
            correctedText = correctedText.trim();   //we remove eventual white space from both ends of the text
            if(correctedText.length() >= 2) {
                if (!Character.isLetterOrDigit(correctedText.charAt(correctedText.length() - 1))) {
                    return correctedText;
                }
                return correctedText + getSentenceTerminator(locale);
            }
        }
        return text;
    }

    private static String getSentenceTerminator(Locale locale) {
        // Assuming most languages use a period (.)
        // Add custom cases for specific languages as needed
        String language = locale.getLanguage();
        switch (language) {
            case "zh": // Chinese
            case "ja": // Japanese
            case "ko": // Korean
                return "。"; // Ideographic full stop
            case "hi": // Hindi
                return "।";
            case "my": // Burmese
                return "။"; // Burmese full stop
            // Add other cases as needed for more languages
            default:
                return ".";
        }
    }


    /** mr15: only Marathi and English, so the 200-language NLLB code list is no longer loaded. */
    private void initializeNllbLanguagesCodes(Context context){
        nllbLanguagesCodes.put("mr", "mar_Deva");
        nllbLanguagesCodes.put("en", "eng_Latn");
    }

    private String getNllbLanguageCode(String languageCode){
        if(nllbLanguagesCodes != null) {
            String nllbCode = nllbLanguagesCodes.get(languageCode);
            if (nllbCode == null) {
                Log.e("error", "Error Converting Language code " + languageCode + " to NLLB code");
                return languageCode;
            } else {
                return nllbCode;
            }
        }else{
            Log.e("error", "Error Converting Language code " + languageCode + " to NLLB code, the NllbLanguagesCodes are not initialized");
            return languageCode;
        }
    }




    private interface TranslatorListener {
        void onFailure(int[] reasons, long value);
    }
}
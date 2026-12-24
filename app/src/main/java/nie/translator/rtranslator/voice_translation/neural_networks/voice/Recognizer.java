/*
 * Copyright (C) 2017 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copyFile of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package nie.translator.rtranslator.voice_translation.neural_networks.voice;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.util.Log;

import org.w3c.dom.Document;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;
import java.io.IOException;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import ai.onnxruntime.extensions.OrtxPackage;
import nie.translator.rtranslator.Global;
import nie.translator.rtranslator.R;
import nie.translator.rtranslator.tools.CustomLocale;
import nie.translator.rtranslator.tools.ErrorCodes;
import nie.translator.rtranslator.tools.nn.TensorUtils;
import nie.translator.rtranslator.tools.nn.Utils;
import nie.translator.rtranslator.voice_translation.neural_networks.NeuralNetworkApi;


public class Recognizer extends NeuralNetworkApi {
    private static final int MAX_TOKENS_PER_SECOND = 30;
    private static final int MAX_TOKENS = 445;   //if we generate more than this quantity of tokens for a transcription we have an error
    public static final String UNDEFINED_TEXT = "[(und)]";
    private ArrayList<RecognizerListener> callbacks = new ArrayList<>();
    private ArrayList<RecognizerMultiListener> multiCallbacks = new ArrayList<>();
    private boolean recognizing = false;
    private ArrayDeque<DataContainer> dataToRecognize = new ArrayDeque<>();
    private final Object lock = new Object();
    // mr5: one worker thread processes utterances strictly in arrival order, so continuous
    // listening can queue speech while earlier speech is still being recognized
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    // mr5: dedicated Marathi model (null if missing, then Whisper handles Marathi as before)
    private volatile IndicConformerRecognizer indicRecognizer;
    private volatile ParakeetRecognizer parakeet;   // mr19: English recogniser (Whisper is the fallback)
    private volatile PunctuationRestorer punctuation;   // mr17: null when not bundled
    // mr5: logit margin for Whisper's Marathi-vs-other language ID (see isMarathiSpoken)
    private static final float MARATHI_LID_MARGIN = 4.0f;
    // mr6: at most this many utterances wait for recognition (about 2 MB each at 30 s). When the
    // queue is full the oldest waiting utterance is skipped, so listening stays close to live.
    public static final int MAX_QUEUE = 20;
    private volatile String lastEngine = "";
    private volatile float lastLidMr = Float.NaN, lastLidOther = Float.NaN;
    private volatile long lastLidMs = -1;   // mr11
    private long inProgressQueuedAt = -1;   // mr11: queue time of the utterance being recognized (guarded by lock)
    private QueueListener queueListener;

    /** mr6: told when utterances are skipped or the backlog grows. Called on the worker thread. */
    public interface QueueListener {
        /** mr11: behindMs is the age of the oldest waiting utterance, i.e. how far behind live speech. */
        void onBacklog(int waiting, long behindMs);
        void onSkipped(int totalSkipped);
    }
    private int skippedCount = 0;

    public void setQueueListener(QueueListener listener) {
        queueListener = listener;
    }

    /** mr6: "IndicConformer" when the Marathi model is loaded, otherwise "Whisper". */
    public String getMarathiEngineName() {
        IndicConformerRecognizer indic = indicRecognizer;
        if (indic == null && !marathiTried) return "IndicConformer (loads when first used)";
        return indic != null ? "IndicConformer " + indic.getDecoderName() : "Whisper";
    }

    /** mr17: true when Marathi gets full stops and question marks before translation. */
    public boolean hasPunctuation() {
        return punctuation != null;
    }

    private static final String[] LANGUAGES = {
            "en",
            "zh",
            "de",
            "es",
            "ru",
            "ko",
            "fr",
            "ja",
            "pt",
            "tr",
            "pl",
            "ca",
            "nl",
            "ar",
            "sv",
            "it",
            "id",
            "hi",
            "fi",
            "vi",
            "he",
            "uk",
            "el",
            "ms",
            "cs",
            "ro",
            "da",
            "hu",
            "ta",
            "no",
            "th",
            "ur",
            "hr",
            "bg",
            "lt",
            "la",
            "mi",
            "ml",
            "cy",
            "sk",
            "te",
            "fa",
            "lv",
            "bn",
            "sr",
            "az",
            "sl",
            "kn",
            "et",
            "mk",
            "br",
            "eu",
            "is",
            "hy",
            "ne",
            "mn",
            "bs",
            "kk",
            "sq",
            "sw",
            "gl",
            "mr",
            "pa",
            "si",
            "km",
            "sn",
            "yo",
            "so",
            "af",
            "oc",
            "ka",
            "be",
            "tg",
            "sd",
            "gu",
            "am",
            "yi",
            "lo",
            "uz",
            "fo",
            "ht",
            "ps",
            "tk",
            "nn",
            "mt",
            "sa",
            "lb",
            "my",
            "bo",
            "tl",
            "mg",
            "as",
            "tt",
            "haw",
            "ln",
            "ha",
            "ba",
            "jw",
            "su",
            "yue"
    };

    private final int START_TOKEN_ID = 50258;
    private final int TRANSCRIBE_TOKEN_ID = 50359;
    private final int NO_TIMESTAMPS_TOKEN_ID = 50363;

    private OrtSession session;
    private OrtSession initSession;
    private OrtSession encoderSession;
    private OrtSession cacheInitSession;
    private OrtSession decoderSession;
    private OrtSession detokenizerSession;
    private OrtEnvironment onnxEnv;


    public Recognizer(Global global, final boolean returnResultOnlyAtTheEnd, final NeuralNetworkApi.InitListener initListener) {
        this.global = global;
        //onnxEnv = OrtEnvironment.getEnvironment(OrtLoggingLevel.ORT_LOGGING_LEVEL_VERBOSE);
        onnxEnv = OrtEnvironment.getEnvironment();

        String modelInitPath = global.getFilesDir().getPath() + "/Whisper_initializer.onnx";
        String encoderPath = global.getFilesDir().getPath() + "/Whisper_encoder.onnx";
        String decoderPath = global.getFilesDir().getPath() + "/Whisper_decoder.onnx";
        String cacheInitPath = global.getFilesDir().getPath() + "/Whisper_cache_initializer.onnx";
        String detokenizerPath = global.getFilesDir().getPath() + "/Whisper_detokenizer.onnx";

        this.modelInitPath = modelInitPath;
        this.encoderPath = encoderPath;
        this.decoderPath = decoderPath;
        this.cacheInitPath = cacheInitPath;
        this.detokenizerPath = detokenizerPath;
        // mr30: speech models load the first time each language is needed (or when its mic button is
        // pressed), not at start. Reading and typing need no speech model at all, which keeps the app
        // around 0.6 GB instead of 2.2-2.4 GB while WhatsApp is open beside it.
        new Thread(new Runnable() {
            @Override
            public void run() {
                initListener.onInitializationFinished();
            }
        }).start();
    }

    private final String modelInitPath, encoderPath, decoderPath, cacheInitPath, detokenizerPath;
    private final Object loadLock = new Object();
    private volatile boolean englishTried = false, marathiTried = false;

    /** mr30: loads the English recogniser (Parakeet, else Whisper) once; blocking, call off the main thread. */
    public void ensureEnglish() {
        if (englishTried) return;
        synchronized (loadLock) {
            if (englishTried) return;
            try {
                long pkStart = SystemClock.elapsedRealtime();
                parakeet = ParakeetRecognizer.create(global, onnxEnv);
                new nie.translator.rtranslator.tools.Diagnostics.Row("english_engine").engine(parakeet != null ? "Parakeet TDT 0.6B" : "Whisper")
                        .workMs(SystemClock.elapsedRealtime() - pkStart).note("loaded on first use").log();
                if (parakeet == null) {
                    OrtSession.SessionOptions initSessionOptions = new OrtSession.SessionOptions();
                    initSessionOptions.addConfigEntry("session.intra_op.allow_spinning", "0");   // mr7
                    initSessionOptions.registerCustomOpLibrary(OrtxPackage.getLibraryPath());
                    initSessionOptions.setCPUArenaAllocator(false);
                    initSessionOptions.setMemoryPatternOptimization(false);
                    initSessionOptions.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.NO_OPT);
                    initSession = onnxEnv.createSession(modelInitPath, initSessionOptions);

                    OrtSession.SessionOptions encoderSessionOptions = new OrtSession.SessionOptions();
                    encoderSessionOptions.addConfigEntry("session.intra_op.allow_spinning", "0");   // mr7
                    encoderSessionOptions.registerCustomOpLibrary(OrtxPackage.getLibraryPath());
                    // mr14: always the low-memory setting. Upstream kept an ONNX memory arena for the
                    // encoder on phones with more than 7 GB (the Pixel 7 has 8 GB); together with
                    // IndicConformer, IndicTrans2 and NLLB the app reached 2.85 GB and Android closed it.
                    encoderSessionOptions.setCPUArenaAllocator(false);
                    encoderSessionOptions.setMemoryPatternOptimization(false);
                    encoderSessionOptions.setSymbolicDimensionValue("batch_size", 1);
                    encoderSessionOptions.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.NO_OPT);
                    encoderSession = onnxEnv.createSession(encoderPath, encoderSessionOptions);

                    OrtSession.SessionOptions cacheSessionOptions = new OrtSession.SessionOptions();
                    cacheSessionOptions.addConfigEntry("session.intra_op.allow_spinning", "0");   // mr7
                    cacheSessionOptions.registerCustomOpLibrary(OrtxPackage.getLibraryPath());
                    cacheSessionOptions.setCPUArenaAllocator(false);
                    cacheSessionOptions.setMemoryPatternOptimization(false);
                    cacheSessionOptions.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.NO_OPT);
                    cacheInitSession = onnxEnv.createSession(cacheInitPath, cacheSessionOptions);

                    OrtSession.SessionOptions decoderSessionOptions = new OrtSession.SessionOptions();
                    decoderSessionOptions.addConfigEntry("session.intra_op.allow_spinning", "0");   // mr7
                    decoderSessionOptions.registerCustomOpLibrary(OrtxPackage.getLibraryPath());
                    decoderSessionOptions.setCPUArenaAllocator(false);
                    decoderSessionOptions.setMemoryPatternOptimization(false);
                    decoderSessionOptions.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.NO_OPT);
                    decoderSession = onnxEnv.createSession(decoderPath, decoderSessionOptions);

                    OrtSession.SessionOptions detokenizerSessionOptions = new OrtSession.SessionOptions();
                    detokenizerSessionOptions.registerCustomOpLibrary(OrtxPackage.getLibraryPath());
                    detokenizerSessionOptions.setCPUArenaAllocator(false);
                    detokenizerSessionOptions.setMemoryPatternOptimization(false);
                    //detokenizerSessionOptions.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.NO_OPT);
                    detokenizerSession = onnxEnv.createSession(detokenizerPath, detokenizerSessionOptions);
                }
            } catch (OrtException | RuntimeException e) {
                e.printStackTrace();
                new nie.translator.rtranslator.tools.Diagnostics.Row("english_engine").engine("none").note("load failed: " + e.getMessage()).log();
            } finally {
                englishTried = true;
            }
        }
    }

    /** mr30: loads IndicConformer and the punctuation model once; blocking, call off the main thread. */
    public void ensureMarathi() {
        if (marathiTried) return;
        synchronized (loadLock) {
            if (marathiTried) return;
            try {
                long indicStart = SystemClock.elapsedRealtime();
                indicRecognizer = IndicConformerRecognizer.create(global, onnxEnv);
                new nie.translator.rtranslator.tools.Diagnostics.Row("marathi_engine").engine(getMarathiEngineName())
                        .workMs(SystemClock.elapsedRealtime() - indicStart).note("loaded on first use").log();
            } catch (RuntimeException e) {
                e.printStackTrace();
            } finally {
                marathiTried = true;
            }
        }
        ensurePunctuation();
    }

    private volatile boolean punctuationTried = false;

    /** mr30: the punctuation model alone (typed Marathi needs it without the speech model). */
    public void ensurePunctuation() {
        if (punctuationTried) return;
        synchronized (loadLock) {
            if (punctuationTried) return;
            try {
                long punctStart = SystemClock.elapsedRealtime();
                punctuation = PunctuationRestorer.create(global, onnxEnv);
                new nie.translator.rtranslator.tools.Diagnostics.Row("punctuation_engine").engine(punctuation != null ? "Cadence-Fast" : "none")
                        .workMs(SystemClock.elapsedRealtime() - punctStart).note("loaded on first use").log();
            } catch (RuntimeException e) {
                e.printStackTrace();
            } finally {
                punctuationTried = true;
            }
        }
    }

    /** mr30: starts loading the recogniser for this language in the background (mic button pressed). */
    public void preload(final String languageCode) {
        touch();   // mr57: a mic press keeps the models for another timeout
        if ("mr".equals(languageCode) ? marathiTried : englishTried) return;
        if (nie.translator.rtranslator.chat.CallMemory.small(global)) {   // mr125: never both speech models at once
            worker.execute(() -> {
                closeOther(languageCode, "small phone, other language");
                if ("mr".equals(languageCode)) ensureMarathi(); else ensureEnglish();
            });
            return;
        }
        new Thread(() -> {
            if ("mr".equals(languageCode)) ensureMarathi(); else ensureEnglish();
        }, "speech-preload").start();
    }

    // ---------------------------------------------------------------- mr57: idle unload
    // The speech models are the big memory users (Parakeet ~0.7 GB, IndicConformer 600M ~0.7 GB; the two
    // translators together ~0.8 GB stay loaded). After a quiet spell the speech models are closed and
    // load again (3-4 s) on the next use. Timeouts measured 2026-12-12 (pre-beta review):
    //  - in person: gaps between the owner's Marathi dictations on the Dec 2-7 trip (1,043 gaps): median
    //    1.9 min, 90% within 8.5 min, 91% within 10 min  -> 10 min.
    //  - messaging (WhatsApp voice notes, Quick translate): app logs mr31-mr51, 12 gaps: 9 of the 10 gaps
    //    under an hour were under 65 s, one was 10.6 min  -> 2 min (re-tune from family logs weekly).
    public static final long IDLE_IN_PERSON_MS = 10 * 60_000L;
    public static final long IDLE_MESSAGING_MS = 2 * 60_000L;
    private volatile boolean messagingUse = false;
    private volatile long lastUseMs = 0;
    private final android.os.Handler idleHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable idleCheck = () -> worker.execute(this::unloadIfIdle);

    /** mr57: what the next recognitions are for (messaging = voice notes / Quick translate; else in person). */
    public void setMessagingUse(boolean messaging) {
        messagingUse = messaging;
    }

    public boolean isMessagingUse() {
        return messagingUse;
    }

    private long idleTimeout() {
        return messagingUse ? IDLE_MESSAGING_MS : IDLE_IN_PERSON_MS;
    }

    /** mr57: the speech models were just used (or are about to be): restart the idle countdown. */
    private void touch() {
        lastUseMs = SystemClock.elapsedRealtime();
        idleHandler.removeCallbacks(idleCheck);
        idleHandler.postDelayed(idleCheck, idleTimeout());
    }

    /**
     * mr122 (Fire tablet 2 kill 12-21): low-memory call, speaker changed language: on the worker, close the other
     * language's model FIRST, then load this one. Two steps on one queue, so the two models are never loaded together.
     */
    public void switchTo(final String languageCode) {
        touch();
        keepOnly(languageCode);
        worker.execute(() -> {
            if ("mr".equals(languageCode)) ensureMarathi(); else ensureEnglish();
        });
    }

    /** mr120 (low-memory call): closes the other language's speech model, on the worker. */
    public void keepOnly(final String languageCode) {
        worker.execute(() -> closeOther(languageCode, "low-memory call"));
    }

    /**
     * Closes the other language's speech model. Only on the worker, so it never closes one that is recognising.
     * mr125 (device test 12-23): switching Marathi/English on the Translate screen or in a message box loaded the second
     * model beside the first and Android killed Gappa on both 3 GB Fires.
     */
    private void closeOther(String languageCode, String why) {
        synchronized (loadLock) {
            boolean mr = "mr".equals(languageCode);
            String closed = "";
            if (mr && parakeet != null) {
                parakeet.close();
                parakeet = null;
                englishTried = false;
                closed = "Parakeet";
            }
            if (!mr && indicRecognizer != null) {
                indicRecognizer.close();
                indicRecognizer = null;
                marathiTried = false;
                closed = "IndicConformer";
            }
            if (!closed.isEmpty()) new nie.translator.rtranslator.tools.Diagnostics.Row("speech_unload").engine(closed).note(why).log();
        }
    }

    /** mr57: runs on the recognition worker, so it never overlaps a recognition. */
    private void unloadIfIdle() {
        long idle = SystemClock.elapsedRealtime() - lastUseMs;
        long timeout = idleTimeout();
        synchronized (lock) {
            if (recognizing || !dataToRecognize.isEmpty()) return;   // touch() reschedules after this one
        }
        if (idle < timeout - 1000) {
            idleHandler.removeCallbacks(idleCheck);
            idleHandler.postDelayed(idleCheck, timeout - idle);
            return;
        }
        synchronized (loadLock) {
            ParakeetRecognizer pk = parakeet;
            IndicConformerRecognizer indic = indicRecognizer;
            PunctuationRestorer punct = punctuation;
            if (punct != null) {   // mr114 (review P6): the punctuation model goes with them (reloads on next use)
                punctuation = null;
                punctuationTried = false;
                punct.close();
            }
            if (pk == null && indic == null) return;
            parakeet = null;
            indicRecognizer = null;
            if (pk != null) {
                pk.close();
                englishTried = false;
            }
            if (indic != null) {
                indic.close();
                marathiTried = false;
            }
            new nie.translator.rtranslator.tools.Diagnostics.Row("speech_unload")
                    .engine((pk != null ? "Parakeet" : "") + (pk != null && indic != null ? "+" : "") + (indic != null ? "IndicConformer" : ""))
                    .note("idle " + idle / 1000 + " s (" + (messagingUse ? "messaging" : "in person") + " timeout " + timeout / 60000 + " min)").log();
        }
    }

    /**
     * Recognizes the speech audio. This method should be called every time a chunk of byte buffer
     * is returned from onVoice.
     *
     * @param data The audio data.
     */
    public void recognize(final float[] data, int beamSize, final String languageCode) {
        if (data != null) {
            enqueue(new DataContainer(data, beamSize, languageCode));
        }
    }

    /**
     * ChatGPT build-12 review A5 (12-20): a request whose result (or error) goes ONLY to its owner, never to the other
     * listeners, and whose owner never hears anyone else's. Used by calls and the chat mic, so a call caption can't pick
     * up the Translate mic's speech (or the other way round) when both are in use.
     */
    public void recognizeFor(final RecognizerListener owner, final float[] data, int beamSize, final String languageCode) {
        if (data != null) {
            DataContainer d = new DataContainer(data, beamSize, languageCode);
            d.owner = owner;
            enqueue(d);
        }
    }

    private volatile RecognizerListener currentOwner;   // review A5: owner of the request being recognised now (worker thread)

    public void recognize(final float[] data, int beamSize, final String languageCode1, final String languageCode2) {
        if (data != null) {
            enqueue(new DataContainer(data, beamSize, languageCode1, languageCode2));
        }
    }

    private void enqueue(final DataContainer data) {
        data.queuedAt = SystemClock.elapsedRealtime();
        int waitingNow;
        long behindMs;
        boolean skipped = false;
        synchronized (lock) {
            if (dataToRecognize.size() >= MAX_QUEUE) {
                DataContainer dropped = dataToRecognize.pollFirst();
                skipped = dropped != null;
            }
            dataToRecognize.addLast(data);
            waitingNow = dataToRecognize.size();
            DataContainer oldest = dataToRecognize.peekFirst();
            long earliest = oldest != null ? oldest.queuedAt : data.queuedAt;
            if (inProgressQueuedAt >= 0 && inProgressQueuedAt < earliest) earliest = inProgressQueuedAt;
            behindMs = data.queuedAt - earliest;
        }
        QueueListener listener = queueListener;
        if (skipped) {
            skippedCount++;
            new nie.translator.rtranslator.tools.Diagnostics.Row("queue_skip").queueWaiting(waitingNow).note("queue full; oldest utterance skipped").log();
            if (listener != null) listener.onSkipped(skippedCount);
        } else if (listener != null && recognizing) {
            listener.onBacklog(waitingNow, behindMs);
        }
        worker.execute(new Runnable() {
            @Override
            public void run() {
                DataContainer next;
                int waiting;
                synchronized (lock) {
                    next = dataToRecognize.pollFirst();
                    waiting = dataToRecognize.size();
                    recognizing = true;
                    inProgressQueuedAt = next != null ? next.queuedAt : -1;
                }
                currentOwner = next != null ? next.owner : null;
                if (next != null) {
                    Log.i("performance", "Recognition starts after " + (SystemClock.elapsedRealtime() - next.queuedAt) + "ms in queue, " + waiting + " more waiting");
                    try {
                        long workStart = SystemClock.elapsedRealtime();
                        lastEngine = "";
                        lastLidMr = Float.NaN;
                        lastLidOther = Float.NaN;
                        lastLidMs = -1;
                        lastResultChars = -1;
                        recognize(next);
                        nie.translator.rtranslator.tools.Diagnostics.Row row = new nie.translator.rtranslator.tools.Diagnostics.Row("recognition")
                                .engine(lastEngine).audioMs(next.data.length / 16).queueWaitMs(workStart - next.queuedAt)
                                .queueWaiting(waiting).workMs(SystemClock.elapsedRealtime() - workStart)
                                .note(next.languageCode + (next.languageCode2 != null ? "+" + next.languageCode2 : "") + (messagingUse ? " messaging" : " in person"));   // mr57: mode, for timeout tuning
                        if (!Float.isNaN(lastLidMr)) row.lid(lastLidMr, lastLidOther);
                        if (lastLidMs >= 0) row.lidMs(lastLidMs);
                        if (lastResultChars >= 0) row.chars(lastResultChars);   // mr14: 0 = nothing usable heard
                        row.backlogMs(workStart - next.queuedAt);
                        row.log();
                    } catch (RuntimeException e) {
                        e.printStackTrace();
                        notifyError(new int[]{ErrorCodes.ERROR_EXECUTING_MODEL}, 0);
                    }
                }
                currentOwner = null;
                synchronized (lock) {
                    recognizing = !dataToRecognize.isEmpty();
                    inProgressQueuedAt = -1;
                }
                if (next != null) touch();   // mr57
            }
        });
    }

    /** Number of utterances waiting to be recognized (not counting the one in progress). */
    public int getQueueLength() {
        synchronized (lock) {
            return dataToRecognize.size();
        }
    }

    /** mr26: the Marathi punctuation model (null until loaded or when missing), also used for typed Marathi. */
    public PunctuationRestorer getPunctuation() {
        ensurePunctuation();   // mr30: blocking on first use; callers are off the main thread
        return punctuation;
    }

    private boolean useIndicFor(String languageCode) {
        return indicRecognizer != null && IndicConformerRecognizer.LANGUAGE_CODE.equals(languageCode);
    }

    /** Recognizes Marathi with IndicConformer; returns null if it fails. */
    private IndicConformerRecognizer.Result recognizeMarathi(float[] audio) {
        try {
            IndicConformerRecognizer.Result result = indicRecognizer.transcribe(audio);
            lastEngine = lastEngine.isEmpty() ? "IndicConformer" : lastEngine + "+IndicConformer";
            PunctuationRestorer punct = punctuation;
            nie.translator.rtranslator.tools.Unsure.heard(result.text, result.sure);   // mr123: words to underline
            if (punct != null && !result.text.isEmpty()) {
                // mr17: add full stops and question marks before the text goes to the translator
                long punctStart = SystemClock.elapsedRealtime();
                String punctuated = punct.restore(result.text);
                new nie.translator.rtranslator.tools.Diagnostics.Row("punctuation").engine("Cadence-Fast")
                        .workMs(SystemClock.elapsedRealtime() - punctStart).chars(punctuated.length())
                        .note(punct.lastQuestions + " question marks; " + punct.lastStops + " sentence ends").log();
                result = new IndicConformerRecognizer.Result(punctuated, result.score, result.sure);
            }
            // mr6: no transcript text in logs (privacy)
            android.util.Log.i("result", "IndicConformer result: " + result.text.length() + " chars (score " + result.score + ")");
            return result;
        } catch (OrtException | RuntimeException e) {
            e.printStackTrace();
            return null;
        }
    }

    private void recognize(DataContainer data) {
        if (data != null) {   // mr30: models load on first use (worker thread)
            if (data.languageCode2 == null && nie.translator.rtranslator.chat.CallMemory.small(global)) closeOther(data.languageCode, "small phone, other language");   // mr125
            if ("mr".equals(data.languageCode) || "mr".equals(data.languageCode2)) ensureMarathi();
            if (!"mr".equals(data.languageCode) || data.languageCode2 != null) ensureEnglish();
        }
        // mr5: Marathi-only request (manual Marathi mic, or conversation mode): IndicConformer only
        if (data != null && data.languageCode2 == null && useIndicFor(data.languageCode)) {
            IndicConformerRecognizer.Result result = recognizeMarathi(data.data);
            if (result != null) {
                notifyResult(result.text.isEmpty() ? UNDEFINED_TEXT : result.text, data.languageCode, result.score, true);
                return;
            }
            // otherwise fall through to Whisper
        }
        // mr19: English button: Parakeet
        if (data != null && data.languageCode2 == null && parakeet != null && ParakeetRecognizer.LANGUAGE_CODE.equals(data.languageCode)) {
            try {
                ParakeetRecognizer.Result result = parakeet.transcribe(data.data);
                lastEngine = "Parakeet";
                lastResultChars = result.text.length();
                notifyResult(result.text.isEmpty() ? UNDEFINED_TEXT : result.text, data.languageCode, result.score, true);
            } catch (OrtException | RuntimeException e) {
                e.printStackTrace();
                notifyError(new int[]{ErrorCodes.ERROR_EXECUTING_MODEL}, 0);
            }
            return;
        }
        if (initSession == null) {
            // mr19: Whisper is not loaded (Parakeet is); nothing else can handle this request
            notifyResult(UNDEFINED_TEXT, data != null ? data.languageCode : "en", Double.NEGATIVE_INFINITY, true);
            return;
        }
        if (initSession != null && encoderSession != null && cacheInitSession != null && decoderSession != null && detokenizerSession != null) {
            if (data != null) {
                //we convert data in un audioTensor and start the transcription
                try {
                    FloatBuffer floatAudioDataBuffer = FloatBuffer.wrap(data.data);
                    OnnxTensor audioTensor = OnnxTensor.createTensor(onnxEnv, floatAudioDataBuffer, TensorUtils.tensorShape(1L, (long) data.data.length));

                    // if we generate more than this number of tokens it means that we have an infinite loop due to the fact that the sound cannot be transcribed with the language selected
                    int maxTokens = (data.data.length / Recorder.SAMPLE_RATE_CANDIDATES[0]) * MAX_TOKENS_PER_SECOND;
                    if(maxTokens > MAX_TOKENS){
                        maxTokens = MAX_TOKENS;
                    }
                    boolean execution1HitMaxLength = false;

                    //execution of pre ops
                    long time = System.currentTimeMillis();
                    long startTimeInMs = SystemClock.elapsedRealtime();
                    Map initInputs = (Map) (new LinkedHashMap());
                    initInputs.put("audio_pcm", audioTensor);
                    OrtSession.Result outputsInit = initSession.run(initInputs);
                    OnnxTensor outputInit = (OnnxTensor) outputsInit.get(0);
                    android.util.Log.i("performance", "pre ops done in: " + (System.currentTimeMillis()-time) + "ms");

                    //execution of the encoder
                    Map inputs = (Map) (new LinkedHashMap());
                    inputs.put("input_features", outputInit);
                    OrtSession.Result outputs = encoderSession.run(inputs);
                    OnnxTensor outputEncoder = (OnnxTensor) outputs.get(0);
                    android.util.Log.i("performance", "Encoder done in: " + (SystemClock.elapsedRealtime() - startTimeInMs) + "ms");

                    // mr5: two-language request where one is Marathi. Whisper decides which language
                    // was spoken (its own language-ID step), then Marathi goes to IndicConformer and
                    // the other language continues with Whisper as a single-language transcription.
                    // mr15: the app is Marathi + English only, so a two-language request always has Marathi in it.
                    // The old "Whisper in both languages at once" batch path is gone.
                    int marathiSlot = 0;   // 0 = not used, 1 = languageCode is Marathi, 2 = languageCode2 is Marathi
                    if (data.languageCode2 != null) {
                        if (IndicConformerRecognizer.LANGUAGE_CODE.equals(data.languageCode)) {
                            marathiSlot = 1;
                        } else if (IndicConformerRecognizer.LANGUAGE_CODE.equals(data.languageCode2)) {
                            marathiSlot = 2;
                        } else {
                            // not expected (no Marathi in the pair): transcribe the first language only
                            data = new DataContainer(data.data, data.beamSize, data.languageCode, data.languageCode2, 2);
                        }
                    }
                    if (marathiSlot != 0) {
                        String otherLanguage = marathiSlot == 1 ? data.languageCode2 : data.languageCode;
                        long lidStart = SystemClock.elapsedRealtime();
                        boolean marathiSpoken = isMarathiSpoken(outputEncoder, getLanguageID(IndicConformerRecognizer.LANGUAGE_CODE), getLanguageID(otherLanguage));
                        android.util.Log.i("performance", "Language ID (" + (marathiSpoken ? "mr" : otherLanguage) + ") done in: " + (SystemClock.elapsedRealtime() - lidStart) + "ms");
                        lastLidMs = SystemClock.elapsedRealtime() - startTimeInMs;   // mr11: Whisper pre-ops + encoder + language check
                        IndicConformerRecognizer.Result result = marathiSpoken && indicRecognizer != null ? recognizeMarathi(data.data) : null;
                        if (marathiSpoken) {
                            if (result != null) {
                                outputs.close();
                                outputInit.close();
                                String marathiText = result.text.isEmpty() ? UNDEFINED_TEXT : result.text;
                                if (marathiSlot == 1) {
                                    notifyMultiResult(marathiText, data.languageCode, result.score, UNDEFINED_TEXT, data.languageCode2, Double.NEGATIVE_INFINITY);
                                } else {
                                    notifyMultiResult(UNDEFINED_TEXT, data.languageCode, Double.NEGATIVE_INFINITY, marathiText, data.languageCode2, result.score);
                                }
                                android.util.Log.i("performance", "SPEECH RECOGNITION DONE IN: " + (SystemClock.elapsedRealtime() - startTimeInMs) + "ms");
                                return;
                            }
                            // IndicConformer failed or is missing: Whisper transcribes Marathi, reported in the Marathi slot
                            data = new DataContainer(data.data, data.beamSize, IndicConformerRecognizer.LANGUAGE_CODE, otherLanguage, marathiSlot == 1 ? 2 : 1);
                        } else {
                            // transcribe only the other language with Whisper, then report it in its slot
                            data = new DataContainer(data.data, data.beamSize, otherLanguage, marathiSlot == 1 ? data.languageCode : data.languageCode2, marathiSlot);
                        }
                    }

                    //execution of decoder
                    final int eos = 50257;
                    ArrayList<Integer> completeOutput = new ArrayList<Integer>();
                    double outputProbability1 = 0;
                    boolean finished1 = false;
                    long initialTime;

                    OnnxTensor inputIDsTensor = null;
                    OnnxTensor decoderOutput = null;
                    Map<String, OnnxTensor> decoderInput = new HashMap<String, OnnxTensor>();
                    float[][][] value = null;
                    float[] outputValues = null;

                    //We prepare the cache initializer input and execute it
                    Map<String, OnnxTensor> initInput = new HashMap<String, OnnxTensor>();
                    OrtSession.Result initResult = null;
                    initInput.put("encoder_hidden_states", outputEncoder);
                    time = System.currentTimeMillis();
                    initResult = cacheInitSession.run(initInput);
                    android.util.Log.i("performance", "Cache initialization done in: " + (System.currentTimeMillis() - time) + "ms");

                    //We start the iterative execution of the decoder
                    OrtSession.Result result = null;
                    OrtSession.Result oldResult = null;
                    int max = -1;
                    boolean isFirstIteration = true;  //It is used to avoid closing initialResult
                    int j = 1;
                    //first we run the decoder with the first 3 fixed values (START_TOKEN_ID, languageID, TRANSCRIBE_TOKEN_ID, NO_TIMESTAMPS_TOKEN_ID)
                    int languageID = getLanguageID(data.languageCode);
                    int[] decoderInitialInputIDs = {START_TOKEN_ID, languageID, TRANSCRIBE_TOKEN_ID, NO_TIMESTAMPS_TOKEN_ID};
                    
                    while (max != eos) {
                        initialTime = System.currentTimeMillis();
                        time = System.currentTimeMillis();
                        if (j <= 4) {
                            inputIDsTensor = TensorUtils.convertIntArrayToTensor(onnxEnv, new int[]{decoderInitialInputIDs[j-1]});
                        }
                        //We prepare the decoder input
                        decoderInput = new HashMap<String, OnnxTensor>();
                        decoderInput.put("input_ids", inputIDsTensor);
                        if (isFirstIteration) {
                            long[] shape = {1, 12, 0, 64};
                            OnnxTensor decoderPastTensor = TensorUtils.createFloatTensorWithSingleValue(onnxEnv, 0, shape);
                            for (int i = 0; i < 12; i++) {
                                decoderInput.put("past_key_values." + i + ".decoder.key", decoderPastTensor);
                                decoderInput.put("past_key_values." + i + ".decoder.value", decoderPastTensor);
                                decoderInput.put("past_key_values." + i + ".encoder.key", (OnnxTensor) initResult.get("present." + i + ".encoder.key").get());
                                decoderInput.put("past_key_values." + i + ".encoder.value", (OnnxTensor) initResult.get("present." + i + ".encoder.value").get());
                            }
                            isFirstIteration = false;
                        } else {
                            for (int i = 0; i < 12; i++) {
                                decoderInput.put("past_key_values." + i + ".decoder.key", (OnnxTensor) result.get("present." + i + ".decoder.key").get());
                                decoderInput.put("past_key_values." + i + ".decoder.value", (OnnxTensor) result.get("present." + i + ".decoder.value").get());
                                decoderInput.put("past_key_values." + i + ".encoder.key", (OnnxTensor) initResult.get("present." + i + ".encoder.key").get());
                                decoderInput.put("past_key_values." + i + ".encoder.value", (OnnxTensor) initResult.get("present." + i + ".encoder.value").get());
                            }
                        }
                        oldResult = result;
                        android.util.Log.i("performance", "pre-execution of" + j + "th word done in: " + (System.currentTimeMillis() - time) + "ms");
                        time = System.currentTimeMillis();
                        //execution of decoder (with cache)
                        result = decoderSession.run(decoderInput);
                        android.util.Log.i("performance", "execution of" + j + "th word done in: " + (System.currentTimeMillis() - time) + "ms");
                        time = System.currentTimeMillis();

                        if (oldResult != null) {
                            oldResult.close(); //serve a rilasciare la memoria occupata dal risultato (altrimenti di accumula e aumenta molto)
                            android.util.Log.i("performance", "release RAM of" + j + "th word done in: " + (System.currentTimeMillis() - time) + "ms");
                        }
                        //we extract the logits and the highest value
                        decoderOutput = (OnnxTensor) result.get("logits").get();
                        value = (float[][][]) decoderOutput.getValue();
                        outputValues = value[0][0];
                        if(!finished1) {
                            max = Utils.getIndexOfLargest(outputValues);
                            completeOutput.add(max);
                        }
                        //We prepare the inputs for the next iteration
                        inputIDsTensor = TensorUtils.convertIntArrayToTensor(onnxEnv, new int[]{max});

                        if(j >= maxTokens) {
                            if (!finished1) {
                                execution1HitMaxLength = true;
                                max = eos;
                            }
                        }

                        if(max == eos){
                            finished1 = true;
                        }
                        android.util.Log.i("performance", "post-execution of" + j + "th word done in: " + (System.currentTimeMillis() - time) + "ms");
                        android.util.Log.i("performance", "Generation of" + j + "th word done in: " + (System.currentTimeMillis() - initialTime) + "ms");

                        j++;
                    }

                    //execution of the detokenizer
                    Map detokenizerInputs = (Map) (new LinkedHashMap());
                    String finalText = UNDEFINED_TEXT;
                    if(!execution1HitMaxLength) {
                        int[] sequences = completeOutput.stream().mapToInt(i -> i).toArray();
                        detokenizerInputs.put("sequences", TensorUtils.createInt32Tensor(onnxEnv, sequences, new long[]{1, 1, sequences.length}));
                        OrtSession.Result detokenizerOutputs = this.detokenizerSession.run(detokenizerInputs);
                        Object finalTextResult = detokenizerOutputs.get(0).getValue();
                        finalText = ((String[][]) finalTextResult)[0][0];
                        detokenizerOutputs.close();
                    }
                    lastEngine = lastEngine.isEmpty() ? "Whisper" : lastEngine + "+Whisper";
                    android.util.Log.i("result", "result: " + correctText(finalText).length() + " chars");
                    android.util.Log.i("score", "score: " + outputProbability1);

                    outputs.close();
                    if (data.marathiSlot == 1) {
                        // Marathi was languageCode, the spoken language was languageCode2
                        notifyMultiResult(UNDEFINED_TEXT, data.languageCode2, Double.NEGATIVE_INFINITY, correctText(finalText), data.languageCode, 0);
                    } else if (data.marathiSlot == 2) {
                        notifyMultiResult(correctText(finalText), data.languageCode, 0, UNDEFINED_TEXT, data.languageCode2, Double.NEGATIVE_INFINITY);
                    } else {
                        notifyResult(correctText(finalText), data.languageCode, outputProbability1, true);
                    }

                    //closing all results
                    outputs.close();
                    outputInit.close();
                    initResult.close();
                    audioTensor.close();   // mr13: upstream never freed the audio input (a few hundred KB per utterance)

                    android.util.Log.i("performance", "SPEECH RECOGNITION DONE IN: " + (SystemClock.elapsedRealtime() - startTimeInMs) + "ms");

                } catch (OrtException e) {
                    e.printStackTrace();
                    notifyError(new int[]{ErrorCodes.ERROR_EXECUTING_MODEL}, 0);
                }
            }
        }
    }

    /**
     * mr5: Whisper language identification restricted to two languages. Runs one decoder step from
     * the start-of-transcript token and compares the logits of the two language tokens.
     */
    private boolean isMarathiSpoken(OnnxTensor encoderOutput, int marathiTokenId, int otherTokenId) throws OrtException {
        if (marathiTokenId < 0 || otherTokenId < 0) {
            return false;
        }
        Map<String, OnnxTensor> cacheInput = new HashMap<String, OnnxTensor>();
        cacheInput.put("encoder_hidden_states", encoderOutput);
        OrtSession.Result cache = cacheInitSession.run(cacheInput);
        OnnxTensor inputIds = TensorUtils.convertIntArrayToTensor(onnxEnv, new int[]{START_TOKEN_ID});
        OnnxTensor emptyPast = TensorUtils.createFloatTensorWithSingleValue(onnxEnv, 0, new long[]{1, 12, 0, 64});
        Map<String, OnnxTensor> decoderInput = new HashMap<String, OnnxTensor>();
        decoderInput.put("input_ids", inputIds);
        for (int i = 0; i < 12; i++) {
            decoderInput.put("past_key_values." + i + ".decoder.key", emptyPast);
            decoderInput.put("past_key_values." + i + ".decoder.value", emptyPast);
            decoderInput.put("past_key_values." + i + ".encoder.key", (OnnxTensor) cache.get("present." + i + ".encoder.key").get());
            decoderInput.put("past_key_values." + i + ".encoder.value", (OnnxTensor) cache.get("present." + i + ".encoder.value").get());
        }
        OrtSession.Result result = decoderSession.run(decoderInput);
        float[] logits = ((float[][][]) ((OnnxTensor) result.get("logits").get()).getValue())[0][0];
        // Whisper small under-rates Marathi: on FLEURS clips Marathi speech scored mr-en between -0.4 and +6.4,
        // English speech between -16 and -7.8, so Marathi wins unless the other language leads by the margin.
        boolean marathi = logits[marathiTokenId] - logits[otherTokenId] > -MARATHI_LID_MARGIN;
        lastLidMr = logits[marathiTokenId];
        lastLidOther = logits[otherTokenId];
        lastEngine = "LID";
        android.util.Log.i("result", "Language ID logits: mr=" + logits[marathiTokenId] + " other=" + logits[otherTokenId]);
        result.close();
        cache.close();
        inputIds.close();
        emptyPast.close();
        return marathi;
    }

    private String correctText(String text){
        String correctedText = text;

        //sometimes, even if timestamps are deactivated, Whisper insert those anyway (es. <|0.00|>), so we remove eventual timestamps
        String regex = "<\\|[^>]*\\|> ";    //with this regex we remove all substrings of the form "<|something|> "
        correctedText = correctedText.replaceAll(regex, "");

        //we remove eventual white space from both ends of the text
        correctedText = correctedText.trim();

        if(correctedText.length() >= 2) {
            //if the correctedText start with a lower case letter we make it upper case
            char firstChar = correctedText.charAt(0);
            if (Character.isLowerCase(firstChar)) {
                StringBuilder sb = new StringBuilder(correctedText);
                sb.setCharAt(0, Character.toUpperCase(firstChar));
                correctedText = sb.toString();
            }
            //if the correctedText contains a "..." we remove it
            correctedText = correctedText.replace("...", "");
        }
        return correctedText;
    }


    public void destroy() {
        //eventually if in the future I decide to load Whisper only for WalkieTalkie and Conversation then all the resources will be released here
    }

    public int getLanguageID(String language){
        for (int i = 0; i < LANGUAGES.length; i++) {
            if (LANGUAGES[i].equals(language)) {
                return START_TOKEN_ID + i + 1;
            }
        }
        Log.e("error", "Error Converting Language code " + language + " to Whisper code");
        return -1;
    }

    public void addCallback(final RecognizerListener callback) {
        callbacks.add(callback);
    }

    public void removeCallback(RecognizerListener callback) {
        callbacks.remove(callback);
    }

    public void addMultiCallback(final RecognizerMultiListener callback) {
        multiCallbacks.add(callback);
    }

    public void removeMultiCallback(RecognizerMultiListener callback) {
        multiCallbacks.remove(callback);
    }

    // mr14: characters of usable text in the last result (0 = nothing usable heard), for diagnostics
    private volatile int lastResultChars = -1;

    private static int usableChars(String text) {
        return text == null || text.equals(UNDEFINED_TEXT) ? 0 : text.trim().length();
    }

    private void notifyResult(String text, String languageCode, double confidenceScore, boolean isFinal) {
        if (isFinal) lastResultChars = usableChars(text);
        RecognizerListener owner = currentOwner;
        if (owner != null) {   // review A5: an owned request answers its owner only
            owner.onSpeechRecognizedResult(text, languageCode, confidenceScore, isFinal);
            return;
        }
        for (int i = 0; i < callbacks.size(); i++) {
            callbacks.get(i).onSpeechRecognizedResult(text, languageCode, confidenceScore, isFinal);
        }
    }

    private void notifyMultiResult(String text1, String languageCode1, double confidenceScore1, String text2, String languageCode2, double confidenceScore2) {
        lastResultChars = Math.max(usableChars(text1), usableChars(text2));
        for (int i = 0; i < multiCallbacks.size(); i++) {
            multiCallbacks.get(i).onSpeechRecognizedResult(text1, languageCode1, confidenceScore1, text2, languageCode2, confidenceScore2);
        }
    }

    private void notifyError(int[] reasons, long value) {
        RecognizerListener owner = currentOwner;
        if (owner != null) {
            owner.onError(reasons, value);
            return;
        }
        for (int i = 0; i < callbacks.size(); i++) {
            callbacks.get(i).onError(reasons, value);
        }
        for (int i = 0; i < multiCallbacks.size(); i++) {
            multiCallbacks.get(i).onError(reasons, value);
        }
    }


    private static class DataContainer{
        private float[] data;
        private String languageCode;
        private String languageCode2;
        private int beamSize;
        private int marathiSlot = 0;   // mr5: see recognize(DataContainer)
        private long queuedAt;
        private RecognizerListener owner;   // review A5: null = everyone listening (the old way)

        private DataContainer(float[] data, int beamSize, String languageCode){
            this.data = data;
            this.beamSize = beamSize;
            this.languageCode = languageCode;
        }

        private DataContainer(float[] data, int beamSize, String languageCode, String languageCode2, int marathiSlot){
            this(data, beamSize, languageCode, languageCode2);
            this.marathiSlot = marathiSlot;
        }

        private DataContainer(float[] data, int beamSize, String languageCode, String languageCode2){
            this.data = data;
            this.beamSize = beamSize;
            this.languageCode = languageCode;
            this.languageCode2 = languageCode2;
        }
    }
}

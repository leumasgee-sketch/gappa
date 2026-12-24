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

package nie.translator.rtranslator.voice_translation._walkie_talkie_mode._walkie_talkie;

import android.content.Context;
import android.content.Intent;
import android.widget.Toast;
import android.os.Bundle;
import android.os.Handler;
import android.util.Log;

import androidx.annotation.NonNull;
import java.util.ArrayList;

import nie.translator.rtranslator.Global;
import nie.translator.rtranslator.tools.CustomLocale;
import nie.translator.rtranslator.tools.ErrorCodes;
import nie.translator.rtranslator.tools.Tools;
import nie.translator.rtranslator.tools.gui.messages.GuiMessage;
import nie.translator.rtranslator.voice_translation.VoiceTranslationService;
import nie.translator.rtranslator.tools.gui.messages.Message;
import nie.translator.rtranslator.voice_translation.neural_networks.NeuralNetworkApiResult;
import nie.translator.rtranslator.voice_translation.neural_networks.translation.Translator;
import nie.translator.rtranslator.voice_translation.neural_networks.voice.Recognizer;
import nie.translator.rtranslator.voice_translation.neural_networks.voice.RecognizerListener;
import nie.translator.rtranslator.voice_translation.neural_networks.voice.RecognizerMultiListener;
import nie.translator.rtranslator.voice_translation.neural_networks.voice.Recorder;
import nie.translator.rtranslator.voice_translation.neural_networks.voice.IndicConformerRecognizer;
import nie.translator.rtranslator.culture.Annotation;
import nie.translator.rtranslator.culture.Annotator;
import nie.translator.rtranslator.culture.CultureStore;
import nie.translator.rtranslator.culture.Kinship;
import nie.translator.rtranslator.tools.CorrectionsLog;
import java.util.concurrent.ConcurrentHashMap;
import nie.translator.rtranslator.clips.ClipAudio;
import nie.translator.rtranslator.clips.ClipDecoder;
import nie.translator.rtranslator.clips.ClipStore;
import nie.translator.rtranslator.clips.ClipScore;


public class WalkieTalkieService extends VoiceTranslationService {
    //properties
    public static final int SPEECH_BEAM_SIZE = 1;
    public static final int TRANSLATOR_BEAM_SIZE = 1;

    // commands
    public static final int CHANGE_FIRST_LANGUAGE = 22;
    public static final int CHANGE_SECOND_LANGUAGE = 23;
    public static final int GET_FIRST_LANGUAGE = 24;
    public static final int GET_SECOND_LANGUAGE = 25;
    public static final int START_MANUAL_RECOGNITION = 26;
    public static final int STOP_MANUAL_RECOGNITION = 27;
    public static final int START_RECOGNIZING_FIRST_LANGUAGE = 28;
    public static final int STOP_RECOGNIZING_FIRST_LANGUAGE = 29;
    public static final int START_RECOGNIZING_SECOND_LANGUAGE = 30;
    public static final int STOP_RECOGNIZING_SECOND_LANGUAGE = 31;
    public static final int START_RECOGNIZING_AUTO_LANGUAGE = 32;
    public static final int STOP_RECOGNIZING_AUTO_LANGUAGE = 33;
    // callbacks
    public static final int ON_FIRST_LANGUAGE = 22;
    public static final int ON_SECOND_LANGUAGE = 23;
    private RecognizerMultiListener speechRecognizerCallback;
    private RecognizerListener speechRecognizerSingleCallback;

    // objects
    private Translator translator;
    private Recognizer speechRecognizer;
    private CustomLocale firstLanguage;
    private CustomLocale secondLanguage;
    private Translator.TranslateListener firstResultTranslateListener;
    private Translator.TranslateListener secondResultTranslateListener;
    public static final int TRANSLATE_TEXT = 34;   // mr19: typed text
    public static final int REMOVE_MESSAGE = 47;   // mr112: ✕ on a translation, the bin, Hide (id -1 = all)
    public static final int SET_QUESTION_MODE = 35;   // mr19: Auto / Question / Statement for the next sentence
    public static final int APPLY_OPTION = 36;        // mr19: tapped option on a message
    public static final int FIX_MESSAGE = 37;         // mr19: long-press fixes (recognition / meaning / name)
    public static final int SPEAK_SLOWLY = 38;        // mr19
    public static final int TRANSLATE_CLIP = 39;      // mr21: shared voice clip (path, marathi)
    public static final int SET_CLIP_REFERENCE = 40;  // mr21: what the clip's sender says they said
    public static final int ON_DRAFT = 26;            // mr19 callback: recognised text to check before translating
    private volatile String questionMode = Annotator.QUESTION_AUTO;
    private static final int NOTIFICATION_ID = 11;

    @Override
    public void onCreate() {
        super.onCreate();
        running = this;   // mr46: Quick translate results also show on the main screen
        // mr122 (Fire tablet 2 12-21: the first line after opening waited 13 s for the word lists; a realme tester's 7 s): load
        // them as soon as the Translate screen's service starts, in the background, not on the first line
        final android.content.Context appCtx = getApplicationContext();
        new Thread(() -> {
            try {
                nie.translator.rtranslator.culture.CultureStore.get(appCtx);
            } catch (Throwable ignored) {
            }
        }, "culture-preload").start();
        // mr19: passive listening is gone. The mic only records while a language button is used
        // (manual mode); the speaker starts muted as before (mr14), tap it to hear translations.
        isAudioMute = true;
        isMicMute = true;
        isMicAutomatic = false;
        // mr24: models live outside the APK; say at once when one is missing instead of quietly using Whisper
        new Thread(() -> {
            nie.translator.rtranslator.tools.ModelStore.logStatus(getApplicationContext());
            java.util.List<String> problems = nie.translator.rtranslator.tools.ModelStore.problems(getApplicationContext());
            if (!problems.isEmpty()) {
                mainHandler.post(() -> Toast.makeText(WalkieTalkieService.this, nie.translator.rtranslator.family.MyLanguage.pick(WalkieTalkieService.this,
                        "Needs attention: " + android.text.TextUtils.join(", ", problems) + ". Settings > Model files.",
                        "लक्ष द्या: " + android.text.TextUtils.join(", ", problems) + ". सेटिंग्ज > मॉडेल फाइल्स."), Toast.LENGTH_LONG).show());
            }
        }, "model-check").start();
        translator = ((Global) getApplication()).getTranslator();
        if (translator != null) translator.preload();   // mr122: deferred with Claude on; this screen still runs it first
        speechRecognizer = ((Global) getApplication()).getSpeechRecognizer();
        clientHandler = new Handler(new Handler.Callback() {
            @Override
            public boolean handleMessage(@NonNull android.os.Message message) {
                int command = message.getData().getInt("command", -1);
                if (command != -1) {
                    if (!WalkieTalkieService.super.executeCommand(command, message.getData())) {
                        switch (command) {
                            case CHANGE_FIRST_LANGUAGE:
                                CustomLocale newFirstLanguage = (CustomLocale) message.getData().getSerializable("language");
                                if (!firstLanguage.equals(newFirstLanguage)) {
                                    firstLanguage = newFirstLanguage;
                                }
                                break;
                            case CHANGE_SECOND_LANGUAGE:
                                CustomLocale newSecondLanguage = (CustomLocale) message.getData().getSerializable("language");
                                if (!secondLanguage.equals(newSecondLanguage)) {
                                    secondLanguage = newSecondLanguage;
                                }
                                break;
                            case GET_FIRST_LANGUAGE:
                                Bundle bundle = new Bundle();
                                bundle.putInt("callback", ON_FIRST_LANGUAGE);
                                bundle.putSerializable("language", firstLanguage);
                                WalkieTalkieService.super.notifyToClient(bundle);
                                break;
                            case GET_SECOND_LANGUAGE:
                                Bundle bundle2 = new Bundle();
                                bundle2.putInt("callback", ON_SECOND_LANGUAGE);
                                bundle2.putSerializable("language", secondLanguage);
                                WalkieTalkieService.super.notifyToClient(bundle2);
                                break;
                            case START_MANUAL_RECOGNITION:
                            case STOP_MANUAL_RECOGNITION:
                                // mr19: always manual (one-on-one buttons); the automatic mode was removed
                                isMicAutomatic = false;
                                if(mVoiceRecorder != null) {
                                    mVoiceRecorder.setManualMode(true);
                                }
                                break;
                            case TRANSLATE_TEXT:
                                translateTyped(message.getData().getString("text"), message.getData().getString("draftOf"),
                                        message.getData().getString("draftLanguage"));
                                break;
                            case REMOVE_MESSAGE:
                                removeMessage(message.getData().getLong("messageId", -1));
                                break;
                            case SET_QUESTION_MODE:
                                questionMode = message.getData().getString("mode", Annotator.QUESTION_AUTO);
                                break;
                            case APPLY_OPTION:
                                applyOption(message.getData().getLong("messageId"), message.getData().getString("kind"),
                                        message.getData().getString("a"), message.getData().getString("b"));
                                break;
                            case FIX_MESSAGE:
                                fixMessage(message.getData().getLong("messageId"), message.getData().getString("what"),
                                        message.getData().getString("a"), message.getData().getString("b"), message.getData().getString("c"));
                                break;
                            case SPEAK_SLOWLY:
                                speakSlowly(message.getData().getString("text"), message.getData().getBoolean("marathi"), message.getData().getFloat("rate", 0.6f));
                                break;
                            case TRANSLATE_CLIP:
                                translateClip(message.getData().getString("path"), message.getData().getString("mime"), message.getData().getBoolean("marathi"));
                                break;
                            case SET_CLIP_REFERENCE:
                                setClipReference(message.getData().getString("clipId"), message.getData().getString("text"), message.getData().getString("source", "sender"));
                                break;
                            case START_RECOGNIZING_FIRST_LANGUAGE:
                                micStage("mic_button", "", "first start" + (clipJob != null ? "; blocked by voice clip" : "")
                                        + (manualRecognizingFirstLanguage || manualRecognizingSecondLanguage ? "; other side still waiting" : "") + (mVoiceRecorder == null ? "; no recorder" : ""));
                                if (clipJob != null) {
                                    showNotice(nie.translator.rtranslator.family.MyLanguage.pick(WalkieTalkieService.this, "Still working on the voice clip", "व्हॉइस क्लिपवर अजून काम चालू आहे"));
                                    break;
                                }
                                if (!micReady()) break;   // mr72
                                if(!manualRecognizingSecondLanguage && !isMicAutomatic) {
                                    keepAwake();   // mr114: CPU up only while working
                                    manualRecognizingFirstLanguage = true;
                                    if (speechRecognizer != null) speechRecognizer.preload(firstLanguage.getCode());   // mr30
                                    if(mVoiceRecorder != null) {
                                        recordingGeneration++;
                                        micHideSession = nie.translator.rtranslator.family.Hide.session();
                                        mVoiceRecorder.startRecording();
                                        armMicWatchdog();   // mr97
                                    }
                                    Log.d("voice", "started manual listening left");
                                }
                                break;
                            case STOP_RECOGNIZING_FIRST_LANGUAGE:
                                micStage("mic_button", "", "first stop" + (manualRecognizingFirstLanguage ? "" : "; not waiting"));
                                if(mVoiceRecorder != null) {
                                    mVoiceRecorder.stopRecording();
                                }
                                Log.d("voice", "stopped manual listening left");
                                break;
                            case START_RECOGNIZING_SECOND_LANGUAGE:
                                micStage("mic_button", "", "second start" + (clipJob != null ? "; blocked by voice clip" : "")
                                        + (manualRecognizingFirstLanguage || manualRecognizingSecondLanguage ? "; other side still waiting" : "") + (mVoiceRecorder == null ? "; no recorder" : ""));
                                if (clipJob != null) {
                                    showNotice(nie.translator.rtranslator.family.MyLanguage.pick(WalkieTalkieService.this, "Still working on the voice clip", "व्हॉइस क्लिपवर अजून काम चालू आहे"));
                                    break;
                                }
                                if (!micReady()) break;   // mr72
                                if(!manualRecognizingFirstLanguage && !isMicAutomatic) {
                                    keepAwake();   // mr114: CPU up only while working
                                    manualRecognizingSecondLanguage = true;
                                    if (speechRecognizer != null) speechRecognizer.preload(secondLanguage.getCode());   // mr30
                                    if(mVoiceRecorder != null) {
                                        recordingGeneration++;
                                        micHideSession = nie.translator.rtranslator.family.Hide.session();
                                        mVoiceRecorder.startRecording();
                                        armMicWatchdog();   // mr97
                                    }
                                    Log.d("voice", "started manual listening right");
                                }
                                break;
                            case STOP_RECOGNIZING_SECOND_LANGUAGE:
                                micStage("mic_button", "", "second stop" + (manualRecognizingSecondLanguage ? "" : "; not waiting"));
                                if(mVoiceRecorder != null) {
                                    mVoiceRecorder.stopRecording();
                                }
                                Log.d("voice", "stopped manual listening right");
                                break;
                            case START_RECOGNIZING_AUTO_LANGUAGE:
                                if(!manualRecognizingAutoLanguage && !isMicAutomatic) {
                                    manualRecognizingAutoLanguage = true;
                                    if(mVoiceRecorder != null) {
                                        recordingGeneration++;
                                        micHideSession = nie.translator.rtranslator.family.Hide.session();
                                        mVoiceRecorder.startRecording();
                                        armMicWatchdog();   // mr97
                                    }
                                }
                                break;
                            case STOP_RECOGNIZING_AUTO_LANGUAGE:
                                if(mVoiceRecorder != null) {
                                    mVoiceRecorder.stopRecording();
                                }
                                break;
                        }
                    }
                }
                return false;
            }
        });
        mVoiceCallback = new Recorder.SimpleCallback() {
            @Override
            public void onVoiceStart() {
                super.onVoiceStart();
                // we notify the client
                WalkieTalkieService.super.notifyVoiceStart();
            }

            @Override
            public void onVoice(@NonNull float[] data, int size) {
                super.onVoice(data,size);
                try {   // mr97: the stop below runs on every path (no translator, recognizer error)
                if (speechRecognizer == null) {   // mr92: opened before the translator was downloaded
                    notifyMicDeactivated();
                    mainHandler.post(() -> Toast.makeText(WalkieTalkieService.this, nie.translator.rtranslator.family.MyLanguage.pick(WalkieTalkieService.this,
                            "The translator isn't downloaded yet.", "भाषांतर मॉडेल अजून डाउनलोड झाले नाही."), Toast.LENGTH_LONG).show());
                    return;
                }
                lastMicAudio = data;   // mr63: the owner's own speech, kept only if they share voice
                // mr57: live mic: the main screen counts as in person (mr114: Quick translate, the messaging use, is gone)
                speechRecognizer.setMessagingUse(false);
                if(manualRecognizingFirstLanguage){
                    notifyMicDeactivated();   // we notify the client
                    // we start the speech recognition in only the first language
                    speechRecognizer.recognize(data, SPEECH_BEAM_SIZE, firstLanguage.getCode());

                } else if (manualRecognizingSecondLanguage) {
                    notifyMicDeactivated();   // we notify the client
                    // we start the speech recognition in only the second language
                    speechRecognizer.recognize(data, SPEECH_BEAM_SIZE, secondLanguage.getCode());

                }else if(manualRecognizingAutoLanguage){
                    notifyMicDeactivated();   // we notify the client
                    // we start the speech recognition in both languages
                    speechRecognizer.recognize(data, SPEECH_BEAM_SIZE, firstLanguage.getCode(), secondLanguage.getCode());

                } else {
                    micStage("mic_dropped", "", "audio ended but no button was waiting (" + size + " samples)");   // mr47
                }
                } finally {
                    stopAfterManualSegment();
                }
            }

            @Override
            public void onVoiceEnd() {
                super.onVoiceEnd();
                // we notify the client
                WalkieTalkieService.super.notifyVoiceEnd();
            }

            @Override
            public void onVolumeLevel(float volumeLevel) {
                super.onVolumeLevel(volumeLevel);
                // we notify the client
                WalkieTalkieService.super.notifyVolumeLevel(volumeLevel);
            }
        };
        speechRecognizerCallback = new RecognizerMultiListener() {
            @Override
            public void onSpeechRecognizedResult(String text1, String languageCode1, double confidenceScore1, String text2, String languageCode2, double confidenceScore2) {
                NeuralNetworkApiResult firstResult = new NeuralNetworkApiResult(text1, confidenceScore1, true);
                NeuralNetworkApiResult secondResult = new NeuralNetworkApiResult(text2, confidenceScore2, true);
                compareResults(firstResult, secondResult);
                manualRecognizingAutoLanguage = false;
            }

            @Override
            public void onError(int[] reasons, long value) {
                manualRecognizingAutoLanguage = false;
                //we restart the mic here
                restartMicIfNeeded();
            }
        };
        speechRecognizerSingleCallback = new RecognizerListener() {
            @Override
            public void onSpeechRecognizedResult(String text, String languageCode, double confidenceScore, boolean isFinal) {
                ClipJob job = clipJob;
                micStage("mic_result", text, languageCode + (job != null ? "; voice clip job" : "")
                        + (manualRecognizingFirstLanguage ? "; first" : manualRecognizingSecondLanguage ? "; second" : "; no button waiting"));
                if (job != null) {   // mr21: pieces of a shared voice clip come back in order
                    job.add(isMetaText(text) ? "" : text);
                    return;
                }
                float[] mine = lastMicAudio;
                lastMicAudio = null;
                // mr113 (review H1): Hide was switched, or Clear now tapped, while this was being heard: it is dropped
                // here, before it can be kept for voice sharing or put back in the text box as a draft
                if ((manualRecognizingFirstLanguage || manualRecognizingSecondLanguage) && nie.translator.rtranslator.family.Hide.stale(micHideSession)) {
                    new nie.translator.rtranslator.tools.Diagnostics.Row("hide").note("dropped speech heard across a Hide switch or Clear").log();
                    manualRecognizingFirstLanguage = false;
                    manualRecognizingSecondLanguage = false;
                    restartMicIfNeeded();
                    return;
                }
                if ((manualRecognizingFirstLanguage || manualRecognizingSecondLanguage) && !isMetaText(text))
                    nie.translator.rtranslator.family.VoiceShare.keep(WalkieTalkieService.this, mine, text, languageCode, nie.translator.rtranslator.family.VoiceShare.TRANSLATE);   // mr63 (opt-in)
                if (!isMetaText(text)) text = nie.translator.rtranslator.culture.AsrFixes.apply(WalkieTalkieService.this, text, languageCode);   // mr70
                if(manualRecognizingFirstLanguage){
                    recognisedSpeech(text, true, confidenceScore);
                } else if (manualRecognizingSecondLanguage) {
                    recognisedSpeech(text, false, confidenceScore);
                }
                manualRecognizingFirstLanguage = false;
                manualRecognizingSecondLanguage = false;
            }

            @Override
            public void onError(int[] reasons, long value) {
                ClipJob job = clipJob;
                if (job != null) {
                    job.add("");
                    return;
                }
                manualRecognizingFirstLanguage = false;
                manualRecognizingSecondLanguage = false;
                notifyMicActivated();
            }
        };
        firstResultTranslateListener = new CultureTranslateListener(true);
        secondResultTranslateListener = new CultureTranslateListener(false);
        //voice recorder initialization
        initializeVoiceRecorder();
    }

    /**
     * mr72: on a fresh install (Gappa) the microphone permission was never asked, because upstream
     * only asks in automatic mode. Make the recorder once the permission arrives; without it ask
     * through the screen (MISSING_MIC_PERMISSION makes the Walkie Talkie screen request it).
     */
    /** mr95: bumped on every manual start, so a late stop can't end a newer recording. */
    private volatile int recordingGeneration = 0;

    /**
     * mr95: a button recording that hit the 29 s limit was translated (or dropped), but the recorder kept
     * running with nobody waiting: on one test phone the mic stayed on for about 10 hours in the
     * background, cutting a 28 s piece every 28 s (about 1,250 "mic_dropped" rows, battery 70% -> 26%).
     * With the language buttons (not automatic mode) one press = one piece, so stop the recorder here.
     */
    private void stopAfterManualSegment() {
        if (isMicAutomatic || mVoiceRecorder == null) return;
        final int gen = recordingGeneration;
        mainHandler.post(() -> {
            if (gen != recordingGeneration || isMicAutomatic || mVoiceRecorder == null) return;
            if (!mVoiceRecorder.isRunning()) return;
            mVoiceRecorder.stop();
            micStage("mic_stopped", "", "after the piece ended on its own (29 s limit or no button waiting)");
            notifyMicDeactivated();
        });
    }

    /**
     * mr97: backstop. A button recording can never run longer than 35 s: the recorder cuts a piece at
     * 29 s, so if the mic is still on 35 s after this press (same press, still manual mode), stop it.
     * A newer press re-arms it; onDestroy cancels it.
     */
    private Runnable micWatchdog;

    private void armMicWatchdog() {
        cancelMicWatchdog();
        if (isMicAutomatic) return;
        final int gen = recordingGeneration;
        micWatchdog = () -> {
            micWatchdog = null;
            if (gen != recordingGeneration || isMicAutomatic || mVoiceRecorder == null) return;
            if (!mVoiceRecorder.isRunning()) return;
            mVoiceRecorder.stop();
            micStage("mic_stopped", "", "35 s safety cutoff (button recording still running)");
            notifyMicDeactivated();
        };
        mainHandler.postDelayed(micWatchdog, 35_000);
    }

    private void cancelMicWatchdog() {
        if (micWatchdog != null) {
            mainHandler.removeCallbacks(micWatchdog);
            micWatchdog = null;
        }
    }

    private boolean micReady() {
        if (mVoiceRecorder == null) initializeVoiceRecorder();
        if (mVoiceRecorder != null) return true;
        micStage("mic_button", "", "no microphone permission; asking");
        notifyError(new int[]{MISSING_MIC_PERMISSION}, -1);
        return false;
    }

    public void initializeVoiceRecorder(){
        if (Tools.hasPermissions(this, REQUIRED_PERMISSIONS)) {
            //voice recorder initialization
            super.mVoiceRecorder = new Recorder((Global) getApplication(), mVoiceCallback);
            super.mVoiceRecorder.setManualMode(true);   // mr19
            // mr93: a short buzz the moment sound really comes in, and how long that took after the press
            super.mVoiceRecorder.setFirstAudioListener(ms -> {
                micStage("mic_listening", "", ms + " ms after press");
                buzz(this);
            });
        }
    }

    /** mr93: one short tick (30 ms). Silent if the phone has no vibrator or vibration is off for touches. */
    static void buzz(android.content.Context c) {
        try {
            android.os.Vibrator v;
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                android.os.VibratorManager vm = (android.os.VibratorManager) c.getSystemService(android.content.Context.VIBRATOR_MANAGER_SERVICE);
                v = vm == null ? null : vm.getDefaultVibrator();
            } else {
                v = (android.os.Vibrator) c.getSystemService(android.content.Context.VIBRATOR_SERVICE);
            }
            if (v == null || !v.hasVibrator()) return;
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                v.vibrate(android.os.VibrationEffect.createPredefined(android.os.VibrationEffect.EFFECT_CLICK));
            } else if (android.os.Build.VERSION.SDK_INT >= 26) {
                v.vibrate(android.os.VibrationEffect.createOneShot(30, android.os.VibrationEffect.DEFAULT_AMPLITUDE));
            } else {
                v.vibrate(30);
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // mr14: after Android closes the app for memory it restarts this service by itself, with no
        // intent and no models loaded. Upstream then crashed (NullPointerException), several times in
        // a row (seen at 08:13 and 08:33 on 2026-12-04). Stop quietly instead; opening the app again
        // starts Walkie Talkie normally.
        if (intent == null || speechRecognizer == null) {
            new nie.translator.rtranslator.tools.Diagnostics.Row("service_restart_skipped")
                    .note(intent == null ? "restarted by Android without the app" : "models not loaded").log();
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        final CustomLocale finalFirstLanguage = this.firstLanguage;
        final CustomLocale finalSecondLanguage = this.secondLanguage;

        //getGroup the languages
        firstLanguage = (CustomLocale) intent.getSerializableExtra("firstLanguage");
        secondLanguage = (CustomLocale) intent.getSerializableExtra("secondLanguage");

        if((finalFirstLanguage==null || finalSecondLanguage==null) && speechRecognizer != null) {  //se è il primo avvio (mr92: no models yet = nothing to attach)
            //we attach the speech recognition callbacks
            speechRecognizer.addMultiCallback(speechRecognizerCallback);
            speechRecognizer.addCallback(speechRecognizerSingleCallback);
            // mr6: say which Marathi speech engine is active, and warn when listening falls behind
            String mode = "";
            String translationEngine = translator != null ? translator.getMarathiToEnglishEngineName() : "NLLB";
            String toMarathiEngine = translator != null ? translator.getEnglishToMarathiEngineName() : "NLLB";
            showNotice("Marathi speech: " + speechRecognizer.getMarathiEngineName() + (speechRecognizer.hasPunctuation() ? " + punctuation" : "") + ", to English: " + translationEngine + ", to Marathi: " + toMarathiEngine + mode);   // mr12, mr16, mr17
        }
        if (notification == null) {
            notification = buildNotification();   // mr19: plain notification, no passive Stop button
        }
        super.onStartCommand(intent, flags, startId);
        return START_NOT_STICKY;   // mr14: never restarted by Android without the app (see above)
    }

    @Override
    public void onDestroy() {
        if (running == this) running = null;
        cancelMicWatchdog();   // mr97
        //disconnect speechRecognizerCallback
        // mr15: speechRecognizer is null when the service was stopped straight away (restart without the app)
        if (speechRecognizer != null) {
            speechRecognizer.removeMultiCallback(speechRecognizerCallback);
            speechRecognizer.removeCallback(speechRecognizerSingleCallback);
        }
        super.onDestroy();
    }

    // mr46 (mr114: Quick translate gone; showExternal removed)
    static volatile WalkieTalkieService running;
    private final java.util.Set<Long> loggedIds = java.util.Collections.synchronizedSet(new java.util.HashSet<>());
    private long externalId = -1000;


    private android.app.Notification buildNotification() {
        String channelID = "service_background_notification";
        Intent openIntent = new Intent(this, nie.translator.rtranslator.voice_translation.VoiceTranslationActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        android.app.PendingIntent contentIntent = android.app.PendingIntent.getActivity(this, 0, openIntent,
                android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_IMMUTABLE);
        androidx.core.app.NotificationCompat.Builder b = new androidx.core.app.NotificationCompat.Builder(this, channelID)
                .setSmallIcon(nie.translator.rtranslator.R.drawable.mic_icon)
                .setContentTitle(getApplicationInfo().loadLabel(getPackageManager()))
                .setContentText(getString(nie.translator.rtranslator.R.string.notification_ready))
                .setContentIntent(contentIntent)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setChannelId(channelID);
        return b.build();   // mr114: no Quick translate buttons any more
    }

    /** mr47: one Diagnostics row per step of a main-screen mic press, so a lost result shows where it stopped. */
    private static void micStage(String event, String text, String note) {
        new nie.translator.rtranslator.tools.Diagnostics.Row(event).chars(text == null ? 0 : text.length()).note(note == null ? "" : note).log();
    }

    /** mr19: Devanagari letters anywhere in the text. */
    static boolean hasDevanagari(String text) {
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch >= '\u0900' && ch <= '\u097F') return true;
        }
        return false;
    }

    /**
     * mr27: share of letters that are Devanagari. English text that only quotes a few Marathi words
     * (a copied build message) is English, not Marathi.
     */
    static double devanagariShare(String text) {
        int dev = 0, letters = 0;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch >= '\u0900' && ch <= '\u097F') { if (Character.isLetter(ch) || Character.getType(ch) == Character.NON_SPACING_MARK || Character.getType(ch) == Character.COMBINING_SPACING_MARK) { dev++; letters++; } }
            else if (Character.isLetter(ch)) letters++;
        }
        return letters == 0 ? 0 : (double) dev / letters;
    }

    /** mr27: Marathi when at least 30% of the letters are Devanagari (Marathi with a few English words stays Marathi). */
    static boolean mostlyMarathi(String text) {
        return devanagariShare(text) >= 0.30;
    }

    /** mr19: typed text. Text with Devanagari letters is Marathi, anything else English. */
    private boolean firstIsMarathi() {
        return firstLanguage != null && IndicConformerRecognizer.LANGUAGE_CODE.equals(firstLanguage.getCode());
    }

    /**
     * mr19: typed text, or recognised text the speaker checked in the text box. Devanagari text is
     * translated Marathi -> English, anything else English -> Marathi (a checked draft keeps the
     * language of the button that recorded it).
     */
    private void translateTyped(String text, String draftOf, String draftLanguage) {
        translateTyped(text, draftOf, draftLanguage, null);
    }

    private void translateTyped(String text, String draftOf, String draftLanguage, final String sender) {
        translateTyped(text, draftOf, draftLanguage, sender, "");
    }

    private void translateTyped(String text, String draftOf, String draftLanguage, final String sender, final String when) {
        translateTyped(text, draftOf, draftLanguage, sender, when, nie.translator.rtranslator.family.Hide.session());
    }

    /** mr113 (review H1): hideSession = the Hide session at the moment the text was SENT (not when its turn came). */
    private void translateTyped(String text, String draftOf, String draftLanguage, final String sender, final String when, final int hideSession) {
        if (text == null || text.trim().isEmpty() || firstLanguage == null || secondLanguage == null || translator == null) {
            return;
        }
        text = text.trim();
        boolean draft = draftOf != null && draftLanguage != null;
        if (!draft) {
            // mr25: WhatsApp chat lines ("[12/10, 9:26 AM] Name: text"): each message on its own, without date and name
            java.util.List<nie.translator.rtranslator.culture.WhatsAppText.Message> msgs = nie.translator.rtranslator.culture.WhatsAppText.parse(text);
            if (!msgs.isEmpty()) {
                new nie.translator.rtranslator.tools.Diagnostics.Row("typed_text").note("whatsapp " + msgs.size() + " messages").log();
                if (msgs.size() > 1) showNotice(nie.translator.rtranslator.family.MyLanguage.pick(this, "WhatsApp messages: each translated on its own", "WhatsApp संदेश: प्रत्येकाचे वेगळे भाषांतर"));
                for (nie.translator.rtranslator.culture.WhatsAppText.Message m : msgs) translateTyped(m.text, null, null, m.sender, m.when, hideSession);
                return;
            }
        }
        if (!draft && hasDevanagari(text)) {
            // mr23: English and Marathi sentences pasted together: each part in its own direction
            java.util.List<nie.translator.rtranslator.culture.MixedText.Part> parts = nie.translator.rtranslator.culture.MixedText.split(text);
            if (parts.size() > 1) {
                new nie.translator.rtranslator.tools.Diagnostics.Row("typed_text").note("mixed " + parts.size() + " parts").log();
                showNotice(nie.translator.rtranslator.family.MyLanguage.pick(this, "English and Marathi mixed: each part translated on its own", "इंग्रजी आणि मराठी मिसळलेले: प्रत्येक भागाचे वेगळे भाषांतर"));
                for (nie.translator.rtranslator.culture.MixedText.Part part : parts) {
                    new nie.translator.rtranslator.tools.Diagnostics.Row("typed_text").note(part.marathi ? "mr" : "en").log();
                    final boolean partFirst = part.marathi == firstIsMarathi();
                    final String partText = part.text;
                    typedOrder.execute(() -> mainHandler.post(() -> {   // mr31: in order (see typedOrder)
                        nextSender = sender;
                        nextWhen = when;
                        nextHideSession = hideSession;
                        translateWithCulture(partText, partFirst, false, Double.NaN, partText, -1, null, null);
                    }));
                }
                return;
            }
        }
        boolean marathi = draft ? "mr".equals(draftLanguage) : mostlyMarathi(text);
        new nie.translator.rtranslator.tools.Diagnostics.Row(draft ? "checked_draft" : "typed_text").note(marathi ? "mr" : "en").log();
        if (draft && !draftOf.trim().equals(text)) {
            CorrectionsLog.get(this).log(CorrectionsLog.RECOGNITION, marathi ? "mr" : "en", draftOf, text, draftOf, "", "edited before translating");
        }
        boolean sourceIsFirst = marathi == firstIsMarathi();
        // mr26: a long typed Marathi message with no full stops or question marks (usual on WhatsApp) gets
        // them from the punctuation model first, so the translator sees the sentences ("तुमची बाजू घेऊ की
        // त्यांची?" kept its "or theirs" only when it ended with a question mark)
        // mr30: the punctuation model may not be loaded yet (models load on first use), so it is fetched
        // inside the thread; a missing model just means the text goes on as it is
        final Recognizer recognizer = speechRecognizer;
        if (marathi && !draft && recognizer != null && text.trim().split("\\s+").length >= 12
                && !text.trim().replaceAll("[.?!।]+$", "").matches("(?s).*[.?!।].*")) {
            final String original = text;
            typedOrder.execute(() -> {
                String punctuated = original;
                long start = android.os.SystemClock.elapsedRealtime();
                try {
                    nie.translator.rtranslator.voice_translation.neural_networks.voice.PunctuationRestorer punct = recognizer.getPunctuation();
                    if (punct == null) throw new IllegalStateException("no punctuation model");
                    punctuated = punct.restore(original);
                    new nie.translator.rtranslator.tools.Diagnostics.Row("punctuation").engine("Cadence-Fast")
                            .workMs(android.os.SystemClock.elapsedRealtime() - start).chars(punctuated.length())
                            .note("typed; " + punct.lastQuestions + " question marks; " + punct.lastStops + " sentence ends").log();
                } catch (Throwable e) {
                    Log.w("Culture", "punctuation of typed text failed", e);
                }
                final String toSend = punctuated;
                mainHandler.post(() -> {
                    nextSender = sender;
                        nextWhen = when;
                        nextHideSession = hideSession;
                    translateWithCulture(toSend, sourceIsFirst, false, Double.NaN, original, -1, null, null);
                });
            });
            return;
        }
        // mr31: through the same queue, so a short message pasted after a long one (which first gets
        // punctuation in the background) is not translated, and filed in its chat, ahead of it
        final String plain = text;
        final boolean isDraft = draft;
        typedOrder.execute(() -> mainHandler.post(() -> {
            nextSender = sender;
                        nextWhen = when;
                        nextHideSession = hideSession;
            nextApproved = isDraft ? plain : null;   // mr76: what the speaker approved (maybe edited) goes to Claude
            translateWithCulture(plain, sourceIsFirst, isDraft, Double.NaN, isDraft ? draftOf : plain, -1, null, null);
        }));
    }

    /** mr94: the face-to-face screen is showing (set by WalkieTalkieFragment). */
    public static volatile boolean faceToFaceOpen;

    /** mr19: recognised speech: straight to translation, or first to the text box when "check before translating" is on. */
    private void recognisedSpeech(String text, boolean sourceIsFirst, double score) {
        if (isMetaText(text)) {
            micStage("mic_dropped", text, text.equals(nie.translator.rtranslator.voice_translation.neural_networks.voice.Recognizer.UNDEFINED_TEXT) ? "nothing heard" : "bracket text");
            restartMicIfNeeded();
            return;
        }
        // mr94 (owner 12-14): face to face hides the text box, so the checked draft
        // never showed and nothing was translated. There the phone sits between two people: translate straight away.
        if (CultureStore.get(this).checkBeforeTranslating() && !faceToFaceOpen) {
            Bundle b = new Bundle();
            micStage("mic_draft", text, "check before translating is on: text put in the box");
            b.putInt("callback", ON_DRAFT);
            b.putString("text", text);
            boolean marathi = sourceIsFirst == firstIsMarathi();
            b.putString("language", marathi ? "mr" : "en");
            WalkieTalkieService.super.notifyToClient(b);
            restartMicIfNeeded();
            return;
        }
        translateWithCulture(text, sourceIsFirst, true, score, text, -1, null, null);
    }

    /** What a translation in progress needs once it is done. */
    private static class Pending {
        String recognised;
        String approved;             // mr76: text the speaker checked (and maybe edited) in the box; Claude gets this
        Annotator.Prepared prepared;
        boolean sourceIsFirst;
        boolean sourceMarathi;
        boolean fromSpeech;
        double score;
        String questionMode;
        long fixedId = -1;           // replace this message instead of adding one
        boolean claudeFirst;         // mr123: small phone: Claude is asked before any offline model loads
        String claudeFailed;         // mr123: Claude couldn't: this is the offline version, with this note
        String correctionType;       // log a correction when the new translation arrives
        String correctionBefore;
        String correctionHow;
        String clipId;               // mr21: the translation of a shared voice clip
        String sender;               // mr28: WhatsApp name line of a copied message (picks the chat)
        String when = "";            // mr33: WhatsApp's own time on that message
        int hideSession;             // mr112: the Hide session it started in (family/Hide.stale)
    }

    private final ConcurrentHashMap<String, Pending> pending = new ConcurrentHashMap<>();
    /** mr112: the Hide session the current (or last) recording started in. */
    private volatile int micHideSession;
    /** mr28: the WhatsApp sender of the text about to be translated (set right before translateWithCulture). */
    private String nextSender;
    private String nextWhen = "";
    /** mr76: the checked draft as the speaker left it (set right before translateWithCulture, read once). */
    private String nextApproved;
    /** mr113: the Hide session a typed line was sent in (set right before translateWithCulture, read once). */
    private Integer nextHideSession;
    /** mr31: typed and pasted messages go to the translator in the order they came (punctuation runs here). */
    private final java.util.concurrent.ExecutorService typedOrder = java.util.concurrent.Executors.newSingleThreadExecutor();

    /**
     * mr19: translation with the culture layer. The question switch applies to this sentence only and
     * then goes back to Auto (unless an option forces a mode).
     */
    private void translateWithCulture(String text, boolean sourceIsFirst, boolean fromSpeech, double score, String recognised,
                                      long fixedId, String forcedMode, String[] correction) {
        keepAwake();   // mr114 (review P1)
        final String approved = nextApproved;
        nextApproved = null;
        final Integer typedSession = nextHideSession;
        nextHideSession = null;
        if (typedSession != null && nie.translator.rtranslator.family.Hide.stale(typedSession)) {   // mr113: sent before a Hide switch / Clear now, its turn came after
            new nie.translator.rtranslator.tools.Diagnostics.Row("hide").note("dropped a typed line sent before a Hide switch or Clear").log();
            return;
        }
        if (text == null || text.trim().isEmpty() || translator == null) {
            if (fromSpeech) micStage("mic_dropped", text, translator == null ? "translator not loaded" : "empty");
            restartMicIfNeeded();
            return;
        }
        if (fromSpeech && nextClipId == null) micStage("mic_translate", text, "sent to translator");
        Pending p = new Pending();
        // a spoken line belongs to the session its recording started in, a typed one to now
        p.hideSession = fromSpeech && nextClipId == null ? micHideSession : typedSession != null ? typedSession : nie.translator.rtranslator.family.Hide.session();
        p.sourceIsFirst = sourceIsFirst;
        p.sourceMarathi = sourceIsFirst == firstIsMarathi();
        p.fromSpeech = fromSpeech;
        p.score = score;
        p.recognised = recognised;
        p.approved = approved;
        p.fixedId = fixedId;
        if (forcedMode != null) {
            p.questionMode = forcedMode;
        } else {
            p.questionMode = questionMode;
            questionMode = Annotator.QUESTION_AUTO;
        }
        if (correction != null) {
            p.correctionType = correction[0];
            p.correctionBefore = correction[1];
            p.correctionHow = correction[2];
        }
        p.clipId = nextClipId;
        nextClipId = null;
        p.sender = nextSender;
        nextSender = null;
        p.when = nextWhen == null ? "" : nextWhen;
        nextWhen = "";
        Annotator annotator = CultureStore.get(this).annotator();
        String source = text.trim();
        if (fromSpeech && p.sourceMarathi) {
            String repaired = annotator.repairHeardNames(source);   // mr27: family names broken up by the recogniser
            if (!repaired.equals(source)) new nie.translator.rtranslator.tools.Diagnostics.Row("heard_name_fix").note(source.length() + " chars").log();
            source = repaired;
        }
        p.prepared = annotator.prepareSource(source, p.sourceMarathi, p.questionMode);
        if (translator == null) {   // mr92: no models yet
            mainHandler.post(() -> Toast.makeText(WalkieTalkieService.this, nie.translator.rtranslator.family.MyLanguage.pick(WalkieTalkieService.this,
                    "The translator isn't downloaded yet.", "भाषांतर मॉडेल अजून डाउनलोड झाले नाही."), Toast.LENGTH_LONG).show());
            return;
        }
        pending.put(p.prepared.text, p);
        CustomLocale in = sourceIsFirst ? firstLanguage : secondLanguage;
        CustomLocale out = sourceIsFirst ? secondLanguage : firstLanguage;
        // mr123 (device test 12-23: Android killed Gappa here on the 3 GB Fires): on a small phone the offline translator
        // loads only if Claude can't answer, as messages have done since mr122
        p.claudeFirst = p.clipId == null && p.correctionType == null && p.fixedId < 0 && nie.translator.rtranslator.chat.CallMemory.small(this)
                && nie.translator.rtranslator.cloud.ClaudeTranslator.online(this)
                && nie.translator.rtranslator.cloud.Router.needsClaude(this, claudeSourceOf(p, p.prepared.text), p.sourceMarathi, -1) != null;
        if (p.claudeFirst) {
            translator.skipToClaude(p.prepared.text, out, sourceIsFirst ? firstResultTranslateListener : secondResultTranslateListener);
            return;
        }
        translator.translate(p.prepared.text, in, out, TRANSLATOR_BEAM_SIZE, false, sourceIsFirst ? firstResultTranslateListener : secondResultTranslateListener);
    }

    /** mr123: Claude couldn't translate a line it was asked for first: now the phone does, in the same place on screen. */
    private void offlineAfterClaude(ClaudeAsk ask, nie.translator.rtranslator.cloud.Router.Routed r) {
        if (translator == null) {
            restartMicIfNeeded();
            return;
        }
        Pending p = ask.first;
        p.claudeFirst = false;
        p.claudeFailed = r.unsureNote(this);
        p.fixedId = ask.id;
        pending.put(p.prepared.text, p);
        translator.translate(p.prepared.text, p.sourceIsFirst ? firstLanguage : secondLanguage, p.sourceIsFirst ? secondLanguage : firstLanguage,
                TRANSLATOR_BEAM_SIZE, false, p.sourceIsFirst ? firstResultTranslateListener : secondResultTranslateListener);
    }

    // ------------------------------------------------------------------ mr74: main screen through Claude

    static final String CHECKING_NOTE = "⏳ Checking with Claude…";
    private final java.util.Set<Long> claudeAsked = java.util.Collections.synchronizedSet(new java.util.HashSet<Long>());
    private final java.util.concurrent.ExecutorService claudeCalls = java.util.concurrent.Executors.newCachedThreadPool();

    private static final class ClaudeAsk {
        final String source, original, offline;
        final boolean sourceMarathi, fromSpeech, sourceIsFirst;
        final long id;
        final CustomLocale lang;
        String baseJson;
        Pending first;   // mr123: set when there is no offline version yet
        int hideSession = nie.translator.rtranslator.family.Hide.session();

        ClaudeAsk(String source, boolean sourceMarathi, boolean fromSpeech, boolean sourceIsFirst, String original, String offline, String baseJson, long id, CustomLocale lang) {
            this.source = source;
            this.sourceMarathi = sourceMarathi;
            this.fromSpeech = fromSpeech;
            this.sourceIsFirst = sourceIsFirst;
            this.original = original;
            this.offline = offline;
            this.baseJson = baseJson;
            this.id = id;
            this.lang = lang;
        }
    }

    /**
     * What Claude gets: the draft as the speaker approved it (mr76: before, Claude got what the mic heard and
     * ignored the speaker's edits), else what was heard or typed, before the offline translator's rewrites.
     */
    private static String claudeSourceOf(Pending p, String prepared) {
        return nie.translator.rtranslator.cloud.Router.claudeSource(p.approved, p.recognised, prepared);
    }

    /** mr122: what a line shows while Claude is translating it. */
    private String translatingText() {
        return nie.translator.rtranslator.family.MyLanguage.pick(this, "Translating…", "भाषांतर करत आहे…");
    }

    /** mr122: the line's details while Claude is translating: nothing about the offline wording, no Claude/Offline tag yet. */
    private static String pendingJson(String json) {
        Annotation a = Annotation.fromJson(json);
        a.warnings.clear();
        a.warningsMarathi.clear();
        a.notes.clear();
        a.notesMarathi.clear();
        a.options.clear();
        a.romanTarget = "";
        a.engine = Annotation.PENDING;
        return a.toJson();
    }

    private static String withWarning(String json, String warning) {
        Annotation a = Annotation.fromJson(json);
        a.warnings.add(warning);
        return a.toJson();
    }

    /** mr92: this service run's prefix, so a main-screen message number becomes an id unique on the phone. */
    private final String mainRun = nie.translator.rtranslator.cloud.Router.newId();

    String mainId(long messageId) {
        return "main-" + mainRun + "-" + messageId;
    }

    private void askClaude(final ClaudeAsk ask, final String why, final boolean speakWhenDone) {
        claudeCalls.execute(() -> {
            // mr113 (review H1): checked BEFORE Claude is asked (the answer's side effects used to run first), and the
            // job travels with the request so nothing of a hidden line is saved when its answer comes
            final nie.translator.rtranslator.family.Hide.Job job = new nie.translator.rtranslator.family.Hide.Job(ask.hideSession);
            if (nie.translator.rtranslator.family.Hide.stale(ask.hideSession)) {
                if (speakWhenDone) mainHandler.post(this::restartMicIfNeeded);
                return;
            }
            // mr80 (review of mr75): the phone's owner speaks their My language; the other language is the other person.
            // (Before, English was always taken as the owner, wrong on a Marathi speaker's phone, and verb gender with it.)
            boolean ownerSpeaks = ask.sourceMarathi == nie.translator.rtranslator.family.MyLanguage.isMarathi(this);
            String sender = ownerSpeaks ? nie.translator.rtranslator.family.Me.asSender(this) : null;
            nie.translator.rtranslator.cloud.Router.Routed r = nie.translator.rtranslator.cloud.Router.claude(this, mainId(ask.id), ask.source, ask.sourceMarathi, ask.offline,
                    "main screen; " + why, sender, ask.fromSpeech, late -> {
                        String chk = "claude".equals(late.route) ? nie.translator.rtranslator.tools.BackCheck.note(this, late.text, ask.offline) : "";   // mr86
                        mainHandler.post(() -> showRouted(ask, late, false, chk));
                    }, job);
            String check = "claude".equals(r.route) ? nie.translator.rtranslator.tools.BackCheck.note(this, r.text, ask.offline) : "";   // mr86
            mainHandler.post(() -> showRouted(ask, r, speakWhenDone, check));
        });
    }

    /** Replaces the main-screen message with Claude's version, or marks the offline one as unsure / waiting. */
    private void showRouted(ClaudeAsk ask, nie.translator.rtranslator.cloud.Router.Routed r, boolean speak, String check) {
        if (nie.translator.rtranslator.family.Hide.stale(ask.hideSession)) {   // mr112: Claude answered after Hide was switched
            if (speak) restartMicIfNeeded();
            return;
        }
        if (ask.first != null && !"claude".equals(r.route)) {
            offlineAfterClaude(ask, r);
            return;
        }
        Annotation a = Annotation.fromJson(ask.baseJson);
        String text;
        a.engine = "claude".equals(r.route) ? "claude" : "offline";   // mr112: the Claude / Offline tag
        if ("claude".equals(r.route)) {
            text = r.text.trim();
            // the offline line's notes, warnings and options were about the offline wording
            a.warnings.clear();
            a.warningsMarathi.clear();
            a.notes.clear();
            a.notesMarathi.clear();
            a.options.clear();
            a.romanTarget = nie.translator.rtranslator.culture.Romanizer.hasDevanagari(text) ? nie.translator.rtranslator.culture.Romanizer.romanize(text) : "";
            for (String f : r.flags) a.warnings.add("🚩 " + f);
            a.claudeNotes.clear();
            for (String n : r.notes) a.claudeNotes.add(n);   // mr122: in view, not behind Details
            // mr86: what Claude's version and (only if it differs) the offline one say, in the owner's language
            if (ask.first != null && (check == null || check.isEmpty())) a.notes.add(nie.translator.rtranslator.family.MyLanguage.pick(this, "Claude's translation", "Claude चे भाषांतर"));
            else a.notes.add(check == null || check.isEmpty() ? nie.translator.rtranslator.family.MyLanguage.pick(this, "Claude's translation (same meaning as offline)", "Claude चे भाषांतर (ऑफलाइनसारखाच अर्थ)") : nie.translator.rtranslator.family.MyLanguage.pick(this, "Claude's translation.\n", "Claude चे भाषांतर.\n") + check);
            if (ask.first == null) nie.translator.rtranslator.tools.History.upgrade(this, mainId(ask.id), ask.original, text, "Main screen · Claude", r.model, check);
            else if (!nie.translator.rtranslator.family.Hide.on() && loggedIds.add(ask.id))   // mr123: no offline line was kept
                nie.translator.rtranslator.tools.History.add(this, mainId(ask.id), ask.sourceMarathi ? "mr" : "en", ask.sourceMarathi ? "en" : "mr", ask.original, text,
                        "Main screen · Claude", (r.model + (check == null || check.isEmpty() ? "" : "\n" + check)).trim(), false);
        } else {
            text = ask.offline;
            a.warnings.add(r.unsureNote(this));
        }
        Message m = new Message(ask.original, text);
        m.setAnnotation(a.toJson());
        GuiMessage message = new GuiMessage(m, ask.id, ask.sourceIsFirst, true);
        super.notifyMessage(message);
        super.addOrUpdateMessage(message);
        if (speak) {
            final String say = text;
            ((Global) getApplication()).getTTSLanguages(true, new Global.GetLocalesListListener() {
                @Override
                public void onSuccess(ArrayList<CustomLocale> ttsLanguages) {
                    // mr113 (H1): the voice list can answer after Hide was switched
                    if (!nie.translator.rtranslator.family.Hide.stale(ask.hideSession) && !nie.translator.rtranslator.family.Hide.on() && CustomLocale.containsLanguage(ttsLanguages, ask.lang)) speak(say, ask.lang);
                    else restartMicIfNeeded();
                }

                @Override
                public void onFailure(int[] reasons, long value) {
                    restartMicIfNeeded();
                }
            });
        }
    }

    /** Shows a translation (with notes, warnings and options), speaks it, then runs the round-trip check. */
    private class CultureTranslateListener implements Translator.TranslateListener {
        private final boolean sourceIsFirst;

        CultureTranslateListener(boolean sourceIsFirst) {
            this.sourceIsFirst = sourceIsFirst;
        }

        @Override
        public void onTranslatedText(String textToTranslate, String text, long resultID, boolean isFinal, CustomLocale languageOfText) {
            Pending p = isFinal ? pending.remove(textToTranslate) : pending.get(textToTranslate);
            if (p != null && nie.translator.rtranslator.family.Hide.stale(p.hideSession)) {   // Hide was switched since: not shown, spoken or kept
                if (isFinal) {
                    new nie.translator.rtranslator.tools.Diagnostics.Row("hide").note("dropped a line that finished after Hide was switched").log();
                    restartMicIfNeeded();
                }
                return;
            }
            final int hideSession = p != null ? p.hideSession : nie.translator.rtranslator.family.Hide.session();
            if (isFinal && p != null && p.fromSpeech && p.clipId == null) micStage("mic_translated", text, "showing");
            if (isFinal && p == null) micStage("mic_translated", text, "no pending entry for this text");
            final long id = p != null && p.fixedId >= 0 ? p.fixedId : resultID;
            String shown = text;
            String annotationJson = null;
            Annotation annotation = null;
            if (isFinal && p != null) {
                try {
                    Annotator annotator = CultureStore.get(WalkieTalkieService.this).annotator();
                    shown = annotator.finishTarget(text, !p.sourceMarathi, p.questionMode, p.prepared);
                    annotation = annotator.annotate(p.recognised, textToTranslate, p.sourceMarathi, shown, p.fromSpeech, p.score, p.questionMode, p.prepared);
                    // mr21: a shared voice clip keeps its label and its "what was said" check
                    ClipStore.Clip clip = p.clipId != null ? ClipStore.get(WalkieTalkieService.this).find(p.clipId) : ClipStore.get(WalkieTalkieService.this).byMessage(id);
                    if (clip != null) {
                        if (p.clipId != null) {
                            clip.messageId = id;
                            clip.translation = shown;
                            ClipStore.get(WalkieTalkieService.this).save();
                            ClipStore.get(WalkieTalkieService.this).log("heard", clip);
                        }
                        decorateClip(annotation, clip);
                    }
                    annotationJson = annotation.toJson();
                    if (!annotation.flags.isEmpty()) {
                        new nie.translator.rtranslator.tools.Diagnostics.Row("sanity_check").note(android.text.TextUtils.join(" ", annotation.flags)).log();
                    }
                } catch (RuntimeException e) {
                    Log.e("Culture", "culture layer failed; showing the plain translation", e);
                }
                if (p.correctionType != null) {
                    CorrectionsLog.get(WalkieTalkieService.this).log(p.correctionType, p.sourceMarathi ? "mr" : "en", p.correctionBefore,
                            p.correctionType.equals(CorrectionsLog.TRANSLATION) ? shown : textToTranslate, textToTranslate, shown, p.correctionHow);
                }
            }
            if (annotation != null && p.claudeFailed != null) {   // mr123: the phone's version after Claude couldn't
                annotation.engine = "offline";
                annotation.warnings.add(p.claudeFailed);
                annotationJson = annotation.toJson();
                nie.translator.rtranslator.cloud.Recheck.addMain(WalkieTalkieService.this, mainId(id), claudeSourceOf(p, textToTranslate), shown, p.sourceMarathi,
                        p.sourceMarathi == nie.translator.rtranslator.family.MyLanguage.isMarathi(WalkieTalkieService.this) ? nie.translator.rtranslator.family.Me.asSender(WalkieTalkieService.this) : null);
            }
            final String finalShown = shown;
            final Annotation finalAnnotation = annotation;
            // mr74 (owner 2026-12-12): main-screen lines go to Claude too, by the same rules as WhatsApp and Quick
            // translate. The offline version shows at once; speech waits for Claude (up to the wait setting).
            final String claudeSource = p == null ? textToTranslate : claudeSourceOf(p, textToTranslate);
            final String claudeWhy = isFinal && p != null && annotationJson != null && p.clipId == null && p.correctionType == null && p.fixedId < 0
                    ? nie.translator.rtranslator.cloud.Router.needsClaude(WalkieTalkieService.this, claudeSource, p.sourceMarathi, -1) : null;
            if (isFinal && p != null && p.claudeFirst && claudeWhy == null) {   // Claude was switched off meanwhile, or the notes failed
                p.claudeFirst = false;
                p.fixedId = id;
                pending.put(textToTranslate, p);
                translator.translate(textToTranslate, sourceIsFirst ? firstLanguage : secondLanguage, sourceIsFirst ? secondLanguage : firstLanguage, TRANSLATOR_BEAM_SIZE, false, this);
                return;
            }
            final String baseJson = annotationJson;
            // mr122 (the offline wording changing into Claude's was confusing): while Claude is asked,
            // the line shows only "Translating…"; the offline translation shows only if Claude fails or is too slow
            final String finalJson = claudeWhy == null ? annotationJson : pendingJson(annotationJson);
            final String onScreen = claudeWhy == null ? finalShown : translatingText();
            if (claudeWhy != null) claudeAsked.add(id);
            ((Global) getApplication()).getTTSLanguages(true, new Global.GetLocalesListListener() {
                @Override
                public void onSuccess(ArrayList<CustomLocale> ttsLanguages) {
                    if (isFinal && claudeWhy == null && !nie.translator.rtranslator.family.Hide.stale(hideSession) && CustomLocale.containsLanguage(ttsLanguages, languageOfText)) {
                        speak(finalShown, languageOfText);
                    }
                    postMessage(textToTranslate, onScreen, finalShown, finalJson, id, isFinal, claudeWhy != null, hideSession);
                    if (isFinal && (tts == null || !CustomLocale.containsLanguage(ttsLanguages, languageOfText) || !tts.isActive() || isAudioMute)) {
                        restartMicIfNeeded();
                    }
                }

                @Override
                public void onFailure(int[] reasons, long value) {
                    postMessage(textToTranslate, onScreen, finalShown, finalJson, id, isFinal, claudeWhy != null, hideSession);
                    restartMicIfNeeded();
                }
            });
            if (claudeWhy != null) {
                final ClaudeAsk now = new ClaudeAsk(claudeSource, p.sourceMarathi, p.fromSpeech, sourceIsFirst, textToTranslate, finalShown, baseJson, id, languageOfText);
                now.hideSession = hideSession;
                if (p.claudeFirst) now.first = p;
                askClaude(now, claudeWhy, true);
            }
            if (isFinal && claudeWhy == null && finalAnnotation != null && (p == null || p.claudeFailed == null) && CultureStore.get(WalkieTalkieService.this).roundTripEnabled()) {   // mr122: not while Claude translates it
                final ClaudeAsk later = p != null && p.clipId == null && p.correctionType == null && p.fixedId < 0
                        ? new ClaudeAsk(claudeSource, p.sourceMarathi, p.fromSpeech, sourceIsFirst, textToTranslate, finalShown, baseJson, id, languageOfText) : null;
                if (later != null) later.hideSession = hideSession;
                roundTrip(textToTranslate, finalShown, finalAnnotation, id, later);
            }
        }

        private void postMessage(String original, String translation, String json, long id, boolean isFinal, boolean claudeComing) {
            postMessage(original, translation, translation, json, id, isFinal, claudeComing, nie.translator.rtranslator.family.Hide.session());
        }

        /** mr122: translation = what the screen shows now ("Translating…" while Claude is asked); offline = what History keeps until Claude's arrives. */
        private void postMessage(String original, String translation, String offline, String json, long id, boolean isFinal, boolean claudeComing, int startedIn) {
            if (nie.translator.rtranslator.family.Hide.stale(startedIn)) return;   // the voice list answered after Hide was switched
            if (isFinal && !(claudeComing && offline.isEmpty()) && loggedIds.add(id)) {   // mr46: running transcript
                boolean mr = sourceIsFirst == firstIsMarathi();
                if (!nie.translator.rtranslator.family.Hide.on())   // mr112: Hide keeps nothing in History
                    nie.translator.rtranslator.tools.History.add(WalkieTalkieService.this, mainId(id), mr ? "mr" : "en", mr ? "en" : "mr", original, offline, "Main screen · offline", "", claudeComing);
            }
            Message m = new Message(original, translation);
            m.setAnnotation(json);
            GuiMessage message = new GuiMessage(m, id, sourceIsFirst, isFinal);
            WalkieTalkieService.super.notifyMessage(message);
            WalkieTalkieService.super.addOrUpdateMessage(message);
        }

        private void roundTrip(final String original, final String translation, final Annotation annotation, final long id, final ClaudeAsk later) {
            CustomLocale in = sourceIsFirst ? secondLanguage : firstLanguage;
            CustomLocale out = sourceIsFirst ? firstLanguage : secondLanguage;
            translator.translateQuiet(translation, in, out, new Translator.TranslateListener() {
                @Override
                public void onTranslatedText(String t, String back, long resultID, boolean isFinal, CustomLocale languageOfText) {
                    if (!isFinal) return;
                    double score = Annotator.chrF(back, original);
                    new nie.translator.rtranslator.tools.Diagnostics.Row("round_trip_score").note(String.format(java.util.Locale.US, "%.1f", score)).log();
                    // mr74: a poor round trip sends the line to Claude afterwards (already spoken: Claude's version replaces it quietly)
                    if (later != null && !claudeAsked.contains(id)) {
                        String why = nie.translator.rtranslator.cloud.Router.needsClaude(WalkieTalkieService.this, later.source, later.sourceMarathi, score);
                        if (why != null && claudeAsked.add(id)) {
                            later.baseJson = annotation.toJson();
                            askClaude(later, why, false);
                        }
                    }
                    if (!claudeAsked.contains(id) && Annotator.addRoundTrip(annotation, original, back)) {
                        Message m = new Message(original, translation);
                        m.setAnnotation(annotation.toJson());
                        GuiMessage message = new GuiMessage(m, id, sourceIsFirst, true);
                        mainHandler.post(() -> {
                            WalkieTalkieService.super.notifyMessage(message);
                            WalkieTalkieService.super.addOrUpdateMessage(message);
                        });
                    }
                }

                @Override
                public void onFailure(int[] reasons, long value) {
                }
            });
        }

        @Override
        public void onFailure(int[] reasons, long value) {
            micStage("translation_failed", "", reasons != null && reasons.length > 0 ? "code " + reasons[0] : "");
            WalkieTalkieService.super.notifyError(reasons, value);
            if (tts == null || !tts.isActive() || isAudioMute) {
                restartMicIfNeeded();
            }
        }
    }

    private GuiMessage findMessage(long id) {
        for (GuiMessage m : messages) {
            if (m.getMessageID() == id) return m;
        }
        return null;
    }

    // ------------------------------------------------------------------ mr21: shared voice clips

    private volatile String nextClipId;
    private volatile ClipJob clipJob;
    private volatile float[] lastMicAudio;   // mr63: last live-mic segment, for opt-in voice sharing

    /** The pieces of one clip on their way through the recogniser (which works through them in order). */
    /** mr30: voice-clip pieces queued at once (the recogniser queue holds 20 and drops the oldest beyond that). */
    private static final int CLIP_PIECES_AT_ONCE = 6;

    private class ClipJob {
        final ClipStore.Clip clip;
        final boolean sourceIsFirst;
        final int pieces;
        final long started = System.currentTimeMillis();
        final java.util.List<String> texts = new ArrayList<>();
        // mr30: pieces not yet sent to the recogniser. Long notes were cut at 18 pieces ("only the first
        // part is translated"); now a few go in at a time and the next one is sent as each comes back.
        final java.util.ArrayDeque<float[]> waiting = new java.util.ArrayDeque<>();
        String code;
        String sender, when = "";   // mr39: from the matching WhatsApp notification, if any

        ClipJob(ClipStore.Clip clip, boolean sourceIsFirst, int pieces) {
            this.clip = clip;
            this.sourceIsFirst = sourceIsFirst;
            this.pieces = pieces;
        }

        synchronized void add(String text) {
            texts.add(text == null ? "" : text.trim());
            if (texts.size() >= pieces) { waiting.clear(); finishClip(this); return; }
            float[] next = waiting.pollFirst();
            if (next != null) speechRecognizer.recognize(next, SPEECH_BEAM_SIZE, code);
        }

        synchronized void giveUp() {
            waiting.clear();
        }
    }

    /** Decodes a shared clip, splits it at pauses and sends the pieces to the recogniser of the chosen language. */
    private void translateClip(final String path, final String mime, final boolean marathi) {
        if (path == null) return;
        if (clipStarting || clipJob != null || manualRecognizingFirstLanguage || manualRecognizingSecondLanguage) {
            showNotice(nie.translator.rtranslator.family.MyLanguage.pick(this, "Busy: try the clip again in a moment", "व्यस्त आहे: थोड्या वेळाने क्लिप पुन्हा द्या"));
            return;
        }
        final boolean sourceIsFirst = marathi == firstIsMarathi();
        clipStarting = true;   // mr114 (review): one clip at a time from the first moment, not only once it's decoded
        keepAwake();
        new Thread(() -> {
          try {
            long t0 = System.currentTimeMillis();
            float[] audio;
            boolean cut;
            try {
                audio = ClipAudio.normalise(ClipDecoder.decode(new java.io.File(path)));
                cut = ClipDecoder.lastTruncated();
            } catch (OutOfMemoryError e) {   // mr113 (review H3): said plainly instead of a crash or a silent nothing
                new nie.translator.rtranslator.tools.Diagnostics.Row("clip_error").note("out of memory").log();
                showNotice(nie.translator.rtranslator.family.MyLanguage.pick(this, "This voice clip is too long for this phone", "ही व्हॉइस क्लिप या फोनसाठी खूप मोठी आहे"));
                return;
            } catch (Throwable e) {
                Log.e("Clip", "decode failed", e);
                new nie.translator.rtranslator.tools.Diagnostics.Row("clip_error").note(String.valueOf(e.getMessage())).log();
                showNotice(nie.translator.rtranslator.family.MyLanguage.pick(this, "Could not read this voice clip", "ही व्हॉइस क्लिप वाचता आली नाही"));
                return;
            }
            double seconds = audio.length / (double) ClipAudio.RATE;
            java.util.List<float[]> pieces;
            try {
                pieces = ClipAudio.split(audio);
            } catch (OutOfMemoryError e) {
                new nie.translator.rtranslator.tools.Diagnostics.Row("clip_error").note("out of memory splitting").log();
                showNotice(nie.translator.rtranslator.family.MyLanguage.pick(this, "This voice clip is too long for this phone", "ही व्हॉइस क्लिप या फोनसाठी खूप मोठी आहे"));
                return;
            }
            audio = null;
            if (cut) {   // mr113: never cut short without saying so
                new nie.translator.rtranslator.tools.Diagnostics.Row("clip_cut").audioMs((long) (seconds * 1000)).note("clip longer than the limit").log();
                showNotice(String.format(java.util.Locale.US, nie.translator.rtranslator.family.MyLanguage.pick(this,
                        "This clip is very long: only the first %d minutes are translated", "ही क्लिप खूप मोठी आहे: फक्त पहिली %d मिनिटे भाषांतरित होतील"), Math.max(1, (int) Math.round(seconds / 60))));
            }
            new nie.translator.rtranslator.tools.Diagnostics.Row("clip_decode").audioMs((long) (seconds * 1000)).workMs(System.currentTimeMillis() - t0)
                    .note((marathi ? "mr" : "en") + " pieces " + pieces.size()).log();
            String id = ClipStore.newId();
            ClipStore store = ClipStore.get(this);
            ClipStore.Clip clip = store.add(id, new java.io.File(path), marathi ? "mr" : "en", seconds);
            if (android.preference.PreferenceManager.getDefaultSharedPreferences(this).getBoolean("clipCopiesInDownloads", false)) {
                store.copyToDownloads(clip, mime);
            }
            showNotice(String.format(java.util.Locale.US, nie.translator.rtranslator.family.MyLanguage.pick(this, "Voice clip %d:%02d, %s: listening…", "व्हॉइस क्लिप %d:%02d, %s: ऐकत आहे…"), (int) seconds / 60, (int) seconds % 60,
                    marathi ? nie.translator.rtranslator.family.MyLanguage.pick(this, "Marathi", "मराठी") : nie.translator.rtranslator.family.MyLanguage.pick(this, "English", "इंग्रजी")));
            final ClipJob job = new ClipJob(clip, sourceIsFirst, pieces.size());
            // mr39: who sent it, from the WhatsApp voice-message notification of the same length
            nie.translator.rtranslator.notify.VoiceNotes.Match from = nie.translator.rtranslator.notify.VoiceNotes.match(this, seconds);
            if (from != null) { job.sender = from.sender; job.when = from.when; }
            new nie.translator.rtranslator.tools.Diagnostics.Row("clip_sender").note(from != null ? "matched notification"
                    : nie.translator.rtranslator.notify.WhatsAppNotificationService.hasAccess(this) ? "no matching notification" : "no notification access").log();
            clipJob = job;
            speechRecognizer.setMessagingUse(true);   // mr57: voice note = messaging idle timeout
            String code = sourceIsFirst ? firstLanguage.getCode() : secondLanguage.getCode();
            job.code = code;
            java.util.List<float[]> first;
            synchronized (job) {
                first = new ArrayList<>(pieces.subList(0, Math.min(CLIP_PIECES_AT_ONCE, pieces.size())));
                job.waiting.addAll(pieces.subList(first.size(), pieces.size()));
            }
            for (float[] piece : first) speechRecognizer.recognize(piece, SPEECH_BEAM_SIZE, code);
            // safety net: never leave the mic blocked if a piece gets lost
            mainHandler.postDelayed(() -> {
                if (clipJob == job) {
                    new nie.translator.rtranslator.tools.Diagnostics.Row("clip_error").note("timeout after " + job.texts.size() + " of " + job.pieces).log();
                    job.giveUp();
                    while (clipJob == job) job.add("");
                }
            }, (long) (seconds * 4000) + 90000);
            keepAwake((long) (seconds * 4000) + 90000);
          } finally {
            clipStarting = false;
          }
        }, "clip-decode").start();
    }

    /** mr114: a shared clip is being read (before clipJob exists). */
    private volatile boolean clipStarting;

    private void finishClip(ClipJob job) {
        clipJob = null;
        StringBuilder b = new StringBuilder();
        for (String t : job.texts) {
            if (t.isEmpty()) continue;
            if (b.length() > 0) b.append(' ');
            b.append(t);
        }
        ClipStore.Clip clip = job.clip;
        clip.heard = nie.translator.rtranslator.culture.AsrFixes.apply(this, b.toString(), clip.language);   // mr70: known mishearings
        clip.recogniseMs = System.currentTimeMillis() - job.started;
        ClipStore.get(this).save();
        if (clip.heard.isEmpty()) {
            ClipStore.get(this).log("heard", clip);
            showNotice(nie.translator.rtranslator.family.MyLanguage.pick(this, "No speech recognised in the voice clip", "व्हॉइस क्लिपमध्ये बोलणे ओळखता आले नाही"));
            return;
        }
        nextClipId = clip.id;
        nextSender = job.sender;
        nextWhen = job.when;
        if (job.sender == null) showNotice(nie.translator.rtranslator.family.MyLanguage.pick(this, "Voice note not added to a chat: couldn't tell who sent it", "व्हॉइस मेसेज चॅटमध्ये जोडला नाही: कोणी पाठवला ते कळले नाही"));
        translateWithCulture(clip.heard, job.sourceIsFirst, true, Double.NaN, clip.heard, -1, null, null);
        nextClipId = null;   // consumed by translateWithCulture; cleared in case it returned early
        claudeForClip(clip, job.sender);
    }

    /**
     * mr43: Claude mode for voice notes. The offline transcript goes through the same routing as text
     * (long or doubtful lines to Claude when online); Claude's English is added under the clip and saved
     * on its chat message. Offline only and unsure: the clip gets the "check carefully" note.
     */
    private void claudeForClip(final ClipStore.Clip clip, final String sender) {
        if (!nie.translator.rtranslator.cloud.ClaudeTranslator.enabled(this)) return;
        final boolean marathi = "mr".equals(clip.language) || nie.translator.rtranslator.chats.ChatTranslate.mostlyMarathi(clip.heard);
        final String heard = clip.heard;
        new Thread(() -> {
            java.util.List<String> earlier = nie.translator.rtranslator.notify.RecentMessages.recent(sender, 6);
            nie.translator.rtranslator.cloud.Router.Routed r = nie.translator.rtranslator.cloud.Router.translate(this, heard, marathi, earlier, sender, sender, null, true);
            if (r.route.equals("offline")) return;
            if (sender != null) nie.translator.rtranslator.notify.RecentMessages.add(sender, sender + ": " + heard);
            mainHandler.post(() -> {
                GuiMessage gm = findMessage(clip.messageId);
                if (gm == null) return;
                Annotation ann = Annotation.fromJson(gm.getMessage().getAnnotation());
                if (r.route.equals("claude")) {
                    ann.notes.add("Claude: " + r.claude);
                    for (String f : r.flags) ann.notes.add("🚩 " + f);
                    for (String n : r.notes) ann.notes.add("ℹ " + n);
                }
                else ann.notes.add(nie.translator.rtranslator.cloud.Router.UNSURE_NOTE + " (long or unclear; no Claude: " + r.reason + ")");
                Message m = new Message(gm.getMessage().getTextToTranslate(), gm.getMessage().getText());
                m.setAnnotation(ann.toJson());
                GuiMessage updated = new GuiMessage(m, gm.getMessageID(), gm.isMine(), true);
                notifyMessage(updated);
                addOrUpdateMessage(updated);
            });
        }, "clip-claude").start();
    }

    /** Adds the clip label and, once a reference is in, the check (word error rate, translation of what was said). */
    private void decorateClip(Annotation ann, ClipStore.Clip clip) {
        String label = String.format(java.util.Locale.US, "🎧 Voice clip %d:%02d", (int) clip.seconds / 60, (int) clip.seconds % 60);
        if (!ann.notes.contains(label)) ann.notes.add(0, label);
        java.util.Iterator<Annotation.Option> it = ann.options.iterator();
        while (it.hasNext()) {
            String k = it.next().kind;
            if (Annotation.OPT_REFERENCE.equals(k) || Annotation.OPT_ASK_SENDER.equals(k) || Annotation.OPT_PICK_REFERENCE.equals(k)) it.remove();
        }
        // mr22: notes from earlier states are rebuilt each time
        java.util.Iterator<String> nt = ann.notes.iterator();
        while (nt.hasNext()) {
            String n = nt.next();
            if (n.startsWith("Gemini") || n.startsWith("Sender wrote") || n.startsWith("Reference (") || n.startsWith("Words heard right")
                    || n.startsWith("Can't compare") || n.startsWith("Translation of what") || n.startsWith("⚠ Gemini") || n.startsWith("Version ")) nt.remove();
        }
        if (!clip.hasReference()) {   // mr44: Gemini checks removed (Claude mode instead)
            return;
        }
        String said;
        if ("gemini".equals(clip.referenceSource)) said = "Reference (2 Gemini models agreed): " + clip.reference;
        else if ("confirmed".equals(clip.referenceSource)) said = "Reference (version you picked): " + clip.reference;
        else said = "Sender wrote: " + clip.reference;
        ann.notes.add(said);
        String check;
        if (clip.scored) {
            check = String.format(java.util.Locale.US, "Words heard right: about %d %% (word error rate %.0f %%, %d words)",
                    Math.max(0, Math.round(100 - clip.wer())), clip.wer(), clip.refWords);
        } else {
            check = "Can't compare words: the sender wrote Marathi in Latin letters";
        }
        ann.notes.add(check);
        if (!clip.translationOfReference.isEmpty()) {
            ann.notes.add("Translation of what was said: " + clip.translationOfReference);
        }
    }

    private void setClipReference(String clipId, String text, String source) {
        if (clipId == null || text == null || text.trim().isEmpty()) return;
        final ClipStore store = ClipStore.get(this);
        final ClipStore.Clip clip = store.find(clipId);
        if (clip == null) return;
        store.setReference(clip, text, source == null ? "sender" : source);
        afterReference(clip);
    }

    /** Shows the score and translates the reference, to compare with the translation of what was heard. */
    private void afterReference(final ClipStore.Clip clip) {
        final ClipStore store = ClipStore.get(this);
        if (clip.scored) {
            int[] t = store.totals(clip.language);
            showNotice(String.format(java.util.Locale.US, "Words heard right: about %d %%. All %d checked %s clips: about %d %%",
                    Math.max(0, Math.round(100 - clip.wer())), t[0], "mr".equals(clip.language) ? "Marathi" : "English",
                    t[2] == 0 ? 0 : Math.max(0, Math.round(100 - 100.0 * t[1] / t[2]))));
        }
        updateClipMessage(clip);
        final boolean sourceIsFirst = "mr".equals(clip.language) == firstIsMarathi();
        boolean latinMarathi = "mr".equals(clip.language) && !nie.translator.rtranslator.clips.ClipScore.hasDevanagari(clip.reference);
        if (translator == null || latinMarathi) {
            store.log("checked", clip);
            return;
        }
        CustomLocale in = sourceIsFirst ? firstLanguage : secondLanguage;
        CustomLocale out = sourceIsFirst ? secondLanguage : firstLanguage;
        // mr25: the reference goes through the same name / phrase rules as what the app heard
        final boolean refMarathi = "mr".equals(clip.language);
        final Annotator refAnnotator = CultureStore.get(this).annotator();
        final Annotator.Prepared refPrepared = refAnnotator.prepareSource(clip.reference, refMarathi, Annotator.QUESTION_AUTO);
        translator.translateQuiet(refPrepared.text, in, out, new Translator.TranslateListener() {
            @Override
            public void onTranslatedText(String t, String translated, long resultID, boolean isFinal, CustomLocale languageOfText) {
                if (!isFinal) return;
                if (translated != null) {
                    try {
                        translated = refAnnotator.finishTarget(translated, !refMarathi, Annotator.QUESTION_AUTO, refPrepared);
                    } catch (RuntimeException e) {
                        Log.e("Culture", "reference rules failed", e);
                    }
                }
                clip.translationOfReference = translated == null ? "" : translated;
                store.save();
                store.log("checked", clip);
                mainHandler.post(() -> updateClipMessage(clip));
            }

            @Override
            public void onFailure(int[] reasons, long value) {
                store.log("checked", clip);
            }
        });
    }

    private void updateClipMessage(ClipStore.Clip clip) {
        GuiMessage gm = findMessage(clip.messageId);
        if (gm == null) return;
        Annotation ann = Annotation.fromJson(gm.getMessage().getAnnotation());
        decorateClip(ann, clip);
        Message m = new Message(gm.getMessage().getTextToTranslate(), gm.getMessage().getText());
        m.setAnnotation(ann.toJson());
        GuiMessage updated = new GuiMessage(m, gm.getMessageID(), gm.isMine(), true);
        notifyMessage(updated);
        addOrUpdateMessage(updated);
    }

    /** mr19: an option tapped under a message. */
    private void applyOption(long id, String kind, String a, String b) {
        GuiMessage gm = findMessage(id);
        if (gm == null || kind == null) return;
        Annotation ann = Annotation.fromJson(gm.getMessage().getAnnotation());
        String sent = gm.getMessage().getTextToTranslate() != null ? gm.getMessage().getTextToTranslate() : ann.sentSource;
        boolean sourceIsFirst = gm.isMine();
        new nie.translator.rtranslator.tools.Diagnostics.Row("option").note(kind).log();
        switch (kind) {
            case Annotation.OPT_REPLACE_SOURCE: {
                String fixed = sent.replace(a, b);
                boolean name = false;
                for (nie.translator.rtranslator.culture.CultureDictionary.Hit h : CultureStore.get(this).getDictionary().findMarathi(b)) {
                    if (h.entry.isPersonal()) name = true;
                }
                translateWithCulture(fixed, sourceIsFirst, ann.fromSpeech, ann.recognitionScore, ann.recognisedText.isEmpty() ? sent : ann.recognisedText,
                        id, Annotator.QUESTION_AUTO, new String[]{name ? CorrectionsLog.NAME : CorrectionsLog.RECOGNITION, sent, "did you mean: " + a + " -> " + b});
                break;
            }
            case Annotation.OPT_QUESTION:
            case Annotation.OPT_STATEMENT: {
                String mode = Annotation.OPT_QUESTION.equals(kind) ? Annotator.QUESTION_YES : Annotator.QUESTION_NO;
                translateWithCulture(sent, sourceIsFirst, ann.fromSpeech, ann.recognitionScore, ann.recognisedText, id, mode,
                        new String[]{CorrectionsLog.TRANSLATION, gm.getMessage().getText(), "marked as " + mode});
                break;
            }
            case Annotation.OPT_KIN: {
                String before = gm.getMessage().getText();
                String after = Kinship.applyChoice(before, a, b);
                // drop the other choices for this word, keep a note of the choice
                java.util.Iterator<Annotation.Option> it = ann.options.iterator();
                while (it.hasNext()) {
                    Annotation.Option o = it.next();
                    if (Annotation.OPT_KIN.equals(o.kind) && a.equals(o.a)) it.remove();
                }
                for (Kinship.Choice c : Kinship.choices(a)) {
                    if (c.marathi.equals(b)) ann.notes.add(a + " = " + b + " (" + c.english + ")");
                }
                if (!ann.romanTarget.isEmpty()) ann.romanTarget = nie.translator.rtranslator.culture.Romanizer.romanize(after);
                Message m = new Message(sent, after);
                m.setAnnotation(ann.toJson());
                GuiMessage updated = new GuiMessage(m, id, gm.isMine(), true);
                notifyMessage(updated);
                addOrUpdateMessage(updated);
                CorrectionsLog.get(this).log(CorrectionsLog.TRANSLATION, ann.sourceLanguage, before, after, sent, after, "kinship: " + a + " = " + b);
                break;
            }
            default:
                break;
        }
    }

    /**
     * mr19: long-press fixes. what = "source" (a = corrected original), "meaning" (a = corrected
     * translation), "name" (a = word as recognised, b = right name in Marathi, c = English spelling).
     */
    private void fixMessage(long id, String what, String a, String b, String c) {
        GuiMessage gm = findMessage(id);
        if (gm == null || what == null) return;
        Annotation ann = Annotation.fromJson(gm.getMessage().getAnnotation());
        String sent = gm.getMessage().getTextToTranslate() != null ? gm.getMessage().getTextToTranslate() : ann.sentSource;
        boolean sourceIsFirst = gm.isMine();
        switch (what) {
            case "source":
                if (a == null || a.trim().isEmpty() || a.trim().equals(sent)) return;
                translateWithCulture(a.trim(), sourceIsFirst, ann.fromSpeech, Double.NaN, ann.recognisedText.isEmpty() ? sent : ann.recognisedText, id,
                        Annotator.QUESTION_AUTO, new String[]{CorrectionsLog.RECOGNITION, sent, "fixed the recognised text"});
                break;
            case "meaning": {
                if (a == null || a.trim().isEmpty()) return;
                String before = gm.getMessage().getText();
                ann.warnings.clear();
                ann.warningsMarathi.clear();
                ann.options.clear();
                ann.notes.add("Corrected by hand.");
                if (Romanizer_has(a)) ann.romanTarget = nie.translator.rtranslator.culture.Romanizer.romanize(a);
                Message m = new Message(sent, a.trim());
                m.setAnnotation(ann.toJson());
                GuiMessage updated = new GuiMessage(m, id, gm.isMine(), true);
                notifyMessage(updated);
                addOrUpdateMessage(updated);
                CorrectionsLog.get(this).log(CorrectionsLog.TRANSLATION, ann.sourceLanguage, before, a.trim(), sent, a.trim(), "fixed the meaning");
                break;
            }
            case "name": {
                if (b == null || b.trim().isEmpty()) return;
                String heard = a == null ? "" : a.trim();
                CultureStore.get(this).addPersonalName(b.trim(), c, heard);
                CorrectionsLog.get(this).log(CorrectionsLog.NAME, ann.sourceLanguage, heard, b.trim(), sent, gm.getMessage().getText(),
                        "name" + (c != null && !c.trim().isEmpty() ? " (" + c.trim() + ")" : ""));
                if (!ann.sourceLanguage.equals("mr") && !Romanizer_has(sent)) {
                    // English original: translate it again; the new name is now capitalised in the
                    // English and its wrong Marathi form replaced in the translation
                    translateWithCulture(sent, sourceIsFirst, ann.fromSpeech, Double.NaN,
                            ann.recognisedText.isEmpty() ? sent : ann.recognisedText, id, Annotator.QUESTION_AUTO, null);
                } else if (!heard.isEmpty() && sent.contains(heard)) {
                    translateWithCulture(sent.replace(heard, b.trim()), sourceIsFirst, ann.fromSpeech, Double.NaN,
                            ann.recognisedText.isEmpty() ? sent : ann.recognisedText, id, Annotator.QUESTION_AUTO, null);
                }
                break;
            }
            default:
                break;
        }
    }

    private static boolean Romanizer_has(String s) {
        return nie.translator.rtranslator.culture.Romanizer.hasDevanagari(s);
    }

    /** mr126: the last Play or Slower, so quick repeat taps don't chop it up (same rules as Listen in a chat). */
    private String playKey = "";
    private int playCount;
    private volatile String playId = "";
    private volatile long playAskedAt, playHeardAt;

    @Override
    protected void onSpeechStarted(String id) {
        if (id != null && id.equals(playId)) playHeardAt = android.os.SystemClock.elapsedRealtime();
    }

    /** mr19: plays a text at a slower speed, even when the speaker button is muted (the user asked for it). */
    private void speakSlowly(String text, boolean marathi, float rate) {   // mr72: rate 1.0 = the ▶ Play button
        if (text == null || tts == null || !tts.isActive()) return;
        String key = rate + " " + text;
        switch (nie.translator.rtranslator.tools.Listen.tap(key.equals(playKey), tts.isSpeaking(), playAskedAt, playHeardAt, android.os.SystemClock.elapsedRealtime())) {
            case IGNORE:
                return;
            case STOP:
                playAskedAt = 0;
                tts.stop();
                return;
            default:
                break;
        }
        CustomLocale lang = marathi == firstIsMarathi() ? firstLanguage : secondLanguage;
        if (nie.translator.rtranslator.tools.Listen.noVoice(this, tts.setLanguage(lang, this), marathi)) return;   // it was read in the English voice
        playKey = key;
        playHeardAt = 0;
        playAskedAt = android.os.SystemClock.elapsedRealtime();
        playId = "slow" + (++playCount);
        tts.setSpeechRate(rate);
        if (tts.speak(text, android.speech.tts.TextToSpeech.QUEUE_FLUSH, null, playId) != android.speech.tts.TextToSpeech.SUCCESS) playAskedAt = 0;
        mainHandler.postDelayed(() -> {
            if (tts != null) tts.setSpeechRate(1.0f);
        }, 300);
    }

    private void compareResults(NeuralNetworkApiResult firstResult, NeuralNetworkApiResult secondResult) {
        // mr5: when the recognizer already chose the language (Marathi language ID), one side is undefined
        boolean firstUndefined = firstResult.getText().equals(Recognizer.UNDEFINED_TEXT);
        boolean secondUndefined = secondResult.getText().equals(Recognizer.UNDEFINED_TEXT);
        if (firstUndefined && !secondUndefined) {
            translate(secondResult.getText(), secondLanguage, firstLanguage, TRANSLATOR_BEAM_SIZE, false, secondResultTranslateListener);
            return;
        }
        if (secondUndefined && !firstUndefined) {
            translate(firstResult.getText(), firstLanguage, secondLanguage, TRANSLATOR_BEAM_SIZE, false, firstResultTranslateListener);
            return;
        }
        if (firstUndefined) {   // nothing usable was heard
            restartMicIfNeeded();
            return;
        }
        // mr15: only reached if the recogniser returned text in both languages (not expected any more);
        // pick the more confident one. The ML Kit text language check was removed.
        compareResultsConfidence(firstResult, secondResult);
    }

    private void translate(final String textToTranslate, final CustomLocale languageInput, final CustomLocale languageOutput, int beamSize, boolean saveResults, final Translator.TranslateListener responseListener){
        if (translator == null) return;   // mr92: no models yet
        if(!isMetaText(textToTranslate)) {
            translator.translate(textToTranslate, languageInput, languageOutput, beamSize, saveResults, responseListener);
        }else{
            //we restart the mic here
            restartMicIfNeeded();
        }
    }

    /** mr6: short on-screen notices from any thread. */
    private void showNotice(final String text) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                Toast.makeText(WalkieTalkieService.this, text, Toast.LENGTH_SHORT).show();
            }
        });
    }

    /** Restarts the mic after a result (manual mode: the recorder waits for the next button press). */
    private void restartMicIfNeeded() {
        startVoiceRecorder();
        notifyMicActivated();
    }

    private void compareResultsConfidence(NeuralNetworkApiResult firstResult, NeuralNetworkApiResult secondResult) {
        if (firstResult.getConfidenceScore() >= secondResult.getConfidenceScore()) {
            translate(firstResult.getText(), firstLanguage, secondLanguage, TRANSLATOR_BEAM_SIZE, false, firstResultTranslateListener);
        } else {
            translate(secondResult.getText(), secondLanguage, firstLanguage, TRANSLATOR_BEAM_SIZE, false, secondResultTranslateListener);
        }
    }

    public static class WalkieTalkieServiceCommunicator extends VoiceTranslationServiceCommunicator {
        private ArrayList<LanguageListener> firstLanguageListeners = new ArrayList<>();
        private ArrayList<LanguageListener> secondLanguageListeners = new ArrayList<>();

        /** mr19: recognised text to check before translating. */
        public interface DraftListener {
            void onDraft(String text, String language);
        }

        private final ArrayList<DraftListener> draftListeners = new ArrayList<>();

        public void addDraftListener(DraftListener l) {
            if (!draftListeners.contains(l)) draftListeners.add(l);
        }

        public void removeDraftListener(DraftListener l) {
            draftListeners.remove(l);
        }

        public void translateCheckedDraft(String text, String draftOf, String language) {
            Bundle bundle = new Bundle();
            bundle.putInt("command", TRANSLATE_TEXT);
            bundle.putString("text", text);
            bundle.putString("draftOf", draftOf);
            bundle.putString("draftLanguage", language);
            super.sendToService(bundle);
        }

        /** mr112: takes a translation off the Translate screen (id -1: all of them). History is not touched. */
        public void removeMessage(long messageId) {
            Bundle bundle = new Bundle();
            bundle.putInt("command", REMOVE_MESSAGE);
            bundle.putLong("messageId", messageId);
            super.sendToService(bundle);
        }

        public void setQuestionMode(String mode) {
            Bundle bundle = new Bundle();
            bundle.putInt("command", SET_QUESTION_MODE);
            bundle.putString("mode", mode);
            super.sendToService(bundle);
        }

        public void applyOption(long messageId, String kind, String a, String b) {
            Bundle bundle = new Bundle();
            bundle.putInt("command", APPLY_OPTION);
            bundle.putLong("messageId", messageId);
            bundle.putString("kind", kind);
            bundle.putString("a", a);
            bundle.putString("b", b);
            super.sendToService(bundle);
        }

        public void fixMessage(long messageId, String what, String a, String b, String c) {
            Bundle bundle = new Bundle();
            bundle.putInt("command", FIX_MESSAGE);
            bundle.putLong("messageId", messageId);
            bundle.putString("what", what);
            bundle.putString("a", a);
            bundle.putString("b", b);
            bundle.putString("c", c);
            super.sendToService(bundle);
        }

        public void translateClip(String path, String mime, boolean marathi) {
            Bundle bundle = new Bundle();
            bundle.putInt("command", TRANSLATE_CLIP);
            bundle.putString("path", path);
            bundle.putString("mime", mime);
            bundle.putBoolean("marathi", marathi);
            super.sendToService(bundle);
        }

        public void setClipReference(String clipId, String text) {
            setClipReference(clipId, text, "sender");
        }

        public void setClipReference(String clipId, String text, String source) {
            Bundle bundle = new Bundle();
            bundle.putInt("command", SET_CLIP_REFERENCE);
            bundle.putString("clipId", clipId);
            bundle.putString("text", text);
            bundle.putString("source", source);
            super.sendToService(bundle);
        }

        public void speakSlowly(String text, boolean marathi) {
            speak(text, marathi, 0.6f);
        }

        /** mr72: plays a text (rate 1.0 normal, 0.6 slow), even when the speaker button is muted. */
        public void speak(String text, boolean marathi, float rate) {
            Bundle bundle = new Bundle();
            bundle.putFloat("rate", rate);
            bundle.putInt("command", SPEAK_SLOWLY);
            bundle.putString("text", text);
            bundle.putBoolean("marathi", marathi);
            super.sendToService(bundle);
        }

        public WalkieTalkieServiceCommunicator(int id) {
            super(id);
            super.serviceHandler = new Handler(new Handler.Callback() {
                @Override
                public boolean handleMessage(@NonNull android.os.Message msg) {
                    msg.getData().setClassLoader(GuiMessage.class.getClassLoader());
                    int callbackMessage = msg.getData().getInt("callback", -1);
                    Bundle data= msg.getData();
                    if(!executeCallback(callbackMessage,data)){
                        switch (callbackMessage){
                            case ON_DRAFT: {
                                String text = data.getString("text");
                                String language = data.getString("language");
                                for (DraftListener l : new ArrayList<>(draftListeners)) l.onDraft(text, language);
                                break;
                            }
                            case ON_FIRST_LANGUAGE:{
                                CustomLocale language = (CustomLocale) data.getSerializable("language");
                                while (!firstLanguageListeners.isEmpty()) {
                                    firstLanguageListeners.remove(0).onLanguage(language);
                                }
                                break;
                            }
                            case ON_SECOND_LANGUAGE:{
                                CustomLocale language = (CustomLocale) data.getSerializable("language");
                                while (!secondLanguageListeners.isEmpty()) {
                                    secondLanguageListeners.remove(0).onLanguage(language);
                                }
                                break;
                            }
                        }
                    }
                    return true;
                }
            });
        }

        public void getFirstLanguage(LanguageListener responseListener){
            firstLanguageListeners.add(responseListener);
            if (firstLanguageListeners.size() == 1) {
                Bundle bundle = new Bundle();
                bundle.putInt("command", GET_FIRST_LANGUAGE);
                super.sendToService(bundle);
            }
        }

        public void getSecondLanguage(LanguageListener responseListener){
            secondLanguageListeners.add(responseListener);
            if (secondLanguageListeners.size() == 1) {
                Bundle bundle = new Bundle();
                bundle.putInt("command", GET_SECOND_LANGUAGE);
                super.sendToService(bundle);
            }
        }

        public void changeFirstLanguage(CustomLocale language) {
            Bundle bundle = new Bundle();
            bundle.putInt("command", WalkieTalkieService.CHANGE_FIRST_LANGUAGE);
            bundle.putSerializable("language", language);
            super.sendToService(bundle);
        }

        public void changeSecondLanguage(CustomLocale language) {
            Bundle bundle = new Bundle();
            bundle.putInt("command", WalkieTalkieService.CHANGE_SECOND_LANGUAGE);
            bundle.putSerializable("language", language);
            super.sendToService(bundle);
        }

        public void startManualRecognition() {
            Bundle bundle = new Bundle();
            bundle.putInt("command", START_MANUAL_RECOGNITION);
            super.sendToService(bundle);
        }

        public void stopManualRecognition() {
            Bundle bundle = new Bundle();
            bundle.putInt("command", STOP_MANUAL_RECOGNITION);
            super.sendToService(bundle);
        }

        public void startRecognizingFirstLanguage() {
            Bundle bundle = new Bundle();
            bundle.putInt("command", START_RECOGNIZING_FIRST_LANGUAGE);
            super.sendToService(bundle);
        }

        public void stopRecognizingFirstLanguage() {
            Bundle bundle = new Bundle();
            bundle.putInt("command", STOP_RECOGNIZING_FIRST_LANGUAGE);
            super.sendToService(bundle);
        }

        public void startRecognizingSecondLanguage() {
            Bundle bundle = new Bundle();
            bundle.putInt("command", START_RECOGNIZING_SECOND_LANGUAGE);
            super.sendToService(bundle);
        }

        public void stopRecognizingSecondLanguage() {
            Bundle bundle = new Bundle();
            bundle.putInt("command", STOP_RECOGNIZING_SECOND_LANGUAGE);
            super.sendToService(bundle);
        }

        public void startRecognizingAutoLanguage() {
            Bundle bundle = new Bundle();
            bundle.putInt("command", START_RECOGNIZING_AUTO_LANGUAGE);
            super.sendToService(bundle);
        }

        /** mr19: typed text to translate (Marathi if it has Devanagari letters, otherwise English). */
        public void translateText(String text) {
            Bundle bundle = new Bundle();
            bundle.putInt("command", TRANSLATE_TEXT);
            bundle.putString("text", text);
            super.sendToService(bundle);
        }

        public void stopRecognizingAutoLanguage() {
            Bundle bundle = new Bundle();
            bundle.putInt("command", STOP_RECOGNIZING_AUTO_LANGUAGE);
            super.sendToService(bundle);
        }
    }

    public interface LanguageListener{
        void onLanguage(CustomLocale language);
    }
}
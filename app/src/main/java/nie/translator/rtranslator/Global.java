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

package nie.translator.rtranslator;

import android.app.ActivityManager;
import android.app.Application;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;

import java.io.File;
import java.util.ArrayList;

import nie.translator.rtranslator.access.AccessActivity;
import nie.translator.rtranslator.tools.CustomLocale;
import nie.translator.rtranslator.tools.TTS;
import nie.translator.rtranslator.voice_translation.neural_networks.NeuralNetworkApi;
import nie.translator.rtranslator.voice_translation.neural_networks.translation.Translator;
import nie.translator.rtranslator.voice_translation.neural_networks.voice.Recognizer;
import nie.translator.rtranslator.voice_translation.neural_networks.voice.Recorder;


public class Global extends Application implements DefaultLifecycleObserver {
    private ArrayList<CustomLocale> languages = new ArrayList<>();
    private ArrayList<CustomLocale> ttsLanguages = new ArrayList<>();
    private CustomLocale firstLanguage;
    private CustomLocale secondLanguage;
    private Translator translator;
    private Recognizer speechRecognizer;
    private String name = "";
    private String apiKeyFileName = "";
    private int micSensitivity = -1;
    private int speechTimeout = -1;
    private int prevVoiceDuration = -1;
    private int amplitudeThreshold = Recorder.DEFAULT_AMPLITUDE_THRESHOLD;
    private boolean isForeground = false;
    @Nullable
    private AccessActivity accessActivity;
    private Handler mainHandler;
    private static Handler mHandler = new Handler();
    private final Object lock = new Object();

    @Override
    public void onCreate() {
        super.onCreate();
        if (nie.translator.rtranslator.tools.RestartActivity.isHelperProcess(this)) return;   // mr126: only reopens Gappa
        mainHandler = new Handler(Looper.getMainLooper());
        nie.translator.rtranslator.tools.Diagnostics.init(this);   // mr6
        nie.translator.rtranslator.tools.Transcript.init(this);    // mr13: saved transcript in Downloads
        nie.translator.rtranslator.tools.CrashRecorder.install(this);   // mr13: crash file + how earlier runs ended
        nie.translator.rtranslator.tools.EdgeToEdge.install(this);   // mr66: targetSdk 36 draws behind the system bars
        nie.translator.rtranslator.chat.Push.boot(this);   // mr101: Firebase must exist before a chat wake-up is handled
        nie.translator.rtranslator.tools.ModelStore.finishPatches(this);   // mr123: before a speech model loads
        getMicSensitivity();
        createNotificationChannel();
        nie.translator.rtranslator.cloud.Recheck.schedule(this);   // mr91: offline lines kept from before a restart
        // mr44: Gemini removed (owner 2026-12-11): its saved key is deleted from the phone
        android.content.SharedPreferences sp = androidx.preference.PreferenceManager.getDefaultSharedPreferences(this);
        sp.edit().remove("geminiApiKey").apply();
        // mr44: new routing defaults (8 words / round trip 50); mr43's stored defaults 12 / 30 are dropped once
        if (!sp.getBoolean("routeDefaults44", false)) {
            android.content.SharedPreferences.Editor ed = sp.edit().putBoolean("routeDefaults44", true);
            if ("12".equals(sp.getString("claudeRouteWords", ""))) ed.remove("claudeRouteWords");
            if ("30".equals(sp.getString("claudeRouteRoundTrip", ""))) ed.remove("claudeRouteRoundTrip");
            ed.apply();
        }
        // mr45: Quick translate on by default (mr43/44 had it off; opening Settings stored that off)
        // mr53: Quick translate OFF by default (the owner: notifications cluttered); switched off once, Settings turns it back on
        if (!sp.getBoolean("quickOff53", false)) sp.edit().putBoolean("quickDefault45", true).putBoolean("quickOff53", true).putBoolean("quickTranslate", false).apply();
        // mr69 (recheck item 6): new installs default to Sonnet with their own key; a phone already using its own
        // key that never picked a model (the owner's Pixel) keeps Opus, which it has been using.
        if (!sp.getBoolean("model69", false)) {
            android.content.SharedPreferences.Editor e69 = sp.edit().putBoolean("model69", true);
            try {
                String k = nie.translator.rtranslator.cloud.ClaudeKey.get(this);
                if (!sp.contains("claudeModel") && k != null && k.startsWith("sk-ant-")) e69.putString("claudeModel", "claude-opus-5-5");
            } catch (Throwable ignored) {
            }
            e69.apply();
        }
        // mr48: "Check speech before translating" was on, so main-screen mic results went into the text box
        // and were never translated (mr47 logs: mic_draft). Quick translate ignores it. Switched off once.
        if (!sp.getBoolean("checkOff48", false)) {
            boolean was = sp.getBoolean("checkBeforeTranslating", false);
            sp.edit().putBoolean("checkOff48", true).putBoolean("checkBeforeTranslating", false).apply();
            if (was) new nie.translator.rtranslator.tools.Diagnostics.Row("setting_changed").note("check speech before translating switched off (mr48)").log();
        }
        // mr114: Quick translate retired; a notification it left from an older version (id 11, no service yet) goes
        try {
            ((android.app.NotificationManager) getSystemService(NOTIFICATION_SERVICE)).cancel(11);
        } catch (Throwable ignored) {
        }
        try {
            nie.translator.rtranslator.family.PackUpdates.schedule(this);   // mr55: quiet model-pack updates on Wi-Fi
            nie.translator.rtranslator.family.DownloadNag.schedule(this);   // mr112: daily reminder while the files are missing
            if (!BuildConfig.PLAY) nie.translator.rtranslator.tools.AppUpdate.schedule(this);   // mr61; mr65: Play updates the Play build: daily app-update check on Wi-Fi
            nie.translator.rtranslator.family.Privacy.schedule(this);
            nie.translator.rtranslator.family.AccessRequest.schedule(this);   // mr58: hourly while a Claude request is pending   // mr57: daily diagnostics upload if opted in
        } catch (Throwable ignored) {
        }
        // mr15: follow whether the app is on screen (the onStart/onStop below were never registered before,
        // so the mr13 app_background / app_foreground rows never appeared)
        androidx.lifecycle.ProcessLifecycleOwner.get().getLifecycle().addObserver(this);
    }

    // mr15: released the models by closing the app after 5 min in the background. mr27: no timer any more
    // (the owner: reopening every time to check a WhatsApp message cost ~12 s of model loading). The app stays
    // loaded until Android asks for memory back (onTrimMemory below); Android may still end it on its own.
    // Closing the whole app is still the only reliable way to give back the ~2.3 GB the ONNX models hold.
    private final Runnable idleRelease = new Runnable() {
        @Override
        public void run() {
            if (isForeground) {
                return;
            }
            if (speechRecognizer == null || translator == null || accessActivity != null) {
                return;   // first-run download or loading: nothing to release yet
            }
            // mr117 review M6: never close the app under a call, a ringing phone or Stay connected (which exists to keep
            // the connection open); those keep the process for themselves
            if (nie.translator.rtranslator.chat.CallSession.current() != null
                    && nie.translator.rtranslator.chat.CallSession.current().state() != nie.translator.rtranslator.chat.CallSession.State.ENDED) {
                return;
            }
            if (nie.translator.rtranslator.chat.StayConnected.isRunning() || nie.translator.rtranslator.chat.CallRing.isRinging()) {
                return;
            }
            new nie.translator.rtranslator.tools.Diagnostics.Row("idle_release")
                    .note("Android asked for memory (level " + lastTrimLevel + ") ; app closed").logNow();
            stopService(new android.content.Intent(Global.this, nie.translator.rtranslator.voice_translation._walkie_talkie_mode._walkie_talkie.WalkieTalkieService.class));
            try {
                ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
                if (am != null) {
                    for (ActivityManager.AppTask task : am.getAppTasks()) {
                        task.finishAndRemoveTask();
                    }
                }
            } catch (RuntimeException ignored) {
            }
            mainHandler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (!isForeground) {
                        System.exit(0);
                    }
                }
            }, 1500);
        }
    };

    private volatile int lastTrimLevel = 0;

    /** mr27: no timed close in the background; only a pending close is cancelled (see onTrimMemory). */
    public void scheduleIdleRelease() {
        mainHandler.removeCallbacks(idleRelease);
    }

    public void initializeTranslator(NeuralNetworkApi.InitListener initListener){
        if(translator == null) {
            translator = new Translator(this, Translator.NLLB_CACHE, initListener);
        }else{
            initListener.onInitializationFinished();
        }
    }

    public void initializeSpeechRecognizer(NeuralNetworkApi.InitListener initListener){
        if(speechRecognizer == null) {
            speechRecognizer = new Recognizer(this, true, initListener);
        }else{
            initListener.onInitializationFinished();
        }
    }

    /** mr15: the app only does Marathi and English. The TTS check still runs so a missing voice engine is reported. */
    public static final String MARATHI = "mr";
    public static final String ENGLISH = "en";

    public ArrayList<CustomLocale> getFixedLanguages() {
        ArrayList<CustomLocale> list = new ArrayList<>();
        list.add(CustomLocale.getInstance(MARATHI));
        list.add(CustomLocale.getInstance(ENGLISH));
        return list;
    }

    public void getLanguages(final boolean recycleResult, boolean ignoreTTSError, final GetLocalesListListener responseListener) {
        if (recycleResult && !languages.isEmpty()) {
            responseListener.onSuccess(languages);
            return;
        }
        TTS.getSupportedLanguages(this, new TTS.SupportedLanguagesListener() {    //we load TTS languages to catch eventual TTS errors
            @Override
            public void onLanguagesListAvailable(ArrayList<CustomLocale> ttsLanguages) {
                languages = getFixedLanguages();
                responseListener.onSuccess(languages);
            }

            @Override
            public void onError(int reason) {
                if (ignoreTTSError) {
                    languages = getFixedLanguages();
                    responseListener.onSuccess(languages);
                } else {
                    responseListener.onFailure(new int[]{reason}, 0);
                }
            }
        });
    }

    public void getTTSLanguages(final boolean recycleResult, final GetLocalesListListener responseListener){
        if(recycleResult && !ttsLanguages.isEmpty()){
            responseListener.onSuccess(ttsLanguages);
        }else{
            TTS.getSupportedLanguages(this, new TTS.SupportedLanguagesListener() {    //we load TTS languages to catch eventual TTS errors
                @Override
                public void onLanguagesListAvailable(ArrayList<CustomLocale> ttsLanguages) {
                    Global.this.ttsLanguages = ttsLanguages;
                    responseListener.onSuccess(ttsLanguages);
                }

                @Override
                public void onError(int reason) {
                    responseListener.onSuccess(new ArrayList<>());
                }
            });
        }
    }

    public Translator getTranslator() {
        return translator;
    }

    public void deleteTranslator(){
        translator = null;
    }

    /** mr120: a call on a small phone frees the offline translator; the main screen loads it again when opened. */
    public void releaseTranslatorForCall() {
        Translator t = translator;
        if (t == null) return;
        translator = null;
        t.release();
    }

    public Recognizer getSpeechRecognizer() {
        return speechRecognizer;
    }

    public void deleteSpeechRecognizer(){
        speechRecognizer = null;
    }

    public boolean isForeground() {
        return isForeground;
    }

    /** mr13: Android asking for memory back; high levels come before a low-memory kill. */
    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        new nie.translator.rtranslator.tools.Diagnostics.Row("trim_memory").note("level " + level).log();
        // mr27: Android is short of memory and this app is in the background: close tidily now (state is
        // saved) rather than be killed mid-write. 15 = RUNNING_CRITICAL, 60 = MODERATE, 80 = COMPLETE.
        if (!isForeground && (level >= 60 || level == 15)) {
            lastTrimLevel = level;
            mainHandler.removeCallbacks(idleRelease);
            mainHandler.post(idleRelease);
        }
    }

    @Override
    public void onStop(@NonNull LifecycleOwner owner) {
        DefaultLifecycleObserver.super.onStop(owner);
        //App in background
        isForeground = false;
        new nie.translator.rtranslator.tools.Diagnostics.Row("app_background").log();   // mr13
        nie.translator.rtranslator.chat.LiveLink.stop();   // 12-20: rings over the open connection only while on screen
        scheduleIdleRelease();   // mr15
    }

    @Override
    public void onStart(@NonNull LifecycleOwner owner) {
        DefaultLifecycleObserver.super.onStart(owner);
        // App in foreground
        isForeground = true;
        mainHandler.removeCallbacks(idleRelease);   // mr15
        new nie.translator.rtranslator.tools.Diagnostics.Row("app_foreground").log();   // mr13
        if (nie.translator.rtranslator.chat.SetupHelp.active(this)) new Thread(() -> nie.translator.rtranslator.chat.SetupHelp.tick(this), "setup-help").start();   // mr131
        nie.translator.rtranslator.chat.LiveLink.start(this);   // 12-20: Fire tablets: ring even without Google push
    }

    @Nullable
    public AccessActivity getRunningAccessActivity() {
        return accessActivity;
    }

    public void setAccessActivity(@Nullable AccessActivity accessActivity) {
        this.accessActivity = accessActivity;
    }

    public interface GetLocalesListListener {
        void onSuccess(ArrayList<CustomLocale> result);

        void onFailure(int[] reasons, long value);
    }

    /** mr15: first language is always Marathi. */
    public void getFirstLanguage(final boolean recycleResult, final GetLocaleListener responseListener) {
        if (firstLanguage == null) firstLanguage = CustomLocale.getInstance(MARATHI);
        responseListener.onSuccess(firstLanguage);
    }

    /** mr15: second language is always English. */
    public void getSecondLanguage(final boolean recycleResult, final GetLocaleListener responseListener) {
        if (secondLanguage == null) secondLanguage = CustomLocale.getInstance(ENGLISH);
        responseListener.onSuccess(secondLanguage);
    }

    public void getFirstAndSecondLanguages(final boolean recycleResult, final GetTwoLocaleListener responseListener){
        getFirstLanguage(recycleResult, new GetLocaleListener() {
            @Override
            public void onSuccess(CustomLocale result1) {
                getSecondLanguage(recycleResult, new GetLocaleListener() {
                    @Override
                    public void onSuccess(CustomLocale result2) {
                        responseListener.onSuccess(result1, result2);
                    }

                    @Override
                    public void onFailure(int[] reasons, long value) {
                        responseListener.onFailure(reasons, value);
                    }
                });
            }

            @Override
            public void onFailure(int[] reasons, long value) {
                responseListener.onFailure(reasons, value);
            }
        });
    }

    public interface GetLocaleListener {
        void onSuccess(CustomLocale result);

        void onFailure(int[] reasons, long value);
    }

    public interface GetTwoLocaleListener {
        void onSuccess(CustomLocale language1, CustomLocale language2);

        void onFailure(int[] reasons, long value);
    }

    public int getAmplitudeThreshold() {
        return amplitudeThreshold;
    }


    public int getMicSensitivity() {
        if (micSensitivity == -1) {
            final SharedPreferences sharedPreferences = this.getSharedPreferences("default", Context.MODE_PRIVATE);
            micSensitivity = sharedPreferences.getInt("micSensibility", 50);
            setAmplitudeThreshold(micSensitivity);
        }
        return micSensitivity;
    }

    public void setMicSensitivity(int value) {
        micSensitivity = value;
        setAmplitudeThreshold(micSensitivity);
        final SharedPreferences sharedPreferences = this.getSharedPreferences("default", Context.MODE_PRIVATE);
        SharedPreferences.Editor editor = sharedPreferences.edit();
        editor.putInt("micSensibility", value);
        editor.apply();
    }

    public int getSpeechTimeout() {
        if (speechTimeout == -1) {
            final SharedPreferences sharedPreferences = this.getSharedPreferences("default", Context.MODE_PRIVATE);
            speechTimeout = sharedPreferences.getInt("speechTimeout", Recorder.DEFAULT_SPEECH_TIMEOUT_MILLIS);
        }
        return speechTimeout;
    }

    public void setSpeechTimeout(int value) {
        speechTimeout = value;
        final SharedPreferences sharedPreferences = this.getSharedPreferences("default", Context.MODE_PRIVATE);
        SharedPreferences.Editor editor = sharedPreferences.edit();
        editor.putInt("speechTimeout", value);
        editor.apply();
    }

    public int getPrevVoiceDuration() {
        if (prevVoiceDuration == -1) {
            final SharedPreferences sharedPreferences = this.getSharedPreferences("default", Context.MODE_PRIVATE);
            prevVoiceDuration = sharedPreferences.getInt("prevVoiceDuration", Recorder.DEFAULT_PREV_VOICE_DURATION);
        }
        return prevVoiceDuration;
    }

    public void setPrevVoiceDuration(int value) {
        prevVoiceDuration = value;
        final SharedPreferences sharedPreferences = this.getSharedPreferences("default", Context.MODE_PRIVATE);
        SharedPreferences.Editor editor = sharedPreferences.edit();
        editor.putInt("prevVoiceDuration", value);
        editor.apply();
    }

    private void setAmplitudeThreshold(int micSensitivity) {
        float amplitudePercentage = 1f - (micSensitivity / 100f);
        if (amplitudePercentage < 0.5f) {
            amplitudeThreshold = Math.round(Recorder.MIN_AMPLITUDE_THRESHOLD + ((Recorder.DEFAULT_AMPLITUDE_THRESHOLD - Recorder.MIN_AMPLITUDE_THRESHOLD) * (amplitudePercentage * 2)));
        } else {
            amplitudeThreshold = Math.round(Recorder.DEFAULT_AMPLITUDE_THRESHOLD + ((Recorder.MAX_AMPLITUDE_THRESHOLD - Recorder.DEFAULT_AMPLITUDE_THRESHOLD) * ((amplitudePercentage - 0.5F) * 2)));
        }
    }

    public String getName() {
        if (name.length() == 0) {
            final SharedPreferences sharedPreferences = this.getSharedPreferences("default", Context.MODE_PRIVATE);
            name = sharedPreferences.getString("name", "user");
        }
        return name;
    }

    public void setName(String savedName) {
        name = savedName;
        final SharedPreferences sharedPreferences = this.getSharedPreferences("default", Context.MODE_PRIVATE);
        SharedPreferences.Editor editor = sharedPreferences.edit();
        editor.putString("name", savedName);
        editor.apply();
    }



    public void getMyID(final MyIDListener responseListener) {
        responseListener.onSuccess(Settings.Secure.getString(this.getContentResolver(), Settings.Secure.ANDROID_ID));
    }

    public abstract static class MyIDListener {
        public abstract void onSuccess(String id);

        public void onFailure(int[] reasons, long value) {
        }
    }

    public abstract static class ResponseListener {
        public void onSuccess() {

        }

        public void onFailure(int[] reasons, long value) {
        }
    }

    public boolean isFirstStart() {
        final SharedPreferences sharedPreferences = this.getSharedPreferences("default", Context.MODE_PRIVATE);
        return sharedPreferences.getBoolean("firstStart", true);
    }

    public void setFirstStart(boolean firstStart) {
        final SharedPreferences sharedPreferences = this.getSharedPreferences("default", Context.MODE_PRIVATE);
        SharedPreferences.Editor editor = sharedPreferences.edit();
        editor.putBoolean("firstStart", firstStart);
        editor.apply();
    }


    private void createNotificationChannel(){
        String channelID = "service_background_notification";
        String channelName = getResources().getString(R.string.notification_channel_name);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel notificationChannel = new NotificationChannel(channelID, channelName, NotificationManager.IMPORTANCE_LOW);
            NotificationManager notificationManager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            notificationManager.createNotificationChannel(notificationChannel);
        }
    }

    /**
     * Returns the total RAM size of the device in MB
     */
    public long getTotalRamSize(){
        ActivityManager actManager = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
        ActivityManager.MemoryInfo memInfo = new ActivityManager.MemoryInfo();
        actManager.getMemoryInfo(memInfo);
        long totalMemory = memInfo.totalMem / 1000000L;
        android.util.Log.i("memory", "Total memory: " + totalMemory);
        return totalMemory;
    }

    /**
     * Returns the available RAM size of the device in MB
     */
    public long getAvailableRamSize(){
        ActivityManager actManager = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
        ActivityManager.MemoryInfo memInfo = new ActivityManager.MemoryInfo();
        actManager.getMemoryInfo(memInfo);
        long totalMemory = memInfo.availMem;
        android.util.Log.i("memory", "Total memory: " + totalMemory);
        return totalMemory / 1000000L;
    }

    /**
     * Returns the available internal memory space in MB
     */
    public long getAvailableInternalMemorySize() {
        File internalFilesDir = this.getFilesDir();
        if(internalFilesDir != null) {
            long freeMBInternal = new File(internalFilesDir.getAbsoluteFile().toString()).getFreeSpace() / 1000000L;
            return freeMBInternal;
        }
        return -1;
    }

    /**
     * Returns the available external memory space in MB
     */
    public long getAvailableExternalMemorySize() {
        File externalFilesDir = this.getExternalFilesDir(null);
        if(externalFilesDir != null) {
            long freeMBExternal = new File(externalFilesDir.getAbsoluteFile().toString()).getFreeSpace() / 1000000L;
            return freeMBExternal;
        }
        return -1;
    }



    public boolean isNetworkOnWifi() {
        WifiManager wifi_m = (WifiManager) getSystemService(Context.WIFI_SERVICE);
        if (wifi_m.isWifiEnabled()) { // if wifi is on
            WifiInfo wifi_i = wifi_m.getConnectionInfo();
            if (wifi_i.getNetworkId() == -1) {
                return false; // Not connected to any wifi device
            }
            return true; // Connected to some wifi device
        } else {
            return false; // user turned off wifi
        }
    }
}


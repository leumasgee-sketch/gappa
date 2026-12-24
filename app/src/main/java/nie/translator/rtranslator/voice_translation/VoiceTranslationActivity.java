/*
 * Copyright 2016 Luca Martino.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package nie.translator.rtranslator.voice_translation;

import android.content.Intent;
import android.os.Bundle;
import android.view.View;

import androidx.coordinatorlayout.widget.CoordinatorLayout;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.fragment.app.FragmentTransaction;

import java.util.ArrayList;
import java.util.List;

import nie.translator.rtranslator.GeneralActivity;
import nie.translator.rtranslator.Global;
import nie.translator.rtranslator.LoadingActivity;
import nie.translator.rtranslator.R;
import nie.translator.rtranslator.tools.CustomLocale;
import nie.translator.rtranslator.tools.CustomServiceConnection;
import nie.translator.rtranslator.tools.services_communication.ServiceCommunicatorListener;
import nie.translator.rtranslator.voice_translation._walkie_talkie_mode._walkie_talkie.WalkieTalkieFragment;
import nie.translator.rtranslator.voice_translation._walkie_talkie_mode._walkie_talkie.WalkieTalkieService;


/**
 * mr15: the app has one screen, the trimmed Walkie Talkie (Marathi and English). Conversation mode,
 * Bluetooth pairing and the text translation screen were removed.
 */
public class VoiceTranslationActivity extends GeneralActivity {
    /** mr61: a family code copied from WhatsApp is offered once (review item 8). */
    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) nie.translator.rtranslator.cloud.ClipboardCode.offer(this, null);
    }

    private Global global;
    private CoordinatorLayout fragmentContainer;
    private final ArrayList<CustomServiceConnection> walkieTalkieServiceConnections = new ArrayList<>();
    private int connectionId = 1;
    private boolean redirected = false;


    @Override
    protected void onDestroy() {
        if (isFinishing() && !redirected) nie.translator.rtranslator.family.Practice.set(false);   // mr93: practice ends with the app
        super.onDestroy();
    }

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        global = (Global) getApplication();
        // mr15: if Android (or the idle release) closed the app, the models are gone; load them again first
        // mr92: not when the models aren't installed yet ("Open the app now" during setup): there is nothing to load,
        // and LoadingActivity sends those phones here, so the two activities bounced back and forth and the app closed.
        if ((global.getSpeechRecognizer() == null || global.getTranslator() == null)
                && nie.translator.rtranslator.tools.ModelStore.problems(this).isEmpty()) {
            redirected = true;
            Intent intent = new Intent(this, LoadingActivity.class);
            intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            startActivity(intent);
            finish();
            return;
        }
        // mr111: bottom bar (Chats · Translate · History) under the translator
        setContentView(nie.translator.rtranslator.tools.NavBar.wrap(this, getLayoutInflater().inflate(R.layout.activity_main, null), nie.translator.rtranslator.tools.NavBar.TRANSLATE));
        if (!nie.translator.rtranslator.family.SetupActivity.needed(this)) nie.translator.rtranslator.family.NotifPermission.askOnce(this);   // mr66

        // Remove fragments restored by Android (e.g. after a permission change); a fresh one is added in onStart
        FragmentManager fragmentManager = getSupportFragmentManager();
        if (fragmentManager.getBackStackEntryCount() > 0) {
            fragmentManager.popBackStack(null, FragmentManager.POP_BACK_STACK_INCLUSIVE);
        }
        List<Fragment> fragmentList = fragmentManager.getFragments();
        for (Fragment fragment : fragmentList) {
            if (fragment != null) {
                fragmentManager.beginTransaction().remove(fragment).commitNow();
            }
        }

        View decorView = getWindow().getDecorView();
        decorView.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        fragmentContainer = findViewById(R.id.fragment_container);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (redirected) return;
        afterSkippedDownload();
        nie.translator.rtranslator.family.ModelDownload.listen(downloadDone);
        nie.translator.rtranslator.tools.PlayUpdate.resumed(this);   // mr131
    }

    @Override
    protected void onPause() {
        super.onPause();
        nie.translator.rtranslator.family.ModelDownload.unlisten(downloadDone);
        nie.translator.rtranslator.tools.PlayUpdate.paused(this);
    }

    /** mr106: the translator finished downloading while this screen is open: load it now. */
    private final nie.translator.rtranslator.family.ModelDownload.Listener downloadDone = st -> {
        if (st.phase == nie.translator.rtranslator.family.ModelDownload.Phase.DONE)
            runOnUiThread(() -> { if (!redirected && !isFinishing()) afterSkippedDownload(); });
    };

    /**
     * mr106 ("Skip for now" on the download step): the app runs without the translator for a while. Once the
     * models are in, load them (through the loading screen); until then keep the download going.
     */
    private void afterSkippedDownload() {
        Global g = (Global) getApplication();
        boolean missing = !nie.translator.rtranslator.tools.ModelStore.problems(this).isEmpty();
        if (!missing && (g.getSpeechRecognizer() == null || g.getTranslator() == null)) {
            redirected = true;
            startActivity(new android.content.Intent(this, nie.translator.rtranslator.LoadingActivity.class)
                    .putExtra(nie.translator.rtranslator.LoadingActivity.EXTRA_STAY_ON_TRANSLATOR, true)
                    .setFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK | android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK));
            finish();
            return;
        }
        if (missing && androidx.preference.PreferenceManager.getDefaultSharedPreferences(this).getBoolean(nie.translator.rtranslator.family.SetupActivity.PREF_LATER, false)
                && !nie.translator.rtranslator.family.ModelDownload.running() && nie.translator.rtranslator.family.ModelDownload.available()
                && nie.translator.rtranslator.family.ModelDownload.state().phase != nie.translator.rtranslator.family.ModelDownload.Phase.FAILED) {
            try {
                nie.translator.rtranslator.family.ModelDownload.start(this, false);   // waits for Wi-Fi by itself
            } catch (Exception ignored) {   // a foreground service can't always start; the next visit tries again
            }
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (redirected) return;
        if (getSupportFragmentManager().findFragmentById(R.id.fragment_container) == null) {
            WalkieTalkieFragment walkieTalkieFragment = new WalkieTalkieFragment();
            Bundle bundle = new Bundle();
            bundle.putBoolean("firstStart", true);
            walkieTalkieFragment.setArguments(bundle);
            FragmentTransaction transaction = getSupportFragmentManager().beginTransaction();
            transaction.replace(R.id.fragment_container, walkieTalkieFragment);
            transaction.commit();
        }
    }

    @Override
    public void onBackPressed() {
        // mr15: Back leaves the app in the background. mr111: on a phone in Gappa Chat it goes to Chats first.
        nie.translator.rtranslator.tools.NavBar.back(this, nie.translator.rtranslator.tools.NavBar.TRANSLATE);
    }


    // services management

    public void startWalkieTalkieService(final Global.ResponseListener responseListener) {
        final Intent intent = new Intent(this, WalkieTalkieService.class);
        global.getFirstLanguage(false, new Global.GetLocaleListener() {
            @Override
            public void onSuccess(CustomLocale first) {
                intent.putExtra("firstLanguage", first);
                global.getSecondLanguage(false, new Global.GetLocaleListener() {
                    @Override
                    public void onSuccess(CustomLocale second) {
                        intent.putExtra("secondLanguage", second);
                        startService(intent);
                        responseListener.onSuccess();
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

    public synchronized void connectToWalkieTalkieService(final VoiceTranslationService.VoiceTranslationServiceCallback callback, final ServiceCommunicatorListener responseListener) {
        startWalkieTalkieService(new Global.ResponseListener() {
            @Override
            public void onSuccess() {
                CustomServiceConnection walkieTalkieServiceConnection = new CustomServiceConnection(new WalkieTalkieService.WalkieTalkieServiceCommunicator(connectionId));
                connectionId++;
                walkieTalkieServiceConnection.addCallbacks(callback, responseListener);
                walkieTalkieServiceConnections.add(walkieTalkieServiceConnection);
                bindService(new Intent(VoiceTranslationActivity.this, WalkieTalkieService.class), walkieTalkieServiceConnection, BIND_ABOVE_CLIENT);
            }

            @Override
            public void onFailure(int[] reasons, long value) {
                responseListener.onFailure(reasons, value);
            }
        });
    }

    public void disconnectFromWalkieTalkieService(WalkieTalkieService.WalkieTalkieServiceCommunicator walkieTalkieServiceCommunicator) {
        int index = -1;
        for (int i = 0; i < walkieTalkieServiceConnections.size(); i++) {
            if (walkieTalkieServiceConnections.get(i).getServiceCommunicator().equals(walkieTalkieServiceCommunicator)) {
                index = i;
                break;
            }
        }
        if (index != -1) {
            CustomServiceConnection serviceConnection = walkieTalkieServiceConnections.remove(index);
            unbindService(serviceConnection);
            serviceConnection.onServiceDisconnected();
        }
    }

    public void stopWalkieTalkieService() {
        stopService(new Intent(this, WalkieTalkieService.class));
    }

    public CoordinatorLayout getFragmentContainer() {
        return fragmentContainer;
    }
}

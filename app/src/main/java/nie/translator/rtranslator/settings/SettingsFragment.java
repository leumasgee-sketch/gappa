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

package nie.translator.rtranslator.settings;

import android.content.DialogInterface;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ProgressBar;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceGroupAdapter;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import nie.translator.rtranslator.Global;
import nie.translator.rtranslator.R;
import nie.translator.rtranslator.tools.ErrorCodes;


public class SettingsFragment extends PreferenceFragmentCompat {
    public static final String DEFAULT_NAME = "user";
    //self callbacks
    public static final int ON_INTERNET_LACK = 0;
    //internet Lack types
    public static final int DOWNLOAD_LANGUAGES = 0;
    public static final int ON_MISSING_GOOGLE_TTS = 2;
    //variables
    private int downloads = 0;
    private boolean isDownloading = false;
    //objects
    private ProgressBar progressBar;
    private Global global;
    private SettingsActivity activity;

    private ShowOriginalTranscriptionMsgPreference showOriginalTranscriptionMsgPreference;

    private Handler selfHandler = new Handler(new Handler.Callback() {
        @Override
        public boolean handleMessage(Message message) {
            final Bundle data = message.getData();
            removeDownload();
            switch (data.getInt("type")) {
                case ON_INTERNET_LACK: {
                    //creation of the dialog.
                    AlertDialog.Builder builder = new AlertDialog.Builder(activity);
                    builder.setCancelable(false);

                    builder.setMessage(R.string.error_internet_lack_loading_languages);
                    builder.setPositiveButton(android.R.string.ok, null);
                    AlertDialog dialog = builder.create();
                    dialog.setCanceledOnTouchOutside(false);
                    dialog.show();
                    break;
                }
                case ON_MISSING_GOOGLE_TTS:
                    activity.showMissingGoogleTTSDialog(null);
                    break;

            }
            return true;
        }
    });


    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // Load the preferences from an XML resource
        addPreferencesFromResource(R.xml.preferences);
    }

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        // Inflate the layout for this fragment
        return inflater.inflate(R.layout.fragment_settings, container, false);
    }

    public void onViewCreated(@NonNull View view, Bundle savedInstanceState) {
        PreferenceGroupAdapter adapter = (PreferenceGroupAdapter) super.onCreateAdapter(super.getPreferenceScreen());
        RecyclerView recyclerView = view.findViewById(R.id.preference_recyclerview);
        recyclerView.setAdapter(adapter);
        recyclerView.setLayoutManager(new LinearLayoutManager(requireActivity()));


        // to scroll the scrollview up
        /*recyclerView.setFocusable(false);
        image.requestFocus();*/
    }

    /** Both languages: the person may not read the one Gappa is in now. */
    private void askLanguage(final String lang) {
        if (nie.translator.rtranslator.chat.CallSession.onCall()) {
            android.widget.Toast.makeText(activity, nie.translator.rtranslator.family.MyLanguage.pick(activity, "Finish the call first, then change the language.",
                    "आधी कॉल संपवा, मग भाषा बदला."), android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        boolean mr = nie.translator.rtranslator.family.MyLanguage.MARATHI.equals(lang);
        new androidx.appcompat.app.AlertDialog.Builder(activity)
                .setTitle(mr ? "Gappa मराठीत करायचे?\nChange Gappa to Marathi?" : "Change Gappa to English?\nGappa इंग्रजीत करायचे?")
                .setMessage("Gappa will close and open again.\n\nGappa बंद होऊन पुन्हा उघडेल.")
                .setPositiveButton("OK · ठीक आहे", (d, w) -> {
                    if (nie.translator.rtranslator.chat.CallSession.onCall()) return;   // a call came in meanwhile
                    nie.translator.rtranslator.family.MyLanguage.setNow(activity, lang);
                    nie.translator.rtranslator.chat.ChatActivity.keepDrafts(activity);
                    new nie.translator.rtranslator.tools.Diagnostics.Row("language").note("changed to " + lang + ": restarting").logNow();
                    nie.translator.rtranslator.tools.RestartActivity.restart(activity);
                })
                .setNegativeButton("Cancel · रद्द करा", null)
                .show();
    }

    @Override
    public void onActivityCreated(Bundle savedInstanceState) {
        super.onActivityCreated(savedInstanceState);
        activity = (SettingsActivity) requireActivity();
        global = (Global) activity.getApplication();
        progressBar = activity.findViewById(R.id.progressBarSettings);

        // family version: My language (Marathi / English). mr126: Gappa restarts, so every screen, notice and speech
        // model follows (only the Settings screen used to be redrawn; the chat list under it kept the old language)
        androidx.preference.ListPreference myLanguage = findPreference(nie.translator.rtranslator.family.MyLanguage.PREF);
        if (myLanguage != null) myLanguage.setOnPreferenceChangeListener((pref, value) -> {
            if (!String.valueOf(value).equals(nie.translator.rtranslator.family.MyLanguage.get(activity))) askLanguage(String.valueOf(value));
            return false;   // saved by askLanguage, only once they said yes
        });
        // mr112: text size (on top of Android's font size) redraws the screen at once
        androidx.preference.ListPreference textSize = findPreference(nie.translator.rtranslator.tools.Ui.PREF_TEXT);
        if (textSize != null) textSize.setOnPreferenceChangeListener((pref, value) -> {
            nie.translator.rtranslator.tools.Ui.setTextSize(activity, String.valueOf(value));
            activity.getWindow().getDecorView().post(activity::recreate);
            return true;
        });
        // 12-20 Stay connected (calls builds). mr118 (review S3): Automatic / Always on / Off, says when it turned itself on
        androidx.preference.SwitchPreference offlineSw = findPreference("offlineOnly");
        if (nie.translator.rtranslator.BuildConfig.CALLS && offlineSw != null && offlineSw.getParent() != null) {
            final android.content.Context ctx = activity;
            androidx.preference.ListPreference stay = new androidx.preference.ListPreference(ctx);
            stay.setKey(nie.translator.rtranslator.chat.StayConnected.PREF_MODE);
            stay.setPersistent(false);   // StayConnected.setMode saves it (and migrates the build-17 switch)
            stay.setIconSpaceReserved(false);
            stay.setTitle(nie.translator.rtranslator.family.MyLanguage.pick(ctx, "Stay connected", "जोडलेले राहा"));
            stay.setDialogTitle(stay.getTitle());
            stay.setEntries(new CharSequence[]{
                    nie.translator.rtranslator.family.MyLanguage.pick(ctx, "Automatic (only if notifications fail)", "आपोआप (सूचना न आल्यासच)"),
                    nie.translator.rtranslator.family.MyLanguage.pick(ctx, "Always on", "नेहमी चालू"),
                    nie.translator.rtranslator.family.MyLanguage.pick(ctx, "Off", "बंद")});
            stay.setEntryValues(new CharSequence[]{"auto", "on", "off"});
            stay.setValue(nie.translator.rtranslator.chat.StayConnected.mode(ctx));
            stay.setSummaryProvider(pref -> {
                String m = nie.translator.rtranslator.chat.StayConnected.mode(ctx);
                boolean auto = nie.translator.rtranslator.chat.StayConnected.auto(ctx);
                if ("on".equals(m)) return nie.translator.rtranslator.family.MyLanguage.pick(ctx, "Always on: Gappa keeps its own connection open. Uses more battery.", "नेहमी चालू: गप्पा स्वतःचे कनेक्शन चालू ठेवते. बॅटरी जास्त वापरते.");
                if ("off".equals(m)) return nie.translator.rtranslator.family.MyLanguage.pick(ctx, "Off: calls and messages may arrive late if Google's notifications fail on this phone.", "बंद: या फोनवर Google च्या सूचना न आल्यास कॉल आणि संदेश उशिरा येऊ शकतात.");
                return auto
                        ? nie.translator.rtranslator.family.MyLanguage.pick(ctx, "Automatic, on now: Google's notifications don't reach this phone. Uses more battery.", "आपोआप, आता चालू: या फोनवर Google च्या सूचना पोहोचत नाहीत. बॅटरी जास्त वापरते.")
                        : nie.translator.rtranslator.family.MyLanguage.pick(ctx, "Automatic: turns on by itself only if Google's notifications stop reaching this phone.", "आपोआप: या फोनवर Google च्या सूचना पोहोचणे थांबल्यासच आपोआप चालू होते.");
            });
            stay.setOnPreferenceChangeListener((pref, value) -> {
                nie.translator.rtranslator.chat.StayConnected.setMode(ctx, String.valueOf(value));
                ((androidx.preference.ListPreference) pref).setValue(String.valueOf(value));
                return false;   // value set above; summary refreshes
            });
            offlineSw.getParent().addPreference(stay);
        }
        if (nie.translator.rtranslator.BuildConfig.CALLS && offlineSw != null && offlineSw.getParent() != null) callSettings(activity, offlineSw.getParent());
        if (nie.translator.rtranslator.BuildConfig.CALLS && textSize != null && textSize.getParent() != null) accessibilitySettings(activity, textSize);
        // mr112: one plain switch instead of the route list. On = "offline", off = "auto" (Claude, offline as fallback)
        androidx.preference.SwitchPreference offlineOnly = findPreference("offlineOnly");
        if (offlineOnly != null) {
            final android.content.SharedPreferences sp = androidx.preference.PreferenceManager.getDefaultSharedPreferences(activity);
            offlineOnly.setChecked("offline".equals(sp.getString(nie.translator.rtranslator.cloud.Router.PREF_ROUTE, "auto")));
            offlineOnly.setOnPreferenceChangeListener((pref, value) -> {
                sp.edit().putString(nie.translator.rtranslator.cloud.Router.PREF_ROUTE, Boolean.TRUE.equals(value) ? "offline" : "auto").apply();
                androidx.preference.ListPreference route = findPreference(nie.translator.rtranslator.cloud.Router.PREF_ROUTE);
                if (route != null) route.setValue(Boolean.TRUE.equals(value) ? "offline" : "auto");
                // mr113 (review M4): lines waiting for a later Claude check go the moment offline-only is switched on
                if (Boolean.TRUE.equals(value)) nie.translator.rtranslator.cloud.Recheck.clear(activity);
                return true;
            });
            // the advanced list (everything / longer messages only / always / offline) and this switch are one setting
            androidx.preference.ListPreference routeList = findPreference(nie.translator.rtranslator.cloud.Router.PREF_ROUTE);
            if (routeList != null) routeList.setOnPreferenceChangeListener((pref, value) -> {
                offlineOnly.setChecked("offline".equals(String.valueOf(value)));
                if ("offline".equals(String.valueOf(value))) nie.translator.rtranslator.cloud.Recheck.clear(activity);
                return true;
            });
        }
        androidx.preference.Preference runSetup = findPreference("runSetupAgain");
        if (runSetup != null) runSetup.setOnPreferenceClickListener(p -> {
            // mr113 (the owner): the wizard from its first screen; finishing it marks setup done again
            androidx.preference.PreferenceManager.getDefaultSharedPreferences(activity).edit()
                    .putInt(nie.translator.rtranslator.family.SetupActivity.PREF_WIZARD, 0)
                    .putString(nie.translator.rtranslator.family.SetupActivity.PREF_STEP, "LANGUAGE").apply();
            new nie.translator.rtranslator.tools.Diagnostics.Row("setup").note("run again from Settings").log();
            startActivity(new Intent(activity, nie.translator.rtranslator.family.SetupActivity.class));
            return true;
        });
        androidx.preference.Preference modelDownload = findPreference("modelDownload");
        if (modelDownload != null) modelDownload.setOnPreferenceClickListener(p -> {
            startActivity(new Intent(activity, nie.translator.rtranslator.family.SetupActivity.class).putExtra(nie.translator.rtranslator.family.SetupActivity.EXTRA_DOWNLOAD_ONLY, true));
            return true;
        });
        // mr55: updates come by themselves on Wi-Fi; this only asks for a check now
        androidx.preference.Preference updateNow = findPreference("modelUpdateNow");
        if (updateNow != null) {
            updateNow.setSummaryProvider(p -> {
                String st = nie.translator.rtranslator.family.PackUpdates.statusLine(activity);
                return nie.translator.rtranslator.family.MyLanguage.pick(getContext(), "Models: ", "मॉडेल: ") + nie.translator.rtranslator.family.PackUpdates.currentId(activity)
                        + (!nie.translator.rtranslator.family.ModelDownload.updatesAvailable()
                            ? nie.translator.rtranslator.family.MyLanguage.pick(getContext(), ". Newer models come with a newer release, or import a pack in Model files.", ". नवीन मॉडेल नवीन आवृत्तीसोबत येतात, किंवा Model files मध्ये पॅक इम्पोर्ट करा.")
                            : st.isEmpty() ? nie.translator.rtranslator.family.MyLanguage.pick(getContext(), ". Updates download by themselves on Wi-Fi.", ". अपडेट Wi-Fi वर आपोआप डाउनलोड होतात.") : ". " + st);
            });
            updateNow.setOnPreferenceClickListener(p -> {
                nie.translator.rtranslator.family.PackUpdates.runNow(activity);
                if (nie.translator.rtranslator.family.ModelDownload.updatesAvailable()) android.widget.Toast.makeText(activity, nie.translator.rtranslator.family.MyLanguage.pick(getContext(), "Will check on Wi-Fi", "Wi-Fi वर तपासले जाईल"), android.widget.Toast.LENGTH_SHORT).show();
                return true;
            });
        }

        // mr61: app updates come by themselves on Wi-Fi; this installs a waiting one or checks now
        androidx.preference.Preference appUpdate = findPreference("appUpdateNow");
        if (appUpdate != null && nie.translator.rtranslator.BuildConfig.PLAY) {
            // mr65: the Play build is updated by Google Play only. mr92: the row stays, showing just the version
            // (owner 12-14: there was no easy place to see it)
            appUpdate.setTitle(nie.translator.rtranslator.family.MyLanguage.pick(activity, "Version", "आवृत्ती"));
            // mr131 (owner 12-26): a tap opens Gappa in Google Play, where "Update" shows when there is one
            appUpdate.setSummary(nie.translator.rtranslator.BuildConfig.VERSION_NAME + ". "
                    + nie.translator.rtranslator.family.MyLanguage.pick(activity, "Tap to check for an update in Google Play.", "Google Play मध्ये अपडेट तपासण्यासाठी दाबा."));
            appUpdate.setOnPreferenceClickListener(p -> nie.translator.rtranslator.tools.PlayUpdate.openStore(activity));
            appUpdate = null;
        }
        if (appUpdate != null) {
            appUpdate.setSummaryProvider(p -> {
                String st = nie.translator.rtranslator.tools.AppUpdate.statusLine(activity);
                return nie.translator.rtranslator.BuildConfig.VERSION_NAME + (st.isEmpty() ? "" : ". " + st);
            });
            appUpdate.setOnPreferenceClickListener(p -> {
                if (!nie.translator.rtranslator.tools.AppUpdate.installReady(activity)) {
                    nie.translator.rtranslator.tools.AppUpdate.checkNow(activity);
                    android.widget.Toast.makeText(activity, nie.translator.rtranslator.family.MyLanguage.str(activity, nie.translator.rtranslator.R.string.update_checking), android.widget.Toast.LENGTH_SHORT).show();
                }
                return true;
            });
        }

        // change microphone sensibility initialization
        // mr43 (restored in mr46: mr44 cut it with the Gemini block by mistake): Claude API key, kept only in encrypted storage (ClaudeKey), never shown back in full
        final androidx.preference.EditTextPreference claudeKey = findPreference("claudeKeyEntry");
        // public 1.0.1: without a group relay there are no family codes, so the rows say what they are here
        if (!nie.translator.rtranslator.family.Group.hasRelay(activity)) {
            boolean mr = nie.translator.rtranslator.family.MyLanguage.isMarathi(activity);
            if (claudeKey != null) {
                claudeKey.setTitle(mr ? "Claude API की" : "Claude API key");
                claudeKey.setDialogMessage(mr ? "platform.claude.com (API keys) वरची की पेस्ट करा. ती या फोनवर एनक्रिप्ट करून ठेवली जाते आणि फक्त Anthropic कडे जाते. काढण्यासाठी clear लिहा."
                        : "Paste the key from platform.claude.com (API keys). It is stored encrypted on this phone and goes only to Anthropic. Type clear to remove it.");
            }
            androidx.preference.EditTextPreference relayRow = findPreference("claudeRelayUrl");
            if (relayRow != null) {
                relayRow.setTitle(mr ? "गट relay पत्ता (ऐच्छिक)" : "Group relay address (optional)");
                relayRow.setDialogMessage(mr ? "फक्त तुम्ही स्वतःचा relay चालवत असाल तर (relay/README.md). relay नसेल तर रिकामे ठेवा."
                        : "Only if you run your own relay (see relay/README.md in the project). Leave empty for no relay.");
            }
            androidx.preference.Preference logsRow = findPreference("sendLogs");
            if (logsRow != null) {
                logsRow.setTitle(mr ? "लॉग शेअर करा" : "Share logs");
                logsRow.setSummary(mr ? "या फोनच्या लॉगची zip बनवते आणि शेअर मेनू उघडते. आपोआप काहीही अपलोड होत नाही."
                        : "Makes a zip of this phone's logs and opens the share menu. Nothing is uploaded by itself.");
            }
        }
        if (claudeKey != null) {
            claudeKey.setOnBindEditTextListener(editText -> {
                editText.setText("");
                editText.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
            });
            claudeKey.setSummaryProvider(p -> nie.translator.rtranslator.cloud.ClaudeKey.hint(activity));
            claudeKey.setOnPreferenceChangeListener((p, v) -> {
                String k = v == null ? "" : v.toString().trim();
                if (k.isEmpty()) return false;
                nie.translator.rtranslator.cloud.ClaudeKey.set(activity, k);
                claudeKey.setSummaryProvider(null);
                claudeKey.setSummaryProvider(q -> nie.translator.rtranslator.cloud.ClaudeKey.hint(activity));
                return false;   // never stored in the normal settings file
            });
        }
        // mr51: family relay address (only used with a family code)
        androidx.preference.EditTextPreference relay = findPreference(nie.translator.rtranslator.cloud.ClaudeTranslator.PREF_RELAY);
        if (relay != null) relay.setSummaryProvider(p -> {
            String u = nie.translator.rtranslator.cloud.ClaudeTranslator.relayUrl(activity);
            return u.isEmpty() ? nie.translator.rtranslator.family.MyLanguage.pick(getContext(), "Not set (only needed for family codes)", "सेट नाही (फक्त कुटुंब कोडसाठी लागते)") : u;
        });
        androidx.preference.EditTextPreference claudeRules = findPreference("claudeRules");
        if (claudeRules != null) {
            claudeRules.setOnBindEditTextListener(editText -> {
                editText.setSingleLine(false);
                editText.setMinLines(4);
                editText.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE | android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
            });
            claudeRules.setSummaryProvider(p -> {
                String r = ((androidx.preference.EditTextPreference) p).getText();
                r = r == null ? "" : r.trim();
                return r.isEmpty() ? nie.translator.rtranslator.family.MyLanguage.pick(getContext(), "None yet", "अजून नाही") : r.split("\n").length + nie.translator.rtranslator.family.MyLanguage.pick(getContext(), " rule(s): ", " नियम: ") + (r.length() > 80 ? r.substring(0, 80) + "…" : r);
            });
        }
        for (String numeric : new String[]{"claudeRouteWords", "claudeRouteWordsMr", "claudeRouteRoundTrip"}) {
            androidx.preference.EditTextPreference np = findPreference(numeric);
            if (np != null) np.setOnBindEditTextListener(editText -> editText.setInputType(android.text.InputType.TYPE_CLASS_NUMBER));
        }
        // mr29: Send logs; the token is never shown back in full
        // mr31: switching on WhatsApp translations opens Android's notification access page when needed
        androidx.preference.SwitchPreference notifyOn = findPreference(nie.translator.rtranslator.notify.WhatsAppNotificationService.PREF_ON);
        if (notifyOn != null) notifyOn.setOnPreferenceChangeListener((pref, value) -> {
            if (Boolean.TRUE.equals(value) && !nie.translator.rtranslator.notify.WhatsAppNotificationService.hasAccess(activity)) askNotificationAccess();
            return true;
        });
        androidx.preference.Preference notifyAccess = findPreference("notifyAccess");
        if (notifyAccess != null) notifyAccess.setOnPreferenceClickListener(p -> {
            askNotificationAccess();
            return true;
        });
        // mr57: privacy choices go through Privacy.set (history off deletes it; daily upload follows the logs switch)
        for (String key : new String[]{nie.translator.rtranslator.family.Privacy.PREF_LOGS, nie.translator.rtranslator.family.Privacy.PREF_TRAINING, nie.translator.rtranslator.family.Privacy.PREF_CHAT_TRAINING, nie.translator.rtranslator.family.Privacy.PREF_HISTORY, nie.translator.rtranslator.family.VoiceShare.PREF}) {
            androidx.preference.Preference pr = findPreference(key);
            // mr114 (review C2): run BEFORE the switch saves itself. Posted, the value was already saved, so Privacy.set
            // saw training as on already and skipped the "only from now on" cut-off
            if (pr != null) pr.setOnPreferenceChangeListener((pp, v) -> {
                nie.translator.rtranslator.family.Privacy.set(activity, pp.getKey(), Boolean.TRUE.equals(v));
                return true;
            });
        }
        // mr58: ask the owner for Claude access (code arrives by itself) or paste your own key
        androidx.preference.Preference access = findPreference("claudeAccessRequest");
        if (access != null) {
            access.setSummaryProvider(pp -> {
                String st = nie.translator.rtranslator.family.AccessRequest.status(activity);
                return "pending".equals(st) ? getString(R.string.access_pending) : "denied".equals(st) ? getString(R.string.access_denied) : "";
            });
            access.setOnPreferenceClickListener(pp -> {
                nie.translator.rtranslator.family.AccessRequest.showDialog(activity, () -> activity.recreate());
                return true;
            });
        }
        // mr119 (owner 12-20): first in Settings
        if (getPreferenceScreen() != null) {
            androidx.preference.Preference report = new androidx.preference.Preference(activity);
            report.setKey("reportProblem");
            report.setOrder(-1000);
            report.setIconSpaceReserved(false);
            report.setTitle(nie.translator.rtranslator.family.MyLanguage.pick(activity, "Report a problem", "समस्या कळवा"));
            report.setSummary(nie.translator.rtranslator.family.MyLanguage.pick(activity, "Something not working? Tell Gappa Help in a few words.", "काही चालत नाही? गप्पा मदतला थोडक्यात सांगा."));
            report.setOnPreferenceClickListener(p -> {
                nie.translator.rtranslator.chat.ReportProblem.open(activity, null);
                return true;
            });
            getPreferenceScreen().addPreference(report);
            // mr131 (owner 12-26): the app owner can change these settings for a day, if this person asks
            androidx.preference.Preference help = new androidx.preference.Preference(activity);
            help.setKey("setupHelp");
            help.setOrder(-999);
            help.setIconSpaceReserved(false);
            help.setTitle(nie.translator.rtranslator.family.MyLanguage.pick(activity, "Ask for setup help", "सेटअपसाठी मदत मागा"));
            help.setOnPreferenceClickListener(p -> {
                startActivity(new Intent(activity, nie.translator.rtranslator.chat.SetupHelpActivity.class));
                return true;
            });
            getPreferenceScreen().addPreference(help);
        }
        androidx.preference.Preference sendLogs = findPreference("sendLogs");
        if (sendLogs != null) sendLogs.setOnPreferenceClickListener(p -> {
            nie.translator.rtranslator.tools.LogSender.sendFrom(activity);
            return true;
        });
        final androidx.preference.EditTextPreference logsToken = findPreference(nie.translator.rtranslator.tools.LogSender.PREF_TOKEN);
        if (logsToken != null) {
            logsToken.setOnBindEditTextListener(editText -> {
                editText.setText("");
                editText.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
            });
            logsToken.setSummaryProvider(p -> {
                String k = ((androidx.preference.EditTextPreference) p).getText();
                k = k == null ? "" : k.trim();
                if (k.isEmpty() && nie.translator.rtranslator.cloud.ClaudeTranslator.isFamilyCode(nie.translator.rtranslator.cloud.ClaudeKey.get(activity)))
                    return nie.translator.rtranslator.family.MyLanguage.pick(getContext(), "Not needed: logs go through the family relay with your family code", "गरज नाही: लॉग तुमच्या कुटुंब कोडने कुटुंबाच्या रिलेमधून जातात");   // mr55
                return k.isEmpty() ? nie.translator.rtranslator.family.MyLanguage.pick(getContext(), "Not set: logs go to the share sheet", "सेट नाही: लॉग शेअर करून पाठवले जातात") : nie.translator.rtranslator.family.MyLanguage.pick(getContext(), "Set (ends in ", "सेट आहे (शेवटी ") + (k.length() > 4 ? k.substring(k.length() - 4) : k) + ")";
            });
            logsToken.setOnPreferenceChangeListener((p, v) -> {
                String k = v == null ? "" : v.toString().trim();
                if (k.isEmpty()) return false;
                logsToken.setText(k.equalsIgnoreCase("clear") ? "" : k);
                return false;
            });
        }
        // mr24: model files live outside the APK; this shows their state and adds a model pack
        modelFilesPreference = findPreference("modelFiles");
        if (modelFilesPreference != null) {
            refreshModelSummary();
            modelFilesPreference.setOnPreferenceClickListener(p -> {
                showModelDialog();
                return true;
            });
        }
        SeekBarPreference micSensibilityPreference = (SeekBarPreference) findPreference("micSensibilitySetting");
        micSensibilityPreference.initialize(activity, SeekBarPreference.MIC_SENSIBILITY_MODE);

        showOriginalTranscriptionMsgPreference = (ShowOriginalTranscriptionMsgPreference) findPreference("ShowOriginalTranscriptionMsgPreference");
        showOriginalTranscriptionMsgPreference.setFragment(this);


        // link tts settings initialization
        Preference ttsPreference = findPreference("tts");
        ttsPreference.setOnPreferenceClickListener(new Preference.OnPreferenceClickListener() {
            @Override
            public boolean onPreferenceClick(Preference preference) {
                Intent intent = new Intent();
                intent.setAction("com.android.settings.TTS_SETTINGS");
                intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                activity.startActivity(intent);
                return true;
            }
        });

        // change microphone sensibility initialization
        SeekBarPreference speechTimeoutPreference = (SeekBarPreference) findPreference("SpeechTimeoutSetting");
        speechTimeoutPreference.initialize(activity, SeekBarPreference.SPEECH_TIMEOUT_MODE);

        // change microphone sensibility initialization
        SeekBarPreference prevVoiceDurationPreference = (SeekBarPreference) findPreference("PrevVoiceDurationSetting");
        prevVoiceDurationPreference.initialize(activity, SeekBarPreference.PREV_VOICE_DURATION_MODE);

        // mr111: everyday settings only, unless "Show advanced settings" is on
        androidx.preference.SwitchPreference showAdvanced = findPreference(PREF_SHOW_ADVANCED);
        if (showAdvanced != null) showAdvanced.setOnPreferenceChangeListener((p, v) -> {
            if (!Boolean.TRUE.equals(v)) {
                applyAdvanced(false);
                return true;
            }
            // mr122: a warning first, so these aren't changed by accident
            new android.app.AlertDialog.Builder(activity)
                    .setMessage(nie.translator.rtranslator.family.MyLanguage.pick(activity,
                            "These settings can stop translations, captions or messages from working. Only change them if you know what they do, or your group admin asked you to.",
                            "या सेटिंग्जमुळे भाषांतर, कॅप्शन किंवा संदेश बंद पडू शकतात. ते काय करतात हे माहीत असेल, किंवा तुमच्या गट ॲडमिनने सांगितले असेल, तरच बदला."))
                    .setPositiveButton(nie.translator.rtranslator.family.MyLanguage.pick(activity, "Show them", "दाखवा"), (d, w) -> {
                        showAdvanced.setChecked(true);
                        applyAdvanced(true);
                    })
                    .setNegativeButton(android.R.string.cancel, null).show();
            return false;
        });
        applyAdvanced(showAdvanced != null && showAdvanced.isChecked());
    }

    public static final String PREF_SHOW_ADVANCED = "showAdvanced";
    /**
     * mr111 (owner 12-18): hidden unless "Show advanced settings" is on. Hidden settings keep
     * their values. Privacy switches never hide (anyone who said yes must be able to say no), nor does "Check speech
     * before translating" (owner keeps it on).
     */
    static final String[] ADVANCED = {
            "modelFiles", "runSetupAgain",
            "claudeMode", "claudeKeyEntry", "claudeRelayUrl", "claudeModel", "claudeRoute", "claudeRouteWordsMr", "claudeRouteWords",
            "claudeRouteRoundTrip", "claudeRules",
            "politenessLevel", "listenerIsWoman", "showRomanised", "showCulturalNotes", "roundTripCheck", "clipCopiesInDownloads",
            "logsRepo", "logsGithubToken",
            "saveTranscript", "ShowOriginalTranscriptionMsgPreference", "SpeechTimeoutSetting", "PrevVoiceDurationSetting",
            // mr122 (owner 12-21)
            "offlineOnly", "micSensibilitySetting", "checkBeforeTranslating", "tts", "callWaitLonger",
            nie.translator.rtranslator.chat.StayConnected.PREF_MODE, "modelDownload", "modelUpdateNow", "speakerIsWoman"};

    private int helpSeen = -1;

    private void applyAdvanced(boolean show) {
        for (String k : ADVANCED) {
            Preference p = findPreference(k);
            if (p != null) p.setVisible(show);
        }
        // public 1.0.1: without a group relay, rows that only work through one are hidden (NoRelay)
        final android.content.Context ctx = getContext();
        if (ctx != null) {
            final android.content.SharedPreferences sp = androidx.preference.PreferenceManager.getDefaultSharedPreferences(ctx);
            for (String k : nie.translator.rtranslator.family.NoRelay.settingsToHide(nie.translator.rtranslator.family.Group.hasRelay(ctx), key -> sp.getBoolean(key, false))) {
                Preference p = findPreference(k);
                if (p != null) p.setVisible(false);
            }
        }
        androidx.preference.PreferenceScreen screen = getPreferenceScreen();
        if (screen == null) return;
        for (int i = 0; i < screen.getPreferenceCount(); i++) {   // a section with nothing left in it goes too
            Preference g = screen.getPreference(i);
            if (!(g instanceof androidx.preference.PreferenceGroup)) continue;
            androidx.preference.PreferenceGroup group = (androidx.preference.PreferenceGroup) g;
            boolean any = false;
            for (int j = 0; j < group.getPreferenceCount(); j++) any |= group.getPreference(j).isVisible();
            group.setVisible(any);
        }
    }

    /** mr31/mr40: explains and opens Android's notification access page. */
    private void askNotificationAccess() {
        final android.app.Activity activity = getActivity();
        if (activity == null) return;
                new android.app.AlertDialog.Builder(activity)
                .setTitle(R.string.notify_access_title)
                .setMessage(R.string.notify_access_message)
                .setPositiveButton(R.string.notify_access_open, (d, w) -> {
                    try {
                        startActivity(new android.content.Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
                    } catch (Exception e) {
                        android.widget.Toast.makeText(activity, nie.translator.rtranslator.family.MyLanguage.pick(getContext(), "Open Settings > Apps > Special app access > Notification access", "Settings > Apps > Special app access > Notification access उघडा"), android.widget.Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton(R.string.notify_access_decline, null)   // mr67
                .setNeutralButton(R.string.notify_access_app_info, (d, w) -> {
                    try {
                        startActivity(new android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                android.net.Uri.parse("package:" + activity.getPackageName())));
                    } catch (Exception ignored) {
                    }
                })
                .setNegativeButton(nie.translator.rtranslator.family.MyLanguage.pick(getContext(), "Cancel", "रद्द करा"), null)
                .show();
                }

    @Override
    public void onResume() {
        super.onResume();
        // mr131: settings changed from the admin page (or undone) since this list was drawn
        int made = nie.translator.rtranslator.chat.SetupHelp.changesMade();
        if (helpSeen >= 0 && helpSeen != made && getActivity() != null) getActivity().getWindow().getDecorView().post(getActivity()::recreate);
        helpSeen = made;
        androidx.preference.Preference help = findPreference("setupHelp");
        if (help != null && getActivity() != null) help.setSummary(nie.translator.rtranslator.chat.SetupHelp.active(getActivity())
                ? nie.translator.rtranslator.family.MyLanguage.pick(getActivity(), "On now. Tap to see what changed, or to stop.", "आता चालू आहे. काय बदलले ते पाहण्यासाठी किंवा थांबवण्यासाठी दाबा.")
                : nie.translator.rtranslator.family.MyLanguage.pick(getActivity(), "Let someone set up Gappa for you, for 24 hours.", "24 तासांसाठी दुसऱ्या कुणाला गप्पा सेट करू द्या."));
        androidx.preference.Preference access = findPreference("notifyAccess");   // mr40: shows On/Off
        if (access != null && getActivity() != null) {
            access.setSummary(nie.translator.rtranslator.notify.WhatsAppNotificationService.hasAccess(getActivity())
                    ? getString(R.string.notify_access_on)
                    : getString(R.string.notify_access_off));
        }
    }

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
    }

    @Override
    public void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == PICK_MODEL_PACK && resultCode == android.app.Activity.RESULT_OK && data != null && data.getData() != null) {
            importModelPack(data.getData());
        }
    }

    // ------------------------------------------------------------------ mr24: model files

    private static final int PICK_MODEL_PACK = 7724;
    private Preference modelFilesPreference;

    private void refreshModelSummary() {
        if (modelFilesPreference == null || getContext() == null) return;
        java.util.List<String> problems = nie.translator.rtranslator.tools.ModelStore.problems(requireContext());
        modelFilesPreference.setSummary(problems.isEmpty() ? getString(R.string.preference_models_ok)
                : getString(R.string.preference_models_problem, android.text.TextUtils.join(", ", problems)));
    }

    private void showModelDialog() {
        new androidx.appcompat.app.AlertDialog.Builder(requireContext())
                .setTitle(nie.translator.rtranslator.family.MyLanguage.pick(getContext(), "Model files", "मॉडेल फाइल्स"))
                .setMessage(nie.translator.rtranslator.tools.ModelStore.report(requireContext())
                        + nie.translator.rtranslator.family.MyLanguage.pick(getContext(), "\n\nTo add or repair models, download the model pack zip to the phone, then tap \"Add model pack\" and pick it. ", "\n\nमॉडेल जोडायला किंवा दुरुस्त करायला, मॉडेल पॅक zip फोनवर डाउनलोड करा, मग \"मॉडेल पॅक जोडा\" दाबून ती निवडा. ")
                        + nie.translator.rtranslator.family.MyLanguage.pick(getContext(), "Each file is checked before it is used.", "वापरण्याआधी प्रत्येक फाइल तपासली जाते."))
                .setPositiveButton(nie.translator.rtranslator.family.MyLanguage.pick(getContext(), "Add model pack", "मॉडेल पॅक जोडा"), (d, w) -> {
                    Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    i.setType("*/*");
                    startActivityForResult(i, PICK_MODEL_PACK);
                })
                .setNegativeButton(nie.translator.rtranslator.family.MyLanguage.pick(getContext(), "Close", "बंद करा"), null)
                .show();
    }

    private void importModelPack(final android.net.Uri uri) {
        final android.content.Context app = requireContext().getApplicationContext();
        final android.widget.TextView text = new android.widget.TextView(requireContext());
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        text.setPadding(pad, pad, pad, pad);
        text.setText(nie.translator.rtranslator.family.MyLanguage.pick(getContext(), "Starting…", "सुरू होत आहे…"));
        final androidx.appcompat.app.AlertDialog busy = new androidx.appcompat.app.AlertDialog.Builder(requireContext())
                .setTitle(nie.translator.rtranslator.family.MyLanguage.pick(getContext(), "Adding model pack", "मॉडेल पॅक जोडत आहे"))
                .setView(text)
                .setCancelable(false)
                .show();
        final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
        new Thread(() -> {
            String result;
            try {
                result = nie.translator.rtranslator.tools.ModelStore.importPack(app, uri, msg -> main.post(() -> text.setText(msg)));
            } catch (Throwable t) {
                android.util.Log.e("ModelStore", "import failed", t);
                String m = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
                result = "✗ The pack could not be added: " + m + "\n\nNothing was changed.";
                new nie.translator.rtranslator.tools.Diagnostics.Row("model_import").note("failed: " + m).log();
            }
            final String shown = result;
            final boolean restart = shown.contains("open it again");
            main.post(() -> {
                busy.dismiss();
                if (!isAdded()) return;
                refreshModelSummary();
                androidx.appcompat.app.AlertDialog.Builder b = new androidx.appcompat.app.AlertDialog.Builder(requireContext())
                        .setTitle(nie.translator.rtranslator.family.MyLanguage.pick(getContext(), "Model files", "मॉडेल फाइल्स"))
                        .setMessage(shown);
                if (restart) {
                    b.setPositiveButton(nie.translator.rtranslator.family.MyLanguage.pick(getContext(), "Close app now", "आत्ता ॲप बंद करा"), (d, w) -> {
                        requireActivity().finishAffinity();
                        android.os.Process.killProcess(android.os.Process.myPid());
                    });
                    b.setNegativeButton(nie.translator.rtranslator.family.MyLanguage.pick(getContext(), "Later", "नंतर"), null);
                } else {
                    b.setPositiveButton("OK", null);
                }
                b.show();
            });
        }).start();
    }

    public boolean isDownloading() {
        return isDownloading;
    }

    public void addDownload() {
        if (downloads == 0) {
            isDownloading = true;
            progressBar.setVisibility(View.VISIBLE);
        }
        downloads++;
    }

    public void removeDownload() {
        if (downloads > 0) {
            if (downloads == 1) {
                progressBar.setVisibility(View.GONE);
                isDownloading = false;
            }
            downloads--;
        }
    }

    private void notifyInternetLack(int action, String data) {
        Messenger selfMessenger = new Messenger(selfHandler);
        Message message = Message.obtain();
        Bundle bundle = new Bundle();
        bundle.putInt("type", ON_INTERNET_LACK);
        bundle.putInt("action", action);
        bundle.putString("newPassword", data);
        message.setData(bundle);
        try {
            selfMessenger.send(message);
        } catch (RemoteException e) {
            e.printStackTrace();
        }
    }

    private void notifyMissingGoogleTTSDialog() {
        Messenger selfMessenger = new Messenger(selfHandler);
        Message message = Message.obtain();
        Bundle bundle = new Bundle();
        bundle.putInt("command", ON_MISSING_GOOGLE_TTS);
        message.setData(bundle);
        try {
            selfMessenger.send(message);
        } catch (RemoteException e) {
            e.printStackTrace();
        }
    }


    public void onFailure(int[] reasons, long value, int action, @Nullable String data) {
        for (int aReason : reasons) {
            switch (aReason) {
                case ErrorCodes.SAFETY_NET_EXCEPTION:
                case ErrorCodes.MISSED_CONNECTION:
                    notifyInternetLack(action, data);
                    break;
                case ErrorCodes.MISSING_GOOGLE_TTS:
                    notifyMissingGoogleTTSDialog();
                default:
                    activity.onError(aReason, value);
                    break;
            }
        }
    }

    /**
     * mr121 (call settings were only reachable during a call): the call
     * settings that belong to this phone also live in Settings, in their own "Calls" group right after Translation.
     * Same saved values as the call's ⋯ menu, so changing either changes both (a running call picks them up from the
     * next call). mr122 (owner 12-20): reading their words aloud was taken out of calls; mr131
     * brings it back in the Accessibility group below.
     */
    private void callSettings(android.content.Context ctx, androidx.preference.PreferenceGroup after) {
        androidx.preference.PreferenceCategory calls = groupAfter(ctx, after, nie.translator.rtranslator.family.MyLanguage.pick(ctx, "Calls", "कॉल"));
        if (calls == null) return;

        androidx.preference.SwitchPreference wait = new androidx.preference.SwitchPreference(ctx);
        wait.setKey("callWaitLonger");
        wait.setDefaultValue(false);
        wait.setIconSpaceReserved(false);
        wait.setTitle(nie.translator.rtranslator.family.MyLanguage.pick(ctx, "Wait longer before sending", "पाठवण्याआधी जास्त थांबा"));
        wait.setSummary(nie.translator.rtranslator.family.MyLanguage.pick(ctx, "For slow speakers: fewer sentences cut in half", "हळू बोलणाऱ्यांसाठी: कमी वाक्ये अर्धवट कापली जातात"));
        calls.addPreference(wait);

        if (nie.translator.rtranslator.chat.CallRing.fullScreenBlocked(ctx)) {
            androidx.preference.Preference ring = new androidx.preference.Preference(ctx);
            ring.setIconSpaceReserved(false);
            ring.setTitle(nie.translator.rtranslator.family.MyLanguage.pick(ctx, "Allow full-screen ring", "पूर्ण स्क्रीन रिंग चालू करा"));
            ring.setSummary(nie.translator.rtranslator.family.MyLanguage.pick(ctx, "Calls fill the lock screen (Android turns this off after updates)",
                    "कॉल लॉक स्क्रीनवर पूर्ण दिसतो (अपडेटनंतर Android हे बंद करतो)"));
            ring.setOnPreferenceClickListener(pr -> {
                if (getActivity() != null) nie.translator.rtranslator.chat.CallRing.openFullScreenSetting(getActivity());
                return true;
            });
            calls.addPreference(ring);
        }
    }

    /** A new group on the Settings screen, right after another one. */
    private androidx.preference.PreferenceCategory groupAfter(android.content.Context ctx, androidx.preference.PreferenceGroup after, String title) {
        androidx.preference.PreferenceScreen screen = getPreferenceScreen();
        if (screen == null) return null;
        int at = after.getOrder();
        for (int i = 0; i < screen.getPreferenceCount(); i++) {   // make room
            androidx.preference.Preference p = screen.getPreference(i);
            if (p.getOrder() > at) p.setOrder(p.getOrder() + 1);
        }
        androidx.preference.PreferenceCategory g = new androidx.preference.PreferenceCategory(ctx);
        g.setTitle(title);
        g.setIconSpaceReserved(false);
        g.setOrder(at + 1);
        screen.addPreference(g);
        return g;
    }

    /**
     * mr131 (owner 12-26): the Accessibility group, right after My language: Text size (moved here) and what the call's
     * ⋯ › Accessibility has. Same saved values; a running call picks them up from the next call.
     */
    private void accessibilitySettings(android.content.Context ctx, androidx.preference.Preference textSize) {
        androidx.preference.PreferenceGroup language = textSize.getParent();
        androidx.preference.PreferenceCategory g = groupAfter(ctx, language, nie.translator.rtranslator.family.MyLanguage.pick(ctx, "Accessibility", "सुलभता"));
        if (g == null) return;
        language.removePreference(textSize);
        textSize.setOrder(0);
        g.addPreference(textSize);

        androidx.preference.ListPreference words = new androidx.preference.ListPreference(ctx);
        words.setKey(nie.translator.rtranslator.chat.CallActivity.PREF_WORDS);
        words.setEntryValues(nie.translator.rtranslator.chat.CallActivity.WORD_SIZES);
        words.setEntries(new String[]{nie.translator.rtranslator.family.MyLanguage.pick(ctx, "Large", "मोठी"), nie.translator.rtranslator.family.MyLanguage.pick(ctx, "Larger", "आणखी मोठी"), nie.translator.rtranslator.family.MyLanguage.pick(ctx, "Largest", "सर्वात मोठी")});
        words.setDefaultValue(nie.translator.rtranslator.chat.CallActivity.WORD_SIZES[0]);
        words.setTitle(nie.translator.rtranslator.family.MyLanguage.pick(ctx, "Calls: size of the words", "कॉल: अक्षरांचा आकार"));
        words.setDialogTitle(words.getTitle());
        words.setSummaryProvider(androidx.preference.ListPreference.SimpleSummaryProvider.getInstance());
        words.setIconSpaceReserved(false);
        words.setOrder(1);
        g.addPreference(words);

        androidx.preference.SwitchPreference read = new androidx.preference.SwitchPreference(ctx);
        read.setKey(nie.translator.rtranslator.chat.CallSession.PREF_READ);
        read.setDefaultValue(false);
        read.setIconSpaceReserved(false);
        read.setOrder(2);
        read.setTitle(nie.translator.rtranslator.family.MyLanguage.pick(ctx, "Calls: read their words aloud", "कॉल: त्यांचे शब्द वाचून दाखवा"));
        read.setSummary(nie.translator.rtranslator.family.MyLanguage.pick(ctx, "After they stop talking. Hold the big microphone to talk; let go and they don't hear you.",
                "ते बोलायचे थांबल्यावर. बोलण्यासाठी मोठा माइक दाबून ठेवा; सोडल्यावर त्यांना ऐकू येत नाही."));
        g.addPreference(read);

        androidx.preference.Preference voice = new androidx.preference.Preference(ctx);
        voice.setIconSpaceReserved(false);
        voice.setOrder(3);
        voice.setTitle(nie.translator.rtranslator.family.MyLanguage.pick(ctx, "Get the voice", "आवाज मिळवा"));
        voice.setSummary(nie.translator.rtranslator.family.MyLanguage.pick(ctx, "If nothing is read, or to pick another voice", "वाचले जात नसल्यास, किंवा दुसरा आवाज निवडण्यासाठी"));
        voice.setOnPreferenceClickListener(p -> {
            if (getActivity() != null) nie.translator.rtranslator.chat.CallActivity.getVoice(getActivity());
            return true;
        });
        g.addPreference(voice);
        read.setOnPreferenceChangeListener((p, on) -> {   // say so now, not in the middle of a call
            if (Boolean.TRUE.equals(on)) nie.translator.rtranslator.chat.CallVoice.check(ctx, nie.translator.rtranslator.family.MyLanguage.isMarathi(ctx), r -> {
                if (r != nie.translator.rtranslator.chat.CallVoice.READY && isAdded()) voice.setSummary(nie.translator.rtranslator.family.MyLanguage.pick(ctx,
                        "This phone has no English voice yet. Tap here to download it.", "या फोनवर अजून मराठी आवाज नाही. डाउनलोड करण्यासाठी इथे टॅप करा."));
            });
            return true;
        });
    }
}

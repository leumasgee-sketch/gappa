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

import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.AdapterView;
import android.widget.ImageButton;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.Toast;
import android.widget.Toolbar;

import androidx.annotation.CallSuper;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.AppCompatImageButton;
import androidx.constraintlayout.widget.ConstraintLayout;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.LinearSmoothScroller;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import nie.translator.rtranslator.Global;
import nie.translator.rtranslator.R;
import nie.translator.rtranslator.settings.SettingsActivity;
import nie.translator.rtranslator.tools.CustomLocale;
import nie.translator.rtranslator.tools.ErrorCodes;
import nie.translator.rtranslator.tools.Tools;
import nie.translator.rtranslator.tools.gui.AnimatedTextView;
import nie.translator.rtranslator.tools.gui.ButtonMic;
import nie.translator.rtranslator.tools.gui.ButtonSound;
import nie.translator.rtranslator.tools.gui.DeactivableButton;
import nie.translator.rtranslator.tools.gui.messages.GuiMessage;
import nie.translator.rtranslator.tools.gui.messages.MessagesAdapter;
import nie.translator.rtranslator.tools.services_communication.ServiceCommunicator;
import nie.translator.rtranslator.tools.services_communication.ServiceCommunicatorListener;
import nie.translator.rtranslator.voice_translation.VoiceTranslationFragment;
import nie.translator.rtranslator.voice_translation.VoiceTranslationService;


public class WalkieTalkieFragment extends VoiceTranslationFragment {
    public static final int INITIALIZE = 0;
    public static final long LONG_PRESS_THRESHOLD_MS = 700;
    private boolean isMicAutomatic = false;   // mr19: always manual (language buttons)
    private ConstraintLayout container;
    protected ButtonMic microphone;
    private ButtonMic leftMicrophone;
    private ButtonMic rightMicrophone;
    private AnimatedTextView leftMicLanguage;
    private AnimatedTextView rightMicLanguage;
    private ConstraintLayout constraintLayout;
    private AppCompatImageButton exitButton;
    private android.widget.EditText typedText;   // mr19: typed text input
    private AppCompatImageButton sendTextButton;
    private android.widget.Button questionButton;   // mr19: Auto / Question / Statement
    private android.widget.Button moreButton;       // mr19: quick phrases, face-to-face
    private String questionMode = nie.translator.rtranslator.culture.Annotator.QUESTION_AUTO;
    private String draftOf;          // mr19: recognised text being checked before translating
    private String draftLanguage;
    private FaceToFace faceToFace;   // mr19
    private long lastFinalMessageId = Long.MIN_VALUE;
    private AppCompatImageButton settingsButton;
    private ButtonSound sound;
    private long lastPressedLeftMic = -1;
    private long lastPressedRightMic = -1;
    //connection
    protected WalkieTalkieService.WalkieTalkieServiceCommunicator walkieTalkieServiceCommunicator;
    protected VoiceTranslationService.VoiceTranslationServiceCallback walkieTalkieServiceCallback;

    private Handler mHandler = new Handler();
    // mr112: the new look of this screen (the old round mic buttons stay in the layout, invisible, as the state machine)
    private android.widget.TextView micPillLeft, micPillRight, practiceChip, hideChip;
    private android.widget.LinearLayout hideBar;
    private long listeningSince;
    private boolean wasListening, soundWasOnBeforeHide;
    private final Handler lookHandler = new Handler(android.os.Looper.getMainLooper());
    private final Runnable lookTick = new Runnable() {
        @Override
        public void run() {
            paintMics();
            lookHandler.postDelayed(this, 300);
        }
    };
    private boolean connected = false;   // mr15: bound to the service

    public WalkieTalkieFragment() {
        // Required empty public constructor
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        walkieTalkieServiceCommunicator = new WalkieTalkieService.WalkieTalkieServiceCommunicator(0);
        walkieTalkieServiceCallback = new WalkieTalkieServiceCallback();
        walkieTalkieServiceCommunicator.addDraftListener(draftListener);
    }

    /** mr48: kept in a field so it can be added to the communicator the activity hands back on connect
     *  (the one made in onCreate is replaced there, so the draft never reached the text box). */
    private final WalkieTalkieService.WalkieTalkieServiceCommunicator.DraftListener draftListener = (text, language) -> {
            // mr19: "check before translating": the recognised words go into the text box first
            new nie.translator.rtranslator.tools.Diagnostics.Row("mic_draft_shown").chars(text == null ? 0 : text.length())
                    .note(typedText == null ? "no text box (screen not ready)" : "in text box").log();   // mr48
            if (typedText == null) return;
            draftOf = text;
            draftLanguage = language;
            typedText.setText(nie.translator.rtranslator.tools.Unsure.mark(text));
            typedText.setSelection(typedText.getText().length());
            typedText.setHint(R.string.draft_hint);
            typedText.requestFocus();
            nie.translator.rtranslator.tools.Hint.toast(getContext(), "draft_check", R.string.draft_check, Toast.LENGTH_LONG);   // mr86: first 3 times
    };

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        // Inflate the layout for this fragment
        return inflater.inflate(R.layout.fragment_walkie_talkie, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        // mr25: copied text (e.g. a WhatsApp message) is translated as soon as the app has focus
        view.getViewTreeObserver().addOnWindowFocusChangeListener(hasFocus -> {
            if (hasFocus) checkClipboard();
        });
        constraintLayout = view.findViewById(R.id.container);
        container = view.findViewById(R.id.walkie_talkie_main_container);
        typedText = view.findViewById(R.id.typedText);
        nie.translator.rtranslator.tools.Unsure.clearOnEdit(typedText);   // mr123
        sendTextButton = view.findViewById(R.id.sendTextButton);
        questionButton = view.findViewById(R.id.questionButton);
        moreButton = view.findViewById(R.id.moreButton);
        exitButton = view.findViewById(R.id.exitButton);
        sound = view.findViewById(R.id.soundButton);
        microphone = view.findViewById(R.id.buttonMic);
        microphone.initialize(this, view.findViewById(R.id.leftLine), view.findViewById(R.id.centerLine), view.findViewById(R.id.rightLine));
        leftMicrophone = view.findViewById(R.id.buttonMicLeft);
        leftMicrophone.initialize(null, view.findViewById(R.id.leftLineL), view.findViewById(R.id.centerLineL), view.findViewById(R.id.rightLineL));
        rightMicrophone = view.findViewById(R.id.buttonMicRight);
        rightMicrophone.initialize(null, view.findViewById(R.id.leftLineR), view.findViewById(R.id.centerLineR), view.findViewById(R.id.rightLineR));
        leftMicLanguage = view.findViewById(R.id.textButton1);
        rightMicLanguage = view.findViewById(R.id.textButton2);
        settingsButton = view.findViewById(R.id.settingsButton);
        description.setText(landingText());
        // mr15: the languages are fixed
        leftMicLanguage.setText("मराठी", false);
        rightMicLanguage.setText(nie.translator.rtranslator.family.MyLanguage.pick(getContext(), "English", "इंग्रजी"), false);
        deactivateInputs(DeactivableButton.DEACTIVATED);
        buildNewLook(view);
        //container.setVisibility(View.INVISIBLE);  //we make the UI invisible until the restore of the attributes from the service (to avoid instant changes of the UI).
    }

    @Override
    public void onResume() {
        super.onResume();
        if (description != null) description.setText(landingText());   // mr44: settings may have changed
        lookHandler.removeCallbacks(lookTick);
        lookHandler.post(lookTick);
        paintChips();
        keyboardDown();
    }

    /**
     * mr113 (owner request):
     * the text box gave up focus to nothing, so coming back to this singleTask screen brought the keyboard back.
     * Park focus on the screen itself; the keyboard comes up only when the box is tapped (or a mic draft lands).
     */
    private void keyboardDown() {
        View root = getView();
        if (root == null || typedText == null || draftOf != null) return;
        root.setFocusableInTouchMode(true);
        typedText.clearFocus();
        root.requestFocus();
        android.view.inputmethod.InputMethodManager imm = (android.view.inputmethod.InputMethodManager) requireContext().getSystemService(android.content.Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(typedText.getWindowToken(), 0);
    }

    @Override
    public void onPause() {
        super.onPause();
        lookHandler.removeCallbacks(lookTick);
    }

    // ------------------------------------------------------------------ mr112: the redesigned Translate screen

    private String pick(String en, String mr) {
        return nie.translator.rtranslator.family.MyLanguage.pick(getContext(), en, mr);
    }

    private android.widget.TextView chip(android.widget.LinearLayout row, int icon, String label, View.OnClickListener click) {
        android.content.Context c = row.getContext();
        android.widget.TextView t = nie.translator.rtranslator.tools.Ui.outline(c, label, nie.translator.rtranslator.tools.Ui.INK);
        t.setTypeface(android.graphics.Typeface.DEFAULT);
        t.setPadding(nie.translator.rtranslator.tools.Ui.dp(c, 14), nie.translator.rtranslator.tools.Ui.dp(c, 8), nie.translator.rtranslator.tools.Ui.dp(c, 16), nie.translator.rtranslator.tools.Ui.dp(c, 8));
        t.setTag(icon);
        t.setOnClickListener(click);
        android.widget.LinearLayout.LayoutParams lp = nie.translator.rtranslator.tools.Ui.wrap();
        lp.rightMargin = nie.translator.rtranslator.tools.Ui.dp(c, 8);
        row.addView(t, lp);
        chipLook(t, false);
        return t;
    }

    private void chipLook(android.widget.TextView t, boolean on) {
        android.content.Context c = t.getContext();
        int fg = on ? nie.translator.rtranslator.tools.Ui.WHITE : nie.translator.rtranslator.tools.Ui.INK;
        t.setTextColor(fg);
        t.setBackground(on ? nie.translator.rtranslator.tools.Ui.round(c, nie.translator.rtranslator.tools.Ui.TEAL_DARK, 24)
                : nie.translator.rtranslator.tools.Ui.round(c, nie.translator.rtranslator.tools.Ui.WHITE, 24, nie.translator.rtranslator.tools.Ui.LINE));
        t.setSelected(on);
        int icon = (Integer) t.getTag();
        if (icon == 0) return;   // no icon (Practice: a tick read as "on")
        android.graphics.drawable.Drawable d = c.getDrawable(icon).mutate();
        d.setTint(on ? nie.translator.rtranslator.tools.Ui.WHITE : nie.translator.rtranslator.tools.Ui.TEAL);
        int size = nie.translator.rtranslator.tools.Ui.dp(c, 20);
        d.setBounds(0, 0, size, size);
        t.setCompoundDrawables(d, null, null, null);
        t.setCompoundDrawablePadding(nie.translator.rtranslator.tools.Ui.dp(c, 6));
    }

    private android.widget.TextView micPill(android.widget.LinearLayout row, boolean left) {
        android.content.Context c = row.getContext();
        android.widget.TextView t = new android.widget.TextView(c);
        t.setTextSize(20);
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        t.setGravity(android.view.Gravity.CENTER_VERTICAL);
        t.setMinHeight(nie.translator.rtranslator.tools.Ui.dp(c, 72));
        t.setPadding(nie.translator.rtranslator.tools.Ui.dp(c, 16), nie.translator.rtranslator.tools.Ui.dp(c, 10), nie.translator.rtranslator.tools.Ui.dp(c, 12), nie.translator.rtranslator.tools.Ui.dp(c, 10));
        t.setCompoundDrawablePadding(nie.translator.rtranslator.tools.Ui.dp(c, 10));
        // mr122 (large text split a word over two lines): one line, the text shrinks to fit instead of breaking a word
        t.setMaxLines(1);
        androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(t, 12, 20, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        t.setClickable(true);
        t.setFocusable(true);
        t.setOnClickListener(v -> micTap(left));
        android.widget.LinearLayout.LayoutParams lp = new android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        if (!left) lp.leftMargin = nie.translator.rtranslator.tools.Ui.dp(c, 12);
        row.addView(t, lp);
        return t;
    }

    private void buildNewLook(View view) {
        android.widget.LinearLayout chips = view.findViewById(R.id.chipsRow);
        // mr113 (owner 12-19): Quick phrases chip removed; Face to face, Hide, Practice fit on screen
        chip(chips, R.drawable.ic_g_people, getString(R.string.face_to_face), v -> openFaceToFace());
        // Hide before Practice so it is on screen without scrolling; the labels stay the same (the dark fill shows "on")
        hideChip = chip(chips, R.drawable.ic_g_hide, pick("Hide", "लपवा"), v -> setHide(!nie.translator.rtranslator.family.Hide.on()));
        practiceChip = chip(chips, 0, pick("Practice", "सराव"), v -> togglePractice());
        if (typedText != null) typedText.setHint(pick("Type here", "इथे लिहा"));   // one line also at the largest text
        android.widget.LinearLayout mics = view.findViewById(R.id.bigMics);
        micPillLeft = micPill(mics, true);     // first language = Marathi (Global, mr15)
        micPillRight = micPill(mics, false);
        hideBar = view.findViewById(R.id.hideBar);
        // mr112: Android 8+ paints a grey "focused" wash over the whole list once it takes focus (seen after Hide)
        if (android.os.Build.VERSION.SDK_INT >= 26 && mRecyclerView != null) mRecyclerView.setDefaultFocusHighlightEnabled(false);
        android.content.Context c = view.getContext();
        hideBar.setBackgroundColor(nie.translator.rtranslator.tools.Ui.TEAL_DARK);
        int p = nie.translator.rtranslator.tools.Ui.dp(c, 12);
        hideBar.setPadding(p, nie.translator.rtranslator.tools.Ui.dp(c, 8), p, nie.translator.rtranslator.tools.Ui.dp(c, 10));
        // compact on purpose: at the largest text sizes the bar took most of the screen and pushed the speak
        // buttons under the bottom bar (test phone test), so its text grows only up to 1.3x
        // mr112 (second test phone test): at large text the three-line bar left only a strip for the translation itself,
        // so from 1.3x up it is one row: a short label and the Clear button. The full wording stays at normal sizes.
        boolean tight = c.getResources().getConfiguration().fontScale > 1.3f;
        android.widget.TextView hideText = nie.translator.rtranslator.tools.Ui.text(c, tight
                ? pick("Hide is on. Nothing is read aloud or kept.", "लपवा चालू. काहीही वाचले किंवा ठेवले जात नाही.")
                : pick("Hide is on. Nothing is read aloud or kept in History. Online translation works as usual.",
                "लपवा चालू आहे. काहीही मोठ्याने वाचले जात नाही आणि इतिहासात ठेवले जात नाही. ऑनलाइन भाषांतर नेहमीप्रमाणे चालते."),
                nie.translator.rtranslator.tools.Ui.SMALL, nie.translator.rtranslator.tools.Ui.WHITE, false);
        nie.translator.rtranslator.tools.Ui.capped(hideText, 15, 1.3f);
        android.widget.TextView clear = nie.translator.rtranslator.tools.Ui.pill(c, pick("Clear now", "आत्ता रिकामे करा"), nie.translator.rtranslator.tools.Ui.MARI, nie.translator.rtranslator.tools.Ui.INK);
        nie.translator.rtranslator.tools.Ui.capped(clear, tight ? 17 : 19, 1.3f);
        clear.setMinHeight(nie.translator.rtranslator.tools.Ui.dp(c, 56));
        clear.setOnClickListener(v -> clearScreen());
        if (tight) {
            hideBar.setOrientation(android.widget.LinearLayout.HORIZONTAL);
            hideBar.setGravity(android.view.Gravity.CENTER_VERTICAL);
            android.widget.LinearLayout.LayoutParams lp = new android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            lp.rightMargin = nie.translator.rtranslator.tools.Ui.dp(c, 10);
            hideBar.addView(hideText, lp);
            clear.setPadding(nie.translator.rtranslator.tools.Ui.dp(c, 14), nie.translator.rtranslator.tools.Ui.dp(c, 8), nie.translator.rtranslator.tools.Ui.dp(c, 14), nie.translator.rtranslator.tools.Ui.dp(c, 8));
            hideBar.addView(clear, nie.translator.rtranslator.tools.Ui.wrap());
        } else {
            hideBar.addView(hideText);
            hideBar.addView(clear, nie.translator.rtranslator.tools.Ui.wide(c, 8));
        }
        paintMics();
        paintChips();
    }

    private void paintChips() {
        if (practiceChip == null) return;
        boolean practice = nie.translator.rtranslator.family.Practice.on(), hide = nie.translator.rtranslator.family.Hide.on();
        chipLook(practiceChip, practice);
        practiceChip.setContentDescription(practice ? pick("Practice, on", "सराव, चालू") : pick("Practice, off", "सराव, बंद"));
        chipLook(hideChip, hide);
        hideChip.setContentDescription(hide ? pick("Hide, on", "लपवा, चालू") : pick("Hide, off", "लपवा, बंद"));
        // mr113 (owner request): no banner; the dark Hide chip is the only sign
        hideBar.setVisibility(View.GONE);
    }

    private void togglePractice() {
        if (getContext() == null) return;
        boolean now = !nie.translator.rtranslator.family.Practice.on();
        nie.translator.rtranslator.family.Practice.set(now);
        Toast.makeText(requireContext(), now
                ? pick("Practice on: offline only, nothing is used for learning. Off when you close the app.", "सराव चालू: फक्त ऑफलाइन, काहीही शिकण्यासाठी वापरले जाणार नाही. ॲप बंद केल्यावर बंद.")
                : pick("Practice off", "सराव बंद"), Toast.LENGTH_LONG).show();
        if (description != null) description.setText(landingText());
        paintChips();
    }

    /**
     * mr112 (F3), Hide: for handing the phone to someone else. The screen is cleared the moment it goes on, nothing
     * is read aloud, each line disappears when the next starts, and nothing from this screen goes to History,
     * training or voice sharing (family/Hide). Translation itself is unchanged.
     */
    private void setHide(boolean on) {
        nie.translator.rtranslator.family.Hide.set(on);
        if (on) {
            clearScreen();
            // mr113: the banner is gone, so the first time only, one short note says what Hide does
            android.content.SharedPreferences hp = androidx.preference.PreferenceManager.getDefaultSharedPreferences(requireContext());
            if (!hp.getBoolean("hideExplained", false)) {
                hp.edit().putBoolean("hideExplained", true).apply();
                Toast.makeText(requireContext(), pick("Hide is on: nothing is spoken or saved. 🗑 clears the screen.",
                        "लपवा चालू: काहीही बोलले किंवा जतन केले जात नाही. 🗑 स्क्रीन रिकामी करते."), Toast.LENGTH_LONG).show();
            }
            soundWasOnBeforeHide = sound != null && !sound.isMute();
            if (soundWasOnBeforeHide && connected) stopSound();
        } else {
            clearScreen();   // what was said under Hide doesn't stay behind either
            if (soundWasOnBeforeHide && connected) startSound();
        }
        if (mAdapter != null) mAdapter.notifyDataSetChanged();
        paintChips();
    }

    /**
     * mr113: the newest card's top at the top of the list, now and again once the layout has settled (the keyboard
     * closing and Claude's longer version both moved it: at the largest text the card opened with its first row hidden).
     */
    private void newestToTop() {
        if (mRecyclerView == null || mAdapter == null) return;
        final Runnable go = () -> {
            if (mRecyclerView == null || mAdapter == null || mAdapter.getItemCount() == 0) return;
            ((LinearLayoutManager) mRecyclerView.getLayoutManager()).scrollToPositionWithOffset(mAdapter.getItemCount() - 1, 0);
        };
        go.run();
        mRecyclerView.post(go);
        mRecyclerView.postDelayed(go, 400);
        // mr114 (self-review): at the largest font the card can still grow after 400 ms (Listen/Slowly arrive with the
        // final version), leaving its buttons half off screen. Once more when it has settled: if the whole card fits,
        // its bottom is brought into view; a card taller than the list keeps its top.
        mRecyclerView.postDelayed(() -> {
            if (mRecyclerView == null || mAdapter == null || mAdapter.getItemCount() == 0) return;
            LinearLayoutManager lm = (LinearLayoutManager) mRecyclerView.getLayoutManager();
            View last = lm.findViewByPosition(mAdapter.getItemCount() - 1);
            if (last == null) {
                go.run();
                return;
            }
            int listH = mRecyclerView.getHeight() - mRecyclerView.getPaddingBottom();
            int overflow = last.getBottom() - listH;
            if (overflow > 0) mRecyclerView.scrollBy(0, Math.min(overflow, Math.max(0, last.getTop())));
        }, 1000);
    }

    /** The bin and "Clear now": an empty Translate screen. History is not touched. */
    private void clearScreen() {
        // mr113 (review H1): under Hide, Clear also throws away whatever is still being heard or translated
        if (nie.translator.rtranslator.family.Hide.on()) nie.translator.rtranslator.family.Hide.bump();
        if (walkieTalkieServiceCommunicator != null && connected) walkieTalkieServiceCommunicator.removeMessage(-1);
        if (mAdapter != null) mAdapter.clear();
        if (typedText != null) typedText.setText("");
        draftOf = null;
        draftLanguage = null;
        if (description != null) description.setVisibility(View.VISIBLE);   // mr113: same empty screen with Hide on
    }

    /** A tap on a big speak button: the same as the old round button (start, or stop when it is the one listening). */
    private void micTap(boolean left) {
        ButtonMic b = left ? leftMicrophone : rightMicrophone, other = left ? rightMicrophone : leftMicrophone;
        if (b.getActivationStatus() != DeactivableButton.ACTIVATED) {
            b.performClick();   // says why (still loading, or the microphone isn't allowed)
            return;
        }
        if (b.getState() != ButtonMic.STATE_NORMAL || walkieTalkieServiceCommunicator == null || !connected) return;
        if (other.isListening()) return;   // one at a time: the other button is dimmed while one listens
        if (isMicAutomatic) switchMicMode(false);
        if (!b.isListening()) {
            if (left) walkieTalkieServiceCommunicator.startRecognizingFirstLanguage();
            else walkieTalkieServiceCommunicator.startRecognizingSecondLanguage();
        } else {
            if (left) walkieTalkieServiceCommunicator.stopRecognizingFirstLanguage();
            else walkieTalkieServiceCommunicator.stopRecognizingSecondLanguage();
        }
    }

    private void paintMic(android.widget.TextView t, boolean marathi, boolean listening, boolean otherListening, boolean ready) {
        android.content.Context c = t.getContext();
        int bg = marathi ? nie.translator.rtranslator.tools.Ui.MARI : nie.translator.rtranslator.tools.Ui.TEAL;
        int fg = marathi ? nie.translator.rtranslator.tools.Ui.INK : nie.translator.rtranslator.tools.Ui.WHITE;
        if (listening) {
            bg = nie.translator.rtranslator.tools.Ui.RED;
            fg = nie.translator.rtranslator.tools.Ui.WHITE;
        }
        t.setBackground(nie.translator.rtranslator.tools.Ui.round(c, bg, 24));
        t.setTextColor(fg);
        t.setAlpha(otherListening || !ready ? 0.45f : 1f);
        String name = marathi ? "मराठी" : "English";
        String clock = nie.translator.rtranslator.tools.Ui.clock(android.os.SystemClock.elapsedRealtime() - listeningSince);
        // F9: a running timer on every recording state
        t.setText(listening ? (marathi ? "थांबा  " : "Stop  ") + clock : name);
        t.setContentDescription(listening ? (marathi ? "थांबा, " : "Stop, ") + clock : (marathi ? "मराठीत बोला" : "Speak English"));
        android.graphics.drawable.Drawable d = c.getDrawable(listening ? R.drawable.ic_g_stop : R.drawable.ic_g_mic).mutate();
        d.setTint(fg);
        int size = nie.translator.rtranslator.tools.Ui.dp(c, 28);
        d.setBounds(0, 0, size, size);
        t.setCompoundDrawables(d, null, null, null);
    }

    /** Mirrors the (invisible) old mic buttons onto the two big ones. Runs a few times a second while the screen shows. */
    private void paintMics() {
        if (micPillLeft == null || leftMicrophone == null) return;
        boolean l = leftMicrophone.isListening(), r = rightMicrophone.isListening();
        if ((l || r) && !wasListening) listeningSince = android.os.SystemClock.elapsedRealtime();
        wasListening = l || r;
        boolean ready = leftMicrophone.getActivationStatus() == DeactivableButton.ACTIVATED;
        // mr114 (review P8): the 300 ms check is cheap; the pills are only redrawn when something shown changes (the
        // state, or the timer's second while listening), not 3 times a second on an idle screen
        long secs = wasListening ? (android.os.SystemClock.elapsedRealtime() - listeningSince) / 1000 : -1;
        String look = l + "," + r + "," + ready + "," + secs + "," + System.identityHashCode(micPillLeft) + "," + nie.translator.rtranslator.family.MyLanguage.isMarathi(micPillLeft.getContext());
        if (look.equals(lastLook)) return;
        lastLook = look;
        paintMic(micPillLeft, true, l, r, ready);
        paintMic(micPillRight, false, r, l, ready);
    }

    private String lastLook = "";

    /** mr44: what the app does right now (the owner: the landing screen should show the current status). */
    private String landingText() {
        android.content.Context c = getContext();
        if (c == null) return getString(R.string.description_walkie_talkie);
        android.content.SharedPreferences p = androidx.preference.PreferenceManager.getDefaultSharedPreferences(c);
        // mr90 (owner 12-13): the app can be opened before the translator is downloaded (waiting for approval)
        String noModels = "";
        if (!nie.translator.rtranslator.tools.ModelStore.problems(c).isEmpty()) {
            nie.translator.rtranslator.family.ModelDownload.State st = nie.translator.rtranslator.family.ModelDownload.state();
            if (nie.translator.rtranslator.family.ModelDownload.running())   // mr106: skipped for now, still downloading
                noModels = getString(R.string.landing_downloading, st.problem != null && !st.problem.isEmpty() ? st.problem
                        : String.format(java.util.Locale.US, "%d%%", (int) (100 * st.done / Math.max(1, st.total)))) + "\n\n";
            else noModels = getString("pending".equals(nie.translator.rtranslator.family.AccessRequest.status(c))
                    ? R.string.setup_waiting_approval : R.string.landing_no_models) + "\n\n";
        }
        String practice = nie.translator.rtranslator.family.Practice.on()   // mr93
                ? nie.translator.rtranslator.family.MyLanguage.pick(c, "Practice is on: offline only, nothing is learned from this session.", "सराव चालू: फक्त ऑफलाइन, या वेळचे काहीही शिकले जात नाही.") + "\n\n" : "";
        return practice + noModels + landingBody(c, p);
    }

    /** mr112: short, in the owner's language, and true to how translation works now (Claude first, offline as the fallback). */
    private String landingBody(android.content.Context c, android.content.SharedPreferences p) {
        StringBuilder b = new StringBuilder();
        b.append(pick("To speak: tap मराठी or English below, speak, then tap the same button again.\nTo type: write in the box and tap the arrow.",
                "बोलण्यासाठी: खालील मराठी किंवा English बटण दाबा, बोला, आणि तेच बटण पुन्हा दाबा.\nलिहिण्यासाठी: बॉक्समध्ये लिहा आणि बाण दाबा."));
        boolean claude = nie.translator.rtranslator.cloud.ClaudeTranslator.enabled(c);
        boolean offlineOnly = "offline".equals(nie.translator.rtranslator.cloud.Router.route(c));
        b.append("\n\n");
        if (claude && nie.translator.rtranslator.cloud.Router.ROUTE_LONG.equals(nie.translator.rtranslator.cloud.Router.route(c)))
            b.append(pick("Longer or harder messages are translated online by Claude; short easy ones on this phone (marked Offline). Change it in Settings, advanced.",
                    "मोठे किंवा कठीण संदेश Claude ऑनलाइन भाषांतरित करतो; छोटे सोपे संदेश या फोनवर (ऑफलाइन खूण). सेटिंग्जच्या प्रगत भागात बदलता येते."));
        else if (claude && !offlineOnly) b.append(pick("Translations are made online by Claude. Without a connection this phone's own translator takes over; those are marked Offline.",
                "भाषांतर ऑनलाइन Claude करतो. नेटवर्क नसेल तेव्हा या फोनचा स्वतःचा अनुवादक काम करतो; त्यावर ऑफलाइन अशी खूण असते."));
        else if (offlineOnly) b.append(pick("\"Translate offline only\" is on in Settings: everything is translated on this phone.",
                "सेटिंग्जमध्ये \"फक्त ऑफलाइन भाषांतर\" चालू आहे: सर्व भाषांतर या फोनवरच होते."));
        else b.append(pick("Translations are made on this phone (offline). Online translation starts once this phone is approved on the family list.",
                    "भाषांतर या फोनवर होते (ऑफलाइन). हा फोन कुटुंबाच्या यादीत मंजूर झाल्यावर ऑनलाइन भाषांतर सुरू होईल."));
        String upd = nie.translator.rtranslator.family.PackUpdates.statusLine(c);   // mr55
        if (!upd.isEmpty()) b.append("\n\n").append(upd);
        b.append("\n\n").append(nie.translator.rtranslator.tools.Diagnostics.appVersion(c));
        return b.toString();
    }

    @Override
    public void onActivityCreated(@Nullable Bundle savedInstanceState) {
        super.onActivityCreated(savedInstanceState);
        final View.OnClickListener deactivatedClickListener = new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                //Toast.makeText(activity, getResources().getString(R.string.error_wait_initialization), Toast.LENGTH_SHORT).show();
            }
        };
        final View.OnClickListener micMissingClickListener = new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Toast.makeText(activity, R.string.error_missing_mic_permissions, Toast.LENGTH_SHORT).show();
            }
        };
        Toolbar toolbar = activity.findViewById(R.id.toolbarWalkieTalkie);
        activity.setActionBar(toolbar);
        // we give the constraint layout the information on the system measures (status bar etc.), which has the fragmentContainer,
        // because they are not passed to it if started with a Transaction and therefore it overlaps the status bar because it fitsSystemWindows does not work
        WindowInsets windowInsets = activity.getFragmentContainer().getRootWindowInsets();
        if (windowInsets != null) {
            constraintLayout.dispatchApplyWindowInsets(windowInsets.replaceSystemWindowInsets(windowInsets.getSystemWindowInsetLeft(),windowInsets.getSystemWindowInsetTop(),windowInsets.getSystemWindowInsetRight(),0));
        }

        // mr112: the top bar is title, bin (clear the screen), speaker, and the same three-dot menu as the other tabs
        View binButton = activity.findViewById(R.id.chatsButton);
        if (binButton != null) binButton.setOnClickListener(v -> {
            // mr113: under Hide the bin clears at once, no question on screen
            if (nie.translator.rtranslator.family.Hide.on()) {
                clearScreen();
                return;
            }
            if (mAdapter == null || mAdapter.getItemCount() == 0) return;
            new androidx.appcompat.app.AlertDialog.Builder(requireContext())
                    .setMessage(pick("Clear everything on this screen? History is not changed.", "या स्क्रीनवरील सर्व काही काढायचे? इतिहास बदलत नाही."))
                    .setPositiveButton(R.string.clear_screen, (d, w) -> clearScreen())
                    .setNegativeButton(android.R.string.cancel, null).show();
        });
        settingsButton.setOnClickListener(v -> showMoreMenu());

        sound.setOnClickListenerForDeactivated(deactivatedClickListener);
        sound.setOnClickListenerForTTSError(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Toast.makeText(global, R.string.error_tts_toast, Toast.LENGTH_SHORT).show();
            }
        });
        sound.setOnClickListenerForActivated(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                if (sound.isMute()) {
                    startSound();
                } else {
                    stopSound();
                }
            }
        });

        microphone.setOnClickListenerForActivated(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                if (microphone.getState() == ButtonMic.STATE_NORMAL) {
                    if(isMicAutomatic) {
                        if (microphone.isMute()) {
                            startMicrophone(true);
                        } else {
                            stopMicrophone(true);
                        }
                    }else{
                        switchMicMode(true);
                    }
                }
            }
        });
        microphone.setOnClickListenerForDeactivatedForMissingMicPermission(micMissingClickListener);
        microphone.setOnClickListenerForDeactivated(deactivatedClickListener);

        // mr19: typed text. Devanagari text is translated Marathi -> English, anything else English -> Marathi.
        sendTextButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sendTypedText();
            }
        });
        // mr113 (owner chose): no Auto / Question / Statement button; Auto under the hood
        questionButton.setVisibility(View.GONE);
        moreButton.setOnClickListener(v -> showMoreMenu());
        typedText.setOnEditorActionListener(new android.widget.TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(android.widget.TextView v, int actionId, android.view.KeyEvent event) {
                if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEND) {
                    sendTypedText();
                    return true;
                }
                return false;
            }
        });

        leftMicrophone.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                switch(event.getAction()) {
                    case MotionEvent.ACTION_DOWN:  // PRESSED
                        if (leftMicrophone.getActivationStatus() == DeactivableButton.ACTIVATED && leftMicrophone.getState() == ButtonMic.STATE_NORMAL) {
                            if(isMicAutomatic) {
                                switchMicMode(false);
                            }
                            if(!leftMicrophone.isListening()){
                                walkieTalkieServiceCommunicator.startRecognizingFirstLanguage();
                                //leftMicrophone.onVoiceStarted();
                            }else{
                                //leftMicrophone.onVoiceEnded();
                                walkieTalkieServiceCommunicator.stopRecognizingFirstLanguage();
                            }
                            lastPressedLeftMic = System.currentTimeMillis();
                        }
                        return true;
                    case MotionEvent.ACTION_UP:  // RELEASED
                        if(leftMicrophone.getActivationStatus() == DeactivableButton.ACTIVATED){
                            if(leftMicrophone.getState() == ButtonMic.STATE_NORMAL && lastPressedLeftMic != -1){
                                if(System.currentTimeMillis() - lastPressedLeftMic <= LONG_PRESS_THRESHOLD_MS){  //short click release

                                }else{   //long click release
                                    if(leftMicrophone.isListening()){
                                        //leftMicrophone.onVoiceEnded();
                                        walkieTalkieServiceCommunicator.stopRecognizingFirstLanguage();
                                    }
                                }
                            }
                        }else{
                            leftMicrophone.performClick();
                        }
                        lastPressedLeftMic = -1;
                        return true;
                }
                return false;
            }
        });
        leftMicrophone.setOnClickListenerForDeactivatedForMissingMicPermission(micMissingClickListener);
        leftMicrophone.setOnClickListenerForDeactivated(deactivatedClickListener);

        rightMicrophone.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                switch(event.getAction()) {
                    case MotionEvent.ACTION_DOWN:  // PRESSED
                        if (rightMicrophone.getActivationStatus() == DeactivableButton.ACTIVATED && rightMicrophone.getState() == ButtonMic.STATE_NORMAL) {
                            if(isMicAutomatic) {
                                switchMicMode(false);
                            }
                            if(!rightMicrophone.isListening()){
                                //rightMicrophone.onVoiceStarted();
                                walkieTalkieServiceCommunicator.startRecognizingSecondLanguage();
                            }else{
                                walkieTalkieServiceCommunicator.stopRecognizingSecondLanguage();
                            }
                            lastPressedRightMic = System.currentTimeMillis();
                        }
                        return true;
                    case MotionEvent.ACTION_UP:  // RELEASED
                        if(rightMicrophone.getActivationStatus() == DeactivableButton.ACTIVATED){
                            if(rightMicrophone.getState() == ButtonMic.STATE_NORMAL && lastPressedRightMic != -1){
                                if(System.currentTimeMillis() - lastPressedRightMic <= LONG_PRESS_THRESHOLD_MS){  //short click release

                                }else{   //long click release
                                    if(rightMicrophone.isListening()){
                                        walkieTalkieServiceCommunicator.stopRecognizingSecondLanguage();
                                    }
                                }
                            }
                        }else{
                            rightMicrophone.performClick();
                        }
                        lastPressedRightMic = -1;
                        return true;
                }
                return false;
            }
        });
        rightMicrophone.setOnClickListenerForDeactivatedForMissingMicPermission(micMissingClickListener);
        rightMicrophone.setOnClickListenerForDeactivated(deactivatedClickListener);

        exitButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Log.d("button", "exitButton pressed");
                activity.onBackPressed();
            }
        });
    }

    @Override
    public void onStart() {
        super.onStart();
        if (getArguments() != null) {
            if (getArguments().getBoolean("firstStart", false)) {
                getArguments().remove("firstStart");
                mHandler.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        connectToService();
                    }
                }, 300);
            } else {
                connectToService();
            }
        } else {
            connectToService();
        }
    }

    @Override
    protected void connectToService() {
        activity.connectToWalkieTalkieService(walkieTalkieServiceCallback, new ServiceCommunicatorListener() {
            @Override
            public void onServiceCommunicator(ServiceCommunicator serviceCommunicator) {
                walkieTalkieServiceCommunicator = (WalkieTalkieService.WalkieTalkieServiceCommunicator) serviceCommunicator;
                walkieTalkieServiceCommunicator.addDraftListener(draftListener);   // mr48
                connected = true;
                restoreAttributesFromService();
                processSharedInbox();   // mr21
                if (clipboardPending) checkClipboard();   // mr25
            }

            @Override
            public void onFailure(int[] reasons, long value) {
                WalkieTalkieFragment.super.onFailureConnectingWithService(reasons, value);
            }
        });
    }

    @Override
    public void restoreAttributesFromService() {
        walkieTalkieServiceCommunicator.getAttributes(new VoiceTranslationService.AttributesListener() {
            @Override
            public void onSuccess(ArrayList<GuiMessage> messages, boolean isMicMute, boolean isAudioMute, boolean isTTSError, final boolean isEditTextOpen, boolean isBluetoothHeadsetConnected, boolean isMicAutomatic, boolean isMicActivated, int listeningMic) {
                // initialization with service values
                //container.setVisibility(View.VISIBLE);
                mAdapter = new MessagesAdapter(messages, global, new MessagesAdapter.Callback() {
                    @Override
                    public void onFirstItemAdded() {
                        description.setVisibility(View.GONE);
                        mRecyclerView.setVisibility(View.VISIBLE);
                    }
                });
                mRecyclerView.setAdapter(mAdapter);
                mAdapter.setCultureListener(cultureListener);   // mr19
                // restore microphone and sound status
                if(isMicAutomatic) {
                    microphone.setMute(isMicMute, false);
                    leftMicrophone.setMute(true, false);
                    rightMicrophone.setMute(true, false);
                    if(isMicActivated) {
                        if (listeningMic == VoiceTranslationService.AUTO_LANGUAGE) {
                            microphone.onVoiceStarted(false);
                        } else {
                            microphone.onVoiceEnded(false);
                        }
                    }else{
                        microphone.onVoiceEnded(false);
                    }
                    leftMicrophone.onVoiceEnded(false);
                    rightMicrophone.onVoiceEnded(false);
                }else{
                    WalkieTalkieFragment.this.isMicAutomatic = false;
                    microphone.setMute(true, false);
                    leftMicrophone.setMute(false, false);
                    rightMicrophone.setMute(false, false);
                    if(isMicActivated) {
                        if (listeningMic == VoiceTranslationService.FIRST_LANGUAGE) {
                            leftMicrophone.onVoiceStarted(false);
                        } else {
                            leftMicrophone.onVoiceEnded(false);
                        }
                        if (listeningMic == VoiceTranslationService.SECOND_LANGUAGE) {
                            rightMicrophone.onVoiceStarted(false);
                        } else {
                            rightMicrophone.onVoiceEnded(false);
                        }
                    }else{
                        leftMicrophone.onVoiceEnded(false);
                        rightMicrophone.onVoiceEnded(false);
                    }
                    microphone.onVoiceEnded(false);
                }

                sound.setMute(isAudioMute);
                if(isTTSError){
                    sound.deactivate(DeactivableButton.DEACTIVATED_FOR_TTS_ERROR);
                }

                if(isMicActivated){
                    if (!microphone.isMute()) {
                        activateInputs(true);
                    } else {
                        activateInputs(false);
                    }
                }else{
                    deactivateInputs(DeactivableButton.DEACTIVATED);
                }
            }
        });
    }


    @Override
    public void startMicrophone(boolean changeAspect) {
        if (changeAspect) {
            microphone.setMute(false);
        }
        walkieTalkieServiceCommunicator.startMic();
    }

    @Override
    public void stopMicrophone(boolean changeAspect) {
        if (changeAspect) {
            microphone.setMute(true);
        }
        walkieTalkieServiceCommunicator.stopMic(changeAspect);
    }

    /** mr19: sends the typed text to the service for translation. */
    private void sendTypedText() {
        if (typedText == null || walkieTalkieServiceCommunicator == null || !connected) {
            return;
        }
        String text = typedText.getText().toString().trim();
        if (text.isEmpty()) {
            return;
        }
        if (draftOf != null && draftLanguage != null) {
            walkieTalkieServiceCommunicator.translateCheckedDraft(text, draftOf, draftLanguage);
        } else {
            walkieTalkieServiceCommunicator.translateText(text);
        }
        draftOf = null;
        draftLanguage = null;
        typedText.setHint(pick("Type here", "इथे लिहा"));   // mr112: one line also at the largest text
        typedText.setText("");
        android.view.inputmethod.InputMethodManager imm = (android.view.inputmethod.InputMethodManager) activity.getSystemService(android.content.Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(typedText.getWindowToken(), 0);
        }
    }

    protected void startSound() {
        sound.setMute(false);
        walkieTalkieServiceCommunicator.startSound();
    }

    protected void stopSound() {
        sound.setMute(true);
        walkieTalkieServiceCommunicator.stopSound();
    }

    @Override
    protected void deactivateInputs(int cause) {
        microphone.deactivate(cause);
        leftMicrophone.deactivate(cause);
        rightMicrophone.deactivate(cause);
        // mr14: the speaker button stays usable. Upstream disabled it whenever the mic paused (after
        // every sentence and while a translation is spoken), so taps on it did nothing and it could
        // not be muted during a conversation. The TTS-error state is still set separately.
        sound.activate(false);
    }

    @Override
    protected void activateInputs(boolean start) {
        Log.d("mic", "activatedInputs");
        microphone.activate(start);
        leftMicrophone.activate(false);
        rightMicrophone.activate(false);
        sound.activate(false);
    }

    private void switchMicMode(boolean automatic){
        if(isMicAutomatic != automatic){
            //walkieTalkieServiceCallback.onVoiceEnded();
            isMicAutomatic = automatic;
            if(!isMicAutomatic){  //we switched from automatic to manual
                microphone.setMute(true);
                leftMicrophone.setMute(false);
                rightMicrophone.setMute(false);
                walkieTalkieServiceCommunicator.startManualRecognition();
            }else{
                walkieTalkieServiceCommunicator.stopManualRecognition();
                microphone.setMute(false);
                leftMicrophone.setMute(true);
                rightMicrophone.setMute(true);
            }
            }
    }


    // ------------------------------------------------------------------ mr19 culture layer UI

    private void setQuestionMode(String mode, boolean tellService) {
        questionMode = mode;
        if (questionButton != null) {
            int text = nie.translator.rtranslator.culture.Annotator.QUESTION_YES.equals(mode) ? R.string.question_yes
                    : nie.translator.rtranslator.culture.Annotator.QUESTION_NO.equals(mode) ? R.string.question_no : R.string.question_auto;
            questionButton.setText(text);
            questionButton.setTypeface(null, nie.translator.rtranslator.culture.Annotator.QUESTION_AUTO.equals(mode) ? android.graphics.Typeface.NORMAL : android.graphics.Typeface.BOLD);
        }
        if (tellService && walkieTalkieServiceCommunicator != null) walkieTalkieServiceCommunicator.setQuestionMode(mode);
    }

    private final nie.translator.rtranslator.tools.gui.messages.CultureViews.Listener cultureListener = new nie.translator.rtranslator.tools.gui.messages.CultureViews.Listener() {
        @Override
        public void onOption(GuiMessage message, nie.translator.rtranslator.culture.Annotation.Option option) {
            if (walkieTalkieServiceCommunicator != null && connected) {
                walkieTalkieServiceCommunicator.applyOption(message.getMessageID(), option.kind, option.a, option.b);
            }
        }

        @Override
        public void onLongPress(GuiMessage message) {
            showMessageMenu(message);
        }

        @Override
        public void onDelete(GuiMessage message) {   // mr112 (F2): ✕ takes one translation off the screen
            if (walkieTalkieServiceCommunicator != null && connected) walkieTalkieServiceCommunicator.removeMessage(message.getMessageID());
            if (mAdapter != null) mAdapter.removeMessage(message.getMessageID());
            if (mAdapter != null && mAdapter.getItemCount() == 0 && description != null) description.setVisibility(View.VISIBLE);
        }

        @Override
        public void onPlay(GuiMessage message, boolean slow) {   // mr72: speaks the translation
            if (walkieTalkieServiceCommunicator == null || !connected) return;
            String t = message.getMessage().getText();
            walkieTalkieServiceCommunicator.speak(t, nie.translator.rtranslator.culture.Romanizer.hasDevanagari(t), slow ? 0.6f : 1.0f);
        }
    };

    // ------------------------------------------------------------------ mr21: shared voice clips and texts

    private boolean clipboardPending = false;
    private static final boolean AUTO_PASTE_OFF = true;

    /** mr25: new copied text goes straight to translation (WhatsApp chat lines are split into messages). */
    private void checkClipboard() {
        // mr109 (owner 12-18): copied text is no longer translated
        // by itself when the main screen opens. Paste into the text box by hand instead. Code kept for history.
        if (AUTO_PASTE_OFF) return;
        if (getContext() == null) return;
        if (walkieTalkieServiceCommunicator == null || !connected) {
            clipboardPending = true;
            return;
        }
        clipboardPending = false;
        String text = nie.translator.rtranslator.clips.ClipboardWatch.takeNew(requireContext());
        if (text == null) {
            String skip = nie.translator.rtranslator.clips.ClipboardWatch.lastSkip;
            if (skip != null) {
                nie.translator.rtranslator.clips.ClipboardWatch.lastSkip = null;
                new nie.translator.rtranslator.tools.Diagnostics.Row("copied_text").note("skipped: " + skip).log();
                android.widget.Toast.makeText(requireContext(), skip, android.widget.Toast.LENGTH_LONG).show();
            }
            return;
        }
        new nie.translator.rtranslator.tools.Diagnostics.Row("copied_text").chars(text.length()).log();
        nie.translator.rtranslator.tools.Hint.toast(requireContext(), "clipboard_translate", nie.translator.rtranslator.family.MyLanguage.pick(getContext(), "Translating the text you copied", "तुम्ही कॉपी केलेल्या मजकुराचे भाषांतर होत आहे"), android.widget.Toast.LENGTH_SHORT);   // mr86
        walkieTalkieServiceCommunicator.translateText(text);
    }

    private boolean inboxDialogOpen = false;

    /** Handles clips and texts shared from WhatsApp (or any app), one at a time. */
    private void processSharedInbox() {
        if (inboxDialogOpen || getContext() == null || walkieTalkieServiceCommunicator == null || !connected) return;
        final nie.translator.rtranslator.clips.SharedInbox.Item item = nie.translator.rtranslator.clips.SharedInbox.next();
        if (item == null) return;
        inboxDialogOpen = true;
        if (item.isAudio()) {
            String[] langs = {getString(R.string.clip_marathi), getString(R.string.clip_english)};
            nie.translator.rtranslator.tools.Panel.list(requireActivity(), getString(R.string.clip_which_language), langs,
                    which -> walkieTalkieServiceCommunicator.translateClip(item.audioPath, item.mime, which == 0), () -> {
                        inboxDialogOpen = false;
                        processSharedInbox();
                    });
            return;
        }
        // mr44: shared text is just translated (the "Claude's version?" and "what the sender said" questions are gone)
        inboxDialogOpen = false;
        walkieTalkieServiceCommunicator.translateText(item.text);
        processSharedInbox();
    }


    /** mr19: long-press menu on a message: slow speech, fixes (saved by type), copy. */
    private void showMessageMenu(final GuiMessage message) {
        if (getContext() == null) return;
        final String original = message.getMessage().getTextToTranslate() == null ? "" : message.getMessage().getTextToTranslate();
        final String translation = message.getMessage().getText();
        final boolean originalMarathi = nie.translator.rtranslator.culture.Romanizer.hasDevanagari(original);
        final String marathiText = originalMarathi ? original : translation;
        final String englishText = originalMarathi ? translation : original;
        String[] items = {getString(R.string.menu_speak_marathi_slowly), getString(R.string.menu_speak_english_slowly),
                getString(R.string.menu_fix_recognised), getString(R.string.menu_fix_meaning), getString(R.string.menu_fix_name),
                getString(R.string.menu_copy), getString(R.string.menu_copy_both)};
        nie.translator.rtranslator.tools.Panel.list(requireActivity(), null, items, which -> {
                    switch (which) {
                        case 0:
                            walkieTalkieServiceCommunicator.speakSlowly(marathiText, true);
                            break;
                        case 1:
                            walkieTalkieServiceCommunicator.speakSlowly(englishText, false);
                            break;
                        case 2:
                            editDialog(R.string.menu_fix_recognised, original, text -> walkieTalkieServiceCommunicator.fixMessage(message.getMessageID(), "source", text, null, null));
                            break;
                        case 3:
                            editDialog(R.string.menu_fix_meaning, translation, text -> walkieTalkieServiceCommunicator.fixMessage(message.getMessageID(), "meaning", text, null, null));
                            break;
                        case 4:
                            nameDialog(message);
                            break;
                        case 5:
                        case 6: {   // mr41: translation alone (what goes to WhatsApp), or both; always says so
                            String t = which == 5 ? translation : original + "\n" + translation;
                            android.content.ClipboardManager cm = (android.content.ClipboardManager) requireContext().getSystemService(android.content.Context.CLIPBOARD_SERVICE);
                            nie.translator.rtranslator.clips.ClipboardWatch.remember(requireContext(), t);
                            if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("translation", t));
                            if (cm != null) nie.translator.rtranslator.tools.Hint.toast(requireContext(), "copied", nie.translator.rtranslator.family.MyLanguage.pick(getContext(), "Copied", "कॉपी झाले"), android.widget.Toast.LENGTH_SHORT);   // mr86: first 3 times
                            else android.widget.Toast.makeText(requireContext(), nie.translator.rtranslator.family.MyLanguage.pick(getContext(), "Could not copy", "कॉपी झाले नाही"), android.widget.Toast.LENGTH_SHORT).show();
                            break;
                        }
                    }
                }, null);
    }

    private interface TextResult {
        void onText(String text);
    }

    private void editDialog(int title, String initial, final TextResult result) {
        final android.widget.EditText input = new android.widget.EditText(requireContext());
        input.setText(initial);
        input.setSelection(input.getText().length());
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        android.widget.FrameLayout box = new android.widget.FrameLayout(requireContext());
        int p = Math.round(20 * getResources().getDisplayMetrics().density);
        box.setPadding(p, p / 2, p, 0);
        box.addView(input);
        new androidx.appcompat.app.AlertDialog.Builder(requireContext())
                .setTitle(title)
                .setView(box)
                .setPositiveButton(R.string.save_and_translate, (d, w) -> result.onText(input.getText().toString()))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /** "Fix a name": the word as it came out, the right name in Marathi, and its English spelling. */
    private void nameDialog(final GuiMessage message) {
        android.widget.LinearLayout box = new android.widget.LinearLayout(requireContext());
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        int p = Math.round(20 * getResources().getDisplayMetrics().density);
        box.setPadding(p, p / 2, p, 0);
        final android.widget.EditText heard = new android.widget.EditText(requireContext());
        heard.setHint(R.string.name_heard_hint);
        final android.widget.EditText right = new android.widget.EditText(requireContext());
        right.setHint(R.string.name_right_hint);
        final android.widget.EditText english = new android.widget.EditText(requireContext());
        english.setHint(R.string.name_english_hint);
        box.addView(heard);
        box.addView(right);
        box.addView(english);
        new androidx.appcompat.app.AlertDialog.Builder(requireContext())
                .setTitle(R.string.menu_fix_name)
                .setMessage(R.string.name_fix_explain)
                .setView(box)
                .setPositiveButton(R.string.save, (d, w) -> walkieTalkieServiceCommunicator.fixMessage(message.getMessageID(), "name",
                        heard.getText().toString(), right.getText().toString(), english.getText().toString()))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /** mr112: the same menu as Chats and History (Settings, How to use Gappa, Send logs); this screen's own tools are the chips. */
    private void showMoreMenu() {
        if (getContext() == null || getActivity() == null) return;
        nie.translator.rtranslator.tools.NavBar.menu(requireActivity(), null, null);
    }


    private void openFaceToFace() {
        if (faceToFace == null) {
            faceToFace = new FaceToFace(constraintLayout, new FaceToFace.Callbacks() {
                @Override
                public void onMarathiMic(boolean start) {
                    if (walkieTalkieServiceCommunicator == null || !connected) return;
                    // the first language is always Marathi (Global, mr15)
                    if (start) walkieTalkieServiceCommunicator.startRecognizingFirstLanguage();
                    else walkieTalkieServiceCommunicator.stopRecognizingFirstLanguage();
                }

                @Override
                public void onEnglishMic(boolean start) {
                    if (walkieTalkieServiceCommunicator == null || !connected) return;
                    if (start) walkieTalkieServiceCommunicator.startRecognizingSecondLanguage();
                    else walkieTalkieServiceCommunicator.stopRecognizingSecondLanguage();
                }

                @Override
                public void onClose() {
                    faceToFace = null;
                    WalkieTalkieService.faceToFaceOpen = false;   // mr94
                }
            });
            if (mAdapter != null && mAdapter.getItemCount() > 0) faceToFace.show(mAdapter.getMessage(mAdapter.getItemCount() - 1));
        }
        WalkieTalkieService.faceToFaceOpen = true;   // mr94
    }

    @Override
    public void onStop() {
        super.onStop();
        if (faceToFace != null) faceToFace.close();
        mHandler.removeCallbacksAndMessages(null);
        connected = false;
        activity.disconnectFromWalkieTalkieService(walkieTalkieServiceCommunicator);
    }

    /**
     * Handles user acceptance (or denial) of our permission request.
     */
    @CallSuper
    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);

        if (requestCode != VoiceTranslationService.REQUEST_CODE_REQUIRED_PERMISSIONS) {
            return;
        }

        for (int grantResult : grantResults) {
            if (grantResult == PackageManager.PERMISSION_DENIED) {
                Toast.makeText(activity, R.string.error_missing_mic_permissions, Toast.LENGTH_LONG).show();
                deactivateInputs(DeactivableButton.DEACTIVATED_FOR_MISSING_MIC_PERMISSION);
                return;
            }
        }

        // possible activation of the mic
        if (!microphone.isMute() && microphone.getActivationStatus() == DeactivableButton.ACTIVATED) {
            startMicrophone(false);
        }
    }



    public class WalkieTalkieServiceCallback extends VoiceTranslationService.VoiceTranslationServiceCallback {
        @Override
        public void onVoiceStarted(int mode) {
            super.onVoiceStarted(mode);
            if(mode == VoiceTranslationService.AUTO_LANGUAGE && !microphone.isMute()) {
                microphone.onVoiceStarted(true);
                Log.e("onVoiceStart", "onVoiceStart center");
            }else if(mode == VoiceTranslationService.FIRST_LANGUAGE && !leftMicrophone.isMute()) {
                leftMicrophone.onVoiceStarted(true);
                Log.e("onVoiceStart", "onVoiceStart left");
            }else if(mode == VoiceTranslationService.SECOND_LANGUAGE && !rightMicrophone.isMute()) {
                rightMicrophone.onVoiceStarted(true);
                Log.e("onVoiceStart", "onVoiceStart right");
            }
        }

        @Override
        public void onVoiceEnded() {
            super.onVoiceEnded();
            microphone.onVoiceEnded(true);
            leftMicrophone.onVoiceEnded(true);
            rightMicrophone.onVoiceEnded(true);
        }

        @Override
        public void onVolumeLevel(float volumeLevel) {
            super.onVolumeLevel(volumeLevel);
            if(microphone.isListening()) {
                microphone.updateVolumeLevel(volumeLevel);
            }else if(leftMicrophone.isListening()){
                leftMicrophone.updateVolumeLevel(volumeLevel);
            }else if(rightMicrophone.isListening()){
                rightMicrophone.updateVolumeLevel(volumeLevel);
            }
        }

        @Override
        public void onMicActivated() {
            super.onMicActivated();
            Log.d("mic", "onMicActivated");
            if(!microphone.isActivated()) {
                microphone.activate(false);
            }
            if(!leftMicrophone.isActivated()) {
                leftMicrophone.activate(false);
            }
            if(!rightMicrophone.isActivated()) {
                rightMicrophone.activate(false);
            }
        }

        @Override
        public void onMicDeactivated() {
            super.onMicDeactivated();
            if (microphone.getState() == ButtonMic.STATE_NORMAL && microphone.isActivated()) {
                microphone.deactivate(DeactivableButton.DEACTIVATED);
            }
            if (leftMicrophone.getState() == ButtonMic.STATE_NORMAL && leftMicrophone.isActivated()) {
                leftMicrophone.deactivate(DeactivableButton.DEACTIVATED);
            }
            if (rightMicrophone.getState() == ButtonMic.STATE_NORMAL && rightMicrophone.isActivated()) {
                rightMicrophone.deactivate(DeactivableButton.DEACTIVATED);
            }
        }

        @Override
        public void onMessage(GuiMessage message) {
            super.onMessage(message);
            if (message != null && message.isFinal()) {
                // a new finished sentence (not a later update of one already shown, e.g. the round-trip check)
                int shownIndex = mAdapter == null ? -1 : mAdapter.getMessageIndex(message.getMessageID());
                boolean alreadyFinal = shownIndex != -1 && mAdapter.getMessage(shownIndex).isFinal();
                boolean isNew = message.getMessageID() != lastFinalMessageId && !alreadyFinal;
                lastFinalMessageId = message.getMessageID();
                if (isNew) setQuestionMode(nie.translator.rtranslator.culture.Annotator.QUESTION_AUTO, false);   // the switch was used up
                if (faceToFace != null) faceToFace.show(message);
                // mr114 (review U3): TalkBack hears each new translation (a later update, e.g. Claude's, once more)
                if (mRecyclerView != null && message.getMessage() != null && message.getMessage().getText() != null
                        && nie.translator.rtranslator.tools.Ui.talkBackOn(mRecyclerView.getContext()))
                    mRecyclerView.announceForAccessibility(message.getMessage().getText());
            }
            if (message != null) {
                int messageIndex = mAdapter.getMessageIndex(message.getMessageID());
                if(messageIndex != -1) {
                    if((!mRecyclerView.isAnimating() && !mRecyclerView.getLayoutManager().isSmoothScrolling()) || message.isFinal()) {
                        if(message.isFinal()){
                            if(mRecyclerView.getItemAnimator() != null) {
                                mRecyclerView.getItemAnimator().endAnimations();
                            }
                        }
                        mAdapter.setMessage(messageIndex, message);
                        if (messageIndex == mAdapter.getItemCount() - 1) newestToTop();   // mr113: Claude's version can be longer
                    }
                }else{
                    if(mRecyclerView.getItemAnimator() != null) {
                        mRecyclerView.getItemAnimator().endAnimations();
                    }
                    if (nie.translator.rtranslator.family.Hide.on()) mAdapter.clear();   // mr112: each line disappears when the next starts
                    mAdapter.addMessage(message);
                    //we do an eventual automatic scroll (only if we are at the bottom of the recyclerview)
                    // mr112: put the TOP of the new card at the top (at large text a card can be taller than the space,
                    // and scrolling to its end hid the direction, the tag and the original line)
                    LinearLayoutManager lm = (LinearLayoutManager) mRecyclerView.getLayoutManager();
                    int n = mAdapter.getItemCount();
                    if (n <= 1 || lm.findLastVisibleItemPosition() >= n - 2) newestToTop();
                }
            }
        }

        @Override
        public void onError(int[] reasons, long value) {
            for (int aReason : reasons) {
                switch (aReason) {
                    case ErrorCodes.SAFETY_NET_EXCEPTION:
                    case ErrorCodes.MISSED_CONNECTION:
                        activity.showInternetLackDialog(R.string.error_internet_lack_services, null);
                        break;
                    case ErrorCodes.MISSING_GOOGLE_TTS:
                        sound.deactivate(DeactivableButton.DEACTIVATED_FOR_TTS_ERROR);
                        //activity.showMissingGoogleTTSDialog();
                        break;
                    case ErrorCodes.GOOGLE_TTS_ERROR:
                        sound.deactivate(DeactivableButton.DEACTIVATED_FOR_TTS_ERROR);
                        //activity.showGoogleTTSErrorDialog();
                        break;
                    case VoiceTranslationService.MISSING_MIC_PERMISSION: {
                        if(getContext() != null) {
                            requestPermissions(VoiceTranslationService.REQUIRED_PERMISSIONS, VoiceTranslationService.REQUEST_CODE_REQUIRED_PERMISSIONS);
                        }
                        break;
                    }
                    default: {
                        activity.onError(aReason, value);
                        break;
                    }
                }
            }
        }
    }
}
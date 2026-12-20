package nie.translator.rtranslator.clips;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

import ai.onnxruntime.OrtEnvironment;
import nie.translator.rtranslator.Global;
import nie.translator.rtranslator.LoadingActivity;
import nie.translator.rtranslator.culture.Annotator;
import nie.translator.rtranslator.culture.CultureStore;
import nie.translator.rtranslator.culture.MixedText;
import nie.translator.rtranslator.tools.Diagnostics;
import nie.translator.rtranslator.voice_translation.neural_networks.translation.IndicTransTranslator;
import nie.translator.rtranslator.voice_translation.neural_networks.translation.Translator;

/**
 * mr24: "Translate (RT Marathi)" in the text-selection menu of any app (WhatsApp included).
 * Select text, pick it from the menu, and the translation shows in a small window over the app;
 * nothing leaves the phone. Marathi letters go Marathi to English, otherwise English to Marathi,
 * and a selection mixing both is split the same way as pasted text (mr23).
 *
 * Uses the app's translator when it is already running; otherwise loads only the one translation
 * model needed (a few seconds), and keeps it until Android needs the memory.
 */
public class ProcessTextActivity extends Activity {
    private static final String TAG = "ProcessText";
    private static volatile IndicTransTranslator ownMrEn, ownEnMr;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        CharSequence cs = getIntent().getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT);
        String selected = cs == null ? "" : cs.toString().trim();
        if (selected.isEmpty()) {
            // mr25: opened from the quick-settings tile or the app-icon shortcut: translate what was copied.
            // Android lets an app read the clipboard only once its window has focus.
            fromClipboard = true;
            return;
        }
        show(selected);
    }

    private boolean fromClipboard = false;

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (!hasFocus || !fromClipboard) return;
        fromClipboard = false;
        String copied = "";
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            ClipData clip = cm == null ? null : cm.getPrimaryClip();
            if (clip != null && clip.getItemCount() > 0) {
                CharSequence t = clip.getItemAt(0).coerceToText(this);
                copied = t == null ? "" : t.toString().trim();
            }
        } catch (Throwable t) {
            Log.w(TAG, "clipboard", t);
        }
        if (copied.isEmpty()) {
            Toast.makeText(this, nie.translator.rtranslator.family.MyLanguage.pick(this, "Nothing copied. In WhatsApp, long-press the message, tap Copy, then try again.", "काहीच कॉपी झाले नाही. WhatsApp मध्ये संदेशावर बोट दाबून ठेवा, Copy दाबा, मग पुन्हा प्रयत्न करा."), Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        new Diagnostics.Row("copied_text").chars(copied.length()).log();
        show(copied);
    }

    private void show(final String text) {
        translateWindow(text);
    }

    private boolean translating = false;

    private void translateWindow(final String text) {
        translating = true;
        final TextView view = new TextView(this);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        view.setPadding(pad, pad, pad, pad);
        view.setTextSize(17);
        view.setTextIsSelectable(true);
        view.setText(nie.translator.rtranslator.family.MyLanguage.pick(this, "Translating…", "भाषांतर होत आहे…"));
        final android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.addView(view);
        final String[] result = {""};
        final AlertDialog dialog = new AlertDialog.Builder(this, nie.translator.rtranslator.R.style.GappaDialog)
                .setTitle(getString(nie.translator.rtranslator.R.string.app_name))
                .setView(scroll)
                .setPositiveButton(nie.translator.rtranslator.family.MyLanguage.pick(this, "Copy", "कॉपी"), null)
                .setNeutralButton(nie.translator.rtranslator.family.MyLanguage.pick(this, "Open in app", "ॲपमध्ये उघडा"), (d, w) -> {
                    SharedInbox.addText(text);
                    Intent open = new Intent(this, LoadingActivity.class);
                    open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(open);
                })
                .setNegativeButton(nie.translator.rtranslator.family.MyLanguage.pick(this, "Close", "बंद करा"), null)
                .setOnDismissListener(d -> finish())
                .create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (result[0].isEmpty()) return;
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("translation", result[0]));
            ClipboardWatch.remember(this, result[0]);
            if (Build.VERSION.SDK_INT < 33) Toast.makeText(this, nie.translator.rtranslator.family.MyLanguage.pick(this, "Copied", "कॉपी झाले"), Toast.LENGTH_SHORT).show();
        });
        new Thread(() -> {
            long t0 = System.currentTimeMillis();
            String out;
            try {
                out = translate(text);
                result[0] = out;
                new Diagnostics.Row("selected_text").workMs(System.currentTimeMillis() - t0).chars(text.length()).log();
            } catch (Throwable t) {
                Log.e(TAG, "translation failed", t);
                out = nie.translator.rtranslator.family.MyLanguage.pick(this, "Could not translate: ", "भाषांतर झाले नाही: ") + (t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage());
                new Diagnostics.Row("selected_text").note("failed: " + out).log();
            }
            final String shown = out;
            runOnUiThread(() -> view.setText(shown));
        }, "process-text").start();
    }

    private String translate(String text) throws Exception {
        // mr25: WhatsApp chat lines: each message without its date and name
        List<nie.translator.rtranslator.culture.WhatsAppText.Message> msgs = nie.translator.rtranslator.culture.WhatsAppText.parse(text);
        if (!msgs.isEmpty()) {
            StringBuilder all = new StringBuilder();
            for (nie.translator.rtranslator.culture.WhatsAppText.Message m : msgs) {
                if (all.length() > 0) all.append("\n\n");
                all.append(m.sender).append(": ").append(translate(m.text));
            }
            return all.toString();
        }
        List<MixedText.Part> parts = MixedText.split(text);
        if (parts.isEmpty()) parts = new ArrayList<>();
        StringBuilder b = new StringBuilder();
        Annotator annotator = CultureStore.get(this).annotator();
        for (MixedText.Part part : parts) {
            IndicTransTranslator it2 = model(part.marathi);
            if (it2 == null) throw new IllegalStateException("translation model missing (Settings > Model files)");
            Annotator.Prepared p = annotator.prepareSource(part.text, part.marathi, Annotator.QUESTION_AUTO);
            StringBuilder piece = new StringBuilder();
            for (String sentenceGroup : groups(it2, p.text)) {
                IndicTransTranslator.Result r = it2.translate(sentenceGroup, null);
                if (piece.length() > 0) piece.append(' ');
                piece.append(r.text.trim());
            }
            String done = annotator.finishTarget(piece.toString(), !part.marathi, Annotator.QUESTION_AUTO, p);
            if (b.length() > 0) b.append("\n\n");
            if (parts.size() > 1) b.append(part.marathi ? "Marathi → English:\n" : "English → Marathi:\n");
            b.append(done);
            if (!p.notes.isEmpty()) b.append("\n\n• ").append(android.text.TextUtils.join("\n• ", p.notes));
        }
        return b.toString();
    }

    /** Whole sentences, joined while they fit the model (about 200 tokens). */
    private static List<String> groups(IndicTransTranslator it2, String text) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        for (String s : text.split("(?<=[.?!।])\\s+")) {
            String cand = cur.length() == 0 ? s : cur + " " + s;
            if (cur.length() > 0 && it2.countTokens(cand) > 200) {
                out.add(cur.toString());
                cur = new StringBuilder(s);
            } else {
                cur = new StringBuilder(cand);
            }
        }
        if (cur.length() > 0) out.add(cur.toString());
        return out;
    }

    private IndicTransTranslator model(boolean marathiToEnglish) {
        try {
            Translator app = ((Global) getApplication()).getTranslator();
            IndicTransTranslator loaded = app != null ? app.loadedIndicTrans(marathiToEnglish) : null;
            if (loaded != null) return loaded;
        } catch (Throwable ignored) {
        }
        synchronized (ProcessTextActivity.class) {
            if (marathiToEnglish) {
                if (ownMrEn == null) ownMrEn = IndicTransTranslator.create(getApplicationContext(), OrtEnvironment.getEnvironment(), IndicTransTranslator.Direction.MR_EN);
                return ownMrEn;
            }
            if (ownEnMr == null) ownEnMr = IndicTransTranslator.create(getApplicationContext(), OrtEnvironment.getEnvironment(), IndicTransTranslator.Direction.EN_MR);
            return ownEnMr;
        }
    }
}

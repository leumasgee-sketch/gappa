/*
 * RTranslator Marathi (mr28): translation for the chat screens, with the same culture layer as the
 * main screen (names, kinship, casual Marathi, kept English words). Uses the running app's
 * IndicTrans2 models when they are loaded, otherwise loads only the one needed (as the
 * text-selection window does). Call from a background thread.
 *
 * Licensed under the Apache License, Version 2.0.
 */

package nie.translator.rtranslator.chats;

import android.content.Context;

import java.util.ArrayList;
import java.util.List;

import ai.onnxruntime.OrtEnvironment;
import nie.translator.rtranslator.Global;
import nie.translator.rtranslator.culture.Annotator;
import nie.translator.rtranslator.culture.CultureStore;
import nie.translator.rtranslator.voice_translation.neural_networks.translation.IndicTransTranslator;
import nie.translator.rtranslator.voice_translation.neural_networks.translation.Translator;

public final class ChatTranslate {
    private static volatile IndicTransTranslator ownMrEn, ownEnMr;

    private ChatTranslate() {
    }

    /** Marathi when 30% or more of the letters are Devanagari (as on the main screen). */
    public static boolean mostlyMarathi(String text) {
        int dev = 0, letters = 0;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            int type = Character.getType(ch);
            if (ch >= 'ऀ' && ch <= 'ॿ') {
                if (Character.isLetter(ch) || type == Character.NON_SPACING_MARK || type == Character.COMBINING_SPACING_MARK) {
                    dev++;
                    letters++;
                }
            } else if (Character.isLetter(ch)) {
                letters++;
            }
        }
        return letters > 0 && (double) dev / letters >= 0.30;
    }

    public static String translate(Context context, String text, boolean marathiSource) throws Exception {
        // mr120: during a call on a small phone no offline model is loaded (Claude or the other phone translates)
        if (nie.translator.rtranslator.chat.CallMemory.held()) return null;
        IndicTransTranslator it2 = model(context, marathiSource);
        if (it2 == null) throw new IllegalStateException("translation model missing (Settings > Model files)");
        Annotator annotator = CultureStore.get(context).annotator();
        Annotator.Prepared p = annotator.prepareSource(text.trim(), marathiSource, Annotator.QUESTION_AUTO);
        StringBuilder out = new StringBuilder();
        for (String piece : pieces(it2, p.text)) {
            IndicTransTranslator.Result r = it2.translate(piece, null);
            if (out.length() > 0) out.append(' ');
            out.append(r.text.trim());
        }
        return annotator.finishTarget(out.toString(), !marathiSource, Annotator.QUESTION_AUTO, p);
    }

    /** Whole sentences joined while they stay under about 200 tokens and 40 words (as Translator does). */
    private static List<String> pieces(IndicTransTranslator it2, String text) {
        List<String> out = new ArrayList<>();
        String cur = "";
        for (String s : text.split("(?<=[.?!।])\\s+")) {
            String cand = cur.isEmpty() ? s : cur + " " + s;
            if (!cur.isEmpty() && (it2.countTokens(cand) > 200 || cand.trim().split("\\s+").length > 40)) {
                out.add(cur);
                cur = s;
            } else {
                cur = cand;
            }
        }
        if (!cur.isEmpty()) out.add(cur);
        return out;
    }

    /** mr120: frees the models this class loaded itself (low-memory call). */
    public static void releaseOwn() {
        synchronized (ChatTranslate.class) {
            if (ownMrEn != null) ownMrEn.close();
            if (ownEnMr != null) ownEnMr.close();
            ownMrEn = null;
            ownEnMr = null;
        }
    }

    private static IndicTransTranslator model(Context context, boolean marathiToEnglish) {
        try {
            Translator app = ((Global) context.getApplicationContext()).getTranslator();
            IndicTransTranslator loaded = app != null ? app.loadedIndicTrans(marathiToEnglish) : null;
            if (loaded != null) return loaded;
        } catch (Throwable ignored) {
        }
        synchronized (ChatTranslate.class) {
            if (marathiToEnglish) {
                if (ownMrEn == null) ownMrEn = IndicTransTranslator.create(context.getApplicationContext(), OrtEnvironment.getEnvironment(), IndicTransTranslator.Direction.MR_EN);
                return ownMrEn;
            }
            if (ownEnMr == null) ownEnMr = IndicTransTranslator.create(context.getApplicationContext(), OrtEnvironment.getEnvironment(), IndicTransTranslator.Direction.EN_MR);
            return ownEnMr;
        }
    }
}

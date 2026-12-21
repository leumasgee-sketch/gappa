/*
 * RTranslator Marathi (mr19): what the culture layer adds to one message: notes, warnings and
 * tappable options. Stored inside the message as a JSON string so it survives screen rotation and
 * the service/fragment boundary.
 *
 * Licensed under the Apache License, Version 2.0.
 */

package nie.translator.rtranslator.culture;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

public class Annotation {
    // option kinds
    public static final String OPT_REPLACE_SOURCE = "replace_source";   // did you mean: a = wrong text, b = right text
    public static final String OPT_QUESTION = "question";               // translate again as a question
    public static final String OPT_STATEMENT = "statement";             // translate again as a statement
    public static final String OPT_KIN = "kin";                         // a = English kin word, b = Marathi choice
    public static final String OPT_REPHRASE = "rephrase";               // ask the speaker to say it another way
    public static final String OPT_REFERENCE = "reference";             // mr21: a = clip id; add what the sender said
    public static final String OPT_ASK_SENDER = "ask_sender";           // mr22: a = clip id; send the "did you say" question on WhatsApp
    public static final String OPT_PICK_REFERENCE = "pick_reference";   // mr22: a = clip id, b = "1" or "2" (which Gemini version is right)

    public static class Option {
        public final String kind;
        public final String label;
        public final String a;
        public final String b;

        public Option(String kind, String label, String a, String b) {
            this.kind = kind;
            this.label = label;
            this.a = a == null ? "" : a;
            this.b = b == null ? "" : b;
        }
    }

    public String sourceLanguage = "";
    public String targetLanguage = "";
    public String recognisedText = "";   // the recogniser's text before any rewrite (empty for typed text)
    public String sentSource = "";       // the text actually sent to the translator
    public boolean fromSpeech = false;
    public double recognitionScore = Double.NaN;
    /** mr122: engine while Claude is still translating (the line shows "Translating…", no tag). */
    public static final String PENDING = "pending";
    /** mr112: what made the translation shown: "claude", "offline", or "" (not known yet = offline). */
    public String engine = "";
    public String romanSource = "";
    public String romanTarget = "";
    public final List<String> notes = new ArrayList<>();        // cultural notes, English
    public final List<String> notesMarathi = new ArrayList<>(); // notes for the Marathi reader
    public final List<String> claudeNotes = new ArrayList<>();  // mr122: Claude's notes, shown in view (owner's language)
    public final List<String> warnings = new ArrayList<>();     // English
    public final List<String> warningsMarathi = new ArrayList<>();
    public final List<Option> options = new ArrayList<>();
    public final List<String> flags = new ArrayList<>();        // machine-readable flag names, for diagnostics

    public boolean isEmpty() {
        return notes.isEmpty() && notesMarathi.isEmpty() && warnings.isEmpty() && options.isEmpty() && romanSource.isEmpty() && romanTarget.isEmpty();
    }

    public void warn(String flag, String english, String marathi) {
        if (!flags.contains(flag)) flags.add(flag);
        if (english != null && !warnings.contains(english)) warnings.add(english);
        if (marathi != null && !marathi.isEmpty() && !warningsMarathi.contains(marathi)) warningsMarathi.add(marathi);
    }

    public void addOption(Option o) {
        for (Option x : options) {
            if (x.kind.equals(o.kind) && x.a.equals(o.a) && x.b.equals(o.b)) return;
        }
        options.add(o);
    }

    public String toJson() {
        try {
            JSONObject o = new JSONObject();
            o.put("sl", sourceLanguage);
            o.put("tl", targetLanguage);
            o.put("rec", recognisedText);
            o.put("sent", sentSource);
            o.put("speech", fromSpeech);
            if (!Double.isNaN(recognitionScore) && !Double.isInfinite(recognitionScore)) o.put("score", recognitionScore);
            o.put("eng", engine);
            o.put("rs", romanSource);
            o.put("rt", romanTarget);
            o.put("n", new JSONArray(notes));
            o.put("nm", new JSONArray(notesMarathi));
            o.put("cn", new JSONArray(claudeNotes));
            o.put("w", new JSONArray(warnings));
            o.put("wm", new JSONArray(warningsMarathi));
            o.put("f", new JSONArray(flags));
            JSONArray opts = new JSONArray();
            for (Option x : options) {
                JSONObject j = new JSONObject();
                j.put("k", x.kind);
                j.put("l", x.label);
                j.put("a", x.a);
                j.put("b", x.b);
                opts.put(j);
            }
            o.put("o", opts);
            return o.toString();
        } catch (JSONException e) {
            return "";
        }
    }

    public static Annotation fromJson(String json) {
        Annotation a = new Annotation();
        if (json == null || json.isEmpty()) return a;
        try {
            JSONObject o = new JSONObject(json);
            a.sourceLanguage = o.optString("sl");
            a.targetLanguage = o.optString("tl");
            a.recognisedText = o.optString("rec");
            a.sentSource = o.optString("sent");
            a.fromSpeech = o.optBoolean("speech");
            a.recognitionScore = o.has("score") ? o.optDouble("score") : Double.NaN;
            a.engine = o.optString("eng");
            a.romanSource = o.optString("rs");
            a.romanTarget = o.optString("rt");
            list(o.optJSONArray("n"), a.notes);
            list(o.optJSONArray("nm"), a.notesMarathi);
            list(o.optJSONArray("cn"), a.claudeNotes);
            list(o.optJSONArray("w"), a.warnings);
            list(o.optJSONArray("wm"), a.warningsMarathi);
            list(o.optJSONArray("f"), a.flags);
            JSONArray opts = o.optJSONArray("o");
            if (opts != null) {
                for (int i = 0; i < opts.length(); i++) {
                    JSONObject j = opts.getJSONObject(i);
                    a.options.add(new Option(j.optString("k"), j.optString("l"), j.optString("a"), j.optString("b")));
                }
            }
        } catch (JSONException ignored) {
        }
        return a;
    }

    private static void list(JSONArray arr, List<String> out) {
        if (arr == null) return;
        for (int i = 0; i < arr.length(); i++) out.add(arr.optString(i));
    }
}

/*
 * Gappa mr112, "Ask Claude to check" on the check-before-sending sheet: ONE Claude request, only when the button is
 * tapped. Claude reads the message and the translation that is about to go out, and says in the writer's language
 * what the translation says and whether it means the same. Nothing is changed or sent by this.
 * Licensed under the Apache License, Version 2.0.
 */
package nie.translator.rtranslator.cloud;

import android.content.Context;

import org.json.JSONObject;

public final class SendCheck {
    public static final class Answer {
        public boolean same;
        public String says = "", why = "";
    }

    private SendCheck() {
    }

    static String prompt(String original, String translation, boolean marathiSource, boolean marathiOwner) {
        String own = marathiOwner ? "Marathi" : "English";
        return "Someone is about to send a message. They wrote it in " + (marathiSource ? "Marathi" : "English")
                + " and the other person will read this translation in " + (marathiSource ? "English" : "Marathi") + ".\n"
                + "says: in plain " + own + ", what the translation says to its reader, as literally as stays natural (one or two sentences).\n"
                + "same_meaning is false only if the reader would reply or act differently than the writer intends: who did what to whom is swapped; "
                + "a yes/no or a negation is lost or added; a question became a statement or the other way round; a number, day, date, time, amount "
                + "or name is wrong; a request is lost or changed. Different wording, tone or politeness is the same meaning.\n"
                + "why: when same_meaning is false, a few words in " + own + " saying what is wrong; otherwise empty.\n\n"
                + "What they wrote: " + original.replaceAll("\\s*\\n\\s*", " / ") + "\n"
                + "Translation to be sent: " + translation.replaceAll("\\s*\\n\\s*", " / ");
    }

    static final String OUTPUT = "Output for this request (this replaces the Output format above): return only compact JSON on one line, "
            + "{\"says\":\"...\",\"same_meaning\":true,\"why\":\"\"}. No other fields and no text outside the JSON.";

    /** Strict: a string "says" and a true/false same_meaning, or null. Pure, for tests. */
    static Answer parse(String answer) {
        if (answer == null) return null;
        String a = answer.trim();
        int i = a.indexOf('{'), j = a.lastIndexOf('}');
        if (i < 0 || j <= i) return null;
        try {
            JSONObject o = new JSONObject(a.substring(i, j + 1));
            Object says = o.opt("says"), same = o.opt("same_meaning");
            if (!(says instanceof String) || !(same instanceof Boolean) || ((String) says).trim().isEmpty()) return null;
            Answer x = new Answer();
            x.says = ((String) says).trim();
            x.same = (Boolean) same;
            x.why = x.same ? "" : o.optString("why", "").trim();
            return x;
        } catch (Exception e) {
            return null;
        }
    }

    /** Off the main thread. Null when Claude can't be reached (no connection, cap reached, offline only). */
    public static Answer ask(Context context, String original, String translation, boolean marathiSource, boolean marathiOwner) {
        if ("offline".equals(Router.route(context))) return null;
        return parse(ClaudeTranslator.recheck(context, prompt(original, translation, marathiSource, marathiOwner), OUTPUT, 1));
    }
}

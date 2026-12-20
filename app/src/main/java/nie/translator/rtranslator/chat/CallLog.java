package nie.translator.rtranslator.chat;

import android.content.Context;

import nie.translator.rtranslator.family.MyLanguage;
import nie.translator.rtranslator.tools.Diagnostics;

/**
 * Build 8 (owner 12-19): each call leaves one small line in its chat, in time
 * order with the messages: "📞 Voice call · 4 min", "📹 Video call · 12 min", "Missed call from Maya" (red, tap to
 * call back). Kept only on this phone (both phones write their own line); nothing said on the call is kept.
 * Stored as a chat row of kind "call" whose text is a small code: v=0|1;s=<seconds>;out=0|1;r=ok|missed|noanswer|declined|failed
 */
final class CallLog {
    static final String KIND = "call";

    private CallLog() {
    }

    /** The code stored for one call (pure, tested). */
    static String code(boolean video, long secs, boolean outgoing, String result) {
        return "v=" + (video ? 1 : 0) + ";s=" + Math.max(0, secs) + ";out=" + (outgoing ? 1 : 0) + ";r=" + result;
    }

    static String field(String code, String key) {
        if (code == null) return "";
        for (String p : code.split(";")) {
            int i = p.indexOf('=');
            if (i > 0 && p.substring(0, i).equals(key)) return p.substring(i + 1);
        }
        return "";
    }

    static boolean missed(String code) {
        return "missed".equals(field(code, "r"));
    }

    static boolean video(String code) {
        return "1".equals(field(code, "v"));
    }

    /** "4 min", "45 s", "1 h 5 min" (pure, tested). */
    static String length(long secs, boolean marathi) {
        if (secs < 60) return secs + (marathi ? " से." : " s");
        long m = secs / 60, h = m / 60;
        if (h == 0) return m + (marathi ? " मि." : " min");
        return h + (marathi ? " ता. " : " h ") + (m % 60) + (marathi ? " मि." : " min");
    }

    /** The line shown in the chat and the chat list. */
    static String label(Context c, ChatDb.Msg m) {
        boolean mr = MyLanguage.isMarathi(c);
        String code = m.text;
        boolean video = video(code), out = "1".equals(field(code, "out"));
        String icon = video ? "📹 " : "📞 ";
        String kindEn = video ? "Video call" : "Voice call", kindMr = video ? "व्हिडिओ कॉल" : "व्हॉइस कॉल";
        String who = Chat.nameOf(c, m.sender);
        long secs = 0;
        try {
            secs = Long.parseLong(field(code, "s"));
        } catch (NumberFormatException ignored) {
        }
        switch (field(code, "r")) {
            case "ok":
                return icon + (mr ? kindMr : kindEn) + " · " + length(secs, mr);
            case "missed":
                return icon + (mr ? who + " यांचा कॉल चुकला" : "Missed call from " + who);
            case "noanswer":
                return icon + (mr ? kindMr + " · उत्तर नाही" : kindEn + " · no answer");
            case "declined":
                return icon + (out ? (mr ? kindMr + " · ते बोलू शकत नव्हते" : kindEn + " · they couldn't talk") : (mr ? kindMr + " · तुम्ही नाकारला" : kindEn + " · you declined"));
            default:
                return icon + (mr ? kindMr + " · जोडला गेला नाही" : kindEn + " · didn't connect");
        }
    }

    /** Writes the line (any thread). sender = who called. A second write for the same call is ignored. */
    static void add(Context c, String chat, String call, String caller, boolean mine, String code) {
        if (chat == null || chat.isEmpty() || call == null || caller == null) return;
        final Context app = c.getApplicationContext();
        Chat.io.execute(() -> {
            try {
                ChatDb.Msg m = new ChatDb.Msg();
                m.chat = chat;
                m.cid = "call-" + call;
                m.sender = caller;
                m.mine = mine;
                m.kind = KIND;
                m.lang = Chat.myLang(app);
                m.text = m.en = m.mr = code;   // all three set: never picked up as "untranslated"
                m.state = ChatDb.SENT;
                m.time = System.currentTimeMillis();
                m.at = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US) {{
                    setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
                }}.format(new java.util.Date());
                ChatDb.get(app).add(m);
                Chat.notifyChanged();
            } catch (android.database.sqlite.SQLiteConstraintException already) {
                // this call already has its line
            } catch (Throwable e) {
                new Diagnostics.Row("call").note("call log line failed: " + e.getClass().getSimpleName()).log();
            }
        });
    }
}

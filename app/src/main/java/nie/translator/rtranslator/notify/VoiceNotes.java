/*
 * RTranslator Marathi (mr39): which chat a shared WhatsApp voice note belongs to. WhatsApp's share gives
 * only the audio file (no sender, no time). With notification access on, every WhatsApp "🎤 Voice message
 * (0:23)" notification is remembered here (sender, chat, time, length; last 3 days, kept on the phone
 * only). A shared voice note of the same length is filed in that person's chat at WhatsApp's time.
 *
 * Licensed under the Apache License, Version 2.0.
 */

package nie.translator.rtranslator.notify;

import android.content.Context;
import android.content.SharedPreferences;
import android.preference.PreferenceManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class VoiceNotes {
    private static final String PREF = "voiceNoteNotifications";
    private static final long KEEP_MS = 3L * 24 * 3600 * 1000;
    private static final int KEEP = 60;
    /** "🎤 Voice message (0:23)", "Voice message (1:05)", "🎤 (0:23)". */
    private static final Pattern VOICE = Pattern.compile("(?s)^(?:🎤|.*(?i:voice message)).*?\\((\\d{1,2}):(\\d{2})\\).*");

    public static final class Match {
        public final String sender, when;
        public final long time;

        Match(String sender, long time) {
            this.sender = sender;
            this.time = time;
            this.when = new SimpleDateFormat("M/d, h:mm a", Locale.US).format(new Date(time));
        }
    }

    private VoiceNotes() {
    }

    /** Length in seconds of a voice-message notification text, or -1. */
    public static int seconds(String text) {
        if (text == null) return -1;
        Matcher m = VOICE.matcher(text.trim());
        if (!m.matches()) return -1;
        return Integer.parseInt(m.group(1)) * 60 + Integer.parseInt(m.group(2));
    }

    /** Remembers a voice-message notification (same message seen again is kept once). */
    public static synchronized void seen(Context context, String sender, String chat, long time, int seconds) {
        try {
            SharedPreferences p = PreferenceManager.getDefaultSharedPreferences(context);
            JSONArray old = new JSONArray(p.getString(PREF, "[]")), keep = new JSONArray();
            long now = System.currentTimeMillis();
            for (int i = 0; i < old.length(); i++) {
                JSONObject o = old.getJSONObject(i);
                if (now - o.optLong("time") > KEEP_MS) continue;
                if (o.optLong("time") == time && o.optString("sender").equals(sender)) return;
                keep.put(o);
            }
            keep.put(new JSONObject().put("sender", sender).put("chat", chat).put("time", time).put("seconds", seconds).put("used", false));
            while (keep.length() > KEEP) keep.remove(0);
            p.edit().putString(PREF, keep.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    /**
     * The notification for a shared voice note of this length: same length within a second, not used
     * before, newest first. Null when none, or when two different people sent one of that length (the
     * app doesn't guess). Marks the match as used.
     */
    public static synchronized Match match(Context context, double clipSeconds) {
        try {
            SharedPreferences p = PreferenceManager.getDefaultSharedPreferences(context);
            JSONArray arr = new JSONArray(p.getString(PREF, "[]"));
            List<JSONObject> hits = new ArrayList<>();
            for (int i = arr.length() - 1; i >= 0; i--) {
                JSONObject o = arr.getJSONObject(i);
                if (o.optBoolean("used")) continue;
                if (Math.abs(o.optInt("seconds") - clipSeconds) <= 1.5) hits.add(o);
            }
            if (hits.isEmpty()) return null;
            String who = hits.get(0).optString("sender");
            for (JSONObject o : hits) if (!o.optString("sender").equals(who)) return null;
            JSONObject o = hits.get(0);
            o.put("used", true);
            p.edit().putString(PREF, arr.toString()).apply();
            return new Match(o.optString("sender"), o.optLong("time"));
        } catch (Exception e) {
            return null;
        }
    }
}

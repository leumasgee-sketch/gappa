/*
 * Gappa mr129 (owner 12-25): text typed in a chat but not sent stays with that chat, also after Gappa is closed.
 * It lives on this phone only (backups are off for the whole app) and goes away when it is sent, when the box is
 * emptied, or when the chat is deleted. While Hide is on nothing goes to storage: the text is kept in memory only.
 * Licensed under the Apache License, Version 2.0.
 */
package nie.translator.rtranslator.chat;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.HashMap;
import java.util.Map;

import nie.translator.rtranslator.family.Hide;

final class Drafts {
    private static final String FILE = "chat_drafts";
    /** What was typed while Hide was on. */
    private static final Map<String, String> HIDDEN = new HashMap<>();

    private Drafts() {
    }

    private static SharedPreferences file(Context c) {
        return c.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    static synchronized String get(Context c, String chat) {
        String hidden = HIDDEN.get(chat);
        return hidden != null ? hidden : file(c).getString(chat, "");
    }

    /** Remembers what is in the chat's box now; an empty box forgets it. */
    static synchronized void keep(Context c, String chat, String box) {
        if (box.equals(get(c, chat)) && (Hide.on() || !HIDDEN.containsKey(chat))) return;
        if (box.trim().isEmpty()) forget(c, chat);
        else if (Hide.on()) HIDDEN.put(chat, box);
        else {
            HIDDEN.remove(chat);
            file(c).edit().putString(chat, box).apply();
        }
    }

    /** The message went out: its text must not come back. Words added after it was sent stay. */
    static synchronized void sent(Context c, String chat, String body) {
        if (isSent(get(c, chat), body)) forget(c, chat);
    }

    static boolean isSent(String box, String body) {
        return Chat.stripWhatsAppHeaders(box).trim().equals(body);
    }

    static synchronized void forget(Context c, String chat) {
        HIDDEN.remove(chat);
        file(c).edit().remove(chat).apply();
    }

    static synchronized void forgetAll(Context c) {
        HIDDEN.clear();
        file(c).edit().clear().apply();
    }

    /** Everything is in storage when this returns (Gappa is about to restart itself). */
    static synchronized void flush(Context c) {
        file(c).edit().commit();
    }
}

/*
 * RTranslator Marathi (mr31): translates incoming WhatsApp messages from their notifications,
 * offline, and shows the English as a notification of its own (review item 7, owner 2026-12-11).
 *
 * Read-only: nothing is sent, WhatsApp is not opened or changed. Only text messages written mostly in
 * Marathi are translated (voice notes, photos and English messages are left alone), only from the
 * contacts listed in Settings (all senders when the list is empty). Each message is translated once:
 * WhatsApp re-posts the whole conversation with every new message, so keys of done messages are kept.
 *
 * Needs notification access (Settings > Apps > Special app access > Notification access). For an app
 * installed from a file, Android first asks for "Allow restricted settings" in the app's App info menu.
 *
 * Licensed under the Apache License, Version 2.0.
 */

package nie.translator.rtranslator.notify;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Bundle;
import android.os.Parcelable;
import android.os.SystemClock;
import android.preference.PreferenceManager;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import androidx.core.app.NotificationCompat;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import nie.translator.rtranslator.R;
import nie.translator.rtranslator.chats.ChatTranslate;
import nie.translator.rtranslator.tools.Diagnostics;

public class WhatsAppNotificationService extends NotificationListenerService {
    public static final String PREF_ON = "notifyTranslate";
    public static final String PREF_CONTACTS = "notifyContacts";
    /** mr56: group chats are skipped unless this is on, or the group's own name is in the contact list. */
    public static final String PREF_GROUPS = "notifyGroups";
    private static final String PREF_DONE = "notifyDoneKeys";
    private static final String CHANNEL = "whatsapp_translations";
    private static final List<String> PACKAGES = Arrays.asList("com.whatsapp", "com.whatsapp.w4b");
    private static final int KEEP_KEYS = 400;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private LinkedHashSet<String> done;
    // mr84: the same message from the same sender, whatever WhatsApp says its time or chat title is now. After a reply
    // is sent, WhatsApp re-posts the chat's notification and an old message came back as new (Claude paid twice).
    private static final String PREF_SEEN = "notifySeenRepeat";
    static final long REPEAT_MS = 36L * 3600 * 1000;
    private java.util.LinkedHashMap<String, String> seen;
    /** mr53: one translation notification per chat (ids 7100-7299), holding its newest few messages. */
    private static final int KEEP_PER_CHAT = 3;
    private final java.util.Map<String, java.util.ArrayDeque<CharSequence>> perChat = new java.util.HashMap<>();

    /**
     * mr78 (review of mr75): notification id per chat, handed out from 7100-7299 so two live chats never share
     * one (the old hash of the name had only 200 slots, so two chats could land on the same id). The least
     * recently used chat gives its id up only when all 200 are taken.
     */
    private static final java.util.LinkedHashMap<String, Integer> chatIds = new java.util.LinkedHashMap<>(16, 0.75f, true);

    static synchronized int chatId(String key) {
        Integer have = chatIds.get(key);
        if (have != null) return have;
        int id = -1;
        if (chatIds.size() >= 200) {
            String eldest = chatIds.keySet().iterator().next();
            id = chatIds.remove(eldest);
        } else {
            java.util.Collection<Integer> used = chatIds.values();
            for (int k = 7100; k < 7300; k++) if (!used.contains(k)) { id = k; break; }
        }
        chatIds.put(key, id);
        return id;
    }

    /**
     * mr78: which WhatsApp chat a notification belongs to: WhatsApp's own conversation id (shortcut id), else its
     * notification tag, else the display name (not unique: two contacts or groups can share a name). Pure, for tests.
     */
    static String chatKey(String pkg, String shortcutId, String tag, String name) {
        String p = pkg == null ? "" : pkg;
        if (shortcutId != null && !shortcutId.trim().isEmpty()) return p + "|id:" + shortcutId.trim();
        if (tag != null && !tag.trim().isEmpty()) return p + "|tag:" + tag.trim();
        return p + "|name:" + (name == null ? "" : name.trim().toLowerCase(Locale.ROOT));
    }

    /** mr78: true when the key is WhatsApp's own id, so a reply can safely go to it. */
    static boolean reliableKey(String key) {
        return key != null && !key.isEmpty() && !key.contains("|name:");
    }

    private static boolean isShowing(NotificationManager nm, int id) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true;
        try {
            for (StatusBarNotification n : nm.getActiveNotifications()) if (n.getId() == id) return true;
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** mr82: a smaller, grey line under a translation (the original message, Claude's flags). */
    private static void appendSmall(android.text.SpannableStringBuilder b, String text) {
        if (text == null || text.trim().isEmpty()) return;
        b.append("\n");
        int start = b.length();
        b.append(text.trim());
        b.setSpan(new android.text.style.RelativeSizeSpan(0.88f), start, b.length(), 0);
        b.setSpan(new android.text.style.ForegroundColorSpan(0xFF8A8F98), start, b.length(), 0);
    }

    /** True when the user gave this app notification access. */
    public static boolean hasAccess(Context context) {
        String flat = android.provider.Settings.Secure.getString(context.getContentResolver(), "enabled_notification_listeners");
        return flat != null && flat.contains(context.getPackageName());
    }

    /** mr88: the chat's notification id if it has one already (never hands out a new one). */
    static synchronized Integer existingChatId(String key) {
        return chatIds.get(key);
    }

    /**
     * mr88 (owner 12-13): WhatsApp took its own notification away itself (the chat was read, in WhatsApp or on
     * another device), so Gappa's translation of that chat goes too, and its older lines don't come back with the
     * next message. A notification the person swiped away doesn't count (their translation stays).
     */
    static boolean readInWhatsApp(int reason) {
        return reason == REASON_APP_CANCEL || reason == REASON_APP_CANCEL_ALL;
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn, RankingMap rankingMap, int reason) {
        try {
            if (sbn == null || !PACKAGES.contains(sbn.getPackageName()) || !readInWhatsApp(reason)) return;
            Notification n = sbn.getNotification();
            if (n == null || (n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return;
            List<Incoming> msgs = read(n);
            String name = msgs.isEmpty() ? "" : (msgs.get(0).chat.isEmpty() ? msgs.get(0).sender : msgs.get(0).chat);
            String shortcut = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O ? n.getShortcutId() : null;
            String key = chatKey(sbn.getPackageName(), shortcut, sbn.getTag(), name);
            Integer id = existingChatId(key);
            if (id == null || ReplyFlow.isPending(id)) return;   // a reply being checked stays
            synchronized (perChat) {
                perChat.remove(key);
            }
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(id);
            new Diagnostics.Row("notification_translation").note("cleared: read in WhatsApp").log();
        } catch (Throwable t) {
            Log.w("NotifyTranslate", "could not handle a removed notification", t);
        }
    }

    // mr92 (owner 12-14: clear the notification after sending): WhatsApp's own notification per chat, so a reply
    // sent from Gappa can clear it (Gappa's own one is cleared by ReplyFlow).
    private static volatile WhatsAppNotificationService running;
    private static final java.util.Map<String, String> sbnKeys = new java.util.HashMap<>();

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        running = this;
    }

    @Override
    public void onListenerDisconnected() {
        if (running == this) running = null;
        super.onListenerDisconnected();
    }

    /** Clears WhatsApp's notification for this chat a moment after a reply went in (WhatsApp re-posts it with the reply first). */
    static void clearWhatsApp(final String chatKey) {
        if (chatKey == null || chatKey.isEmpty()) return;
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
            WhatsAppNotificationService s = running;
            String k;
            synchronized (sbnKeys) {
                k = sbnKeys.remove(chatKey);
            }
            if (s == null || k == null) return;
            try {
                s.cancelNotification(k);
                new Diagnostics.Row("whatsapp_reply").note("cleared WhatsApp's notification").log();
            } catch (Throwable e) {
                Log.w("NotifyTranslate", "could not clear WhatsApp's notification", e);
            }
        }, 2500);
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        try {
            if (sbn == null || !PACKAGES.contains(sbn.getPackageName())) return;
            SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(this);
            Notification n = sbn.getNotification();
            if (n == null || (n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return;
            List<Incoming> msgs = read(n);
            if (msgs.isEmpty()) return;
            // mr105: my own lines go to History only (both sides of the chat); never translated, never a notification
            List<Incoming> mine = new ArrayList<>();
            for (Incoming m : msgs) if (m.mine) mine.add(m);
            msgs.removeAll(mine);
            if (!mine.isEmpty() && prefs.getBoolean(PREF_ON, false)) {
                final List<String> allowedMine = contacts(prefs);
                final boolean groupsMine = prefs.getBoolean(PREF_GROUPS, false);
                for (Incoming m : mine) {
                    if (m.group && !groupsMine && !allowedChat(allowedMine, m.chat)) continue;
                    if (!allowedMine.isEmpty() && !allowedChat(allowedMine, m.chat)) continue;
                    if (!mineWorth(m.text)) continue;
                    final Incoming x = m;
                    worker.execute(() -> {
                        if (nie.translator.rtranslator.tools.History.addMine(this, x.chat, x.text, x.time))
                            new Diagnostics.Row("whatsapp_mine").chars(x.text.length()).log();
                    });
                }
            }
            if (msgs.isEmpty()) return;
            String shortcut = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O ? n.getShortcutId() : null;
            Incoming first = msgs.get(0);
            String chatKey = chatKey(sbn.getPackageName(), shortcut, sbn.getTag(), first.chat.isEmpty() ? first.sender : first.chat);
            for (Incoming m : msgs) m.key = chatKey;
            // mr43: WhatsApp's own reply action, so a reviewed Marathi reply can be sent from our notification
            // mr78: kept per WhatsApp chat id, not per display name
            ReplyFlow.rememberWhatsAppReply(n, chatKey);
            synchronized (sbnKeys) {   // mr92
                sbnKeys.put(chatKey, sbn.getKey());
            }
            for (Incoming m : msgs) {   // mr87: History's Reply finds the chat by the names it shows
                ReplyFlow.rememberChatName(m.chat, chatKey);
                if (!m.group) ReplyFlow.rememberChatName(m.sender, chatKey);
            }
            // mr39: voice notes remembered (sender, time, length) so a shared one can be filed in its chat
            for (Incoming m : msgs) {
                int sec = VoiceNotes.seconds(m.text);
                if (sec > 0) VoiceNotes.seen(this, m.sender, m.chat, m.time > 0 ? m.time : sbn.getPostTime(), sec);
            }
            if (!prefs.getBoolean(PREF_ON, false)) return;
            List<String> allowed = contacts(prefs);
            // family version: a Marathi speaker gets English messages translated (and replies in Marathi)
            final boolean marathiUser = nie.translator.rtranslator.family.MyLanguage.isMarathi(this);
            final boolean groupsOn = prefs.getBoolean(PREF_GROUPS, false);
            for (Incoming m : msgs) {
                if (m.group && !groupsOn && !allowedChat(allowed, m.chat)) continue;   // mr56: busy groups (forwards) stay out
                if (!allowed.isEmpty() && !allowedSender(allowed, m.sender, m.chat)) continue;
                if (!worth(m.text, marathiUser)) continue;
                String key = (m.chat + "\u001f" + m.sender + "\u001f" + m.time + "\u001f" + m.text.hashCode());
                if (!markDone(prefs, key)) continue;
                // mr92 (review of mr91): a re-post is the SAME message: same sender, text and WhatsApp time (WhatsApp
                // re-posts it under a changed chat title). The same words sent again later have a new time: translated.
                String why = repeatOf(prefs, repeatKey(m.sender, m.text, m.time), key, System.currentTimeMillis(), m.time > 0);
                if (why != null) {
                    new Diagnostics.Row("notification_translation").note("repeat skipped: " + why).log();
                    continue;
                }
                worker.execute(() -> translateAndShow(m));
            }
        } catch (Throwable t) {
            Log.w("NotifyTranslate", "could not read a notification", t);
        }
    }

    /** mr86: two info parts, blank ones left out. */
    static String join(String a, String b) {
        a = a == null ? "" : a.trim();
        b = b == null ? "" : b.trim();
        return a.isEmpty() ? b : b.isEmpty() ? a : a + "\n" + b;
    }

    static final class Incoming {
        String chat = "", sender = "", text = "";
        String key = "";   // mr78: chatKey(): WhatsApp's own id for the chat when it gives one
        long time;
        boolean group;   // mr56
        boolean mine;   // mr105: my own line, which WhatsApp lists between theirs (no sender)
    }

    /** The messages in a WhatsApp notification (MessagingStyle when present, else title + text). */
    private static List<Incoming> read(Notification n) {
        List<Incoming> out = new ArrayList<>();
        Bundle ex = n.extras;
        if (ex == null) return out;
        CharSequence convTitle = ex.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE);
        CharSequence title = ex.getCharSequence(Notification.EXTRA_TITLE);
        String chat = convTitle != null ? convTitle.toString() : (title != null ? title.toString() : "");
        chat = chat.replaceAll("\\s*\\(\\d+ (messages|new messages)\\)$", "").trim();
        final boolean group = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                ? isGroup(ex.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false), null)
                : isGroup(false, convTitle);
        Parcelable[] arr = ex.getParcelableArray(Notification.EXTRA_MESSAGES);
        if (arr != null && arr.length > 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            List<Notification.MessagingStyle.Message> ms = Notification.MessagingStyle.Message.getMessagesFromBundleArray(arr);
            // only the newest few: older ones were seen in earlier notifications
            for (int i = Math.max(0, ms.size() - 8); i < ms.size(); i++) {
                Notification.MessagingStyle.Message m = ms.get(i);
                if (m.getText() == null) continue;
                Incoming in = new Incoming();
                in.chat = chat;
                in.group = group;
                CharSequence s = m.getSenderPerson() != null ? m.getSenderPerson().getName() : null;
                in.sender = s != null ? s.toString() : chat;
                in.text = m.getText().toString().trim();
                in.time = m.getTimestamp();
                if (s == null && m.getSenderPerson() == null && m.getSender() == null) in.mine = true;   // own messages have no sender
                out.add(in);
            }
            return out;
        }
        CharSequence text = ex.getCharSequence(Notification.EXTRA_TEXT);
        if (text == null || title == null) return out;
        Incoming in = new Incoming();
        in.chat = chat;
        in.group = group;
        in.sender = title.toString();
        in.text = text.toString().trim();
        in.time = n.when;
        out.add(in);
        return out;
    }

    /** the owner's side: text messages mostly in Marathi; not voice notes, photos, deleted messages or summaries. */
    static boolean worth(String text) {
        return worth(text, false);
    }

    /** mr105: my own line is kept in History unless it's a media placeholder or a summary. Pure, for tests. */
    static boolean mineWorth(String text) {
        if (text == null || text.trim().isEmpty()) return false;
        String t = text.trim();
        if (t.matches("(?s)^(🎤|📷|🎥|📄|📎|📍|👤).*")) return false;
        return !t.matches("(?i).*\\b(new messages|messages from \\d+ chats)\\b.*");
    }

    /**
     * Family version: for a Marathi speaker ("My language" Marathi) the other way round: messages
     * mostly in English (at least two Latin-letter words, not mostly Devanagari).
     */
    static boolean worth(String text, boolean marathiUser) {
        if (text == null || text.trim().isEmpty()) return false;
        String t = text.trim();
        if (t.matches("(?s)^(🎤|📷|🎥|📄|📎|📍|👤).*")) return false;   // media placeholders
        if (t.matches("(?i).*\\b(new messages|messages from \\d+ chats)\\b.*")) return false;
        if (!marathiUser) return ChatTranslate.mostlyMarathi(t);
        if (ChatTranslate.mostlyMarathi(t)) return false;
        int words = 0;
        for (String w : t.split("\\s+")) if (w.matches("(?s).*[A-Za-z]{2,}.*")) words++;
        return words >= 2;
    }

    private static List<String> contacts(SharedPreferences prefs) {
        List<String> out = new ArrayList<>();
        for (String s : prefs.getString(PREF_CONTACTS, "").split("[,\\n]")) {
            if (!s.trim().isEmpty()) out.add(s.trim().toLowerCase(Locale.ROOT));
        }
        return out;
    }

    /**
     * mr56: a group chat. Android 9+: the MessagingStyle group flag WhatsApp sets. Older Android has no
     * flag, so a conversation title (WhatsApp gives one only to groups) is taken instead. Pure, for tests.
     */
    static boolean isGroup(boolean groupFlag, CharSequence conversationTitle) {
        return groupFlag || (conversationTitle != null && conversationTitle.toString().trim().length() > 0);
    }

    /** mr56: the chat's own name (a group's name) is in the contact list. */
    static boolean allowedChat(List<String> allowed, String chat) {
        String c = (chat == null ? "" : chat).toLowerCase(Locale.ROOT);
        if (c.isEmpty()) return false;
        for (String a : allowed) if (c.contains(a)) return true;
        return false;
    }

    /** A listed name matches the sender or the chat when it is contained in it ("Ravi" in "Ravi Patil"). */
    static boolean allowedSender(List<String> allowed, String sender, String chat) {
        String s = (sender == null ? "" : sender).toLowerCase(Locale.ROOT), c = (chat == null ? "" : chat).toLowerCase(Locale.ROOT);
        for (String a : allowed) if (s.contains(a) || c.contains(a)) return true;
        return false;
    }

    /**
     * mr84: null for a message not seen in the last REPEAT_MS; otherwise which part of the old key changed (for the
     * logs). Either way remembers it now.
     */
    /** mr92: what makes two notifications the same message. Pure, for tests. */
    static String repeatKey(String sender, String text, long time) {
        return (sender == null ? "" : sender) + "\u001f" + (text == null ? "" : text).hashCode() + "\u001f" + time;
    }

    /** mr92: no WhatsApp time on the message: only a re-post within a couple of minutes counts as the same one. */
    static final long REPEAT_NO_TIME_MS = 2 * 60 * 1000L;

    /** mr92: hasTime = the key includes WhatsApp's own message time. Pure, for tests. */
    static boolean isRepeat(long seenAt, long now, boolean hasTime) {
        return seenAt > 0 && now >= seenAt && now - seenAt < (hasTime ? REPEAT_MS : REPEAT_NO_TIME_MS);
    }

    private synchronized String repeatOf(SharedPreferences prefs, String repeatKey, String fullKey, long now, boolean hasTime) {
        if (seen == null) {
            seen = new java.util.LinkedHashMap<>();
            for (String line : prefs.getString(PREF_SEEN, "").split("\n")) {
                int t = line.indexOf('\u001e');
                if (t > 0) seen.put(line.substring(0, t), line.substring(t + 1));
            }
        }
        String old = seen.remove(repeatKey);
        String why = null;
        if (old != null) {
            int t = old.indexOf('\u001e');
            long at = 0;
            try {
                at = Long.parseLong(t > 0 ? old.substring(0, t) : old);
            } catch (NumberFormatException ignored) {
            }
            if (isRepeat(at, now, hasTime)) why = changed(t > 0 ? old.substring(t + 1) : "", fullKey);
        }
        seen.put(repeatKey, now + "\u001e" + fullKey);
        while (seen.size() > KEEP_KEYS) seen.remove(seen.keySet().iterator().next());
        StringBuilder b = new StringBuilder();
        for (java.util.Map.Entry<String, String> e : seen.entrySet()) b.append(e.getKey()).append('\u001e').append(e.getValue()).append('\n');
        prefs.edit().putString(PREF_SEEN, b.toString()).apply();
        return why;
    }

    /** mr84: seen at seenAt, so a repeat now? Pure, for tests. */
    static boolean isRepeat(long seenAt, long now) {
        return seenAt > 0 && now >= seenAt && now - seenAt < REPEAT_MS;
    }

    /** mr84: which fields of the dedupe key (chat, sender, time, text) differ. Pure, for tests. No message text. */
    static String changed(String oldKey, String newKey) {
        String[] a = oldKey.split("\u001f", -1), b = newKey.split("\u001f", -1);
        String[] names = {"chat", "sender", "time", "text"};
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < names.length; i++) {
            String x = i < a.length ? a[i] : "", y = i < b.length ? b[i] : "";
            if (!x.equals(y)) out.append(out.length() == 0 ? "" : ",").append(names[i]);
        }
        return out.length() == 0 ? "same" : out.toString();
    }

    private synchronized boolean markDone(SharedPreferences prefs, String key) {
        if (done == null) {
            done = new LinkedHashSet<>();
            for (String k : prefs.getString(PREF_DONE, "").split("\n")) if (!k.isEmpty()) done.add(k);
        }
        if (!done.add(key)) return false;
        while (done.size() > KEEP_KEYS) done.remove(done.iterator().next());
        prefs.edit().putString(PREF_DONE, android.text.TextUtils.join("\n", done)).apply();
        return true;
    }

    private void translateAndShow(Incoming m) {
        long start = SystemClock.elapsedRealtime();
        // mr43: Claude mode routing (offline first for easy lines; Claude for hard ones when online)
        List<String> earlier = new ArrayList<>();
        try {
            earlier = RecentMessages.recent(m.key, 6);
        } catch (Throwable ignored) {
        }
        final boolean marathiUser = nie.translator.rtranslator.family.MyLanguage.isMarathi(this);
        final CharSequence[] shownEntry = new CharSequence[1];
        final Context app = getApplicationContext();
        // held until the line is in History and shown, so a fast late answer waits for it
        synchronized (shownEntry) {
        // mr71: known typing slips fixed before translating (offline benefits most); the notification still shows the original
        final String fixedText = nie.translator.rtranslator.culture.AsrFixes.applyTyped(this, m.text, marathiUser ? "en" : "mr");
        nie.translator.rtranslator.cloud.Router.Routed r = nie.translator.rtranslator.cloud.Router.translateIncoming(this, fixedText, !marathiUser, earlier, m.sender, m.chat,
                late -> {   // mr68: slow signal: the offline line was shown first; swap in Claude's when it gets through
                    synchronized (shownEntry) {
                        nie.translator.rtranslator.tools.History.upgrade(app, late.id, m.text, late.text, "WhatsApp from " + m.sender + " · Claude (late)", late.extras(),
                                nie.translator.rtranslator.tools.BackCheck.note(app, late.text, late.offline));   // mr86
                        if (shownEntry[0] != null) show(m, late, shownEntry[0]);
                    }
                });
        if (r.text.isEmpty()) {
            new Diagnostics.Row("notification_translation").note("failed: no translation").log();
            return;
        }
        long ms = SystemClock.elapsedRealtime() - start;
        new Diagnostics.Row("notification_translation").engine(r.route.equals("claude") ? r.model : "IndicTrans2").workMs(ms).chars(m.text.length()).log();
        RecentMessages.add(m.key, (m.sender.isEmpty() ? "" : m.sender + ": ") + m.text);
        nie.translator.rtranslator.tools.History.add(this, r.id, marathiUser ? "en" : "mr", marathiUser ? "mr" : "en", m.text, r.text, "WhatsApp from " + m.sender + " · "
                + (r.route.equals("claude") ? "Claude" : r.unsure() ? "offline, check carefully" : "offline"),
                join(r.route.equals("claude") ? nie.translator.rtranslator.tools.BackCheck.note(this, r.text, r.offline) : "", r.extras()), r.unsure(),
                m.chat.isEmpty() ? m.sender : m.chat);   // mr46; mr86 check; mr105 chat (groups were split by sender)
        shownEntry[0] = show(m, r, null);
        }
    }

    /**
     * Posts (or updates) the chat's notification. replace != null (mr68): Claude's late version takes the
     * place of that earlier entry, quietly, only while the notification is still showing.
     * Returns the entry shown, or null.
     */
    private CharSequence show(Incoming m, nie.translator.rtranslator.cloud.Router.Routed r, CharSequence replace) {
        String english = r.text;
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return null;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, nie.translator.rtranslator.family.MyLanguage.str(this, R.string.notify_channel), NotificationManager.IMPORTANCE_DEFAULT);
            ch.setDescription(nie.translator.rtranslator.family.MyLanguage.str(this, R.string.notify_channel_desc));
            ch.setSound(null, null);   // WhatsApp already made a sound
            nm.createNotificationChannel(ch);
        }
        Intent open = getPackageManager().getLaunchIntentForPackage("com.whatsapp");
        if (open == null) open = getPackageManager().getLaunchIntentForPackage(getPackageName());
        PendingIntent pi = open == null ? null : PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        String who = m.sender.isEmpty() ? m.chat : (m.chat.isEmpty() || m.chat.equals(m.sender) ? m.sender
                : nie.translator.rtranslator.family.MyLanguage.str(this, R.string.notify_sender_in_chat, m.sender, m.chat));
        // mr82 (owner 12-13): one tidy pair per message: the translation, then the original under it,
        // smaller and grey. No "Claude" line per message; only a line that needed Claude but got the offline version
        // is marked (amber, with the unsure note as the subtext). Claude's flags stay, small, under the pair.
        CharSequence shown = english;
        String tag = r.unsure() ? r.unsureNote(this) : "";
        if (r.unsure()) {
            android.text.SpannableString sp = new android.text.SpannableString("⚠ " + english);
            sp.setSpan(new android.text.style.ForegroundColorSpan(nie.translator.rtranslator.cloud.Router.UNSURE_COLOR), 0, sp.length(), 0);
            shown = sp;
        }
        android.text.SpannableStringBuilder one = new android.text.SpannableStringBuilder();
        if (m.group && !m.sender.isEmpty()) {   // in a group, say who wrote each message
            one.append(m.sender).append(": ");
            one.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, one.length(), 0);
        }
        one.append(shown);
        appendSmall(one, m.text);
        if (!r.flags.isEmpty()) appendSmall(one, "🚩 " + android.text.TextUtils.join(" · ", r.flags));
        // mr53: one notification per chat. A new message updates it; once it's swiped away or replied to, it starts fresh.
        String chatName = m.chat.isEmpty() ? m.sender : m.chat;
        int id = chatId(m.key);
        java.util.ArrayDeque<CharSequence> recent;
        synchronized (perChat) {
            recent = perChat.get(m.key);
            if (replace != null) {
                // mr68: swap the entry in place; if it was swiped away or pushed out, History has Claude's version
                if (recent == null || !isShowing(nm, id) || !recent.contains(replace)) return null;
                java.util.ArrayDeque<CharSequence> swapped = new java.util.ArrayDeque<>();
                for (CharSequence c : recent) swapped.addLast(c == replace ? one : c);
                recent.clear();
                recent.addAll(swapped);
            } else {
                if (recent == null || !isShowing(nm, id)) {
                    recent = new java.util.ArrayDeque<>();
                    perChat.put(m.key, recent);
                }
                recent.addLast(one);
                while (recent.size() > KEEP_PER_CHAT) recent.removeFirst();
            }
        }
        android.text.SpannableStringBuilder big = new android.text.SpannableStringBuilder();
        for (CharSequence c : recent) {
            if (big.length() > 0) big.append("\n\n");
            big.append(c);
        }
        NotificationCompat.Builder b = new NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.mic_icon)
                .setContentTitle(who)
                .setContentText(shown)
                .setSubText(tag.isEmpty() ? null : tag)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(big))
                .setGroup("rt_whatsapp")
                .setAutoCancel(true)
                .setOnlyAlertOnce(true);
        if (pi != null) b.setContentIntent(pi);
        // mr43: "Reply in English": the Marathi comes back for review before anything is sent
        b.addAction(ReplyFlow.replyAction(this, chatName, m.key, id));
        // mr92: speak the reply with Gappa's own speech model (the keyboard may have no voice typing for this language)
        android.content.Intent speak = new android.content.Intent(this, nie.translator.rtranslator.tools.TranscriptActivity.class)
                .putExtra(nie.translator.rtranslator.tools.TranscriptActivity.EXTRA_SPEAK_REPLY, chatName)
                .setData(android.net.Uri.parse("gappa-speak://" + id))
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK | android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP | android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP);
        b.addAction(new NotificationCompat.Action(R.drawable.mic_icon,
                nie.translator.rtranslator.family.MyLanguage.pick(this, "🎤 Speak reply", "🎤 बोलून उत्तर द्या"),
                android.app.PendingIntent.getActivity(this, id + 60000, speak, android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_IMMUTABLE)));
        if (recent.size() > 1) b.setNumber(recent.size());
        nm.notify(id, b.build());
        return one;
    }
}

/*
 * RTranslator Marathi (mr43): reply to a WhatsApp message from our translation notification.
 *
 * 1. "Reply in English" on the translation: the owner types (or dictates with the keyboard mic) English.
 * 2. The app makes the Marathi (offline for easy lines, Claude for harder ones when Claude mode is on)
 *    and shows it in a review notification, with the English back-check underneath.
 * 3. "Send" puts the Marathi into WhatsApp's own reply action for that chat (as if typed in WhatsApp's
 *    notification); "Change" lets him type the English again. Nothing is sent without "Send".
 *
 * WhatsApp's reply action is only known while its notification is around and this app is running; if
 * it is gone, "Send" copies the Marathi and opens WhatsApp instead.
 *
 * Licensed under the Apache License, Version 2.0.
 */

package nie.translator.rtranslator.notify;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.text.SpannableString;
import android.text.style.ForegroundColorSpan;
import android.widget.Toast;

import androidx.core.app.NotificationCompat;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import nie.translator.rtranslator.R;
import nie.translator.rtranslator.chats.ChatTranslate;
import nie.translator.rtranslator.cloud.Router;
import nie.translator.rtranslator.family.MyLanguage;
import nie.translator.rtranslator.tools.Diagnostics;

public class ReplyFlow extends BroadcastReceiver {
    static final String ACTION_REPLY = "nie.translator.rtranslator.marathi.REPLY";
    static final String ACTION_SEND = "nie.translator.rtranslator.marathi.SEND";
    static final String EXTRA_CHAT = "chat";
    static final String EXTRA_KEY = "chatKey";   // mr78: WhatsApp's own id for the chat (see WhatsAppNotificationService.chatKey)
    static final String EXTRA_ID = "notifId";
    static final String EXTRA_VERSION = "version";   // mr77: which review version the Send button belongs to
    static final String EXTRA_DRAFT = "draft";       // mr92: which draft (a new one each time a reply is typed)
    static final String KEY_TEXT = "english";
    private static final String CHANNEL = "whatsapp_replies";
    private static final ExecutorService worker = Executors.newSingleThreadExecutor();

    /** WhatsApp's reply action per chat (mr78: per chat key, no longer per lower-case name), from its latest notification. */
    private static final Map<String, Notification.Action> whatsAppReply = new HashMap<>();

    /** A reply waiting for review, per notification id. */
    private static final class Pending {
        /** mr92 (review of mr91): unique per typed reply, so a Send from an earlier draft (also version 0) never sends this one. */
        final long draft = nextDraft();
        String chat, english;
        String key;         // mr78: the chat the reply goes to
        Router.Routed routed;
        int version;        // mr77: goes up each time the shown translation changes
        boolean updated;    // mr77: Claude's version replaced the one first shown
        String back = "";   // the latest back-translation, for showing the review again
    }

    /** mr77: Send counts only for the exact version that was on screen. Pure, for tests. */
    static boolean sendMatches(int shownVersion, int currentVersion) {
        return shownVersion >= 0 && shownVersion == currentVersion;
    }

    /** mr92: the same draft AND the same version of it. Pure, for tests. */
    static boolean sendMatches(long shownDraft, int shownVersion, long draft, int currentVersion) {
        return shownDraft > 0 && shownDraft == draft && sendMatches(shownVersion, currentVersion);
    }

    private static long lastDraft = 0;

    private static synchronized long nextDraft() {
        lastDraft = Math.max(lastDraft + 1, System.currentTimeMillis());
        return lastDraft;
    }

    private static final Map<Integer, Pending> pending = new HashMap<>();
    /** mr92: replies still translating, per notification id (guarded by pending). */
    private static final Map<Integer, Object> starting = new HashMap<>();

    /**
     * mr91 (owner 12-13): History shows the same draft in the app.
     * shown() runs on a background thread each time the draft changes (text "" = translation failed).
     */
    public interface Watcher {
        void shown(long draft, int version, String text, String back, String note);
    }

    private static final Map<Integer, Watcher> watchers = new HashMap<>();

    public static void watch(int id, Watcher w) {
        synchronized (watchers) {
            if (w == null) watchers.remove(id);
            else watchers.put(id, w);
        }
    }

    private static void tellWatcher(int id, long draft, int version, String text, String back, String note) {
        Watcher w;
        synchronized (watchers) {
            w = watchers.get(id);
        }
        if (w != null) try {
            w.shown(draft, version, text, back, note);
        } catch (Throwable ignored) {
        }
    }

    /** mr91: Send from History's in-app draft; only the version that was on screen (like the notification's Send). */
    public static boolean sendFromApp(Context c, int id, long draft, int version) {
        Pending p;
        synchronized (pending) {
            p = pending.get(id);
            if (p == null || !sendMatches(draft, version, p.draft, p.version)) return false;
            pending.remove(id);
        }
        if (p.routed == null || p.routed.text.isEmpty()) return false;
        send(c.getApplicationContext(), id, p);
        return true;
    }

    /**
     * mr92 (review of mr91): Cancel (or Edit) in History: that draft is dropped, its notification goes, and a late
     * Claude version or re-check for it changes nothing. Only that draft: a newer one for the same chat stays.
     */
    public static void cancel(Context c, int id, long draft) {
        boolean dropped = false;
        synchronized (pending) {
            Pending p = pending.get(id);
            if (p != null && (draft <= 0 || p.draft == draft)) {
                pending.remove(id);
                dropped = true;
            }
            if (draft <= 0) starting.remove(id);   // cancelled before its first draft was ready
        }
        watch(id, null);
        if (dropped || draft <= 0) {
            NotificationManager nm = manager(c);
            if (nm != null) nm.cancel(id);
        }
    }

    static void rememberWhatsAppReply(Notification n, String key) {
        if (n == null || n.actions == null || key == null || key.isEmpty()) return;
        for (Notification.Action a : n.actions) {
            RemoteInput[] in = a.getRemoteInputs();
            if (in != null && in.length > 0 && a.actionIntent != null) {
                synchronized (whatsAppReply) {
                    whatsAppReply.put(key, a);
                }
                return;
            }
        }
    }

    /** "Reply in English" for a translation notification ("Reply in Marathi" when My language is Marathi). */
    static NotificationCompat.Action replyAction(Context context, String chat, String key, int notifId) {
        Intent i = new Intent(context, ReplyFlow.class).setAction(ACTION_REPLY).putExtra(EXTRA_CHAT, chat).putExtra(EXTRA_KEY, key).putExtra(EXTRA_ID, notifId);
        PendingIntent pi = PendingIntent.getBroadcast(context, notifId, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
        String label = MyLanguage.str(context, MyLanguage.isMarathi(context) ? R.string.reply_in_marathi : R.string.reply_in_english);
        androidx.core.app.RemoteInput ri = new androidx.core.app.RemoteInput.Builder(KEY_TEXT).setLabel(label).build();
        return new NotificationCompat.Action.Builder(R.drawable.mic_icon, label, pi).addRemoteInput(ri).setAllowGeneratedReplies(false).build();
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) return;
        final Context app = context.getApplicationContext();
        final int id = intent.getIntExtra(EXTRA_ID, 0);
        final String chat = intent.getStringExtra(EXTRA_CHAT);
        final String key = intent.getStringExtra(EXTRA_KEY);
        if (ACTION_REPLY.equals(intent.getAction())) {
            Bundle results = RemoteInput.getResultsFromIntent(intent);
            CharSequence typed = results == null ? null : results.getCharSequence(KEY_TEXT);
            if (typed == null || typed.toString().trim().isEmpty()) return;
            final String english = typed.toString().trim();
            final PendingResult async = goAsync();
            startReply(app, id, chat, key, english, async::finish);
        } else if (ACTION_SEND.equals(intent.getAction())) {
            // mr77 (review of mr75): send only the version the person saw. If Claude's version replaced it in the
            // meantime, nothing is sent and the new version is shown to check.
            final int shown = intent.getIntExtra(EXTRA_VERSION, -1);
            final long shownDraft = intent.getLongExtra(EXTRA_DRAFT, -1);
            Pending p;
            boolean stale = false;
            synchronized (pending) {
                p = pending.get(id);
                if (p != null) {
                    if (sendMatches(shownDraft, shown, p.draft, p.version)) pending.remove(id);
                    else stale = true;
                }
            }
            if (p == null || p.routed.text.isEmpty()) return;
            if (stale) {
                new Diagnostics.Row("whatsapp_reply").note("send held: " + (shownDraft == p.draft ? "version " + shown + " shown, now " + p.version : "an earlier draft's Send")).log();
                showReview(app, id, p, "");
                return;
            }
            send(app, id, p);
        }
    }

    /**
     * The typed reply: translate, then show it for review with Send (mr43). Also used by History's Reply button (mr87).
     * done runs when the first draft is up.
     */
    static void startReply(final Context app, final int id, final String chat, final String key, final String english, final Runnable done) {
        final Object token = new Object();
        synchronized (pending) {
            pending.remove(id);   // mr92: a new reply to this chat replaces the earlier draft now, not when the new one is ready
            starting.put(id, token);
        }
        showWorking(app, id, chat, english);
        worker.execute(() -> {
            try {
                List<String> earlier = RecentMessages.recent(key, 6);
                // family version: a Marathi speaker types Marathi and it goes out in English
                boolean marathiUser = MyLanguage.isMarathi(app);
                String me = nie.translator.rtranslator.family.Me.asSender(app);   // mr64: this phone's owner, never a fixed name
                final Pending p = new Pending();
                // held until the first draft is up, so a fast late answer from Claude waits for it
                synchronized (p) {
                    Router.Routed r = Router.translate(app, english, marathiUser, earlier, me, chat, late -> {
                        // mr68: slow signal: the offline draft was shown for review first; Claude's replaces it if not sent yet
                        String back2 = "";
                        try {
                            back2 = late.text.isEmpty() ? "" : ChatTranslate.translate(app, late.text, !marathiUser);
                        } catch (Throwable ignored) {
                        }
                        synchronized (p) {
                            synchronized (pending) {
                                if (pending.get(id) != p) return;   // already sent or replaced
                                p.routed = late;
                                p.version++;    // mr77: a Send tapped on the earlier version no longer sends
                                p.updated = true;
                                p.back = back2;   // mr84: never show the earlier version's check under Claude's text
                            }
                            showReview(app, id, p, back2);
                        }
                    });
                    String back = "";
                    try {
                        back = r.text.isEmpty() ? "" : ChatTranslate.translate(app, r.text, !marathiUser);
                    } catch (Throwable ignored) {
                    }
                    p.chat = chat;
                    p.key = key;
                    p.english = english;
                    p.routed = r;
                    synchronized (pending) {
                        if (starting.get(id) != token) {   // mr92: cancelled, or replaced by a newer reply, while translating
                            NotificationManager nm0 = manager(app);
                            if (nm0 != null && !starting.containsKey(id)) nm0.cancel(id);
                            return;
                        }
                        starting.remove(id);
                        pending.put(id, p);
                    }
                    showReview(app, id, p, back);
                }
            } finally {
                if (done != null) done.run();
            }
        });
    }

    /**
     * mr91: Claude re-checked an offline reply draft when the network returned (cloud/Recheck). If that reply is still
     * waiting for Send, Claude's version replaces it, with a fresh "It says" check; a Send tapped on the old one holds.
     */
    public static void recheckArrived(final Context app, final String mid, final String english, final Router.Routed claude) {
        if (claude == null || claude.text.isEmpty()) return;
        final boolean marathiUser = MyLanguage.isMarathi(app);
        int id = 0;
        Pending p = null;
        synchronized (pending) {
            for (Map.Entry<Integer, Pending> e : pending.entrySet()) {
                Pending x = e.getValue();
                // mr92 (review of mr91): this exact message by its id; by text only for a line queued before mr92
                boolean same = mid != null && !mid.isEmpty() ? mid.equals(x.routed == null ? null : x.routed.id)
                        : english != null && english.trim().equals(x.english);
                if (x.routed != null && x.routed.unsure() && same) {
                    id = e.getKey();
                    p = x;
                }
            }
        }
        if (p == null) return;
        String back = "";
        try {
            back = ChatTranslate.translate(app, claude.text, !marathiUser);
        } catch (Throwable ignored) {
        }
        synchronized (p) {
            synchronized (pending) {
                if (pending.get(id) != p) return;
                p.routed = claude;
                p.version++;
                p.updated = true;
                p.back = back;
            }
            showReview(app, id, p, back);
        }
    }

    // mr87: History knows a chat only by its name. The newest WhatsApp chat key seen under that name; "" when two
    // different chats share the name (then a History reply is copied, never sent to a guess).
    private static final Map<String, String> keyByName = new java.util.LinkedHashMap<String, String>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String> e) {
            return size() > 200;
        }
    };

    /** mr88: a reply for this notification id is waiting for Send (so it isn't cleared under the person). */
    static boolean isPending(int id) {
        synchronized (pending) {
            return pending.get(id) != null;
        }
    }

    static void rememberChatName(String name, String key) {
        if (name == null || name.trim().isEmpty() || key == null || key.isEmpty()) return;
        synchronized (keyByName) {
            String old = keyByName.get(name.trim());
            keyByName.put(name.trim(), old == null || old.equals(key) ? key : "");
        }
    }

    /** mr87: History's Reply button. Same review-then-Send flow as the notification's "Reply in English". */
    public static int replyFromHistory(Context c, String chatName, String typed) {
        return replyFromHistory(c, chatName, typed, null);
    }

    /** mr91: w sees each draft (History shows it in the app). Returns the reply's id. */
    public static int replyFromHistory(Context c, String chatName, String typed, Watcher w) {
        if (typed == null || typed.trim().isEmpty()) return 0;
        String key;
        synchronized (keyByName) {
            key = keyByName.get(chatName == null ? "" : chatName.trim());
        }
        if (key == null) key = "";
        int id = key.isEmpty() ? 7399 : WhatsAppNotificationService.chatId(key);
        Context app = c.getApplicationContext();
        watch(id, w);
        startReply(app, id, chatName, key, typed.trim(), null);
        return id;
    }

    private static NotificationManager manager(Context c) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, MyLanguage.str(c, R.string.reply_channel), NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription(MyLanguage.str(c, R.string.reply_channel_desc));
            ch.setSound(null, null);
            nm.createNotificationChannel(ch);
        }
        return nm;
    }

    private static void showWorking(Context c, int id, String chat, String english) {
        NotificationManager nm = manager(c);
        if (nm == null) return;
        nm.notify(id, new NotificationCompat.Builder(c, CHANNEL).setSmallIcon(R.drawable.mic_icon)
                .setContentTitle(MyLanguage.str(c, R.string.reply_to, chat)).setContentText(MyLanguage.str(c, R.string.reply_translating, english))
                .setOnlyAlertOnce(true).setProgress(0, 0, true).build());
    }

    private static void showReview(Context c, int id, Pending p, String back) {
        if (back != null && !back.isEmpty()) p.back = back;
        else back = p.back;
        Router.Routed r0 = p.routed;
        StringBuilder note = new StringBuilder();
        if (r0.unsure()) note.append(r0.unsureNote(c));
        if (!r0.flags.isEmpty()) note.append(note.length() > 0 ? "\n" : "").append("🚩 ").append(android.text.TextUtils.join(" · ", r0.flags));
        if (p.updated) note.append(note.length() > 0 ? "\n" : "").append(MyLanguage.str(c, R.string.reply_updated));
        tellWatcher(id, p.draft, p.version, r0.text, back == null ? "" : back, note.toString());
        NotificationManager nm = manager(c);
        if (nm == null) return;
        Router.Routed r = p.routed;
        if (r.text.isEmpty()) {
            nm.notify(id, new NotificationCompat.Builder(c, CHANNEL).setSmallIcon(R.drawable.mic_icon)
                    .setContentTitle(MyLanguage.str(c, R.string.reply_to, p.chat)).setContentText(MyLanguage.str(c, R.string.reply_failed)).setAutoCancel(true).build());
            return;
        }
        CharSequence marathi = r.text;
        if (r.unsure()) {
            SpannableString sp = new SpannableString(r.text);
            sp.setSpan(new ForegroundColorSpan(Router.UNSURE_COLOR), 0, r.text.length(), 0);
            marathi = sp;
        }
        // mr83 (owner 12-13): just the reply to send. No "Claude" label, romanized line or "You wrote"
        // echo. Only a reply that needed Claude but got the offline version says so, and a reply
        // that Claude's late version replaced says "Updated".
        // mr92 (owner 12-14): when the
        // on-device check is there, the notification shows only that, in the typed language, so a long reply fits.
        // The translation itself is what Send sends; History keeps both. No check -> the translation as before.
        boolean hasBack = back != null && !back.isEmpty();
        CharSequence shown = hasBack ? MyLanguage.str(c, R.string.reply_it_says, back) : marathi;
        android.text.SpannableStringBuilder big = new android.text.SpannableStringBuilder(shown);
        if (r.unsure()) big.append("\n").append(r.unsureNote(c));
        if (!r.flags.isEmpty()) big.append("\n🚩 ").append(android.text.TextUtils.join(" · ", r.flags));
        if (p.updated) big.append("\n").append(MyLanguage.str(c, R.string.reply_updated));

        // mr77: the version is in the data too, so each version gets its own PendingIntent (an older notification's
        // button keeps its own version instead of being updated to the newest one)
        Intent send = new Intent(c, ReplyFlow.class).setAction(ACTION_SEND).putExtra(EXTRA_ID, id).putExtra(EXTRA_VERSION, p.version)
                .putExtra(EXTRA_DRAFT, p.draft)
                .setData(android.net.Uri.parse("gappa-reply://" + id + "/" + p.draft + "/" + p.version));
        PendingIntent sendPi = PendingIntent.getBroadcast(c, id + 50000, send, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        nm.notify(id, new NotificationCompat.Builder(c, CHANNEL).setSmallIcon(R.drawable.mic_icon)
                .setContentTitle(MyLanguage.str(c, R.string.reply_check_title, p.chat))
                .setContentText(shown)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(big))
                .setOnlyAlertOnce(true)
                .setContentIntent(editIntent(c, id, p))   // mr92: tap = edit what you wrote (Android's inline box starts empty)
                .addAction(new NotificationCompat.Action(R.drawable.mic_icon, MyLanguage.str(c, R.string.reply_send), sendPi))
                .addAction(replyAction(c, p.chat, p.key, id))   // shown as "Reply in English": type it again
                .build());
    }

    /** mr92 (owner 12-14): opens History's reply box with the English typed so far. */
    private static PendingIntent editIntent(Context c, int id, Pending p) {
        Intent i = new Intent(c, nie.translator.rtranslator.tools.TranscriptActivity.class)
                .putExtra(nie.translator.rtranslator.tools.TranscriptActivity.EXTRA_EDIT_CHAT, p.chat)
                .putExtra(nie.translator.rtranslator.tools.TranscriptActivity.EXTRA_EDIT_TEXT, p.english == null ? "" : p.english)
                .setData(android.net.Uri.parse("gappa-edit://" + id + "/" + p.draft + "/" + p.version))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(c, id + 70000, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** mr84: History info for a sent reply: the on-device back-translation first, then Claude's flags. Pure, for tests. */
    static String replyInfo(String back, String extras) {
        String b = back == null ? "" : back.trim(), e = extras == null ? "" : extras.trim();
        if (b.isEmpty()) return e;
        return ("On-device check: " + b + (e.isEmpty() ? "" : "\n" + e));
    }

    private static void send(Context c, int id, Pending p) {
        String marathi = p.routed.text;
        // mr78 (review of mr75): only straight into WhatsApp when the chat is known by WhatsApp's own id. Known only by
        // its display name (which two chats can share), the reply is copied and WhatsApp opened instead of guessing.
        Notification.Action wa = null;
        if (WhatsAppNotificationService.reliableKey(p.key)) {
            synchronized (whatsAppReply) {
                wa = whatsAppReply.get(p.key);
            }
        } else {
            new Diagnostics.Row("whatsapp_reply").note("no WhatsApp chat id: copied instead of sent").log();
        }
        boolean sent = false;
        if (wa != null) {
            try {
                Intent fill = new Intent();
                Bundle b = new Bundle();
                for (RemoteInput ri : wa.getRemoteInputs()) b.putCharSequence(ri.getResultKey(), marathi);
                RemoteInput.addResultsToIntent(wa.getRemoteInputs(), fill, b);
                wa.actionIntent.send(c, 0, fill);
                sent = true;
            } catch (Throwable e) {
                new Diagnostics.Row("whatsapp_reply").note("send failed: " + e.getClass().getSimpleName()).log();
            }
        }
        NotificationManager nm = manager(c);
        if (sent) {
            if (nm != null) nm.cancel(id);
            WhatsAppNotificationService.clearWhatsApp(p.key);   // mr92: WhatsApp's own notification for the chat too
            nie.translator.rtranslator.tools.Hint.toast(c, "reply_sent", MyLanguage.str(c, R.string.reply_sent, p.chat), Toast.LENGTH_SHORT);   // mr86: first 3 times
        } else {
            ClipboardManager cm = (ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("reply", marathi));
            // Android doesn't let a notification button open an app from here: a tap on this one does
            Intent open = c.getPackageManager().getLaunchIntentForPackage("com.whatsapp");
            PendingIntent pi = open == null ? null : PendingIntent.getActivity(c, id, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            if (nm != null) {
                NotificationCompat.Builder b = new NotificationCompat.Builder(c, CHANNEL).setSmallIcon(R.drawable.mic_icon)
                        .setContentTitle(MyLanguage.str(c, R.string.reply_copied)).setContentText(MyLanguage.str(c, R.string.reply_copied_tap, p.chat))
                        .setAutoCancel(true);
                if (pi != null) b.setContentIntent(pi);
                nm.notify(id, b.build());
            }
        }
        boolean marathiUser = MyLanguage.isMarathi(c);
        nie.translator.rtranslator.tools.History.add(c, p.routed.id, marathiUser ? "mr" : "en", marathiUser ? "en" : "mr", p.english, marathi, "WhatsApp reply to " + p.chat + (sent ? " · sent" : " · copied"),
                replyInfo(p.back, p.routed.extras()), p.routed.unsure(), p.chat);   // mr46; mr84 on-device check kept with it; mr105 chat
        new Diagnostics.Row("whatsapp_reply").engine(p.routed.route).chars(marathi.length()).note(sent ? "sent" : "copied").log();
        RecentMessages.add(p.key, "Me: " + p.english);
    }
}

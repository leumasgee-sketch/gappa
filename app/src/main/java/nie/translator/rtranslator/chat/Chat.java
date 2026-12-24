/*
 * Gappa Chat (mr100, owner 2026-12-18): family messaging inside
 * Gappa. One-on-one chats with everyone approved on the relay's admin page, plus groups people make themselves (no
 * whole-family chat, owner 12-18).
 *
 * The SENDER's phone translates (offline first, Claude when the line is hard, as everywhere in Gappa) and the message
 * travels with the original and its translation, so each reader sees it in their own language with the original under
 * it. The relay keeps a message only until every phone in the chat has it (30 days at most); this phone keeps the
 * history (ChatDb).
 *
 * Until Firebase push is set up, new messages arrive when the app is open (every few seconds in a chat) and from a
 * background check every 15 minutes (Android's minimum for periodic jobs). Licensed under the Apache License, Version 2.0.
 */
package nie.translator.rtranslator.chat;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

import androidx.core.app.NotificationCompat;
import androidx.preference.PreferenceManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import nie.translator.rtranslator.R;
import nie.translator.rtranslator.chats.ChatTranslate;
import nie.translator.rtranslator.cloud.Router;
import nie.translator.rtranslator.family.MyLanguage;
import nie.translator.rtranslator.tools.Diagnostics;

public class Chat extends JobService {

    // mr109 used the (?U) flag here, which Android's regex engine (ICU) rejects: Chat failed to load and the app
    // crashed on open. mr110 spells out the narrow no-break space (U+202F), no-break space and Devanagari digits instead.
    // RULE: no (?U) / UNICODE_CHARACTER_CLASS on Android (JVM unit tests accept it, phones don't).
    private static final String D = "[0-9\\u0966-\\u096f]", S = "[\\s\\u00a0\\u202f]";
    private static final java.util.regex.Pattern WA_HEADER = java.util.regex.Pattern.compile(
            "(?m)^[ \\t\\u00a0\\u202f]*\\[" + D + "{1,4}[/.-]" + D + "{1,2}(?:[/.-]" + D + "{1,4})?,?" + S + "+" + D + "{1,2}[:.]" + D + "{2}(?::" + D + "{2})?"
                    + S + "*(?:[AaPp]\\.?" + S + "?[Mm]\\.?)?\\]" + S + "*[^:\\n]{1,60}:" + S + "*");

    /**
     * mr107 (owner 12-18 log review): text copied from WhatsApp carries "[12/18, 7:37 AM] Name: " at the start of
     * each message, which got translated and sent along. Removes those headers (any date order, 12 or 24 h). Pure.
     */
    public static String stripWhatsAppHeaders(String text) {
        if (text == null) return "";
        return WA_HEADER.matcher(text).replaceAll("");
    }
    static final String PREF_ME = "chatMe", PREF_ME_TIME = "chatMeTime";
    private static final String PREF_CURSOR = "chatCursor:", PREF_READ = "chatRead:", PREF_RECEIPTS = "chatReceipts:";
    // mr109 (review): was 7480, the same id as the offline re-check and the app-update jobs, so one could block another
    private static final int JOB = 7490;
    static final int OLD_SHARED_JOB = 7480;
    private static final String PREF_ACKED = "chatAcked:";
    static final int MAX_TEXT = 4000;   // the relay's limit (relay/chat.js MAX_TEXT)
    private static final String CHANNEL = "gappa_chat";
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    /** mr109 (review): background work for chats; an error (e.g. a full phone) is logged instead of crashing the app. */
    static final java.util.concurrent.Executor io = r -> IO.execute(() -> {
        try {
            r.run();
        } catch (Throwable e) {
            new Diagnostics.Row("chat_fetch").note("background failed: " + e.getClass().getSimpleName()).log();
        }
    });
    /** mr109 (review): translations a sender's phone didn't add, done apart from fetching so they never hold up a notification. */
    private static final ExecutorService TR = Executors.newSingleThreadExecutor();
    private static final java.util.concurrent.atomic.AtomicBoolean syncQueued = new java.util.concurrent.atomic.AtomicBoolean();
    private static final java.util.concurrent.atomic.AtomicBoolean trQueued = new java.util.concurrent.atomic.AtomicBoolean();
    /** Syncs that failed in a row (no network, relay down): the open chat polls less often meanwhile. */
    static volatile int failedSyncs = 0;
    /** mr131: the last try didn't get through (no signal, or the relay was busy); unsent messages go by themselves later. */
    static volatile boolean noLine;
    private static final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    /** The chat on screen right now (its messages count as read and get no notification). */
    static volatile String openChat = null;

    /** A chat from the relay's list. */
    static final class Room {
        String id = "", kind = "direct", name = "", by = "";
        final List<String> members = new ArrayList<>();

        boolean group() {
            return "group".equals(kind);
        }
    }

    // ------------------------------------------------------------------ pure helpers (unit tests)

    /** The other language of the pair. */
    static String other(String lang) {
        return "mr".equals(lang) ? "en" : "mr";
    }

    /** Ticks on my message seq: 0 = not on the relay yet, 1 = sent, 2 = every other member's phone has it, 3 = all read. */
    static int ticks(long seq, String me, List<String> members, JSONObject receipts) {
        if (seq <= 0) return 0;
        boolean delivered = true, read = true;
        int others = 0;
        for (String id : members) {
            if (id.equals(me)) continue;
            others++;
            JSONObject r = receipts == null ? null : receipts.optJSONObject(id);
            long d = r == null ? 0 : r.optLong("d"), rd = r == null ? 0 : r.optLong("r");
            if (d < seq) delivered = false;
            if (rd < seq) read = false;
        }
        if (others == 0) return 1;
        return read ? 3 : delivered ? 2 : 1;
    }

    /**
     * False when every other reader is known to read the language the message is in (two English readers): then
     * nothing is translated and there's nothing to review. Unknown languages (phones before mr100) count as "translate".
     */
    static boolean needsTranslation(String lang, String me, List<String> members, java.util.Map<String, String> langs) {
        for (String id : members) {
            if (id.equals(me)) continue;
            String l = langs.get(id);
            if (l == null || l.isEmpty() || !l.equals(lang)) return true;
        }
        return false;
    }

    static String tickText(int t) {
        return t == 0 ? "🕓" : t == 1 ? "✓" : t == 2 ? "✓✓" : "✓✓ 👁";
    }

    /** A new message id for this phone (relay: 8-64 of A-Z a-z 0-9 _ -). */
    static String newCid() {
        return Long.toString(System.currentTimeMillis(), 36) + "-" + Long.toString(new java.security.SecureRandom().nextLong() & Long.MAX_VALUE, 36);
    }

    static List<Room> parseRooms(JSONObject me) {
        List<Room> out = new ArrayList<>();
        JSONArray a = me == null ? null : me.optJSONArray("chats");
        if (a == null) return out;
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            Room r = new Room();
            r.id = o.optString("id");
            r.kind = o.optString("kind", "direct");
            r.name = o.optString("name");
            r.by = o.optString("by");
            JSONArray m = o.optJSONArray("members");
            if (m != null) for (int k = 0; k < m.length(); k++) r.members.add(m.optString(k));
            if (!r.id.isEmpty()) out.add(r);
        }
        return out;
    }

    // ------------------------------------------------------------------ state

    private static SharedPreferences p(Context c) {
        return PreferenceManager.getDefaultSharedPreferences(c.getApplicationContext());
    }

    static JSONObject me(Context c) {
        try {
            String s = p(c).getString(PREF_ME, "");
            return s == null || s.isEmpty() ? null : new JSONObject(s);
        } catch (Exception e) {
            return null;
        }
    }

    /** This phone has reached Gappa Chat at least once (its person is on the admin page). */
    public static boolean available(Context c) {
        return me(c) != null;
    }

    static String myId(Context c) {
        JSONObject m = me(c);
        return m == null ? "" : m.optJSONObject("me") == null ? "" : m.optJSONObject("me").optString("id");
    }

    static String myLang(Context c) {
        return MyLanguage.isMarathi(c) ? "mr" : "en";
    }

    static List<Room> rooms(Context c) {
        return parseRooms(me(c));
    }

    static Room room(Context c, String id) {
        for (Room r : rooms(c)) if (r.id.equals(id)) return r;
        return null;
    }

    /** Everyone else on the relay: [id, name]. */
    static List<String[]> people(Context c) {
        List<String[]> out = new ArrayList<>();
        JSONObject m = me(c);
        JSONArray a = m == null ? null : m.optJSONArray("members");
        if (a != null) for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null) out.add(new String[]{o.optString("id"), o.optString("name")});
        }
        return out;
    }

    /** Each other member's reading language ("" when their phone hasn't said). */
    static java.util.Map<String, String> langs(Context c) {
        java.util.Map<String, String> out = new java.util.HashMap<>();
        JSONObject m = me(c);
        JSONArray a = m == null ? null : m.optJSONArray("members");
        if (a != null) for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null) out.put(o.optString("id"), o.optString("lang"));
        }
        return out;
    }

    static String nameOf(Context c, String id) {
        if (id.equals(myId(c))) return MyLanguage.pick(c, "You", "तुम्ही");
        for (String[] x : people(c)) if (x[0].equals(id)) return x[1];
        return "?";
    }

    static long cursor(Context c, String chat) {
        return p(c).getLong(PREF_CURSOR + chat, 0);
    }

    static long readMark(Context c, String chat) {
        return p(c).getLong(PREF_READ + chat, 0);
    }

    static JSONObject receipts(Context c, String chat) {
        try {
            return new JSONObject(p(c).getString(PREF_RECEIPTS + chat, "{}"));
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    static int unread(Context c, String chat) {
        return ChatDb.get(c).countAfter(chat, readMark(c, chat));
    }

    static void addListener(Runnable r) {
        listeners.add(r);
    }

    static void removeListener(Runnable r) {
        listeners.remove(r);
    }

    private static void changed() {
        for (Runnable r : listeners) r.run();
    }

    /** Build 8: a call-log line was added on this phone. */
    static void notifyChanged() {
        changed();
    }

    // ------------------------------------------------------------------ talking to the relay

    /** GET /v1/chat/me. Returns the HTTP status (0 = offline). */
    static int refreshMe(Context c) {
        ChatApi.Reply r = ChatApi.get(c, "/v1/chat/me");
        if (r.ok() && r.json.optJSONObject("me") != null) {
            // tell the others which language this phone reads (so same-language chats skip translating)
            String mine = myLang(c);
            if (!mine.equals(r.json.optJSONObject("me").optString("lang"))) {
                try {
                    if (ChatApi.put(c, "/v1/chat/profile", new JSONObject().put("lang", mine)).ok()) r.json.optJSONObject("me").put("lang", mine);
                } catch (Exception ignored) {
                }
            }
            p(c).edit().putString(PREF_ME, r.json.toString()).putLong(PREF_ME_TIME, System.currentTimeMillis()).apply();
            changed();
            LiveLink.roomsChanged(c.getApplicationContext());   // 12-20
        } else if (r.status == 401 || r.status == 403) {
            p(c).edit().remove(PREF_ME).apply();   // not (or no longer) approved / linked
            changed();
        }
        return r.status;
    }

    /**
     * One round: send what's waiting, fetch new messages from every chat, confirm them, notify. Off the main thread.
     * Returns the number of new messages from others.
     */
    static synchronized int sync(Context c) {
        Context app = c.getApplicationContext();
        if (me(app) == null || System.currentTimeMillis() - p(app).getLong(PREF_ME_TIME, 0) > 10 * 60 * 1000L) {
            int s = refreshMe(app);
            if (me(app) == null) return 0;
            if (s == 0) {
                noLine = true;
                return 0;
            }
        }
        sendWaiting(app);
        SetupHelp.tick(app);   // mr131: only while help is on, at most once a minute
        ChatApi.Reply s = ChatApi.get(app, "/v1/chat/sync");
        if (!s.ok()) {
            failedSyncs++;
            if (tryLater(s.status)) noLine = true;
            return 0;
        }
        failedSyncs = 0;
        noLine = false;
        JSONObject last = s.json.optJSONObject("chats");
        if (last == null) return 0;
        int fresh = 0;
        boolean listChanged = false;
        java.util.Iterator<String> it = last.keys();
        while (it.hasNext()) {
            String chat = it.next();
            if (room(app, chat) == null) listChanged = true;   // a group someone just made
            long top = last.optLong(chat);
            long cur = cursor(app, chat);
            boolean open = chat.equals(openChat);
            if (top > cur) fresh += fetch(app, chat, cur);
            else {
                if (open && readMark(app, chat) < cur) ack(app, chat, cur, cur);
                else if (ackedMark(app, chat) < cur) ack(app, chat, cur, readMark(app, chat));   // mr109: an ack that failed earlier
                // mr112: ticks used to move only when the next message arrived (receipts came with fetched messages only)
                // mr113 (review): about my own newest message, not the chat's (their message doesn't need my ticks), and
                // only for a day after it: an unread message is not polled for ever
                if (open) {
                    long mine = ChatDb.get(app).lastMineSeq(chat);
                    if (mine > 0 && ChatDb.get(app).sentWithin(chat, mine, 24 * 3600 * 1000L)
                            && receiptsBehind(mine, myId(app), room(app, chat) == null ? null : room(app, chat).members, receipts(app, chat))) refreshReceipts(app, chat, cur);
                }
            }
        }
        if (fresh > 0) lastActive = android.os.SystemClock.elapsedRealtime();
        if (listChanged) refreshMe(app);
        changed();
        translateLater(app);
        return fresh;
    }

    /** True while some other member hasn't read up to seq (so the ticks in the open chat can still change). */
    static boolean receiptsBehind(long seq, String me, List<String> members, JSONObject receipts) {
        return seq > 0 && members != null && ticks(seq, me, members, receipts) < 3 && members.size() > 1;
    }

    /** mr112: asks the relay for the receipts alone (no messages after the cursor), for the chat that is open. */
    private static void refreshReceipts(Context app, String chat, long cur) {
        ChatApi.Reply r = ChatApi.get(app, "/v1/chat/messages?chat=" + ChatApi.enc(chat) + "&after=" + cur);
        if (r.ok() && r.json.optJSONObject("receipts") != null) p(app).edit().putString(PREF_RECEIPTS + chat, r.json.optJSONObject("receipts").toString()).apply();
    }

    /** mr123: when a chat screen was last opened or a new message last came in (elapsedRealtime). */
    static volatile long lastActive = 0;
    static final long IDLE_MS = 5 * 60_000;

    /**
     * mr123: how often a chat screen asks the relay. With push, or with every live link up, messages arrive by themselves
     * and asking is only a fallback. Without both: often at first, once a minute after five quiet minutes, so a phone
     * left on this screen can't use up the relay's daily limit. (Before: 4 s in a chat, 10 s on Chats, for ever.)
     */
    static long screenPoll(boolean chatOpen, boolean arrives, long idleMs) {
        if (arrives) return chatOpen ? 30_000 : 60_000;
        if (idleMs >= IDLE_MS) return 60_000;
        return chatOpen ? 4_000 : 10_000;
    }

    static long screenPoll(Context c, boolean chatOpen) {
        return screenPoll(chatOpen, Push.on(c) || LiveLink.carriesAll(c), android.os.SystemClock.elapsedRealtime() - lastActive);
    }

    /** mr109 (review): one sync at a time; asking again while one is waiting to run does nothing. */
    static void requestSync(Context c) {
        final Context app = c.getApplicationContext();
        if (!syncQueued.compareAndSet(false, true)) return;
        io.execute(() -> {
            syncQueued.set(false);
            sync(app);
        });
    }

    /**
     * mr109 (review): messages the sender's phone couldn't translate get translated here, after they're saved, acked and
     * notified (Claude can take a minute; that used to hold up the notification, or lose the translation if Android
     * stopped the app in between). The list comes from the database, so anything missed is picked up on the next sync.
     */
    static void translateLater(Context c) {
        final Context app = c.getApplicationContext();
        if (!trQueued.compareAndSet(false, true)) return;
        TR.execute(() -> {
            trQueued.set(false);
            try {
                String lang = myLang(app);
                long since = System.currentTimeMillis() - 3L * 24 * 3600 * 1000;
                for (ChatDb.Msg m : ChatDb.get(app).untranslated(lang, since, 10)) {
                    Router.Routed t = Router.translateChatReceived(app, m.text, "mr".equals(m.lang), nameOf(app, m.sender));   // mr114: not a training line
                    if (t == null || t.text == null || t.text.trim().isEmpty()) break;   // offline and no models: next sync
                    ChatDb.get(app).setTranslation(m.row, lang, t.text.trim(), t.route);
                    changed();
                }
            } catch (Throwable e) {
                new Diagnostics.Row("chat_fetch").note("translate failed: " + e.getClass().getSimpleName()).log();
            }
        });
    }

    static long ackedMark(Context c, String chat) {
        return p(c).getLong(PREF_ACKED + chat, 0);
    }

    /**
     * Fetch one chat after its cursor, store, ack, notify. mr109 (review): a message is acked only once it is saved on
     * this phone (a full phone used to ack and lose it), and translating happens afterwards (translateLater).
     */
    static int fetch(Context app, String chat, long after) {
        int fresh = 0;
        String me = myId(app);
        List<ChatDb.Msg> toNotify = new ArrayList<>();
        boolean saveFailed = false;
        for (int page = 0; page < 10 && !saveFailed; page++) {
            ChatApi.Reply r = ChatApi.get(app, "/v1/chat/messages?chat=" + ChatApi.enc(chat) + "&after=" + after);
            if (!r.ok()) break;
            p(app).edit().putString(PREF_RECEIPTS + chat, r.json.optJSONObject("receipts") == null ? "{}" : r.json.optJSONObject("receipts").toString()).apply();
            JSONArray a = r.json.optJSONArray("messages");
            if (a == null) break;   // mr113 (review): not a proper answer: the cursor stays where it is
            if (a.length() == 0) {
                // nothing more for this phone (delivered everywhere, older than 30 days, or from before it joined): move on
                long top = r.json.optLong("last");
                if (top > after) after = top;
                break;
            }
            for (int i = 0; i < a.length(); i++) {
                ChatDb.Msg m = ChatDb.Msg.fromServer(chat, a.optJSONObject(i), me);
                try {
                    if (ChatDb.get(app).putFromServer(m) && !m.mine) {
                        fresh++;
                        toNotify.add(m);
                    }
                } catch (Throwable e) {   // not saved (storage full?): stop here, the relay keeps it for the next try
                    saveFailed = true;
                    new Diagnostics.Row("chat_fetch").note("save failed: " + e.getClass().getSimpleName()).log();
                    break;
                }
                after = Math.max(after, m.seq);
            }
            // mr113 (review M1): the relay now cuts a page at about 1 MB and says "more"; older relays filled 200
            if (!r.json.optBoolean("more") && a.length() < 200) break;
        }
        p(app).edit().putLong(PREF_CURSOR + chat, after).apply();
        boolean open = chat.equals(openChat);
        ack(app, chat, after, open ? after : readMark(app, chat));
        if (!open && !toNotify.isEmpty()) notifyNew(app, chat, toNotify);
        new Diagnostics.Row("chat_fetch").note("new " + fresh + (open ? " open" : "")).log();
        return fresh;
    }

    static void ack(Context app, String chat, long delivered, long read) {
        try {
            JSONObject b = new JSONObject().put("chat", chat).put("delivered", delivered).put("read", read);
            boolean ok = ChatApi.post(app, "/v1/chat/ack", b).ok();
            if (ok && delivered > ackedMark(app, chat)) p(app).edit().putLong(PREF_ACKED + chat, delivered).apply();
            if (ok && read > readMark(app, chat)) {
                p(app).edit().putLong(PREF_READ + chat, read).apply();
                NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
                if (nm != null) cancelNotif(nm, chat);
            }
        } catch (Exception ignored) {
        }
    }

    /** Marks a chat read (it's on screen). Background. */
    static void markRead(Context c, String chat) {
        final Context app = c.getApplicationContext();
        io.execute(() -> {
            long cur = cursor(app, chat);
            if (cur > readMark(app, chat)) ack(app, chat, cur, cur);
        });
    }

    /** Queue my message: stored at once (shown with 🕓), sent in the background. */
    static boolean send(Context c, String chat, String text, String lang, String translation, String via) {
        return send(c, chat, text, lang, translation, via, null);
    }

    /** mr114: training rows (if any) wait under the message id until the relay accepts it (family/ChatTraining). */
    static boolean send(Context c, String chat, String text, String lang, String translation, String via, java.util.List<String[]> training) {
        final Context app = c.getApplicationContext();
        ChatDb.Msg m = new ChatDb.Msg();
        m.chat = chat;
        m.cid = newCid();
        m.sender = myId(app);
        m.mine = true;
        m.lang = lang;
        m.text = text;
        if ("en".equals(lang)) {
            m.en = text;
            m.mr = translation;
        } else {
            m.mr = text;
            m.en = translation;
        }
        m.via = via;
        m.state = ChatDb.SENDING;
        m.time = System.currentTimeMillis();
        try {
            ChatDb.get(app).add(m);
        } catch (Throwable e) {   // mr109 (review): not saved (storage full?): false, so the text stays in the box
            new Diagnostics.Row("chat_send").note("save failed: " + e.getClass().getSimpleName()).log();
            return false;
        }
        nie.translator.rtranslator.family.ChatTraining.stage(m.cid, training);
        changed();
        io.execute(() -> {
            sendWaiting(app);
            changed();
        });
        return true;
    }

    private static void sendWaiting(Context app) {
        for (ChatDb.Msg m : ChatDb.get(app).unsent()) {
            try {
                JSONObject tr = new JSONObject();
                String t = m.otherSide();
                if (t != null && !t.trim().isEmpty()) tr.put(other(m.lang), t);
                JSONObject b = new JSONObject().put("chat", m.chat).put("cid", m.cid).put("kind", "text").put("lang", m.lang)
                        .put("text", m.text).put("tr", tr).put("via", m.via);
                ChatApi.Reply r = ChatApi.post(app, "/v1/chat/send", b);
                if (r.ok() && r.json.optLong("seq") <= 0) {
                    // mr113 (review): "ok" without a message number is not a send; it is tried again (same id, so no double)
                    new Diagnostics.Row("chat_send").note("answer without seq, will retry").log();
                } else if (r.ok()) {
                    ChatDb.get(app).setState(m.row, ChatDb.SENT, r.json.optLong("seq"), r.json.optString("at", null));
                    LateCheck.schedule(app, m.time);   // 12-20: tell me if it's still on one tick an hour later
                    nie.translator.rtranslator.family.ChatTraining.accepted(app, m.cid);   // mr114: only now, and only once
                    new Diagnostics.Row("chat_send").note("ok " + m.via).log();
                } else if (permanent(r.status)) {
                    // mr109 (review): the relay will never take it (too long, chat gone): stop retrying it every round;
                    // it shows "Not sent · tap to try again"
                    ChatDb.get(app).setState(m.row, ChatDb.STUCK, 0, null);
                    new Diagnostics.Row("chat_send").note("refused " + r.status + " " + r.error()).log();
                } else {
                    ChatDb.get(app).setState(m.row, ChatDb.FAILED, 0, null);
                    new Diagnostics.Row("chat_send").note("failed " + (r.status == 0 ? "no connection" : r.status + " " + r.error())).log();
                    // mr131 (weak signal): with Gappa closed the next try was the 3-hour check; now it's the moment
                    // the phone has a network again
                    if (tryLater(r.status)) {
                        noLine = true;
                        retryWhenOnline(app);
                    }
                    return;   // offline, busy or not approved: the rest waits for the next round too
                }
            } catch (Exception e) {
                ChatDb.get(app).setState(m.row, ChatDb.FAILED, 0, null);
            }
        }
    }

    /** mr131: no answer, too slow, too busy or a relay hiccup: worth trying again by itself. Not 401/403. Pure. */
    static boolean tryLater(int status) {
        return status <= 0 || status == 408 || status == 429 || status >= 500;
    }

    /** A refusal that retrying won't fix. Not 401/403 (approval can come back), 408 or 429 (try later). Pure. */
    static boolean permanent(int status) {
        return status >= 400 && status < 500 && status != 401 && status != 403 && status != 408 && status != 429;
    }

    /** POST /v1/chat/group. Returns the new chat id, or null. Background. */
    static String makeGroup(Context c, String name, List<String> members) {
        try {
            JSONArray a = new JSONArray();
            for (String m : members) a.put(m);
            ChatApi.Reply r = ChatApi.post(c, "/v1/chat/group", new JSONObject().put("name", name).put("members", a));
            if (!r.ok()) return null;
            refreshMe(c);
            return r.json.optString("id", null);
        } catch (Exception e) {
            return null;
        }
    }

    /** POST /v1/chat/group/edit. True when the relay took it. Background. */
    static boolean editGroup(Context c, String chat, String name, List<String> add, List<String> remove) {
        try {
            JSONObject b = new JSONObject().put("chat", chat);
            if (name != null) b.put("name", name);
            if (add != null) b.put("add", new JSONArray(add));
            if (remove != null) b.put("remove", new JSONArray(remove));
            boolean ok = ChatApi.post(c, "/v1/chat/group/edit", b).ok();
            refreshMe(c);
            return ok;
        } catch (Exception e) {
            return false;
        }
    }

    // ------------------------------------------------------------------ deleting (mr101)

    /** mr113 (review M5): said out loud, never a delete that half happened. */
    private static void deleteFailed(final Context app) {
        new Diagnostics.Row("chat_delete").note("failed, nothing deleted").log();
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> android.widget.Toast.makeText(app,
                MyLanguage.pick(app, "Couldn't delete (is the phone full?). Nothing was deleted. Try again.", "हटवता आले नाही (फोन भरला आहे का?). काहीही हटवले नाही. पुन्हा प्रयत्न करा."), android.widget.Toast.LENGTH_LONG).show());
    }

    /** Deletes one chat's messages from this phone (the relay already deletes them once delivered). Background. */
    static void deleteChat(Context c, String chat) {
        final Context app = c.getApplicationContext();
        io.execute(() -> {
            int n = ChatDb.get(app).deleteChat(chat);
            if (n < 0) { deleteFailed(app); return; }
            Drafts.forget(app, chat);
            NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) cancelNotif(nm, chat);
            new Diagnostics.Row("chat_delete").note("chat " + n).log();
            changed();
        });
    }

    /** Deletes every chat message on this phone. Background. */
    static void deleteAll(Context c) {
        final Context app = c.getApplicationContext();
        io.execute(() -> {
            int n = ChatDb.get(app).deleteAll();
            if (n < 0) { deleteFailed(app); return; }
            Drafts.forgetAll(app);
            NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                for (int i = 0; i < 200; i++) nm.cancel(7600 + i);   // before mr109
                for (Room r : rooms(app)) nm.cancel(r.id, NOTIF);
            }
            new Diagnostics.Row("chat_delete").note("all " + n).log();
            changed();
        });
    }

    /** Deletes one message from this phone (not from the others' phones). Background. */
    static void deleteMessage(Context c, long row) {
        final Context app = c.getApplicationContext();
        io.execute(() -> {
            if (!ChatDb.get(app).delete(row)) deleteFailed(app);
            changed();
        });
    }

    // ------------------------------------------------------------------ notifications

    static int notifId(String chat) {   // before mr109: two chats could land on the same id
        return 7600 + Math.floorMod(chat.hashCode(), 200);
    }

    /** mr109 (review): one notification per chat, told apart by its tag (the chat id), so chats never replace each other. */
    static final int NOTIF = 7599;

    static void cancelNotif(NotificationManager nm, String chat) {
        nm.cancel(chat, NOTIF);
        nm.cancel(notifId(chat));
    }

    private static void notifyNew(Context app, String chat, List<ChatDb.Msg> msgs) {
        NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, MyLanguage.pick(app, "Gappa Chat messages", "गप्पा चॅट संदेश"), NotificationManager.IMPORTANCE_HIGH);
            nm.createNotificationChannel(ch);
        }
        Room room = room(app, chat);
        String lang = myLang(app);
        NotificationCompat.MessagingStyle style = new NotificationCompat.MessagingStyle(
                new androidx.core.app.Person.Builder().setName(MyLanguage.pick(app, "You", "तुम्ही")).build());
        if (room != null && room.group()) {
            style.setConversationTitle(room.name);
            style.setGroupConversation(true);
        }
        for (ChatDb.Msg m : msgs) {
            style.addMessage(m.shown(lang), System.currentTimeMillis(), new androidx.core.app.Person.Builder().setName(nameOf(app, m.sender)).build());
        }
        Intent open = new Intent(app, ChatActivity.class).putExtra(ChatActivity.EXTRA_CHAT, chat).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .setData(android.net.Uri.parse("gappa-chat://" + chat));   // mr109: a distinct tap action per chat
        PendingIntent pi = PendingIntent.getActivity(app, notifId(chat), open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        nm.notify(chat, NOTIF, new NotificationCompat.Builder(app, CHANNEL)
                .setSmallIcon(R.drawable.mic_icon)
                .setStyle(style)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .build());
    }

    // ------------------------------------------------------------------ background check

    /**
     * Every 15 minutes with a network (Android's shortest period) until Firebase push works. mr114 (self-review): with
     * push working it is only a backstop, every 3 hours (it was ~96 wake-ups a day for nothing).
     */
    public static void schedule(Context c) {
        JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js == null) return;
        freeOldJob(js, Chat.class);
        long every = pollEvery(Push.on(c));
        JobInfo had = js.getPendingJob(JOB);
        if (had != null && had.getIntervalMillis() == every) return;
        js.schedule(new JobInfo.Builder(JOB, new ComponentName(c, Chat.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(every)
                .setPersisted(true)
                .build());
    }

    /** 12-20: a one-off chat check as soon as the phone has a network (after a push whose sync failed; mr131: or a send). */
    private static final int JOB_RETRY = 7497;

    static void retryWhenOnline(Context c) {
        JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js == null || js.getPendingJob(JOB_RETRY) != null) return;
        try {
            js.schedule(new JobInfo.Builder(JOB_RETRY, new ComponentName(c, Chat.class))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setOverrideDeadline(15 * 60 * 1000L)   // runs within 15 min even if Android can't tell the network is up
                    .setBackoffCriteria(60_000, JobInfo.BACKOFF_POLICY_LINEAR)   // mr131: still nothing: after 1, 2, 3... minutes
                    .build());
        } catch (Throwable e) {
            new Diagnostics.Row("chat_push").note("retry not scheduled: " + e.getClass().getSimpleName()).log();
        }
    }

    /**
     * 12-20 (a test phone never collected a message): a push used to do one sync and give up if it failed (phone
     * waking from deep sleep before its network is up, relay slow). Now a failed or short wake-up
     *   - schedules a retry for the moment the network is back (not the 3-hour backstop), and
     *   - shows "New message from ..." at once (replaced by the real one when it arrives), because Android gives an
     *     app's later high-priority pushes less priority when one doesn't end in a notification.
     */
    public static void pushWake(Context c, String chat, long seq) {
        Context app = c.getApplicationContext();
        int n = 0;
        boolean failed;
        try {
            n = sync(app);
            failed = failedSyncs > 0 || me(app) == null || (chat != null && seq > 0 && cursor(app, chat) < seq);
        } catch (Throwable e) {
            failed = true;
        }
        new Diagnostics.Row("chat_push").note(failed ? "wake failed, retry when online" : "wake " + n + " new").log();
        if (!failed) return;
        retryWhenOnline(app);
        if (chat != null && !chat.equals(openChat)) {
            try {
                placeholder(app, chat);
            } catch (Throwable ignored) {
            }
        }
    }

    /** "New message from X" before the text is here; the same notification slot, so the real one replaces it. */
    private static void placeholder(Context app, String chat) {
        NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(new NotificationChannel(CHANNEL, MyLanguage.pick(app, "Gappa Chat messages", "गप्पा चॅट संदेश"), NotificationManager.IMPORTANCE_HIGH));
        }
        Room room = room(app, chat);
        String from = null;
        if (room != null && room.group()) from = room.name;
        else if (room != null) for (String id : room.members) if (!id.equals(myId(app))) from = nameOf(app, id);
        String title = from == null ? MyLanguage.pick(app, "New Gappa message", "गप्पावर नवीन संदेश")
                : MyLanguage.pick(app, "New message from " + from, from + " यांचा नवीन संदेश");
        Intent open = new Intent(app, ChatActivity.class).putExtra(ChatActivity.EXTRA_CHAT, chat).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .setData(android.net.Uri.parse("gappa-chat://" + chat));
        PendingIntent pi = PendingIntent.getActivity(app, notifId(chat), open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        nm.notify(chat, NOTIF, new NotificationCompat.Builder(app, CHANNEL)
                .setSmallIcon(R.drawable.mic_icon)
                .setContentTitle(title)
                .setContentText(MyLanguage.pick(app, "Tap to open. It loads once the phone is online.", "उघडण्यासाठी दाबा. फोन ऑनलाइन झाल्यावर दिसेल."))
                .setContentIntent(pi)
                .setAutoCancel(true)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .build());
    }

    /** mr114: the background chat check's period. */
    static long pollEvery(boolean pushWorks) {
        return pushWorks ? 3 * 60 * 60 * 1000L : 15 * 60 * 1000L;
    }

    /**
     * mr109 (review): the chat check, the offline re-check and app updates all used job id 7480. Each now has its own id;
     * the old job is dropped when it belongs to `mine` (it gets scheduled again under the new id).
     */
    public static void freeOldJob(JobScheduler js, Class<?> mine) {
        try {
            JobInfo old = js.getPendingJob(OLD_SHARED_JOB);
            if (old != null && old.getService() != null && mine.getName().equals(old.getService().getClassName())) js.cancel(OLD_SHARED_JOB);
        } catch (Throwable ignored) {
        }
    }

    /** First look at the relay (app start): learns whether this phone is in Gappa Chat. */
    public static void start(Context c) {
        final Context app = c.getApplicationContext();
        io.execute(() -> {
            try {
                sync(app);
                if (available(app)) {
                    schedule(app);
                    Push.start(app);   // mr101: instant wake-ups when the build has Firebase (Play), else nothing
                }
            } catch (Throwable e) {
                new Diagnostics.Row("chat_fetch").note("start failed: " + e.getClass().getSimpleName()).log();
            }
        });
    }

    @Override
    public boolean onStartJob(final JobParameters params) {
        io.execute(() -> {
            try {
                sync(getApplicationContext());
            } catch (Throwable ignored) {
            }
            boolean again = false;
            try {   // mr131: the network was there but nothing got through: Android asks again, a little later each time
                again = params.getJobId() == JOB_RETRY && noLine;
            } catch (Throwable ignored) {
            }
            jobFinished(params, again);
        });
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return true;
    }

    /** The chat's last few lines as "Name: text" for Claude's context (oldest first). */
    static List<String> earlier(Context c, String chat) {
        List<String> out = new ArrayList<>();
        String lang = myLang(c);
        for (ChatDb.Msg m : ChatDb.get(c).messages(chat, 6))
            if (!CallLog.KIND.equals(m.kind)) out.add(nameOf(c, m.sender) + ": " + m.shown(lang));   // build 8: call lines aren't words
        return out;
    }

    /** The language a typed line is in (by its letters), falling back to my language. */
    static String langOf(Context c, String text) {
        if (ChatTranslate.mostlyMarathi(text)) return "mr";
        for (int i = 0; i < text.length(); i++) if (Character.isLetter(text.charAt(i))) return "en";
        return myLang(c);
    }

}

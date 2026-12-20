/*
 * Gappa 12-20 (after a test message sat on one tick for hours): an hour after I send, if a message of mine still isn't on the other phone,
 *   - the relay pushes the wake-up to that phone once more (POST /v1/chat/nudge, once per message), and
 *   - I get ONE notification per chat: "Ravi hasn't received your message from 8:02 AM yet ..." with when his
 *     phone last checked in, so I know whether it's off/offline or Gappa is being held back.
 * The message itself shows "not delivered yet" (ChatActivity). Messages older than two days are left alone.
 * Licensed under the Apache License, Version 2.0.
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
import androidx.preference.PreferenceManager;
import android.text.format.DateUtils;

import androidx.core.app.NotificationCompat;

import org.json.JSONObject;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import nie.translator.rtranslator.R;
import nie.translator.rtranslator.family.MyLanguage;
import nie.translator.rtranslator.tools.Diagnostics;

public class LateCheck extends JobService {
    /** How long a message may sit on one tick before the sender hears about it. */
    static final long LATE_MS = 60 * 60 * 1000L;
    /** Older messages are not chased any more. */
    static final long GIVE_UP_MS = 48 * 60 * 60 * 1000L;
    private static final int JOB = 7495, NOTIF = 7496;
    private static final String CHANNEL = "gappa_chat_late";
    private static final String PREF_TOLD = "chatLateTold_";   // + chat: highest seq I was told about
    private static final ExecutorService io = Executors.newSingleThreadExecutor();

    /** After a send went through: check back once the oldest waiting message is an hour old. */
    static void schedule(Context c, long sentAt) {
        try {
            JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js == null) return;
            long wait = Math.max(60 * 1000L, sentAt + LATE_MS - System.currentTimeMillis());
            JobInfo had = js.getPendingJob(JOB);
            if (had != null) return;   // an earlier check is due sooner; it reschedules for anything younger
            js.schedule(new JobInfo.Builder(JOB, new ComponentName(c, LateCheck.class))
                    .setMinimumLatency(wait)
                    .setOverrideDeadline(wait + 30 * 60 * 1000L)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPersisted(true)
                    .build());
        } catch (Throwable t) {
            new Diagnostics.Row("chat_late").note("schedule failed: " + t.getClass().getSimpleName()).log();
        }
    }

    /** Pure: is my message (seq, sent at) late right now? */
    static boolean late(long seq, long sentAt, int ticks, long now) {
        return seq > 0 && ticks == 1 && sentAt > 0 && now - sentAt >= LATE_MS && now - sentAt < GIVE_UP_MS;
    }

    @Override
    public boolean onStartJob(final JobParameters params) {
        io.execute(() -> {
            long next = 0;
            try {
                next = check(getApplicationContext());
            } catch (Throwable t) {
                new Diagnostics.Row("chat_late").note("failed: " + t.getClass().getSimpleName()).log();
            }
            jobFinished(params, false);
            if (next > 0) schedule(getApplicationContext(), next - LATE_MS);
        });
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return true;
    }

    /** Returns when the next younger waiting message will be an hour old (0 = none). mr117 review M7: the caller
     *  schedules that AFTER jobFinished; scheduling from inside the running job found it still "pending" and skipped. */
    static long check(Context app) {
        String me = Chat.myId(app);
        if (me == null) return 0;
        SharedPreferences p = PreferenceManager.getDefaultSharedPreferences(app);
        long now = System.currentTimeMillis();
        long nextDue = 0;
        for (Chat.Room room : Chat.rooms(app)) {
            if (room.members.size() < 2) continue;
            List<ChatDb.Msg> recent = ChatDb.get(app).messages(room.id, 40);
            ChatDb.Msg oldestLate = null;
            boolean waiting = false;
            for (ChatDb.Msg m : recent) {
                if (!m.mine || m.seq <= 0 || m.state != ChatDb.SENT || CallLog.KIND.equals(m.kind)) continue;
                if (now - m.time >= GIVE_UP_MS) continue;
                waiting = true;
            }
            if (!waiting) continue;
            // fresh receipts for this chat (who has collected what, and when each phone last checked in)
            ChatApi.Reply r = ChatApi.get(app, "/v1/chat/messages?chat=" + ChatApi.enc(room.id) + "&after=" + Chat.cursor(app, room.id));
            JSONObject receipts = r.ok() && r.json.optJSONObject("receipts") != null ? r.json.optJSONObject("receipts") : Chat.receipts(app, room.id);
            for (ChatDb.Msg m : recent) {
                if (!m.mine || m.seq <= 0 || m.state != ChatDb.SENT || CallLog.KIND.equals(m.kind)) continue;
                int tk = Chat.ticks(m.seq, me, room.members, receipts);
                if (late(m.seq, m.time, tk, now)) {
                    if (oldestLate == null) oldestLate = m;
                } else if (tk == 1 && now - m.time < LATE_MS) {
                    long due = m.time + LATE_MS;
                    if (nextDue == 0 || due < nextDue) nextDue = due;
                }
            }
            if (oldestLate == null) {
                clear(app, room.id);   // got through since
                continue;
            }
            if (p.getLong(PREF_TOLD + room.id, 0) >= oldestLate.seq) continue;   // already told about this one (or a later one)
            // the relay wakes their phone once more
            try {
                ChatApi.Reply n = ChatApi.post(app, "/v1/chat/nudge", new JSONObject().put("chat", room.id).put("seq", oldestLate.seq));
                new Diagnostics.Row("chat_late").note("nudge " + (n.ok() ? "sent " + n.json.optInt("sent") : "failed " + n.status)).log();
            } catch (Exception ignored) {
            }
            notifyLate(app, room, oldestLate, receipts, me);
            // mr117 review M7: remember only the message I was told about, so a newer one that becomes late later still tells me
            p.edit().putLong(PREF_TOLD + room.id, oldestLate.seq).apply();
        }
        return nextDue;
    }

    /** "Ravi" for a one-to-one chat; the group's name otherwise. */
    private static String who(Context app, Chat.Room room, String me) {
        if (room.group()) return room.name;
        for (String id : room.members) if (!id.equals(me)) return Chat.nameOf(app, id);
        return room.name;
    }

    /** Pure: the newest "last checked in" time among the members who haven't got seq (0 = unknown). */
    static long lastSeen(List<String> members, String me, long seq, JSONObject receipts) {
        long best = 0;
        for (String id : members) {
            if (id.equals(me)) continue;
            JSONObject r = receipts == null ? null : receipts.optJSONObject(id);
            if (r == null || r.optLong("d") >= seq) continue;
            best = Math.max(best, r.optLong("s"));
        }
        return best;
    }

    private static void notifyLate(Context app, Chat.Room room, ChatDb.Msg m, JSONObject receipts, String me) {
        NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(CHANNEL) == null)
            nm.createNotificationChannel(new NotificationChannel(CHANNEL,
                    MyLanguage.pick(app, "Messages not delivered", "न पोहोचलेले संदेश"), NotificationManager.IMPORTANCE_DEFAULT));
        String name = who(app, room, me);
        String at = DateUtils.formatDateTime(app, m.time, DateUtils.FORMAT_SHOW_TIME);
        long seen = lastSeen(room.members, me, m.seq, receipts);
        String seenEn = seen > 0 ? " Their phone last checked in " + DateUtils.getRelativeTimeSpanString(seen, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS) + "." : "";
        String seenMr = seen > 0 ? " त्यांचा फोन शेवटचा " + DateUtils.getRelativeTimeSpanString(seen, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS) + " जोडला गेला." : "";
        String title = MyLanguage.pick(app, name + " hasn't received your message yet", name + " यांना तुमचा संदेश अजून मिळाला नाही");
        String text = MyLanguage.pick(app,
                "Your message from " + at + " is still waiting. Their phone may be off or offline, or it's holding Gappa back." + seenEn,
                at + " चा तुमचा संदेश अजून थांबलेला आहे. त्यांचा फोन बंद किंवा ऑफलाइन असेल, किंवा फोन गप्पाला थांबवत असेल." + seenMr);
        Intent open = new Intent(app, ChatActivity.class).putExtra(ChatActivity.EXTRA_CHAT, room.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .setData(android.net.Uri.parse("gappa-chat-late://" + room.id));
        PendingIntent pi = PendingIntent.getActivity(app, NOTIF, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        nm.notify(room.id, NOTIF, new NotificationCompat.Builder(app, CHANNEL)
                .setSmallIcon(R.drawable.mic_icon)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(pi)
                .setAutoCancel(true)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .build());
        new Diagnostics.Row("chat_late").note("told, seen " + (seen > 0 ? (System.currentTimeMillis() - seen) / 60000 + " min ago" : "unknown")).log();
    }

    /** Clears the late notification once that chat's message got through (called when receipts move). */
    static void clear(Context c, String chat) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.cancel(chat, NOTIF);
    }
}

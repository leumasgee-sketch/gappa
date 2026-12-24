/*
 * RTranslator Marathi (mr91): offline lines re-checked by Claude when the network returns (owner 2026-12-13:
 * "Aren't the offline messages supposed to be sent in when network is returned? ... batch them all together and kick
 * back anything that changes the meaning").
 *
 * A line that should have gone to Claude but got only the offline translation (no signal, Claude failed, or Claude
 * was slow and never arrived) is remembered here, for 24 hours, up to 40 lines. A job waits for any network, then
 * sends up to 20 of them to Claude in ONE call (the ruleset goes once, cached). Claude translates each line and says
 * whether the offline translation means the same thing.
 *
 *  - Same meaning: History keeps the offline text, drops its ⚠, and adds one small line "✓ Claude checked, same
 *    meaning" (tap shows Claude's wording).
 *  - Different meaning: Claude's version becomes the History line, tagged "⚠ Meaning changed", with "Offline would
 *    have said: …" under it. One notification for all of them.
 *  - A reply still waiting for Send gets Claude's version and a fresh "It says" check either way.
 *
 * Threshold (owner 12-13): changed only if you'd reply or act differently (who did what, yes/no or "not", question
 * vs statement, a number/day/time/amount/name, a lost request). Wording, tone, politeness, small words: same. When
 * unsure: changed.
 *
 * Licensed under the Apache License, Version 2.0.
 */

package nie.translator.rtranslator.cloud;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;

import androidx.preference.PreferenceManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

import nie.translator.rtranslator.R;
import nie.translator.rtranslator.family.MyLanguage;
import nie.translator.rtranslator.tools.Diagnostics;

public class Recheck extends JobService {
    static final String PREF_QUEUE = "recheckQueue";
    // mr92 (review of mr91): kept 3 days (a long outage), up to 100 lines; anything dropped is logged
    static final long KEEP_MS = 72 * 3600 * 1000L;
    static final int MAX_QUEUE = 100, BATCH = 20;
    /** mr92: one batch at a time, even if Android stops and restarts the job while a call is still out. */
    private static final java.util.concurrent.atomic.AtomicBoolean running = new java.util.concurrent.atomic.AtomicBoolean();
    private static final int JOB = 7491, NOTIF = 7472;   // mr109: job id was 7480, shared with Gappa Chat and app updates
    private static final Object lock = new Object();

    /** One remembered offline line. */
    static final class Item {
        long time;
        String mid = "", source = "", offline = "", sender = "", chat = "";
        boolean marathiSource;

        JSONObject json() throws Exception {
            return new JSONObject().put("time", time).put("mid", mid).put("source", source).put("offline", offline)
                    .put("sender", sender).put("chat", chat).put("mr", marathiSource);
        }

        static Item of(JSONObject o) {
            Item i = new Item();
            i.time = o.optLong("time");
            i.mid = o.optString("mid");
            i.source = o.optString("source");
            i.offline = o.optString("offline");
            i.sender = o.optString("sender");
            i.chat = o.optString("chat");
            i.marathiSource = o.optBoolean("mr");
            return i;
        }
    }

    /** Claude's answer for one line. */
    static final class Answer {
        int n;
        String translation = "", why = "";
        boolean same;
    }

    /** Remembers an offline line for re-checking and asks for the job (runs once any network is up). */
    /** mr123: a Translate-screen line the phone translated after Claude couldn't. */
    public static void addMain(Context context, String mid, String source, String offline, boolean marathiSource, String sender) {
        add(context, mid, source, offline, marathiSource, sender, null);
    }

    static void add(Context context, String mid, String source, String offline, boolean marathiSource, String sender, String chat) {
        if (nie.translator.rtranslator.family.Hide.quiet()) return;   // mr112: nothing said under Hide (or around a switch) is kept for later
        if ("offline".equals(Router.route(context))) return;   // "Translate offline only": nothing is queued for Claude
        if (source == null || source.trim().isEmpty() || offline == null || offline.trim().isEmpty()) return;
        Context app = context.getApplicationContext();
        // mr92 (review of mr91): nothing kept for later when the person chose not to keep a history on this phone
        if (!nie.translator.rtranslator.family.Privacy.keepHistory(app)) return;
        Item i = new Item();
        i.time = System.currentTimeMillis();
        i.mid = mid == null ? "" : mid;
        i.source = source.trim();
        i.offline = offline.trim();
        i.marathiSource = marathiSource;
        i.sender = sender == null ? "" : sender.trim();
        i.chat = chat == null ? "" : chat.trim();
        int dropped;
        synchronized (lock) {
            List<Item> q = load(app);
            List<Item> nq = withAdded(q, i, i.time);
            dropped = q.size() + 1 - nq.size() - repeats(q, i);
            save(app, nq);
        }
        new Diagnostics.Row("recheck").note("queued" + (dropped > 0 ? "; dropped " + dropped + " unchecked (too old or over " + MAX_QUEUE + ")" : "")).log();
        schedule(app);
    }

    /** Pure, for tests: drops lines older than a day and repeats of the same line, keeps the newest MAX_QUEUE. */
    static List<Item> withAdded(List<Item> q, Item i, long now) {
        List<Item> out = prune(q, now);
        for (int k = out.size() - 1; k >= 0; k--) if (same(out.get(k), i)) out.remove(k);
        out.add(i);
        while (out.size() > MAX_QUEUE) out.remove(0);
        return out;
    }

    /** mr92: the same message (same id; old mr91 entries without one: same text and direction). Pure. */
    static boolean same(Item a, Item b) {
        if (!a.mid.isEmpty() || !b.mid.isEmpty()) return a.mid.equals(b.mid);
        return a.source.equals(b.source) && a.marathiSource == b.marathiSource;
    }

    private static int repeats(List<Item> q, Item i) {
        int n = 0;
        for (Item o : q) if (same(o, i)) n++;
        return n;
    }

    /** mr92: History cleared or switched off: the lines waiting for a re-check go too. */
    public static void clear(Context c) {
        synchronized (lock) {
            save(c.getApplicationContext(), new ArrayList<>());
        }
    }

    /** mr114 (review C7): lines deleted from History are not sent to Claude later either. */
    public static void forget(Context c, java.util.Collection<String> mids) {
        if (mids == null || mids.isEmpty()) return;
        synchronized (lock) {
            Context app = c.getApplicationContext();
            List<Item> q = load(app);
            List<Item> keep = without(q, mids);
            if (keep.size() != q.size()) save(app, keep);
        }
    }

    /** Pure, for tests. */
    static List<Item> without(List<Item> q, java.util.Collection<String> mids) {
        List<Item> out = new ArrayList<>();
        for (Item o : q) if (o.mid.isEmpty() || !mids.contains(o.mid)) out.add(o);
        return out;
    }

    static List<Item> prune(List<Item> q, long now) {
        List<Item> out = new ArrayList<>();
        for (Item o : q) if (now - o.time <= KEEP_MS && o.time <= now + 60000) out.add(o);
        return out;
    }

    /** Asks for the job, also at app start (lines kept from before a restart). */
    public static void schedule(Context c) {
        try {
            synchronized (lock) {
                if (prune(load(c), System.currentTimeMillis()).isEmpty()) return;
            }
            JobScheduler js = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js == null) return;
            nie.translator.rtranslator.chat.Chat.freeOldJob(js, Recheck.class);
            if (js.getPendingJob(JOB) != null) return;
            js.schedule(new JobInfo.Builder(JOB, new ComponentName(c, Recheck.class))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setMinimumLatency(30 * 1000L)   // a few lines missed in a row go in one call
                    .setBackoffCriteria(60 * 1000L, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                    .setPersisted(true)
                    .build());
        } catch (Throwable ignored) {
        }
    }

    @Override
    public boolean onStartJob(final JobParameters params) {
        final Context app = getApplicationContext();
        new Thread(() -> {
            boolean again = false;
            try {
                again = run(app);
            } catch (Throwable e) {
                new Diagnostics.Row("recheck").note("failed: " + e.getClass().getSimpleName()).log();
            }
            jobFinished(params, again);
        }, "recheck").start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return true;
    }

    /** One batch. True = try again later (Claude didn't answer). */
    static boolean run(Context app) {
        if (!running.compareAndSet(false, true)) return false;   // the batch already running asks again itself
        try {
            return runOnce(app);
        } finally {
            running.set(false);
        }
    }

    private static boolean runOnce(Context app) {
        List<Item> batch;
        synchronized (lock) {
            List<Item> all = load(app);
            List<Item> q = prune(all, System.currentTimeMillis());
            if (q.size() < all.size()) new Diagnostics.Row("recheck").note("dropped " + (all.size() - q.size()) + " unchecked (older than " + (KEEP_MS / 3600000) + " h)").log();
            save(app, q);
            if (q.isEmpty()) return false;
            if (!ClaudeTranslator.enabled(app) || "offline".equals(Router.route(app)) || !nie.translator.rtranslator.family.Privacy.keepHistory(app)) {   // mr112 (review): offline only drops the queue too   // Claude switched off since: nothing to check with
                save(app, new ArrayList<>());
                return false;
            }
            batch = new ArrayList<>(q.subList(0, Math.min(BATCH, q.size())));
        }
        if (!ClaudeTranslator.online(app)) return true;
        boolean marathiOwner = MyLanguage.isMarathi(app);
        String answer = ClaudeTranslator.recheck(app, prompt(batch, marathiOwner), OUTPUT, batch.size());
        List<Answer> answers = parse(answer, batch.size());
        if (answers.isEmpty()) return true;
        List<String[]> changed = new ArrayList<>();
        List<Item> done = new ArrayList<>();
        for (Answer a : answers) {
            Item i = batch.get(a.n - 1);
            done.add(i);
            try {
                apply(app, i, a);
            } catch (Throwable ignored) {
            }
            if (!a.same) changed.add(new String[]{i.chat.isEmpty() ? i.sender : i.chat, a.translation, i.mid});
        }
        synchronized (lock) {
            List<Item> left = new ArrayList<>();
            for (Item o : load(app)) {
                boolean gone = false;
                for (Item d : done) if (same(d, o) && d.time == o.time) gone = true;
                if (!gone) left.add(o);
            }
            save(app, left);
        }
        new Diagnostics.Row("recheck").note("checked " + done.size() + " of " + batch.size() + ", changed " + changed.size()).log();
        if (!changed.isEmpty()) notifyChanged(app, changed);
        synchronized (lock) {
            return !prune(load(app), System.currentTimeMillis()).isEmpty();   // more than one batch: go again
        }
    }

    private static void apply(Context app, Item i, Answer a) {
        nie.translator.rtranslator.tools.History.recheck(app, i.mid, i.source, i.offline, a.translation, a.same, a.why);
        // a reply still waiting for Send: Claude's version, with a fresh "It says" check
        Router.Routed r = new Router.Routed();
        if (!i.mid.isEmpty()) r.id = i.mid;
        r.offline = i.offline;
        r.reason = "re-checked when the network returned" + (a.same ? "" : "; meaning changed");
        ClaudeTranslator.Result c = new ClaudeTranslator.Result(a.translation, "recheck", 0);
        if (!a.same && !a.why.isEmpty()) c.flags.add(a.why);
        Router.useClaude(app, r, c, i.source, i.marathiSource, false);
        nie.translator.rtranslator.notify.ReplyFlow.recheckArrived(app, i.mid, i.source, r);
    }

    /** What the job asks Claude. Pure, for tests. */
    static String prompt(List<Item> batch, boolean marathiOwner) {
        StringBuilder b = new StringBuilder();
        b.append("These lines were translated by the phone's offline translator because Claude could not be reached at the time. ")
                .append("For each numbered line, translate the message yourself (all the usual rules apply), then compare the offline translation with yours.\n")
                .append("same_meaning is false only if someone would reply or act differently after reading yours: who did what to whom is swapped; ")
                .append("a yes/no or a negation (not, don't, no) is lost or added; a question became a statement or the other way round; ")
                .append("a number, day, date, time, amount or name is wrong; a request or instruction is lost or changed. ")
                .append("Different wording, tone, politeness, word order, or a missing small word like \"just\" or \"now\" is the same meaning. ")
                .append("If you are not sure, use false.\n")
                .append("why: when same_meaning is false, a few words in ").append(marathiOwner ? "Marathi" : "English")
                .append(" saying what the offline one got wrong (like: missed the \"not\"); otherwise empty.\n\n");
        int n = 1;
        for (Item i : batch) {
            b.append(n++).append(". Direction: ").append(i.marathiSource ? "mr-en (Marathi to English)" : "en-mr (English to Marathi)").append('\n');
            if (!i.sender.isEmpty()) b.append("Sender: ").append(i.sender).append('\n');
            if (!i.chat.isEmpty() && !i.chat.equalsIgnoreCase(i.sender)) b.append(i.marathiSource ? "Chat: " : "Addressee: ").append(i.chat).append('\n');
            b.append("Message: ").append(i.source.replaceAll("\\s*\\n\\s*", " / ")).append('\n');
            b.append("Offline translation: ").append(i.offline.replaceAll("\\s*\\n\\s*", " / ")).append("\n\n");
        }
        return b.toString().trim();
    }

    static final String OUTPUT = "Output for this request (this replaces the Output format above): return only compact JSON on one line, "
            + "{\"items\":[{\"n\":1,\"translation\":\"...\",\"same_meaning\":true,\"why\":\"\"}]}, one entry per numbered line, in order. "
            + "No other fields and no text outside the JSON.";

    /** Claude's answers, only well-formed ones for lines 1..count. Pure, for tests. */
    static List<Answer> parse(String answer, int count) {
        List<Answer> out = new ArrayList<>();
        if (answer == null) return out;
        String a = answer.trim();
        int i = a.indexOf('{'), j = a.lastIndexOf('}');
        if (i < 0 || j <= i) return out;
        try {
            JSONArray items = new JSONObject(a.substring(i, j + 1)).optJSONArray("items");
            if (items == null) return out;
            boolean[] seen = new boolean[count + 1];
            for (int k = 0; k < items.length(); k++) {
                JSONObject o = items.optJSONObject(k);
                if (o == null) continue;
                // mr92 (review of mr91): strict: a whole-number n, a string translation, a true/false same_meaning
                Object n = o.opt("n"), t = o.opt("translation"), s = o.opt("same_meaning");
                if (!(n instanceof Integer) || !(t instanceof String) || !(s instanceof Boolean)) continue;
                Answer x = new Answer();
                x.n = (Integer) n;
                x.translation = ((String) t).trim();
                if (x.n < 1 || x.n > count || seen[x.n] || x.translation.isEmpty()) continue;
                x.same = (Boolean) s;
                x.why = x.same ? "" : o.optString("why", "").trim();
                seen[x.n] = true;
                out.add(x);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private static void notifyChanged(Context c, List<String[]> changed) {
        try {
            android.app.NotificationManager nm = (android.app.NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (android.os.Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel("recheck") == null)
                nm.createNotificationChannel(new android.app.NotificationChannel("recheck", MyLanguage.str(c, R.string.recheck_channel),
                        android.app.NotificationManager.IMPORTANCE_DEFAULT));
            String title = changed.size() == 1 ? MyLanguage.str(c, R.string.recheck_changed_one)
                    : MyLanguage.str(c, R.string.recheck_changed_many, changed.size());
            StringBuilder big = new StringBuilder();
            for (String[] x : changed) big.append(x[0].isEmpty() ? "" : x[0] + ": ").append(x[1]).append('\n');
            android.content.Intent open = new android.content.Intent(c, nie.translator.rtranslator.tools.TranscriptActivity.class)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra(nie.translator.rtranslator.tools.TranscriptActivity.EXTRA_FIND, changed.get(0)[2]);   // mr92: message id
            nm.notify(NOTIF, new androidx.core.app.NotificationCompat.Builder(c, "recheck")
                    .setSmallIcon(R.drawable.mic_icon)
                    .setContentTitle(title)
                    .setContentText(MyLanguage.str(c, R.string.recheck_changed_text))
                    .setStyle(new androidx.core.app.NotificationCompat.BigTextStyle().bigText(big.toString().trim()))
                    .setAutoCancel(true)
                    .setContentIntent(android.app.PendingIntent.getActivity(c, NOTIF, open,
                            android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_IMMUTABLE))
                    .build());
        } catch (Throwable ignored) {
        }
    }

    private static List<Item> load(Context c) {
        List<Item> q = new ArrayList<>();
        try {
            String s = PreferenceManager.getDefaultSharedPreferences(c).getString(PREF_QUEUE, "[]");
            JSONArray a = new JSONArray(s == null ? "[]" : s);
            for (int k = 0; k < a.length(); k++) q.add(Item.of(a.getJSONObject(k)));
        } catch (Exception ignored) {
        }
        return q;
    }

    private static void save(Context c, List<Item> q) {
        try {
            JSONArray a = new JSONArray();
            for (Item i : q) a.put(i.json());
            SharedPreferences p = PreferenceManager.getDefaultSharedPreferences(c);
            p.edit().putString(PREF_QUEUE, a.toString()).apply();
        } catch (Exception ignored) {
        }
    }
}

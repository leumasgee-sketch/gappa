/*
 * RTranslator Marathi (mr43): which translator a line goes to (the owner, 2026-12-11).
 *
 * "Quick and easy" lines stay on the offline model: it is faster and costs nothing. Harder lines go to
 * Claude: long ones, and ones where the offline translation fails the round-trip check (translated
 * back, it comes out far from the original). When a line would have gone to Claude but can't (no
 * signal, no key, the call failed), the offline translation is marked "unsure" so the screen can show
 * it in a warning colour with "Offline, check carefully".
 *
 * Settings: route (offline first / always Claude / offline only), the word count above which a line
 * always goes to Claude, and the round-trip score below which it does. Every line logs its route and
 * reason (Diagnostics "route") so the thresholds can be tuned from Send logs.
 *
 * Licensed under the Apache License, Version 2.0.
 */

package nie.translator.rtranslator.cloud;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;

import androidx.preference.PreferenceManager;

import java.util.List;
import java.util.Locale;

import nie.translator.rtranslator.chats.ChatTranslate;
import nie.translator.rtranslator.culture.Annotator;
import nie.translator.rtranslator.tools.Diagnostics;

public final class Router {
    public static final String PREF_ROUTE = "claudeRoute";        // "auto" (mr112: everything to Claude), "long" (the mr111 rule: only longer or harder lines), "claude", "offline"
    public static final String ROUTE_LONG = "long";
    public static final String PREF_WORDS = "claudeRouteWords";   // English -> Marathi: more words than this -> Claude
    public static final String PREF_WORDS_MR = "claudeRouteWordsMr"; // mr44: Marathi -> English: more words than this -> Claude
    public static final String PREF_ROUND_TRIP = "claudeRouteRoundTrip"; // round-trip chrF below this -> Claude
    // mr44 (frozen test day, short lines): offline Marathi->English was wrong on about half of 4-12 word
    // lines (15 reversals: who did what, question/statement, negation), English->Marathi on 10 of 48.
    // These defaults let none of the reversals through; offline stays for 1-2 word Marathi and no signal.
    public static final int DEFAULT_WORDS = 8;
    public static final int DEFAULT_WORDS_MR = 2;
    public static final int DEFAULT_ROUND_TRIP = 50;

    public static final class Routed {
        /** mr92 (review of mr91): one id per message, kept by its late Claude version, re-check, History and reply. */
        public String id = newId();
        public String text = "";        // what to show
        public String offline = "";     // the offline translation (always made, may be empty)
        /** mr109 (review): a Gappa Chat message: kept out of the training log and the offline re-check (privacy). */
        public boolean chatMessage;
        /** mr114: a Gappa Chat message from someone else (never a training line on this phone). */
        public boolean chatReceived;
        /**
         * mr114 (reviews): an outgoing chat line's training rows (type, language, before, after, original, translation,
         * how), kept as data. Nothing is written here: Chat.send stages them under the message id and family/ChatTraining
         * saves them only once the relay has accepted that message, and only with the chat yes.
         */
        public List<String[]> trainingRows;

        /** The rows, only if this exact translation is what goes out (an edited or re-translated draft has none). */
        public List<String[]> rowsFor(String translationSent) {
            if (trainingRows == null || text == null || translationSent == null || !text.trim().equals(translationSent.trim())) return null;
            return trainingRows;
        }
        /** mr113 (review H1): the Hide job this line belongs to (Translate screen), or null. Private = nothing saved. */
        public nie.translator.rtranslator.family.Hide.Job hideJob;

        boolean priv() {
            return hideJob != null && hideJob.priv();
        }
        public String claude = "";      // Claude's translation when it was used
        public String model = "";
        public String route = "offline"; // offline | claude | offline_unsure
        public String reason = "";
        public double roundTrip = -1;
        /** mr44: from Claude (empty for offline) */
        public String romanized = "", sourceClean = "";
        public final java.util.List<String> notes = new java.util.ArrayList<>(), flags = new java.util.ArrayList<>();

        /** Notes and flags as lines for a screen or notification ("" when none). */
        public String extras() {
            StringBuilder b = new StringBuilder();
            for (String f : flags) b.append("🚩 ").append(f).append('\n');
            for (String n : notes) b.append("ℹ ").append(n).append('\n');
            return b.toString().trim();
        }

        /** The line needed Claude but got only the offline translation: show it as unreliable. */
        public boolean unsure() {
            return "offline_unsure".equals(route) || waiting();
        }

        /** mr68: Claude was too slow, so the offline translation is shown now and Claude's comes later. */
        public boolean waiting() {
            return "offline_waiting".equals(route);
        }

        /** The note under an unsure line. */
        public String unsureNote() {
            return waiting() ? WAITING_NOTE : UNSURE_NOTE;
        }

        /** mr88: in the phone owner's language. */
        public String unsureNote(android.content.Context c) {
            return nie.translator.rtranslator.family.MyLanguage.pick(c, unsureNote(), waiting() ? WAITING_NOTE_MR : UNSURE_NOTE_MR);
        }
    }

    private Router() {
    }

    private static final java.security.SecureRandom rnd = new java.security.SecureRandom();

    /** mr92: a message id, unique on this phone. */
    public static String newId() {
        return Long.toString(System.currentTimeMillis(), 36) + "-" + Long.toString(rnd.nextLong() & Long.MAX_VALUE, 36);
    }

    /** mr68 (owner 2026-12-12): Claude's version of a line that was first shown offline because Claude was slow. */
    public interface Late {
        void arrived(Routed claudeVersion);
    }

    public static final String PREF_WAIT = "claudeWaitSeconds";
    public static final int DEFAULT_WAIT = 6;
    private static final java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newCachedThreadPool();

    public static String route(Context context) {
        String r = PreferenceManager.getDefaultSharedPreferences(context).getString(PREF_ROUTE, "auto");
        return r == null ? "auto" : r;
    }

    static int intPref(SharedPreferences p, String key, int def) {
        try {
            String s = p.getString(key, null);
            return s == null || s.trim().isEmpty() ? def : Integer.parseInt(s.trim());
        } catch (RuntimeException e) {
            return def;
        }
    }

    /** Why a line counts as hard, or "" when the offline translation can be trusted. Pure, for tests. */
    static String hardReason(String source, String offline, double roundTrip, int maxWords, int minRoundTrip) {
        if (offline == null || offline.trim().isEmpty()) return "no offline translation";
        int words = source.trim().split("\\s+").length;
        if (words > maxWords) return "long (" + words + " words)";
        if (roundTrip >= 0 && roundTrip < minRoundTrip) return String.format(Locale.US, "round trip %.0f", roundTrip);
        return "";
    }

    /**
     * Translates one message. Off the main thread. earlier: the chat's last messages as "Name: text",
     * oldest first (Claude only). Never throws; text is empty only when nothing could translate it.
     */
    public static Routed translate(Context context, String source, boolean marathiSource, List<String> earlier) {
        return translate(context, source, marathiSource, earlier, null, null);
    }

    /** sender: who wrote it (verb gender for Claude); chat: the other person or group. Either may be null. */
    public static Routed translate(Context context, String source, boolean marathiSource, List<String> earlier, String sender, String chat) {
        return translate(context, source, marathiSource, earlier, sender, chat, null);
    }

    /**
     * late != null (mr68): if Claude hasn't answered within the wait (Settings, default 6 s; weak signal),
     * the offline translation comes back at once with route "offline_waiting", and Claude's version is
     * handed to late.arrived() on a background thread whenever it gets through (never, if it fails).
     */
    public static Routed translate(final Context context, final String source, final boolean marathiSource, final List<String> earlier,
                                   final String sender, final String chat, final Late late) {
        return translate(context, source, marathiSource, earlier, sender, chat, late, false);
    }

    /** fromSpeech (mr70): the source is a speech-recognition transcript, so Claude's cleaned source is a mishearing fix to learn from. */
    public static Routed translate(final Context context, final String source, final boolean marathiSource, final List<String> earlier,
                                   final String sender, final String chat, final Late late, final boolean fromSpeech) {
        return translate(context, source, marathiSource, earlier, sender, chat, late, fromSpeech, null);
    }

    /**
     * mr92 (owner 12-14): an incoming WhatsApp message in Marathi always goes to Claude, however short
     * ("10 वाजता" came out offline as "Wasant 10 spring"). The offline line is still made first, so it is
     * there for a slow or failed Claude call and the re-check queue.
     */
    public static Routed translateIncoming(final Context context, final String source, final boolean marathiSource, final List<String> earlier,
                                           final String sender, final String chat, final Late late) {
        return translate(context, source, marathiSource, earlier, sender, chat, late, false, marathiSource ? "WhatsApp Marathi message" : null);
    }

    /**
     * mr107 (12-18, after a log review): Gappa Chat messages always go to Claude when it's
     * reachable, however short. 8 of 38 "easy" lines had gone out as the offline translation, unchecked, and the
     * offline model was clearly worse than Claude on that chat. Offline stays the fallback (no signal, Claude
     * failed), with the usual "unsure" note.
     */
    public static Routed translateChat(final Context context, final String source, final boolean marathiSource, final List<String> earlier,
                                       final String sender, final String chat) {
        return translate(context, source, marathiSource, earlier, sender, chat, null, false, CHAT_WHY);
    }

    /**
     * mr114 (self-review): a message someone ELSE sent, translated on this phone because their phone couldn't. Same
     * route as translateChat, but never a training line here: the consent covers only the chat messages you send.
     */
    public static Routed translateChatReceived(final Context context, final String source, final boolean marathiSource,
                                               final String sender) {
        return translate(context, source, marathiSource, null, sender, null, null, false, CHAT_IN_WHY);
    }

    /**
     * mr114: may this translation become a training line? Never when private; a chat message only when it is one you
     * sent and you said yes to chat lines; everything else under the plain training opt-in.
     */
    static boolean trainingAllowed(boolean priv, boolean chatMessage, boolean chatReceived, boolean shareTraining, boolean shareChatTraining) {
        if (priv) return false;
        if (chatMessage) return !chatReceived && shareChatTraining;
        return shareTraining;
    }

    static final String CHAT_WHY = "Gappa chat";
    static final String CHAT_IN_WHY = "Gappa chat received";
    static final String DEFAULT_WHY = "Claude by default";

    static boolean alwaysClaude(boolean incomingMarathi, String hardReason) {
        return incomingMarathi && hardReason.isEmpty();
    }

    private static Routed translate(final Context context, final String source, final boolean marathiSource, final List<String> earlier,
                                    final String sender, final String chat, final Late late, final boolean fromSpeech, final String alwaysWhy) {
        Routed r = new Routed();
        r.chatMessage = CHAT_WHY.equals(alwaysWhy) || CHAT_IN_WHY.equals(alwaysWhy);
        r.chatReceived = CHAT_IN_WHY.equals(alwaysWhy);
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        String mode = route(context);
        boolean claudeOn = ClaudeTranslator.enabled(context);
        long t0 = SystemClock.elapsedRealtime();

        // mr112: "ok", "हो", 👍 ... have a fixed translation: no Claude request, no offline model either
        String fixed = Trivial.fixed(source, marathiSource);
        if (fixed != null) {
            r.offline = fixed;
            r.text = fixed;
            r.reason = "trivial (fixed list)";
            log(r, source, marathiSource, 0);
            return r;
        }
        if (claudeOn && "claude".equals(mode)) {
            r.reason = "always Claude";
        } else {
            try {
                r.offline = ChatTranslate.translate(context, source, marathiSource);
            } catch (Throwable e) {
                r.offline = "";
            }
            if (!claudeOn || "offline".equals(mode)) {
                r.text = r.offline;
                r.reason = claudeOn ? "offline only (setting)" : "Claude mode off";
                log(r, source, marathiSource, SystemClock.elapsedRealtime() - t0);
                return r;
            }
            int words = source.trim().split("\\s+").length;
            int maxWords = marathiSource ? intPref(prefs, PREF_WORDS_MR, DEFAULT_WORDS_MR) : intPref(prefs, PREF_WORDS, DEFAULT_WORDS), minRt = intPref(prefs, PREF_ROUND_TRIP, DEFAULT_ROUND_TRIP);
            final boolean longOnly = ROUTE_LONG.equals(mode);
            if (longOnly && alwaysWhy == null && !r.offline.isEmpty() && words >= 3 && words <= maxWords) {   // the mr111 round trip
                try {
                    String back = ChatTranslate.translate(context, r.offline, !marathiSource);
                    r.roundTrip = Annotator.chrF(back, source);
                } catch (Throwable ignored) {
                }
            }
            // mr112 (owner 12-18: Claude for everything, offline as the fallback): every line that isn't on the
            // fixed list goes to Claude; the offline line above is what shows when Claude can't be reached
            // (no connection, slow, failed, cap reached). No round trip any more: Claude is used anyway.
            r.reason = hardReason(source, r.offline, r.roundTrip, maxWords, minRt);
            // "long" (owner 12-18, advanced choice): the mr111 rule, short easy lines stay on the phone
            if (longOnly) {
                if (alwaysClaude(alwaysWhy != null, r.reason)) r.reason = alwaysWhy;
            } else if (r.reason.isEmpty()) r.reason = alwaysWhy != null ? alwaysWhy : DEFAULT_WHY;
            if (r.reason.isEmpty()) {
                r.text = r.offline;
                r.reason = "easy";
                log(r, source, marathiSource, SystemClock.elapsedRealtime() - t0);
                return r;
            }
        }
        ClaudeTranslator.Result c;
        if (late == null) {
            c = ClaudeTranslator.translate(context, source, marathiSource, earlier, sender, chat);   // mr46: toEnglish = Marathi source (was inverted)
        } else {
            final java.util.concurrent.Future<ClaudeTranslator.Result> f = pool.submit(() -> ClaudeTranslator.translate(context, source, marathiSource, earlier, sender, chat));
            int wait = Math.max(1, intPref(prefs, PREF_WAIT, DEFAULT_WAIT));
            long waited = SystemClock.elapsedRealtime() - t0;
            try {
                c = f.get(Math.max(1000, wait * 1000L - waited), java.util.concurrent.TimeUnit.MILLISECONDS);
            } catch (java.util.concurrent.TimeoutException slow) {
                if (r.offline.isEmpty()) {
                    try {
                        r.offline = ChatTranslate.translate(context, source, marathiSource);
                    } catch (Throwable ignored) {
                    }
                }
                r.text = r.offline;
                r.route = "offline_waiting";
                r.reason += "; Claude slow, offline shown first";
                log(r, source, marathiSource, SystemClock.elapsedRealtime() - t0);
                final String offline = r.offline, reason = r.reason, mid = r.id;
                final long t1 = SystemClock.elapsedRealtime();
                pool.execute(() -> {
                    ClaudeTranslator.Result lateResult = null;
                    try {
                        lateResult = f.get();
                    } catch (Throwable ignored) {
                    }
                    if (lateResult == null) {   // mr91: slow, then failed: Claude checks it when the network is back
                        Recheck.add(context, mid, source, offline, marathiSource, sender, chat);
                        return;
                    }
                    Routed r2 = new Routed();
                    r2.id = mid;
                    r2.offline = offline;
                    r2.reason = reason + "; Claude arrived late";
                    useClaude(context, r2, lateResult, source, marathiSource, fromSpeech);
                    log(r2, source, marathiSource, SystemClock.elapsedRealtime() - t1);
                    try {
                        late.arrived(r2);
                    } catch (Throwable ignored) {
                    }
                });
                return r;
            } catch (Throwable e) {
                c = null;
            }
        }
        if (c != null) {
            useClaude(context, r, c, source, marathiSource, fromSpeech);
        } else {
            if (r.offline.isEmpty() && "claude".equals(mode)) {
                try {
                    r.offline = ChatTranslate.translate(context, source, marathiSource);
                } catch (Throwable ignored) {
                }
            }
            r.text = r.offline;
            r.route = "offline_unsure";
            r.reason += ClaudeTranslator.online(context) ? "; Claude failed" : "; no signal";
            if (!r.chatMessage) Recheck.add(context, r.id, source, r.offline, marathiSource, sender, chat);   // mr91: Claude checks it when the network returns
        }
        log(r, source, marathiSource, SystemClock.elapsedRealtime() - t0);
        return r;
    }


    /**
     * mr76: the source text Claude gets for a main-screen line. A checked draft the speaker approved (and maybe
     * edited) wins over what the mic heard; otherwise what was heard or typed; otherwise the offline translator's
     * prepared text. Pure, for tests.
     */
    public static String claudeSource(String approved, String recognised, String prepared) {
        if (approved != null && !approved.trim().isEmpty()) return approved.trim();
        if (recognised != null && !recognised.trim().isEmpty()) return recognised.trim();
        return prepared;
    }

    /**
     * mr74 (owner 2026-12-12): why a main-screen line should go
     * to Claude, or null to keep the offline translation. Same rules as everywhere else (Settings): Claude off or
     * "offline only" -> null; "always Claude" -> always; auto -> long lines, or roundTrip (>= 0) below the setting.
     */
    public static String needsClaude(Context context, String source, boolean marathiSource, double roundTrip) {
        if (source == null || source.trim().isEmpty() || !ClaudeTranslator.enabled(context)) return null;
        // mr113 (owner 12-19): Translate-screen practice never asks Claude
        if (nie.translator.rtranslator.family.Practice.on()) return null;
        String mode = route(context);
        if ("offline".equals(mode)) return null;
        if ("claude".equals(mode)) return "always Claude";
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        int maxWords = marathiSource ? intPref(prefs, PREF_WORDS_MR, DEFAULT_WORDS_MR) : intPref(prefs, PREF_WORDS, DEFAULT_WORDS);
        if (Trivial.fixed(source, marathiSource) != null) return null;   // mr112: the fixed list never needs Claude
        String why = hardReason(source, "x", roundTrip, maxWords, intPref(prefs, PREF_ROUND_TRIP, DEFAULT_ROUND_TRIP));
        if (ROUTE_LONG.equals(mode)) return why.isEmpty() ? null : why;   // the mr111 rule
        return why.isEmpty() ? DEFAULT_WHY : why;   // mr112: Claude for everything
    }

    /**
     * mr74: Claude for a line whose offline translation is already made (the main screen's, with the culture layer).
     * Waits up to the wait setting; then returns route "claude", or "offline_waiting" (late gets Claude's version
     * when it gets through), or "offline_unsure" (Claude failed / no signal). Off the main thread.
     */
    public static Routed claude(final Context context, final String source, final boolean marathiSource, final String offline,
                                final String reason, final String sender, final boolean fromSpeech, final Late late) {
        return claude(context, null, source, marathiSource, offline, reason, sender, fromSpeech, late);
    }

    /** mr92: mid = the id the caller already gave this line (History), or null for a new one. */
    public static Routed claude(final Context context, final String mid, final String source, final boolean marathiSource, final String offline,
                                final String reason, final String sender, final boolean fromSpeech, final Late late) {
        return claude(context, mid, source, marathiSource, offline, reason, sender, fromSpeech, late, null);
    }

    /** mr113: hideJob = the Translate screen's Hide job; while it is private nothing is saved or queued (see Hide.Job). */
    public static Routed claude(final Context context, final String mid, final String source, final boolean marathiSource, final String offline,
                                final String reason, final String sender, final boolean fromSpeech, final Late late,
                                final nie.translator.rtranslator.family.Hide.Job hideJob) {
        final Routed r = new Routed();
        r.hideJob = hideJob;
        if (mid != null && !mid.isEmpty()) r.id = mid;
        r.offline = offline == null ? "" : offline;
        r.reason = reason;
        final long t0 = SystemClock.elapsedRealtime();
        final java.util.concurrent.Future<ClaudeTranslator.Result> f = pool.submit(() -> ClaudeTranslator.translate(context, source, marathiSource, null, sender, null));
        int wait = Math.max(1, intPref(PreferenceManager.getDefaultSharedPreferences(context), PREF_WAIT, DEFAULT_WAIT));
        ClaudeTranslator.Result c = null;
        try {
            c = f.get(wait * 1000L, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.TimeoutException slow) {
            r.text = r.offline;
            r.route = "offline_waiting";
            r.reason += "; Claude slow, offline shown first";
            log(r, source, marathiSource, SystemClock.elapsedRealtime() - t0);
            final long t1 = SystemClock.elapsedRealtime();
            pool.execute(() -> {
                ClaudeTranslator.Result lateResult = null;
                try {
                    lateResult = f.get();
                } catch (Throwable ignored) {
                }
                if (lateResult == null || lateResult.text == null || lateResult.text.trim().isEmpty()) {
                    if (!r.priv()) Recheck.add(context, r.id, source, r.offline, marathiSource, sender, null);   // mr91
                    return;
                }
                Routed r2 = new Routed();
                r2.hideJob = hideJob;
                r2.id = r.id;
                r2.offline = r.offline;
                r2.reason = reason + "; Claude arrived late";
                useClaude(context, r2, lateResult, source, marathiSource, fromSpeech);
                log(r2, source, marathiSource, SystemClock.elapsedRealtime() - t1);
                if (late != null) {
                    try {
                        late.arrived(r2);
                    } catch (Throwable ignored) {
                    }
                }
            });
            return r;
        } catch (Throwable e) {
            c = null;
        }
        if (c != null && c.text != null && !c.text.trim().isEmpty()) {
            useClaude(context, r, c, source, marathiSource, fromSpeech);
        } else {
            r.text = r.offline;
            r.route = "offline_unsure";
            r.reason += ClaudeTranslator.online(context) ? "; Claude failed" : "; no signal";
            if (!r.priv()) Recheck.add(context, r.id, source, r.offline, marathiSource, sender, null);   // mr91
        }
        log(r, source, marathiSource, SystemClock.elapsedRealtime() - t0);
        return r;
    }

    /** Fills r from Claude's answer (text, notes, flags, teacher row for retraining). */
    static void useClaude(Context context, Routed r, ClaudeTranslator.Result c, String source, boolean marathiSource, boolean fromSpeech) {
        r.claude = c.text;
        r.model = c.model;
        r.text = c.text;
        r.route = "claude";
        r.romanized = c.romanized;
        if (r.romanized == null || r.romanized.trim().isEmpty()) {   // mr74: Claude no longer writes it; made on the phone
            String mr = marathiSource ? source : c.text;
            r.romanized = nie.translator.rtranslator.culture.Romanizer.hasDevanagari(mr) ? nie.translator.rtranslator.culture.Romanizer.romanize(mr) : "";
        }
        r.sourceClean = c.sourceClean;
        // mr113 (H1): a hidden line teaches nothing and shares nothing, even if Hide is off by the time Claude answers
        if (!r.chatMessage && !r.priv()) nie.translator.rtranslator.family.VoiceShare.attachClean(context, source, c.sourceClean);   // mr63; mr109: not chats
        r.notes.addAll(c.notes);
        r.flags.addAll(c.flags);
        // Claude's translation as a teacher example for the offline retrain: only for people who opted in to
        // training, from every place that translates (WhatsApp, quick translate, typing). No names.
        // mr109 kept Gappa Chat out; mr114 (owner chose 12-19) lets the chat lines you SEND in under the same opt-in
        final Context app = context.getApplicationContext();
        if (r.priv()) return;
        List<String[]> rows = new java.util.ArrayList<>();
        rows.add(new String[]{"claude", marathiSource ? "mr" : "en", r.offline, c.text, source, r.offline,
                "claude api " + c.model + "; route " + r.reason + "; v3; single AI, not confirmed"});
        // mr70: what the recogniser heard and what Claude says was meant: the weekly run learns repeated
        // mishearings from these and ships a small offline fix list (AsrFixes)
        // mr71: typed messages too ("typo_clean": चालले -> चालेल), learned into a separate typed list
        if (c.sourceClean != null && !c.sourceClean.trim().isEmpty() && !c.sourceClean.trim().equals(source.trim()))
            rows.add(new String[]{fromSpeech ? "asr_clean" : "typo_clean", marathiSource ? "mr" : "en",
                    source, c.sourceClean.trim(), source, "", fromSpeech ? "claude clean; speech; v1" : "claude clean; typed; v1"});
        if (r.chatMessage) {
            // mr114 (reviews): chat lines are never written at translation time. A sent one carries its rows as data
            // (ChatTraining decides at relay acceptance, with the chat yes); a received one never has any.
            if (!r.chatReceived) r.trainingRows = rows;
            return;
        }
        if (!trainingAllowed(false, false, false, nie.translator.rtranslator.family.Privacy.shareTraining(app), false)) return;
        for (String[] w : rows) nie.translator.rtranslator.tools.CorrectionsLog.get(app).log(w[0], w[1], w[2], w[3], w[4], w[5], w[6]);
    }

    private static void log(Routed r, String source, boolean marathiSource, long ms) {
        new Diagnostics.Row("route").engine(r.route).workMs(ms).chars(source.length())
                .note((marathiSource ? "mr>en " : "en>mr ") + r.reason + (r.roundTrip >= 0 ? String.format(Locale.US, " rt %.1f", r.roundTrip) : "")).log();
    }

    /** The short note shown under an unsure translation. */
    public static final String UNSURE_NOTE = "⚠ Offline, check carefully";
    public static final String UNSURE_NOTE_MR = "⚠ ऑफलाइन भाषांतर, नीट तपासा";
    public static final String WAITING_NOTE_MR = "⏳ सध्या ऑफलाइन (नेटवर्क मंद); Claude चे भाषांतर आल्यावर बदलेल";
    /** mr68: shown while Claude's version is still on its way. */
    public static final String WAITING_NOTE = "⏳ Offline for now (slow signal); Claude's version will replace it";
    /** Warning colour for unsure text (amber, readable on light and dark). */
    public static final int UNSURE_COLOR = 0xFF8A4B00;
}

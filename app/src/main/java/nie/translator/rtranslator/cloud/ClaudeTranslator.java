/*
 * RTranslator Marathi (mr43): "Claude mode". the owner (2026-12-11) chose the Claude API for the best
 * translations while designing and testing, paying as he goes. WhatsApp messages and replies are
 * translated by Claude when the mode is on, a key is set and the phone is online; otherwise the offline
 * translator is used as before.
 *
 * mr44: the system prompt is the ruleset the owner's claude.ai chat wrote (mr60: kept on the family relay, not in
 * the APK; it has private family names), cached by the API, plus his own
 * "Translation rules" from Settings on top. Claude answers in the ruleset's JSON (translation,
 * cleaned source, romanization, notes, flags). The sender name goes along for verb gender, and the
 * chat's last few messages as context.
 *
 * The API key is kept encrypted on the phone (Android Keystore) and is never logged or sent anywhere
 * but api.anthropic.com.
 *
 * Licensed under the Apache License, Version 2.0.
 */

package nie.translator.rtranslator.cloud;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.os.SystemClock;
import android.util.Log;

import androidx.preference.PreferenceManager;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.models.beta.AnthropicBeta;
import com.anthropic.models.beta.messages.BetaContentBlock;
import com.anthropic.models.beta.messages.BetaMessage;
import com.anthropic.models.beta.messages.BetaOutputConfig;
import com.anthropic.models.beta.messages.MessageCreateParams;

import java.util.ArrayList;
import java.util.List;

import nie.translator.rtranslator.tools.Diagnostics;

public final class ClaudeTranslator {
    public static final String PREF_ON = "claudeMode";
    public static final String PREF_MODEL = "claudeModel";
    public static final String PREF_RULES = "claudeRules";
    /**
     * Recheck item 6 (mr69): own-key phones default to Sonnet 5.5 so a tester doesn't pay Opus prices by
     * accident. Family codes are unaffected (the relay sets each code's model). Opus stays in Settings.
     */
    public static final String DEFAULT_MODEL = "claude-sonnet-5-5";
    private static final String TAG = "ClaudeTranslator";
    private static AnthropicClient client;
    private static String clientKey;

    public static final class Result {
        public final String text, model;
        public final long ms;
        /** mr44: from the owner's ruleset JSON (empty when Claude answered in plain text) */
        public String sourceClean = "", romanized = "", direction = "";
        public final List<String> notes = new ArrayList<>(), flags = new ArrayList<>();

        Result(String text, String model, long ms) {   // mr91: also built by Recheck
            this.text = text;
            this.model = model;
            this.ms = ms;
        }
    }

    private ClaudeTranslator() {
    }

    /** Public build: the region the prompts mention (-Pregion, default Maharashtra). See docs/adapting.md. */
    static final String REGION = nie.translator.rtranslator.BuildConfig.REGION;
    /** Used only if the ruleset asset (assets/claude/ruleset.md) can't be read. */
    static final String FALLBACK_SYSTEM = "You are a Marathi-English interpreter for everyday messages between family and friends (" + REGION + "). "
            + "Translate Marathi to natural English, and English to relaxed everyday spoken Marathi with the respectful tumhi form. "
            + "Only translate. Return only JSON: {\"translation\": \"\", \"source_clean\": \"\"}";   // mr83: short, like SHORT_OUTPUT
    /**
     * mr74 (owner 2026-12-12 for cost and speed): the app shows only the
     * translation and flags, and computes the romanization itself. source_clean stays (only when something was fixed)
     * because the weekly run learns mishearings and typing slips from it. Overrides the ruleset's longer Output section.
     */
    static final String SHORT_OUTPUT = "Output for this app (this replaces the Output format above): return only compact JSON on one line, "
            + "{\"translation\": \"...\", \"source_clean\": \"\"}. "
            + "source_clean: the input with dictation or typing errors fixed, or empty when nothing needed fixing. "
            + "No flags, direction, romanized or notes fields, and no text outside the JSON. "   // mr91: flags dropped (owner 12-13)
            + "If part of the message is unclear, put [unclear] in the translation at that spot.";
    /**
     * mr122 (owner request: Claude notes back in the Translate screen, regular and face to face; messages stay
     * translation-only for cost). Translate screen only.
     */
    static final String NOTES_OUTPUT = "Output for this app (this replaces the Output format above): return only compact JSON on one line, "
            + "{\"translation\": \"...\", \"source_clean\": \"\", \"notes\": []}. "
            + "source_clean: the input with dictation or typing errors fixed, or empty when nothing needed fixing. "
            + "notes: at most 2 short notes (one sentence each) for the reader, written in NOTES_LANGUAGE: cultural context, tone or "
            + "politeness, a word that could be misread, or a correction of what was probably meant. Empty [] when nothing is worth noting; "
            + "never restate the translation. No flags, direction or romanized fields, and no text outside the JSON. "
            + "If part of the message is unclear, put [unclear] in the translation at that spot.";

    /** mr60: placeholder the family relay replaces with the shared ruleset it holds. */
    static final String RELAY_RULESET = "{{RULESET}}";
    private static final String PREF_RS_TEXT = "claudeRulesetText", PREF_RS_VERSION = "claudeRulesetVersion", PREF_RS_TIME = "claudeRulesetTime";

    /**
     * mr60: the ruleset (the owner's claude.ai rules; has family names) is no longer in the APK. Relay users send the
     * placeholder and the relay puts the current shared version in. Own-key users keep a copy fetched from the relay
     * (needs a family code or an approved access request), refreshed once a day; without one, a short generic prompt.
     * Call off the main thread.
     */
    static String ruleset(Context context) {
        String key = ClaudeKey.get(context);
        if (isFamilyCode(key)) return RELAY_RULESET;
        android.content.SharedPreferences p = PreferenceManager.getDefaultSharedPreferences(context);
        if (System.currentTimeMillis() - p.getLong(PREF_RS_TIME, 0) > 24 * 3600 * 1000L) refreshRuleset(context);
        String t = p.getString(PREF_RS_TEXT, "");
        if (t != null && !t.trim().isEmpty()) return t;
        String bundled = bundledRuleset(context);
        return bundled.isEmpty() ? FALLBACK_SYSTEM : bundled;
    }

    private static String bundled;

    /**
     * Public build: the generic ruleset shipped in assets/claude/ruleset.md ({{REGION}} filled in), used by phones with
     * their own Anthropic key and no relay. Edit that file to adapt the translator to your people and region.
     */
    static synchronized String bundledRuleset(Context context) {
        if (bundled != null) return bundled;
        try (java.io.InputStream in = context.getAssets().open("claude/ruleset.md")) {
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            bundled = bo.toString("UTF-8").replace("{{REGION}}", REGION);
        } catch (Exception e) {
            bundled = "";
        }
        return bundled;
    }

    public static int rulesetVersion(Context context) {
        String key = ClaudeKey.get(context);
        if (isFamilyCode(key)) return -1;   // the relay's current one
        return PreferenceManager.getDefaultSharedPreferences(context).getInt(PREF_RS_VERSION, 0);
    }

    private static synchronized void refreshRuleset(Context context) {
        android.content.SharedPreferences p = PreferenceManager.getDefaultSharedPreferences(context);
        p.edit().putLong(PREF_RS_TIME, System.currentTimeMillis()).apply();   // at most one try a day
        String relay = relayUrl(context);
        if (!relay.startsWith("https://")) return;
        try {
            java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(relay + "/v1/ruleset").openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(15000);
            c.setRequestProperty("x-device-token", nie.translator.rtranslator.family.AccessRequest.deviceToken(context));
            try {
                if (c.getResponseCode() != 200) {
                    new Diagnostics.Row("claude_ruleset").note("not available: HTTP " + c.getResponseCode()).log();
                    return;
                }
                java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                try (java.io.InputStream in = c.getInputStream()) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
                }
                org.json.JSONObject j = new org.json.JSONObject(bo.toString("UTF-8"));
                p.edit().putString(PREF_RS_TEXT, j.getString("text")).putInt(PREF_RS_VERSION, j.optInt("version")).apply();
                new Diagnostics.Row("claude_ruleset").note("v" + j.optInt("version")).log();
            } finally {
                c.disconnect();
            }
        } catch (Exception e) {
            new Diagnostics.Row("claude_ruleset").note("fetch failed: " + e.getClass().getSimpleName()).log();
        }
    }

    /** On, with a key. */
    public static boolean enabled(Context context) {
        return PreferenceManager.getDefaultSharedPreferences(context).getBoolean(PREF_ON, false) && !ClaudeKey.get(context).isEmpty();
    }

    public static boolean online(Context context) {
        try {
            ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
            NetworkCapabilities nc = cm == null ? null : cm.getNetworkCapabilities(cm.getActiveNetwork());
            return nc != null && nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        } catch (Exception e) {
            return true;
        }
    }

    public static String model(Context context) {
        String m = PreferenceManager.getDefaultSharedPreferences(context).getString(PREF_MODEL, DEFAULT_MODEL);
        return m == null || m.trim().isEmpty() ? DEFAULT_MODEL : m.trim();
    }

    /** the owner's own "Translation rules" from Settings, or "" (sent after the cached ruleset). */
    static String rules(Context context) {
        String rules = PreferenceManager.getDefaultSharedPreferences(context).getString(PREF_RULES, "");
        if (rules == null || rules.trim().isEmpty()) return "";
        return "The user's own translation rules. They come on top of everything above; always follow them:\n" + rules.trim();
    }

    /** mr51: a family code (rtf-…) instead of an Anthropic key: requests go to the family relay. */
    public static boolean isFamilyCode(String key) {
        return key != null && key.startsWith("rtf-");
    }

    public static final String PREF_RELAY = "claudeRelayUrl";

    /** The relay address: Settings override, else the one built in (repo variable CLAUDE_RELAY_URL). */
    public static String relayUrl(Context context) {
        String u = PreferenceManager.getDefaultSharedPreferences(context).getString(PREF_RELAY, "");
        u = u == null ? "" : u.trim();
        if (u.isEmpty()) u = nie.translator.rtranslator.BuildConfig.CLAUDE_RELAY_URL == null ? "" : nie.translator.rtranslator.BuildConfig.CLAUDE_RELAY_URL.trim();
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        return u;
    }

    private static String clientBase;

    /** mr115: where calls go: a separate call relay if the build sets one (-PcallRelayUrl), else the main relay. */
    public static String callRelayUrl(Context context) {
        String u = nie.translator.rtranslator.BuildConfig.CALL_RELAY_URL == null ? "" : nie.translator.rtranslator.BuildConfig.CALL_RELAY_URL.trim();
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        return u.startsWith("https://") ? u : relayUrl(context);
    }

    private static AnthropicClient captionClient;
    private static String captionKey, captionBase;

    /**
     * Build 8 (A1): this person allows Claude on calls: a code or key is set and "Translate offline only" is off.
     * A settled choice, not the connection (a phone that's briefly offline still allows it).
     */
    public static boolean callCloudAllowed(Context context) {
        return enabled(context) && !"offline".equals(Router.route(context)) && !ClaudeKey.get(context).isEmpty();
    }

    private static AnthropicClient slowCaptionClient;
    private static String slowCaptionKey, slowCaptionBase;

    /** Build 8 (review A3): Hard topic waits up to 15 s, so its requests get a longer timeout than the 10 s caption one. */
    private static synchronized AnthropicClient captionClient(Context context, boolean careful) {
        if (!careful) return captionClient(context);
        String key = ClaudeKey.get(context);
        if (key.isEmpty()) return null;
        String base = isFamilyCode(key) ? callRelayUrl(context) : "";
        if (isFamilyCode(key) && !base.startsWith("https://")) return null;
        if (slowCaptionClient == null || !key.equals(slowCaptionKey) || !base.equals(slowCaptionBase)) {
            AnthropicOkHttpClient.Builder b = AnthropicOkHttpClient.builder().apiKey(key).maxRetries(0).timeout(java.time.Duration.ofSeconds(16));
            if (!base.isEmpty()) b.baseUrl(base);
            slowCaptionClient = b.build();
            slowCaptionKey = key;
            slowCaptionBase = base;
        }
        return slowCaptionClient;
    }

    /** mr115: the client for call captions: family codes go to the call relay; an own key goes straight to Anthropic. */
    private static synchronized AnthropicClient captionClient(Context context) {
        String key = ClaudeKey.get(context);
        if (key.isEmpty()) return null;
        String base = isFamilyCode(key) ? callRelayUrl(context) : "";
        if (isFamilyCode(key) && !base.startsWith("https://")) return null;
        if (captionClient == null || !key.equals(captionKey) || !base.equals(captionBase)) {
            AnthropicOkHttpClient.Builder b = AnthropicOkHttpClient.builder().apiKey(key).maxRetries(0).timeout(java.time.Duration.ofSeconds(10));
            if (!base.isEmpty()) b.baseUrl(base);
            captionClient = b.build();
            captionKey = key;
            captionBase = base;
        }
        return captionClient;
    }

    private static synchronized AnthropicClient client(Context context) {
        String key = ClaudeKey.get(context);
        if (key.isEmpty()) return null;
        String base = isFamilyCode(key) ? relayUrl(context) : "";
        if (isFamilyCode(key) && !base.startsWith("https://")) {
            new Diagnostics.Row("claude_translation").note("family code but no relay address (Settings > Claude mode)").log();
            return null;
        }
        if (client == null || !key.equals(clientKey) || !base.equals(clientBase)) {
            AnthropicOkHttpClient.Builder b = AnthropicOkHttpClient.builder().apiKey(key).maxRetries(2).timeout(java.time.Duration.ofSeconds(60));
            if (!base.isEmpty()) b.baseUrl(base);   // the relay answers like the Claude API
            client = b.build();
            clientKey = key;
            clientBase = base;
        }
        return client;
    }

    /**
     * Claude's translation, or null when the mode is off, there is no key, the phone is offline or the
     * call failed (the caller then uses the offline translation). Call off the main thread.
     * earlier: the chat's last few messages, oldest first, as "Name: text" (context only).
     * sender: who wrote the message (for verb gender), chat: who it's to / from; either may be null.
     */
    public static Result translate(Context context, String text, boolean toEnglish, List<String> earlier) {
        return translate(context, text, toEnglish, earlier, null, null);
    }

    public static Result translate(Context context, String text, boolean toEnglish, List<String> earlier, String sender, String chat) {
        return translate(context, text, toEnglish, earlier, sender, chat, false);
    }

    /** mr122: withNotes = Translate screen (and face to face): Claude adds short notes in the phone owner's language. */
    public static Result translate(Context context, String text, boolean toEnglish, List<String> earlier, String sender, String chat, boolean withNotes) {
        if (text == null || text.trim().isEmpty() || !enabled(context) || !online(context)) return null;
        if ("offline".equals(Router.route(context))) return null;   // mr112 (review): offline only holds at the request itself
        AnthropicClient c = client(context);
        if (c == null) return null;
        String model = model(context);
        StringBuilder user = new StringBuilder();
        user.append("Direction: ").append(toEnglish ? "mr-en (Marathi to English)" : "en-mr (English to Marathi)").append('\n');
        if (sender != null && !sender.trim().isEmpty()) user.append("Sender: ").append(sender.trim()).append('\n');
        if (chat != null && !chat.trim().isEmpty() && !chat.trim().equalsIgnoreCase(sender == null ? "" : sender.trim()))
            user.append(toEnglish ? "Chat: " : "Addressee: ").append(chat.trim()).append('\n');
        if (earlier != null && !earlier.isEmpty()) {
            user.append("Earlier messages in this chat, for context only (do not translate them):\n");
            for (String e : earlier) user.append("- ").append(e.replaceAll("\\s+", " ").trim()).append('\n');
        }
        user.append("\nMessage to translate:\n").append(text.trim());
        long t0 = SystemClock.elapsedRealtime();
        try {
            List<com.anthropic.models.beta.messages.BetaTextBlockParam> sys = new ArrayList<>();
            // the ruleset is the same on every call: cached, so later calls pay about a tenth for it
            sys.add(com.anthropic.models.beta.messages.BetaTextBlockParam.builder().text(ruleset(context))
                    .cacheControl(com.anthropic.models.beta.messages.BetaCacheControlEphemeral.builder().build()).build());
            String rules = rules(context);
            if (!rules.isEmpty()) sys.add(com.anthropic.models.beta.messages.BetaTextBlockParam.builder().text(rules).build());
            sys.add(com.anthropic.models.beta.messages.BetaTextBlockParam.builder().text(withNotes
                    ? NOTES_OUTPUT.replace("NOTES_LANGUAGE", nie.translator.rtranslator.family.MyLanguage.isMarathi(context) ? "Marathi (Devanagari)" : "English")
                    : SHORT_OUTPUT).build());   // mr74, mr122
            MessageCreateParams.Builder p = MessageCreateParams.builder()
                    .model(model)
                    .maxTokens(4000L)   // mr85: mr83's tight ceiling cut Claude off mid-answer (fell back to offline)
                    .systemOfBetaTextBlockParams(sys)
                    .addUserMessage(user.toString())
                    .outputConfig(BetaOutputConfig.builder().effort(BetaOutputConfig.Effort.LOW).build());
            if (!model.contains("haiku")) {
                // a refused request is retried on another model by the API, instead of giving nothing
                p.fallbacksDefault().addBeta(AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01);
            }
            BetaMessage m = c.beta().messages().create(p.build());
            long ms = SystemClock.elapsedRealtime() - t0;
            String stop = m.stopReason().map(Object::toString).orElse("");
            StringBuilder out = new StringBuilder();
            for (BetaContentBlock b : m.content()) b.text().ifPresent(t -> out.append(t.text()));
            Result r = parse(out.toString(), m.model().toString(), ms);
            new Diagnostics.Row("claude_translation").engine(m.model().toString() + (isFamilyCode(ClaudeKey.get(context)) ? " via relay" : "")).workMs(ms).chars(text.length())
                    .note((toEnglish ? "mr>en" : "en>mr") + " in " + m.usage().inputTokens() + " cached " + m.usage().cacheReadInputTokens().orElse(0L)
                            + " wrote " + m.usage().cacheCreationInputTokens().orElse(0L)
                            + " out " + m.usage().outputTokens() + (r != null && !r.flags.isEmpty() ? " flagged" : "")
                            + (stop.isEmpty() || stop.contains("end_turn") ? "" : " stop " + stop)).log();
            return r;
        } catch (Throwable e) {
            // never log the key: only the error class and HTTP status text
            new Diagnostics.Row("claude_translation").workMs(SystemClock.elapsedRealtime() - t0)
                    .note("failed: " + e.getClass().getSimpleName() + (e.getMessage() == null ? "" : " " + e.getMessage().replaceAll("sk-ant-[A-Za-z0-9_-]+", "[key]").replaceAll("rtf-[a-z0-9]+", "[code]"))).log();
            Log.w(TAG, "Claude call failed: " + e.getClass().getSimpleName());
            return null;
        }
    }

    /** Careful mode: the subject is hard, the speaker is going slowly; meaning matters more than speed. */
    static final String CAREFUL_NOTE = "\n\nCareful mode: the speakers are on a complicated subject and slowed down for accuracy. "
            + "Use the earlier lines to get names, numbers, places and technical words right; keep the exact meaning, "
            + "including any condition, negation or number. Still reply with the translation only.";

    /** mr115: the caption model (owner 12-19; the relay allows it per request). */
    public static final String CAPTION_MODEL = "claude-haiku-5-5";

    /** mr115: the short call-only prompt (no ruleset: speed matters more than polish for a caption). Pure, for tests. */
    static String captionSystem(boolean toEnglish) {
        return "You write live captions for a family video call between Marathi and English speakers (" + REGION + ", "
                + "everyday spoken Marathi). Translate the spoken line " + (toEnglish ? "from Marathi into English" : "from English into Marathi") + ". "
                + "It came from speech recognition: silently fix obvious mishearings, keep the meaning, keep it short and natural. "
                // mr126: people mix languages; the recogniser then writes the other one in its own letters
                + (toEnglish ? "If it is English words spelled in Marathi letters, the speaker spoke English: write what they said in English. "
                : "If it is Marathi words spelled in English letters, the speaker spoke Marathi: write what they said. "
                + "Write Marathi in Devanagari, the way family talks, not formal. Use the speaker's gender for verbs. ")
                + "Reply with the translation only: no quotes, no notes, no other text.";
    }

    /** mr115: the user part of a caption request. Pure, for tests. */
    static String captionUser(String text, String speaker, String listener, List<String> earlier) {
        StringBuilder u = new StringBuilder();
        if (speaker != null && !speaker.trim().isEmpty()) u.append("Speaker: ").append(speaker.trim()).append('\n');
        if (listener != null && !listener.trim().isEmpty()) u.append("Listener: ").append(listener.trim()).append('\n');
        if (earlier != null && !earlier.isEmpty()) {
            u.append("Just said before (context only):\n");
            for (String e : earlier) u.append("- ").append(e.replaceAll("\\s+", " ").trim()).append('\n');
        }
        u.append("\nLine: ").append(text.trim());
        return u.toString();
    }

    /** mr115: Claude's plain-text caption answer, cleaned; "" when it isn't usable. Pure, for tests. */
    static String captionClean(String answer) {
        String a = answer == null ? "" : answer.trim();
        if (a.startsWith("```")) return "";
        if (a.length() >= 2 && (a.startsWith("\"") && a.endsWith("\"") || a.startsWith("“") && a.endsWith("”"))) a = a.substring(1, a.length() - 1).trim();
        return a.length() > 600 ? "" : a;
    }

    /**
     * mr115: one live-caption translation with Haiku, low effort, thinking off, short output. null when Claude is off,
     * offline, set to "offline only" or the call failed (the caller uses the phone's own translator). Off the main thread.
     */
    public static String caption(Context context, String text, boolean toEnglish, String speaker, String listener, List<String> earlier) {
        return caption(context, text, toEnglish, speaker, listener, earlier, false);
    }

    /**
     * careful (owner 12-19 for complicated subjects): the person's own model (Opus or
     * Sonnet, as for chat; the relay uses the code's model for anything that isn't Haiku), thinking left on at low effort,
     * more of the call as context. Slower (a few seconds), better on hard subjects.
     */
    public static String caption(Context context, String text, boolean toEnglish, String speaker, String listener, List<String> earlier, boolean careful) {
        if (text == null || text.trim().isEmpty() || !enabled(context) || !online(context)) return null;
        if ("offline".equals(Router.route(context))) return null;
        AnthropicClient c = captionClient(context, careful);
        if (c == null) return null;
        long t0 = SystemClock.elapsedRealtime();
        try {
            String mdl = careful ? model(context) : CAPTION_MODEL;
            if (careful && mdl.contains("haiku")) mdl = DEFAULT_MODEL;
            MessageCreateParams.Builder p = MessageCreateParams.builder()
                    .model(mdl)
                    .maxTokens(careful ? 3000L : 400L)
                    .system(captionSystem(toEnglish) + (careful ? CAREFUL_NOTE : ""))
                    .addUserMessage(captionUser(text, speaker, listener, earlier))
                    .outputConfig(BetaOutputConfig.builder().effort(BetaOutputConfig.Effort.LOW).build());
            if (careful) p.fallbacksDefault().addBeta(AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01);
            else p.thinking(com.anthropic.models.beta.messages.BetaThinkingConfigDisabled.builder().build());
            BetaMessage m = c.beta().messages().create(p.build());
            long ms = SystemClock.elapsedRealtime() - t0;
            StringBuilder out = new StringBuilder();
            for (BetaContentBlock b : m.content()) b.text().ifPresent(t -> out.append(t.text()));
            String r = captionClean(out.toString());
            new Diagnostics.Row("call_caption_claude").engine(m.model().toString() + (isFamilyCode(ClaudeKey.get(context)) ? " via relay" : "")).workMs(ms)
                    .chars(text.length()).note((toEnglish ? "mr>en" : "en>mr") + (careful ? " careful" : "") + " in " + m.usage().inputTokens() + " out " + m.usage().outputTokens()
                            + (r.isEmpty() ? " unusable" : "")).log();
            return r.isEmpty() ? null : r;
        } catch (Throwable e) {
            new Diagnostics.Row("call_caption_claude").workMs(SystemClock.elapsedRealtime() - t0)
                    .note("failed: " + e.getClass().getSimpleName()).log();
            return null;
        }
    }

    /** Gappa Test build 3: the "What did they mean?" prompt. Pure, for tests. */
    static String meaningSystem(boolean readerMarathi) {
        return "You help two family members on a translated video call (Marathi and English, " + REGION + "). The listener "
                + "didn't understand a caption. Explain in plain, simple " + (readerMarathi ? "Marathi (Devanagari, everyday family Marathi)" : "English")
                + " what the speaker most likely meant, in one or two short sentences. The words came from speech recognition, so "
                + "they may be misheard: say what was most likely meant. If it is a common saying or a cultural reference, say what it means. "
                + "Reply with the explanation only.";
    }

    /** Gappa Test build 3: the user part of a "What did they mean?" request. Pure, for tests. */
    static String meaningUser(String said, String translated, boolean fromMarathi, String speaker, String listener) {
        StringBuilder u = new StringBuilder();
        if (speaker != null && !speaker.trim().isEmpty()) u.append("Speaker: ").append(speaker.trim()).append('\n');
        if (listener != null && !listener.trim().isEmpty()) u.append("Listener: ").append(listener.trim()).append('\n');
        u.append("They said (").append(fromMarathi ? "Marathi" : "English").append("): ").append(said == null ? "" : said.trim()).append('\n');
        if (translated != null && !translated.trim().isEmpty()) u.append("Caption shown: ").append(translated.trim()).append('\n');
        return u.toString();
    }

    /**
     * Gappa Test build 3: a simpler wording of one call caption, in the reader's language, with Haiku (only when the
     * person long-presses a caption). null when Claude is off, offline, offline-only, or it failed. Off the main thread.
     */
    public static String callMeaning(Context context, String said, String translated, boolean fromMarathi, boolean readerMarathi,
                                     String speaker, String listener) {
        if (said == null || said.trim().isEmpty() || !enabled(context) || !online(context)) return null;
        if ("offline".equals(Router.route(context))) return null;
        AnthropicClient c = captionClient(context);
        if (c == null) return null;
        long t0 = SystemClock.elapsedRealtime();
        try {
            MessageCreateParams.Builder p = MessageCreateParams.builder()
                    .model(CAPTION_MODEL)
                    .maxTokens(300L)
                    .system(meaningSystem(readerMarathi))
                    .addUserMessage(meaningUser(said, translated, fromMarathi, speaker, listener))
                    .thinking(com.anthropic.models.beta.messages.BetaThinkingConfigDisabled.builder().build())
                    .outputConfig(BetaOutputConfig.builder().effort(BetaOutputConfig.Effort.LOW).build());
            BetaMessage m = c.beta().messages().create(p.build());
            StringBuilder out = new StringBuilder();
            for (BetaContentBlock b : m.content()) b.text().ifPresent(t -> out.append(t.text()));
            String r = captionClean(out.toString());
            new Diagnostics.Row("call_meaning_claude").engine(m.model().toString()).workMs(SystemClock.elapsedRealtime() - t0)
                    .chars(said.length()).note("in " + m.usage().inputTokens() + " out " + m.usage().outputTokens()).log();
            return r.isEmpty() ? null : r;
        } catch (Throwable e) {
            new Diagnostics.Row("call_meaning_claude").workMs(SystemClock.elapsedRealtime() - t0).note("failed: " + e.getClass().getSimpleName()).log();
            return null;
        }
    }

    /**
     * mr91: one call for a batch of offline lines (Recheck). Same cached ruleset as a translation; outputSpec replaces
     * SHORT_OUTPUT. Claude's raw answer, or null when it can't be reached. Call off the main thread.
     */
    static String recheck(Context context, String userText, String outputSpec, int lines) {
        if (!enabled(context) || !online(context)) return null;
        if ("offline".equals(Router.route(context))) return null;   // mr112 (review): "Translate offline only" holds at the request itself
        AnthropicClient c = client(context);
        if (c == null) return null;
        String model = model(context);
        long t0 = SystemClock.elapsedRealtime();
        try {
            List<com.anthropic.models.beta.messages.BetaTextBlockParam> sys = new ArrayList<>();
            sys.add(com.anthropic.models.beta.messages.BetaTextBlockParam.builder().text(ruleset(context))
                    .cacheControl(com.anthropic.models.beta.messages.BetaCacheControlEphemeral.builder().build()).build());
            String rules = rules(context);
            if (!rules.isEmpty()) sys.add(com.anthropic.models.beta.messages.BetaTextBlockParam.builder().text(rules).build());
            sys.add(com.anthropic.models.beta.messages.BetaTextBlockParam.builder().text(outputSpec).build());
            MessageCreateParams.Builder p = MessageCreateParams.builder()
                    .model(model)
                    .maxTokens(8000L)
                    .systemOfBetaTextBlockParams(sys)
                    .addUserMessage(userText)
                    .outputConfig(BetaOutputConfig.builder().effort(BetaOutputConfig.Effort.LOW).build());
            if (!model.contains("haiku")) p.fallbacksDefault().addBeta(AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01);
            BetaMessage m = c.beta().messages().create(p.build());
            long ms = SystemClock.elapsedRealtime() - t0;
            StringBuilder out = new StringBuilder();
            for (BetaContentBlock b : m.content()) b.text().ifPresent(t -> out.append(t.text()));
            String stop = m.stopReason().map(Object::toString).orElse("");
            new Diagnostics.Row("claude_recheck").engine(m.model().toString() + (isFamilyCode(ClaudeKey.get(context)) ? " via relay" : "")).workMs(ms)
                    .note(lines + " lines in " + m.usage().inputTokens() + " cached " + m.usage().cacheReadInputTokens().orElse(0L)
                            + " wrote " + m.usage().cacheCreationInputTokens().orElse(0L) + " out " + m.usage().outputTokens()
                            + (stop.isEmpty() || stop.contains("end_turn") ? "" : " stop " + stop)).log();
            return out.toString();
        } catch (Throwable e) {
            new Diagnostics.Row("claude_recheck").workMs(SystemClock.elapsedRealtime() - t0)
                    .note("failed: " + e.getClass().getSimpleName() + (e.getMessage() == null ? "" : " " + e.getMessage().replaceAll("sk-ant-[A-Za-z0-9_-]+", "[key]").replaceAll("rtf-[a-z0-9]+", "[code]"))).log();
            return null;
        }
    }

    /**
     * The ruleset's JSON answer. mr80 (review of mr75): anything else (prose, an apology, JSON without a translation)
     * is null, so the offline translation stays instead of showing, speaking or learning from it. Pure, for tests.
     */
    static Result parse(String answer, String model, long ms) {
        String a = answer == null ? "" : answer.trim();
        if (a.isEmpty()) return null;
        int i = a.indexOf('{'), j = a.lastIndexOf('}');
        if (i >= 0 && j > i) {
            try {
                org.json.JSONObject o = new org.json.JSONObject(a.substring(i, j + 1));
                String t = o.optString("translation", "").trim();
                if (!t.isEmpty()) {
                    Result r = new Result(t, model, ms);
                    r.direction = o.optString("direction", "");
                    r.sourceClean = o.optString("source_clean", "").trim();
                    r.romanized = o.optString("romanized", "").trim();
                    addAll(r.notes, o.optJSONArray("notes"));
                    addAll(r.flags, o.optJSONArray("flags"));
                    return r;
                }
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private static void addAll(List<String> to, org.json.JSONArray arr) {
        if (arr == null) return;
        for (int k = 0; k < arr.length(); k++) {
            String v = arr.optString(k, "").trim();
            if (!v.isEmpty()) to.add(v);
        }
    }
}

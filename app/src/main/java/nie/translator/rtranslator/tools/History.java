/*
 * RTranslator Marathi (mr46): the running transcript (the owner, 2026-12-12: quick translations "don't
 * get logged anywhere I can see it"). Every translation the app shows (Quick translate, the main screen's
 * mics and typing, chat replies, copied text) is kept in files/history.json, newest last, up to 2000
 * lines, and shown on the Transcript screen. It stays on the phone (Send logs includes a copy and does
 * not delete it).
 *
 * Licensed under the Apache License, Version 2.0.
 */

package nie.translator.rtranslator.tools;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class History {
    public static final String FILE = "history.json";
    private static final int KEEP = 2000;
    private static final ExecutorService io = Executors.newSingleThreadExecutor();
    private static List<Item> items;
    private static final List<Runnable> listeners = new ArrayList<>();

    public static final class Item {
        public long time;
        /** mr92: the message id (Router.Routed.id); "" for lines kept before mr92. */
        public String id = "";
        public String from = "", to = "", source = "", translation = "", how = "", info = "";
        public boolean unsure;
        /** mr91: Claude's re-check when the network returned: "" (none), "same" or "changed"; alt = Claude's wording (same). */
        public String check = "", alt = "";
        /** mr105: the WhatsApp chat (conversation title) the line belongs to. Groups used to split by sender. */
        public String chat = "";

        /** mr105: my side of a WhatsApp chat (a reply sent through Gappa, or my own line WhatsApp showed). */
        public boolean mine() {
            return how.startsWith("WhatsApp reply to ") || how.startsWith("Chat reply to ") || how.startsWith("WhatsApp mine");
        }

        /** mr61-history: which History tab: "whatsapp", "quick" or "conversation" (from how; works for old entries). */
        public String tab() {
            if (how.startsWith("WhatsApp") || how.startsWith("Chat reply")) return "whatsapp";   // incl. mr105 "WhatsApp mine"
            // mr114: Quick translate retired; its old lines are conversation lines now
            return "conversation";
        }

        /** WhatsApp: the chat (sender or group name) the line belongs to; "" elsewhere. */
        public String thread() {
            if (!chat.isEmpty()) return chat;
            String h = how;
            for (String pre : new String[]{"WhatsApp from ", "WhatsApp reply to ", "Chat reply to "}) {
                if (h.startsWith(pre)) {
                    h = h.substring(pre.length());
                    int dot = h.indexOf(" · ");
                    return (dot >= 0 ? h.substring(0, dot) : h).trim();
                }
            }
            return "";
        }

        JSONObject json() throws Exception {
            return new JSONObject().put("time", time).put("id", id).put("from", from).put("to", to).put("source", source)
                    .put("translation", translation).put("how", how).put("info", info).put("unsure", unsure)
                    .put("check", check).put("alt", alt).put("chat", chat);
        }

        static Item of(JSONObject o) {
            Item i = new Item();
            i.time = o.optLong("time");
            i.id = o.optString("id");
            i.from = o.optString("from");
            i.to = o.optString("to");
            i.source = o.optString("source");
            i.translation = o.optString("translation");
            i.how = o.optString("how");
            i.info = o.optString("info");
            i.unsure = o.optBoolean("unsure");
            i.check = o.optString("check");
            i.alt = o.optString("alt");
            i.chat = o.optString("chat");
            return i;
        }
    }

    private History() {
    }

    /** from/to: "mr" or "en"; how: "Quick translate · Claude", "Main screen · offline"...; info: notes and flags. */
    public static void add(Context context, String from, String to, String source, String translation, String how, String info, boolean unsure) {
        add(context, null, from, to, source, translation, how, info, unsure);
    }

    /** mr92: id = the message id (Router.Routed.id), so a late Claude version or a re-check finds this exact line. */
    public static void add(Context context, String id, String from, String to, String source, String translation, String how, String info, boolean unsure) {
        add(context, id, from, to, source, translation, how, info, unsure, null);
    }

    /** mr105: chat = the WhatsApp conversation the line belongs to (null elsewhere). */
    public static void add(Context context, String id, String from, String to, String source, String translation, String how, String info, boolean unsure, String chat) {
        if (source == null || source.trim().isEmpty() || translation == null || translation.trim().isEmpty()) return;
        if (!nie.translator.rtranslator.family.Privacy.keepHistory(context)) return;   // mr57: each person's choice
        Item i = new Item();
        i.chat = chat == null ? "" : chat.trim();
        i.time = System.currentTimeMillis();
        i.id = id == null ? "" : id;
        i.from = from;
        i.to = to;
        i.source = source.trim();
        i.translation = translation.trim();
        i.how = how == null ? "" : how;
        i.info = info == null ? "" : info.trim();
        i.unsure = unsure;
        final Context app = context.getApplicationContext();
        synchronized (History.class) {
            load(app);
            items.add(i);
            while (items.size() > KEEP) items.remove(0);
        }
        io.execute(() -> save(app));
        List<Runnable> ls;
        synchronized (listeners) {
            ls = new ArrayList<>(listeners);
        }
        for (Runnable r : ls) r.run();
    }

    /**
     * mr105 (owner 12-18: the WhatsApp history should hold both sides): one of my own lines that WhatsApp showed in its
     * notification (it lists my replies between theirs). Not translated (it's in my language, or already the Marathi I
     * sent). Skipped when the chat already has it (a reply sent through Gappa is logged as "WhatsApp reply to").
     */
    public static boolean addMine(Context context, String chat, String text, long when) {
        if (chat == null || chat.trim().isEmpty() || text == null || text.trim().isEmpty()) return false;
        if (!nie.translator.rtranslator.family.Privacy.keepHistory(context)) return false;
        final Context app = context.getApplicationContext();
        Item i = new Item();
        i.chat = chat.trim();
        i.time = when > 0 ? when : System.currentTimeMillis();
        i.source = text.trim();
        i.translation = "";
        i.how = "WhatsApp mine in " + i.chat;
        synchronized (History.class) {
            load(app);
            if (alreadyHas(items, i.chat, i.source)) return false;
            items.add(i);
            while (items.size() > KEEP) items.remove(0);
        }
        io.execute(() -> save(app));
        List<Runnable> ls;
        synchronized (listeners) {
            ls = new ArrayList<>(listeners);
        }
        for (Runnable r : ls) r.run();
        return true;
    }

    /** The chat already holds this text as one of my lines (either side of a Gappa reply). Pure, for tests. */
    static boolean alreadyHas(List<Item> items, String chat, String text) {
        String t = text.trim();
        for (int k = items.size() - 1; k >= 0 && k >= items.size() - 600; k--) {
            Item i = items.get(k);
            if (!i.mine() || !chat.equalsIgnoreCase(i.thread())) continue;
            if (t.equals(i.source) || t.equals(i.translation)) return true;
        }
        return false;
    }

    /**
     * mr68: Claude's version arrived after the offline one was shown (slow signal). Replaces the newest
     * matching line (same source, still unsure) and keeps the offline text in its info. False if none.
     */
    public static boolean upgrade(Context context, String source, String translation, String how, String info) {
        return upgrade(context, source, translation, how, info, null);
    }

    /** mr86: check = BackCheck.note(...) (what each version says) in place of the offline Marathi. */
    public static boolean upgrade(Context context, String source, String translation, String how, String info, String check) {
        return upgrade(context, null, source, translation, how, info, check);
    }

    /** True if this is the line for that message: by id when both have one, else (lines from before mr92) by text. Pure. */
    static boolean matches(Item i, String id, String source) {
        if (id != null && !id.isEmpty() && !i.id.isEmpty()) return i.id.equals(id);
        return source != null && i.source.equals(source.trim());
    }

    /** mr92: by message id (falls back to the text only for lines without one). */
    public static boolean upgrade(Context context, String id, String source, String translation, String how, String info, String check) {
        if (translation == null || translation.trim().isEmpty()) return false;
        final Context app = context.getApplicationContext();
        boolean done = false;
        synchronized (History.class) {
            load(app);
            for (int k = items.size() - 1; k >= 0 && k >= items.size() - 400; k--) {
                Item i = items.get(k);
                if (!i.unsure || !matches(i, id, source)) continue;
                String offline = i.translation;
                i.translation = translation.trim();
                i.how = how == null ? i.how : how;
                i.info = ((info == null ? "" : info.trim() + "\n") + (check != null ? check : "Offline said first: " + offline)).trim();
                i.unsure = false;
                done = true;
                break;
            }
        }
        if (!done) return false;
        io.execute(() -> save(app));
        List<Runnable> ls;
        synchronized (listeners) {
            ls = new ArrayList<>(listeners);
        }
        for (Runnable r : ls) r.run();
        return true;
    }

    /**
     * mr91: Claude re-checked an offline line once the network returned (cloud/Recheck). Same meaning: the offline text
     * stays, its warning goes, alt keeps Claude's wording. Changed: Claude's version replaces it, with what the offline
     * one would have said. Background thread (the "It says" lines run the offline model). False if no line matched.
     */
    public static boolean recheck(Context context, String id, String source, String offline, String claude, boolean same, String why) {
        if (claude == null || claude.trim().isEmpty()) return false;
        final Context app = context.getApplicationContext();
        if (!nie.translator.rtranslator.family.Privacy.keepHistory(app)) return false;
        Item hit = null;
        synchronized (History.class) {
            load(app);
            for (int k = items.size() - 1; k >= 0 && k >= items.size() - 400; k--) {
                Item i = items.get(k);
                if (i.unsure && matches(i, id, source)) {
                    hit = i;
                    break;
                }
            }
        }
        if (hit == null) return false;
        String says = same ? BackCheck.note(app, claude, null) : BackCheck.changed(app, claude, offline == null ? hit.translation : offline);
        synchronized (History.class) {
            hit.unsure = false;
            if (same) {
                hit.check = "same";
                hit.alt = (claude.trim() + (says.isEmpty() ? "" : "\n" + says)).trim();
            } else {
                hit.check = "changed";
                hit.alt = why == null ? "" : why.trim();
                hit.translation = claude.trim();
                hit.info = says;   // Claude's version says (if needed) + Offline would have said
            }
        }
        io.execute(() -> save(app));
        List<Runnable> ls;
        synchronized (listeners) {
            ls = new ArrayList<>(listeners);
        }
        for (Runnable r : ls) r.run();
        return true;
    }

    public static synchronized List<Item> all(Context context) {
        load(context.getApplicationContext());
        return new ArrayList<>(items);
    }

    public static void addListener(Runnable r) {
        synchronized (listeners) {
            listeners.add(r);
        }
    }

    public static void removeListener(Runnable r) {
        synchronized (listeners) {
            listeners.remove(r);
        }
    }

    /** mr112 (F2): removes one line from this phone's History. Nothing in WhatsApp is touched. */
    public static void remove(Context context, Item item) {
        final Context app = context.getApplicationContext();
        synchronized (History.class) {
            load(app);
            if (!items.remove(item)) return;
        }
        if (item.id != null && !item.id.isEmpty()) nie.translator.rtranslator.cloud.Recheck.forget(app, java.util.Collections.singleton(item.id));   // mr114 (C7)
        io.execute(() -> save(app));
        for (Runnable r : new ArrayList<>(listeners)) try { r.run(); } catch (Throwable ignored) { }
    }

    /**
     * mr113 (the owner: multi-select delete in History): removes several lines at once, one save. Lines still waiting
     * for a Claude re-check can't come back: History.recheck only updates lines it still finds.
     */
    public static void removeAll(Context context, java.util.Collection<Item> gone) {
        if (gone == null || gone.isEmpty()) return;
        final Context app = context.getApplicationContext();
        java.util.Set<Item> drop = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Item, Boolean>());
        drop.addAll(gone);
        boolean any = false;
        synchronized (History.class) {
            load(app);
            for (java.util.Iterator<Item> it = items.iterator(); it.hasNext(); ) {
                if (drop.contains(it.next())) {
                    it.remove();
                    any = true;
                }
            }
        }
        if (!any) return;
        java.util.Set<String> ids = new java.util.HashSet<>();   // mr114 (review C7): their queued Claude re-checks go too
        for (Item i : drop) if (i.id != null && !i.id.isEmpty()) ids.add(i.id);
        nie.translator.rtranslator.cloud.Recheck.forget(app, ids);
        io.execute(() -> save(app));
        for (Runnable r : new ArrayList<>(listeners)) try { r.run(); } catch (Throwable ignored) { }
    }

    /** mr113: every line of one History tab ("whatsapp", "quick" or "conversation"). */
    public static synchronized List<Item> ofTab(Context context, String tab) {
        List<Item> out = new ArrayList<>();
        for (Item i : all(context)) if (tab.equals(i.tab())) out.add(i);
        return out;
    }

    /** mr57: deletes the history kept on this phone. */
    public static synchronized void clear(Context c) {
        items = new ArrayList<>();
        new File(c.getFilesDir(), FILE).delete();
        nie.translator.rtranslator.cloud.Recheck.clear(c);   // mr92: lines waiting for a re-check go too
        for (Runnable r : new ArrayList<>(listeners)) try { r.run(); } catch (Throwable ignored) { }
    }

    private static void load(Context c) {
        if (items != null) return;
        items = new ArrayList<>();
        File f = new File(c.getFilesDir(), FILE);
        if (!f.isFile()) return;
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) f.length()];
            int n = 0;
            while (n < b.length) {
                int r = in.read(b, n, b.length - n);
                if (r < 0) break;
                n += r;
            }
            JSONArray a = new JSONArray(new String(b, 0, n, StandardCharsets.UTF_8));
            for (int k = 0; k < a.length(); k++) items.add(Item.of(a.getJSONObject(k)));
        } catch (Exception ignored) {
        }
    }

    private static void save(Context c) {
        try {
            JSONArray a = new JSONArray();
            synchronized (History.class) {
                for (Item i : items) a.put(i.json());
            }
            File tmp = new File(c.getFilesDir(), FILE + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(a.toString().getBytes(StandardCharsets.UTF_8));
            }
            //noinspection ResultOfMethodCallIgnored
            tmp.renameTo(new File(c.getFilesDir(), FILE));
        } catch (Exception ignored) {
        }
    }
}

package nie.translator.rtranslator.notify;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The last few messages of each WhatsApp chat, as "Name: text", oldest first: the context Claude gets with a
 * new message or reply (replaces the chats store, removed when the chats screen went). Memory only: never saved,
 * never sent anywhere except as context in that chat's own Claude request. Empty again after a restart.
 */
public final class RecentMessages {
    private static final int KEEP = 8;
    private static final Map<String, ArrayDeque<String>> chats = new HashMap<>();

    private RecentMessages() {
    }

    public static synchronized void add(String chat, String line) {
        if (chat == null || chat.isEmpty() || line == null || line.trim().isEmpty()) return;
        ArrayDeque<String> d = chats.get(chat);
        if (d == null) chats.put(chat, d = new ArrayDeque<>());
        d.addLast(line.trim());
        while (d.size() > KEEP) d.removeFirst();
    }

    public static synchronized List<String> recent(String chat, int n) {
        ArrayDeque<String> d = chat == null ? null : chats.get(chat);
        List<String> out = new ArrayList<>();
        if (d == null) return out;
        List<String> all = new ArrayList<>(d);
        return new ArrayList<>(all.subList(Math.max(0, all.size() - n), all.size()));
    }
}

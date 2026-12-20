/*
 * RTranslator Marathi (mr25): text copied or shared from WhatsApp chats.
 *
 * Copying several WhatsApp messages gives lines like
 *   [1/5, 9:26 AM] Ravi Patil: नमस्कार, कसे आहात?
 * (exported chats: "12/10/26, 9:26 AM - Name: text"). mr24 sent all of it to the translator as one
 * block: the dates and names were translated too ("[12 / 10, 9: 26 AM]") and the last lines were
 * dropped. Now each message is taken out of its line and translated on its own.
 *
 * Plain Java, testable off the phone. Licensed under the Apache License, Version 2.0.
 */

package nie.translator.rtranslator.culture;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class WhatsAppText {
    public static final class Message {
        public final String sender;
        public final String text;
        /** mr33: the time WhatsApp shows on the message ("12/10, 9:26 AM"), or "" when the copy had none. */
        public final String when;

        Message(String sender, String text) {
            this(sender, text, "");
        }

        Message(String sender, String text, String when) {
            this.sender = sender;
            this.text = text;
            this.when = when == null ? "" : when;
        }
    }

    // [12/10, 9:26 AM] Name: text | [10/12/2026, 21:26] Name: text | 12/10/26, 9:26 AM - Name: text
    private static final Pattern LINE = Pattern.compile(
            "^[\\s\\u200E\\u200F]*\\[?\\s*(\\d{1,4}[/.\\-]\\d{1,2}(?:[/.\\-]\\d{2,4})?,?[\\s\\u202F\\u00A0]+\\d{1,2}[:.]\\d{2}(?:[:.]\\d{2})?"
                    + "(?:[\\s\\u202F\\u00A0]*[AaPp]\\.?\\s?[Mm]\\.?)?)\\s*\\]?\\s*(?:[-–]\\s*)?([^:\\n]{1,80}?):\\s?(.*)$");

    // mr30: "Name: text" lines without dates (a chat copied from Claude or another app)
    private static final Pattern NAME_LINE = Pattern.compile("^[\\s\\u200E\\u200F]*([\\p{L}][\\p{L}\\p{M}'’]*(?: [\\p{L}][\\p{L}\\p{M}'’]*){0,2}):\\s+(.*)$");
    private static final java.util.Set<String> NOT_NAMES = new java.util.HashSet<>(java.util.Arrays.asList(
            "note", "notes", "marathi", "english", "translation", "re", "ps", "step", "example", "answer", "question",
            "मराठी", "इंग्रजी", "उत्तर", "प्रश्न", "टीप", "https", "http"));

    private WhatsAppText() {
    }

    /** mr30: messages in "Name: text" lines (names used at least twice, at most three of them). */
    static List<Message> parseNamed(String text) {
        List<Message> out = new ArrayList<>();
        String[] lines = text.split("\\r?\\n");
        java.util.Map<String, Integer> counts = new java.util.HashMap<>();
        String first = null;
        for (String line : lines) {
            if (line.trim().isEmpty()) continue;
            Matcher m = NAME_LINE.matcher(line);
            if (first == null) first = m.matches() ? m.group(1).trim() : "";
            if (!m.matches()) continue;
            String n = m.group(1).trim();
            if (NOT_NAMES.contains(n.toLowerCase(java.util.Locale.ROOT))) continue;
            Integer c = counts.get(n);
            counts.put(n, c == null ? 1 : c + 1);
        }
        java.util.Set<String> senders = new java.util.HashSet<>();
        int matched = 0;
        for (java.util.Map.Entry<String, Integer> e : counts.entrySet()) {
            if (e.getValue() >= 2 || counts.size() <= 3) { senders.add(e.getKey()); matched += e.getValue(); }
        }
        boolean repeated = false;
        for (int c : counts.values()) repeated |= c >= 2;
        if (!repeated) return out;
        if (first == null || !senders.contains(first) || senders.size() > 3 || matched < 3) return out;
        String sender = null;
        StringBuilder body = null;
        for (String line : lines) {
            Matcher m = NAME_LINE.matcher(line);
            if (m.matches() && senders.contains(m.group(1).trim())) {
                if (body != null) addSplit(out, sender, body.toString(), senders);
                sender = m.group(1).trim();
                body = new StringBuilder(m.group(2).trim());
            } else if (body != null && line.trim().length() > 0) {
                body.append('\n').append(line.trim());
            }
        }
        if (body != null) addSplit(out, sender, body.toString(), senders);
        return out;
    }

    /** Lines joined by a copy ("Ravi: Ok Ravi: Hello") split again at the known names. */
    private static void addSplit(List<Message> out, String sender, String body, java.util.Set<String> senders) {
        StringBuilder alt = new StringBuilder();
        for (String n : senders) alt.append(alt.length() > 0 ? "|" : "").append(Pattern.quote(n));
        Matcher m = Pattern.compile("(?<=\\s)(" + alt + "):\\s+").matcher(body);
        int start = 0;
        String who = sender;
        while (m.find()) {
            String part = body.substring(start, m.start()).trim();
            if (!part.isEmpty()) out.add(new Message(who, part));
            who = m.group(1);
            start = m.end();
        }
        String part = body.substring(start).trim();
        if (!part.isEmpty()) out.add(new Message(who, part));
    }

    /** The messages in the text, or an empty list when it is not WhatsApp chat text. */
    public static List<Message> parse(String text) {
        List<Message> out = new ArrayList<>();
        if (text == null) return out;
        String sender = null, when = "";
        StringBuilder body = null;
        int matched = 0;
        for (String line : text.split("\\r?\\n")) {
            Matcher m = LINE.matcher(line);
            if (m.matches()) {
                if (body != null && body.toString().trim().length() > 0) out.add(new Message(sender, body.toString().trim(), when));
                when = m.group(1).replaceAll("[\\s\\u202F\\u00A0]+", " ").trim();
                sender = m.group(2).trim();
                body = new StringBuilder(m.group(3).trim());
                matched++;
            } else if (body != null) {
                if (line.trim().length() > 0) body.append('\n').append(line.trim());
            } else if (line.trim().length() > 0) {
                return parseNamed(text);   // text before the first message line: not a dated chat copy
            }
        }
        if (body != null && body.toString().trim().length() > 0) out.add(new Message(sender, body.toString().trim(), when));
        return matched > 0 ? out : parseNamed(text);
    }
}

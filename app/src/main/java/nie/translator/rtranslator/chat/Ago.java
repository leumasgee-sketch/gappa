/*
 * Gappa mr129 (owner 12-25): "3 days ago" in the language picked in Gappa. Android's own wording follows the phone's
 * system language, so a phone set to English showed English under Marathi chats.
 * Licensed under the Apache License, Version 2.0.
 */
package nie.translator.rtranslator.chat;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

final class Ago {
    private static final long MINUTE = 60_000L, HOUR = 60 * MINUTE, DAY = 24 * HOUR;

    private Ago() {
    }

    /** On its own line, so it starts with a capital in English. */
    static String label(long time, boolean marathi) {
        String s = text(time, System.currentTimeMillis(), marathi);
        return marathi ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    /** Inside a sentence. */
    static String text(long time, boolean marathi) {
        return text(time, System.currentTimeMillis(), marathi);
    }

    /** Minutes, then hours up to a day, then calendar days up to a week, then the date. A clock running ahead counts as now. */
    static String text(long time, long now, boolean marathi) {
        long ago = now - time;
        if (ago < MINUTE) return marathi ? "आत्ताच" : "just now";
        if (ago < HOUR) return count(ago / MINUTE, marathi, "minute", "मिनिटापूर्वी", "मिनिटांपूर्वी");
        if (ago < DAY) return count(ago / HOUR, marathi, "hour", "तासापूर्वी", "तासांपूर्वी");
        long days = day(now) - day(time);
        if (days <= 1) return marathi ? "काल" : "yesterday";
        if (days < 7) return count(days, marathi, "day", "दिवसापूर्वी", "दिवसांपूर्वी");
        Calendar then = Calendar.getInstance(), today = Calendar.getInstance();
        then.setTimeInMillis(time);
        today.setTimeInMillis(now);
        boolean sameYear = then.get(Calendar.YEAR) == today.get(Calendar.YEAR);
        String pattern = marathi ? (sameYear ? "d MMMM" : "d MMMM yyyy") : (sameYear ? "MMM d" : "MMM d, yyyy");
        return latinDigits(new SimpleDateFormat(pattern, marathi ? new Locale("mr", "IN") : Locale.ENGLISH).format(new Date(time)));
    }

    /** "Sunday" in the language picked in Gappa. */
    static String weekday(long time, boolean marathi) {
        return new SimpleDateFormat("EEEE", marathi ? new Locale("mr", "IN") : Locale.ENGLISH).format(new Date(time));
    }

    private static String count(long n, boolean marathi, String en, String mrOne, String mrMany) {
        if (marathi) return n + " " + (n == 1 ? mrOne : mrMany);
        return n + " " + en + (n == 1 ? "" : "s") + " ago";
    }

    /** The number of the local calendar day. */
    private static long day(long t) {
        return Math.floorDiv(t + TimeZone.getDefault().getOffset(t), DAY);
    }

    /** The rest of Gappa writes 1 2 3 in Marathi too. */
    private static String latinDigits(String s) {
        StringBuilder b = new StringBuilder();
        for (char c : s.toCharArray()) b.append(c >= '०' && c <= '९' ? (char) ('0' + (c - '०')) : c);
        return b.toString();
    }
}

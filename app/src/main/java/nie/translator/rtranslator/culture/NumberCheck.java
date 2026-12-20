/*
 * RTranslator Marathi (mr19): Indian numbers in both languages.
 *
 * Finds amounts in Marathi and English text (digits, Devanagari digits, Indian comma style
 * 1,00,000, and lakh / crore / thousand / hundred with a number before them, plus Marathi
 * number words such as दोन लाख, दीड हजार, अडीचशे). It (1) explains lakh/crore amounts in
 * plain figures, and (2) warns when a number in the original is missing from the translation,
 * because a wrong amount, plot number or date matters more than any other error.
 *
 * Licensed under the Apache License, Version 2.0.
 */

package nie.translator.rtranslator.culture;

import java.text.DecimalFormat;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class NumberCheck {
    public static class Amount {
        public final double value;
        public final String text;
        public final boolean indianUnit;   // said with lakh/crore or written 1,00,000

        Amount(double value, String text, boolean indianUnit) {
            this.value = value;
            this.text = text;
            this.indianUnit = indianUnit;
        }
    }

    private static final Map<String, Double> MR_WORDS = new HashMap<>();
    private static final Map<String, Double> EN_WORDS = new HashMap<>();
    private static final Map<String, Double> MR_UNITS = new HashMap<>();
    private static final Map<String, Double> EN_UNITS = new HashMap<>();

    static {
        String[] mr = {"शून्य", "एक", "दोन", "तीन", "चार", "पाच", "सहा", "सात", "आठ", "नऊ", "दहा", "अकरा", "बारा", "तेरा", "चौदा",
                "पंधरा", "सोळा", "सतरा", "अठरा", "एकोणीस", "वीस"};
        for (int i = 0; i < mr.length; i++) MR_WORDS.put(mr[i], (double) i);
        String[][] mrTens = {{"पंचवीस", "25"}, {"तीस", "30"}, {"चाळीस", "40"}, {"पन्नास", "50"}, {"साठ", "60"}, {"सत्तर", "70"},
                {"ऐंशी", "80"}, {"नव्वद", "90"}, {"दीड", "1.5"}, {"अडीच", "2.5"}, {"साडेतीन", "3.5"}, {"साडेचार", "4.5"}, {"साडेपाच", "5.5"},
                {"पावणेदोन", "1.75"}, {"सव्वा", "1.25"}, {"शंभर", "100"}, {"हजार", "1000"}};
        for (String[] x : mrTens) MR_WORDS.put(x[0], Double.parseDouble(x[1]));
        String[] en = {"zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve",
                "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen", "twenty"};
        for (int i = 0; i < en.length; i++) EN_WORDS.put(en[i], (double) i);
        String[][] enTens = {{"thirty", "30"}, {"forty", "40"}, {"fifty", "50"}, {"sixty", "60"}, {"seventy", "70"}, {"eighty", "80"},
                {"ninety", "90"}, {"a", "1"}, {"one and a half", "1.5"}, {"two and a half", "2.5"}, {"half", "0.5"}};
        for (String[] x : enTens) EN_WORDS.put(x[0], Double.parseDouble(x[1]));
        MR_UNITS.put("लाख", 1e5);
        MR_UNITS.put("कोटी", 1e7);
        MR_UNITS.put("करोड", 1e7);
        MR_UNITS.put("हजार", 1e3);
        MR_UNITS.put("शंभर", 1e2);
        EN_UNITS.put("lakh", 1e5);
        EN_UNITS.put("lakhs", 1e5);
        EN_UNITS.put("lac", 1e5);
        EN_UNITS.put("lacs", 1e5);
        EN_UNITS.put("crore", 1e7);
        EN_UNITS.put("crores", 1e7);
        EN_UNITS.put("thousand", 1e3);
        EN_UNITS.put("hundred", 1e2);
        EN_UNITS.put("million", 1e6);
        EN_UNITS.put("billion", 1e9);
    }

    private static final Pattern TOKEN = Pattern.compile("[0-9]+(?:[,.][0-9]+)*|[\\p{L}\\p{M}]+");
    private static final Pattern NUMBER = Pattern.compile("[0-9०-९]+(?:[,.][0-9०-९]+)*");

    private NumberCheck() {
    }

    static String asciiDigits(String s) {
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '०' && c <= '९') c = (char) ('0' + (c - '०'));
            b.append(c);
        }
        return b.toString();
    }

    /** Amounts in a text (either language). */
    public static List<Amount> find(String text, boolean marathi) {
        List<Amount> out = new ArrayList<>();
        if (text == null) return out;
        String t = asciiDigits(text);
        List<int[]> toks = new ArrayList<>();
        Matcher tm = TOKEN.matcher(t);
        while (tm.find()) toks.add(new int[]{tm.start(), tm.end()});
        Map<String, Double> words = marathi ? MR_WORDS : EN_WORDS;
        Map<String, Double> units = marathi ? MR_UNITS : EN_UNITS;
        for (int k = 0; k < toks.size(); k++) {
            String w = t.substring(toks.get(k)[0], toks.get(k)[1]);
            String lw = w.toLowerCase(Locale.US);
            Double base = null;
            boolean digits = false;
            boolean indian = false;
            if (NUMBER.matcher(w).matches()) {
                String clean = w;
                // 1,00,000 style
                if (clean.matches("\\d{1,2}(,\\d{2})+,\\d{3}")) indian = true;
                // "3.5" decimal vs "1.000" thousands: treat a dot followed by exactly 3 digits as grouping only in Indian/European style is rare; keep decimal
                clean = clean.replace(",", "");
                try {
                    base = Double.parseDouble(clean);
                    digits = true;
                } catch (NumberFormatException e) {
                    continue;
                }
            } else if (words.containsKey(lw) && !(lw.equals("a") || lw.equals("एक") || lw.equals("half"))) {
                base = words.get(lw);
            } else if (marathi && lw.endsWith("शे") && words.containsKey(lw.substring(0, lw.length() - 1))) {
                base = words.get(lw.substring(0, lw.length() - 1)) * 100;   // पाचशे, अडीचशे
            } else if ((lw.equals("a") || lw.equals("एक")) && k + 1 < toks.size()) {
                String next = t.substring(toks.get(k + 1)[0], toks.get(k + 1)[1]).toLowerCase(Locale.US);
                if (units.containsKey(next) && units.get(next) >= 1e5) base = 1.0;
            }
            if (base == null) continue;
            int startTok = k;
            int end = toks.get(k)[1];
            double value = base;
            // multiply by following units: "2 lakh", "दोन लाख", "1.5 crore", "five thousand"
            while (k + 1 < toks.size()) {
                String next = t.substring(toks.get(k + 1)[0], toks.get(k + 1)[1]).toLowerCase(Locale.US);
                Double u = units.get(next);
                if (u == null) break;
                value *= u;
                if (u >= 1e5) indian = true;
                end = toks.get(k + 1)[1];
                k++;
            }
            if (!digits && value < 11) continue;   // small number words: too many false alarms (एक, दोन ...)
            out.add(new Amount(value, text.substring(toks.get(startTok)[0], end), indian));
        }
        return out;
    }

    /** "2 lakh = 200,000" style notes for amounts given in lakh/crore or 1,00,000 style. */
    public static List<String> notes(List<Amount> amounts) {
        List<String> out = new ArrayList<>();
        DecimalFormat western = new DecimalFormat("#,##0.##");
        for (Amount a : amounts) {
            if (!a.indianUnit || a.value < 1e5) continue;
            String n = a.text + " = " + western.format(a.value);
            if (a.value >= 1e6) n += " (" + new DecimalFormat("0.##").format(a.value / 1e6) + " million)";
            if (!out.contains(n)) out.add(n);
        }
        return out;
    }

    /** Indian way of saying a big amount, for the Marathi reader: 200000 -> "2 लाख". */
    public static String indianWords(double v) {
        DecimalFormat f = new DecimalFormat("0.##");
        if (v >= 1e7) return f.format(v / 1e7) + " कोटी";
        if (v >= 1e5) return f.format(v / 1e5) + " लाख";
        if (v >= 1e3) return f.format(v / 1e3) + " हजार";
        return f.format(v);
    }

    /** Amounts of the original that are not in the translation (value match, 1 % tolerance). */
    public static List<Amount> missing(List<Amount> source, List<Amount> target) {
        List<Amount> out = new ArrayList<>();
        List<Amount> pool = new ArrayList<>(target);
        for (Amount a : source) {
            if (a.value <= 10) continue;   // 1-10 are often written as words ("one", "दोन"): too many false alarms
            Amount hit = null;
            for (Amount b : pool) {
                if (Math.abs(a.value - b.value) <= Math.max(0.01, Math.abs(a.value) * 0.01)) {
                    hit = b;
                    break;
                }
            }
            if (hit != null) pool.remove(hit);
            else out.add(a);
        }
        return out;
    }

    /** Plain figure with Indian grouping, for messages: 1500000 -> 15,00,000. */
    public static String indianGrouping(double v) {
        long n = Math.round(v);
        String s = Long.toString(Math.abs(n));
        if (s.length() <= 3) return (n < 0 ? "-" : "") + s;
        String last3 = s.substring(s.length() - 3);
        String rest = s.substring(0, s.length() - 3);
        StringBuilder b = new StringBuilder();
        while (rest.length() > 2) {
            b.insert(0, "," + rest.substring(rest.length() - 2));
            rest = rest.substring(0, rest.length() - 2);
        }
        b.insert(0, rest);
        return (n < 0 ? "-" : "") + b + "," + last3;
    }

    static String key(double v) {
        return String.format(Locale.US, "%.2f", v);
    }
}

/*
 * RTranslator Marathi (mr19): Android side of the culture layer. Loads the dictionary files
 * (see CultureDictionary for the order), keeps one Annotator for the app, reads the settings,
 * and saves the personal vocabulary that "Fix a name" builds up.
 *
 * Updates: copy a new dictionary.tsv (or any extra *.tsv) to
 *   Android/data/nie.translator.rtranslator.marathi/files/culture/
 * and restart the app. Files there are added on top of the built-in dictionary.
 *
 * Licensed under the Apache License, Version 2.0.
 */

package nie.translator.rtranslator.culture;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import androidx.preference.PreferenceManager;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

public final class CultureStore {
    private static final String TAG = "CultureStore";
    public static final String PREF_POLITENESS = "politenessLevel";
    public static final String PREF_LISTENER_WOMAN = "listenerIsWoman";
    public static final String PREF_SPEAKER_WOMAN = "speakerIsWoman";
    public static final String PREF_ROMANISE = "showRomanised";
    public static final String PREF_NOTES = "showCulturalNotes";
    public static final String PREF_ROUND_TRIP = "roundTripCheck";
    public static final String PREF_CHECK_BEFORE = "checkBeforeTranslating";

    private static volatile CultureStore instance;
    private final Context context;
    private final CultureDictionary dictionary = new CultureDictionary();
    private final Annotator annotator = new Annotator(dictionary);
    private volatile boolean loaded = false;

    private CultureStore(Context context) {
        this.context = context.getApplicationContext();
    }

    public static CultureStore get(Context context) {
        if (instance == null) {
            synchronized (CultureStore.class) {
                if (instance == null) {
                    instance = new CultureStore(context);
                }
            }
        }
        instance.ensureLoaded();
        return instance;
    }

    private synchronized void ensureLoaded() {
        if (loaded) return;
        long start = System.currentTimeMillis();
        loadAsset("culture/dictionary.tsv");
        loadAsset("culture/family.tsv");   // optional: your own names list built into the app (docs/adapting.md)
        try (InputStream in = context.getAssets().open("culture/common_mr.txt")) {
            dictionary.loadCommonWords(in);
        } catch (Exception e) {
            Log.w(TAG, "common_mr.txt missing");
        }
        try (InputStream in = context.getAssets().open("culture/common_en.txt")) {
            dictionary.loadCommonEnglish(in);
        } catch (Exception e) {
            Log.w(TAG, "common_en.txt missing");
        }
        loadDir(new File(context.getFilesDir(), "culture"));
        loadLoanWords();
        File ext = context.getExternalFilesDir(null);
        if (ext != null) loadDir(new File(ext, "culture"));
        loaded = true;
        nie.translator.rtranslator.tools.Diagnostics.Row row = new nie.translator.rtranslator.tools.Diagnostics.Row("culture_dictionary");
        row.workMs(System.currentTimeMillis() - start).note(dictionary.size() + " entries: " + android.text.TextUtils.join("; ", dictionary.getLoadedFiles())).log();
    }

    /** mr26: the built-in keep list, plus loanwords learned on this phone from the Marathi it sees. */
    private void loadLoanWords() {
        LoanWords lw = annotator.loanWords;
        try (InputStream in = context.getAssets().open("culture/loanwords.tsv")) {
            lw.load(in);
        } catch (Exception e) {
            Log.w(TAG, "loanwords.tsv missing");
        }
        int builtIn = lw.size();
        final File learned = new File(new File(context.getFilesDir(), "culture"), "loanwords-learned.txt");
        if (learned.exists()) {
            try (InputStream in = new FileInputStream(learned)) {
                lw.load(in);
            } catch (Exception e) {
                Log.w(TAG, "Could not read " + learned, e);
            }
        }
        int fromPhone = lw.size() - builtIn;
        annotator.loanListener = lines -> {
            synchronized (CultureStore.this) {
                try {
                    learned.getParentFile().mkdirs();
                    try (java.io.FileOutputStream out = new java.io.FileOutputStream(learned, true)) {
                        for (String l : lines) out.write((l + "\t1\n").getBytes(StandardCharsets.UTF_8));
                    }
                    new nie.translator.rtranslator.tools.Diagnostics.Row("loanword_learned").note(lines.size() + " words").log();   // recheck item 13: a count, no words
                } catch (Exception e) {
                    Log.w(TAG, "Could not save learned loanwords", e);
                }
            }
        };
        new nie.translator.rtranslator.tools.Diagnostics.Row("loanwords").note(builtIn + " kept in English, " + fromPhone + " learned on this phone").log();
    }

    private void loadAsset(String path) {
        try (InputStream in = context.getAssets().open(path)) {
            dictionary.load(in, path);
        } catch (Exception e) {
            Log.i(TAG, path + " not bundled");
        }
    }

    private void loadDir(File dir) {
        File[] files = dir.listFiles();
        if (files == null) return;
        java.util.Arrays.sort(files);
        for (File f : files) {
            if (!f.getName().endsWith(".tsv")) continue;
            try (InputStream in = new FileInputStream(f)) {
                dictionary.load(in, f.getName());
            } catch (Exception e) {
                Log.w(TAG, "Could not read " + f, e);
            }
        }
    }

    public CultureDictionary getDictionary() {
        return dictionary;
    }

    /** The annotator with the current settings applied. */
    public Annotator annotator() {
        SharedPreferences p = PreferenceManager.getDefaultSharedPreferences(context);
        Annotator.Settings s = annotator.settings;
        s.politeness = p.getString(PREF_POLITENESS, Politeness.RESPECTFUL);
        s.listenerWoman = p.getBoolean(PREF_LISTENER_WOMAN, false);
        s.speakerWoman = p.getBoolean(PREF_SPEAKER_WOMAN, false);
        if (nie.translator.rtranslator.family.MyLanguage.isMarathi(context)) {
            // family version: on a Marathi speaker's phone the Marathi side is the phone's owner, so
            // "I am a woman" is about the listener of English->Marathi, and the other switch
            // (shown as "The English speaker is a woman") is about the speaker.
            s.listenerWoman = p.getBoolean(PREF_SPEAKER_WOMAN, false);
            s.speakerWoman = p.getBoolean(PREF_LISTENER_WOMAN, false);
        }
        s.romanise = p.getBoolean(PREF_ROMANISE, true);
        s.notes = p.getBoolean(PREF_NOTES, true);
        return annotator;
    }

    public boolean roundTripEnabled() {
        return PreferenceManager.getDefaultSharedPreferences(context).getBoolean(PREF_ROUND_TRIP, true);
    }

    public boolean showRomanised() {
        return PreferenceManager.getDefaultSharedPreferences(context).getBoolean(PREF_ROMANISE, true);
    }

    public boolean checkBeforeTranslating() {
        return PreferenceManager.getDefaultSharedPreferences(context).getBoolean(PREF_CHECK_BEFORE, false);
    }

    /**
     * "Fix a name": remembers that the recogniser wrote 'heard' for the name 'right' (English
     * spelling 'english'), in files/culture/personal.tsv, and uses it straight away.
     */
    public synchronized void addPersonalName(String right, String english, String heard) {
        if (right == null || right.trim().isEmpty()) return;
        String[] cols = {"personal", clean(right), clean(english), "name you added", "", "", "", clean(heard), ""};
        String line = android.text.TextUtils.join("\t", cols) + "\n";
        File dir = new File(context.getFilesDir(), "culture");
        if (!dir.isDirectory() && !dir.mkdirs()) return;
        File f = new File(dir, "personal.tsv");
        boolean first = !f.isFile();
        try (OutputStream out = new FileOutputStream(f, true)) {
            if (first) out.write("# Personal vocabulary added in the app (Fix a name). Same columns as dictionary.tsv.\n".getBytes(StandardCharsets.UTF_8));
            out.write(line.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            Log.e(TAG, "Could not save personal name", e);
        }
        dictionary.add(new CultureDictionary.Entry(cols, "personal.tsv"));
        annotator.dictionaryChanged();
    }

    private static String clean(String s) {
        return s == null ? "" : s.replace('\t', ' ').replace('\n', ' ').trim();
    }
}

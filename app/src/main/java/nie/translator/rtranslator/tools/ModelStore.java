/*
 * RTranslator Marathi (mr24): the big model files live in the app's own storage, not in the APK.
 *
 * Up to mr23 every model (about 1.7 GB) went inside the APK, was copied out on first start, and
 * every update meant moving a 1.7-2.1 GB APK to the phone. mr23 also showed the weak spot: when a
 * model folder was missing or cut short in the build folder, the app quietly fell back to Whisper.
 *
 * Now the APK holds only code and small files. The models stay in internal storage across updates
 * (Android keeps app data when an APK is installed over the old one with the same key). A model
 * pack zip (the same zips as before, from the private Hugging Face repo) is added once with
 * Settings > Model files: each folder in the zip is unpacked to a temporary folder, every file is
 * checked against the SHA256SUMS list that comes with it, and only then swapped in. A folder that
 * fails the check is thrown away and the old one is kept.
 *
 * At each start the app writes a "models" row to diagnostics (ok / MISSING / DAMAGED per folder)
 * and says on screen when something is missing.
 *
 * Licensed under the Apache License, Version 2.0.
 */

package nie.translator.rtranslator.tools;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import nie.translator.rtranslator.voice_translation.neural_networks.translation.IndicTransTranslator;
import nie.translator.rtranslator.voice_translation.neural_networks.voice.IndicConformerRecognizer;
import nie.translator.rtranslator.voice_translation.neural_networks.voice.ParakeetRecognizer;
import nie.translator.rtranslator.voice_translation.neural_networks.voice.PunctuationRestorer;

public final class ModelStore {
    private static final String TAG = "ModelStore";
    /** Written after an import: one "name size" line per checked file. */
    public static final String VERIFIED_FILE = "VERIFIED.txt";
    public static final String FAMILY_FILE = "family.tsv";

    public static final class Model {
        public final String dir, label;
        public final String[] files;

        Model(String dir, String label, String[] files) {
            this.dir = dir;
            this.label = label;
            this.files = files;
        }
    }

    public static final Model[] MODELS = {
            new Model("indictrans2", "Marathi to English translator", IndicTransTranslator.FILES),
            new Model("indictrans2_en_mr", "English to Marathi translator", IndicTransTranslator.FILES),
            new Model("indic_mr600", "Marathi speech (600M)", IndicConformerRecognizer.BIG_FILES),
            new Model("punct_mr", "Marathi punctuation", PunctuationRestorer.FILES),
            new Model("parakeet_en", "English speech (Parakeet)", ParakeetRecognizer.FILES),
    };

    public static final String OK = "ok", MISSING = "MISSING", DAMAGED = "DAMAGED", FAILED = "FAILED TO LOAD";

    private static final Map<String, String> loadErrors = new ConcurrentHashMap<>();

    /** mr123: held while the speech model loads and while a small update swaps its files. */
    public static final Object SWAP = new Object();

    private ModelStore() {
    }

    /** Called by a model loader when its files are there but do not load. */
    public static void loadFailed(String dir, Throwable t) {
        String msg = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
        loadErrors.put(dir, msg.length() > 100 ? msg.substring(0, 100) : msg);
    }

    public static Model find(String dir) {
        for (Model m : MODELS) if (m.dir.equals(dir)) return m;
        return null;
    }

    /** ok, MISSING, DAMAGED (sizes differ from the import check) or FAILED TO LOAD. */
    public static String status(Context context, Model m) {
        File dir = new File(context.getFilesDir(), m.dir);
        for (String f : m.files) {
            File file = new File(dir, f);
            if (!file.isFile() || file.length() == 0) return MISSING;
        }
        File v = new File(dir, VERIFIED_FILE);
        if (v.isFile()) {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(v), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    String[] p = line.trim().split(" ");
                    if (p.length != 2) continue;
                    File file = new File(dir, p[0]);
                    if (!file.isFile() || file.length() != Long.parseLong(p[1])) return DAMAGED;
                }
            } catch (Exception e) {
                return DAMAGED;
            }
        }
        if (loadErrors.containsKey(m.dir)) return FAILED;
        return OK;
    }

    public static boolean familyListPresent(Context context) {
        if (new File(new File(context.getFilesDir(), "culture"), FAMILY_FILE).isFile()) return true;
        try (InputStream in = context.getAssets().open("culture/" + FAMILY_FILE)) {
            return true;   // older builds bundled it
        } catch (IOException e) {
            return false;
        }
    }

    /** Labels of what is not usable, e.g. "English speech (Parakeet) MISSING". Empty when all is well. */
    public static List<String> problems(Context context) {
        java.util.Map<String, String> statuses = new java.util.LinkedHashMap<>();
        for (Model m : MODELS) statuses.put(m.label, status(context, m));
        return problemsOf(statuses);
    }

    /**
     * Pure part of problems(): model label -> status. The family names list is an optional customisation
     * (docs/adapting.md), not a model, so it never makes the models "not ready".
     */
    static List<String> problemsOf(java.util.Map<String, String> statuses) {
        List<String> out = new ArrayList<>();
        for (java.util.Map.Entry<String, String> e : statuses.entrySet()) {
            if (!OK.equals(e.getValue())) out.add(e.getKey() + " " + e.getValue().toLowerCase(Locale.US));
        }
        return out;
    }

    /** One line per model, for the Settings dialog. */
    public static String report(Context context) {
        StringBuilder b = new StringBuilder();
        for (Model m : MODELS) {
            String s = status(context, m);
            b.append(OK.equals(s) ? "✓ " : "✗ ").append(m.label).append(": ").append(OK.equals(s) ? "ready" : s.toLowerCase(Locale.US));
            if (FAILED.equals(s)) b.append(" (").append(loadErrors.get(m.dir)).append(")");
            b.append('\n');
        }
        b.append(familyListPresent(context) ? "✓ Family names list: ready\n" : "• Family names list: not added (optional)\n");
        long free = context.getFilesDir().getUsableSpace();
        b.append(String.format(Locale.US, "\nFree space on the phone: %.1f GB", free / 1e9));
        return b.toString();
    }

    /** Diagnostics row at start: "indictrans2 ok; ...; parakeet_en MISSING; family list ok". */
    public static void logStatus(Context context) {
        StringBuilder b = new StringBuilder();
        for (Model m : MODELS) b.append(m.dir).append(' ').append(status(context, m)).append("; ");
        b.append("family list ").append(familyListPresent(context) ? OK : MISSING);
        new Diagnostics.Row("models").note(b.toString()).log();
    }

    // ------------------------------------------------------------------ import

    public interface Progress {
        void update(String text);
    }

    /**
     * Unpacks a model pack zip (or a single family.tsv) picked by the user. Folders are matched by
     * name anywhere in the zip (".../assets/parakeet_en/encoder.int8.onnx" or "parakeet_en/..."), so
     * every pack made so far works. Returns a short report for the user.
     */
    public static String importPack(Context context, Uri uri, Progress progress) throws Exception {
        String name = displayName(context, uri);
        long size = size(context, uri);
        File files = context.getFilesDir();
        if (name != null && name.toLowerCase(Locale.US).endsWith(".tsv")) {
            return importFamilyTsv(context, uri);
        }
        long free = files.getUsableSpace();
        if (size > 0 && free < size + 200_000_000L) {
            throw new IOException(String.format(Locale.US, "Not enough space: this pack needs about %.1f GB free, the phone has %.1f GB.",
                    (size + 200_000_000L) / 1e9, free / 1e9));
        }
        Map<String, File> staging = new LinkedHashMap<>();         // folder -> temporary folder
        Map<String, Map<String, String>> hashes = new HashMap<>();  // folder -> file -> sha256
        File cultureStage = new File(files, "culture.import");
        deleteRecursive(cultureStage);
        long done = 0;
        int entries = 0;
        // Bounds for a picked file (it may not be an official pack): what may be unpacked in all, per file, and how many files
        final long maxTotal = Math.min(MAX_IMPORT_TOTAL, free - 200_000_000L);
        try (InputStream raw = context.getContentResolver().openInputStream(uri);
             ZipInputStream zip = new ZipInputStream(new java.io.BufferedInputStream(raw, 1 << 16))) {
            ZipEntry e;
            byte[] buf = new byte[1 << 16];
            while ((e = zip.getNextEntry()) != null) {
                if (e.isDirectory()) continue;
                String[] parts = e.getName().replace('\\', '/').split("/");
                if (parts.length < 2) continue;
                String folder = parts[parts.length - 2], file = parts[parts.length - 1];
                if (file.contains("..") || file.isEmpty()) continue;
                if (++entries > MAX_IMPORT_ENTRIES) throw new IOException("Too many files in this zip; it isn't a model pack.");
                File target;
                if (find(folder) != null) {
                    File stage = staging.get(folder);
                    if (stage == null) {
                        stage = new File(files, folder + ".import");
                        deleteRecursive(stage);
                        if (!stage.mkdirs()) throw new IOException("Cannot create " + stage);
                        staging.put(folder, stage);
                        hashes.put(folder, new HashMap<String, String>());
                    }
                    target = new File(stage, file);
                    if (target.exists()) throw new IOException("This zip has " + folder + "/" + file + " twice; it isn't a valid pack.");
                } else if (folder.equals("culture") && (file.equals(FAMILY_FILE) || file.equals("SHA256SUMS-family.txt"))) {
                    if (!cultureStage.isDirectory() && !cultureStage.mkdirs()) throw new IOException("Cannot create " + cultureStage);
                    hashes.putIfAbsent("culture", new HashMap<String, String>());
                    target = new File(cultureStage, file);
                } else {
                    continue;
                }
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                try (OutputStream out = new FileOutputStream(target)) {
                    int n;
                    long lastShown = 0, written = 0;
                    while ((n = zip.read(buf)) > 0) {
                        out.write(buf, 0, n);
                        md.update(buf, 0, n);
                        written += n;
                        done += n;
                        if (written > MAX_IMPORT_FILE) throw new IOException(folder + "/" + file + " is too big for a model file.");
                        if (done > maxTotal) throw new IOException("This zip unpacks to more than the phone has room for.");
                        if (progress != null && written - lastShown > 20_000_000L) {
                            lastShown = written;
                            progress.update(String.format(Locale.US, "Unpacking %s/%s … %d MB", folder, file, done / 1_000_000));
                        }
                    }
                }
                hashes.get(folder.equals("culture") ? "culture" : folder).put(file, hex(md.digest()));
                if (progress != null) progress.update(String.format(Locale.US, "Unpacked %s/%s (%d MB so far)", folder, file, done / 1_000_000));
            }
        } catch (Exception ex) {
            for (File s : staging.values()) deleteRecursive(s);
            deleteRecursive(cultureStage);
            throw ex;
        }

        StringBuilder report = new StringBuilder();
        int installed = 0;
        for (Map.Entry<String, File> s : staging.entrySet()) {
            Model m = find(s.getKey());
            String problem = check(s.getValue(), "SHA256SUMS.txt", hashes.get(s.getKey()), m.files);
            if (problem != null) {
                deleteRecursive(s.getValue());
                report.append("✗ ").append(m.label).append(": ").append(problem).append(" (old copy kept)\n");
                continue;
            }
            writeVerified(s.getValue(), hashes.get(s.getKey()).keySet());
            File live = new File(files, m.dir), old = new File(files, m.dir + ".old");
            deleteRecursive(old);
            if (live.exists() && !live.renameTo(old)) throw new IOException("Cannot move " + live);
            if (!s.getValue().renameTo(live)) {
                old.renameTo(live);
                throw new IOException("Cannot move " + s.getValue());
            }
            deleteRecursive(old);
            loadErrors.remove(m.dir);
            installed++;
            report.append("✓ ").append(m.label).append(": installed and checked\n");
        }
        if (cultureStage.isDirectory()) {
            String problem = check(cultureStage, "SHA256SUMS-family.txt", hashes.get("culture"), new String[]{FAMILY_FILE});
            if (problem != null) {
                report.append("✗ Family names list: ").append(problem).append('\n');
            } else {
                File dir = new File(files, "culture");
                if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Cannot create " + dir);
                File dest = new File(dir, FAMILY_FILE);
                dest.delete();
                if (!new File(cultureStage, FAMILY_FILE).renameTo(dest)) throw new IOException("Cannot move family.tsv");
                installed++;
                report.append("✓ Family names list: installed and checked\n");
            }
            deleteRecursive(cultureStage);
        }
        if (report.length() == 0) report.append("No model folders found in this file. Pick a Gappa model pack zip.\n");
        new Diagnostics.Row("model_import").note((name == null ? "?" : name) + ": " + report.toString().replace('\n', ' ').replace("✓", "").replace("✗", "FAIL")).log();
        if (installed > 0) report.append("\nClose the app and open it again to use them.");
        return report.toString();
    }

    // ------------------------------------------------------------------ small updates (mr123)

    /** In a model's folder: the id of the small update it has. A full pack replaces the folder, and with it this file. */
    static final String PATCH_FILE = "PATCH.txt";
    private static final String PATCH_READY = "READY";

    /** The small update in this model folder, "" when none. */
    public static String patchId(Context context, String dir) {
        return patchId(new File(context.getFilesDir(), dir));
    }

    static String patchId(File live) {
        File f = new File(live, PATCH_FILE);
        if (!f.isFile()) return "";
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            String l = r.readLine();
            return l == null ? "" : l.trim();
        } catch (IOException e) {
            return "";
        }
    }

    /**
     * mr123: replaces a few files of one model (the echo-trained decoder is 45 MB; the whole folder is 701 MB). The zip
     * holds "folder/file" entries and that folder's SHA256SUMS.txt for exactly those files. Everything is unpacked and
     * checked first; then the files are swapped one by one. If the phone stops in between, finishPatches does the rest
     * at the next start. Throws when anything is wrong, with the old files still in place.
     */
    public static void importPatch(File files, File zipFile, String folder, String id) throws Exception {
        Model m = find(folder);
        if (m == null) throw new IOException("unknown model " + folder);
        File live = new File(files, folder), stage = new File(files, folder + ".patch");
        deleteRecursive(stage);
        if (!stage.mkdirs()) throw new IOException("Cannot create " + stage);
        try {
            Map<String, String> got = new HashMap<>();
            try (ZipInputStream zip = new ZipInputStream(new java.io.BufferedInputStream(new FileInputStream(zipFile), 1 << 16))) {
                ZipEntry e;
                byte[] buf = new byte[1 << 16];
                while ((e = zip.getNextEntry()) != null) {
                    if (e.isDirectory()) continue;
                    String[] p = e.getName().split("/");
                    if (p.length != 2 || !p[0].equals(folder)) throw new IOException("unexpected file " + e.getName());
                    boolean model = java.util.Arrays.asList(m.files).contains(p[1]);
                    if (!model && !p[1].equals("SHA256SUMS.txt")) throw new IOException("unexpected file " + p[1]);
                    MessageDigest md = MessageDigest.getInstance("SHA-256");
                    try (FileOutputStream out = new FileOutputStream(new File(stage, p[1]))) {
                        int n;
                        while ((n = zip.read(buf)) > 0) {
                            out.write(buf, 0, n);
                            md.update(buf, 0, n);
                        }
                        out.getFD().sync();
                    }
                    if (model) got.put(p[1], hex(md.digest()));
                }
            }
            if (got.isEmpty()) throw new IOException("empty update");
            String problem = check(stage, "SHA256SUMS.txt", got, got.keySet().toArray(new String[0]));
            if (problem != null) throw new IOException(problem);
            for (String f : got.keySet()) if (!new File(live, f).isFile()) throw new IOException(f + " isn't on this phone yet");
            if (!new File(stage, "SHA256SUMS.txt").delete()) throw new IOException("Cannot clean " + stage);
            writeText(new File(stage, PATCH_READY), id);   // from here on it is finished, not undone
        } catch (Exception e) {
            deleteRecursive(stage);
            throw e;
        }
        finishPatch(files, folder);
    }

    /** At start, before a model loads: finishes a small update the phone stopped in the middle of. */
    public static void finishPatches(Context context) {
        for (Model m : MODELS) {
            File stage = new File(context.getFilesDir(), m.dir + ".patch");
            if (!stage.isDirectory()) continue;
            try {
                if (new File(stage, PATCH_READY).isFile()) finishPatch(context.getFilesDir(), m.dir);
                else deleteRecursive(stage);
                new Diagnostics.Row("pack_update").note("finished an interrupted small update of " + m.dir).log();
            } catch (IOException e) {
                new Diagnostics.Row("pack_update").note("small update of " + m.dir + ": " + e.getMessage()).log();
            }
        }
    }

    static void finishPatch(File files, String folder) throws IOException {
        File live = new File(files, folder), stage = new File(files, folder + ".patch"), ready = new File(stage, PATCH_READY);
        synchronized (SWAP) {
            String id;
            try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(ready), StandardCharsets.UTF_8))) {
                id = r.readLine();
            }
            File v = new File(live, VERIFIED_FILE);
            List<String> names = new ArrayList<>();
            if (v.isFile()) {
                try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(v), StandardCharsets.UTF_8))) {
                    String l;
                    while ((l = r.readLine()) != null) if (l.contains(" ")) names.add(l.trim().split(" ")[0]);
                }
            }
            File[] fresh = stage.listFiles();
            if (fresh != null) for (File f : fresh) {
                if (f.equals(ready)) continue;
                if (!f.renameTo(new File(live, f.getName()))) throw new IOException("Cannot move " + f.getName());
            }
            if (!names.isEmpty()) writeVerified(live, names);
            writeText(new File(live, PATCH_FILE), id == null ? "" : id);
            deleteRecursive(stage);
            loadErrors.remove(folder);
        }
    }

    private static void writeText(File f, String s) throws IOException {
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(s.getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        }
    }

    private static String importFamilyTsv(Context context, Uri uri) throws IOException {
        File dir = new File(context.getFilesDir(), "culture");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Cannot create " + dir);
        File tmp = new File(dir, FAMILY_FILE + ".tmp"), dest = new File(dir, FAMILY_FILE);
        try (InputStream in = context.getContentResolver().openInputStream(uri); OutputStream out = new FileOutputStream(tmp)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
        String head;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(tmp), StandardCharsets.UTF_8))) {
            head = r.readLine();
        }
        if (head == null || (!head.startsWith("#") && !head.contains("\t"))) {
            tmp.delete();
            return "✗ That file doesn't look like a family list (tab-separated). Nothing changed.";
        }
        dest.delete();
        if (!tmp.renameTo(dest)) throw new IOException("Cannot move family.tsv");
        new Diagnostics.Row("model_import").note("family.tsv on its own").log();
        return "✓ Family names list installed.\n\nClose the app and open it again to use it.";
    }

    static final long MAX_IMPORT_TOTAL = 4_000_000_000L, MAX_IMPORT_FILE = 1_500_000_000L;
    static final int MAX_IMPORT_ENTRIES = 300;

    /** null when every listed file matches its checksum, every required file is there, and nothing unlisted came along. */
    static String check(File dir, String sumsName, Map<String, String> got, String[] required) {
        File sums = new File(dir, sumsName);
        if (!sums.isFile()) return "no " + sumsName + " in the pack, can't check it";
        Map<String, String> want = new HashMap<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(sums), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#")) continue;
                String[] p = line.split("\\s+", 2);
                if (p.length < 2) continue;
                String file = p[1].replace("*", "");
                file = file.substring(file.lastIndexOf('/') + 1);
                want.put(file, p[0].toLowerCase(Locale.US));
            }
        } catch (IOException e) {
            return "could not read " + sumsName;
        }
        for (String f : required) {
            if (!got.containsKey(f)) return f + " is missing from the pack";
            if (!want.containsKey(f)) return f + " is not in " + sumsName;
        }
        // every unpacked file must be listed, apart from the checksum list itself and licence / version notes
        for (String g : got.keySet()) {
            if (g.equals(sumsName) || g.startsWith("LICENSE") || g.startsWith("NOTICE") || g.startsWith("Gemma_") || g.equals("MODEL_VERSION.txt")) continue;
            if (!want.containsKey(g)) return g + " is not in " + sumsName;
        }
        for (Map.Entry<String, String> w : want.entrySet()) {
            String h = got.get(w.getKey());
            if (h == null) return w.getKey() + " is missing from the pack";
            if (!h.equals(w.getValue())) return w.getKey() + " is damaged (checksum differs)";
        }
        return null;
    }

    private static void writeVerified(File dir, Iterable<String> names) throws IOException {
        StringBuilder b = new StringBuilder();
        for (String n : names) b.append(n).append(' ').append(new File(dir, n).length()).append('\n');
        try (OutputStream out = new FileOutputStream(new File(dir, VERIFIED_FILE))) {
            out.write(b.toString().getBytes(StandardCharsets.UTF_8));
        }
    }

    private static String hex(byte[] d) {
        StringBuilder b = new StringBuilder();
        for (byte x : d) b.append(String.format(Locale.US, "%02x", x));
        return b.toString();
    }

    static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteRecursive(k);
        if (!f.delete()) Log.w(TAG, "Could not delete " + f);
    }

    private static String displayName(Context context, Uri uri) {
        try (Cursor c = context.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (Exception ignored) {
        }
        return uri.getLastPathSegment();
    }

    private static long size(Context context, Uri uri) {
        try (Cursor c = context.getContentResolver().query(uri, new String[]{OpenableColumns.SIZE}, null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) return c.getLong(0);
        } catch (Exception ignored) {
        }
        return -1;
    }
}

package nie.translator.rtranslator.clips;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.util.Log;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Locale;

import nie.translator.rtranslator.LoadingActivity;

/**
 * mr21: target of Android's Share menu. A voice clip (WhatsApp: long-press the voice note, Share,
 * RTranslator Marathi) is copied into the app's private storage at once (the permission to read it
 * is short-lived); shared text is kept as text. Then the normal start-up opens Walkie Talkie, which
 * asks for the clip's language, or pairs the text with the last clip.
 */
public class ShareReceiverActivity extends Activity {
    private static final String TAG = "ShareReceiver";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        final Intent intent = getIntent();
        new Thread(() -> {
            int audio = 0, text = 0;
            final ArrayList<String[]> repeats = new ArrayList<>();   // mr24: {path, mime, when first shared}
            try {
                String type = intent.getType() == null ? "" : intent.getType().toLowerCase(Locale.US);
                ArrayList<Uri> uris = new ArrayList<>();
                if (Intent.ACTION_SEND.equals(intent.getAction())) {
                    Uri u = intent.getParcelableExtra(Intent.EXTRA_STREAM);
                    if (u != null) uris.add(u);
                } else if (Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction())) {
                    ArrayList<Uri> list = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
                    if (list != null) uris.addAll(list);
                }
                // mr113 (review H3): a share is at most MAX_CLIPS clips and MAX_SHARE_BYTES together, and needs room on the phone
                int taken = 0;
                long takenBytes = 0;
                for (Uri u : uris) {
                    if (taken >= MAX_CLIPS || takenBytes >= MAX_SHARE_BYTES) { tooMany = true; break; }
                    if (ClipStore.dir(this).getUsableSpace() < MIN_FREE_BYTES) { noRoom = true; break; }
                    String mime = getContentResolver().getType(u);
                    if (mime == null) mime = type;
                    if (!(mime.startsWith("audio/") || mime.equals("application/ogg") || mime.startsWith("video/"))) continue;
                    File f = copyIn(u, mime);
                    if (f != null) {
                        taken++;
                        takenBytes += f.length();
                        // mr24: the same voice note shared again (same bytes) is not translated twice unless asked
                        String sha = sha256(f);
                        String first = sha == null ? null : seenBefore(sha);
                        if (first != null) {
                            repeats.add(new String[]{f.getAbsolutePath(), mime, first});
                            new nie.translator.rtranslator.tools.Diagnostics.Row("clip_repeat").note("same voice note as " + first).log();
                            continue;
                        }
                        if (sha != null) remember(sha);
                        SharedInbox.addAudio(f.getAbsolutePath(), mime);
                        audio++;
                    }
                }
                CharSequence t = intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
                if (audio == 0 && repeats.isEmpty() && t != null && t.toString().trim().length() > 0) {
                    SharedInbox.addText(t.toString().trim());
                    text++;
                }
            } catch (Throwable e) {
                Log.e(TAG, "share failed", e);
            }
            final int a = audio, tx = text;
            runOnUiThread(() -> {
                if (!repeats.isEmpty()) {
                    askAboutRepeats(repeats, a + tx > 0);
                    return;
                }
                if (noRoom) Toast.makeText(this, nie.translator.rtranslator.family.MyLanguage.pick(this, "Not enough free space on this phone for that recording", "त्या रेकॉर्डिंगसाठी या फोनवर पुरेशी जागा नाही"), Toast.LENGTH_LONG).show();
                else if (tooMany) Toast.makeText(this, nie.translator.rtranslator.family.MyLanguage.pick(this, "Too many recordings at once: only the first ones are taken", "एकाच वेळी खूप रेकॉर्डिंग: फक्त पहिली घेतली"), Toast.LENGTH_LONG).show();
                if (a == 0 && tx == 0) {
                    if (!noRoom) Toast.makeText(this, tooBig
                            ? nie.translator.rtranslator.family.MyLanguage.pick(this, "That recording is too large for Gappa (over 40 MB)", "ते रेकॉर्डिंग गप्पासाठी खूप मोठे आहे (40 MB पेक्षा जास्त)")
                            : nie.translator.rtranslator.family.MyLanguage.pick(this, "Nothing to translate in what was shared", "शेअर केलेल्यात भाषांतर करण्यासारखे काही नाही"), Toast.LENGTH_LONG).show();
                } else {
                    Intent open = new Intent(this, LoadingActivity.class);
                    open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(open);
                }
                finish();
            });
        }, "share-copy").start();
    }

    private void askAboutRepeats(final ArrayList<String[]> repeats, final boolean othersQueued) {
        String when = repeats.get(0)[2];
        new android.app.AlertDialog.Builder(this, nie.translator.rtranslator.R.style.GappaDialog)
                .setTitle(nie.translator.rtranslator.family.MyLanguage.pick(this, "Already translated", "आधीच भाषांतर झाले"))
                .setMessage(nie.translator.rtranslator.family.MyLanguage.pick(this, "This voice note was already shared at ", "हा व्हॉइस मेसेज आधीच शेअर झाला होता: ") + when + nie.translator.rtranslator.family.MyLanguage.pick(this, ". Its translation is in the conversation. Translate it again?", ". त्याचे भाषांतर संभाषणात आहे. पुन्हा भाषांतर करायचे?"))
                .setPositiveButton(nie.translator.rtranslator.family.MyLanguage.pick(this, "Translate again", "पुन्हा भाषांतर करा"), (d, w) -> {
                    for (String[] r : repeats) SharedInbox.addAudio(r[0], r[1]);
                    openApp();
                })
                .setNegativeButton(nie.translator.rtranslator.family.MyLanguage.pick(this, "No", "नको"), (d, w) -> {
                    for (String[] r : repeats) new File(r[0]).delete();
                    if (othersQueued) openApp(); else finish();
                })
                .setOnCancelListener(d -> {
                    for (String[] r : repeats) new File(r[0]).delete();
                    if (othersQueued) openApp(); else finish();
                })
                .show();
    }

    private void openApp() {
        Intent open = new Intent(this, LoadingActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(open);
        finish();
    }

    private static String sha256(File f) {
        try (InputStream in = new java.io.FileInputStream(f)) {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] b = new byte[65536];
            int n;
            while ((n = in.read(b)) > 0) md.update(b, 0, n);
            StringBuilder sb = new StringBuilder();
            for (byte x : md.digest()) sb.append(String.format(Locale.US, "%02x", x));
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }

    /** "shared-hashes.txt" in the clips folder: "sha time" per voice note shared in. Returns the time, or null. */
    private String seenBefore(String sha) {
        File list = new File(ClipStore.dir(this), "shared-hashes.txt");
        if (!list.isFile()) return null;
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(list))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.startsWith(sha + " ")) return line.substring(sha.length() + 1);
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private void remember(String sha) {
        File list = new File(ClipStore.dir(this), "shared-hashes.txt");
        String when = new java.text.SimpleDateFormat("d MMM HH:mm", Locale.US).format(new java.util.Date());
        try (OutputStream out = new FileOutputStream(list, true)) {
            out.write((sha + " " + when + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (Exception ignored) {
        }
    }

    private volatile boolean tooBig, tooMany, noRoom;
    /** mr113 (review H3): one share = at most this many clips and bytes, and only with this much free space left. */
    static final int MAX_CLIPS = 5;
    static final long MAX_SHARE_BYTES = 100L * 1024 * 1024, MIN_FREE_BYTES = 200L * 1024 * 1024;

    private File copyIn(Uri uri, String mime) {
        String name = null;
        try (Cursor c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) name = c.getString(0);
        } catch (Exception ignored) {
        }
        String ext = ".ogg";
        if (name != null && name.lastIndexOf('.') > 0) ext = name.substring(name.lastIndexOf('.')).toLowerCase(Locale.US);
        else if (mime.contains("mpeg") || mime.contains("mp3")) ext = ".mp3";
        else if (mime.contains("mp4") || mime.contains("m4a") || mime.contains("aac")) ext = ".m4a";
        else if (mime.contains("wav")) ext = ".wav";
        else if (mime.contains("amr")) ext = ".amr";
        if (ext.length() > 6 || !ext.matches("\\.[a-z0-9]+")) ext = ".ogg";
        File f = new File(ClipStore.dir(this), "shared-" + System.currentTimeMillis() + "-" + java.util.UUID.randomUUID().toString().substring(0, 8) + ext);
        try (InputStream in = getContentResolver().openInputStream(uri); OutputStream out = new FileOutputStream(f)) {
            if (in == null) return null;
            ClipStore.copy(in, out, ClipStore.MAX_SHARED_BYTES);   // mr112 (review): a size limit
            return f;
        } catch (ClipStore.TooBig e) {
            f.delete();
            tooBig = true;
            return null;
        } catch (Exception e) {
            Log.e(TAG, "copy failed", e);
            f.delete();
            return null;
        }
    }
}

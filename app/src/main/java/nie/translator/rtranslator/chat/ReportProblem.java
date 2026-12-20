package nie.translator.rtranslator.chat;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.os.Build;
import android.text.InputType;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import nie.translator.rtranslator.R;
import nie.translator.rtranslator.family.MyLanguage;
import nie.translator.rtranslator.tools.Diagnostics;
import nie.translator.rtranslator.tools.LogSender;

/**
 * mr119 (owner 12-20: an easy way to report a bug that feels like it goes to a help desk, not to a relative): "Report a problem" goes to
 * "Gappa Help" (relay /v1/report, read on the admin page). Pick what it's about, say what happened in any language
 * (optional), and tick whether technical details (diagnostics: timings and errors, never messages) go with it.
 */
public final class ReportProblem {
    private static final String[] KINDS = {"call", "message", "translation", "setup", "other"};

    private ReportProblem() {
    }

    private static String t(Context c, String en, String mr) {
        return MyLanguage.pick(c, en, mr);
    }

    /** kind: preselected topic ("call" from the call screen), or null. */
    public static void open(final Activity a, String kind) {
        if (a == null || a.isFinishing()) return;
        int pad = (int) (20 * a.getResources().getDisplayMetrics().density);
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad / 2, pad, 0);

        TextView intro = new TextView(a);
        intro.setText(t(a, "This goes to the Gappa Help team. Every report helps make Gappa better, big or small.",
                "हे गप्पा मदत टीमकडे जाते. लहान असो वा मोठी, प्रत्येक तक्रार गप्पा सुधारायला मदत करते."));
        box.addView(intro);

        String[] labels = {
                t(a, "A call", "कॉल"), t(a, "Messages", "संदेश"), t(a, "A translation", "भाषांतर"),
                t(a, "Setup or download", "सेटअप किंवा डाउनलोड"), t(a, "Something else", "दुसरे काही")};
        final RadioGroup group = new RadioGroup(a);
        int checked = 4;
        for (int i = 0; i < KINDS.length; i++) {
            RadioButton rb = new RadioButton(a);
            rb.setId(1000 + i);
            rb.setText(labels[i]);
            group.addView(rb);
            if (KINDS[i].equals(kind)) checked = i;
        }
        group.check(1000 + checked);
        box.addView(group);

        final EditText text = new EditText(a);
        text.setHint(t(a, "What happened? (optional, any language)", "काय झाले? (हवे असल्यास, कोणत्याही भाषेत)"));
        text.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        text.setMinLines(3);
        box.addView(text, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final CheckBox logs = new CheckBox(a);
        logs.setText(t(a, "Send technical details too (timings and errors, never your messages)",
                "तांत्रिक माहितीही पाठवा (वेळा आणि त्रुटी, तुमचे संदेश कधीच नाही)"));
        logs.setChecked(true);
        box.addView(logs);

        new AlertDialog.Builder(a, R.style.GappaDialog)
                .setTitle(t(a, "Report a problem", "समस्या कळवा"))
                .setView(box)
                .setPositiveButton(t(a, "Send", "पाठवा"), (d, w) -> {
                    int idx = group.getCheckedRadioButtonId() - 1000;
                    send(a, KINDS[Math.max(0, Math.min(KINDS.length - 1, idx))], text.getText().toString().trim(), logs.isChecked());
                })
                .setNegativeButton(t(a, "Cancel", "रद्द करा"), null)
                .show();
    }

    private static void send(final Activity a, final String kind, final String words, final boolean withLogs) {
        final Context app = a.getApplicationContext();
        Toast.makeText(a, t(a, "Sending to Gappa Help…", "गप्पा मदतकडे पाठवत आहे…"), Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String logName = "";
            if (withLogs) {
                try {
                    LogSender.Result lr = LogSender.sendForReport(app);
                    if (lr.uploaded) logName = lr.name;
                } catch (Throwable ignored) {
                }
            }
            boolean ok = false;
            try {
                JSONObject b = new JSONObject()
                        .put("kind", kind).put("text", words)
                        .put("version", versionName(app))
                        .put("device", Build.MANUFACTURER + " " + Build.MODEL + ", Android " + Build.VERSION.RELEASE)
                        .put("logs", logName)
                        .put("lang", MyLanguage.get(app));
                ok = ChatApi.post(app, "/v1/report", b).ok();
            } catch (Throwable ignored) {
            }
            new Diagnostics.Row("report").note((ok ? "sent " : "not sent ") + kind + (logName.isEmpty() ? "" : " + logs")).log();
            final boolean sent = ok;
            a.runOnUiThread(() -> {
                if (a.isFinishing() || a.isDestroyed()) {
                    Toast.makeText(app, sent ? t(app, "Thanks! Gappa Help got your report.", "धन्यवाद! गप्पा मदतला तुमची तक्रार मिळाली.")
                            : t(app, "Couldn't send. Check the internet and try again.", "पाठवता आले नाही. इंटरनेट तपासा आणि पुन्हा प्रयत्न करा."), Toast.LENGTH_LONG).show();
                    return;
                }
                new AlertDialog.Builder(a, R.style.GappaDialog)
                        .setTitle(sent ? t(a, "Thank you!", "धन्यवाद!") : t(a, "Not sent", "पाठवले नाही"))
                        .setMessage(sent
                                ? t(a, "Gappa Help got your report. You don't need to do anything else.",
                                "गप्पा मदतला तुमची तक्रार मिळाली. तुम्हाला आणखी काही करायची गरज नाही.")
                                : t(a, "Couldn't reach Gappa Help. Check the internet and try again.",
                                "गप्पा मदतपर्यंत पोहोचता आले नाही. इंटरनेट तपासा आणि पुन्हा प्रयत्न करा."))
                        .setPositiveButton(android.R.string.ok, null)
                        .show();
            });
        }, "report").start();
    }

    private static String versionName(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "";
        }
    }
}

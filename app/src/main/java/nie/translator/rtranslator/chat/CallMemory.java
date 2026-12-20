package nie.translator.rtranslator.chat;

import android.app.ActivityManager;
import android.content.Context;

import nie.translator.rtranslator.Global;
import nie.translator.rtranslator.chats.ChatTranslate;
import nie.translator.rtranslator.tools.Diagnostics;

/**
 * mr120 low-memory call mode (owner 12-20, after the stress test: on a 3 GB Fire Gappa went
 * from 0.82 GB to 1.75 GB within 20 s of answering a Marathi call and Android killed it 8 s in).
 * A call always has internet, so on a small phone the call doesn't need the offline translator: when the call starts
 * it is freed (Claude translates, or the other phone, which already translates the other side's words), and only
 * the speech model for the language this person speaks stays. The main screen loads the translator again when opened.
 */
public final class CallMemory {
    /** Phones reporting less than this much RAM: "3 GB" (reports ~2.8 GB) and "4 GB" (~3.6-4.0 GB; owner 12-20
     *  "Yes" to including them). "6 GB" phones report ~5.5 GB and keep everything. */
    static final long SMALL_BYTES = 5_200_000_000L;   // 5 GB phones (~4.6-4.9 GB) included too
    private static volatile boolean held;

    private CallMemory() {
    }

    static boolean small(long totalMem, boolean lowRamDevice) {
        return lowRamDevice || (totalMem > 0 && totalMem < SMALL_BYTES);
    }

    public static boolean small(Context c) {
        try {
            ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return false;
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            return small(mi.totalMem, am.isLowRamDevice());
        } catch (Throwable e) {
            return false;
        }
    }

    /** True while a call on a small phone runs: nothing may load an offline translation model. */
    public static boolean held() {
        return held;
    }

    /** Call starting (answered or dialled). */
    static void enter(Context app, boolean meMarathi) {
        if (!small(app)) return;
        // "Translate offline only" phones translate their own words on the phone: they keep the translator
        if (!nie.translator.rtranslator.cloud.ClaudeTranslator.callCloudAllowed(app)) {
            new Diagnostics.Row("call").note("low-memory phone, offline only: translator kept").log();
            return;
        }
        held = true;
        try {
            ((Global) app).releaseTranslatorForCall();
        } catch (Throwable ignored) {
        }
        try {
            ChatTranslate.releaseOwn();
        } catch (Throwable ignored) {
        }
        keep(app, meMarathi);
        new Diagnostics.Row("call").note("low-memory call: offline translator freed, speech " + (meMarathi ? "mr" : "en") + " only").log();
    }

    /** The speaker changed language mid-call: keep only the new one. */
    static void keep(Context app, boolean meMarathi) {
        if (!held) return;
        try {
            nie.translator.rtranslator.voice_translation.neural_networks.voice.Recognizer r = ((Global) app).getSpeechRecognizer();
            if (r != null) r.keepOnly(meMarathi ? Global.MARATHI : Global.ENGLISH);
        } catch (Throwable ignored) {
        }
    }

    /** Call over. */
    static void leave() {
        held = false;
    }
}

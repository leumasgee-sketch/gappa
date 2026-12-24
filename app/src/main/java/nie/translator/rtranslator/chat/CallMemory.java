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
    /** mr134: phones with 2 GB or less (report under ~2.0 GB). Tablet 030H (1.8 GB) was killed 5 to 9 s into every call,
     *  3 of 3 on 12-26, while the speech model loaded beside the call. */
    static final long TINY_BYTES = 2_200_000_000L;
    private static volatile boolean held;

    private CallMemory() {
    }

    static boolean small(long totalMem, boolean lowRamDevice) {
        return lowRamDevice || (totalMem > 0 && totalMem < SMALL_BYTES);
    }

    /** No room for a speech model beside a call: this phone doesn't write down what its person says. */
    static boolean tiny(long totalMem) {
        return totalMem > 0 && totalMem < TINY_BYTES;
    }

    public static boolean small(Context c) {
        ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
        return am != null && small(totalMem(c), am.isLowRamDevice());
    }

    static boolean tiny(Context c) {
        return tiny(totalMem(c));
    }

    /** 0 = unknown. */
    private static long totalMem(Context c) {
        try {
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            ((ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE)).getMemoryInfo(mi);
            return mi.totalMem;
        } catch (Throwable e) {
            return 0;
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
        new Diagnostics.Row("call").note("low-memory call: offline translator freed, speech " + (meMarathi ? "mr" : "en") + " only" + (tiny(app) ? ", too small for it: nothing written down here" : "")).log();
    }

    /** The speaker changed language mid-call: keep only the new one. */
    static void keep(Context app, boolean meMarathi) {
        if (!held) return;
        try {
            nie.translator.rtranslator.voice_translation.neural_networks.voice.Recognizer r = ((Global) app).getSpeechRecognizer();
            if (r == null) return;
            r.keepOnly(meMarathi ? Global.MARATHI : Global.ENGLISH);
            if (tiny(app)) r.keepOnly(meMarathi ? Global.ENGLISH : Global.MARATHI);   // so neither stays
        } catch (Throwable ignored) {
        }
    }

    /** Call over. */
    static void leave() {
        held = false;
    }
}

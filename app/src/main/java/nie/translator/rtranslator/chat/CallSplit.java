package nie.translator.rtranslator.chat;

/**
 * mr131 (owner 12-26: adjustable by dragging): how the call screen is shared between their picture and the words. The whole picture is scaled into its
 * part and never cropped, and no words lie on it. Plain sums, in pixels, tested on their own.
 */
final class CallSplit {
    /** Without a choice by the person: at most this part of the screen goes to the picture. */
    static final float AUTO_UP = 0.62f, AUTO_SIDE = 0.55f;

    private CallSplit() {
    }

    /**
     * The picture's part (height upright, width sideways). chosen: 0 to 1, or below 0 = never dragged: then just as big as
     * the whole picture fits. aspect: their picture's width / height. minPicture and minWords keep either from vanishing;
     * when both don't fit, the words win (they are what the screen is for).
     */
    static int picture(boolean side, int w, int h, float chosen, float aspect, int minPicture, int minWords) {
        int all = side ? w : h;
        if (all <= 0) return 0;
        float a = aspect > 0 ? aspect : 0.75f;
        float want = chosen >= 0 ? chosen * all : side ? Math.min(h * a, AUTO_SIDE * w) : Math.min(w / a, AUTO_UP * h);
        int most = all - minWords;
        int v = Math.max(Math.round(want), minPicture);
        return Math.max(0, Math.min(v, Math.max(0, most)));
    }
}

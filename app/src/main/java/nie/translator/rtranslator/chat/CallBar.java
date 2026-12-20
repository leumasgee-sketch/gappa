package nie.translator.rtranslator.chat;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.TextView;

import nie.translator.rtranslator.family.MyLanguage;
import nie.translator.rtranslator.tools.Ui;

/**
 * Gappa Test build 10 (owner request): a green strip across the top of
 * the main screens and every chat while a call is on: "Return to call with Maya · 2:13". One tap goes back to the
 * call screen. Hidden whenever there is no call, so the screens look the same as before.
 */
public final class CallBar {
    private CallBar() {
    }

    public static View make(final Activity a) {
        final TextView bar = Ui.text(a, "", Ui.BODY, Ui.WHITE, true);
        bar.setBackgroundColor(0xFF1E7B34);   // call green
        int p = Ui.dp(a, 12);
        bar.setPadding(Ui.dp(a, 16), p, Ui.dp(a, 16), p);
        bar.setVisibility(View.GONE);
        bar.setOnClickListener(v -> a.startActivity(CallActivity.returnIntent(a)));
        final Handler h = new Handler(Looper.getMainLooper());
        final Runnable tick = new Runnable() {
            @Override
            public void run() {
                update(a, bar);
                if (bar.isAttachedToWindow()) h.postDelayed(this, 1000);
            }
        };
        bar.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                h.removeCallbacks(tick);
                h.post(tick);
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                h.removeCallbacks(tick);
            }
        });
        return bar;
    }

    private static void update(Activity a, TextView bar) {
        CallSession s = CallSession.current();
        if (s == null || s.state() == CallSession.State.ENDED) {
            if (bar.getVisibility() != View.GONE) bar.setVisibility(View.GONE);
            return;
        }
        String who = s.peerName == null || s.peerName.isEmpty() ? "" : MyLanguage.pick(a, " with " + s.peerName, " (" + s.peerName + ")");
        String what;
        switch (s.state()) {
            case RINGING_IN:
                what = MyLanguage.pick(a, "Incoming call", "येणारा कॉल") + who + MyLanguage.pick(a, ": tap to answer", ": उत्तर देण्यासाठी टॅप करा");
                break;
            case RINGING_OUT:
            case CONNECTING:
                what = MyLanguage.pick(a, "Calling", "कॉल लागत आहे") + who + MyLanguage.pick(a, ": tap to return", ": परत जाण्यासाठी टॅप करा");
                break;
            default:
                what = "📞 " + MyLanguage.pick(a, "Return to call", "कॉलवर परत जा") + who;
        }
        if (!what.contentEquals(bar.getText())) bar.setText(what);
        if (bar.getVisibility() != View.VISIBLE) bar.setVisibility(View.VISIBLE);
    }
}

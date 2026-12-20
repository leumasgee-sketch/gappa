/*
 * Public Gappa: is this phone connected to a group relay (relay/README.md)?
 *
 * Without a relay (the public default) the app runs on its own: offline models, or Claude with the person's own
 * Anthropic key. Everything that needs a relay (access requests, group codes, Gappa Chat, calls, log uploads,
 * training uploads, model-pack updates pushed by an admin) stays hidden or switched off.
 *
 * Licensed under the Apache License, Version 2.0.
 */

package nie.translator.rtranslator.family;

import android.content.Context;

import nie.translator.rtranslator.cloud.ClaudeTranslator;

public final class Group {
    private Group() {
    }

    public static boolean hasRelay(Context c) {
        String u = ClaudeTranslator.relayUrl(c);
        return u != null && u.startsWith("https://");
    }
}

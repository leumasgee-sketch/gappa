/*
 * RTranslator Marathi (mr43): the Claude API key, encrypted with a key in the Android Keystore
 * (EncryptedSharedPreferences). Not in the normal settings file, not in logs, not in Send logs.
 *
 * Licensed under the Apache License, Version 2.0.
 */

package nie.translator.rtranslator.cloud;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import androidx.security.crypto.EncryptedSharedPreferences;
import androidx.security.crypto.MasterKey;

public final class ClaudeKey {
    private static final String FILE = "claude_key_secure";
    private static final String KEY = "anthropicApiKey";
    private static SharedPreferences prefs;

    private ClaudeKey() {
    }

    private static synchronized SharedPreferences prefs(Context context) {
        if (prefs == null) {
            try {
                MasterKey mk = new MasterKey.Builder(context.getApplicationContext()).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build();
                prefs = EncryptedSharedPreferences.create(context.getApplicationContext(), FILE, mk,
                        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV, EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM);
            } catch (Exception e) {
                Log.e("ClaudeKey", "secure storage unavailable", e);
                return null;
            }
        }
        return prefs;
    }

    public static String get(Context context) {
        SharedPreferences p = prefs(context);
        String k = p == null ? null : p.getString(KEY, "");
        return k == null ? "" : k.trim();
    }

    /** Saves the key (empty or "clear" removes it). Returns false if secure storage is unavailable. */
    public static boolean set(Context context, String key) {
        SharedPreferences p = prefs(context);
        if (p == null) return false;
        String k = key == null ? "" : key.trim();
        if (k.isEmpty() || k.equalsIgnoreCase("clear")) p.edit().remove(KEY).apply();
        else p.edit().putString(KEY, k).apply();
        return true;
    }

    /** "…AbCd" for showing that a key is set, never the key. */
    public static String hint(Context context) {
        String k = get(context);
        if (k.isEmpty()) return "";
        return (k.startsWith("rtf-") ? "Family code …" : "…") + k.substring(Math.max(0, k.length() - 4));
    }
}

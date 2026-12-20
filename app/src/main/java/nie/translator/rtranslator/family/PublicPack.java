/*
 * Public Gappa: the model pack this build downloads from the public release (see docs/model-pack.md).
 * A new pack = a new release tag + these four values (tools/model-pack/build_pack.py prints them).
 *
 * Licensed under the Apache License, Version 2.0.
 */

package nie.translator.rtranslator.family;

public final class PublicPack {
    public static final String TAG = "packs-public-v1";
    public static final String ASSET = "Gappa-public-v1-model-pack.zip";
    public static final long SIZE = 1648475261L;
    public static final String SHA256 = "f45fce88a73df8f4a29ea5a26fda4f5ab79ee182bae5c916cd82baefd0848f6c";
    /** Unpacked size plus a little room. */
    public static final long UNPACKED = 2_100_000_000L;

    private PublicPack() {
    }
}

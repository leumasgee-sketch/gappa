# Builds the public model pack zip that the app downloads (Settings > Model files can also import it by hand).
#
# Usage: python build_pack.py <staging_dir> <out.zip>
# <staging_dir> holds one folder per model, each with the files listed in docs/model-pack.md:
#   indic_mr600/  punct_mr/  parakeet_en/  indictrans2/  indictrans2_en_mr/
# This script writes each folder's SHA256SUMS.txt (the app checks every file against it before using a folder),
# zips everything, and prints the four values for app/src/main/java/.../family/PublicPack.java.
import hashlib, os, sys, zipfile

REQUIRED = {
    "indictrans2": ["it2_encoder.int8.onnx", "it2_decoder.int8.onnx", "it2_model.SRC", "it2_src_vocab.txt", "it2_tgt_vocab.txt"],
    "indictrans2_en_mr": ["it2_encoder.int8.onnx", "it2_decoder.int8.onnx", "it2_model.SRC", "it2_src_vocab.txt", "it2_tgt_vocab.txt"],
    "indic_mr600": ["encoder.int8.onnx", "rnnt_enc.onnx", "rnnt_pred.onnx", "rnnt_joint.onnx", "vocab.txt"],
    "punct_mr": ["cadence_fast.int8.onnx", "gemma3_tokenizer.model", "vocab_keep.txt", "labels.txt"],
    "parakeet_en": ["encoder.int8.onnx", "decoder.int8.onnx", "joiner.int8.onnx", "tokens.txt", "mel_filters_128.json", "hann_400.json"],
}


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for b in iter(lambda: f.read(1 << 20), b""):
            h.update(b)
    return h.hexdigest()


stage, out = sys.argv[1], sys.argv[2]
for folder, files in REQUIRED.items():
    d = os.path.join(stage, folder)
    missing = [f for f in files if not os.path.isfile(os.path.join(d, f))]
    if missing:
        sys.exit(f"{folder}: missing {missing}")
    if not any(n.startswith("LICENSE") for n in os.listdir(d)):
        sys.exit(f"{folder}: no LICENSE* file (every model folder carries its licence)")
    names = sorted(n for n in os.listdir(d) if n != "SHA256SUMS.txt" and not n.startswith("LICENSE"))
    with open(os.path.join(d, "SHA256SUMS.txt"), "w") as f:
        for n in names:
            f.write(f"{sha256(os.path.join(d, n))}  {n}\n")

with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED, compresslevel=1) as z:
    for folder in REQUIRED:
        z.write(os.path.join(stage, folder), folder + "/")
        for n in sorted(os.listdir(os.path.join(stage, folder))):
            z.write(os.path.join(stage, folder, n), f"{folder}/{n}")

size = os.path.getsize(out)
unpacked = sum(os.path.getsize(os.path.join(stage, f, n)) for f in REQUIRED for n in os.listdir(os.path.join(stage, f)))
print(f"ASSET  = \"{os.path.basename(out)}\"")
print(f"SIZE   = {size}L")
print(f"SHA256 = \"{sha256(out)}\"")
print(f"unpacked bytes: {unpacked}")

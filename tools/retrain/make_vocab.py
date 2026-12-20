# Turns IndicTrans2's dict.SRC.json / dict.TGT.json into the one-piece-per-line vocab files the app reads
# (line number = id). Usage: python make_vocab.py <hf_model_dir> <out_dir>
import json, os, sys
src, out = sys.argv[1], sys.argv[2]
os.makedirs(out, exist_ok=True)
for name, dst in (("dict.SRC.json", "it2_src_vocab.txt"), ("dict.TGT.json", "it2_tgt_vocab.txt")):
    d = json.load(open(os.path.join(src, name), encoding="utf-8"))
    pieces = [p for p, _ in sorted(d.items(), key=lambda kv: kv[1])]
    assert [d[p] for p in pieces] == list(range(len(pieces))), name + ": ids are not 0..n-1"
    open(os.path.join(out, dst), "w", encoding="utf-8").write("\n".join(pieces))
print("wrote", out)

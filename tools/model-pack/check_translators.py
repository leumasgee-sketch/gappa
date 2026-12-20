# Quick check of exported IndicTrans2 folders: greedy-translates a few public sentences with the same ids the app
# uses (tags, SentencePiece pieces mapped through it2_src_vocab.txt, </s>). Prints one line per sentence.
# Usage: python check_translators.py <folder> mr-en|en-mr
import re, sys
import numpy as np, onnxruntime as ort, sentencepiece as spm

d, direction = sys.argv[1], sys.argv[2]
SENT = {
    "mr-en": ["तुम्ही कसे आहात?", "आज संध्याकाळी आम्ही बाजारात जाणार आहोत.", "मला उद्या सकाळी लवकर उठायचं आहे.",
              "पाऊस खूप पडतोय, रस्ते बंद आहेत.", "तुम्ही जेवलात का?", "माझा फोन चार्ज होत नाहीये."],
    "en-mr": ["How are you?", "We are going to the market this evening.", "I have to wake up early tomorrow morning.",
              "It is raining a lot and the roads are closed.", "Did you eat?", "My phone is not charging."],
}[direction]
src_tag, tgt_tag = ("mar_Deva", "eng_Latn") if direction == "mr-en" else ("eng_Latn", "mar_Deva")
sp = spm.SentencePieceProcessor(model_file=f"{d}/it2_model.SRC")
src = {w: i for i, w in enumerate(open(f"{d}/it2_src_vocab.txt", encoding="utf-8").read().split("\n"))}
tgt = open(f"{d}/it2_tgt_vocab.txt", encoding="utf-8").read().split("\n")
enc = ort.InferenceSession(f"{d}/it2_encoder.int8.onnx")
dec = ort.InferenceSession(f"{d}/it2_decoder.int8.onnx")
EOS, UNK = 2, 3
for s in SENT:
    prep = re.sub(r"\s*([?.,!])", r" \1", s.replace("०", "0"))
    ids = [src[src_tag], src[tgt_tag]] + [src.get(p, UNK) for p in sp.encode(prep, out_type=str)] + [EOS]
    cross = enc.run(None, {"input_ids": np.array([ids], dtype=np.int64)})[0]
    past = np.zeros((cross.shape[0], 2, 1, 8, 0, 64), dtype=np.float32)
    tok, out = EOS, []
    for _ in range(2 * len(ids) + 10):
        logits, past = dec.run(None, {"input_ids": np.array([[tok]], dtype=np.int64), "past_kv": past, "cross_kv": cross})
        tok = int(logits[0].argmax())
        if tok == EOS: break
        out.append(tgt[tok])
    print(s, "=>", "".join(out).replace("▁", " ").strip())

"""Fine-tune IndicTrans2 dist-200M on your own sentence pairs (the recipe used for the private family version).

  python finetune_indictrans2.py --model <hf_dir> --direction en-mr|mr-en --pairs my_pairs.jsonl \
      [--general general.tsv --general-n 3000] [--repeat 3] [--epochs 2] [--lr 3e-5] --out tuned.pt

<hf_dir>    ai4bharat/indictrans2-en-indic-dist-200M (en-mr) or ai4bharat/indictrans2-indic-en-dist-200M (mr-en),
            downloaded with `huggingface-cli download` after accepting the model's terms on Hugging Face.
my_pairs    one JSON object per line: {"en": "...", "mr": "..."}. Your own, checked translations (see
            docs/recovering-quality.md for how to collect them). Keep a held-out test set apart.
general     optional tab-separated "en<TAB>mr" lines of ordinary public sentences, mixed in so the model doesn't
            forget general language (3,000 lines were used; any public parallel corpus works).

Then export for the phone: python ../model-pack/export_indictrans2.py <hf_dir> <out_folder> --weights tuned.pt
Private family version results: en-mr casual chrF++ 45.6 -> 51.4, mr-en family chat chrF++ 40.9 -> 46.5 on held-out lines.
CPU is enough: about 50-75 minutes for ~5,000 pairs x 2 epochs on 4 cores (batch 8; 16 ran out of memory on 16 GB).
"""
import argparse, json, os, random, re, sys, time
import torch
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from app_it2 import preprocess
import sentencepiece as spm

a = argparse.ArgumentParser()
a.add_argument("--model", required=True); a.add_argument("--direction", required=True, choices=["en-mr", "mr-en"])
a.add_argument("--pairs", required=True); a.add_argument("--general"); a.add_argument("--general-n", type=int, default=3000)
a.add_argument("--repeat", type=int, default=3); a.add_argument("--epochs", type=int, default=2)
a.add_argument("--lr", type=float, default=3e-5); a.add_argument("--batch", type=int, default=8)
a.add_argument("--out", required=True); a.add_argument("--threads", type=int, default=4)
A = a.parse_args()
torch.set_num_threads(A.threads); random.seed(11); torch.manual_seed(11)
D = A.model
SRC = spm.SentencePieceProcessor(model_file=D + "/model.SRC"); TGT = spm.SentencePieceProcessor(model_file=D + "/model.TGT")
SV = json.load(open(D + "/dict.SRC.json")); TV = json.load(open(D + "/dict.TGT.json"))
EOS, UNK, PAD = 2, 3, 1
s_tag, t_tag = ("eng_Latn", "mar_Deva") if A.direction == "en-mr" else ("mar_Deva", "eng_Latn")
s_key, t_key = ("en", "mr") if A.direction == "en-mr" else ("mr", "en")


def src_ids(t):
    return [SV[s_tag], SV[t_tag]] + [SV.get(p, UNK) for p in SRC.encode(preprocess(t), out_type=str)] + [EOS]


def tgt_ids(t):
    return [TV.get(p, UNK) for p in TGT.encode(preprocess(t), out_type=str)] + [EOS]


def fits(p):
    return len(src_ids(p[0])) <= 96 and len(tgt_ids(p[1])) <= 110


SPL = re.compile(r"(?<=[.?!।])\s+")


def pieces(ps):   # long pairs split into sentences when both sides have the same number of sentences
    out = []
    for p in ps:
        if fits(p):
            out.append(p); continue
        x, y = SPL.split(p[0].strip()), SPL.split(p[1].strip())
        if len(x) == len(y): out += [q for q in zip(x, y) if fits(q)]
    return out


own = [json.loads(l) for l in open(A.pairs, encoding="utf-8") if l.strip()]
own = pieces([(r[s_key], r[t_key]) for r in own])
general = []
if A.general:
    rows = [l.rstrip("\n").split("\t") for l in open(A.general, encoding="utf-8")]
    rows = [(r[0], r[1]) if A.direction == "en-mr" else (r[1], r[0]) for r in rows if len(r) >= 2 and 3 <= len(r[0].split()) <= 14]
    general = random.sample(rows, min(A.general_n, len(rows)))
data = own * A.repeat + general
print("own %d (x%d) general %d total %d" % (len(own), A.repeat, len(general), len(data)), flush=True)

from transformers import AutoModelForSeq2SeqLM
M = AutoModelForSeq2SeqLM.from_pretrained(D, trust_remote_code=True, attn_implementation="eager"); M.train()
opt = torch.optim.AdamW(M.parameters(), lr=A.lr, weight_decay=0.0)


def batches(d):
    d = d[:]; random.shuffle(d)
    for i in range(0, len(d), A.batch):
        b = d[i:i + A.batch]
        s = [src_ids(e) for e, _ in b]; t = [tgt_ids(m) for _, m in b]
        S, T = max(map(len, s)), max(map(len, t))
        ids = torch.tensor([x + [PAD] * (S - len(x)) for x in s])
        lab = torch.tensor([x + [-100] * (T - len(x)) for x in t])
        dec = torch.tensor([[EOS] + x[:-1] + [PAD] * (T - len(x)) for x in t])
        yield ids, (ids != PAD).long(), dec, lab


steps = A.epochs * ((len(data) + A.batch - 1) // A.batch); step = 0
sched = torch.optim.lr_scheduler.LambdaLR(opt, lambda k: min(1.0, (k + 1) / 30) * max(0.0, 1 - k / steps))
t0 = time.time()
for ep in range(A.epochs):
    tot = n = 0
    for ids, am, dec, lab in batches(data):
        dm = (dec != PAD).long() | (torch.arange(dec.shape[1]) == 0).long()
        out = M(input_ids=ids, attention_mask=am, decoder_input_ids=dec, decoder_attention_mask=dm, labels=lab)
        out.loss.backward(); torch.nn.utils.clip_grad_norm_(M.parameters(), 1.0); opt.step(); sched.step(); opt.zero_grad()
        tot += out.loss.item(); n += 1; step += 1
        if step % 20 == 0: print("ep %d step %d/%d loss %.3f %.0fs" % (ep, step, steps, tot / n, time.time() - t0), flush=True)
    M.lm_head.weight = M.model.decoder.embed_tokens.weight   # keep the output layer tied to the embeddings
    torch.save(M.state_dict(), A.out + ".ep%d" % ep)
    print("saved", A.out + ".ep%d" % ep, flush=True)
os.replace(A.out + ".ep%d" % (A.epochs - 1), A.out)
print("done:", A.out)

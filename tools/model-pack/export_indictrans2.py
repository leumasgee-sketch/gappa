# Export an IndicTrans2 dist-200M checkpoint (indic-en or en-indic) to the two ONNX files Gappa's translator uses:
#   it2_encoder.int8.onnx  input_ids [1,S] -> cross_kv [18,2,1,8,S,64] (encoder output already projected to every
#                          decoder layer's cross-attention keys and values)
#   it2_decoder.int8.onnx  input_ids [1,1], past_kv [18,2,1,8,L,64], cross_kv -> logits [1,V], present_kv
# then int8 weights (onnxruntime dynamic quantization).
#
# The model is rebuilt here in plain PyTorch from the checkpoint's weights (pytorch_model.bin or model.safetensors),
# so no code from the model repository is run. Pre-norm fairseq transformer: 18+18 layers, d=512, 8 heads, GELU,
# scaled embeddings, sinusoidal positions starting at padding_idx+1, final layer norms.
#
# Usage: python export_indictrans2.py <checkpoint_dir> <out_dir> [--weights tuned.pt] [--no-enc-layernorm-embedding]
#   --weights: a state dict saved by tools/retrain/finetune_indictrans2.py, used instead of the checkpoint's own weights
#   --no-enc-layernorm-embedding: skip the encoder's embedding layer norm (some Hugging Face ports of IndicTrans2
#   compute it but never use it; check_translators.py shows which variant translates correctly).
import math, os, sys
import torch
import torch.nn.functional as F

torch.set_grad_enabled(False)
SRC_DIR, OUT = sys.argv[1], sys.argv[2]
ENC_LN_EMB = "--no-enc-layernorm-embedding" not in sys.argv
os.makedirs(OUT, exist_ok=True)

if os.path.exists(os.path.join(SRC_DIR, "model.safetensors")):
    from safetensors.torch import load_file
    W = load_file(os.path.join(SRC_DIR, "model.safetensors"))
else:
    W = torch.load(os.path.join(SRC_DIR, "pytorch_model.bin"), map_location="cpu", weights_only=True)
if "--weights" in sys.argv:
    W = torch.load(sys.argv[sys.argv.index("--weights") + 1], map_location="cpu", weights_only=True)
W = {k: v.float() for k, v in W.items()}

D, H, HD = 512, 8, 64
NL_ENC = 1 + max(int(k.split(".")[3]) for k in W if k.startswith("model.encoder.layers."))
NL = 1 + max(int(k.split(".")[3]) for k in W if k.startswith("model.decoder.layers."))
SCALE = math.sqrt(D)
PAD = 1


def sinusoids(n, dim, padding_idx):
    half = dim // 2
    e = math.log(10000) / (half - 1)
    e = torch.exp(torch.arange(half, dtype=torch.float) * -e)
    e = torch.arange(n, dtype=torch.float).unsqueeze(1) * e.unsqueeze(0)
    e = torch.cat([torch.sin(e), torch.cos(e)], dim=1).view(n, -1)
    e[padding_idx, :] = 0
    return e


POS = sinusoids(1024 + 2, D, PAD)


class Weights(torch.nn.Module):
    """Every checkpoint tensor as a buffer, so the ONNX export keeps them as initializers that get quantized."""

    def __init__(s, prefixes):
        super().__init__()
        for k, v in W.items():
            if any(k.startswith(p) for p in prefixes):
                s.register_buffer(k.replace(".", "__"), v.clone())

    def w(s, k):
        return getattr(s, k.replace(".", "__"))

    def ln(s, x, p):
        return F.layer_norm(x, (D,), s.w(p + ".weight"), s.w(p + ".bias"), 1e-5)

    def lin(s, x, p):
        b = p + ".bias"
        return F.linear(x, s.w(p + ".weight"), s.w(b) if b in W else None)


class Enc(Weights):
    def __init__(s):
        super().__init__(["model.encoder.", "model.decoder.layers."])
        s.register_buffer("pos", POS.clone())

    def forward(s, input_ids):   # [1,S]
        S = input_ids.shape[1]
        x = F.embedding(input_ids, s.w("model.encoder.embed_tokens.weight")) * SCALE + s.pos[2:2 + S].unsqueeze(0)
        if ENC_LN_EMB:
            x = s.ln(x, "model.encoder.layernorm_embedding")
        for i in range(NL_ENC):
            p = f"model.encoder.layers.{i}."
            r = x
            y = s.ln(x, p + "self_attn_layer_norm")
            q = (s.lin(y, p + "self_attn.q_proj") * HD ** -0.5).view(1, S, H, HD).transpose(1, 2)
            k = s.lin(y, p + "self_attn.k_proj").view(1, S, H, HD).transpose(1, 2)
            v = s.lin(y, p + "self_attn.v_proj").view(1, S, H, HD).transpose(1, 2)
            o = (torch.softmax(q @ k.transpose(2, 3), -1) @ v).transpose(1, 2).reshape(1, S, D)
            x = r + s.lin(o, p + "self_attn.out_proj")
            r = x
            y = s.ln(x, p + "final_layer_norm")
            x = r + s.lin(F.gelu(s.lin(y, p + "fc1")), p + "fc2")
        h = s.ln(x, "model.encoder.layer_norm")
        kv = []
        for i in range(NL):   # project once for every decoder layer's cross-attention
            p = f"model.decoder.layers.{i}.encoder_attn."
            k = s.lin(h, p + "k_proj").view(1, S, H, HD).transpose(1, 2)
            v = s.lin(h, p + "v_proj").view(1, S, H, HD).transpose(1, 2)
            kv.append(torch.stack([k, v]))
        return torch.stack(kv)   # [NL,2,1,H,S,HD]


class Dec(Weights):
    def __init__(s):
        super().__init__(["model.decoder."])
        s.register_buffer("pos", POS.clone())
        s.register_buffer("lm", W["lm_head.weight"] if "lm_head.weight" in W else W["model.decoder.embed_tokens.weight"])

    def forward(s, input_ids, past, cross):   # input_ids [1,1]; past [NL,2,1,H,L,HD]; cross [NL,2,1,H,S,HD]
        L = past.shape[4]
        x = F.embedding(input_ids, s.w("model.decoder.embed_tokens.weight")) * SCALE + s.pos[L + 2].view(1, 1, D)
        x = s.ln(x, "model.decoder.layernorm_embedding")
        pres = []
        for i in range(NL):
            p = f"model.decoder.layers.{i}."
            r = x
            y = s.ln(x, p + "self_attn_layer_norm")
            q = (s.lin(y, p + "self_attn.q_proj") * HD ** -0.5).view(1, 1, H, HD).transpose(1, 2)
            kn = s.lin(y, p + "self_attn.k_proj").view(1, 1, H, HD).transpose(1, 2)
            vn = s.lin(y, p + "self_attn.v_proj").view(1, 1, H, HD).transpose(1, 2)
            K = torch.cat([past[i, 0], kn], 2)
            V = torch.cat([past[i, 1], vn], 2)
            pres.append(torch.stack([K, V]))
            o = (torch.softmax(q @ K.transpose(2, 3), -1) @ V).transpose(1, 2).reshape(1, 1, D)
            x = r + s.lin(o, p + "self_attn.out_proj")
            r = x
            y = s.ln(x, p + "encoder_attn_layer_norm")
            q = (s.lin(y, p + "encoder_attn.q_proj") * HD ** -0.5).view(1, 1, H, HD).transpose(1, 2)
            o = (torch.softmax(q @ cross[i, 0].transpose(2, 3), -1) @ cross[i, 1]).transpose(1, 2).reshape(1, 1, D)
            x = r + s.lin(o, p + "encoder_attn.out_proj")
            r = x
            y = s.ln(x, p + "final_layer_norm")
            x = r + s.lin(F.gelu(s.lin(y, p + "fc1")), p + "fc2")
        x = s.ln(x, "model.decoder.layer_norm")
        return F.linear(x, s.lm)[:, 0, :], torch.stack(pres)


E, Dm = Enc().eval(), Dec().eval()
ids = torch.tensor([[4, 5, 100, 200, 300, 2]])
cross = E(ids)
torch.onnx.export(E, (ids,), os.path.join(OUT, "it2_encoder.onnx"), input_names=["input_ids"], output_names=["cross_kv"],
                  dynamic_axes={"input_ids": {1: "S"}, "cross_kv": {4: "S"}}, opset_version=17, dynamo=False)
past = torch.zeros(NL, 2, 1, H, 3, HD)
torch.onnx.export(Dm, (torch.tensor([[2]]), past, cross), os.path.join(OUT, "it2_decoder.onnx"),
                  input_names=["input_ids", "past_kv", "cross_kv"], output_names=["logits", "present_kv"],
                  dynamic_axes={"past_kv": {4: "L"}, "cross_kv": {4: "S"}, "present_kv": {4: "L1"}}, opset_version=17, dynamo=False)

from onnxruntime.quantization import quantize_dynamic, QuantType
for n in ("it2_encoder", "it2_decoder"):
    quantize_dynamic(os.path.join(OUT, n + ".onnx"), os.path.join(OUT, n + ".int8.onnx"), weight_type=QuantType.QInt8)
    os.remove(os.path.join(OUT, n + ".onnx"))
print("exported", OUT, "encoder layernorm_embedding:", ENC_LN_EMB)

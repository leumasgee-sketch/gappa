# Export IndicTrans2 indic-en dist-200M to ONNX: encoder (+cross K/V) and a cached decoder step.
import torch, math, sys, numpy as np
from transformers import AutoModelForSeq2SeqLM
torch.set_grad_enabled(False)
M=AutoModelForSeq2SeqLM.from_pretrained('/tmp/claude-0/dl/it2_indic_en',trust_remote_code=True,attn_implementation='eager').eval()
enc=M.model.encoder; dec=M.model.decoder; H=8; D=512; HD=64; NL=len(dec.layers)
class Enc(torch.nn.Module):
    def __init__(s): super().__init__(); s.enc=enc; s.layers=dec.layers
    def forward(s, input_ids):
        am=torch.ones_like(input_ids)
        h=s.enc(input_ids=input_ids,attention_mask=am).last_hidden_state   # [1,S,512]
        S=h.shape[1]
        kv=[]
        for l in s.layers:
            k=l.encoder_attn.k_proj(h).view(1,S,H,HD).transpose(1,2)
            v=l.encoder_attn.v_proj(h).view(1,S,H,HD).transpose(1,2)
            kv.append(torch.stack([k,v]))
        return torch.stack(kv)   # [NL,2,1,H,S,HD]
POS=dec.embed_positions.weights   # sinusoidal table
class Dec(torch.nn.Module):
    def __init__(s):
        super().__init__(); s.dec=dec; s.lm=M.lm_head; s.register_buffer('pos',POS.clone())
    def forward(s, input_ids, past, cross):   # input_ids [1,1]; past [NL,2,1,H,L,HD]; cross [NL,2,1,H,S,HD]
        L=past.shape[4]
        x=s.dec.embed_tokens(input_ids)*s.dec.embed_scale
        x=x+s.pos[L+2].view(1,1,D)
        x=s.dec.layernorm_embedding(x)
        pres=[]
        for i,l in enumerate(s.dec.layers):
            r=x; y=l.self_attn_layer_norm(x)
            a=l.self_attn
            q=(a.q_proj(y)*a.scaling).view(1,1,H,HD).transpose(1,2)
            kn=a.k_proj(y).view(1,1,H,HD).transpose(1,2); vn=a.v_proj(y).view(1,1,H,HD).transpose(1,2)
            K=torch.cat([past[i,0],kn],2); V=torch.cat([past[i,1],vn],2)
            pres.append(torch.stack([K,V]))
            w=torch.softmax(q@K.transpose(2,3),-1); o=(w@V).transpose(1,2).reshape(1,1,D)
            x=r+a.out_proj(o)
            r=x; y=l.encoder_attn_layer_norm(x); c=l.encoder_attn
            q=(c.q_proj(y)*c.scaling).view(1,1,H,HD).transpose(1,2)
            w=torch.softmax(q@cross[i,0].transpose(2,3),-1); o=(w@cross[i,1]).transpose(1,2).reshape(1,1,D)
            x=r+c.out_proj(o)
            r=x; y=l.final_layer_norm(x); x=r+l.fc2(l.activation_fn(l.fc1(y)))
        x=s.dec.layer_norm(x)
        return s.lm(x)[:,0,:], torch.stack(pres)
E,Dm=Enc().eval(),Dec().eval()
ids=torch.tensor([[4,5,100,200,300,2]])
cross=E(ids)
torch.onnx.export(E,(ids,),'it2_encoder.onnx',input_names=['input_ids'],output_names=['cross_kv'],dynamic_axes={'input_ids':{1:'S'},'cross_kv':{4:'S'}},opset_version=17,dynamo=False)
past=torch.zeros(NL,2,1,H,3,HD)
torch.onnx.export(Dm,(torch.tensor([[2]]),past,cross),'it2_decoder.onnx',input_names=['input_ids','past_kv','cross_kv'],output_names=['logits','present_kv'],dynamic_axes={'past_kv':{4:'L'},'cross_kv':{4:'S'},'present_kv':{4:'L1'}},opset_version=17,dynamo=False)
print('exported')

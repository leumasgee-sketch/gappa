# Python port of the app's IndicTransTranslator (greedy, same preprocessing), for desktop tests only.
import re, numpy as np, onnxruntime as ort, sentencepiece as spm, sys
LAYERS,HEADS,HEAD_DIM=18,8,64; EOS,UNK=2,3
PUNCT="!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~।॥"
def preprocess(t):
    b=[]
    for c in t:
        if c in '\r‌‍': continue
        c={'`':"'",'´':"'",'‘':"'",'‚':"'",'’':"'",'„':'"','“':'"','”':'"','«':'"','»':'"','–':'-','—':'-','ॲ':'ए'}.get(c,c)
        if '०'<=c<='९': c=chr(ord('0')+ord(c)-ord('०'))
        b.append(' '+c+' ' if c in PUNCT else c)
    return re.sub(r'\s+',' ',''.join(b).strip())
class IT2:
    def __init__(s,d,src='eng_Latn',tgt='mar_Deva'):
        s.sp=spm.SentencePieceProcessor(model_file=d+'/it2_model.SRC')
        s.sv={w:i for i,w in enumerate(open(d+'/it2_src_vocab.txt',encoding='utf-8').read().split('\n'))}
        s.tv=open(d+'/it2_tgt_vocab.txt',encoding='utf-8').read().split('\n')
        s.st,s.tt=s.sv[src],s.sv[tgt]
        o=ort.SessionOptions(); o.intra_op_num_threads=int(__import__('os').environ.get('IT2_THREADS','4'))
        s.enc=ort.InferenceSession(d+'/it2_encoder.int8.onnx',o); s.dec=ort.InferenceSession(d+'/it2_decoder.int8.onnx',o)
    def translate(s,text):
        ids=[s.st,s.tt]+[s.sv.get(p,UNK) for p in s.sp.encode(preprocess(text),out_type=str)]+[EOS]
        cross=s.enc.run(None,{'input_ids':np.array([ids],dtype=np.int64)})[0]
        past=np.zeros((LAYERS,2,1,HEADS,0,HEAD_DIM),dtype=np.float32); tok=EOS; out=[]
        for _ in range(min(256,2*len(ids)+10)):
            lg,past=s.dec.run(None,{'input_ids':np.array([[tok]],dtype=np.int64),'past_kv':past,'cross_kv':cross})[:2]
            tok=int(np.argmax(lg[0]))
            if tok==EOS: break
            out.append(tok)
        j=''.join(s.tv[i] for i in out if UNK<i<len(s.tv)).replace('▁',' ')
        j=re.sub(r'\s+',' ',j.strip()); j=re.sub(r' ([.,!?;:%)\]}।॥])',r'\1',j); return re.sub(r'([(\[{]) ',r'\1',j)
if __name__=='__main__':
    m=IT2(sys.argv[1])
    for l in open(sys.argv[2],encoding='utf-8'):
        if l.strip(): print(l.strip(),'\n  ->',m.translate(l.strip()))

import torch, onnx, numpy as np, shutil
from onnxruntime.quantization import quantize_dynamic, QuantType
sd=torch.load('/tmp/claude-0/dl/nemo_x/model_weights.ckpt',map_location='cpu')
emb=sd['decoder.prediction.embed.weight']; print('blank row zero:', float(emb[5632].abs().max()))
E=torch.cat([emb[:256],torch.zeros(1,640)])  # 256 = blank / start
class Pred(torch.nn.Module):
    def __init__(s):
        super().__init__(); s.E=torch.nn.Parameter(E)
        s.Wih=torch.nn.Parameter(sd['decoder.prediction.dec_rnn.lstm.weight_ih_l0'].T.contiguous())
        s.Whh=torch.nn.Parameter(sd['decoder.prediction.dec_rnn.lstm.weight_hh_l0'].T.contiguous())
        s.b=torch.nn.Parameter(sd['decoder.prediction.dec_rnn.lstm.bias_ih_l0']+sd['decoder.prediction.dec_rnn.lstm.bias_hh_l0'])
        s.Wp=torch.nn.Parameter(sd['joint.pred.weight'].T.contiguous()); s.bp=torch.nn.Parameter(sd['joint.pred.bias'])
    def forward(s,token,h,c):
        x=s.E[token]                      # [1,640]
        z=x@s.Wih+h@s.Whh+s.b
        i,f,g,o=z.chunk(4,-1)
        c2=torch.sigmoid(f)*c+torch.sigmoid(i)*torch.tanh(g)
        h2=torch.sigmoid(o)*torch.tanh(c2)
        return h2@s.Wp+s.bp, h2, c2
class EncProj(torch.nn.Module):
    def __init__(s):
        super().__init__(); s.W=torch.nn.Parameter(sd['joint.enc.weight'].T.contiguous()); s.b=torch.nn.Parameter(sd['joint.enc.bias'])
    def forward(s,enc):                   # [1,512,T] -> [T,640]
        return enc[0].transpose(0,1)@s.W+s.b
class Joint(torch.nn.Module):
    def __init__(s):
        super().__init__(); s.W=torch.nn.Parameter(sd['joint.joint_net.2.mr.weight'].T.contiguous()); s.b=torch.nn.Parameter(sd['joint.joint_net.2.mr.bias'])
    def forward(s,f,g):                   # [1,640],[1,640] -> log-probs [1,257]
        return torch.log_softmax(torch.relu(f+g)@s.W+s.b,-1)
P,EP,J=Pred().eval(),EncProj().eval(),Joint().eval()
z=torch.zeros(1,640)
torch.onnx.export(P,(torch.tensor([256]),z,z),'rnnt_pred_fp32.onnx',input_names=['token','h','c'],output_names=['g','h_out','c_out'],opset_version=17,dynamo=False)
torch.onnx.export(EP,(torch.randn(1,512,7),),'rnnt_enc_fp32.onnx',input_names=['enc'],output_names=['f'],dynamic_axes={'enc':{2:'T'},'f':{0:'T'}},opset_version=17,dynamo=False)
torch.onnx.export(J,(z,z),'rnnt_joint_fp32.onnx',input_names=['f','g'],output_names=['logprobs'],opset_version=17,dynamo=False)
for n in ['pred','enc','joint']:
    quantize_dynamic(f'rnnt_{n}_fp32.onnx',f'rnnt_{n}.int8.onnx',weight_type=QuantType.QInt8)
# encoder graph exposing encoder states
m=onnx.load('/tmp/claude-0/dl/vv/model.int8.opt.onnx',load_external_data=False)
m.graph.output.append(onnx.helper.make_tensor_value_info('/Transpose_2_output_0',onnx.TensorProto.FLOAT,['B',512,'T']))
m.graph.output[1].name='/Transpose_2_output_0'
onnx.save(m,'model.int8.opt.rnnt.onnx')

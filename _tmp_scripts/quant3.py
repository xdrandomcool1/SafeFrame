import os, time, glob, numpy as np, onnxruntime as ort
from onnxruntime.quantization import quantize_dynamic, quantize_static, QuantType, QuantFormat, CalibrationDataReader
from PIL import Image
M="D:/OTIO/SafeFrame/_tmp_models/"
src=M+"pakaho26s_320.onnx"
def bench(p,th=2,n=20):
    so=ort.SessionOptions(); so.log_severity_level=3; so.intra_op_num_threads=th
    s=ort.InferenceSession(p,so,providers=["CPUExecutionProvider"]); nm=s.get_inputs()[0].name
    x=np.random.rand(1,3,320,320).astype(np.float32)
    for _ in range(3): s.run(None,{nm:x})
    ts=[]
    for _ in range(n):
        t=time.perf_counter(); s.run(None,{nm:x}); ts.append((time.perf_counter()-t)*1000)
    ts.sort(); return round(ts[len(ts)//2],1)
try:
    d=M+"pak_dyn.onnx"; quantize_dynamic(src,d,weight_type=QuantType.QInt8)
    print("dynamic QOperator ->",bench(d), round(os.path.getsize(d)/1e6,2),"MB")
except Exception as e: print("dynamic ERR",str(e)[:150])

# QDQ static with a tiny calibration set
class RD(CalibrationDataReader):
    def __init__(self, files, name):
        self.name=name; self.i=0; self.data=[]
        for f in files:
            im=Image.open(f).convert("RGB").resize((320,320),Image.BILINEAR)
            self.data.append({name:(np.asarray(im,dtype=np.float32)/255.).transpose(2,0,1)[None]})
    def get_next(self):
        if self.i>=len(self.data): return None
        d=self.data[self.i]; self.i+=1; return d
so=ort.SessionOptions(); so.log_severity_level=3
s=ort.InferenceSession(src,so,providers=["CPUExecutionProvider"])
files=[M+"bus.jpg"]+glob.glob(M+"*.jpg")
try:
    d2=M+"pak_qdq.onnx"
    quantize_static(src,d2,RD(files,s.get_inputs()[0].name),quant_format=QuantFormat.QDQ,per_channel=True,weight_type=QuantType.QInt8,activation_type=QuantType.QUInt8)
    print("static QDQ ->",bench(d2), round(os.path.getsize(d2)/1e6,2),"MB")
except Exception as e: print("static QDQ ERR",str(e)[:200])

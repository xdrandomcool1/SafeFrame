import os, time, numpy as np, onnxruntime as ort
from onnxruntime.quantization import quantize_dynamic, QuantType, QuantFormat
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
    ts.sort(); return round(ts[len(ts)//2],1), round(ts[int(len(ts)*.9)],1)
print("FP32", bench(src), round(os.path.getsize(src)/1e6,2),"MB")
for fmt,lbl in [(QuantFormat.QDQ,"QDQ"),(QuantFormat.QOperator,"QOperator")]:
    for per in (False,True):
        dst=M+f"pak_q_{lbl}_{'pc' if per else 't'}.onnx"
        try:
            quantize_dynamic(src,dst,weight_type=QuantType.QInt8,quant_format=fmt,per_channel=per)
            print(lbl,"per_channel",per,"->",bench(dst), round(os.path.getsize(dst)/1e6,2),"MB")
        except Exception as e: print(lbl,"per_channel",per,"ERR",str(e)[:120])

import time, onnx, onnxruntime as ort, numpy as np
from onnxruntime.quantization import quantize_dynamic, QuantType
M="D:/OTIO/SafeFrame/_tmp_models/"
src=M+"yolo26s-nsfw_v3.onnx"; dst=M+"yolo26s-nsfw_v3_int8.onnx"
quantize_dynamic(src, dst, weight_type=QuantType.QInt8)
import os; print("int8 size MB", round(os.path.getsize(dst)/1e6,2), " fp32 MB", round(os.path.getsize(src)/1e6,2))
def bench(p,threads=2,n=25):
    so=ort.SessionOptions(); so.log_severity_level=3; so.intra_op_num_threads=threads
    s=ort.InferenceSession(p,so,providers=["CPUExecutionProvider"])
    x=np.random.rand(1,3,640,640).astype(np.float32); nm=s.get_inputs()[0].name
    for _ in range(3): s.run(None,{nm:x})
    ts=[]
    for _ in range(n):
        t=time.perf_counter(); s.run(None,{nm:x}); ts.append((time.perf_counter()-t)*1000)
    ts.sort(); return ts[len(ts)//2], ts[int(len(ts)*.9)]
for th in (2,4):
    m,p=bench(dst,th); print(f"yolo26s v3 INT8 t={th}: med {m:.1f} p90 {p:.1f}")

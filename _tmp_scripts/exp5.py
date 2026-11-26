import os
os.environ["YOLO_VERBOSE"]="False"
from ultralytics import YOLO
import onnxruntime as ort, numpy as np, time
M="D:/OTIO/SafeFrame/_tmp_models/"
def info(p):
    so=ort.SessionOptions(); so.log_severity_level=3
    s=ort.InferenceSession(p,so,providers=["CPUExecutionProvider"])
    return s.get_inputs()[0].shape,[o.shape for o in s.get_outputs()]
def bench(p,th=2,n=20):
    so=ort.SessionOptions(); so.log_severity_level=3; so.intra_op_num_threads=th
    s=ort.InferenceSession(p,so,providers=["CPUExecutionProvider"])
    sh=s.get_inputs()[0].shape; nm=s.get_inputs()[0].name
    x=np.random.rand(*[d if isinstance(d,int) else 1 for d in sh]).astype(np.float32)
    for _ in range(3): s.run(None,{nm:x})
    ts=[]
    for _ in range(n):
        t=time.perf_counter(); s.run(None,{nm:x}); ts.append((time.perf_counter()-t)*1000)
    ts.sort(); return ts[len(ts)//2], ts[int(len(ts)*.9)]

m=YOLO(M+"yolo26s-nsfw_v3.pt")
m.model.end2end=False
try:
    p=m.export(format="onnx", imgsz=320, simplify=True, opset=12, dynamic=False)
    os.replace(p, M+"p26s_320_raw.onnx")
    print("RAW320", info(M+"p26s_320_raw.onnx"), round(os.path.getsize(M+"p26s_320_raw.onnx")/1e6,2),"MB")
    print("bench", bench(M+"p26s_320_raw.onnx"))
except Exception as e: print("ERR", str(e)[:300])

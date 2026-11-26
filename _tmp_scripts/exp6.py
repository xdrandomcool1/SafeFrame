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
    ts.sort(); return round(ts[len(ts)//2],1), round(ts[int(len(ts)*.9)],1)
for name,lbl in [("erax_n.pt","EraX yolo11n"),("yolo11n_nsfw.pt","Felldude yolo11n")]:
    try:
        m=YOLO(M+name); print(lbl,"classes:",m.names)
        p=m.export(format="onnx", imgsz=320, simplify=True, opset=12, dynamic=False)
        out=M+lbl.split()[0]+"_320.onnx"; os.replace(p,out)
        print("  ",info(out), round(os.path.getsize(out)/1e6,2),"MB", "bench", bench(out))
    except Exception as e: print(lbl,"ERR",str(e)[:200])
print("current nudenet FP32", bench("D:/OTIO/SafeFrame/SafeFrame-Android/app/src/main/assets/models/nudenet_320n.onnx"))
print("pakaho 320 (nms baked)", bench(M+"yolo26s-nsfw_v3.onnx"))

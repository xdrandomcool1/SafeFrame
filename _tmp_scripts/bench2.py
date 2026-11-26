import time, onnxruntime as ort, numpy as np
def bench(path, shape, threads, n=25):
    so = ort.SessionOptions(); so.log_severity_level=3; so.intra_op_num_threads=threads
    s = ort.InferenceSession(path, so, providers=["CPUExecutionProvider"])
    x = np.random.rand(*shape).astype(np.float32); name = s.get_inputs()[0].name
    for _ in range(3): s.run(None, {name:x})
    ts=[]
    for _ in range(n):
        t=time.perf_counter(); s.run(None,{name:x}); ts.append((time.perf_counter()-t)*1000)
    ts.sort(); return ts[len(ts)//2], ts[int(len(ts)*0.9)]
M="D:/OTIO/SafeFrame/_tmp_models/"; A="D:/OTIO/SafeFrame/SafeFrame-Android/app/src/main/assets/models/"
cases=[(A+"nudenet_320n.onnx",(1,3,320,320),"nudenet320 FP32"),
       (A+"nudenet_320n_int8.onnx",(1,3,320,320),"nudenet320 INT8"),
       (M+"yolo26s-nsfw_v2.onnx",(1,3,640,640),"yolo26s v2 640"),
       (M+"yolo26s-nsfw_v3.onnx",(1,3,640,640),"yolo26s v3 640")]
for p,sh,lbl in cases:
    for th in (1,2,4):
        try:
            med,p90=bench(p,sh,th); print(f"{lbl:20s} t={th}  med {med:7.1f}  p90 {p90:7.1f}")
        except Exception as e: print(f"{lbl:20s} t={th}  ERR {str(e)[:60]}")

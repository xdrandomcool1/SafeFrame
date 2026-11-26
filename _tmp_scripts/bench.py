import sys, time, onnxruntime as ort, numpy as np
def bench(path, shape, n=30):
    so = ort.SessionOptions(); so.log_severity_level=3; so.intra_op_num_threads=2
    s = ort.InferenceSession(path, so, providers=["CPUExecutionProvider"])
    x = np.random.rand(*shape).astype(np.float32)
    name = s.get_inputs()[0].name
    for _ in range(3): s.run(None, {name:x})
    ts=[]
    for _ in range(n):
        t=time.perf_counter(); s.run(None,{name:x}); ts.append((time.perf_counter()-t)*1000)
    ts.sort()
    return ts[len(ts)//2], ts[int(len(ts)*0.9)]
M="D:/OTIO/SafeFrame/_tmp_models/"
A="D:/OTIO/SafeFrame/SafeFrame-Android/app/src/main/assets/models/"
for p,sh,lbl in [
  (A+"nudenet_320n.onnx",(1,3,320,320),"current FP32 320"),
  (A+"nudenet_320n_int8.onnx",(1,3,320,320),"current INT8 320"),
  (M+"yolo26s-nsfw_v2.onnx",(1,3,640,640),"cand s640 FP32"),
  (M+"yolo26s-nsfw_v2.onnx",(1,3,320,320),"cand s640 @320"),
]:
    try:
        med,p90=bench(p,sh); print(f"{lbl:22s} median {med:7.1f} ms  p90 {p90:7.1f} ms")
    except Exception as e: print(f"{lbl:22s} ERR {str(e)[:110]}")

import time, onnxruntime as ort, numpy as np, os
def bench(p,threads,n=25):
    so=ort.SessionOptions(); so.log_severity_level=3; so.intra_op_num_threads=threads
    s=ort.InferenceSession(p,so,providers=["CPUExecutionProvider"])
    sh=s.get_inputs()[0].shape; nm=s.get_inputs()[0].name
    x=np.random.rand(*[1 if not isinstance(d,int) else d for d in sh]).astype(np.float32)
    for _ in range(3): s.run(None,{nm:x})
    ts=[]
    for _ in range(n):
        t=time.perf_counter(); s.run(None,{nm:x}); ts.append((time.perf_counter()-t)*1000)
    ts.sort(); return sh, [o.shape for o in s.get_outputs()], ts[len(ts)//2], ts[int(len(ts)*.9)]
for p,l in [("D:/OTIO/SafeFrame/_tmp_models/yolo26s-nsfw_v3.onnx","cand 320"),
            ("D:/OTIO/SafeFrame/SafeFrame-Android/app/src/main/assets/models/nudenet_320n.onnx","current FP32 320")]:
    for th in (2,):
        sh,osh,med,p90=bench(p,th); print(f"{l}: in {sh} out {osh} t={th} med {med:.1f} p90 {p90:.1f}")

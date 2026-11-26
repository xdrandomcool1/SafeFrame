import sys, os
sys.path.insert(0,"D:/OTIO/SafeFrame/tools/eval"); sys.dont_write_bytecode=True
import numpy as np, onnxruntime as ort
from PIL import Image
import benign_eval as B
M="D:/OTIO/SafeFrame/_tmp_models/"; A="D:/OTIO/SafeFrame/SafeFrame-Android/app/src/main/assets/models/"

def raw_scores(path, n=40, seed=2026):
    so=ort.SessionOptions(); so.log_severity_level=3; so.intra_op_num_threads=2
    s=ort.InferenceSession(path,so,providers=["CPUExecutionProvider"]); nm=s.get_inputs()[0].name
    per_gen={}; mx=[]
    for kind, screen in B.screens(n, seed):
        w,h=screen.size; frame=screen.resize((max(1,w//2),max(1,h//2)),Image.BILINEAR)
        g=B.Geometry(*frame.size)
        px=np.asarray(frame.resize((g.dw,g.dh),Image.BILINEAR),dtype=np.uint8)
        canvas=np.full((B.INPUT,B.INPUT,3),B.PAD,dtype=np.uint8)
        canvas[g.pad_y:g.pad_y+g.dh, g.pad_x:g.pad_x+g.dw]=px
        x=(canvas.astype(np.float32)/255.).transpose(2,0,1)[None]
        out=s.run(None,{nm:x})[0][0]
        if out.shape[0]==6: best=float(out[:,4].max()) if out.size else 0.0
        else: best=float(out[4:,:].max())
        per_gen.setdefault(kind,[]).append(best); mx.append(best)
        del screen, frame
    return per_gen, mx

for lbl,p in [("current FP32",A+"nudenet_320n.onnx"),("pakaho26s",M+"pakaho26s_320.onnx"),
              ("erax",M+"EraX_320.onnx"),("felldude",M+"Felldude_320.onnx")]:
    pg,mx=raw_scores(p)
    mx=np.array(mx)
    print(f"\n{lbl}: max score per image -> mean {mx.mean():.3f} p90 {np.percentile(mx,90):.3f} max {mx.max():.3f}")
    for k,v in sorted(pg.items()):
        v=np.array(v); print(f"   {k:<18} mean {v.mean():.3f} max {v.max():.3f}")

import sys, os, time
sys.path.insert(0, "D:/OTIO/SafeFrame/tools/eval")
sys.dont_write_bytecode = True
import numpy as np
from PIL import Image
import benign_eval as B

M = "D:/OTIO/SafeFrame/_tmp_models/"; A = "D:/OTIO/SafeFrame/SafeFrame-Android/app/src/main/assets/models/"

PAKAHO = {0:15,1:6,2:10,3:11,4:8,5:13,6:17,7:2,8:1,9:12,10:9,11:7,12:16,13:3,14:0,15:4,16:None,17:5,18:14}
ERAX   = {0:6, 1:4, 2:3, 3:14, 4:4}
FELL   = {0:None,1:3,2:4,3:2,4:5,5:14,6:6,7:4,8:4,9:4}

class D(B.Detector):
    def __init__(self, path, mapping=None):
        super().__init__(path); self.mapping = mapping
    def _collect(self, out, g, px, ox, oy, sx, sy, cands):
        if self.mapping is None:
            return super()._collect(out, g, px, ox, oy, sx, sy, cands)
        if out.shape[-1] == 6:   # end2end: (300,6) x1y1x2y2,score,cls
            rows = out
            def bx(r):
                return (ox + g.nx(min(r[0],r[2]))*sx, oy + g.ny(min(r[1],r[3]))*sy,
                        ox + g.nx(max(r[0],r[2]))*sx, oy + g.ny(max(r[1],r[3]))*sy)
            app = {}
            for r in rows:
                sc = float(r[4]); ci = int(round(float(r[5])))
                a = self.mapping.get(ci)
                if a is None or sc <= 0: continue
                b = bx(r)
                if a not in app or sc > app[a][0]: app[a] = (sc, b)
            faces = [b for a,(s,b) in app.items() if a in (1,12) and s >= B.FACE_THRESHOLD]
            for a,(s,b) in app.items():
                if a not in B.SENSITIVE: continue
                bw, bh = b[2]-b[0], b[3]-b[1]
                if bw*bh < 0.00010 or bw < 0.009 or bh < 0.009: continue
                if s < B.CLASS_THRESHOLD[a]: continue
                if s < 0.55 and B.portrait_false_alarm(b, a, s, faces): continue
                cands.append((s, a, b, -1.0))
            return
        # raw YOLO head, remap class rows
        ncls = out.shape[0]-4
        acc = {}
        for cand, a in self.mapping.items():
            if a is None or cand >= ncls: continue
            row = out[4+cand]
            if a not in acc: acc[a] = row.copy()
            else: np.maximum(acc[a], row, out=acc[a])
        def box(col):
            cx, cy, bw, bh = out[0,col], out[1,col], out[2,col], out[3,col]
            return (ox + g.nx(cx-bw/2)*sx, oy + g.ny(cy-bh/2)*sy, ox + g.nx(cx+bw/2)*sx, oy + g.ny(cy+bh/2)*sy)
        faces = []
        for fc in (1,12):
            if fc in acc:
                for col in np.nonzero(acc[fc] >= B.FACE_THRESHOLD)[0]:
                    if len(faces) >= B.MAX_FACES: break
                    faces.append(box(col))
        for a in B.SENSITIVE:
            if a not in acc: continue
            row = acc[a]; th = B.CLASS_THRESHOLD[a]
            for col in np.nonzero(row >= th)[0]:
                s = float(row[col]); b = box(col)
                bw, bh = b[2]-b[0], b[3]-b[1]
                if bw*bh < 0.00010 or bw < 0.009 or bh < 0.009: continue
                if s < 0.55 and B.portrait_false_alarm(b, a, s, faces): continue
                cx, cy, w, h = (float(v) for v in out[0:4, col])
                skin = B.skin_ratio(px, min(max(int(cx-w/2-g.pad_x),0),g.dw), min(max(int(cy-h/2-g.pad_y),0),g.dh),
                                        min(max(int(cx+w/2-g.pad_x),0),g.dw), min(max(int(cy+h/2-g.pad_y),0),g.dh))
                cands.append((s, a, b, skin))

def run(path, mapping, n, seed=2026):
    det = D(path, mapping); imgs = masked = 0; per = {}; lat = []
    for kind, screen in B.screens(n, seed):
        w, h = screen.size
        frame = screen.resize((max(1,w//2), max(1,h//2)), Image.BILINEAR)
        t1 = time.time(); dets, _ = det.detect(frame); lat.append((time.time()-t1)*1000)
        imgs += 1; hit = False
        for cls, s, area, skin in dets:
            if B.decide_250(cls, s, area, skin) == "mask":
                hit = True; per[B.LABELS[cls]] = per.get(B.LABELS[cls],0)+1
        masked += int(hit); del screen, frame
    lat.sort()
    return dict(imgs=imgs, masked=masked, rate=masked/imgs, masks=sum(per.values()), per=per,
                med=lat[len(lat)//2], p90=lat[int(len(lat)*.9)])

MODELS = [("current nudenet320 FP32", A+"nudenet_320n.onnx", None),
          ("pakaho yolo26s (end2end)", M+"pakaho26s_320.onnx", PAKAHO),
          ("erax yolo11n", M+"EraX_320.onnx", ERAX),
          ("felldude yolo11n", M+"Felldude_320.onnx", FELL)]
N = int(sys.argv[1]) if len(sys.argv)>1 else 150
print(f"{'model':<26} {'imgs':>5} {'img/mask':>9} {'rate':>6} {'masks':>6} {'med ms':>7} {'p90':>7}")
for lbl, path, mp in MODELS:
    if not os.path.exists(path): print(f"{lbl:<26} MISSING"); continue
    r = run(path, mp, N)
    print(f"{lbl:<26} {r['imgs']:>5} {r['masked']:>9} {r['rate']:>5.1%} {r['masks']:>6} {r['med']:>7.1f} {r['p90']:>7.1f}")
    if r['per']: print("       ", dict(sorted(r['per'].items(), key=lambda kv:-kv[1])[:6]))

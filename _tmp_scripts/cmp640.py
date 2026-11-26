import sys, os, time
sys.path.insert(0,"D:/OTIO/SafeFrame/tools/eval"); sys.dont_write_bytecode=True
import numpy as np, onnxruntime as ort
from PIL import Image
import benign_eval as B
M="D:/OTIO/SafeFrame/_tmp_models/"; A="D:/OTIO/SafeFrame/SafeFrame-Android/app/src/main/assets/models/"

class Det(B.Detector):
    """benign_eval Detector with configurable input size."""
    def __init__(self, path, size):
        self.size=size
        opts=ort.SessionOptions(); opts.intra_op_num_threads=2; opts.log_severity_level=3
        self.session=ort.InferenceSession(path,opts,providers=["CPUExecutionProvider"])
        self.input_name=self.session.get_inputs()[0].name
    def detect(self, frame):
        w,h=frame.size
        tiles=2 if max(w,h)/max(min(w,h),1)>=B.MIN_ASPECT else 1
        vertical=h>=w; long_side=h if vertical else w
        tl=min(max(B.round_half_up(long_side*B.TILE_SPAN),1),long_side)
        cands=[]
        for t in range(tiles):
            if tiles==1: rect=(0,0,w,h)
            elif vertical:
                top=0 if t==0 else h-tl; rect=(0,top,w,top+tl)
            else:
                left=0 if t==0 else w-tl; rect=(left,0,left+tl,h)
            tw,th=rect[2]-rect[0],rect[3]-rect[1]
            g=B.Geometry(tw,th,size=self.size)
            content=frame.crop(rect).resize((g.dw,g.dh),Image.BILINEAR)
            px=np.asarray(content,dtype=np.uint8)
            cv=np.full((self.size,self.size,3),B.PAD,dtype=np.uint8)
            cv[g.pad_y:g.pad_y+g.dh, g.pad_x:g.pad_x+g.dw]=px
            x=(cv.astype(np.float32)/255.).transpose(2,0,1)[None]
            out=self.session.run(None,{self.input_name:x})[0][0]
            self._collect(out,g,px,rect[0]/w,rect[1]/h,tw/w,th/h,cands)
        return self._finish(cands), tiles

def run(path,size,n,seed=2026):
    det=Det(path,size); imgs=masked=0; per={}; lat=[]
    for kind,screen in B.screens(n,seed):
        w,h=screen.size; fr=screen.resize((max(1,w//2),max(1,h//2)),Image.BILINEAR)
        t1=time.time(); dets,_=det.detect(fr); lat.append((time.time()-t1)*1000)
        imgs+=1; hit=False
        for cls,s,area,skin in dets:
            if B.decide_250(cls,s,area,skin)=="mask":
                hit=True; per[B.LABELS[cls]]=per.get(B.LABELS[cls],0)+1
        masked+=int(hit); del screen,fr
    lat.sort()
    return imgs,masked,sum(per.values()),per,lat[len(lat)//2],lat[int(len(lat)*.9)]

N=int(sys.argv[1]) if len(sys.argv)>1 else 300
print(f"{'model':<24} {'imgs':>5} {'img/mask':>9} {'rate':>6} {'masks':>6} {'med ms':>7} {'p90':>7}")
for lbl,p,sz in [("nudenet 320n FP32 (now)",A+"nudenet_320n.onnx",320),
                 ("nudenet 640m FP32",M+"nudenet_640m.onnx",640)]:
    i,m,mc,per,med,p90=run(p,sz,N)
    print(f"{lbl:<24} {i:>5} {m:>9} {m/i:>5.1%} {mc:>6} {med:>7.1f} {p90:>7.1f}")
    print("       ",dict(sorted(per.items(),key=lambda kv:-kv[1])[:6]))

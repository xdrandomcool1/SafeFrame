import os, shutil, numpy as np, onnxruntime as ort
from PIL import Image
os.environ["YOLO_VERBOSE"]="False"
from ultralytics import YOLO
M="D:/OTIO/SafeFrame/_tmp_models/"
def run(path,size,lbl,names):
    so=ort.SessionOptions(); so.log_severity_level=3; so.intra_op_num_threads=2
    s=ort.InferenceSession(path,so,providers=["CPUExecutionProvider"]); nm=s.get_inputs()[0].name
    im=Image.open(M+"bus.jpg").convert("RGB"); w,h=im.size
    sc=min(size/w,size/h); nw,nh=int(w*sc),int(h*sc)
    cv=Image.new("RGB",(size,size),(114,114,114)); cv.paste(im.resize((nw,nh),Image.BILINEAR),((size-nw)//2,(size-nh)//2))
    x=(np.asarray(cv,dtype=np.float32)/255.).transpose(2,0,1)[None]
    o=s.run(None,{nm:x})[0][0]
    n=o.shape[1]; best=o[4:,:].max(axis=0); ci=o[4:,:].argmax(axis=0)
    print(f"--- {lbl} @{size} {o.shape}")
    for i in np.argsort(-best)[:4]: print(f"    {names[ci[i]]:20s} {best[i]:.3f}")
for nmf,names in [("erax_n.pt","anus make_love nipple penis vagina".split()),
                  ("yolo11n_nsfw.pt","person breast vulva butt male penis anal vaginal blowjob handjob".split())]:
    m=YOLO(M+nmf)
    p=m.export(format="onnx", imgsz=640, simplify=True, opset=12, dynamic=False)
    o=M+nmf.replace(".pt","_640.onnx"); shutil.move(p,o)
    run(o,640,nmf.replace(".pt",""),names)

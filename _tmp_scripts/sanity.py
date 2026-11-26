import sys, numpy as np, onnxruntime as ort
from PIL import Image
M="D:/OTIO/SafeFrame/_tmp_models/"
NAMES={ "pakaho26s": ("ANUS_COVERED ANUS_EXPOSED ARMPITS_COVERED ARMPITS_EXPOSED BELLY_COVERED BELLY_EXPOSED BUTTOCKS_COVERED BUTTOCKS_EXPOSED FACE_FEMALE FACE_MALE FEET_COVERED FEET_EXPOSED FEMALE_BREAST_COVERED FEMALE_BREAST_EXPOSED FEMALE_GENITALIA_COVERED FEMALE_GENITALIA_EXPOSED HAND MALE_BREAST_EXPOSED MALE_GENITALIA_EXPOSED".split()),
         "erax": "anus make_love nipple penis vagina".split(),
         "felldude": "person breast vulva butt male penis anal vaginal blowjob handjob".split() }
def run(path, size, lbl):
    so=ort.SessionOptions(); so.log_severity_level=3; so.intra_op_num_threads=2
    s=ort.InferenceSession(path,so,providers=["CPUExecutionProvider"]); nm=s.get_inputs()[0].name
    im=Image.open(M+"bus.jpg").convert("RGB"); w,h=im.size
    sc=min(size/w,size/h); nw,nh=int(w*sc),int(h*sc)
    cv=Image.new("RGB",(size,size),(114,114,114)); cv.paste(im.resize((nw,nh),Image.BILINEAR),((size-nw)//2,(size-nh)//2))
    x=(np.asarray(cv,dtype=np.float32)/255.).transpose(2,0,1)[None]
    o=s.run(None,{nm:x})[0]
    names=NAMES[lbl]
    if o.ndim==3: o=o[0]
    print(f"--- {lbl} @{size} out{o.shape}")
    if o.shape[-1]==6:
        for r in o[:6]:
            ci=int(r[5]); print(f"    cls {ci} ({names[ci] if 0<=ci<len(names) else '?'}) score {r[4]:.3f}")
    else:
        n=o.shape[1]; best=o[4:,:].max(axis=0); ci=o[4:,:].argmax(axis=0)
        for i in np.argsort(-best)[:6]:
            print(f"    {names[ci[i]]:24s} {best[i]:.3f}")
run(M+"pakaho26s_320.onnx",320,"pakaho26s")
run(M+"pakaho26s_320.onnx",320,"pakaho26s")
run(M+"EraX_320.onnx",320,"erax")
run(M+"Felldude_320.onnx",320,"felldude")

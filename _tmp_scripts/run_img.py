import sys, numpy as np, onnxruntime as ort
from PIL import Image
M="D:/OTIO/SafeFrame/_tmp_models/"
names="ANUS_COVERED ANUS_EXPOSED ARMPITS_COVERED ARMPITS_EXPOSED BELLY_COVERED BELLY_EXPOSED BUTTOCKS_COVERED BUTTOCKS_EXPOSED FACE_FEMALE FACE_MALE FEET_COVERED FEET_EXPOSED FEMALE_BREAST_COVERED FEMALE_BREAST_EXPOSED FEMALE_GENITALIA_COVERED FEMALE_GENITALIA_EXPOSED HAND MALE_BREAST_EXPOSED MALE_GENITALIA_EXPOSED".split()
im=Image.open(M+"bus.jpg").convert("RGB")
w,h=im.size; s=min(640/w,640/h); nw,nh=int(w*s),int(h*s)
canvas=Image.new("RGB",(640,640),(114,114,114)); canvas.paste(im.resize((nw,nh),Image.BILINEAR),((640-nw)//2,(640-nh)//2))
x=(np.asarray(canvas,dtype=np.float32)/255.0).transpose(2,0,1)[None]
so=ort.SessionOptions(); so.log_severity_level=3
se=ort.InferenceSession(M+"yolo26s-nsfw_v3.onnx",so,providers=["CPUExecutionProvider"])
o=se.run(None,{se.get_inputs()[0].name:x})[0][0]
n=o.shape[1]; print("anchors",n)
best=o[4:,:].max(axis=0); ci=o[4:,:].argmax(axis=0)
idx=np.argsort(-best)[:12]
for i in idx:
    print(f"  {names[ci[i]]:24s} score {best[i]:.3f} box {o[0,i]:.0f},{o[1,i]:.0f},{o[2,i]:.0f},{o[3,i]:.0f}")

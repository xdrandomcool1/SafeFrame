import os
os.environ["YOLO_VERBOSE"]="False"
from ultralytics import YOLO
M="D:/OTIO/SafeFrame/_tmp_models/"
for f in ["erax_n.pt","yolo11n_nsfw.pt","yolo26s-nsfw_v3.pt"]:
    m=YOLO(M+f)
    r=m.predict(M+"bus.jpg", conf=0.01, imgsz=640, verbose=False)[0]
    print(f"--- {f}: {len(r.boxes)} boxes")
    for b in r.boxes[:5]:
        print(f"    {m.names[int(b.cls)]:22s} {float(b.conf):.3f}")

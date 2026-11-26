import os
os.environ["YOLO_VERBOSE"]="False"
from ultralytics import YOLO
M="D:/OTIO/SafeFrame/_tmp_models/"
m=YOLO(M+"yolo26s-nsfw_v3.pt")
for sz in (320,416):
    p=m.export(format="onnx", imgsz=sz, simplify=True, opset=12, dynamic=False, nms=False)
    print("RAW", sz, p, round(os.path.getsize(p)/1e6,2),"MB")

import os
os.environ["YOLO_VERBOSE"]="False"
from ultralytics import YOLO
M="D:/OTIO/SafeFrame/_tmp_models/"
m=YOLO(M+"yolo26s-nsfw_v3.pt")
print("task", m.task, "names", m.names)
p=m.export(format="onnx", imgsz=320, simplify=True, opset=12, dynamic=False)
print("exported", p, os.path.getsize(p)/1e6, "MB")

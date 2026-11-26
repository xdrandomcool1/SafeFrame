import os, inspect
os.environ["YOLO_VERBOSE"]="False"
from ultralytics import YOLO
M="D:/OTIO/SafeFrame/_tmp_models/"
m=YOLO(M+"yolo26s-nsfw_v3.pt")
print("end2end attr:", getattr(m.model,"end2end",None))
sig=inspect.signature(m.export)
print("export params:", [p for p in sig.parameters])

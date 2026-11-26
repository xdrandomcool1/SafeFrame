import os, shutil
os.environ["YOLO_VERBOSE"]="False"
from ultralytics import YOLO
import onnxruntime as ort
M="D:/OTIO/SafeFrame/_tmp_models/"
def shp(p):
    so=ort.SessionOptions(); so.log_severity_level=3
    s=ort.InferenceSession(p,so,providers=["CPUExecutionProvider"])
    return s.get_inputs()[0].shape,[o.shape for o in s.get_outputs()]
for kw in ({"nms":False},{"end2end":False},{"nms":False,"end2end":False}):
    try:
        m=YOLO(M+"yolo26s-nsfw_v3.pt")
        p=m.export(format="onnx", imgsz=320, simplify=True, opset=12, dynamic=False, **kw)
        o=M+"try.onnx"; shutil.move(p,o)
        print(kw, "->", shp(o), round(os.path.getsize(o)/1e6,2),"MB")
    except Exception as e: print(kw,"ERR",str(e)[:150])

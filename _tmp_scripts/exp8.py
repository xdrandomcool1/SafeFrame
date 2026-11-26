import os, shutil
os.environ["YOLO_VERBOSE"]="False"
from ultralytics import YOLO
M="D:/OTIO/SafeFrame/_tmp_models/"
m=YOLO(M+"yolo26s-nsfw_v3.pt")
p=m.export(format="onnx", imgsz=320, simplify=True, opset=12, dynamic=False)
shutil.move(p, M+"pakaho26s_320.onnx")
import onnxruntime as ort
so=ort.SessionOptions(); so.log_severity_level=3
s=ort.InferenceSession(M+"pakaho26s_320.onnx",so,providers=["CPUExecutionProvider"])
print("OK", s.get_inputs()[0].shape, [o.shape for o in s.get_outputs()], round(os.path.getsize(M+"pakaho26s_320.onnx")/1e6,2),"MB")

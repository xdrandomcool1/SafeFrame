import os
os.environ["YOLO_VERBOSE"]="False"
from ultralytics import YOLO
import onnxruntime as ort
M="D:/OTIO/SafeFrame/_tmp_models/"
def info(p):
    so=ort.SessionOptions(); so.log_severity_level=3
    s=ort.InferenceSession(p,so,providers=["CPUExecutionProvider"])
    return s.get_inputs()[0].shape, [o.shape for o in s.get_outputs()]

# Pakaho yolo26s, force raw head
m=YOLO(M+"yolo26s-nsfw_v3.pt")
p=m.export(format="onnx", imgsz=320, simplify=True, opset=12, dynamic=False, end2end=False)
os.replace(p, M+"p26s_320_raw.onnx"); print("p26s_320_raw", info(M+"p26s_320_raw.onnx"), round(os.path.getsize(M+"p26s_320_raw.onnx")/1e6,2),"MB")

for name in ["erax_n.pt","yolo11n_nsfw.pt"]:
    try:
        mm=YOLO(M+name)
        print(name,"names",mm.names)
        q=mm.export(format="onnx", imgsz=320, simplify=True, opset=12, dynamic=False, end2end=False)
        out=M+name.replace(".pt","_320.onnx"); os.replace(q,out)
        print("  ",out, info(out), round(os.path.getsize(out)/1e6,2),"MB")
    except Exception as e: print(name,"ERR",str(e)[:200])

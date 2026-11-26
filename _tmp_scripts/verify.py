import onnxruntime as ort, numpy as np
M="D:/OTIO/SafeFrame/_tmp_models/"
so=ort.SessionOptions(); so.log_severity_level=3
s=ort.InferenceSession(M+"yolo26s-nsfw_v3.onnx", so, providers=["CPUExecutionProvider"])
x=np.random.rand(1,3,640,640).astype(np.float32)
o=s.run(None,{s.get_inputs()[0].name:x})[0]
print("shape",o.shape)
print("bbox ch range", o[0,:4].min(), o[0,:4].max())
cl=o[0,4:,:]
print("class score range", cl.min(), cl.max(), "-> probabilities?" , bool(cl.min()>=0 and cl.max()<=1))
print("per-class max:", np.round(cl.max(axis=1),3))

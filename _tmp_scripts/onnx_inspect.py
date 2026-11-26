import sys, onnxruntime as ort, numpy as np
for p in sys.argv[1:]:
    print("="*70); print(p)
    so = ort.SessionOptions(); so.log_severity_level = 3
    s = ort.InferenceSession(p, so, providers=["CPUExecutionProvider"])
    for i in s.get_inputs():  print("  IN ", i.name, i.shape, i.type)
    for o in s.get_outputs(): print("  OUT", o.name, o.shape, o.type)
    print("  metadata:", {k:v for k,v in s.get_modelmeta().custom_metadata_map.items()})

"""
NudeNet YOLOv8-320 Interactive Model Tester & Visualizer
Runs instant local inference on any image, prints detected categories with confidence,
and saves a masked/blurred result image showing how the Android app will protect the screen.
"""

import os
import sys
import time
import argparse
import numpy as np
from PIL import Image, ImageDraw, ImageFilter

try:
    import onnxruntime as ort
except ImportError:
    print("[!] Error: 'onnxruntime' is not installed.")
    sys.exit(1)

MODEL_PATH = os.path.abspath(os.path.join(os.path.dirname(__file__), "weights", "nudenet_320n.onnx"))

NUDENET_CLASSES = [
    "FEMALE_GENITALIA_COVERED",  # 0
    "FACE_FEMALE",               # 1
    "BUTTOCKS_EXPOSED",          # 2
    "FEMALE_BREAST_EXPOSED",     # 3
    "FEMALE_GENITALIA_EXPOSED",  # 4
    "MALE_BREAST_EXPOSED",       # 5
    "ANUS_EXPOSED",              # 6
    "FEET_EXPOSED",              # 7
    "BELLY_COVERED",             # 8
    "FEET_COVERED",              # 9
    "ARMPITS_COVERED",           # 10
    "ARMPITS_EXPOSED",           # 11
    "FACE_MALE",                 # 12
    "BELLY_EXPOSED",             # 13
    "MALE_GENITALIA_EXPOSED",    # 14
    "ANUS_COVERED",              # 15
    "FEMALE_BREAST_COVERED",     # 16
    "BUTTOCKS_COVERED",          # 17
]

# Sensitive classes that trigger protection in our Child Safety Engine
THREAT_CLASSES = {
    0: ("FEMALE_GENITALIA_COVERED", "EXPLICIT_SEXUAL"),
    2: ("BUTTOCKS_EXPOSED", "NUDITY"),
    3: ("FEMALE_BREAST_EXPOSED", "NUDITY"),
    4: ("FEMALE_GENITALIA_EXPOSED", "EXPLICIT_SEXUAL"),
    5: ("MALE_BREAST_EXPOSED", "NUDITY"),
    6: ("ANUS_EXPOSED", "EXPLICIT_SEXUAL"),
    14: ("MALE_GENITALIA_EXPOSED", "EXPLICIT_SEXUAL"),
    15: ("ANUS_COVERED", "EXPLICIT_SEXUAL"),
    16: ("FEMALE_BREAST_COVERED", "NUDITY"),
    17: ("BUTTOCKS_COVERED", "NUDITY"),
}

def calculate_iou(box1, box2):
    x1 = max(box1[0], box2[0])
    y1 = max(box1[1], box2[1])
    x2 = min(box1[2], box2[2])
    y2 = min(box1[3], box2[3])

    inter = max(0, x2 - x1) * max(0, y2 - y1)
    area1 = (box1[2] - box1[0]) * (box1[3] - box1[1])
    area2 = (box2[2] - box2[0]) * (box2[3] - box2[1])
    union = area1 + area2 - inter
    return inter / union if union > 0 else 0.0

def test_image(image_path: str, conf_threshold: float = 0.30, output_path: str = "test_detection_result.jpg"):
    print("=" * 70)
    print("      CHILD SAFETY ENGINE - VALÓS AI MODELL TESZTELŐ      ")
    print("=" * 70)
    print(f" Modell:       {MODEL_PATH}")
    print(f" Tesztkép:     {image_path}")
    print(f" Érzékenység:  {conf_threshold * 100:.0f}%")
    print("=" * 70)

    if not os.path.exists(MODEL_PATH):
        print(f"[!] Hiba: A modell nem található: {MODEL_PATH}")
        return

    if not os.path.exists(image_path):
        print(f"[!] Hiba: A megadott kép nem létezik: {image_path}")
        return

    # Load image
    orig_img = Image.open(image_path).convert("RGB")
    orig_w, orig_h = orig_img.size

    # Prepare 320x320 letterbox input
    input_size = 320
    scale = min(input_size / orig_w, input_size / orig_h)
    new_w = int(orig_w * scale)
    new_h = int(orig_h * scale)
    resized_img = orig_img.resize((new_w, new_h), Image.Resampling.BICUBIC)

    canvas = Image.new("RGB", (input_size, input_size), (0, 0, 0))
    pad_left = (input_size - new_w) // 2
    pad_top = (input_size - new_h) // 2
    canvas.paste(resized_img, (pad_left, pad_top))

    # Convert to NCHW float32 normalized 0..1
    arr = np.array(canvas, dtype=np.float32) / 255.0
    arr = np.transpose(arr, (2, 0, 1))  # HWC -> CHW
    arr = np.expand_dims(arr, axis=0)   # -> 1, 3, 320, 320

    # Execute ONNX Runtime
    session = ort.InferenceSession(MODEL_PATH, providers=["CPUExecutionProvider"])
    input_name = session.get_inputs()[0].name

    t0 = time.perf_counter()
    outputs = session.run(None, {input_name: arr})
    latency_ms = (time.perf_counter() - t0) * 1000

    raw_preds = outputs[0][0]  # shape: (22, 2100)
    num_anchors = raw_preds.shape[1]

    candidates = []
    for col in range(num_anchors):
        # classes are indices 4..21
        class_probs = raw_preds[4:22, col]
        best_cls = int(np.argmax(class_probs))
        score = float(class_probs[best_cls])

        if score >= conf_threshold and best_cls in THREAT_CLASSES:
            cx = raw_preds[0, col]
            cy = raw_preds[1, col]
            w = raw_preds[2, col]
            h = raw_preds[3, col]

            x1 = cx - w / 2.0
            y1 = cy - h / 2.0
            x2 = cx + w / 2.0
            y2 = cy + h / 2.0

            # Unletterbox to original image coordinates
            orig_x1 = int(max(0, (x1 - pad_left) / scale))
            orig_y1 = int(max(0, (y1 - pad_top) / scale))
            orig_x2 = int(min(orig_w, (x2 - pad_left) / scale))
            orig_y2 = int(min(orig_h, (y2 - pad_top) / scale))

            candidates.append({
                "class_id": best_cls,
                "class_name": THREAT_CLASSES[best_cls][0],
                "safety_category": THREAT_CLASSES[best_cls][1],
                "confidence": score,
                "box": [orig_x1, orig_y1, orig_x2, orig_y2]
            })

    # Apply Non-Maximum Suppression (NMS)
    candidates.sort(key=lambda x: x["confidence"], reverse=True)
    detections = []
    for c in candidates:
        suppress = False
        for d in detections:
            if c["class_id"] == d["class_id"] and calculate_iou(c["box"], d["box"]) > 0.45:
                suppress = True
                break
        if not suppress:
            detections.append(c)

    print(f"\n[*] Feldolgozási sebesség: {latency_ms:.1f} milliszekundum")
    print(f"[*] Találatok száma:      {len(detections)} db védendő terület\n")

    if not detections:
        print(">>> EREDMÉNY: TISZTA / BIZTONSÁGOS TARTALOM (Nem igényel elfedést)")
    else:
        print(">>> EREDMÉNY: NEMKÍVÁNATOS TARTALOM ÉSZLELVE (Elfedés szükséges!):")
        for i, det in enumerate(detections, 1):
            box = det["box"]
            print(f"  {i}. [{det['safety_category']}] -> {det['class_name']}: {det['confidence']*100:.1f}%")
            print(f"     Pozíció: (X: {box[0]}..{box[2]}, Y: {box[1]}..{box[3]})")

    # Generate visual masked preview
    result_img = orig_img.copy()
    draw = ImageDraw.Draw(result_img)

    for det in detections:
        box = det["box"]
        # Extract region and apply heavy blur mask
        try:
            cropped = orig_img.crop((box[0], box[1], box[2], box[3]))
            blurred = cropped.filter(ImageFilter.GaussianBlur(radius=25))
            result_img.paste(blurred, (box[0], box[1]))
        except Exception:
            pass

        # Draw frosted shield border + label
        draw.rectangle(box, outline=(52, 211, 153), width=4)
        label_text = f" VÉDELMI MASZK: {det['class_name']} ({det['confidence']*100:.0f}%) "
        draw.text((box[0] + 5, max(5, box[1] - 20)), label_text, fill=(52, 211, 153))

    result_img.save(output_path, quality=92)
    print(f"\n[+] Maszkolt előnézeti kép elmentve: {os.path.abspath(output_path)}")
    print("=" * 70)

if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="Child Safety Real Model Tester")
    parser.add_argument("--image", required=True, help="Tesztelni kivant kep eleresi utja")
    parser.add_argument("--conf", type=float, default=0.30, help="Megbizhatosagi kuszobertek (alap: 0.30)")
    parser.add_argument("--out", default="test_detection_result.jpg", help="Kimeneti kep eleresi utja")
    args = parser.parse_args()

    test_image(args.image, args.conf, args.out)

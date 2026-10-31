"""
Visual Inspection & Test Script for Safety Model
Takes an image, runs inference, prints detections, and saves a masked output image.
"""

import sys
import os
from PIL import Image, ImageDraw, ImageFont
from ultralytics import YOLO

CATEGORIES = [
    "explicit_sexual",
    "nudity",
    "gore",
    "violence",
    "self_harm",
    "drugs",
    "weapons",
    "gambling",
    "dangerous_activities",
    "safe"
]

def test_inference(image_path="test_sample.jpg", weights_path="runs/detect/runs/safety_train/yolov8n/weights/best.pt"):
    # If no test image is provided, create a dummy one
    if not os.path.exists(image_path):
        print(f"[*] Creating demo test image: {image_path}...")
        img = Image.new("RGB", (640, 640), color=(220, 220, 230))
        draw = ImageDraw.Draw(img)
        # Mock problematic area (e.g. red rectangle simulating blood/gore)
        draw.rectangle([150, 180, 420, 450], fill=(190, 30, 30), outline=(255, 0, 0))
        # Mock phone text
        for y in range(40, 140, 25):
            draw.line([50, y, 550, y], fill=(120, 120, 130), width=4)
        img.save(image_path)

    print(f"[*] Loading fine-tuned safety model: {weights_path}...")
    model = YOLO(weights_path)
    
    print(f"[*] Running inference on: {image_path} (imgsz=320)...")
    results = model.predict(source=image_path, imgsz=320, conf=0.15)
    
    img = Image.open(image_path).convert("RGB")
    draw = ImageDraw.Draw(img)
    
    detections_found = 0
    for r in results:
        boxes = r.boxes
        for box in boxes:
            cls_id = int(box.cls[0].item())
            conf = float(box.conf[0].item())
            cat_name = CATEGORIES[cls_id] if cls_id < len(CATEGORIES) else f"class_{cls_id}"
            xyxy = box.xyxy[0].tolist()
            
            print(f" -> DETECTED: [{cat_name}] with confidence: {conf:.2f} at {xyxy}")
            detections_found += 1
            
            # Draw privacy shield / mask box
            draw.rectangle(xyxy, outline=(230, 40, 40), width=4)
            draw.rectangle([xyxy[0], xyxy[1] - 25, xyxy[0] + 160, xyxy[1]], fill=(20, 20, 25))
            draw.text((xyxy[0] + 5, xyxy[1] - 22), f"SHIELD: {cat_name[:12]} ({conf:.2f})", fill=(255, 255, 255))
            
    output_path = "test_output_masked.jpg"
    img.save(output_path)
    print(f"[+] Result image saved with simulated masking: {output_path} (Detections: {detections_found})")

if __name__ == "__main__":
    img_arg = sys.argv[1] if len(sys.argv) > 1 else "test_sample.jpg"
    test_inference(image_path=img_arg)

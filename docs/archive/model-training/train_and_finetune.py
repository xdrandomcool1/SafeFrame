"""
Fine-tuning and Export Pipeline for Child Safety Detector (YOLOv8n -> LiteRT INT8)
=================================================================================
This script demonstrates the end-to-end fine-tuning workflow:
1. Setup dataset structure & data.yaml
2. Fine-tune pre-trained YOLOv8n weights on safety categories
3. Export to INT8 TFLite format for zero-drain mobile deployment
4. Copy the optimized model into app/src/main/assets/models/
"""

import os
import shutil
import torch
from ultralytics import YOLO

# Safety categories definition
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

DATASET_CONFIG = """# Dataset configuration for Child Safety Engine
path: ./dataset
train: images/train
val: images/val

names:
  0: explicit_sexual
  1: nudity
  2: gore
  3: violence
  4: self_harm
  5: drugs
  6: weapons
  7: gambling
  8: dangerous_activities
  9: safe
"""

def prepare_dataset_structure():
    """Creates the standard YOLO dataset folder structure."""
    os.makedirs("dataset/images/train", exist_ok=True)
    os.makedirs("dataset/images/val", exist_ok=True)
    os.makedirs("dataset/labels/train", exist_ok=True)
    os.makedirs("dataset/labels/val", exist_ok=True)

    with open("dataset/data.yaml", "w", encoding="utf-8") as f:
        f.write(DATASET_CONFIG)
    print("[+] Dataset directory structure and data.yaml prepared at ./dataset")

def run_finetuning(epochs=30, imgsz=320, batch=16, data_yaml=None):
    """Fine-tunes the YOLOv8n base model on custom safety data."""
    if data_yaml is None:
        custom_yaml = r"C:\Users\3arne\Desktop\OTIO\SafeFrame\tanitasi anyagok\data.yaml"
        data_yaml = custom_yaml if os.path.exists(custom_yaml) else "dataset/data.yaml"

    print(f"[*] Starting fine-tuning from yolov8n.pt (Data: {data_yaml}, Input: {imgsz}x{imgsz}, Epochs: {epochs})...")
    
    # Load pre-trained nano weights (already cached locally)
    model = YOLO("yolov8n.pt")
    
    # Train model
    results = model.train(
        data=data_yaml,
        epochs=epochs,
        imgsz=imgsz,
        batch=batch,
        device=0 if torch.cuda.is_available() else "cpu",
        plots=True,
        save=True
    )
    
    best_weights = "runs/detect/train/weights/best.pt"
    print(f"[+] Fine-tuning completed! Best weights saved to: {best_weights}")
    return best_weights

def deploy_to_android(tflite_path):
    """Copies exported INT8 model to Android assets directory."""
    target_dir = "app/src/main/assets/models"
    os.makedirs(target_dir, exist_ok=True)
    target_file = os.path.join(target_dir, "precise_spatial_detector_int8.tflite")
    shutil.copyfile(tflite_path, target_file)
    print(f"[+] Successfully deployed fine-tuned model to Android: {target_file}")

if __name__ == "__main__":
    prepare_dataset_structure()
    print("\nNext step: Populate dataset/images and dataset/labels with your annotated data, then run training!")

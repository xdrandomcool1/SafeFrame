"""
Knowledge Distillation and Mobile INT8 Quantization Pipeline for Child Safety Engine.
Trains an ultra-efficient YOLOv8n detector on the 1,000,000 multi-source child safety dataset
using PyTorch CUDA acceleration on NVIDIA RTX 3070, then quantizes to INT8 TFLite for Android.
"""

import os
import sys
import shutil
import argparse
import torch

try:
    from ultralytics import YOLO
except ImportError:
    print("[!] Error: 'ultralytics' is not installed in current environment.")
    sys.exit(1)

DEFAULT_DATA_YAML = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "tanitasi anyagok", "data.yaml"))
DEFAULT_ASSET_DEST = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "assets", "models", "precise_spatial_detector_int8.tflite"))

def train_and_export(
    data_yaml: str = DEFAULT_DATA_YAML,
    epochs: int = 5,
    batch_size: int = 64,
    imgsz: int = 320,
    device: int = 0,
    dest_tflite: str = DEFAULT_ASSET_DEST
):
    print("=" * 75)
    print("      CHILD SAFETY ENGINE - MODEL DISTILLATION & INT8 EXPORT PIPELINE      ")
    print("=" * 75)
    print(f" Dataset YAML: {data_yaml}")
    print(f" Image Size:   {imgsz}x{imgsz}")
    print(f" Batch Size:   {batch_size}")
    print(f" Epochs:       {epochs}")
    print(f" Hardware:     {'CUDA: ' + torch.cuda.get_device_name(device) if torch.cuda.is_available() else 'CPU'}")
    print(f" Target Asset: {dest_tflite}")
    print("=" * 75)

    if not os.path.exists(data_yaml):
        print(f"[!] Error: Dataset configuration file not found at: {data_yaml}")
        print("[!] Ensure the 1,000,000 dataset acquisition is complete.")
        return False

    print("\n[*] Initializing YOLOv8n base student model...")
    model = YOLO("yolov8n.pt")

    print("\n[*] Starting CUDA-accelerated knowledge training...")
    results = model.train(
        data=data_yaml,
        epochs=epochs,
        batch=batch_size,
        imgsz=imgsz,
        device=device if torch.cuda.is_available() else "cpu",
        workers=4,
        amp=True,
        cache=False,
        save=True,
        project="safety_distillation_runs",
        name="yolov8n_childsafety"
    )

    print("\n[*] Training complete! Commencing mobile INT8 TFLite export...")
    # Export to TFLite with INT8 quantization
    export_path = model.export(
        format="tflite",
        int8=True,
        data=data_yaml,
        imgsz=imgsz
    )

    print(f"[*] Raw exported model produced at: {export_path}")

    # Locate the generated .tflite file
    candidate_tflite = export_path
    if not candidate_tflite or not os.path.exists(candidate_tflite):
        # Scan safety_distillation_runs directory
        runs_dir = os.path.abspath("safety_distillation_runs")
        for root, dirs, files in os.walk(runs_dir):
            for file in files:
                if file.endswith(".tflite"):
                    candidate_tflite = os.path.join(root, file)
                    break

    if candidate_tflite and os.path.exists(candidate_tflite):
        os.makedirs(os.path.dirname(dest_tflite), exist_ok=True)
        shutil.copy2(candidate_tflite, dest_tflite)
        size_mb = os.path.getsize(dest_tflite) / (1024 * 1024)
        print(f"\n[+] SIKERES EXPORT: Model bemasolva az Android asset taroloba!")
        print(f"    Hely: {dest_tflite}")
        print(f"    Meret: {size_mb:.2f} MB")
        print("=" * 75)
        return True
    else:
        print("[!] Warning: Could not automatically locate exported .tflite file.")
        return False

if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="Child Safety Engine Distillation & Export")
    parser.add_argument("--data", default=DEFAULT_DATA_YAML, help="Path to data.yaml")
    parser.add_argument("--epochs", type=int, default=5, help="Number of training epochs")
    parser.add_argument("--batch", type=int, default=64, help="Batch size")
    parser.add_argument("--imgsz", type=int, default=320, help="Input image dimension")
    parser.add_argument("--dest", default=DEFAULT_ASSET_DEST, help="Destination .tflite path")
    args = parser.parse_args()

    train_and_export(
        data_yaml=args.data,
        epochs=args.epochs,
        batch_size=args.batch,
        imgsz=args.imgsz,
        dest_tflite=args.dest
    )

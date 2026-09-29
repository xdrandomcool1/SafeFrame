"""
Automated Safety Dataset Downloader & Merger
Downloads open datasets from Hugging Face / Roboflow and prepares a unified YOLO training set.
"""

import os
import urllib.request
import zipfile
import shutil

DATASET_ROOT = r"C:\Users\3arne\Desktop\OTIO\tanitasi anyagok"

def setup_directories():
    for split in ["train", "val"]:
        os.makedirs(os.path.join(DATASET_ROOT, "images", split), exist_ok=True)
        os.makedirs(os.path.join(DATASET_ROOT, "labels", split), exist_ok=True)
    print(f"[+] Dataset directories verified at {DATASET_ROOT}")

def download_coco_negative_backgrounds(max_images=1000):
    """
    Downloads diverse real-world images from COCO to serve as negative/benign background
    samples with EMPTY label files. This is CRITICAL to suppress False Positives.
    """
    print(f"\n[1/3] Downloading benign background images (COCO dataset, limit: {max_images})...")
    coco_url = "http://images.cocodataset.org/zips/val2017.zip"
    zip_dest = "coco_val2017.zip"
    
    if not os.path.exists(zip_dest):
        print("  Downloading COCO val2017 archive (approx 1 GB)...")
        urllib.request.urlretrieve(coco_url, zip_dest)
        
    print("  Extracting negative background samples...")
    with zipfile.ZipFile(zip_dest, "r") as z:
        img_names = [n for n in z.namelist() if n.endswith(".jpg")][:max_images]
        for idx, name in enumerate(img_names):
            split = "val" if (idx % 5 == 0) else "train"
            filename = os.path.basename(name)
            
            # Extract image
            target_img = os.path.join(DATASET_ROOT, "images", split, f"neg_{filename}")
            with z.open(name) as src, open(target_img, "wb") as dst:
                dst.write(src.read())
                
            # Create EMPTY label file (meaning 0 detections on benign images)
            target_txt = os.path.join(DATASET_ROOT, "labels", split, f"neg_{os.path.splitext(filename)[0]}.txt")
            with open(target_txt, "w") as f:
                pass # Empty file teaches the AI that this content is SAFE
                
    print(f"[+] Added {max_images} negative background images to eliminate false positives.")

def print_dataset_instructions():
    print("""
================================================================================
CHILD SAFETY DATASET ACQUISITION INSTRUCTIONS:
================================================================================
For the positive threat categories, you can pull pre-annotated YOLO datasets:

1. WEAPONS & KNIVES:
   - HuggingFace: https://huggingface.co/datasets/Subh775/WeaponDetection
   - Roboflow Universe: Search "weapon-detection-yolov8" (Export as YOLOv8 ZIP)

2. NUDITY & EXPLICIT CONTENT:
   - NudeNet v2 / v3 dataset:
     https://github.com/notAI-tech/NudeNet (Images & Bounding Box annotations)
   - HuggingFace: https://huggingface.co/datasets (search: 'nsfw object detection')

3. GORE & VIOLENCE:
   - UCF-Crime violence subset:
     https://www.crcv.ucf.edu/research/projects-completed-ucf/crime-project/
   - Kaggle: Search "violence detection yolo"

HOW TO MERGE DOWNLOADED ZIP FILES:
Unzip downloaded datasets into a temporary folder, and copy:
  - images/*.jpg -> dataset/images/train/ (and /val/)
  - labels/*.txt -> dataset/labels/train/ (and /val/)

Make sure class IDs in .txt correspond to your dataset/data.yaml indices:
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
================================================================================
""")

if __name__ == "__main__":
    setup_directories()
    print_dataset_instructions()

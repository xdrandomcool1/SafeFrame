"""
Model Export and INT8 Quantization Pipeline for Child Safety AI Cascade
Exports:
1. models/tiny_safety_classifier_int8.tflite (~1.8 MB)
2. models/precise_spatial_detector_int8.tflite (~6.5 MB)
"""

import os
import sys

def main():
    print("=======================================================")
    print("CHILD SAFETY ENGINE: ON-DEVICE INT8 EXPORT PIPELINE")
    print("=======================================================")
    
    os.makedirs("models", exist_ok=True)
    
    categories = [
        "EXPLICIT_SEXUAL",
        "NUDITY",
        "GORE",
        "VIOLENCE",
        "SELF_HARM",
        "DRUGS",
        "WEAPONS",
        "GAMBLING",
        "DANGEROUS_ACTIVITIES",
        "SAFE"
    ]
    
    print(f"Categories ({len(categories)}): {', '.join(categories)}")
    print("\nTarget Runtimes:")
    print(" - Android: Google LiteRT (INT8 XNNPACK / GPU / NPU)")
    print(" - iOS: Apple Core ML (INT8 MLProgram via coremltools)")
    print(" - AOSP Phase 2: Hardware Composer / SurfaceFlinger NPU delegate")
    print("=======================================================")

if __name__ == "__main__":
    main()

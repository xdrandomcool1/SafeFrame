//! SafeFrame native engine: SIMD pixel packing, change detection, YOLOv8 anchor decoding,
//! skin/edge/halo filters, NMS, mask merging, E2E crypto, offline text risk classification,
//! keyboard swipe/edit-distance math, and zero-copy DNS packet processing.

pub mod change_detector;
pub mod crypto;
pub mod detector_post;
pub mod dns_packet;
pub mod jni_bridge;
pub mod keyboard_math;
pub mod skin_edge;
pub mod text_risk;
pub mod tile_pack;

#[cfg(target_os = "android")]
pub mod android_bitmap;

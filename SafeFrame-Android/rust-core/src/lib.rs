//! SafeFrame native engine: SIMD pixel packing, change detection, YOLOv8 anchor decoding,
//! skin/edge/halo filters, NMS, mask merging, E2E crypto, offline text risk classification,
//! keyboard swipe/edit-distance math, and zero-copy DNS packet processing.
//!
//! Crate-wide clippy allowances (3.6.0, when `clippy -D warnings` entered CI): the kernels keep
//! explicit index loops and counters because they mirror the Kotlin reference line by line (the
//! parity tests compare both), and several kernels take flat scalar arguments because they are
//! called through JNI with primitives. Everything else is linted.
#![allow(clippy::needless_range_loop, clippy::too_many_arguments, clippy::explicit_counter_loop)]

pub mod benign_context;
pub mod change_detector;
pub mod crypto;
pub mod detector_post;
pub mod dns_packet;
pub mod indirect_wording;
pub mod jni_bridge;
pub mod keyboard_math;
pub mod skin_edge;
pub mod text_risk;
pub mod tile_pack;
pub mod typo_repair;

#[cfg(target_os = "android")]
pub mod android_bitmap;

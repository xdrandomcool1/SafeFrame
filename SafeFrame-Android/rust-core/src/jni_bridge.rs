//! Zero-allocation JNI bridge for `com.childsafety.engine.nativebridge.SafeFrameNative`.
//!
//! All methods validate inputs defensively and never panic across the FFI boundary.

use crate::change_detector::{
    ChangeResult, NativeChangeDetector,
};
use crate::crypto;
use crate::detector_post::{
    collect_lane, greedy_nms, lane_pixels, mask_merge_group_indices, union_coverage, CollectedLane,
    NUM_ANCHORS, NUM_CHANNELS,
};
use crate::dns_packet;
use crate::keyboard_math::{self, SAMPLES};
use crate::skin_edge;
use crate::text_risk;
use crate::tile_pack;

#[cfg(target_os = "android")]
use crate::android_bitmap::LockedBitmap;
#[cfg(target_os = "android")]
use crate::change_detector::{black_share_rgba, ring_signature_rgba};

use jni::objects::{
    JByteArray, JByteBuffer, JClass, JFloatArray, JIntArray, JLongArray, JObject, JString,
    ReleaseMode,
};
use jni::sys::{jboolean, jbyteArray, jdouble, jfloat, jint, jintArray, jlong, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;

#[inline]
fn to_jbool(v: bool) -> jboolean {
    if v { JNI_TRUE } else { JNI_FALSE }
}

/// Helper: obtains a mutable `&mut [f32]` from a direct `java.nio.FloatBuffer`.
unsafe fn direct_f32_mut<'a>(env: &JNIEnv, buf: &JObject, min_len: usize) -> Option<&'a mut [f32]> {
    if buf.is_null() {
        return None;
    }
    let jbb = JByteBuffer::from_raw(buf.as_raw());
    let ptr = env.get_direct_buffer_address(&jbb).ok()?;
    let cap = env.get_direct_buffer_capacity(&jbb).ok()?;
    if ptr.is_null() || cap < min_len || (ptr as usize) % std::mem::align_of::<f32>() != 0 {
        return None;
    }
    Some(std::slice::from_raw_parts_mut(ptr as *mut f32, cap))
}

/// Helper: obtains a read-only `&[f32]` from a direct `java.nio.FloatBuffer`.
unsafe fn direct_f32_ref<'a>(env: &JNIEnv, buf: &JObject, min_len: usize) -> Option<&'a [f32]> {
    if buf.is_null() {
        return None;
    }
    let jbb = JByteBuffer::from_raw(buf.as_raw());
    let ptr = env.get_direct_buffer_address(&jbb).ok()?;
    let cap = env.get_direct_buffer_capacity(&jbb).ok()?;
    if ptr.is_null() || cap < min_len || (ptr as usize) % std::mem::align_of::<f32>() != 0 {
        return None;
    }
    Some(std::slice::from_raw_parts(ptr as *const f32, cap))
}

#[no_mangle]
pub extern "system" fn Java_com_childsafety_engine_nativebridge_SafeFrameNative_nativeVersion(
    _env: JNIEnv,
    _cls: JClass,
) -> jint {
    1
}

// ---------------------------------------------------------------------------
// Capture & Tensor Packing
// ---------------------------------------------------------------------------

#[no_mangle]
pub extern "system" fn Java_com_childsafety_engine_nativebridge_SafeFrameNative_nativeUnpackRgbaToBitmap(
    env: JNIEnv,
    _cls: JClass,
    src_plane: JByteBuffer,
    src_stride: jint,
    pixel_stride: jint,
    width: jint,
    height: jint,
    dst_bitmap: JObject,
) -> jboolean {
    #[cfg(target_os = "android")]
    {
        if src_plane.is_null() || dst_bitmap.is_null() || width <= 0 || height <= 0 || src_stride <= 0 || pixel_stride <= 0 {
            return JNI_FALSE;
        }
        let ptr = match env.get_direct_buffer_address(&src_plane) {
            Ok(p) if !p.is_null() => p,
            _ => return JNI_FALSE,
        };
        let cap = match env.get_direct_buffer_capacity(&src_plane) {
            Ok(c) => c,
            Err(_) => return JNI_FALSE,
        };
        let src = unsafe { std::slice::from_raw_parts(ptr, cap) };
        let mut locked = match unsafe { LockedBitmap::lock(env.get_raw(), dst_bitmap.as_raw()) } {
            Some(b) => b,
            None => return JNI_FALSE,
        };
        if locked.info.width as i32 != width || locked.info.height as i32 != height {
            return JNI_FALSE;
        }
        let dst_stride = locked.info.stride as usize;
        let ok = tile_pack::unpack_rgba_strided(
            src,
            src_stride as usize,
            pixel_stride as usize,
            width as usize,
            height as usize,
            locked.as_mut_slice(),
            dst_stride,
        );
        return to_jbool(ok);
    }

    #[cfg(not(target_os = "android"))]
    {
        let _ = (env, src_plane, src_stride, pixel_stride, width, height, dst_bitmap);
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_com_childsafety_engine_nativebridge_SafeFrameNative_nativeFillPadding(
    env: JNIEnv,
    _cls: JClass,
    input_float_buf: JObject,
    size: jint,
) -> jboolean {
    if size <= 0 {
        return JNI_FALSE;
    }
    let s = size as usize;
    let total = match s.checked_mul(s).and_then(|p| p.checked_mul(3)) {
        Some(t) => t,
        None => return JNI_FALSE,
    };
    let slice = match unsafe { direct_f32_mut(&env, &input_float_buf, total) } {
        Some(sl) => sl,
        None => return JNI_FALSE,
    };
    tile_pack::fill_padding(slice, s);
    JNI_TRUE
}

#[no_mangle]
pub extern "system" fn Java_com_childsafety_engine_nativebridge_SafeFrameNative_nativePackArgbToChw(
    mut env: JNIEnv,
    _cls: JClass,
    pixels: JIntArray,
    dw: jint,
    dh: jint,
    pad_x: jint,
    pad_y: jint,
    size: jint,
    input_float_buf: JObject,
) -> jboolean {
    if dw <= 0 || dh <= 0 || pad_x < 0 || pad_y < 0 || size <= 0 || pixels.is_null() {
        return JNI_FALSE;
    }
    let s = size as usize;
    let total = match s.checked_mul(s).and_then(|p| p.checked_mul(3)) {
        Some(t) => t,
        None => return JNI_FALSE,
    };
    let out = match unsafe { direct_f32_mut(&env, &input_float_buf, total) } {
        Some(sl) => sl,
        None => return JNI_FALSE,
    };
    let ok = {
        let elems = match unsafe { env.get_array_elements_critical(&pixels, ReleaseMode::NoCopyBack) } {
            Ok(e) => e,
            Err(_) => return JNI_FALSE,
        };
        let px_u32 = unsafe { std::slice::from_raw_parts(elems.as_ptr() as *const u32, elems.len()) };
        tile_pack::pack_argb_to_chw(
            px_u32,
            dw as usize,
            dh as usize,
            pad_x as usize,
            pad_y as usize,
            s,
            out,
        )
    };
    to_jbool(ok)
}

#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_com_childsafety_engine_nativebridge_SafeFrameNative_nativePackBitmapTile(
    env: JNIEnv,
    _cls: JClass,
    lane_index: jint,
    src_bitmap: JObject,
    rx0: jint,
    ry0: jint,
    rw: jint,
    rh: jint,
    dw: jint,
    dh: jint,
    pad_x: jint,
    pad_y: jint,
    size: jint,
    input_float_buf: JObject,
) -> jboolean {
    #[cfg(target_os = "android")]
    {
        if lane_index < 0 || rx0 < 0 || ry0 < 0 || rw <= 0 || rh <= 0 || dw <= 0 || dh <= 0 || pad_x < 0 || pad_y < 0 || size <= 0 {
            return JNI_FALSE;
        }
        let s = size as usize;
        let total = match s.checked_mul(s).and_then(|p| p.checked_mul(3)) {
            Some(t) => t,
            None => return JNI_FALSE,
        };
        let out_chw = match unsafe { direct_f32_mut(&env, &input_float_buf, total) } {
            Some(sl) => sl,
            None => return JNI_FALSE,
        };
        let locked = match unsafe { LockedBitmap::lock(env.get_raw(), src_bitmap.as_raw()) } {
            Some(b) => b,
            None => return JNI_FALSE,
        };
        let lane_mtx = match lane_pixels(lane_index as usize) {
            Some(m) => m,
            None => return JNI_FALSE,
        };
        let mut lane_buf = match lane_mtx.lock() {
            Ok(g) => g,
            Err(_) => return JNI_FALSE,
        };
        let need_px = (dw as usize).saturating_mul(dh as usize);
        if lane_buf.len() < need_px {
            lane_buf.resize(need_px, 0);
        }
        let ok = tile_pack::pack_rgba_crop_to_chw(
            locked.as_slice(),
            locked.info.width as usize,
            locked.info.height as usize,
            locked.info.stride as usize,
            rx0 as usize,
            ry0 as usize,
            rw as usize,
            rh as usize,
            dw as usize,
            dh as usize,
            pad_x as usize,
            pad_y as usize,
            s,
            out_chw,
            &mut lane_buf,
        );
        return to_jbool(ok);
    }

    #[cfg(not(target_os = "android"))]
    {
        let _ = (env, lane_index, src_bitmap, rx0, ry0, rw, rh, dw, dh, pad_x, pad_y, size, input_float_buf);
        JNI_FALSE
    }
}

// ---------------------------------------------------------------------------
// YOLOv8 Collect Lane + Skin / Edge / NMS / MaskMerge / UnionCoverage
// ---------------------------------------------------------------------------

#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_com_childsafety_engine_nativebridge_SafeFrameNative_nativeCollectLane(
    mut env: JNIEnv,
    _cls: JClass,
    lane_index: jint,
    output_float_buf: JObject,
    pixels_or_null: JIntArray,
    dw: jint,
    dh: jint,
    pad_x: jint,
    pad_y: jint,
    off_x: jfloat,
    off_y: jfloat,
    span_x: jfloat,
    span_y: jfloat,
    region_w: jfloat,
    region_h: jfloat,
    admit_low: jboolean,
    skin_rule: jint,
    out_score: JFloatArray,
    out_l: JFloatArray,
    out_t: JFloatArray,
    out_r: JFloatArray,
    out_b: JFloatArray,
    out_cls: JIntArray,
    out_part: JIntArray,
    out_skin: JFloatArray,
    out_halo_top: JFloatArray,
    out_halo_bottom: JFloatArray,
    out_halo_side: JFloatArray,
    out_spread: JFloatArray,
    out_edge: JFloatArray,
    out_face_l: JFloatArray,
    out_face_t: JFloatArray,
    out_face_r: JFloatArray,
    out_face_b: JFloatArray,
    out_counts: JIntArray,
) -> jboolean {
    let out_tensor = match unsafe { direct_f32_ref(&env, &output_float_buf, NUM_CHANNELS * NUM_ANCHORS) } {
        Some(sl) => sl,
        None => return JNI_FALSE,
    };

    let mut collected = CollectedLane::new();
    let ok = if !pixels_or_null.is_null() {
        let elems = match unsafe { env.get_array_elements_critical(&pixels_or_null, ReleaseMode::NoCopyBack) } {
            Ok(e) => e,
            Err(_) => return JNI_FALSE,
        };
        let px_u32 = unsafe { std::slice::from_raw_parts(elems.as_ptr() as *const u32, elems.len()) };
        collect_lane(
            out_tensor, px_u32, dw, dh, pad_x, pad_y, off_x, off_y, span_x, span_y,
            region_w, region_h, admit_low != JNI_FALSE, skin_rule, &mut collected,
        )
    } else {
        if lane_index < 0 {
            return JNI_FALSE;
        }
        let lane_mtx = match lane_pixels(lane_index as usize) {
            Some(m) => m,
            None => return JNI_FALSE,
        };
        let lane_buf = match lane_mtx.lock() {
            Ok(g) => g,
            Err(_) => return JNI_FALSE,
        };
        collect_lane(
            out_tensor, &lane_buf, dw, dh, pad_x, pad_y, off_x, off_y, span_x, span_y,
            region_w, region_h, admit_low != JNI_FALSE, skin_rule, &mut collected,
        )
    };

    if !ok {
        return JNI_FALSE;
    }

    let cc = collected.cand_count;
    let fc = collected.face_count;

    if cc > 0 {
        if env.set_float_array_region(&out_score, 0, &collected.score[..cc]).is_err()
            || env.set_float_array_region(&out_l, 0, &collected.l[..cc]).is_err()
            || env.set_float_array_region(&out_t, 0, &collected.t[..cc]).is_err()
            || env.set_float_array_region(&out_r, 0, &collected.r[..cc]).is_err()
            || env.set_float_array_region(&out_b, 0, &collected.b[..cc]).is_err()
            || env.set_int_array_region(&out_cls, 0, &collected.cls[..cc]).is_err()
            || env.set_int_array_region(&out_part, 0, &collected.part[..cc]).is_err()
            || env.set_float_array_region(&out_skin, 0, &collected.skin[..cc]).is_err()
            || env.set_float_array_region(&out_halo_top, 0, &collected.halo_top[..cc]).is_err()
            || env.set_float_array_region(&out_halo_bottom, 0, &collected.halo_bottom[..cc]).is_err()
            || env.set_float_array_region(&out_halo_side, 0, &collected.halo_side[..cc]).is_err()
            || env.set_float_array_region(&out_spread, 0, &collected.spread[..cc]).is_err()
            || env.set_float_array_region(&out_edge, 0, &collected.edge[..cc]).is_err()
        {
            return JNI_FALSE;
        }
    }
    if fc > 0 {
        if env.set_float_array_region(&out_face_l, 0, &collected.face_l[..fc]).is_err()
            || env.set_float_array_region(&out_face_t, 0, &collected.face_t[..fc]).is_err()
            || env.set_float_array_region(&out_face_r, 0, &collected.face_r[..fc]).is_err()
            || env.set_float_array_region(&out_face_b, 0, &collected.face_b[..fc]).is_err()
        {
            return JNI_FALSE;
        }
    }
    let counts = [cc as jint, fc as jint];
    if env.set_int_array_region(&out_counts, 0, &counts).is_err() {
        return JNI_FALSE;
    }
    JNI_TRUE
}

#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_com_childsafety_engine_nativebridge_SafeFrameNative_nativeSkinRatioFor(
    mut env: JNIEnv,
    _cls: JClass,
    rule: jint,
    pixels: JIntArray,
    stride: jint,
    x0: jint,
    y0: jint,
    x1: jint,
    y1: jint,
) -> jfloat {
    if pixels.is_null() || stride <= 0 {
        return -1.0;
    }
    let elems = match unsafe { env.get_array_elements_critical(&pixels, ReleaseMode::NoCopyBack) } {
        Ok(e) => e,
        Err(_) => return -1.0,
    };
    let px_u32 = unsafe { std::slice::from_raw_parts(elems.as_ptr() as *const u32, elems.len()) };
    skin_edge::ratio_for(rule, px_u32, stride as usize, x0, y0, x1, y1)
}

#[no_mangle]
pub extern "system" fn Java_com_childsafety_engine_nativebridge_SafeFrameNative_nativeSkinSpread(
    mut env: JNIEnv,
    _cls: JClass,
    pixels: JIntArray,
    stride: jint,
    x0: jint,
    y0: jint,
    x1: jint,
    y1: jint,
) -> jfloat {
    if pixels.is_null() || stride <= 0 {
        return -1.0;
    }
    let elems = match unsafe { env.get_array_elements_critical(&pixels, ReleaseMode::NoCopyBack) } {
        Ok(e) => e,
        Err(_) => return -1.0,
    };
    let px_u32 = unsafe { std::slice::from_raw_parts(elems.as_ptr() as *const u32, elems.len()) };
    skin_edge::spread(px_u32, stride as usize, x0, y0, x1, y1)
}

#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_com_childsafety_engine_nativebridge_SafeFrameNative_nativeSkinHaloFor(
    mut env: JNIEnv,
    _cls: JClass,
    rule: jint,
    pixels: JIntArray,
    img_w: jint,
    img_h: jint,
    x0: jint,
    y0: jint,
    x1: jint,
    y1: jint,
    out_halo: JFloatArray,
) -> jboolean {
    if pixels.is_null() || out_halo.is_null() || img_w <= 0 || img_h <= 0 {
        return JNI_FALSE;
    }
    let halo = {
        let elems = match unsafe { env.get_array_elements_critical(&pixels, ReleaseMode::NoCopyBack) } {
            Ok(e) => e,
            Err(_) => return JNI_FALSE,
        };
        let px_u32 = unsafe { std::slice::from_raw_parts(elems.as_ptr() as *const u32, elems.len()) };
        skin_edge::halo_for(rule, px_u32, img_w, img_h, x0, y0, x1, y1)
    };
    to_jbool(env.set_float_array_region(&out_halo, 0, &halo).is_ok())
}

#[no_mangle]
pub extern "system" fn Java_com_childsafety_engine_nativebridge_SafeFrameNative_nativeEdgeDensity(
    mut env: JNIEnv,
    _cls: JClass,
    pixels: JIntArray,
    stride: jint,
    x0: jint,
    y0: jint,
    x1: jint,
    y1: jint,
) -> jfloat {
    if pixels.is_null() || stride <= 0 {
        return -1.0;
    }
    let elems = match unsafe { env.get_array_elements_critical(&pixels, ReleaseMode::NoCopyBack) } {
        Ok(e) => e,
        Err(_) => return -1.0,
    };
    let px_u32 = unsafe { std::slice::from_raw_parts(elems.as_ptr() as *const u32, elems.len()) };
    skin_edge::edge_density(px_u32, stride as usize, x0, y0, x1, y1)
}

#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_com_childsafety_engine_nativebridge_SafeFrameNative_nativeGreedyNms(
    env: JNIEnv,
    _cls: JClass,
    score: JFloatArray,
    l: JFloatArray,
    t: JFloatArray,
    r: JFloatArray,
    b: JFloatArray,
    count: jint,
    iou_threshold: jfloat,
    order: JIntArray,
    keep_out: JIntArray,
    max_keep: jint,
    group_or_null: JIntArray,
) -> jint {
    if count <= 0 || max_keep <= 0 {
        return 0;
    }
    let n = count as usize;
    let mk = max_keep as usize;
    if n <= 256 && mk <= 256 {
        let mut s_v = [0.0f32; 256];
        let mut l_v = [0.0f32; 256];
        let mut t_v = [0.0f32; 256];
        let mut r_v = [0.0f32; 256];
        let mut b_v = [0.0f32; 256];
        let mut g_v = [0i32; 256];
        if env.get_float_array_region(&score, 0, &mut s_v[..n]).is_err()
            || env.get_float_array_region(&l, 0, &mut l_v[..n]).is_err()
            || env.get_float_array_region(&t, 0, &mut t_v[..n]).is_err()
            || env.get_float_array_region(&r, 0, &mut r_v[..n]).is_err()
            || env.get_float_array_region(&b, 0, &mut b_v[..n]).is_err()
        {
            return -1;
        }
        let grp_opt = if !group_or_null.is_null() {
            if env.get_int_array_region(&group_or_null, 0, &mut g_v[..n]).is_err() {
                return -1;
            }
            Some(&g_v[..n])
        } else {
            None
        };
        let mut ord = [0i32; 256];
        let mut keep = [0i32; 256];
        let kept = greedy_nms(
            &s_v[..n], &l_v[..n], &t_v[..n], &r_v[..n], &b_v[..n],
            n, iou_threshold, &mut ord[..n], &mut keep[..mk], mk, grp_opt,
        );
        let _ = env.set_int_array_region(&order, 0, &ord[..n]);
        if kept > 0 {
            let _ = env.set_int_array_region(&keep_out, 0, &keep[..kept]);
        }
        return kept as jint;
    }

    let mut s_v = vec![0.0f32; n];
    let mut l_v = vec![0.0f32; n];
    let mut t_v = vec![0.0f32; n];
    let mut r_v = vec![0.0f32; n];
    let mut b_v = vec![0.0f32; n];
    if env.get_float_array_region(&score, 0, &mut s_v).is_err()
        || env.get_float_array_region(&l, 0, &mut l_v).is_err()
        || env.get_float_array_region(&t, 0, &mut t_v).is_err()
        || env.get_float_array_region(&r, 0, &mut r_v).is_err()
        || env.get_float_array_region(&b, 0, &mut b_v).is_err()
    {
        return -1;
    }
    let grp_v = if !group_or_null.is_null() {
        let mut g = vec![0i32; n];
        if env.get_int_array_region(&group_or_null, 0, &mut g).is_err() {
            return -1;
        }
        Some(g)
    } else {
        None
    };

    let mut ord = vec![0i32; n];
    let mut keep = vec![0i32; mk];
    let kept = greedy_nms(
        &s_v, &l_v, &t_v, &r_v, &b_v, n, iou_threshold, &mut ord, &mut keep, mk, grp_v.as_deref(),
    );
    let _ = env.set_int_array_region(&order, 0, &ord);
    if kept > 0 {
        let _ = env.set_int_array_region(&keep_out, 0, &keep[..kept]);
    }
    kept as jint
}

#[no_mangle]
pub extern "system" fn Java_com_childsafety_engine_nativebridge_SafeFrameNative_nativeMaskMergeGroups(
    env: JNIEnv,
    _cls: JClass,
    quads: JFloatArray,
    count: jint,
    max_regions: jint,
    gap_px: jint,
    screen_area: jint,
) -> jintArray {
    if count <= 0 || quads.is_null() {
        return env
            .new_int_array(0)
            .map(|a| a.into_raw())
            .unwrap_or(std::ptr::null_mut());
    }
    let n = count as usize;
    let mut qv = vec![0.0f32; n * 4];
    if env.get_float_array_region(&quads, 0, &mut qv).is_err() {
        return std::ptr::null_mut();
    }
    let groups = mask_merge_group_indices(&qv, n, max_regions.max(0) as usize, gap_px, screen_area);
    let mut flat = Vec::with_capacity(1 + groups.len() + n);
    flat.push(groups.len() as i32);
    for g in groups {
        flat.push(g.len() as i32);
        flat.extend(g);
    }
    match env.new_int_array(flat.len() as i32) {
        Ok(arr) => {
            if env.set_int_array_region(&arr, 0, &flat).is_ok() {
                arr.into_raw()
            } else {
                std::ptr::null_mut()
            }
        }
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_childsafety_engine_nativebridge_SafeFrameNative_nativeUnionCoverage(
    env: JNIEnv,
    _cls: JClass,
    rects: JIntArray,
    count: jint,
    screen_w: jint,
    screen_h: jint,
) -> jfloat {
    if count <= 0 || rects.is_null() {
        return 0.0;
    }
    let n = count as usize;
    let mut rv = vec![0i32; n * 4];
    if env.get_int_array_region(&rects, 0, &mut rv).is_err() {
        return -1.0;
    }
    union_coverage(&rv, n, screen_w, screen_h)
}

// ---------------------------------------------------------------------------
// Tier 0 ChangeDetector + Zero-copy Bitmap BlackShare & RingSignature
// ---------------------------------------------------------------------------

fn write_change_result(
    env: &JNIEnv,
    res: ChangeResult,
    out_floats: &JFloatArray,
    out_ints: &JIntArray,
    out_longs: &JLongArray,
) -> bool {
    let f = [res.last_score, res.last_changed_share, res.last_strong_changed_share];
    let i = [
        if res.changed { 1 } else { 0 },
        if res.last_frame_changed_strongly { 1 } else { 0 },
        if res.last_frame_blank { 1 } else { 0 },
        res.last_strong_changed_rows,
        res.consecutive_static_frames,
    ];
    let l = [res.last_strong_block_mask];
    env.set_float_array_region(out_floats, 0, &f).is_ok()
        && env.set_int_array_region(out_ints, 0, &i).is_ok()
        && env.set_long_array_region(out_longs, 0, &l).is_ok()
}

#[no_mangle]
pub extern "system" fn Java_com_childsafety_engine_nativebridge_SafeFrameNative_nativeChangeCreate(
    _env: JNIEnv,
    _cls: JClass,
    low_res_w: jint,
    low_res_h: jint,
    change_threshold: jfloat,
    skip_threshold: jfloat,
) -> jlong {
    if low_res_w <= 0 || low_res_h <= 0 {
        return 0;
    }
    let det = Box::new(NativeChangeDetector::new(
        low_res_w as usize,
        low_res_h as usize,
        change_threshold,
        skip_threshold,
    ));
    Box::into_raw(det) as jlong
}

#[no_mangle]
pub extern "system" fn Java_com_childsafety_engine_nativebridge_SafeFrameNative_nativeChangeDestroy(
    _env: JNIEnv,
    _cls: JClass,
    handle: jlong,
) {
    if handle != 0 {
        unsafe {
            drop(Box::from_raw(handle as *mut NativeChangeDetector));
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_childsafety_engine_nativebridge_SafeFrameNative_nativeChangeSetExempt(
    env: JNIEnv,
    _cls: JClass,
    handle: jlong,
    regions_or_null: JFloatArray,
    now_ms: jlong,
) {
    if handle == 0 {
        return;
    }
    let det = unsafe { &mut *(handle as *mut NativeChangeDetector) };
    if regions_or_null.is_null() {
        det.set_exempt_regions(None, now_ms);
    } else if let Ok(len) = env.get_array_length(&regions_or_null) {
        let mut regs = vec![0.0f32; len.max(0) as usize];
        if !regs.is_empty() && env.get_float_array_region(&regions_or_null, 0, &mut regs).is_ok() {
            det.set_exempt_regions(Some(&regs), now_ms);
        } else {
            det.set_exempt_regions(None, now_ms);
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_childsafety_engine_nativebridge_SafeFrameNative_nativeChangeEvalPixels(
    mut env: JNIEnv,
    _cls: JClass,
    handle: jlong,
    pixels: JIntArray,
    now_ms: jlong,
    out_floats: JFloatArray,
    out_ints: JIntArray,
    out_longs: JLongArray,
) -> jboolean {
    if handle == 0 || pixels.is_null() {
        return JNI_FALSE;
    }
    let det = unsafe { &mut *(handle as *mut NativeChangeDetector) };
    let res = {
        let elems = match unsafe { env.get_array_elements_critical(&pixels, ReleaseMode::NoCopyBack) } {
            Ok(e) => e,
            Err(_) => return JNI_FALSE,
        };
        let px_u32 = unsafe { std::slice::from_raw_parts(elems.as_ptr() as *const u32, elems.len()) };
        det.evaluate_argb_pixels(px_u32, now_ms)
    };
    to_jbool(write_change_result(&env, res, &out_floats, &out_ints, &out_longs))
}

#[no_mangle]
pub extern "system" fn Java_com_childsafety_engine_nativebridge_SafeFrameNative_nativeChangeEvalBitmap(
    env: JNIEnv,
    _cls: JClass,
    handle: jlong,
    bitmap: JObject,
    now_ms: jlong,
    out_floats: JFloatArray,
    out_ints: JIntArray,
    out_longs: JLongArray,
) -> jboolean {
    #[cfg(target_os = "android")]
    {
        if handle == 0 || bitmap.is_null() {
            return JNI_FALSE;
        }
        let det = unsafe { &mut *(handle as *mut NativeChangeDetector) };
        let locked = match unsafe { LockedBitmap::lock(env.get_raw(), bitmap.as_raw()) } {
            Some(b) => b,
            None => return JNI_FALSE,
        };
        let res = det.evaluate_rgba_bitmap(
            locked.as_slice(),
            locked.info.width as usize,
            locked.info.height as usize,
            locked.info.stride as usize,
            now_ms,
        );
        return to_jbool(write_change_result(&env, res, &out_floats, &out_ints, &out_longs));
    }

    #[cfg(not(target_os = "android"))]
    {
        let _ = (env, handle, bitmap, now_ms, out_floats, out_ints, out_longs);
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_com_childsafety_engine_nativebridge_SafeFrameNative_nativeChangeMarkAnalysed(
    _env: JNIEnv,
    _cls: JClass,
    handle: jlong,
    lane: jint,
) {
    if handle != 0 && lane >= 0 {
        let det = unsafe { &mut *(handle as *mut NativeChangeDetector) };
        det.mark_analysed(lane as usize);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_childsafety_engine_nativebridge_SafeFrameNative_nativeChangeInvalidateLanes(
    _env: JNIEnv,
    _cls: JClass,
    handle: jlong,
) {
    if handle != 0 {
        let det = unsafe { &mut *(handle as *mut NativeChangeDetector) };
        det.invalidate_lanes();
    }
}

#[no_mangle]
pub extern "system" fn Java_com_childsafety_engine_nativebridge_SafeFrameNative_nativeChangeChangedSince(
    _env: JNIEnv,
    _cls: JClass,
    handle: jlong,
    lane: jint,
    l: jfloat,
    t: jfloat,
    r: jfloat,
    b: jfloat,
) -> jboolean {
    if handle == 0 || lane < 0 {
        return JNI_TRUE;
    }
    let det = unsafe { &*(handle as *const NativeChangeDetector) };
    to_jbool(det.changed_since(lane as usize, l, t, r, b))
}

#[no_mangle]
pub extern "system" fn Java_com_childsafety_engine_nativebridge_SafeFrameNative_nativeChangeReset(
    _env: JNIEnv,
    _cls: JClass,
    handle: jlong,
) {
    if handle != 0 {
        let det = unsafe { &mut *(handle as *mut NativeChangeDetector) };
        det.reset();
    }
}

#[no_mangle]
pub extern "system" fn Java_com_childsafety_engine_nativebridge_SafeFrameNative_nativeBlackShareBitmap(
    env: JNIEnv,
    _cls: JClass,
    bitmap: JObject,
    left: jfloat,
    top: jfloat,
    right: jfloat,
    bottom: jfloat,
) -> jfloat {
    #[cfg(target_os = "android")]
    {
        let locked = match unsafe { LockedBitmap::lock(env.get_raw(), bitmap.as_raw()) } {
            Some(b) => b,
            None => return -1.0,
        };
        return black_share_rgba(
            locked.as_slice(),
            locked.info.width as i32,
            locked.info.height as i32,
            locked.info.stride as usize,
            left,
            top,
            right,
            bottom,
        );
    }
    #[cfg(not(target_os = "android"))]
    {
        let _ = (env, bitmap, left, top, right, bottom);
        -1.0
    }
}

#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_com_childsafety_engine_nativebridge_SafeFrameNative_nativeRingSignatureBitmap(
    env: JNIEnv,
    _cls: JClass,
    bitmap: JObject,
    left: jfloat,
    top: jfloat,
    right: jfloat,
    bottom: jfloat,
    regions: JFloatArray,
    out_ring: JIntArray,
) -> jint {
    #[cfg(target_os = "android")]
    {
        if bitmap.is_null() || regions.is_null() || out_ring.is_null() {
            return -1;
        }
        let rlen = match env.get_array_length(&regions) {
            Ok(l) if l > 0 => l as usize,
            _ => return 0,
        };
        let olen = match env.get_array_length(&out_ring) {
            Ok(l) if l > 0 => l as usize,
            _ => return -1,
        };
        let mut regs = vec![0.0f32; rlen];
        if env.get_float_array_region(&regions, 0, &mut regs).is_err() {
            return -1;
        }
        let locked = match unsafe { LockedBitmap::lock(env.get_raw(), bitmap.as_raw()) } {
            Some(b) => b,
            None => return -1,
        };
        let mut ring = vec![-1i32; olen];
        let matched = ring_signature_rgba(
            locked.as_slice(),
            locked.info.width as i32,
            locked.info.height as i32,
            locked.info.stride as usize,
            left,
            top,
            right,
            bottom,
            &regs,
            &mut ring,
        );
        if !matched {
            return 0;
        }
        if env.set_int_array_region(&out_ring, 0, &ring).is_err() {
            return -1;
        }
        return 1;
    }
    #[cfg(not(target_os = "android"))]
    {
        let _ = (env, bitmap, left, top, right, bottom, regions, out_ring);
        -1
    }
}

// ---------------------------------------------------------------------------
// Native Crypto (WireCrypto & FamilyBackup)
// ---------------------------------------------------------------------------

#[no_mangle]
pub extern "system" fn Java_com_childsafety_engine_nativebridge_SafeFrameNative_nativeSha256(
    env: JNIEnv,
    _cls: JClass,
    data: JByteArray,
) -> jbyteArray {
    let bytes = match env.convert_byte_array(&data) {
        Ok(b) => b,
        Err(_) => return std::ptr::null_mut(),
    };
    let digest = crypto::sha256(&bytes);
    env.byte_array_from_slice(&digest)
        .map(|a| a.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_childsafety_engine_nativebridge_SafeFrameNative_nativeEd25519Public(
    env: JNIEnv,
    _cls: JClass,
    seed: JByteArray,
) -> jbyteArray {
    let s = match env.convert_byte_array(&seed) {
        Ok(b) => b,
        Err(_) => return std::ptr::null_mut(),
    };
    match crypto::ed25519_public_from_seed(&s) {
        Some(pk) => env.byte_array_from_slice(&pk).map(|a| a.into_raw()).unwrap_or(std::ptr::null_mut()),
        None => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_childsafety_engine_nativebridge_SafeFrameNative_nativeEd25519Sign(
    env: JNIEnv,
    _cls: JClass,
    seed: JByteArray,
    message: JByteArray,
) -> jbyteArray {
    let s = match env.convert_byte_array(&seed) {
        Ok(b) => b,
        Err(_) => return std::ptr::null_mut(),
    };
    let m = match env.convert_byte_array(&message) {
        Ok(b) => b,
        Err(_) => return std::ptr::null_mut(),
    };
    match crypto::ed25519_sign(&s, &m) {
        Some(sig) => env.byte_array_from_slice(&sig).map(|a| a.into_raw()).unwrap_or(std::ptr::null_mut()),
        None => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_childsafety_engine_nativebridge_SafeFrameNative_nativeEd25519Verify(
    env: JNIEnv,
    _cls: JClass,
    public_key: JByteArray,
    message: JByteArray,
    signature: JByteArray,
) -> jboolean {
    let pk = match env.convert_byte_array(&public_key) {
        Ok(b) => b,
        Err(_) => return JNI_FALSE,
    };
    let msg = match env.convert_byte_array(&message) {
        Ok(b) => b,
        Err(_) => return JNI_FALSE,
    };
    let sig = match env.convert_byte_array(&signature) {
        Ok(b) => b,
        Err(_) => return JNI_FALSE,
    };
    to_jbool(crypto::ed25519_verify(&pk, &msg, &sig))
}

#[no_mangle]
pub extern "system" fn Java_com_childsafety_engine_nativebridge_SafeFrameNative_nativeX25519Public(
    env: JNIEnv,
    _cls: JClass,
    private_key: JByteArray,
) -> jbyteArray {
    let k = match env.convert_byte_array(&private_key) {
        Ok(b) => b,
        Err(_) => return std::ptr::null_mut(),
    };
    match crypto::x25519_public_from_private(&k) {
        Some(pk) => env.byte_array_from_slice(&pk).map(|a| a.into_raw()).unwrap_or(std::ptr::null_mut()),
        None => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_childsafety_engine_nativebridge_SafeFrameNative_nativeX25519Shared(
    env: JNIEnv,
    _cls: JClass,
    private_key: JByteArray,
    peer_public: JByteArray,
) -> jbyteArray {
    let k = match env.convert_byte_array(&private_key) {
        Ok(b) => b,
        Err(_) => return std::ptr::null_mut(),
    };
    let p = match env.convert_byte_array(&peer_public) {
        Ok(b) => b,
        Err(_) => return std::ptr::null_mut(),
    };
    match crypto::x25519_shared_secret(&k, &p) {
        Some(sh) => env.byte_array_from_slice(&sh).map(|a| a.into_raw()).unwrap_or(std::ptr::null_mut()),
        None => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_childsafety_engine_nativebridge_SafeFrameNative_nativeAeadSeal(
    env: JNIEnv,
    _cls: JClass,
    key: JByteArray,
    nonce: JByteArray,
    aad: JByteArray,
    plaintext: JByteArray,
) -> jbyteArray {
    let k = match env.convert_byte_array(&key) { Ok(b) => b, Err(_) => return std::ptr::null_mut() };
    let n = match env.convert_byte_array(&nonce) { Ok(b) => b, Err(_) => return std::ptr::null_mut() };
    let a = match env.convert_byte_array(&aad) { Ok(b) => b, Err(_) => return std::ptr::null_mut() };
    let p = match env.convert_byte_array(&plaintext) { Ok(b) => b, Err(_) => return std::ptr::null_mut() };
    match crypto::chacha20_poly1305_encrypt(&k, &n, &a, &p) {
        Some(ct) => env.byte_array_from_slice(&ct).map(|a| a.into_raw()).unwrap_or(std::ptr::null_mut()),
        None => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_childsafety_engine_nativebridge_SafeFrameNative_nativeAeadOpen(
    env: JNIEnv,
    _cls: JClass,
    key: JByteArray,
    nonce: JByteArray,
    aad: JByteArray,
    ciphertext: JByteArray,
) -> jbyteArray {
    let k = match env.convert_byte_array(&key) { Ok(b) => b, Err(_) => return std::ptr::null_mut() };
    let n = match env.convert_byte_array(&nonce) { Ok(b) => b, Err(_) => return std::ptr::null_mut() };
    let a = match env.convert_byte_array(&aad) { Ok(b) => b, Err(_) => return std::ptr::null_mut() };
    let c = match env.convert_byte_array(&ciphertext) { Ok(b) => b, Err(_) => return std::ptr::null_mut() };
    match crypto::chacha20_poly1305_decrypt(&k, &n, &a, &c) {
        Some(pt) => env.byte_array_from_slice(&pt).map(|a| a.into_raw()).unwrap_or(std::ptr::null_mut()),
        None => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_childsafety_engine_nativebridge_SafeFrameNative_nativeHkdfSha256(
    env: JNIEnv,
    _cls: JClass,
    ikm: JByteArray,
    salt: JByteArray,
    info: JByteArray,
    length: jint,
) -> jbyteArray {
    if length <= 0 {
        return std::ptr::null_mut();
    }
    let i = match env.convert_byte_array(&ikm) { Ok(b) => b, Err(_) => return std::ptr::null_mut() };
    let s = match env.convert_byte_array(&salt) { Ok(b) => b, Err(_) => return std::ptr::null_mut() };
    let inf = match env.convert_byte_array(&info) { Ok(b) => b, Err(_) => return std::ptr::null_mut() };
    match crypto::hkdf_sha256(&i, &s, &inf, length as usize) {
        Some(okm) => env.byte_array_from_slice(&okm).map(|a| a.into_raw()).unwrap_or(std::ptr::null_mut()),
        None => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_childsafety_engine_nativebridge_SafeFrameNative_nativePbkdf2HmacSha256(
    env: JNIEnv,
    _cls: JClass,
    password: JByteArray,
    salt: JByteArray,
    iterations: jint,
    key_len: jint,
) -> jbyteArray {
    if iterations <= 0 || key_len <= 0 {
        return std::ptr::null_mut();
    }
    let p = match env.convert_byte_array(&password) { Ok(b) => b, Err(_) => return std::ptr::null_mut() };
    let s = match env.convert_byte_array(&salt) { Ok(b) => b, Err(_) => return std::ptr::null_mut() };
    match crypto::pbkdf2_hmac_sha256(&p, &s, iterations as u32, key_len as usize) {
        Some(dk) => env.byte_array_from_slice(&dk).map(|a| a.into_raw()).unwrap_or(std::ptr::null_mut()),
        None => std::ptr::null_mut(),
    }
}

// ---------------------------------------------------------------------------
// Text Safety Classifier & Normalizer
// ---------------------------------------------------------------------------

#[no_mangle]
pub extern "system" fn Java_com_childsafety_engine_nativebridge_SafeFrameNative_nativeTextFoldAccents(
    mut env: JNIEnv,
    _cls: JClass,
    text: JString,
) -> jstring {
    let s: String = match env.get_string(&text) {
        Ok(js) => js.into(),
        Err(_) => return std::ptr::null_mut(),
    };
    let out = text_risk::fold_accents(&s);
    env.new_string(out)
        .map(|js| js.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_childsafety_engine_nativebridge_SafeFrameNative_nativeTextNormalize(
    mut env: JNIEnv,
    _cls: JClass,
    text: JString,
) -> jstring {
    let s: String = match env.get_string(&text) {
        Ok(js) => js.into(),
        Err(_) => return std::ptr::null_mut(),
    };
    let out = text_risk::normalize(&s);
    env.new_string(out)
        .map(|js| js.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_childsafety_engine_nativebridge_SafeFrameNative_nativeTextClassifyDefault(
    mut env: JNIEnv,
    _cls: JClass,
    text: JString,
    out_ints: JIntArray,
) -> jboolean {
    if text.is_null() || out_ints.is_null() {
        return JNI_FALSE;
    }
    let s: String = match env.get_string(&text) {
        Ok(js) => js.into(),
        Err(_) => return JNI_FALSE,
    };
    let res = text_risk::classify_default(&s);
    let packed = [
        res.level,
        res.category,
        res.scores[0],
        res.scores[1],
        res.scores[2],
        res.scores[3],
    ];
    to_jbool(env.set_int_array_region(&out_ints, 0, &packed).is_ok())
}

// ---------------------------------------------------------------------------
// Keyboard Math (GlideDecoder & Suggester OSA distance)
// ---------------------------------------------------------------------------

#[no_mangle]
pub extern "system" fn Java_com_childsafety_engine_nativebridge_SafeFrameNative_nativeGlideResample(
    env: JNIEnv,
    _cls: JClass,
    xs: JFloatArray,
    ys: JFloatArray,
    n: jint,
    ox: JFloatArray,
    oy: JFloatArray,
) {
    if n <= 0 {
        return;
    }
    let nu = n as usize;
    let out_len = env.get_array_length(&ox).unwrap_or(0).max(0) as usize;
    if out_len == 0 {
        return;
    }
    let mut xv = vec![0.0f32; nu];
    let mut yv = vec![0.0f32; nu];
    if env.get_float_array_region(&xs, 0, &mut xv).is_err()
        || env.get_float_array_region(&ys, 0, &mut yv).is_err()
    {
        return;
    }
    let mut oxv = vec![0.0f32; out_len];
    let mut oyv = vec![0.0f32; out_len];
    keyboard_math::resample(&xv, &yv, nu, &mut oxv, &mut oyv);
    let _ = env.set_float_array_region(&ox, 0, &oxv);
    let _ = env.set_float_array_region(&oy, 0, &oyv);
}

#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_com_childsafety_engine_nativebridge_SafeFrameNative_nativeGlideWordCost(
    env: JNIEnv,
    _cls: JClass,
    px: JFloatArray,
    py: JFloatArray,
    m: jint,
    ux: JFloatArray,
    uy: JFloatArray,
    path_len: jfloat,
    key_width: jfloat,
) -> jdouble {
    if m < 2 || m > 64 {
        return f64::NAN;
    }
    let mu = m as usize;
    let mut pxv = [0.0f32; 64];
    let mut pyv = [0.0f32; 64];
    let mut uxv = [0.0f32; SAMPLES];
    let mut uyv = [0.0f32; SAMPLES];
    if env.get_float_array_region(&px, 0, &mut pxv[..mu]).is_err()
        || env.get_float_array_region(&py, 0, &mut pyv[..mu]).is_err()
        || env.get_float_array_region(&ux, 0, &mut uxv).is_err()
        || env.get_float_array_region(&uy, 0, &mut uyv).is_err()
    {
        return f64::NAN;
    }
    keyboard_math::glide_word_cost(&pxv[..mu], &pyv[..mu], mu, &uxv, &uyv, path_len, key_width)
}

#[no_mangle]
pub extern "system" fn Java_com_childsafety_engine_nativebridge_SafeFrameNative_nativeOsaDistance(
    env: JNIEnv,
    _cls: JClass,
    a: JByteArray,
    b: JByteArray,
    prox_mask: JIntArray,
    limit: jdouble,
) -> jdouble {
    let alen = match env.get_array_length(&a) { Ok(l) if (0..=24).contains(&l) => l as usize, _ => return f64::MAX };
    let blen = match env.get_array_length(&b) { Ok(l) if (0..=24).contains(&l) => l as usize, _ => return f64::MAX };
    let mut ai = [0i8; 24];
    let mut bi = [0i8; 24];
    if (alen > 0 && env.get_byte_array_region(&a, 0, &mut ai[..alen]).is_err())
        || (blen > 0 && env.get_byte_array_region(&b, 0, &mut bi[..blen]).is_err())
    {
        return f64::MAX;
    }
    let mut pm_i32 = [0i32; 26];
    if env.get_int_array_region(&prox_mask, 0, &mut pm_i32).is_err() {
        return f64::MAX;
    }
    let mut pm = [0u32; 26];
    for i in 0..26 {
        pm[i] = pm_i32[i] as u32;
    }
    let av = unsafe { std::slice::from_raw_parts(ai.as_ptr() as *const u8, alen) };
    let bv = unsafe { std::slice::from_raw_parts(bi.as_ptr() as *const u8, blen) };
    keyboard_math::osa_distance(av, bv, &pm, limit)
}

// ---------------------------------------------------------------------------
// DNS Packet Parser / Builder / Checksum
// ---------------------------------------------------------------------------

#[no_mangle]
pub extern "system" fn Java_com_childsafety_engine_nativebridge_SafeFrameNative_nativeDnsChecksum(
    mut env: JNIEnv,
    _cls: JClass,
    buf: JByteArray,
    off: jint,
    len: jint,
) -> jint {
    if buf.is_null() || off < 0 || len < 0 {
        return 0;
    }
    let elems = match unsafe { env.get_array_elements_critical(&buf, ReleaseMode::NoCopyBack) } {
        Ok(e) => e,
        Err(_) => return 0,
    };
    let slice = unsafe { std::slice::from_raw_parts(elems.as_ptr() as *const u8, elems.len()) };
    dns_packet::checksum(slice, off as usize, len as usize) as jint
}

#[no_mangle]
pub extern "system" fn Java_com_childsafety_engine_nativebridge_SafeFrameNative_nativeDnsParseUdp(
    mut env: JNIEnv,
    _cls: JClass,
    packet: JByteArray,
    length: jint,
    out_fields: JIntArray,
) -> jboolean {
    if packet.is_null() || out_fields.is_null() || length < 28 {
        return JNI_FALSE;
    }
    let parsed = {
        let elems = match unsafe { env.get_array_elements_critical(&packet, ReleaseMode::NoCopyBack) } {
            Ok(e) => e,
            Err(_) => return JNI_FALSE,
        };
        let slice = unsafe { std::slice::from_raw_parts(elems.as_ptr() as *const u8, elems.len()) };
        dns_packet::parse_udp(slice, length as usize)
    };
    match parsed {
        Some(u) => {
            let fields = [
                u.src_ip,
                u.dst_ip,
                u.src_port,
                u.dst_port,
                u.payload_offset,
                u.payload_length,
            ];
            to_jbool(env.set_int_array_region(&out_fields, 0, &fields).is_ok())
        }
        None => JNI_FALSE,
    }
}

#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_com_childsafety_engine_nativebridge_SafeFrameNative_nativeDnsBuildUdp(
    mut env: JNIEnv,
    _cls: JClass,
    out: JByteArray,
    src_ip: jint,
    src_port: jint,
    dst_ip: jint,
    dst_port: jint,
    payload: JByteArray,
    payload_len: jint,
    id: jint,
) -> jint {
    if out.is_null() || payload.is_null() || payload_len < 0 {
        return -1;
    }
    let plen = payload_len as usize;
    let total = 28usize.saturating_add(plen);
    if total <= 2048 {
        let mut stack_buf = [0u8; 2048];
        let written = {
            let p_elems = match unsafe { env.get_array_elements_critical(&payload, ReleaseMode::NoCopyBack) } {
                Ok(e) => e,
                Err(_) => return -1,
            };
            let p_slice = unsafe { std::slice::from_raw_parts(p_elems.as_ptr() as *const u8, p_elems.len()) };
            match dns_packet::build_udp(
                &mut stack_buf[..total], src_ip, src_port, dst_ip, dst_port, p_slice, plen, id,
            ) {
                Some(w) => w,
                None => return -1,
            }
        };
        let tmp_i8 = unsafe { std::slice::from_raw_parts(stack_buf.as_ptr() as *const i8, written) };
        if env.set_byte_array_region(&out, 0, tmp_i8).is_err() {
            return -1;
        }
        return written as jint;
    }
    let mut tmp = vec![0u8; total];
    let written = {
        let p_elems = match unsafe { env.get_array_elements_critical(&payload, ReleaseMode::NoCopyBack) } {
            Ok(e) => e,
            Err(_) => return -1,
        };
        let p_slice = unsafe { std::slice::from_raw_parts(p_elems.as_ptr() as *const u8, p_elems.len()) };
        match dns_packet::build_udp(
            &mut tmp, src_ip, src_port, dst_ip, dst_port, p_slice, plen, id,
        ) {
            Some(w) => w,
            None => return -1,
        }
    };
    let tmp_i8 = unsafe { std::slice::from_raw_parts(tmp.as_ptr() as *const i8, written) };
    if env.set_byte_array_region(&out, 0, tmp_i8).is_err() {
        return -1;
    }
    written as jint
}

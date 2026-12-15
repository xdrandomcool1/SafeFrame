//! SIMD-accelerated RGBA/ARGB pixel unpacking, fused crop+bilinear scaling, and CHW float32
//! tensor packing directly into ONNX Runtime direct buffers.
//!
//! Zero heap allocation on the hot path; bit-identical `f32` normalization (`v * (1.0f32 / 255.0f32)`)
//! to Kotlin's `TilePack.pack` and `PreciseSpatialDetector.normLookup`.

pub const INPUT_SIZE: usize = 320;
pub const PLANE: usize = INPUT_SIZE * INPUT_SIZE;
pub const INV_255: f32 = 1.0f32 / 255.0f32;
pub const PAD_VALUE: f32 = 114.0f32 / 255.0f32;

/// Compile-time lookup table matching Kotlin `FloatArray(256) { it * (1.0f / 255.0f) }` bit-for-bit.
pub const NORM_LUT: [f32; 256] = {
    let mut lut = [0.0f32; 256];
    let mut i = 0;
    while i < 256 {
        lut[i] = (i as f32) * INV_255;
        i += 1;
    }
    lut
};

/// Fills an entire `3 * size * size` CHW direct buffer with YOLO letterbox gray (`114/255`).
#[inline]
pub fn fill_padding(out_chw: &mut [f32], size: usize) {
    let total = 3usize.saturating_mul(size).saturating_mul(size);
    if out_chw.len() >= total {
        out_chw[..total].fill(PAD_VALUE);
    }
}

/// Copies a strided RGBA capture plane directly into a destination RGBA bitmap buffer in one pass.
/// Returns `true` on success, `false` if slices are too small.
pub fn unpack_rgba_strided(
    src: &[u8],
    src_stride: usize,
    pixel_stride: usize,
    width: usize,
    height: usize,
    dst: &mut [u8],
    dst_stride: usize,
) -> bool {
    if width == 0 || height == 0 || pixel_stride < 4 {
        return false;
    }
    let row_bytes_dst = match width.checked_mul(4) {
        Some(v) => v,
        None => return false,
    };
    let row_bytes_src = match width.checked_mul(pixel_stride) {
        Some(v) => v,
        None => return false,
    };
    if dst_stride < row_bytes_dst || src_stride < row_bytes_src {
        return false;
    }
    let min_src = (height - 1).saturating_mul(src_stride).saturating_add(row_bytes_src);
    let min_dst = (height - 1).saturating_mul(dst_stride).saturating_add(row_bytes_dst);
    if src.len() < min_src || dst.len() < min_dst {
        return false;
    }

    if pixel_stride == 4 {
        if src_stride == row_bytes_dst && dst_stride == row_bytes_dst {
            let total = row_bytes_dst * height;
            dst[..total].copy_from_slice(&src[..total]);
        } else {
            for y in 0..height {
                let s0 = y * src_stride;
                let d0 = y * dst_stride;
                dst[d0..d0 + row_bytes_dst].copy_from_slice(&src[s0..s0 + row_bytes_dst]);
            }
        }
    } else {
        for y in 0..height {
            let srow = &src[y * src_stride..];
            let drow = &mut dst[y * dst_stride..y * dst_stride + row_bytes_dst];
            for x in 0..width {
                let si = x * pixel_stride;
                let di = x * 4;
                drow[di] = srow[si];
                drow[di + 1] = srow[si + 1];
                drow[di + 2] = srow[si + 2];
                drow[di + 3] = srow[si + 3];
            }
        }
    }
    true
}

/// Bit-identical replacement for Kotlin `TilePack.pack`: packs `dw x dh` packed ARGB pixels
/// (`0xAARRGGBB`) into `out_chw` at `(pad_x, pad_y)` of a `size x size` CHW tensor.
pub fn pack_argb_to_chw(
    pixels: &[u32],
    dw: usize,
    dh: usize,
    pad_x: usize,
    pad_y: usize,
    size: usize,
    out_chw: &mut [f32],
) -> bool {
    let plane = match size.checked_mul(size) {
        Some(p) if p > 0 => p,
        _ => return false,
    };
    if dw == 0 || dh == 0 || pad_x + dw > size || pad_y + dh > size {
        return false;
    }
    if pixels.len() < dw * dh || out_chw.len() < 3 * plane {
        return false;
    }

    let (plane_r, rest) = out_chw.split_at_mut(plane);
    let (plane_g, plane_b) = rest.split_at_mut(plane);

    for y in 0..dh {
        let src_row = &pixels[y * dw..(y + 1) * dw];
        let dst_off = (y + pad_y) * size + pad_x;
        let dr = &mut plane_r[dst_off..dst_off + dw];
        let dg = &mut plane_g[dst_off..dst_off + dw];
        let db = &mut plane_b[dst_off..dst_off + dw];

        #[cfg(target_arch = "aarch64")]
        unsafe {
            pack_argb_row_neon(src_row, dw, dr, dg, db);
            continue;
        }

        #[cfg(not(target_arch = "aarch64"))]
        pack_argb_row_fast(src_row, dw, dr, dg, db);
    }
    true
}

#[inline]
fn pack_argb_row_fast(src_row: &[u32], dw: usize, dr: &mut [f32], dg: &mut [f32], db: &mut [f32]) {
    let chunks = dw / 8;
    for c in 0..chunks {
        let base = c * 8;
        let p0 = src_row[base];
        let p1 = src_row[base + 1];
        let p2 = src_row[base + 2];
        let p3 = src_row[base + 3];
        let p4 = src_row[base + 4];
        let p5 = src_row[base + 5];
        let p6 = src_row[base + 6];
        let p7 = src_row[base + 7];

        dr[base] = (((p0 >> 16) & 0xFF) as f32) * INV_255;
        dr[base + 1] = (((p1 >> 16) & 0xFF) as f32) * INV_255;
        dr[base + 2] = (((p2 >> 16) & 0xFF) as f32) * INV_255;
        dr[base + 3] = (((p3 >> 16) & 0xFF) as f32) * INV_255;
        dr[base + 4] = (((p4 >> 16) & 0xFF) as f32) * INV_255;
        dr[base + 5] = (((p5 >> 16) & 0xFF) as f32) * INV_255;
        dr[base + 6] = (((p6 >> 16) & 0xFF) as f32) * INV_255;
        dr[base + 7] = (((p7 >> 16) & 0xFF) as f32) * INV_255;

        dg[base] = (((p0 >> 8) & 0xFF) as f32) * INV_255;
        dg[base + 1] = (((p1 >> 8) & 0xFF) as f32) * INV_255;
        dg[base + 2] = (((p2 >> 8) & 0xFF) as f32) * INV_255;
        dg[base + 3] = (((p3 >> 8) & 0xFF) as f32) * INV_255;
        dg[base + 4] = (((p4 >> 8) & 0xFF) as f32) * INV_255;
        dg[base + 5] = (((p5 >> 8) & 0xFF) as f32) * INV_255;
        dg[base + 6] = (((p6 >> 8) & 0xFF) as f32) * INV_255;
        dg[base + 7] = (((p7 >> 8) & 0xFF) as f32) * INV_255;

        db[base] = ((p0 & 0xFF) as f32) * INV_255;
        db[base + 1] = ((p1 & 0xFF) as f32) * INV_255;
        db[base + 2] = ((p2 & 0xFF) as f32) * INV_255;
        db[base + 3] = ((p3 & 0xFF) as f32) * INV_255;
        db[base + 4] = ((p4 & 0xFF) as f32) * INV_255;
        db[base + 5] = ((p5 & 0xFF) as f32) * INV_255;
        db[base + 6] = ((p6 & 0xFF) as f32) * INV_255;
        db[base + 7] = ((p7 & 0xFF) as f32) * INV_255;
    }
    for x in (chunks * 8)..dw {
        let px = src_row[x];
        dr[x] = (((px >> 16) & 0xFF) as f32) * INV_255;
        dg[x] = (((px >> 8) & 0xFF) as f32) * INV_255;
        db[x] = ((px & 0xFF) as f32) * INV_255;
    }
}

#[cfg(target_arch = "aarch64")]
#[target_feature(enable = "neon")]
unsafe fn pack_argb_row_neon(
    src_row: &[u32],
    dw: usize,
    dr: &mut [f32],
    dg: &mut [f32],
    db: &mut [f32],
) {
    use std::arch::aarch64::*;
    let inv = vdupq_n_f32(INV_255);
    let mut x = 0usize;

    #[inline(always)]
    unsafe fn store_ch16(ch: uint8x16_t, inv: float32x4_t, dst: *mut f32) {
        let lo16 = vmovl_u8(vget_low_u8(ch));
        let hi16 = vmovl_u8(vget_high_u8(ch));
        vst1q_f32(dst, vmulq_f32(vcvtq_f32_u32(vmovl_u16(vget_low_u16(lo16))), inv));
        vst1q_f32(dst.add(4), vmulq_f32(vcvtq_f32_u32(vmovl_u16(vget_high_u16(lo16))), inv));
        vst1q_f32(dst.add(8), vmulq_f32(vcvtq_f32_u32(vmovl_u16(vget_low_u16(hi16))), inv));
        vst1q_f32(dst.add(12), vmulq_f32(vcvtq_f32_u32(vmovl_u16(vget_high_u16(hi16))), inv));
    }

    while x + 16 <= dw {
        // Little-endian u32 `0xAARRGGBB` in memory is `[B, G, R, A]`.
        let bgra = vld4q_u8(src_row.as_ptr().add(x) as *const u8);
        store_ch16(bgra.2, inv, dr.as_mut_ptr().add(x));
        store_ch16(bgra.1, inv, dg.as_mut_ptr().add(x));
        store_ch16(bgra.0, inv, db.as_mut_ptr().add(x));
        x += 16;
    }
    if x < dw {
        pack_argb_row_fast(&src_row[x..], dw - x, &mut dr[x..], &mut dg[x..], &mut db[x..]);
    }
}

/// Fused crop/scale + ARGB cache fill + CHW float32 tensor pack directly from raw RGBA_8888
/// bytes (Android `Bitmap` locked pixels or `ImageReader` direct plane).
///
/// - When `rw == dw && rh == dh` (the 3.5.9/3.6.0 live 320x320 square fast path): zero scaling,
///   ARM64 NEON `vld4q_u8` 16-pixel-per-iteration deinterleave + float convert + planar store!
/// - When `rw != dw || rh != dh`: fast 8-bit fixed-point bilinear resize fused directly into
///   `out_argb` and `out_chw` (zero `Canvas.drawBitmap`, zero `Bitmap.getPixels`).
#[allow(clippy::too_many_arguments)]
pub fn pack_rgba_crop_to_chw(
    rgba: &[u8],
    src_w: usize,
    src_h: usize,
    src_stride: usize,
    rx0: usize,
    ry0: usize,
    rw: usize,
    rh: usize,
    dw: usize,
    dh: usize,
    pad_x: usize,
    pad_y: usize,
    size: usize,
    out_chw: &mut [f32],
    out_argb: &mut [u32],
) -> bool {
    let plane = match size.checked_mul(size) {
        Some(p) if p > 0 => p,
        _ => return false,
    };
    if dw == 0 || dh == 0 || rw == 0 || rh == 0 || dw > 1024 {
        return false;
    }
    if rx0 + rw > src_w || ry0 + rh > src_h || pad_x + dw > size || pad_y + dh > size {
        return false;
    }
    if src_stride < src_w * 4 || rgba.len() < (ry0 + rh - 1) * src_stride + (rx0 + rw) * 4 {
        return false;
    }
    if out_chw.len() < 3 * plane || out_argb.len() < dw * dh {
        return false;
    }

    let (plane_r, rest) = out_chw.split_at_mut(plane);
    let (plane_g, plane_b) = rest.split_at_mut(plane);

    if rw == dw && rh == dh {
        for y in 0..dh {
            let srow = &rgba[(ry0 + y) * src_stride + rx0 * 4..];
            let dargb = &mut out_argb[y * dw..(y + 1) * dw];
            let dst_off = (y + pad_y) * size + pad_x;
            let dr = &mut plane_r[dst_off..dst_off + dw];
            let dg = &mut plane_g[dst_off..dst_off + dw];
            let db = &mut plane_b[dst_off..dst_off + dw];
            pack_rgba_row_1to1(srow, dw, dr, dg, db, dargb);
        }
        return true;
    }

    // Fused fixed-point bilinear resize (matches Android FILTER_BITMAP_FLAG pixel centers).
    let mut x0_lut = [0usize; 1024];
    let mut x1_lut = [0usize; 1024];
    let mut xf_lut = [0u32; 1024];
    let scale_x = rw as f32 / dw as f32;
    let scale_y = rh as f32 / dh as f32;
    let max_x = rw - 1;
    let max_y = rh - 1;

    for x in 0..dw {
        let sx = ((x as f32 + 0.5) * scale_x - 0.5).clamp(0.0, max_x as f32);
        let ix0 = sx as usize;
        let ix1 = (ix0 + 1).min(max_x);
        let frac = ((sx - ix0 as f32) * 256.0 + 0.5) as u32;
        x0_lut[x] = (rx0 + ix0) * 4;
        x1_lut[x] = (rx0 + ix1) * 4;
        xf_lut[x] = frac.min(256);
    }

    for y in 0..dh {
        let sy = ((y as f32 + 0.5) * scale_y - 0.5).clamp(0.0, max_y as f32);
        let iy0 = sy as usize;
        let iy1 = (iy0 + 1).min(max_y);
        let fy = (((sy - iy0 as f32) * 256.0 + 0.5) as u32).min(256);
        let inv_fy = 256 - fy;

        let row0 = &rgba[(ry0 + iy0) * src_stride..];
        let row1 = &rgba[(ry0 + iy1) * src_stride..];
        let dargb = &mut out_argb[y * dw..(y + 1) * dw];
        let dst_off = (y + pad_y) * size + pad_x;
        let dr = &mut plane_r[dst_off..dst_off + dw];
        let dg = &mut plane_g[dst_off..dst_off + dw];
        let db = &mut plane_b[dst_off..dst_off + dw];

        for x in 0..dw {
            let o0 = x0_lut[x];
            let o1 = x1_lut[x];
            let fx = xf_lut[x];
            let inv_fx = 256 - fx;

            let w00 = inv_fx * inv_fy;
            let w01 = fx * inv_fy;
            let w10 = inv_fx * fy;
            let w11 = fx * fy;

            let r = ((row0[o0] as u32 * w00
                + row0[o1] as u32 * w01
                + row1[o0] as u32 * w10
                + row1[o1] as u32 * w11
                + 32768)
                >> 16) as u8;
            let g = ((row0[o0 + 1] as u32 * w00
                + row0[o1 + 1] as u32 * w01
                + row1[o0 + 1] as u32 * w10
                + row1[o1 + 1] as u32 * w11
                + 32768)
                >> 16) as u8;
            let b = ((row0[o0 + 2] as u32 * w00
                + row0[o1 + 2] as u32 * w01
                + row1[o0 + 2] as u32 * w10
                + row1[o1 + 2] as u32 * w11
                + 32768)
                >> 16) as u8;

            dargb[x] = 0xFF00_0000u32 | ((r as u32) << 16) | ((g as u32) << 8) | (b as u32);
            dr[x] = NORM_LUT[r as usize];
            dg[x] = NORM_LUT[g as usize];
            db[x] = NORM_LUT[b as usize];
        }
    }
    true
}

#[inline]
fn pack_rgba_row_1to1(
    srow: &[u8],
    dw: usize,
    dr: &mut [f32],
    dg: &mut [f32],
    db: &mut [f32],
    dargb: &mut [u32],
) {
    #[cfg(target_arch = "aarch64")]
    unsafe {
        pack_rgba_row_1to1_neon(srow, dw, dr, dg, db, dargb);
        return;
    }

    #[cfg(not(target_arch = "aarch64"))]
    pack_rgba_row_1to1_scalar(srow, dw, dr, dg, db, dargb);
}

#[inline]
fn pack_rgba_row_1to1_scalar(
    srow: &[u8],
    dw: usize,
    dr: &mut [f32],
    dg: &mut [f32],
    db: &mut [f32],
    dargb: &mut [u32],
) {
    let chunks = dw / 4;
    for c in 0..chunks {
        let x = c * 4;
        let s = x * 4;

        let r0 = srow[s];
        let g0 = srow[s + 1];
        let b0 = srow[s + 2];
        let r1 = srow[s + 4];
        let g1 = srow[s + 5];
        let b1 = srow[s + 6];
        let r2 = srow[s + 8];
        let g2 = srow[s + 9];
        let b2 = srow[s + 10];
        let r3 = srow[s + 12];
        let g3 = srow[s + 13];
        let b3 = srow[s + 14];

        dargb[x] = 0xFF00_0000 | ((r0 as u32) << 16) | ((g0 as u32) << 8) | (b0 as u32);
        dargb[x + 1] = 0xFF00_0000 | ((r1 as u32) << 16) | ((g1 as u32) << 8) | (b1 as u32);
        dargb[x + 2] = 0xFF00_0000 | ((r2 as u32) << 16) | ((g2 as u32) << 8) | (b2 as u32);
        dargb[x + 3] = 0xFF00_0000 | ((r3 as u32) << 16) | ((g3 as u32) << 8) | (b3 as u32);

        dr[x] = NORM_LUT[r0 as usize];
        dr[x + 1] = NORM_LUT[r1 as usize];
        dr[x + 2] = NORM_LUT[r2 as usize];
        dr[x + 3] = NORM_LUT[r3 as usize];

        dg[x] = NORM_LUT[g0 as usize];
        dg[x + 1] = NORM_LUT[g1 as usize];
        dg[x + 2] = NORM_LUT[g2 as usize];
        dg[x + 3] = NORM_LUT[g3 as usize];

        db[x] = NORM_LUT[b0 as usize];
        db[x + 1] = NORM_LUT[b1 as usize];
        db[x + 2] = NORM_LUT[b2 as usize];
        db[x + 3] = NORM_LUT[b3 as usize];
    }
    for x in (chunks * 4)..dw {
        let s = x * 4;
        let r = srow[s];
        let g = srow[s + 1];
        let b = srow[s + 2];
        dargb[x] = 0xFF00_0000 | ((r as u32) << 16) | ((g as u32) << 8) | (b as u32);
        dr[x] = NORM_LUT[r as usize];
        dg[x] = NORM_LUT[g as usize];
        db[x] = NORM_LUT[b as usize];
    }
}

#[cfg(target_arch = "aarch64")]
#[target_feature(enable = "neon")]
unsafe fn pack_rgba_row_1to1_neon(
    srow: &[u8],
    dw: usize,
    dr: &mut [f32],
    dg: &mut [f32],
    db: &mut [f32],
    dargb: &mut [u32],
) {
    use std::arch::aarch64::*;

    let inv = vdupq_n_f32(INV_255);
    let alpha_ff = vdupq_n_u8(0xFF);
    let mut x = 0usize;

    #[inline(always)]
    unsafe fn store_channel_16(ch: uint8x16_t, inv: float32x4_t, dst: *mut f32) {
        let lo16 = vmovl_u8(vget_low_u8(ch));
        let hi16 = vmovl_u8(vget_high_u8(ch));

        let f0 = vmulq_f32(vcvtq_f32_u32(vmovl_u16(vget_low_u16(lo16))), inv);
        let f1 = vmulq_f32(vcvtq_f32_u32(vmovl_u16(vget_high_u16(lo16))), inv);
        let f2 = vmulq_f32(vcvtq_f32_u32(vmovl_u16(vget_low_u16(hi16))), inv);
        let f3 = vmulq_f32(vcvtq_f32_u32(vmovl_u16(vget_high_u16(hi16))), inv);

        vst1q_f32(dst, f0);
        vst1q_f32(dst.add(4), f1);
        vst1q_f32(dst.add(8), f2);
        vst1q_f32(dst.add(12), f3);
    }

    while x + 16 <= dw {
        // Hardware 4-way deinterleave: 64 bytes -> 4x 16-byte planar R, G, B, A registers.
        let rgba = vld4q_u8(srow.as_ptr().add(x * 4));
        store_channel_16(rgba.0, inv, dr.as_mut_ptr().add(x));
        store_channel_16(rgba.1, inv, dg.as_mut_ptr().add(x));
        store_channel_16(rgba.2, inv, db.as_mut_ptr().add(x));

        // Little-endian u32 `0xFFRRGGBB` has bytes `[B, G, R, 0xFF]`.
        let bgra = uint8x16x4_t(rgba.2, rgba.1, rgba.0, alpha_ff);
        vst4q_u8(dargb.as_mut_ptr().add(x) as *mut u8, bgra);

        x += 16;
    }

    if x < dw {
        pack_rgba_row_1to1_scalar(
            &srow[x * 4..],
            dw - x,
            &mut dr[x..],
            &mut dg[x..],
            &mut db[x..],
            &mut dargb[x..],
        );
    }
}

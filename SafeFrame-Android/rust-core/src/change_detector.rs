//! Tier 0 Temporal Change Detector, zero-copy `blackShare` & `ringSignature` bitmap samplers,
//! and `ScrollEstimator` in Rust.
//!
//! Eliminates `Canvas.drawBitmap`, `lowResBitmap.getPixels`, and 60x per-plate `Bitmap.getPixel`
//! JNI calls on Android by reading locked `RGBA_8888` bitmap bytes directly in native memory.

use crate::detector_post::iou;

pub const LOW_RES_W: usize = 64;
pub const LOW_RES_H: usize = 36;
pub const TOTAL_PIXELS: usize = LOW_RES_W * LOW_RES_H;
pub const BLOCK_COLS: usize = 8;
pub const BLOCK_ROWS: usize = 8;
pub const BLOCK_COUNT: usize = BLOCK_COLS * BLOCK_ROWS;
pub const LANES: usize = 11; // GridRegions.COUNT
pub const BLANK_LUMA_SPREAD: i32 = 3;
pub const MIN_REGION_PIXELS: i32 = 4;
pub const LIFT_COOLDOWN_FRAMES: u8 = 3;
pub const LIFT_COOLDOWN_MS: i64 = 550;

pub const PLATE_LUMA: i32 = 16;
pub const RING_GAP: f32 = 0.012;
const PLATE_EDGE_SLACK: f32 = 0.008;

/// Evaluation result returned in a single JNI call with zero object allocation.
#[derive(Debug, Clone, Copy, Default)]
pub struct ChangeResult {
    pub changed: bool,
    pub last_score: f32,
    pub last_frame_changed_strongly: bool,
    pub last_frame_blank: bool,
    pub last_changed_share: f32,
    pub last_strong_changed_share: f32,
    pub last_strong_changed_rows: i32,
    pub last_strong_block_mask: i64,
    pub consecutive_static_frames: i32,
}

pub struct NativeChangeDetector {
    pub low_res_w: usize,
    pub low_res_h: usize,
    pub total_pixels: usize,
    pub change_threshold: f32,
    pub skip_threshold: f32,

    previous_luma: Vec<u8>,
    has_prev: bool,
    current_luma: Vec<u8>,

    block_col_of: Vec<usize>,
    block_row_base: Vec<usize>,
    block_pixels: [i32; BLOCK_COUNT],
    block_open: [i32; BLOCK_COUNT],

    exempt: Vec<u8>,
    prev_exempt: Vec<u8>,
    lifted_frames: Vec<u8>,
    lifted_until_ms: Vec<i64>,
    any_exempt: bool,
    any_lifted: bool,

    lane_key: Vec<Vec<u8>>,
    lane_key_valid: [bool; LANES],

    pub state: ChangeResult,
}

impl NativeChangeDetector {
    pub fn new(low_res_w: usize, low_res_h: usize, change_threshold: f32, skip_threshold: f32) -> Self {
        let total = low_res_w * low_res_h;
        let block_col_of: Vec<usize> = (0..low_res_w).map(|x| x * BLOCK_COLS / low_res_w).collect();
        let block_row_base: Vec<usize> = (0..low_res_h)
            .map(|y| (y * BLOCK_ROWS / low_res_h) * BLOCK_COLS)
            .collect();
        let mut block_pixels = [0i32; BLOCK_COUNT];
        for row in 0..low_res_h {
            for col in 0..low_res_w {
                block_pixels[block_row_base[row] + block_col_of[col]] += 1;
            }
        }
        Self {
            low_res_w,
            low_res_h,
            total_pixels: total,
            change_threshold,
            skip_threshold,
            previous_luma: vec![0u8; total],
            has_prev: false,
            current_luma: vec![0u8; total],
            block_col_of,
            block_row_base,
            block_pixels,
            block_open: block_pixels,
            exempt: vec![0u8; total],
            prev_exempt: vec![0u8; total],
            lifted_frames: vec![0u8; total],
            lifted_until_ms: vec![0i64; total],
            any_exempt: false,
            any_lifted: false,
            lane_key: (0..LANES).map(|_| vec![0u8; total]).collect(),
            lane_key_valid: [false; LANES],
            state: ChangeResult::default(),
        }
    }

    pub fn set_exempt_regions(&mut self, regions: Option<&[f32]>, now_ms: i64) {
        let had_exempt = self.any_exempt;
        if had_exempt {
            self.prev_exempt.copy_from_slice(&self.exempt);
        }
        self.exempt.fill(0);
        self.block_open = self.block_pixels;
        self.any_exempt = false;

        if let Some(regs) = regions {
            let mut k = 0usize;
            let w_f = self.low_res_w as f32;
            let h_f = self.low_res_h as f32;
            let max_x = (self.low_res_w as i32) - 1;
            let max_y = (self.low_res_h as i32) - 1;
            while k + 3 < regs.len() {
                let x0 = ((regs[k] * w_f) as i32 - 1).max(0);
                let y0 = ((regs[k + 1] * h_f) as i32 - 1).max(0);
                let x1 = ((regs[k + 2] * w_f) as i32 + 1).min(max_x);
                let y1 = ((regs[k + 3] * h_f) as i32 + 1).min(max_y);
                for y in y0..=y1 {
                    let yu = y as usize;
                    let rb = self.block_row_base[yu];
                    let row_off = yu * self.low_res_w;
                    for x in x0..=x1 {
                        let xu = x as usize;
                        let i = row_off + xu;
                        if self.exempt[i] == 0 {
                            self.exempt[i] = 1;
                            self.block_open[rb + self.block_col_of[xu]] -= 1;
                            self.any_exempt = true;
                        }
                    }
                }
                k += 4;
            }
        }

        if had_exempt {
            let expires = now_ms + LIFT_COOLDOWN_MS;
            let w = self.low_res_w;
            let h = self.low_res_h;
            for y in 0..h {
                let row_base = y * w;
                for x in 0..w {
                    let i = row_base + x;
                    if self.prev_exempt[i] != 0 && self.exempt[i] == 0 {
                        let y_min = y.saturating_sub(1);
                        let y_max = (y + 1).min(h - 1);
                        let x_min = x.saturating_sub(1);
                        let x_max = (x + 1).min(w - 1);
                        for ny in y_min..=y_max {
                            let n_row = ny * w;
                            for nx in x_min..=x_max {
                                let ni = n_row + nx;
                                self.lifted_frames[ni] = LIFT_COOLDOWN_FRAMES;
                                self.lifted_until_ms[ni] = expires;
                            }
                        }
                        self.any_lifted = true;
                    }
                }
            }
        }
    }

    /// Exact port of `ChangeDetector.evaluatePixels(IntArray)` (ARGB pixels).
    pub fn evaluate_argb_pixels(&mut self, pixels: &[u32], now_ms: i64) -> ChangeResult {
        if pixels.len() < self.total_pixels {
            return self.state;
        }
        for i in 0..self.total_pixels {
            let px = pixels[i];
            let r = ((px >> 16) & 0xFF) as i32;
            let g = ((px >> 8) & 0xFF) as i32;
            let b = (px & 0xFF) as i32;
            self.current_luma[i] = ((306 * r + 601 * g + 117 * b) >> 10) as u8;
        }
        self.score_current_luma(now_ms)
    }

    /// Fused zero-copy downscale + BT.601 luma extraction directly from Android `RGBA_8888`
    /// Bitmap memory (eliminates `Canvas.drawBitmap` + `Bitmap.getPixels`).
    pub fn evaluate_rgba_bitmap(
        &mut self,
        rgba: &[u8],
        src_w: usize,
        src_h: usize,
        src_stride: usize,
        now_ms: i64,
    ) -> ChangeResult {
        if src_w == 0 || src_h == 0 || src_stride < src_w * 4 {
            return self.state;
        }
        let need = (src_h - 1) * src_stride + src_w * 4;
        if rgba.len() < need {
            return self.state;
        }

        let dst_w = self.low_res_w;
        let dst_h = self.low_res_h;

        if src_w == dst_w && src_h == dst_h {
            for y in 0..dst_h {
                let row = &rgba[y * src_stride..];
                let out = &mut self.current_luma[y * dst_w..(y + 1) * dst_w];
                for x in 0..dst_w {
                    let s = x * 4;
                    let r = row[s] as i32;
                    let g = row[s + 1] as i32;
                    let b = row[s + 2] as i32;
                    out[x] = ((306 * r + 601 * g + 117 * b) >> 10) as u8;
                }
            }
        } else {
            // Fast 2x2 sub-cell box filter per output pixel (anti-aliased, 4 samples per cell,
            // matches Skia FILTER_BITMAP_FLAG smoothness at ~5x lower cost).
            for dy in 0..dst_h {
                let sy0 = ((dy * 4 + 1) * src_h / (dst_h * 4)).min(src_h - 1);
                let sy1 = ((dy * 4 + 3) * src_h / (dst_h * 4)).min(src_h - 1);
                let row0 = &rgba[sy0 * src_stride..];
                let row1 = &rgba[sy1 * src_stride..];
                let out = &mut self.current_luma[dy * dst_w..(dy + 1) * dst_w];
                for dx in 0..dst_w {
                    let sx0 = (((dx * 4 + 1) * src_w / (dst_w * 4)).min(src_w - 1)) * 4;
                    let sx1 = (((dx * 4 + 3) * src_w / (dst_w * 4)).min(src_w - 1)) * 4;
                    let r = (row0[sx0] as i32 + row0[sx1] as i32 + row1[sx0] as i32 + row1[sx1] as i32 + 2) >> 2;
                    let g = (row0[sx0 + 1] as i32 + row0[sx1 + 1] as i32 + row1[sx0 + 1] as i32 + row1[sx1 + 1] as i32 + 2) >> 2;
                    let b = (row0[sx0 + 2] as i32 + row0[sx1 + 2] as i32 + row1[sx0 + 2] as i32 + row1[sx1 + 2] as i32 + 2) >> 2;
                    out[dx] = ((306 * r + 601 * g + 117 * b) >> 10) as u8;
                }
            }
        }
        self.score_current_luma(now_ms)
    }

    fn score_current_luma(&mut self, now_ms: i64) -> ChangeResult {
        let skip_exempt = self.any_exempt;
        let track_lifted = self.any_lifted;

        let mut block_sums = [0i64; BLOCK_COUNT];
        let mut motion_block_sums = [0i64; BLOCK_COUNT];
        let mut motion_block_open = [0i32; BLOCK_COUNT];

        let mut min_luma = 255i32;
        let mut max_luma = 0i32;
        let mut still_any_lifted = false;

        let w = self.low_res_w;
        let h = self.low_res_h;

        if !self.has_prev {
            for &yv in &self.current_luma {
                let y = yv as i32;
                if y < min_luma { min_luma = y; }
                if y > max_luma { max_luma = y; }
            }
            if track_lifted {
                for i in 0..self.total_pixels {
                    let lf = self.lifted_frames[i];
                    let active = self.lifted_until_ms[i] > now_ms;
                    if lf > 0 || active {
                        if lf > 0 { self.lifted_frames[i] = lf - 1; }
                        if lf > 1 || active { still_any_lifted = true; }
                    }
                }
                self.any_lifted = still_any_lifted;
            }
            self.previous_luma.copy_from_slice(&self.current_luma);
            self.has_prev = true;
            self.state = ChangeResult {
                changed: true,
                last_score: 100.0,
                last_frame_changed_strongly: true,
                last_frame_blank: (max_luma - min_luma) <= BLANK_LUMA_SPREAD,
                // A full first scan is required, but without a baseline it is not motion/cut.
                last_changed_share: 0.0,
                last_strong_changed_share: 0.0,
                last_strong_changed_rows: 0,
                last_strong_block_mask: 0,
                consecutive_static_frames: 0,
            };
            return self.state;
        }

        // Fast path: no exempt plates and no lifted cooldown (most frames on clean screens).
        if !skip_exempt && !track_lifted {
            let mut i = 0usize;
            for row in 0..h {
                let rb = self.block_row_base[row];
                for col in 0..w {
                    let y = self.current_luma[i] as i32;
                    if y < min_luma { min_luma = y; }
                    if y > max_luma { max_luma = y; }
                    let diff = (y - self.previous_luma[i] as i32).abs() as i64;
                    block_sums[rb + self.block_col_of[col]] += diff;
                    i += 1;
                }
            }
        } else {
            let mut i = 0usize;
            for row in 0..h {
                let rb = self.block_row_base[row];
                for col in 0..w {
                    let y = self.current_luma[i] as i32;
                    if y < min_luma { min_luma = y; }
                    if y > max_luma { max_luma = y; }
                    let is_ex = skip_exempt && self.exempt[i] != 0;
                    let mut is_lifted = false;
                    if track_lifted {
                        let lf = self.lifted_frames[i];
                        let active_time = self.lifted_until_ms[i] > now_ms;
                        if lf > 0 || active_time {
                            is_lifted = true;
                            if lf > 0 { self.lifted_frames[i] = lf - 1; }
                            if lf > 1 || active_time { still_any_lifted = true; }
                        }
                    }
                    if !is_ex {
                        let idx = rb + self.block_col_of[col];
                        let diff = (y - self.previous_luma[i] as i32).abs() as i64;
                        block_sums[idx] += diff;
                        if track_lifted && !is_lifted {
                            motion_block_sums[idx] += diff;
                            motion_block_open[idx] += 1;
                        }
                    }
                    i += 1;
                }
            }
            if track_lifted {
                self.any_lifted = still_any_lifted;
            }
        }

        let blank = (max_luma - min_luma) <= BLANK_LUMA_SPREAD;
        let pixels_per_block = (self.total_pixels / BLOCK_COUNT) as f32;
        let mut max_delta = 0.0f32;
        let mut motion_open_blocks = 0i32;
        let mut changed_blocks = 0i32;
        let mut strong_changed_blocks = 0i32;
        let mut strong_rows_mask = 0u32;
        let mut strong_mask = 0u64;

        for b in 0..BLOCK_COUNT {
            let delta = if !skip_exempt {
                block_sums[b] as f32 / pixels_per_block
            } else {
                let open = self.block_open[b];
                if open <= 0 {
                    continue;
                }
                block_sums[b] as f32 / (pixels_per_block * open as f32 / self.block_pixels[b] as f32)
            };
            if delta > max_delta {
                max_delta = delta;
            }

            let motion_delta = if !track_lifted {
                delta
            } else {
                let m_open = motion_block_open[b];
                if m_open <= 0 {
                    continue;
                }
                motion_block_sums[b] as f32 / (pixels_per_block * m_open as f32 / self.block_pixels[b] as f32)
            };
            motion_open_blocks += 1;
            if motion_delta >= self.change_threshold {
                changed_blocks += 1;
            }
            if motion_delta >= self.skip_threshold {
                strong_changed_blocks += 1;
                strong_rows_mask |= 1u32 << (b / BLOCK_COLS);
                strong_mask |= 1u64 << b;
            }
        }

        self.previous_luma.copy_from_slice(&self.current_luma);
        let changed = max_delta >= self.change_threshold;
        let static_frames = if changed { 0 } else { self.state.consecutive_static_frames + 1 };

        self.state = ChangeResult {
            changed,
            last_score: max_delta,
            last_frame_changed_strongly: max_delta >= self.skip_threshold,
            last_frame_blank: blank,
            last_changed_share: if motion_open_blocks == 0 {
                0.0
            } else {
                changed_blocks as f32 / motion_open_blocks as f32
            },
            last_strong_changed_share: if motion_open_blocks == 0 {
                0.0
            } else {
                strong_changed_blocks as f32 / motion_open_blocks as f32
            },
            last_strong_changed_rows: strong_rows_mask.count_ones() as i32,
            last_strong_block_mask: strong_mask as i64,
            consecutive_static_frames: static_frames,
        };
        self.state
    }

    pub fn mark_analysed(&mut self, lane: usize) {
        if !self.has_prev || lane >= LANES {
            return;
        }
        self.lane_key[lane].copy_from_slice(&self.previous_luma);
        self.lane_key_valid[lane] = true;
    }

    pub fn invalidate_lanes(&mut self) {
        self.lane_key_valid.fill(false);
    }

    pub fn changed_since(&self, lane: usize, l: f32, t: f32, r: f32, b: f32) -> bool {
        if !self.has_prev || lane >= LANES || !self.lane_key_valid[lane] {
            return true;
        }
        let w = self.low_res_w;
        let h = self.low_res_h;
        let x0 = ((l * w as f32) as i32 - 1).max(0) as usize;
        let y0 = ((t * h as f32) as i32 - 1).max(0) as usize;
        let x1 = ((r * w as f32).ceil() as i32 + 1).min(w as i32).max(0) as usize;
        let y1 = ((b * h as f32).ceil() as i32 + 1).min(h as i32).max(0) as usize;
        if x1 <= x0 || y1 <= y0 {
            return true;
        }

        let mut sums = [0i64; BLOCK_COUNT];
        let mut counts = [0i32; BLOCK_COUNT];
        let key = &self.lane_key[lane];
        let skip_exempt = self.any_exempt;

        for y in y0..y1 {
            let rb = self.block_row_base[y];
            let mut i = y * w + x0;
            for x in x0..x1 {
                if !(skip_exempt && self.exempt[i] != 0) {
                    let idx = rb + self.block_col_of[x];
                    sums[idx] += (self.previous_luma[i] as i32 - key[i] as i32).abs() as i64;
                    counts[idx] += 1;
                }
                i += 1;
            }
        }

        let mut scored = false;
        for k in 0..BLOCK_COUNT {
            let n = counts[k];
            if n < MIN_REGION_PIXELS {
                continue;
            }
            scored = true;
            if (sums[k] as f32 / n as f32) >= self.skip_threshold {
                return true;
            }
        }
        !scored
    }

    pub fn reset(&mut self) {
        self.lane_key_valid.fill(false);
        self.lifted_frames.fill(0);
        self.lifted_until_ms.fill(0);
        self.any_lifted = false;
        self.has_prev = false;
        self.state = ChangeResult::default();
    }
}

#[inline(always)]
fn rgba_luma_at(rgba: &[u8], stride: usize, x: usize, y: usize) -> i32 {
    let o = y * stride + x * 4;
    (77 * rgba[o] as i32 + 150 * rgba[o + 1] as i32 + 29 * rgba[o + 2] as i32) >> 8
}

/// Zero-copy replacement for `SafetyCascadeEngine.blackShare` (eliminates 36x `Bitmap.getPixel`).
pub fn black_share_rgba(
    rgba: &[u8],
    w: i32,
    h: i32,
    stride: usize,
    left: f32,
    top: f32,
    right: f32,
    bottom: f32,
) -> f32 {
    if w <= 1 || h <= 1 || stride < (w as usize) * 4 {
        return 0.0;
    }
    let x0 = ((left * w as f32) as i32).clamp(0, w - 1);
    let x1 = ((right * w as f32) as i32).clamp(x0 + 1, w);
    let y0 = ((top * h as f32) as i32).clamp(0, h - 1);
    let y1 = ((bottom * h as f32) as i32).clamp(y0 + 1, h);
    let mut black = 0i32;
    for j in 0..6 {
        let y = (y0 + ((2 * j + 1) * (y1 - y0)) / 12) as usize;
        for i in 0..6 {
            let x = (x0 + ((2 * i + 1) * (x1 - x0)) / 12) as usize;
            if rgba_luma_at(rgba, stride, x, y) <= PLATE_LUMA {
                black += 1;
            }
        }
    }
    black as f32 / 36.0
}

fn inside_any_plate(regions: &[f32], x: f32, y: f32) -> bool {
    let mut k = 0usize;
    while k + 3 < regions.len() {
        if x >= regions[k] - PLATE_EDGE_SLACK
            && x <= regions[k + 2] + PLATE_EDGE_SLACK
            && y >= regions[k + 1] - PLATE_EDGE_SLACK
            && y <= regions[k + 3] + PLATE_EDGE_SLACK
        {
            return true;
        }
        k += 4;
    }
    false
}

fn plate_for(regions: &[f32], bl: f32, bt: f32, br: f32, bb: f32) -> Option<usize> {
    let cx = (bl + br) * 0.5;
    let cy = (bt + bb) * 0.5;
    let mut best: Option<usize> = None;
    let mut best_iou = -1.0f32;
    let mut best_area = f32::MAX;
    let mut k = 0usize;
    while k + 3 < regions.len() {
        let rl = regions[k];
        let rt = regions[k + 1];
        let rr = regions[k + 2];
        let rb = regions[k + 3];
        if cx >= rl && cx <= rr && cy >= rt && cy <= rb {
            let v = iou(rl, rt, rr, rb, bl, bt, br, bb);
            let area = (rr - rl) * (rb - rt);
            if v > best_iou + 1e-6 || ((v - best_iou).abs() <= 1e-6 && area < best_area) {
                best_iou = v;
                best_area = area;
                best = Some(k);
            }
        }
        k += 4;
    }
    best
}

/// Zero-copy replacement for `SafetyCascadeEngine.ringSignature` (eliminates 24x `Bitmap.getPixel`).
#[allow(clippy::too_many_arguments)]
pub fn ring_signature_rgba(
    rgba: &[u8],
    w: i32,
    h: i32,
    stride: usize,
    bl: f32,
    bt: f32,
    br: f32,
    bb: f32,
    regions: &[f32],
    out: &mut [i32],
) -> bool {
    if w <= 0 || h <= 0 || stride < (w as usize) * 4 {
        return false;
    }
    let k = match plate_for(regions, bl, bt, br, bb) {
        Some(idx) => idx,
        None => return false,
    };
    let l = regions[k] - RING_GAP;
    let t = regions[k + 1] - RING_GAP;
    let r = regions[k + 2] + RING_GAP;
    let b = regions[k + 3] + RING_GAP;

    let sample = |x: f32, y: f32| -> i32 {
        if !(0.0..1.0).contains(&x) || !(0.0..1.0).contains(&y) {
            return -1;
        }
        if inside_any_plate(regions, x, y) {
            return -1;
        }
        let ix = ((x * w as f32) as i32).clamp(0, w - 1) as usize;
        let iy = ((y * h as f32) as i32).clamp(0, h - 1) as usize;
        let v = rgba_luma_at(rgba, stride, ix, iy);
        if v <= PLATE_LUMA { -1 } else { v }
    };

    let mut n = 0usize;
    for i in 0..7 {
        if n + 1 >= out.len() {
            break;
        }
        let x = l + (r - l) * (i as f32 + 0.5) / 7.0;
        out[n] = sample(x, t);
        n += 1;
        out[n] = sample(x, b);
        n += 1;
    }
    for i in 0..5 {
        if n + 1 >= out.len() {
            break;
        }
        let y = t + (b - t) * (i as f32 + 0.5) / 5.0;
        out[n] = sample(l, y);
        n += 1;
        out[n] = sample(r, y);
        n += 1;
    }
    while n < out.len() {
        out[n] = -1;
        n += 1;
    }
    true
}

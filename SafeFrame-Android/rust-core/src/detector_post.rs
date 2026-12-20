//! High-speed YOLOv8 anchor decoding (contiguous plane-by-plane SIMD scan), lane merging,
//! greedy NMS, MaskMerge grouping, and PolicyEngine union coverage.
//!
//! Every rule and tie-breaker matches the Kotlin 3.5.9 reference implementation identically.

use crate::skin_edge::{edge_density, halo_for, ratio_and_spread};
use crate::tile_pack::PLANE;
use std::sync::{Mutex, OnceLock};

pub const NUM_ANCHORS: usize = 2100;
pub const NUM_CLASSES: usize = 18;
pub const NUM_CHANNELS: usize = 4 + NUM_CLASSES;
pub const MAX_CANDIDATES: usize = 256;
pub const MAX_FACES: usize = 32;
pub const FACE_THRESHOLD: f32 = 0.25;
pub const FACE_DEDUP_IOU: f32 = 0.5;
pub const PORTRAIT_MAX_SCORE: f32 = 0.55;
pub const LOG_MIN_SCORE: f32 = 0.25;

pub const DETECTED_CLASSES: [i8; 11] = [0, 2, 3, 4, 5, 6, 13, 14, 15, 16, 17];

/// Per-lane native pixel buffer (ARGB `0xFFRRGGBB`) filled during `pack_rgba_crop_to_chw`
/// and read directly by `collect_lane` so `Bitmap.getPixels` and 409 KB `IntArray` copies vanish.
static LANE_PIXELS: OnceLock<[Mutex<Vec<u32>>; 2]> = OnceLock::new();

pub fn lane_pixels(lane: usize) -> Option<&'static Mutex<Vec<u32>>> {
    let lanes = LANE_PIXELS.get_or_init(|| {
        [
            Mutex::new(vec![0u32; PLANE]),
            Mutex::new(vec![0u32; PLANE]),
        ]
    });
    lanes.get(lane)
}

#[inline(always)]
pub fn class_threshold(cls: i32) -> f32 {
    match cls {
        4 | 14 | 6 => 0.30,
        3 | 2 => 0.32,
        0 | 15 => 0.35,
        16 | 17 => 0.38,
        5 => 0.50,
        13 => 0.55,
        _ => 0.35,
    }
}

#[inline(always)]
pub fn is_covered(cls: i32) -> bool {
    matches!(cls, 0 | 15 | 16 | 17)
}

#[inline(always)]
pub fn is_explicit_exposed(cls: i32) -> bool {
    matches!(cls, 4 | 14 | 6)
}

#[inline(always)]
pub fn temporal_part(cls: i32) -> i32 {
    match cls {
        3 | 16 => 1,
        2 | 17 => 2,
        0 | 4 => 3,
        14 => 4,
        6 | 15 => 5,
        5 => 6,
        8 | 13 => 7,
        _ => 100 + cls,
    }
}

#[inline(always)]
pub fn iou(l1: f32, t1: f32, r1: f32, b1: f32, l2: f32, t2: f32, r2: f32, b2: f32) -> f32 {
    let iw = (r1.min(r2) - l1.max(l2)).max(0.0);
    let ih = (b1.min(b2) - t1.max(t2)).max(0.0);
    let inter = iw * ih;
    let union = (r1 - l1).max(0.0) * (b1 - t1).max(0.0) + (r2 - l2).max(0.0) * (b2 - t2).max(0.0) - inter;
    if union <= 0.0 {
        0.0
    } else {
        inter / union
    }
}

/// Output buffers mirroring `CandidateSet` primitive arrays (zero allocation).
pub struct CollectedLane {
    pub cand_count: usize,
    pub score: [f32; MAX_CANDIDATES],
    pub l: [f32; MAX_CANDIDATES],
    pub t: [f32; MAX_CANDIDATES],
    pub r: [f32; MAX_CANDIDATES],
    pub b: [f32; MAX_CANDIDATES],
    pub cls: [i32; MAX_CANDIDATES],
    pub part: [i32; MAX_CANDIDATES],
    pub skin: [f32; MAX_CANDIDATES],
    pub halo_top: [f32; MAX_CANDIDATES],
    pub halo_bottom: [f32; MAX_CANDIDATES],
    pub halo_side: [f32; MAX_CANDIDATES],
    pub spread: [f32; MAX_CANDIDATES],
    pub edge: [f32; MAX_CANDIDATES],
    pub face_count: usize,
    pub face_l: [f32; MAX_FACES],
    pub face_t: [f32; MAX_FACES],
    pub face_r: [f32; MAX_FACES],
    pub face_b: [f32; MAX_FACES],
}

impl Default for CollectedLane {
    fn default() -> Self {
        Self::new()
    }
}

impl CollectedLane {
    pub fn new() -> Self {
        Self {
            cand_count: 0,
            score: [0.0; MAX_CANDIDATES],
            l: [0.0; MAX_CANDIDATES],
            t: [0.0; MAX_CANDIDATES],
            r: [0.0; MAX_CANDIDATES],
            b: [0.0; MAX_CANDIDATES],
            cls: [0; MAX_CANDIDATES],
            part: [0; MAX_CANDIDATES],
            skin: [0.0; MAX_CANDIDATES],
            halo_top: [0.0; MAX_CANDIDATES],
            halo_bottom: [0.0; MAX_CANDIDATES],
            halo_side: [0.0; MAX_CANDIDATES],
            spread: [0.0; MAX_CANDIDATES],
            edge: [0.0; MAX_CANDIDATES],
            face_count: 0,
            face_l: [0.0; MAX_FACES],
            face_t: [0.0; MAX_FACES],
            face_r: [0.0; MAX_FACES],
            face_b: [0.0; MAX_FACES],
        }
    }

    #[inline]
    fn has_face(&self, l: f32, t: f32, r: f32, b: f32, threshold: f32) -> bool {
        for f in 0..self.face_count {
            if iou(self.face_l[f], self.face_t[f], self.face_r[f], self.face_b[f], l, t, r, b) > threshold {
                return true;
            }
        }
        false
    }
}

/// Reused JNI destination scratch, one per model lane. The caller holds this mutex through both
/// `collect_lane` and the Java array copy-back, so a later call can never overwrite a prefix while
/// an earlier call is still publishing it. Only written prefixes are read; `collect_lane` resets
/// both counts on every invocation.
static LANE_COLLECTED: OnceLock<[Mutex<CollectedLane>; 2]> = OnceLock::new();

pub fn lane_collected(lane: usize) -> Option<&'static Mutex<CollectedLane>> {
    let lanes = LANE_COLLECTED.get_or_init(|| {
        [
            Mutex::new(CollectedLane::new()),
            Mutex::new(CollectedLane::new()),
        ]
    });
    lanes.get(lane)
}

/// Decodes raw ONNX `[22][2100]` direct output memory for one tile lane using cache-sequential
/// plane-by-plane scanning + fused skin/spread/edge/halo evaluation.
///
/// Exact semantic match to `PreciseSpatialDetector.collectLane`.
#[allow(clippy::too_many_arguments)]
pub fn collect_lane(
    out: &[f32],
    pixels: &[u32],
    dw: i32,
    dh: i32,
    pad_x: i32,
    pad_y: i32,
    off_x: f32,
    off_y: f32,
    span_x: f32,
    span_y: f32,
    region_w: f32,
    region_h: f32,
    admit_low: bool,
    skin_rule: i32,
    dst: &mut CollectedLane,
) -> bool {
    if out.len() < NUM_CHANNELS * NUM_ANCHORS || dw <= 0 || dh <= 0 {
        return false;
    }
    let stride = dw as usize;
    if pixels.len() < stride.saturating_mul(dh as usize) {
        return false;
    }

    dst.cand_count = 0;
    dst.face_count = 0;

    let inv_dw = 1.0f32 / (dw as f32);
    let inv_dh = 1.0f32 / (dh as f32);
    let pad_xf = pad_x as f32;
    let pad_yf = pad_y as f32;

    let cx_plane = &out[0..NUM_ANCHORS];
    let cy_plane = &out[NUM_ANCHORS..2 * NUM_ANCHORS];
    let w_plane = &out[2 * NUM_ANCHORS..3 * NUM_ANCHORS];
    let h_plane = &out[3 * NUM_ANCHORS..4 * NUM_ANCHORS];

    // Pass 1: faces (cls 1 = FACE_F, cls 12 = FACE_M), contiguous memory scan.
    let face_f_plane = &out[(4 + 1) * NUM_ANCHORS..(4 + 2) * NUM_ANCHORS];
    let face_m_plane = &out[(4 + 12) * NUM_ANCHORS..(4 + 13) * NUM_ANCHORS];
    for col in 0..NUM_ANCHORS {
        let face_score = face_f_plane[col].max(face_m_plane[col]);
        if face_score >= FACE_THRESHOLD && dst.face_count < MAX_FACES {
            let cx = cx_plane[col];
            let cy = cy_plane[col];
            let w = w_plane[col];
            let h = h_plane[col];
            let l = off_x + ((cx - w * 0.5 - pad_xf) * inv_dw).clamp(0.0, 1.0) * span_x;
            let t = off_y + ((cy - h * 0.5 - pad_yf) * inv_dh).clamp(0.0, 1.0) * span_y;
            let r = off_x + ((cx + w * 0.5 - pad_xf) * inv_dw).clamp(0.0, 1.0) * span_x;
            let b = off_y + ((cy + h * 0.5 - pad_yf) * inv_dh).clamp(0.0, 1.0) * span_y;
            if dst.has_face(l, t, r, b, FACE_DEDUP_IOU) {
                continue;
            }
            let fi = dst.face_count;
            dst.face_l[fi] = l;
            dst.face_t[fi] = t;
            dst.face_r[fi] = r;
            dst.face_b[fi] = b;
            dst.face_count = fi + 1;
        }
    }

    // Pass 2: fast floor-pruned plane-by-plane scan over all 11 DETECTED_CLASSES.
    // Every class threshold is >= 0.30 (or >= 0.25 when admit_low); initializing `best_score` to
    // `floor_prev` rejects >99% of background anchors immediately without touching `best_cls`,
    // while preserving exact max & tie-breaking semantics. The final ascending anchor scan below
    // needs no active-index array or sort and keeps the Kotlin cap-replacement order bit-identical.
    let floor_prev = if admit_low {
        f32::from_bits(LOG_MIN_SCORE.to_bits() - 1)
    } else {
        f32::from_bits(0.30f32.to_bits() - 1)
    };
    let mut best_score = [floor_prev; NUM_ANCHORS];
    let mut best_cls = [-1i8; NUM_ANCHORS];

    for &c in &DETECTED_CLASSES {
        let plane = &out[(4 + c as usize) * NUM_ANCHORS..(5 + c as usize) * NUM_ANCHORS];
        for col in 0..NUM_ANCHORS {
            let s = plane[col];
            if s > best_score[col] {
                best_score[col] = s;
                best_cls[col] = c;
            }
        }
    }

    // Precompute per-class admission thresholds.
    let mut min_th = [0.35f32; NUM_CLASSES];
    for c in 0..NUM_CLASSES {
        let base = class_threshold(c as i32);
        min_th[c] = if admit_low { base.min(LOG_MIN_SCORE) } else { base };
    }

    let inv_region_w = 1.0f32 / region_w;
    let inv_region_h = 1.0f32 / region_h;

    for col in 0..NUM_ANCHORS {
        let cls = best_cls[col] as i32;
        if cls < 0 {
            continue;
        }
        let best = best_score[col];
        if best < min_th[cls as usize] {
            continue;
        }

        let cx = cx_plane[col];
        let cy = cy_plane[col];
        let w = w_plane[col];
        let h = h_plane[col];
        let l = off_x + ((cx - w * 0.5 - pad_xf) * inv_dw).clamp(0.0, 1.0) * span_x;
        let t = off_y + ((cy - h * 0.5 - pad_yf) * inv_dh).clamp(0.0, 1.0) * span_y;
        let r = off_x + ((cx + w * 0.5 - pad_xf) * inv_dw).clamp(0.0, 1.0) * span_x;
        let b = off_y + ((cy + h * 0.5 - pad_yf) * inv_dh).clamp(0.0, 1.0) * span_y;

        let sw = (r - l) * inv_region_w;
        let sh = (b - t) * inv_region_h;
        if sw * sh < 0.00010 || sw < 0.009 || sh < 0.009 {
            continue;
        }

        let slot = if dst.cand_count >= MAX_CANDIDATES {
            let mut min_idx = 0usize;
            for i in 1..MAX_CANDIDATES {
                if dst.score[i] < dst.score[min_idx] {
                    min_idx = i;
                }
            }
            if dst.score[min_idx] >= best {
                continue;
            }
            min_idx
        } else {
            let s = dst.cand_count;
            dst.cand_count = s + 1;
            s
        };

        dst.score[slot] = best;
        dst.cls[slot] = cls;
        dst.part[slot] = temporal_part(cls);
        dst.l[slot] = l;
        dst.t[slot] = t;
        dst.r[slot] = r;
        dst.b[slot] = b;

        let x0 = ((cx - w * 0.5 - pad_xf) as i32).clamp(0, dw);
        let y0 = ((cy - h * 0.5 - pad_yf) as i32).clamp(0, dh);
        let x1 = ((cx + w * 0.5 - pad_xf) as i32).clamp(0, dw);
        let y1 = ((cy + h * 0.5 - pad_yf) as i32).clamp(0, dh);

        let (skin, spr) = ratio_and_spread(skin_rule, pixels, stride, x0, y0, x1, y1);
        dst.skin[slot] = skin;
        dst.spread[slot] = spr;
        dst.edge[slot] = edge_density(pixels, stride, x0, y0, x1, y1);
        if is_covered(cls) {
            let halo = halo_for(skin_rule, pixels, dw, dh, x0, y0, x1, y1);
            dst.halo_top[slot] = halo[0];
            dst.halo_bottom[slot] = halo[1];
            dst.halo_side[slot] = halo[2];
        } else {
            dst.halo_top[slot] = -1.0;
            dst.halo_bottom[slot] = -1.0;
            dst.halo_side[slot] = -1.0;
        }
    }

    true
}

/// Exact port of `DetectionMath.greedyNms`.
#[allow(clippy::too_many_arguments)]
pub fn greedy_nms(
    score: &[f32],
    l: &[f32],
    t: &[f32],
    r: &[f32],
    b: &[f32],
    count: usize,
    iou_threshold: f32,
    order: &mut [i32],
    keep_out: &mut [i32],
    max_keep: usize,
    group: Option<&[i32]>,
) -> usize {
    if count == 0 || max_keep == 0 {
        return 0;
    }
    let count = count
        .min(score.len())
        .min(l.len())
        .min(t.len())
        .min(r.len())
        .min(b.len())
        .min(order.len());
    let max_keep = max_keep.min(keep_out.len());

    // Insertion sort by descending score (stable on ties, matches Kotlin identically).
    for i in 0..count {
        let mut j = i;
        while j > 0 && score[order[j - 1] as usize] < score[i] {
            order[j] = order[j - 1];
            j -= 1;
        }
        order[j] = i as i32;
    }

    let mut kept = 0usize;
    for oi in 0..count {
        let c = order[oi] as usize;
        let cl = l[c];
        let ct = t[c];
        let cr = r[c];
        let cb = b[c];
        let cg = group.map(|g| g[c]);
        let mut suppressed = false;
        for k in 0..kept {
            let s = keep_out[k] as usize;
            if let (Some(g), Some(c_grp)) = (group, cg) {
                if g[s] != c_grp {
                    continue;
                }
            }
            if iou(l[s], t[s], r[s], b[s], cl, ct, cr, cb) > iou_threshold {
                suppressed = true;
                break;
            }
        }
        if !suppressed {
            keep_out[kept] = c as i32;
            kept += 1;
            if kept >= max_keep {
                break;
            }
        }
    }
    kept
}

/// Exact port of `MaskMerge.groupIndices` returning flat group assignment `group_id[i]`
/// (groups ordered by ascending minimum member index, members ascending).
pub fn mask_merge_group_indices(
    quads: &[f32],
    count: usize,
    max_regions: usize,
    gap_px: i32,
    screen_area: i32,
) -> Vec<Vec<i32>> {
    const MAX_REGIONS_DEFAULT: usize = 28;
    const MERGE_IOU: f32 = 0.05;
    const DENSE_SHARE: f32 = 0.50;
    const BLOCK_SHARE: f32 = 0.95;

    if count == 0 || quads.len() < count * 4 {
        return Vec::new();
    }

    let screen = if screen_area > 0 { screen_area as f32 } else { 0.0 };
    let block_area = if screen > 0.0 { screen * BLOCK_SHARE } else { f32::MAX };
    let gap = gap_px.max(0) as f32;

    #[inline(always)]
    fn area_of(q: &[f32; 4]) -> f32 {
        let w = q[2] - q[0];
        let h = q[3] - q[1];
        if w > 0.0 && h > 0.0 { w * h } else { 0.0 }
    }
    #[inline(always)]
    fn is_adjacent(a: &[f32; 4], b: &[f32; 4], gap: f32) -> bool {
        let gx = (a[0].max(b[0]) - a[2].min(b[2])).max(0.0);
        let gy = (a[1].max(b[1]) - a[3].min(b[3])).max(0.0);
        gx <= gap && gy <= gap
    }
    #[inline(always)]
    fn should_merge(a: &[f32; 4], b: &[f32; 4], gap: f32) -> bool {
        is_adjacent(a, b, gap) || iou(a[0], a[1], a[2], a[3], b[0], b[1], b[2], b[3]) > MERGE_IOU
    }
    #[inline(always)]
    fn union_area(a: &[f32; 4], b: &[f32; 4]) -> f32 {
        let w = a[2].max(b[2]) - a[0].min(b[0]);
        let h = a[3].max(b[3]) - a[1].min(b[1]);
        if w > 0.0 && h > 0.0 { w * h } else { 0.0 }
    }
    #[inline(always)]
    fn union_into(target: &mut [f32; 4], other: &[f32; 4]) {
        if other[0] < target[0] { target[0] = other[0]; }
        if other[1] < target[1] { target[1] = other[1]; }
        if other[2] > target[2] { target[2] = other[2]; }
        if other[3] > target[3] { target[3] = other[3]; }
    }

    let mut groups: Vec<Vec<i32>> = Vec::with_capacity(count);
    let mut bounds: Vec<[f32; 4]> = Vec::with_capacity(count);
    let mut isolated: Vec<i32> = Vec::new();

    for i in 0..count {
        let o = i * 4;
        let q = [quads[o], quads[o + 1], quads[o + 2], quads[o + 3]];
        let a = area_of(&q);
        if a <= 0.0 || a >= block_area {
            isolated.push(i as i32);
        } else {
            groups.push(vec![i as i32]);
            bounds.push(q);
        }
    }

    let mut changed = true;
    while changed {
        changed = false;
        let mut a = 0usize;
        while a < groups.len() {
            let mut b = a + 1;
            while b < groups.len() {
                if should_merge(&bounds[a], &bounds[b], gap) {
                    let bb = bounds.remove(b);
                    union_into(&mut bounds[a], &bb);
                    let gb = groups.remove(b);
                    groups[a].extend(gb);
                    changed = true;
                } else {
                    b += 1;
                }
            }
            a += 1;
        }
    }

    let cap = if max_regions == 0 { MAX_REGIONS_DEFAULT } else { max_regions };
    while groups.len() + isolated.len() > cap && groups.len() > 1 {
        let mut best_a = 0usize;
        let mut best_b = 1usize;
        let mut best_area = f32::MAX;
        let mut best_adj = false;
        for a in 0..(groups.len() - 1) {
            for b in (a + 1)..groups.len() {
                let adj = is_adjacent(&bounds[a], &bounds[b], gap);
                if best_adj && !adj {
                    continue;
                }
                let area = union_area(&bounds[a], &bounds[b]);
                if (adj && !best_adj) || area < best_area {
                    best_a = a;
                    best_b = b;
                    best_area = area;
                    best_adj = adj;
                }
            }
        }
        let bb = bounds.remove(best_b);
        union_into(&mut bounds[best_a], &bb);
        let gb = groups.remove(best_b);
        groups[best_a].extend(gb);
    }

    if groups.len() > 1 && screen > 0.0 {
        let total: f32 = bounds.iter().map(area_of).sum();
        if total > screen * DENSE_SHARE {
            let mut u = bounds[0];
            for b in &bounds[1..] {
                union_into(&mut u, b);
            }
            if area_of(&u) < block_area {
                let rest: Vec<i32> = groups.drain(1..).flatten().collect();
                groups[0].extend(rest);
                bounds.truncate(1);
            }
        }
    }

    let mut out: Vec<Vec<i32>> = Vec::with_capacity(groups.len() + isolated.len());
    for mut g in groups {
        g.sort_unstable();
        out.push(g);
    }
    for idx in isolated {
        out.push(vec![idx]);
    }
    out.sort_unstable_by_key(|g| g[0]);
    out
}

/// Exact port of `PolicyEngine.unionCoverage` on a 16x32 coarse grid (zero allocation).
pub fn union_coverage(rects: &[i32], count: usize, screen_w: i32, screen_h: i32) -> f32 {
    if count == 0 || screen_w <= 0 || screen_h <= 0 || rects.len() < count * 4 {
        return 0.0;
    }
    const COLS: i32 = 16;
    const ROWS: i32 = 32;
    let mut xs = [0i32; 16];
    for c in 0..COLS {
        xs[c as usize] = ((2 * c + 1) * screen_w) / (2 * COLS);
    }
    let mut covered = 0i32;
    for r in 0..ROWS {
        let y = ((2 * r + 1) * screen_h) / (2 * ROWS);
        for &x in &xs {
            for i in 0..count {
                let o = i * 4;
                if x >= rects[o] && x < rects[o + 2] && y >= rects[o + 1] && y < rects[o + 3] {
                    covered += 1;
                    break;
                }
            }
        }
    }
    covered as f32 / (COLS * ROWS) as f32
}

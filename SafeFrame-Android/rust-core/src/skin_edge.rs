//! Exact integer-arithmetic Rust implementation of `SkinTone` (rules 1, 2, 3, weighted, spread,
//! haloFor) and `EdgeDensity` from `DetectionMathAndSkinFilter.kt` and `MeasureImageEdgeDensity.kt`.
//!
//! Includes a fused `ratio_and_spread` single-pass sampler that reads each 12x12 grid pixel once
//! instead of three times while producing bit-identical outputs.

pub const GRID: usize = 12;
pub const GRID_TOTAL: usize = GRID * GRID;
pub const MAX_GRAY: f32 = 0.70;
pub const GRAY_SPREAD: i32 = 16;
pub const MIN_SKIN_CHROMA: i32 = 24;

pub const RULE_STRICT: i32 = 1;
pub const RULE_FAIR: i32 = 2;
pub const RULE_SKIN: i32 = 3;

pub const DARK_MIN_Y: i32 = 12;
pub const DARK_MAX_Y: i32 = 100;
pub const DARK_MIN_CHROMA: i32 = 6;
pub const DARK_REL_CHROMA_PCT: i32 = 12;
pub const DARK_HUE_MIN: i32 = 4;
pub const DARK_HUE_MAX: i32 = 52;

pub const LIGHT_MIN_Y: i32 = 150;
pub const LIGHT_MIN_CHROMA: i32 = 8;

const BUCKET_MAX_CHROMA: i32 = 48;
const BUCKET_DARK_Y: i32 = 100;
const BUCKET_LIGHT_Y: i32 = 165;
const BRIGHT_GRAY_MIN_MAX: i32 = 120;
const BRIGHT_GRAY_MAX_PCT: i32 = 17;

const MIN_HALO_BAND_PX: i32 = 4;

pub const EDGE_GRID: usize = 8;
pub const EDGE_THRESHOLD: i32 = 40;

#[inline(always)]
pub fn luma(r: i32, g: i32, b: i32) -> i32 {
    (77 * r + 150 * g + 29 * b) >> 8
}

#[inline(always)]
pub fn is_red_fabric(r: i32, g: i32, b: i32, cr: i32) -> bool {
    let rg = r - g;
    if r <= 0 || rg < 40 {
        return false;
    }
    if g * 100 < r * 45 {
        return true;
    }
    if rg >= 85 && cr >= 167 && g * 100 < r * 60 && (g - b) * 10 <= rg {
        return true;
    }
    false
}

#[inline(always)]
pub fn is_skin(r: i32, g: i32, b: i32) -> bool {
    let hi = r.max(g.max(b));
    let lo = r.min(g.min(b));
    if hi - lo < MIN_SKIN_CHROMA {
        return false;
    }
    let y = luma(r, g, b);
    let cb = 128 + ((-43 * r - 85 * g + 128 * b) >> 8);
    let cr = 128 + ((128 * r - 107 * g - 21 * b) >> 8);
    if is_red_fabric(r, g, b, cr) {
        return false;
    }
    y > 40 && (77..=127).contains(&cb) && (133..=173).contains(&cr)
}

#[inline(always)]
pub fn is_gray(r: i32, g: i32, b: i32) -> bool {
    r.max(g.max(b)) - r.min(g.min(b)) < GRAY_SPREAD
}

#[inline(always)]
pub fn is_dark_skin(r: i32, g: i32, b: i32) -> bool {
    if r < g || g < b {
        return false;
    }
    if r - g >= 40 && g * 100 < r * 45 {
        return false;
    }
    let y = luma(r, g, b);
    if !(DARK_MIN_Y..DARK_MAX_Y).contains(&y) {
        return false;
    }
    let chroma = r - b;
    if chroma < DARK_MIN_CHROMA || chroma * 100 < r * DARK_REL_CHROMA_PCT {
        return false;
    }
    let hue60 = (g - b) * 60;
    hue60 >= DARK_HUE_MIN * chroma && hue60 <= DARK_HUE_MAX * chroma
}

#[inline(always)]
pub fn is_light_skin(r: i32, g: i32, b: i32) -> bool {
    if r < g || g < b {
        return false;
    }
    let chroma = r - b;
    if !(LIGHT_MIN_CHROMA..MIN_SKIN_CHROMA).contains(&chroma) {
        return false;
    }
    if luma(r, g, b) < LIGHT_MIN_Y {
        return false;
    }
    let hue60 = (g - b) * 60;
    hue60 >= DARK_HUE_MIN * chroma && hue60 <= DARK_HUE_MAX * chroma
}

#[inline(always)]
pub fn is_chromatic_skin(r: i32, g: i32, b: i32) -> bool {
    let hi = r.max(g.max(b));
    let lo = r.min(g.min(b));
    if hi - lo < MIN_SKIN_CHROMA {
        return false;
    }
    let y = luma(r, g, b);
    let cb = 128 + ((-43 * r - 85 * g + 128 * b) >> 8);
    let cr = 128 + ((128 * r - 107 * g - 21 * b) >> 8);
    if is_red_fabric(r, g, b, cr) {
        return false;
    }
    if y > 35 && (77..=140).contains(&cb) && (133..=173).contains(&cr) {
        return true;
    }
    y >= 160
        && r + 5 >= g
        && g >= b
        && r - b >= 20
        && (77..=127).contains(&cb)
        && (129..=173).contains(&cr)
}

#[inline(always)]
pub fn is_denoised_skin(r: i32, g: i32, b: i32) -> bool {
    if is_chromatic_skin(r, g, b) {
        return true;
    }
    let y = luma(r, g, b);
    if y < DARK_MIN_Y {
        return false;
    }
    let chroma = r.max(g.max(b)) - r.min(g.min(b));
    if !(DARK_MIN_CHROMA..BUCKET_MAX_CHROMA).contains(&chroma) {
        return false;
    }
    if r >= g && r >= b {
        if r - g >= 40 && g * 100 < r * 45 {
            return false;
        }
        if g >= b {
            if y < DARK_MAX_Y && chroma * 100 < r * DARK_REL_CHROMA_PCT {
                return false;
            }
            let hue60 = (g - b) * 60;
            return hue60 >= DARK_HUE_MIN * chroma && hue60 <= DARK_HUE_MAX * chroma;
        }
        let cb = 128 + ((-43 * r - 85 * g + 128 * b) >> 8);
        let cr = 128 + ((128 * r - 107 * g - 21 * b) >> 8);
        if is_red_fabric(r, g, b, cr) {
            return false;
        }
        return (77..=140).contains(&cb) && (132..=173).contains(&cr);
    }
    false
}

#[inline(always)]
fn resolve_bucket(
    c: i32,
    rs: i32,
    gs: i32,
    bs: i32,
    gp: i32,
    wp: i32,
    skin: &mut i32,
    gray: &mut i32,
) {
    if c <= 0 {
        return;
    }
    let mr = rs / c;
    let mg = gs / c;
    let mb = bs / c;
    let hi = mr.max(mg.max(mb));
    let mc = hi - mr.min(mg.min(mb));
    if is_denoised_skin(mr, mg, mb) {
        *skin += c;
    } else if wp * 2 >= c {
        *skin += wp;
        *gray += gp;
    } else if mc < GRAY_SPREAD && (gp + wp) * 3 >= c {
        *gray += c;
    } else if hi >= BRIGHT_GRAY_MIN_MAX && mc * 100 < hi * BRIGHT_GRAY_MAX_PCT {
        *gray += c - wp;
        *skin += wp;
    } else {
        *gray += gp;
        *skin += wp;
    }
}

/// Fused single-pass computation of `(skin_ratio, luma_spread)` on `[x0, x1) x [y0, y1)`.
/// Reads each of the 144 grid pixels exactly once instead of 3 times.
pub fn ratio_and_spread(
    rule: i32,
    pixels: &[u32],
    stride: usize,
    x0: i32,
    y0: i32,
    x1: i32,
    y1: i32,
) -> (f32, f32) {
    let w = x1 - x0;
    let h = y1 - y0;
    if w <= 0 || h <= 0 || stride == 0 {
        return (-1.0, -1.0);
    }

    let mut xs = [0usize; GRID];
    for i in 0..GRID {
        xs[i] = (x0 + ((2 * i as i32 + 1) * w) / (2 * GRID as i32)) as usize;
    }

    let mut lumas = [0u8; GRID_TOTAL];
    let mut luma_sum: i32 = 0;

    let skin_ratio = match rule {
        RULE_STRICT => {
            let mut skin = 0i32;
            let mut gray = 0i32;
            let mut idx = 0usize;
            for j in 0..GRID {
                let py = (y0 + ((2 * j as i32 + 1) * h) / (2 * GRID as i32)) as usize;
                let row = py * stride;
                for &x in &xs {
                    let px = pixels[row + x];
                    let r = ((px >> 16) & 0xFF) as i32;
                    let g = ((px >> 8) & 0xFF) as i32;
                    let b = (px & 0xFF) as i32;
                    let y = luma(r, g, b);
                    lumas[idx] = y as u8;
                    luma_sum += y;
                    idx += 1;
                    if is_gray(r, g, b) {
                        gray += 1;
                    } else if is_skin(r, g, b) {
                        skin += 1;
                    }
                }
            }
            if (gray as f32) > MAX_GRAY * (GRID_TOTAL as f32) {
                -1.0
            } else {
                skin as f32 / GRID_TOTAL as f32
            }
        }
        RULE_FAIR => {
            let mut not_skin = 0i32;
            let mut gray = 0i32;
            let mut idx = 0usize;
            for j in 0..GRID {
                let py = (y0 + ((2 * j as i32 + 1) * h) / (2 * GRID as i32)) as usize;
                let row = py * stride;
                for &x in &xs {
                    let px = pixels[row + x];
                    let r = ((px >> 16) & 0xFF) as i32;
                    let g = ((px >> 8) & 0xFF) as i32;
                    let b = (px & 0xFF) as i32;
                    let y = luma(r, g, b);
                    lumas[idx] = y as u8;
                    luma_sum += y;
                    idx += 1;
                    let chroma = r.max(g.max(b)) - r.min(g.min(b));
                    if chroma < GRAY_SPREAD {
                        gray += 1;
                    } else if chroma >= MIN_SKIN_CHROMA && !is_skin(r, g, b) && !is_dark_skin(r, g, b)
                    {
                        not_skin += 1;
                    }
                }
            }
            if (gray as f32) > MAX_GRAY * (GRID_TOTAL as f32) {
                -1.0
            } else {
                (GRID_TOTAL as i32 - not_skin) as f32 / GRID_TOTAL as f32
            }
        }
        _ => {
            let mut skin = 0i32;
            let mut gray = 0i32;
            let (mut c0, mut r0, mut g0, mut b0, mut gp0, mut wp0) = (0, 0, 0, 0, 0, 0);
            let (mut c1, mut r1, mut g1, mut b1, mut gp1, mut wp1) = (0, 0, 0, 0, 0, 0);
            let (mut c2, mut r2, mut g2, mut b2, mut gp2, mut wp2) = (0, 0, 0, 0, 0, 0);
            let mut idx = 0usize;

            for j in 0..GRID {
                let py = (y0 + ((2 * j as i32 + 1) * h) / (2 * GRID as i32)) as usize;
                let row = py * stride;
                for &x in &xs {
                    let px = pixels[row + x];
                    let r = ((px >> 16) & 0xFF) as i32;
                    let g = ((px >> 8) & 0xFF) as i32;
                    let b = (px & 0xFF) as i32;
                    let y = luma(r, g, b);
                    lumas[idx] = y as u8;
                    luma_sum += y;
                    idx += 1;

                    if is_chromatic_skin(r, g, b) {
                        skin += 1;
                    } else {
                        let chroma = r.max(g.max(b)) - r.min(g.min(b));
                        let is_g = chroma < GRAY_SPREAD;
                        if chroma < BUCKET_MAX_CHROMA {
                            let is_w = is_dark_skin(r, g, b) || is_light_skin(r, g, b);
                            if y < BUCKET_DARK_Y {
                                c0 += 1;
                                r0 += r;
                                g0 += g;
                                b0 += b;
                                if is_w {
                                    wp0 += 1;
                                } else if is_g {
                                    gp0 += 1;
                                }
                            } else if y < BUCKET_LIGHT_Y {
                                c1 += 1;
                                r1 += r;
                                g1 += g;
                                b1 += b;
                                if is_w {
                                    wp1 += 1;
                                } else if is_g {
                                    gp1 += 1;
                                }
                            } else {
                                c2 += 1;
                                r2 += r;
                                g2 += g;
                                b2 += b;
                                if is_w {
                                    wp2 += 1;
                                } else if is_g {
                                    gp2 += 1;
                                }
                            }
                        } else if is_g {
                            gray += 1;
                        }
                    }
                }
            }

            resolve_bucket(c0, r0, g0, b0, gp0, wp0, &mut skin, &mut gray);
            resolve_bucket(c1, r1, g1, b1, gp1, wp1, &mut skin, &mut gray);
            resolve_bucket(c2, r2, g2, b2, gp2, wp2, &mut skin, &mut gray);

            if (gray as f32) > MAX_GRAY * (GRID_TOTAL as f32) {
                -1.0
            } else {
                skin as f32 / GRID_TOTAL as f32
            }
        }
    };

    let mean = luma_sum / GRID_TOTAL as i32;
    let mut dev: i32 = 0;
    for &lv in &lumas {
        dev += (lv as i32 - mean).abs();
    }
    let spread_val = dev as f32 / GRID_TOTAL as f32;
    (skin_ratio, spread_val)
}

pub fn ratio_for(
    rule: i32,
    pixels: &[u32],
    stride: usize,
    x0: i32,
    y0: i32,
    x1: i32,
    y1: i32,
) -> f32 {
    ratio_and_spread(rule, pixels, stride, x0, y0, x1, y1).0
}

pub fn spread(pixels: &[u32], stride: usize, x0: i32, y0: i32, x1: i32, y1: i32) -> f32 {
    let w = x1 - x0;
    let h = y1 - y0;
    if w <= 0 || h <= 0 || stride == 0 {
        return -1.0;
    }
    let mut xs = [0usize; GRID];
    for i in 0..GRID {
        xs[i] = (x0 + ((2 * i as i32 + 1) * w) / (2 * GRID as i32)) as usize;
    }
    let mut lumas = [0u8; GRID_TOTAL];
    let mut sum = 0i32;
    let mut idx = 0usize;
    for j in 0..GRID {
        let py = (y0 + ((2 * j as i32 + 1) * h) / (2 * GRID as i32)) as usize;
        let row = py * stride;
        for &x in &xs {
            let px = pixels[row + x];
            let lv = luma(
                ((px >> 16) & 0xFF) as i32,
                ((px >> 8) & 0xFF) as i32,
                (px & 0xFF) as i32,
            );
            lumas[idx] = lv as u8;
            sum += lv;
            idx += 1;
        }
    }
    let mean = sum / GRID_TOTAL as i32;
    let mut dev = 0i32;
    for &lv in &lumas {
        dev += (lv as i32 - mean).abs();
    }
    dev as f32 / GRID_TOTAL as f32
}

/// Exact port of `SkinTone.haloFor`. Returns `[top_skin, bottom_skin, side_skin]`.
#[allow(clippy::too_many_arguments)]
pub fn halo_for(
    rule: i32,
    pixels: &[u32],
    img_w: i32,
    img_h: i32,
    x0: i32,
    y0: i32,
    x1: i32,
    y1: i32,
) -> [f32; 3] {
    let bw = (x1 - x0).max(1);
    let bh = (y1 - y0).max(1);
    let gap_y = ((bh as f32 * 0.08) as i32).max(2);
    let gap_x = ((bw as f32 * 0.08) as i32).max(2);
    let band_h = ((bh as f32 * 0.45) as i32).clamp(8, 48);
    let band_w = ((bw as f32 * 0.35) as i32).clamp(6, 40);

    let band = |bx0: i32, by0: i32, bx1: i32, by1: i32| -> f32 {
        let l = bx0.clamp(0, img_w);
        let t = by0.clamp(0, img_h);
        let r = bx1.clamp(0, img_w);
        let b = by1.clamp(0, img_h);
        if r - l < MIN_HALO_BAND_PX || b - t < MIN_HALO_BAND_PX {
            return -1.0;
        }
        ratio_for(rule, pixels, img_w as usize, l, t, r, b)
    };

    let inset_x = if bw >= 12 { (bw as f32 * 0.15) as i32 } else { 0 };
    let top_s = band(x0 + inset_x, y0 - gap_y - band_h, x1 - inset_x, y0 - gap_y);
    let bot_s = band(x0 + inset_x, y1 + gap_y, x1 - inset_x, y1 + gap_y + band_h);
    let left_s = band(x0 - gap_x - band_w, y0, x0 - gap_x, y1);
    let right_s = band(x1 + gap_x, y0, x1 + gap_x + band_w, y1);
    let side_s = if left_s >= 0.0 && right_s >= 0.0 {
        (left_s + right_s) * 0.5
    } else if left_s >= 0.0 {
        left_s
    } else if right_s >= 0.0 {
        right_s
    } else {
        -1.0
    };
    [top_s, bot_s, side_s]
}

/// Exact port of `EdgeDensity.ratio`.
pub fn edge_density(
    pixels: &[u32],
    stride: usize,
    x0: i32,
    y0: i32,
    x1: i32,
    y1: i32,
) -> f32 {
    let w = x1 - x0;
    let h = y1 - y0;
    if w <= 0 || h <= 0 || stride == 0 {
        return -1.0;
    }
    let max_x = x1 - 1;
    let max_y = y1 - 1;
    let mut edges = 0i32;

    #[inline(always)]
    fn luma_at(pixels: &[u32], stride: usize, x: i32, y: i32) -> i32 {
        let px = pixels[y as usize * stride + x as usize];
        luma(
            ((px >> 16) & 0xFF) as i32,
            ((px >> 8) & 0xFF) as i32,
            (px & 0xFF) as i32,
        )
    }

    for j in 0..EDGE_GRID {
        let y = y0 + ((2 * j as i32 + 1) * h) / (2 * EDGE_GRID as i32);
        let up = if y > y0 { y - 1 } else { y };
        let down = if y < max_y { y + 1 } else { y };
        for i in 0..EDGE_GRID {
            let x = x0 + ((2 * i as i32 + 1) * w) / (2 * EDGE_GRID as i32);
            let left = if x > x0 { x - 1 } else { x };
            let right = if x < max_x { x + 1 } else { x };
            let gx = luma_at(pixels, stride, right, y) - luma_at(pixels, stride, left, y);
            let gy = luma_at(pixels, stride, x, down) - luma_at(pixels, stride, x, up);
            if gx.abs() + gy.abs() >= EDGE_THRESHOLD {
                edges += 1;
            }
        }
    }
    edges as f32 / (EDGE_GRID * EDGE_GRID) as f32
}

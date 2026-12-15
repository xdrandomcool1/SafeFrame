//! Ultra-fast keyboard math: SHARK2 glide/swipe decoding and bitmask-accelerated
//! optimal string alignment edit distance for `WordAutocompleteEngine`.

pub const SAMPLES: usize = 32;
pub const MAX_LETTERS: usize = 24;

#[inline(always)]
fn hypot_f32(dx: f32, dy: f32) -> f32 {
    (dx * dx + dy * dy).sqrt()
}

/// Arc-length polyline length matching `GlideDecoder.length`.
pub fn polyline_length(xs: &[f32], ys: &[f32], n: usize) -> f32 {
    if n < 2 || xs.len() < n || ys.len() < n {
        return 0.0;
    }
    let mut l = 0.0f32;
    for i in 1..n {
        l += hypot_f32(xs[i] - xs[i - 1], ys[i] - ys[i - 1]);
    }
    l
}

/// Resamples a polyline of `n` points to `out_len` points evenly spaced by arc length.
pub fn resample(xs: &[f32], ys: &[f32], n: usize, ox: &mut [f32], oy: &mut [f32]) {
    let out = ox.len().min(oy.len());
    if out == 0 || n == 0 || xs.is_empty() || ys.is_empty() {
        return;
    }
    let total = polyline_length(xs, ys, n);
    if total <= 0.0 || n < 2 {
        ox[..out].fill(xs[0]);
        oy[..out].fill(ys[0]);
        return;
    }
    let step = total / (out - 1) as f32;
    let mut seg = 1usize;
    let mut seg_start = 0.0f32;
    let mut seg_len = hypot_f32(xs[1] - xs[0], ys[1] - ys[0]);
    for i in 0..out {
        let target = step * i as f32;
        while seg < n - 1 && seg_start + seg_len < target {
            seg_start += seg_len;
            seg += 1;
            seg_len = hypot_f32(xs[seg] - xs[seg - 1], ys[seg] - ys[seg - 1]);
        }
        let t = if seg_len <= 0.0 {
            0.0
        } else {
            ((target - seg_start) / seg_len).clamp(0.0, 1.0)
        };
        ox[i] = xs[seg - 1] + (xs[seg] - xs[seg - 1]) * t;
        oy[i] = ys[seg - 1] + (ys[seg] - ys[seg - 1]) * t;
    }
}

/// Computes SHARK2 shape cost for a single candidate word's ideal key path `(px, py)` against
/// the already-resampled user path `(ux, uy)`. Returns `f64::NAN` if pruned.
pub fn glide_word_cost(
    px: &[f32],
    py: &[f32],
    m: usize,
    ux: &[f32; SAMPLES],
    uy: &[f32; SAMPLES],
    path_len: f32,
    key_width: f32,
) -> f64 {
    if m < 2 || key_width <= 0.0 {
        return f64::NAN;
    }
    let ideal_len = polyline_length(px, py, m);
    if path_len > 0.0
        && (ideal_len > path_len * 2.2 + key_width || ideal_len < path_len * 0.35 - key_width)
    {
        return f64::NAN;
    }

    let inv_kw = 1.0f32 / key_width;
    let max_d2 = (1.4 * key_width) * (1.4 * key_width);
    let mut miss = 0.0f64;

    for k in 0..m {
        let x = px[k];
        let y = py[k];
        let mut best_d2 = f32::MAX;
        for s in 0..SAMPLES {
            let dx = x - ux[s];
            let dy = y - uy[s];
            let d2 = dx * dx + dy * dy;
            if d2 < best_d2 {
                best_d2 = d2;
            }
        }
        if best_d2 > max_d2 {
            return f64::NAN;
        }
        let rel = best_d2.sqrt() * inv_kw;
        if rel > 0.6 {
            miss += (rel as f64) - 0.6;
        }
    }

    let mut wx = [0.0f32; SAMPLES];
    let mut wy = [0.0f32; SAMPLES];
    resample(px, py, m, &mut wx, &mut wy);
    let mut sum = 0.0f64;
    for s in 0..SAMPLES {
        sum += hypot_f32(wx[s] - ux[s], wy[s] - uy[s]) as f64;
    }
    sum / (SAMPLES as f64) / (key_width as f64) + miss
}

/// Optimal string alignment distance on folded ASCII lowercase words using a 26-entry bitmask
/// for keyboard proximity (replaces `HashMap<Char, Set<Char>>` with a 1-cycle bit test).
/// Exact match to `Suggester.distance`.
pub fn osa_distance(a: &[u8], b: &[u8], prox_mask: &[u32; 26], limit: f64) -> f64 {
    let n = a.len();
    let m = b.len();
    if n > MAX_LETTERS || m > MAX_LETTERS {
        return f64::MAX;
    }
    let mut d = [[0.0f64; 26]; 26];
    for j in 0..=m {
        d[0][j] = j as f64;
    }
    for i in 1..=n {
        d[i][0] = i as f64;
        let mut row_min = d[i][0];
        let ca = a[i - 1];
        let mask_a = if ca.is_ascii_lowercase() {
            prox_mask[(ca - b'a') as usize]
        } else {
            0
        };
        for j in 1..=m {
            let cb = b[j - 1];
            let sub = if ca == cb {
                0.0
            } else if cb.is_ascii_lowercase() && ((mask_a & (1u32 << (cb - b'a'))) != 0) {
                0.6
            } else {
                1.0
            };
            let mut v = (d[i - 1][j] + 1.0)
                .min(d[i][j - 1] + 1.0)
                .min(d[i - 1][j - 1] + sub);
            if i > 1 && j > 1 && ca == b[j - 2] && a[i - 2] == cb {
                v = v.min(d[i - 2][j - 2] + 0.8);
            }
            d[i][j] = v;
            if v < row_min {
                row_min = v;
            }
        }
        if row_min > limit {
            return f64::MAX;
        }
    }
    d[n][m]
}

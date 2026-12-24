//! The phone's own image packing and candidate collection for `tools/eval/grid_eval.py`, so the
//! offline measurement uses the shipped engine and not a copy of it. The model runs in Python.
//!
//! Binary, little-endian, repeated until stdin closes:
//!   in : u32 width, u32 height, u32 n, n x [u32 x, y, w, h] (squares), width*height*4 bytes RGBA
//!   out: n x 3*320*320 f32 (the model inputs)
//!   in : n x 22*2100 f32 (the model outputs)
//!   out: u32 length, JSON: per square a list of
//!        [class, score, l, t, r, b, skin, haloTop, haloBottom, haloSide, spread, edge]
//!
//! Harmless test screens only (AGENTS.md rule 16); nothing is written to disk.

use safeframe_native::detector_post::{collect_lane, greedy_nms, CollectedLane, MAX_CANDIDATES, NUM_ANCHORS, NUM_CHANNELS};
use safeframe_native::tile_pack::pack_rgba_crop_to_chw;
use std::io::{self, Read, Write};

const SIZE: usize = 320;
/// `SkinTone.RULE_SKIN`, `PreciseSpatialDetector.IOU_THRESHOLD`, `MAX_DETECTIONS`.
const SKIN_RULE: i32 = 3;
const NMS_IOU: f32 = 0.45;
const MAX_DETECTIONS: usize = 60;

fn u32_in(r: &mut impl Read) -> io::Result<usize> {
    let mut b = [0u8; 4];
    r.read_exact(&mut b)?;
    Ok(u32::from_le_bytes(b) as usize)
}

fn main() -> io::Result<()> {
    let mut stdin = io::BufReader::new(io::stdin().lock());
    let mut stdout = io::BufWriter::new(io::stdout().lock());
    let mut lane = Box::new(CollectedLane::new());
    loop {
        let w = match u32_in(&mut stdin) {
            Ok(w) => w,
            Err(_) => return Ok(()),
        };
        let h = u32_in(&mut stdin)?;
        let n = u32_in(&mut stdin)?;
        let mut rects = Vec::with_capacity(n);
        for _ in 0..n {
            rects.push([u32_in(&mut stdin)?, u32_in(&mut stdin)?, u32_in(&mut stdin)?, u32_in(&mut stdin)?]);
        }
        let mut rgba = vec![0u8; w * h * 4];
        stdin.read_exact(&mut rgba)?;

        let mut pixels = vec![vec![0u32; SIZE * SIZE]; n];
        let mut chw = vec![0f32; 3 * SIZE * SIZE];
        for (rect, px) in rects.iter().zip(pixels.iter_mut()) {
            let ok = pack_rgba_crop_to_chw(
                &rgba, w, h, w * 4, rect[0], rect[1], rect[2], rect[3], SIZE, SIZE, 0, 0, SIZE, &mut chw, px,
            );
            assert!(ok, "square outside the frame: {rect:?}");
            for v in &chw {
                stdout.write_all(&v.to_le_bytes())?;
            }
        }
        stdout.flush()?;

        let mut answer = Vec::with_capacity(n);
        let mut raw = vec![0u8; NUM_CHANNELS * NUM_ANCHORS * 4];
        for (rect, px) in rects.iter().zip(&pixels) {
            stdin.read_exact(&mut raw)?;
            let out: Vec<f32> = raw.chunks_exact(4).map(|c| f32::from_le_bytes([c[0], c[1], c[2], c[3]])).collect();
            let (fw, fh) = (w as f32, h as f32);
            let ok = collect_lane(
                &out, px, SIZE as i32, SIZE as i32, 0, 0,
                rect[0] as f32 / fw, rect[1] as f32 / fh, rect[2] as f32 / fw, rect[3] as f32 / fh,
                1.0, 1.0, true, SKIN_RULE, &mut lane,
            );
            assert!(ok, "collect_lane refused the model output");
            answer.push(survivors(&lane));
        }
        let text = serde_json::to_vec(&answer)?;
        stdout.write_all(&(text.len() as u32).to_le_bytes())?;
        stdout.write_all(&text)?;
        stdout.flush()?;
    }
}

/// `LaneMerge.isPortraitFalseAlarm`: a box on a face, or a weak chest / belly under one.
fn on_face(lane: &CollectedLane, i: usize) -> bool {
    let (l, t, r, b) = (lane.l[i], lane.t[i], lane.r[i], lane.b[i]);
    let (cx, cy) = ((l + r) / 2.0, (t + b) / 2.0);
    (0..lane.face_count).any(|f| {
        let (fl, ft, fr, fb) = (lane.face_l[f], lane.face_t[f], lane.face_r[f], lane.face_b[f]);
        let inter = (r.min(fr) - l.max(fl)).max(0.0) * (b.min(fb) - t.max(ft)).max(0.0);
        let union = (r - l) * (b - t) + (fr - fl) * (fb - ft) - inter;
        let (fw, fh) = (fr - fl, fb - ft);
        (union > 0.0 && inter / union > 0.12)
            || (matches!(lane.cls[i], 5 | 13)
                && lane.score[i] < 0.50
                && (fl - fw * 0.35..=fr + fw * 0.35).contains(&cx)
                && (ft..=fb + fh * 1.25).contains(&cy))
    })
}

fn survivors(lane: &CollectedLane) -> Vec<[f32; 12]> {
    // The app drops them in LaneMerge; for one square that is the same as dropping them here.
    let idx: Vec<usize> = (0..lane.cand_count).filter(|&i| !on_face(lane, i)).collect();
    let pick = |a: &[f32; MAX_CANDIDATES]| idx.iter().map(|&i| a[i]).collect::<Vec<f32>>();
    let part: Vec<i32> = idx.iter().map(|&i| lane.part[i]).collect();
    let (mut order, mut keep) = (vec![0i32; MAX_CANDIDATES], vec![0i32; MAX_CANDIDATES]);
    let kept = greedy_nms(
        &pick(&lane.score), &pick(&lane.l), &pick(&lane.t), &pick(&lane.r), &pick(&lane.b),
        idx.len(), NMS_IOU, &mut order, &mut keep, MAX_DETECTIONS, Some(&part),
    );
    keep[..kept]
        .iter()
        .map(|&k| {
            let i = idx[k as usize];
            [
                lane.cls[i] as f32, lane.score[i], lane.l[i], lane.t[i], lane.r[i], lane.b[i],
                lane.skin[i], lane.halo_top[i], lane.halo_bottom[i], lane.halo_side[i], lane.spread[i], lane.edge[i],
            ]
        })
        .collect()
}

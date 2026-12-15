//! 3.6.0: pure-Rust timing baseline (no JNI): what each kernel costs on the host CPU, without the
//! JVM transition. Run with `cargo run --release --example bench_kernels` (an example, not a test,
//! so the profile's `panic` setting applies and unwind vs abort can be compared).
//! The JNI-inclusive Kotlin-vs-Rust numbers come from RustParityAndSpeedBenchmarkTest.

use safeframe_native::change_detector::NativeChangeDetector;
use safeframe_native::crypto;
use safeframe_native::detector_post::{
    collect_lane, greedy_nms, mask_merge_group_indices, union_coverage, CollectedLane, NUM_ANCHORS, NUM_CHANNELS,
};
use safeframe_native::dns_packet;
use safeframe_native::keyboard_math;
use safeframe_native::skin_edge;
use safeframe_native::text_risk;
use safeframe_native::tile_pack;
use std::hint::black_box;
use std::time::Instant;

/// Tiny deterministic xorshift so the inputs are identical on every run and machine.
struct Rng(u64);
impl Rng {
    fn next(&mut self) -> u64 {
        self.0 ^= self.0 << 13;
        self.0 ^= self.0 >> 7;
        self.0 ^= self.0 << 17;
        self.0
    }
    fn f(&mut self) -> f32 {
        (self.next() >> 40) as f32 / (1u64 << 24) as f32
    }
}

fn time_us<F: FnMut()>(iters: u32, warmup: u32, mut f: F) -> f64 {
    for _ in 0..warmup {
        f();
    }
    let t0 = Instant::now();
    for _ in 0..iters {
        f();
    }
    t0.elapsed().as_secs_f64() * 1e6 / iters as f64
}

#[allow(clippy::needless_range_loop)]
fn main() {
    let mut rng = Rng(0x5AFE_F4A3_E000_0360);
    let mut rows: Vec<String> = Vec::new();
    let mut rec = |name: &str, us: f64| rows.push(format!("{:<40} | {:>10.2} us", name, us));

    // Tile pack 320x320 ARGB -> CHW.
    let pixels: Vec<u32> = (0..320 * 320).map(|_| 0xFF00_0000 | (rng.next() as u32 & 0x00FF_FFFF)).collect();
    let mut chw = vec![0f32; 3 * 320 * 320];
    rec("tile_pack 320x320", time_us(500, 50, || {
        black_box(tile_pack::pack_argb_to_chw(black_box(&pixels), 320, 320, 0, 0, 320, &mut chw));
    }));

    // collect_lane on a synthetic YOLOv8 output.
    let mut out = vec![0f32; NUM_CHANNELS * NUM_ANCHORS];
    for a in 0..NUM_ANCHORS {
        out[a] = 160.0;
        out[NUM_ANCHORS + a] = 160.0;
        out[2 * NUM_ANCHORS + a] = 90.0;
        out[3 * NUM_ANCHORS + a] = 90.0;
        for c in 0..(NUM_CHANNELS - 4) {
            out[(4 + c) * NUM_ANCHORS + a] = rng.f() * 0.25;
        }
    }
    for k in 0..12 {
        let col = 50 + k * 150;
        out[(4 + 3) * NUM_ANCHORS + col] = 0.8;
    }
    let mut lane = CollectedLane::new();
    rec("collect_lane (2100 anchors)", time_us(400, 40, || {
        black_box(collect_lane(
            black_box(&out), &pixels, 320, 320, 0, 0, 0.0, 0.0, 1.0, 1.0, 1.0, 1.0, false, 3, &mut lane,
        ));
    }));

    // Skin / edge on a 160x160 box.
    rec("skin ratio_for 160x160", time_us(2000, 100, || {
        black_box(skin_edge::ratio_for(3, black_box(&pixels), 320, 40, 40, 200, 200));
    }));
    rec("edge_density 160x160", time_us(2000, 100, || {
        black_box(skin_edge::edge_density(black_box(&pixels), 320, 40, 40, 200, 200));
    }));

    // Greedy NMS on 120 candidates.
    let n = 120;
    let sc: Vec<f32> = (0..n).map(|_| rng.f()).collect();
    let l: Vec<f32> = (0..n).map(|_| rng.f() * 0.7).collect();
    let t: Vec<f32> = (0..n).map(|_| rng.f() * 0.7).collect();
    let r: Vec<f32> = l.iter().map(|v| v + 0.05 + 0.25 * 0.5).collect();
    let b: Vec<f32> = t.iter().map(|v| v + 0.05 + 0.25 * 0.5).collect();
    let grp: Vec<i32> = (0..n as i32).map(|i| i % 7).collect();
    let mut order = vec![0i32; n];
    let mut keep = vec![0i32; 60];
    rec("greedy_nms (120, grouped)", time_us(2000, 100, || {
        black_box(greedy_nms(&sc, &l, &t, &r, &b, n, 0.45, &mut order, &mut keep, 60, Some(&grp)));
    }));

    // Mask merge + union coverage on 40 plates.
    let mut quads = vec![0f32; 40 * 4];
    let mut rects = vec![0i32; 40 * 4];
    for i in 0..40 {
        let (x, y) = ((i % 8) as f32 * 120.0, (i / 8) as f32 * 200.0);
        quads[i * 4] = x;
        quads[i * 4 + 1] = y;
        quads[i * 4 + 2] = x + 115.0;
        quads[i * 4 + 3] = y + 185.0;
        rects[i * 4] = x as i32;
        rects[i * 4 + 1] = y as i32;
        rects[i * 4 + 2] = (x + 115.0) as i32;
        rects[i * 4 + 3] = (y + 185.0) as i32;
    }
    rec("mask_merge_group_indices (40)", time_us(1000, 100, || {
        black_box(mask_merge_group_indices(&quads, 40, 28, 12, 1080 * 2400));
    }));
    rec("union_coverage (40)", time_us(5000, 100, || {
        black_box(union_coverage(&rects, 40, 1080, 2400));
    }));

    // Change detector steady state (64x36).
    let a: Vec<u32> = (0..64 * 36).map(|_| 0xFF00_0000 | (rng.next() as u32 & 0x00FF_FFFF)).collect();
    let mut bb = a.clone();
    for v in bb.iter_mut().take(200) {
        *v ^= 0x001F_1F1F;
    }
    let mut det = NativeChangeDetector::new(64, 36, 0.8, 2.5);
    det.evaluate_argb_pixels(&a, 0);
    let mut now = 0i64;
    rec("change_detector frame (64x36)", time_us(5000, 200, || {
        now += 33;
        black_box(det.evaluate_argb_pixels(black_box(&bb), now));
    }));

    // Crypto.
    let seed = [7u8; 32];
    let msg = vec![0x42u8; 200];
    rec("ed25519 sign (200 B)", time_us(1000, 50, || {
        black_box(crypto::ed25519_sign(&seed, black_box(&msg)));
    }));
    let pk = crypto::ed25519_public_from_seed(&seed).unwrap();
    let sig = crypto::ed25519_sign(&seed, &msg).unwrap();
    rec("ed25519 verify (200 B)", time_us(1000, 50, || {
        black_box(crypto::ed25519_verify(&pk, black_box(&msg), &sig));
    }));
    let peer = crypto::x25519_public_from_private(&[9u8; 32]).unwrap();
    rec("x25519 shared", time_us(1000, 50, || {
        black_box(crypto::x25519_shared_secret(&seed, black_box(&peer)));
    }));
    rec("chacha20poly1305 seal (200 B)", time_us(5000, 100, || {
        black_box(crypto::chacha20_poly1305_encrypt(&seed, &[1u8; 12], b"aad", black_box(&msg)));
    }));
    rec("pbkdf2-sha256 600k", time_us(3, 1, || {
        black_box(crypto::pbkdf2_hmac_sha256(b"K7QM2XRA9DPV", &[3u8; 16], 600_000, 32));
    }));

    // Text, keyboard, DNS.
    let texts = [
        "Szia, mikor jössz haza? Küldj képet a házi feladatról légyszi!",
        "Ne mondd el senkinek, ez a mi kis titkunk, küldj képet magadról",
        "te hüüülye vagy, a címem 1111 Budapest Kossuth utca 12, +36 30 123 4567",
        "k i l l   y o u r s e l f",
    ];
    rec("text classify_default (4 msgs)", time_us(1000, 100, || {
        for t in texts.iter() {
            black_box(text_risk::classify_default(black_box(t)));
        }
    }));
    let pm = [0u32; 26];
    rec("osa_distance", time_us(5000, 200, || {
        black_box(keyboard_math::osa_distance(b"koszonom", b"kosznom", &pm, 2.0));
    }));
    let gx: Vec<f32> = (0..40).map(|i| i as f32 * 10.0).collect();
    let gy: Vec<f32> = (0..40).map(|i| (i % 7) as f32 * 15.0).collect();
    let (mut ox, mut oy) = (vec![0f32; 32], vec![0f32; 32]);
    rec("glide resample (40 -> 32)", time_us(5000, 200, || {
        keyboard_math::resample(&gx, &gy, 40, &mut ox, &mut oy);
        black_box(&ox);
    }));
    let pkt = vec![0x45u8; 128];
    rec("dns checksum (128 B)", time_us(10000, 500, || {
        black_box(dns_packet::checksum(black_box(&pkt), 0, 128));
    }));

    println!("=== SAFEFRAME RUST KERNEL TIMINGS (host, no JNI) ===");
    for r in &rows {
        println!("{r}");
    }
    if let Ok(path) = std::env::var("SAFEFRAME_BENCH_OUT") {
        let _ = std::fs::write(path, rows.join("\n") + "\n");
    }
}

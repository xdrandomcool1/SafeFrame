//! Integration tests verifying 100% parity against official SafeFrame cross-language test
//! vectors (`docs/test-vectors/{envelope,backup,text-risk}.json`) plus vision, NMS, skin,
//! change-detector, keyboard, and DNS unit tests.

use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine as _};
use safeframe_native::{
    change_detector::{black_share_rgba, ring_signature_rgba, NativeChangeDetector},
    crypto,
    detector_post::{collect_lane, greedy_nms, mask_merge_group_indices, union_coverage, CollectedLane, MAX_CANDIDATES, NUM_ANCHORS, NUM_CHANNELS},
    dns_packet,
    keyboard_math,
    skin_edge,
    text_risk,
    tile_pack,
};
use serde_json::Value;
use std::path::PathBuf;

fn repo_root() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .parent()
        .unwrap()
        .parent()
        .unwrap()
        .to_path_buf()
}

fn b64u_dec(s: &str) -> Vec<u8> {
    URL_SAFE_NO_PAD.decode(s).expect("valid b64u")
}

fn b64u_enc(b: &[u8]) -> String {
    URL_SAFE_NO_PAD.encode(b)
}

#[test]
fn envelope_test_vectors_match_byte_for_byte() {
    let path = repo_root().join("docs/test-vectors/envelope.json");
    let v: Value = serde_json::from_str(&std::fs::read_to_string(path).unwrap()).unwrap();

    // Ed25519 identity
    let seed = b64u_dec(v["identity"]["ed25519Seed"].as_str().unwrap());
    let expected_pub = b64u_dec(v["identity"]["ed25519Public"].as_str().unwrap());
    let pub_key = crypto::ed25519_public_from_seed(&seed).unwrap();
    assert_eq!(pub_key.as_slice(), expected_pub.as_slice());

    let dev_id = &b64u_enc(&crypto::sha256(&pub_key))[..22];
    assert_eq!(dev_id, v["identity"]["deviceId"].as_str().unwrap());

    // X25519 pairing + HKDF
    let child_priv = b64u_dec(v["pairing"]["childX25519Private"].as_str().unwrap());
    let child_pub = crypto::x25519_public_from_private(&child_priv).unwrap();
    assert_eq!(b64u_enc(&child_pub), v["pairing"]["childX25519Public"].as_str().unwrap());

    let parent_priv = b64u_dec(v["pairing"]["parentX25519Private"].as_str().unwrap());
    let parent_pub = crypto::x25519_public_from_private(&parent_priv).unwrap();
    assert_eq!(b64u_enc(&parent_pub), v["pairing"]["parentX25519Public"].as_str().unwrap());

    let shared1 = crypto::x25519_shared_secret(&child_priv, &parent_pub).unwrap();
    let shared2 = crypto::x25519_shared_secret(&parent_priv, &child_pub).unwrap();
    assert_eq!(shared1, shared2);
    assert_eq!(b64u_enc(&shared1), v["pairing"]["sharedSecret"].as_str().unwrap());

    let sid = v["pairing"]["sid"].as_str().unwrap().as_bytes();
    let pair_key = crypto::hkdf_sha256(&shared1, sid, b"safeframe/pair/v1", 32).unwrap();
    assert_eq!(b64u_enc(&pair_key), v["pairing"]["pairKey"].as_str().unwrap());

    // ChaCha20-Poly1305 envelope
    let fam_key = b64u_dec(v["envelope"]["familyKey"].as_str().unwrap());
    let nonce = b64u_dec(v["envelope"]["nonce"].as_str().unwrap());
    let h = &v["envelope"]["header"];
    let aad = format!(
        "SF1|{}|{}|{}|{}",
        h["familyId"].as_str().unwrap(),
        h["sender"].as_str().unwrap(),
        h["id"].as_str().unwrap(),
        h["ts"].as_i64().unwrap()
    );
    let pt = v["envelope"]["plaintext"].as_str().unwrap().as_bytes();
    let ct = crypto::chacha20_poly1305_encrypt(&fam_key, &nonce, aad.as_bytes(), pt).unwrap();
    assert_eq!(b64u_enc(&ct), v["envelope"]["expected"]["ct"].as_str().unwrap());
    let opened = crypto::chacha20_poly1305_decrypt(&fam_key, &nonce, aad.as_bytes(), &ct).unwrap();
    assert_eq!(opened, pt);

    // Ed25519 signed request
    let canonical = v["signedRequest"]["canonical"].as_str().unwrap().as_bytes();
    let sig = crypto::ed25519_sign(&seed, canonical).unwrap();
    assert_eq!(b64u_enc(&sig), v["signedRequest"]["signature"].as_str().unwrap());
    assert!(crypto::ed25519_verify(&pub_key, canonical, &sig));
}

#[test]
fn backup_test_vectors_match_byte_for_byte() {
    let path = repo_root().join("docs/test-vectors/backup.json");
    let v: Value = serde_json::from_str(&std::fs::read_to_string(path).unwrap()).unwrap();

    let code = v["codeNormalized"].as_str().unwrap().as_bytes();
    let salt = b64u_dec(v["salt"].as_str().unwrap());
    let nonce = b64u_dec(v["nonce"].as_str().unwrap());
    let iter = v["iterations"].as_u64().unwrap() as u32;
    let derived = crypto::pbkdf2_hmac_sha256(code, &salt, iter, 32).unwrap();
    assert_eq!(b64u_enc(&derived), v["derivedKey"].as_str().unwrap());

    let aad = format!("safeframe-backup-v1|{}", v["familyId"].as_str().unwrap());
    let pt = v["plaintext"].as_str().unwrap().as_bytes();
    let ct = crypto::chacha20_poly1305_encrypt(&derived, &nonce, aad.as_bytes(), pt).unwrap();
    assert_eq!(b64u_enc(&ct), v["ct"].as_str().unwrap());

    let fam_key = b64u_dec(v["familyKey"].as_str().unwrap());
    let proof = crypto::hkdf_sha256(&fam_key, &[], b"safeframe/restore-proof/v1", 32).unwrap();
    assert_eq!(b64u_enc(&proof), v["proof"].as_str().unwrap());
    let verifier = b64u_enc(&crypto::sha256(&proof));
    assert_eq!(verifier, v["verifier"].as_str().unwrap());
}

#[test]
fn text_risk_test_vectors_100_percent_pass() {
    let path = repo_root().join("docs/test-vectors/text-risk.json");
    let v: Value = serde_json::from_str(&std::fs::read_to_string(path).unwrap()).unwrap();

    for case in v["normalize"].as_array().unwrap() {
        let inp = case["input"].as_str().unwrap();
        let exp = case["expected"].as_str().unwrap();
        assert_eq!(text_risk::normalize(inp), exp, "normalize mismatch for {inp:?}");
    }

    let cat_id = |s: &str| match s {
        "BULLYING" => 0,
        "GROOMING" => 1,
        "PERSONAL_DATA" => 2,
        "SELF_HARM" => 3,
        _ => panic!("unknown category {s}"),
    };
    let lvl_id = |s: &str| match s {
        "NONE" => 0,
        "LOW" => 1,
        "MEDIUM" => 2,
        "HIGH" => 3,
        _ => panic!("unknown level {s}"),
    };

    for case in v["risk"].as_array().unwrap() {
        let text = case["text"].as_str().unwrap();
        let exp_cat = cat_id(case["category"].as_str().unwrap());
        let min_lvl = lvl_id(case["atLeast"].as_str().unwrap());
        let out = text_risk::classify_default(text);
        assert_eq!(out.category, exp_cat, "wrong category for {text:?}: {out:?}");
        assert!(out.level >= min_lvl, "level too low for {text:?}: got {}, need >= {}", out.level, min_lvl);
    }

    for text in v["noNudge"].as_array().unwrap() {
        let t = text.as_str().unwrap();
        let out = text_risk::classify_default(t);
        assert!(out.level < text_risk::LEVEL_MEDIUM, "false nudge for {t:?}: {out:?}");
    }
}

#[test]
fn tile_pack_rgba_1to1_matches_argb_bit_identically() {
    let size = 320usize;
    let mut rgba = vec![0u8; size * size * 4];
    let mut argb = vec![0u32; size * size];
    for i in 0..(size * size) {
        let r = ((i * 37) & 0xFF) as u8;
        let g = ((i * 73 + 11) & 0xFF) as u8;
        let b = ((i * 19 + 5) & 0xFF) as u8;
        rgba[i * 4] = r;
        rgba[i * 4 + 1] = g;
        rgba[i * 4 + 2] = b;
        rgba[i * 4 + 3] = 255;
        argb[i] = 0xFF00_0000 | ((r as u32) << 16) | ((g as u32) << 8) | (b as u32);
    }

    let mut out1 = vec![0.0f32; 3 * size * size];
    let mut out2 = vec![0.0f32; 3 * size * size];
    let mut cached_argb = vec![0u32; size * size];

    assert!(tile_pack::pack_argb_to_chw(&argb, size, size, 0, 0, size, &mut out1));
    assert!(tile_pack::pack_rgba_crop_to_chw(
        &rgba, size, size, size * 4, 0, 0, size, size, size, size, 0, 0, size, &mut out2, &mut cached_argb
    ));

    assert_eq!(cached_argb, argb);
    for (i, (&a, &b)) in out1.iter().zip(out2.iter()).enumerate() {
        assert_eq!(a.to_bits(), b.to_bits(), "bit diff at {i}: {a} vs {b}");
    }
}

#[test]
fn collect_lane_and_nms_and_skin_and_change_and_dns_sanity() {
    // Skin check: warm skin vs blue shirt
    let skin_px = vec![0xFF_E0_A8_82u32; 64 * 64];
    let blue_px = vec![0xFF_20_40_D0u32; 64 * 64];
    assert!(skin_edge::ratio_for(skin_edge::RULE_SKIN, &skin_px, 64, 0, 0, 64, 64) > 0.99);
    assert!(skin_edge::ratio_for(skin_edge::RULE_SKIN, &blue_px, 64, 0, 0, 64, 64) < 0.01);

    // Collect lane synthetic tensor
    let mut tensor = vec![0.0f32; NUM_CHANNELS * NUM_ANCHORS];
    tensor[10] = 160.0; // cx
    tensor[NUM_ANCHORS + 10] = 160.0; // cy
    tensor[2 * NUM_ANCHORS + 10] = 80.0; // w
    tensor[3 * NUM_ANCHORS + 10] = 80.0; // h
    tensor[(4 + 3) * NUM_ANCHORS + 10] = 0.85; // BREAST_EXPOSED
    let tile_px = vec![0xFF_E0_A8_82u32; 320 * 320];
    let mut dst = CollectedLane::new();
    assert!(collect_lane(
        &tensor, &tile_px, 320, 320, 0, 0, 0.0, 0.0, 1.0, 1.0, 1.0, 1.0, false, skin_edge::RULE_SKIN, &mut dst
    ));
    assert_eq!(dst.cand_count, 1);
    assert_eq!(dst.cls[0], 3);
    assert!(dst.skin[0] > 0.99);

    // Greedy NMS
    let mut ord = [0i32; 2];
    let mut keep = [0i32; 2];
    let kept = greedy_nms(
        &[0.9, 0.7], &[0.1, 0.12], &[0.1, 0.12], &[0.5, 0.52], &[0.5, 0.52],
        2, 0.45, &mut ord, &mut keep, 2, Some(&[1, 1]),
    );
    assert_eq!(kept, 1);
    assert_eq!(keep[0], 0);

    // MaskMerge + unionCoverage
    let groups = mask_merge_group_indices(&[0.0, 0.0, 100.0, 100.0, 105.0, 0.0, 200.0, 100.0], 2, 28, 10, 1080 * 2400);
    assert_eq!(groups, vec![vec![0, 1]]);
    let cov = union_coverage(&[0, 0, 500, 1000], 1, 1000, 1000);
    assert!((cov - 0.5).abs() < 0.05);

    // ChangeDetector + blackShare + ringSignature
    let mut cd = NativeChangeDetector::new(64, 36, 0.8, 2.5);
    let f1 = vec![0xFF_80_80_80u32; 64 * 36];
    let r1 = cd.evaluate_argb_pixels(&f1, 1000);
    assert!(r1.changed);
    assert!(r1.last_frame_blank);
    assert!(r1.last_frame_changed_strongly);
    assert_eq!(r1.last_changed_share, 0.0);
    assert_eq!(r1.last_strong_changed_share, 0.0);
    assert_eq!(r1.last_strong_changed_rows, 0);
    assert_eq!(r1.last_strong_block_mask, 0);
    let r2 = cd.evaluate_argb_pixels(&f1, 1100);
    assert!(!r2.changed);

    let black_rgba = vec![0u8; 64 * 64 * 4];
    assert_eq!(black_share_rgba(&black_rgba, 64, 64, 64 * 4, 0.2, 0.2, 0.8, 0.8), 1.0);
    let mut ring = [0i32; 24];
    assert!(ring_signature_rgba(&black_rgba, 64, 64, 64 * 4, 0.2, 0.2, 0.8, 0.8, &[0.1, 0.1, 0.9, 0.9], &mut ring));

    // DNS roundtrip
    let mut pkt = [0u8; 64];
    let payload = b"dns-query";
    let len = dns_packet::build_udp(&mut pkt, 0x0A000001, 53, 0x0A000002, 54321, payload, payload.len(), 7).unwrap();
    let parsed = dns_packet::parse_udp(&pkt, len).unwrap();
    assert_eq!(parsed.src_port, 53);
    assert_eq!(parsed.dst_port, 54321);
    assert_eq!(parsed.payload_length as usize, payload.len());
    assert_eq!(dns_packet::checksum(&pkt, 0, 20), 0);

    // Keyboard OSA distance
    let pm = [0u32; 26];
    assert_eq!(keyboard_math::osa_distance(b"hulye", b"hulye", &pm, 2.0), 0.0);
    assert_eq!(keyboard_math::osa_distance(b"hte", b"the", &pm, 2.0), 0.8);
}

#[test]
fn collect_lane_dense_candidates_keep_exact_anchor_order_and_cap() {
    let scores: Vec<f32> = (0..NUM_ANCHORS)
        .map(|col| 0.4f32 + col as f32 * 0.0001f32)
        .collect();
    let mut tensor = vec![0.0f32; NUM_CHANNELS * NUM_ANCHORS];
    for col in 0..NUM_ANCHORS {
        tensor[col] = 40.0 + (col % 4 * 80) as f32;
        tensor[NUM_ANCHORS + col] = 40.0 + ((col / 4) % 4 * 80) as f32;
        tensor[2 * NUM_ANCHORS + col] = 40.0;
        tensor[3 * NUM_ANCHORS + col] = 40.0;
        tensor[(4 + 3) * NUM_ANCHORS + col] = scores[col];
    }

    let pixels = vec![0xFF_E0_A8_82u32; 320 * 320];
    let mut dst = CollectedLane::new();
    assert!(collect_lane(
        &tensor, &pixels, 320, 320, 0, 0, 0.0, 0.0, 1.0, 1.0, 1.0, 1.0,
        false, skin_edge::RULE_SKIN, &mut dst,
    ));
    assert_eq!(dst.cand_count, MAX_CANDIDATES);

    // Independent reference for the former ascending-active-column path and its weakest-slot cap.
    let mut expected: Vec<(usize, f32)> = Vec::with_capacity(MAX_CANDIDATES);
    for (col, &score) in scores.iter().enumerate().take(NUM_ANCHORS) {
        if expected.len() < MAX_CANDIDATES {
            expected.push((col, score));
            continue;
        }
        let mut min_idx = 0usize;
        for i in 1..MAX_CANDIDATES {
            if expected[i].1 < expected[min_idx].1 {
                min_idx = i;
            }
        }
        if expected[min_idx].1 >= score {
            continue;
        }
        expected[min_idx] = (col, score);
    }
    assert!(expected.iter().any(|(col, _)| *col >= MAX_CANDIDATES));

    for (slot, (col, score)) in expected.iter().enumerate() {
        assert_eq!(dst.score[slot].to_bits(), score.to_bits(), "score slot {slot}");
        assert_eq!(dst.cls[slot], 3, "class slot {slot}");
        let cx = 40.0 + (*col % 4 * 80) as f32;
        let cy = 40.0 + ((*col / 4) % 4 * 80) as f32;
        let inv = 1.0f32 / 320.0f32;
        let l = (cx - 40.0 * 0.5).clamp(0.0, 320.0) * inv;
        let t = (cy - 40.0 * 0.5).clamp(0.0, 320.0) * inv;
        let r = (cx + 40.0 * 0.5).clamp(0.0, 320.0) * inv;
        let b = (cy + 40.0 * 0.5).clamp(0.0, 320.0) * inv;
        assert_eq!(dst.l[slot].to_bits(), l.to_bits(), "left slot {slot} col {col}");
        assert_eq!(dst.t[slot].to_bits(), t.to_bits(), "top slot {slot} col {col}");
        assert_eq!(dst.r[slot].to_bits(), r.to_bits(), "right slot {slot} col {col}");
        assert_eq!(dst.b[slot].to_bits(), b.to_bits(), "bottom slot {slot} col {col}");
    }

    // The same destination can be reused immediately: counts and the published prefix are reset,
    // while stale values beyond the new prefix are never copied back by the JNI bridge.
    let mut single = vec![0.0f32; NUM_CHANNELS * NUM_ANCHORS];
    single[7] = 160.0;
    single[NUM_ANCHORS + 7] = 160.0;
    single[2 * NUM_ANCHORS + 7] = 80.0;
    single[3 * NUM_ANCHORS + 7] = 80.0;
    single[(4 + 3) * NUM_ANCHORS + 7] = 0.9;
    assert!(collect_lane(
        &single, &pixels, 320, 320, 0, 0, 0.0, 0.0, 1.0, 1.0, 1.0, 1.0,
        false, skin_edge::RULE_SKIN, &mut dst,
    ));
    assert_eq!(dst.cand_count, 1);
    assert_eq!(dst.face_count, 0);
    assert_eq!(dst.cls[0], 3);
    assert_eq!(dst.score[0].to_bits(), 0.9f32.to_bits());
}

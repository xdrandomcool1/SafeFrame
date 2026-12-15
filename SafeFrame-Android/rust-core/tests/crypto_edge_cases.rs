//! 3.6.0: crypto edge cases the native path must reject exactly like BouncyCastle.

use safeframe_native::crypto;

#[test]
fn x25519_small_order_peer_is_rejected() {
    // RFC 7748 / Wycheproof low-order points: the shared secret is all zero, so the native path
    // must answer None (BouncyCastle throws on the same input).
    let low_order: [[u8; 32]; 3] = [
        [0u8; 32],
        {
            let mut p = [0u8; 32];
            p[0] = 1;
            p
        },
        [
            0xe0, 0xeb, 0x7a, 0x7c, 0x3b, 0x41, 0xb8, 0xae, 0x16, 0x56, 0xe3, 0xfa, 0xf1, 0x9f, 0xc4, 0x6a, 0xda,
            0x09, 0x8d, 0xeb, 0x9c, 0x32, 0xb1, 0xfd, 0x86, 0x62, 0x05, 0x16, 0x5f, 0x49, 0xb8, 0x00,
        ],
    ];
    for p in low_order.iter() {
        assert!(crypto::x25519_shared_secret(&[0x42u8; 32], p).is_none());
    }
    // An ordinary peer still works.
    let peer = crypto::x25519_public_from_private(&[9u8; 32]).unwrap();
    assert!(crypto::x25519_shared_secret(&[0x42u8; 32], &peer).is_some());
}

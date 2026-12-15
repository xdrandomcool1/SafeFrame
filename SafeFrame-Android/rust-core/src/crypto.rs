//! Native Rust E2E cryptography replacing pure-JVM BouncyCastle hot paths:
//! Ed25519, X25519, ChaCha20-Poly1305 (IETF), SHA-256, HKDF-SHA256, and PBKDF2-HMAC-SHA256.
//!
//! All temporary secret keys are zeroized on drop. Byte-for-byte compatible with
//! `docs/test-vectors/envelope.json` and `docs/test-vectors/backup.json`.

use chacha20poly1305::aead::{AeadInPlace, KeyInit};
use chacha20poly1305::{ChaCha20Poly1305, Key, Nonce, Tag};
use ed25519_dalek::{Signature, Signer, SigningKey, Verifier, VerifyingKey};
use hkdf::Hkdf;
use hmac::Hmac;
use pbkdf2::pbkdf2;
use sha2::{Digest, Sha256};
use x25519_dalek::{PublicKey as X25519PublicKey, StaticSecret};
use zeroize::Zeroize;

pub fn sha256(data: &[u8]) -> [u8; 32] {
    let mut hasher = Sha256::new();
    hasher.update(data);
    hasher.finalize().into()
}

pub fn ed25519_public_from_seed(seed: &[u8]) -> Option<[u8; 32]> {
    if seed.len() != 32 {
        return None;
    }
    let mut arr = [0u8; 32];
    arr.copy_from_slice(seed);
    let sk = SigningKey::from_bytes(&arr);
    let pk = sk.verifying_key().to_bytes();
    arr.zeroize();
    Some(pk)
}

pub fn ed25519_sign(seed: &[u8], message: &[u8]) -> Option<[u8; 64]> {
    if seed.len() != 32 {
        return None;
    }
    let mut arr = [0u8; 32];
    arr.copy_from_slice(seed);
    let sk = SigningKey::from_bytes(&arr);
    let sig = sk.sign(message).to_bytes();
    arr.zeroize();
    Some(sig)
}

pub fn ed25519_verify(public_key: &[u8], message: &[u8], signature: &[u8]) -> bool {
    if public_key.len() != 32 || signature.len() != 64 {
        return false;
    }
    let mut pk_arr = [0u8; 32];
    pk_arr.copy_from_slice(public_key);
    let vk = match VerifyingKey::from_bytes(&pk_arr) {
        Ok(v) => v,
        Err(_) => return false,
    };
    let mut sig_arr = [0u8; 64];
    sig_arr.copy_from_slice(signature);
    let sig = Signature::from_bytes(&sig_arr);
    vk.verify(message, &sig).is_ok()
}

pub fn x25519_public_from_private(private_key: &[u8]) -> Option<[u8; 32]> {
    if private_key.len() != 32 {
        return None;
    }
    let mut arr = [0u8; 32];
    arr.copy_from_slice(private_key);
    let secret = StaticSecret::from(arr);
    let public = X25519PublicKey::from(&secret).to_bytes();
    arr.zeroize();
    Some(public)
}

pub fn x25519_shared_secret(private_key: &[u8], peer_public: &[u8]) -> Option<[u8; 32]> {
    if private_key.len() != 32 || peer_public.len() != 32 {
        return None;
    }
    let mut priv_arr = [0u8; 32];
    priv_arr.copy_from_slice(private_key);
    let mut pub_arr = [0u8; 32];
    pub_arr.copy_from_slice(peer_public);
    let secret = StaticSecret::from(priv_arr);
    let peer = X25519PublicKey::from(pub_arr);
    let shared_secret = secret.diffie_hellman(&peer);
    priv_arr.zeroize();
    // 3.6.0: a small-order peer key yields the all-zero (non-contributory) secret. BouncyCastle's
    // X25519Agreement rejects it with IllegalStateException; answer None so the Kotlin caller
    // falls back to that reference behaviour instead of using a zero key.
    if !shared_secret.was_contributory() {
        return None;
    }
    Some(shared_secret.to_bytes())
}

/// IETF ChaCha20-Poly1305 AEAD encrypt: returns `ciphertext || 16-byte tag`.
pub fn chacha20_poly1305_encrypt(
    key: &[u8],
    nonce: &[u8],
    aad: &[u8],
    plaintext: &[u8],
) -> Option<Vec<u8>> {
    if key.len() != 32 || nonce.len() != 12 {
        return None;
    }
    let cipher = ChaCha20Poly1305::new(Key::from_slice(key));
    let mut buf = Vec::with_capacity(plaintext.len() + 16);
    buf.extend_from_slice(plaintext);
    let tag = cipher
        .encrypt_in_place_detached(Nonce::from_slice(nonce), aad, &mut buf)
        .ok()?;
    buf.extend_from_slice(tag.as_slice());
    Some(buf)
}

/// IETF ChaCha20-Poly1305 AEAD decrypt: input is `ciphertext || 16-byte tag`.
/// Returns `None` on tampered ciphertext, wrong AAD, or wrong key.
pub fn chacha20_poly1305_decrypt(
    key: &[u8],
    nonce: &[u8],
    aad: &[u8],
    ciphertext_and_tag: &[u8],
) -> Option<Vec<u8>> {
    if key.len() != 32 || nonce.len() != 12 || ciphertext_and_tag.len() < 16 {
        return None;
    }
    let cipher = ChaCha20Poly1305::new(Key::from_slice(key));
    let ct_len = ciphertext_and_tag.len() - 16;
    let mut buf = ciphertext_and_tag[..ct_len].to_vec();
    let tag = Tag::from_slice(&ciphertext_and_tag[ct_len..]);
    cipher
        .decrypt_in_place_detached(Nonce::from_slice(nonce), aad, &mut buf, tag)
        .ok()?;
    Some(buf)
}

/// HKDF-SHA256 matching BouncyCastle `HKDFBytesGenerator(SHA256Digest())`.
pub fn hkdf_sha256(ikm: &[u8], salt: &[u8], info: &[u8], length: usize) -> Option<Vec<u8>> {
    if length == 0 || length > 255 * 32 {
        return None;
    }
    let salt_opt = if salt.is_empty() { None } else { Some(salt) };
    let hk = Hkdf::<Sha256>::new(salt_opt, ikm);
    let mut okm = vec![0u8; length];
    hk.expand(info, &mut okm).ok()?;
    Some(okm)
}

/// PBKDF2-HMAC-SHA256 matching `FamilyBackup.derive` (600,000 rounds in production).
pub fn pbkdf2_hmac_sha256(
    password: &[u8],
    salt: &[u8],
    iterations: u32,
    key_len: usize,
) -> Option<Vec<u8>> {
    if iterations == 0 || key_len == 0 || key_len > 1024 {
        return None;
    }
    let mut out = vec![0u8; key_len];
    pbkdf2::<Hmac<Sha256>>(password, salt, iterations, &mut out).ok()?;
    Some(out)
}

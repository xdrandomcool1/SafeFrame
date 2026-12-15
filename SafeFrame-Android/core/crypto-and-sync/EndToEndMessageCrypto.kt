package com.childsafety.engine.core.crypto

import com.childsafety.engine.nativebridge.SafeFrameNative
import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Wire primitives from docs/PAIRING_PROTOCOL.md. Mirrored in SafeFrameKit (Swift) and
 * SafeFrame-Backend/src/api/signature-crypto.ts; all three must reproduce docs/test-vectors/envelope.json.
 */
object WireCrypto {

    private val random = SecureRandom()

    fun b64u(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    fun unb64u(text: String): ByteArray = Base64.getUrlDecoder().decode(text)
    fun sha256(bytes: ByteArray): ByteArray {
        if (SafeFrameNative.enabled) {
            SafeFrameNative.nativeSha256(bytes)?.let { return it }
        }
        return MessageDigest.getInstance("SHA-256").digest(bytes)
    }
    fun randomBytes(n: Int): ByteArray = ByteArray(n).also(random::nextBytes)

    /** First 22 chars of base64url(SHA-256(ed25519 public key)). */
    fun deviceId(ed25519Public: ByteArray): String = b64u(sha256(ed25519Public)).substring(0, 22)

    // --- keys ---

    class SigningKey(val seed: ByteArray) {
        private val private: Ed25519PrivateKeyParameters by lazy { Ed25519PrivateKeyParameters(seed, 0) }
        val publicKey: ByteArray = (if (SafeFrameNative.enabled) SafeFrameNative.nativeEd25519Public(seed) else null)
            ?: private.generatePublicKey().encoded

        fun sign(message: ByteArray): ByteArray {
            if (SafeFrameNative.enabled) {
                SafeFrameNative.nativeEd25519Sign(seed, message)?.let { return it }
            }
            return Ed25519Signer().run {
                init(true, private)
                update(message, 0, message.size)
                generateSignature()
            }
        }

        companion object {
            fun generate() = SigningKey(randomBytes(32))
        }
    }

    class AgreementKey(val privateKey: ByteArray) {
        val publicKey: ByteArray = (if (SafeFrameNative.enabled) SafeFrameNative.nativeX25519Public(privateKey) else null)
            ?: X25519PrivateKeyParameters(privateKey, 0).generatePublicKey().encoded

        fun sharedSecret(peerPublic: ByteArray): ByteArray {
            if (SafeFrameNative.enabled) {
                // 3.6.0: an all-zero result (small-order peer key) is never returned from the
                // native path: BouncyCastle rejects it with IllegalStateException, so the native
                // result is only used when it is contributory and the reference decides otherwise.
                SafeFrameNative.nativeX25519Shared(privateKey, peerPublic)?.let { if (!it.isAllZero()) return it }
            }
            val agreement = X25519Agreement()
            agreement.init(X25519PrivateKeyParameters(privateKey, 0))
            return ByteArray(agreement.agreementSize).also {
                agreement.calculateAgreement(X25519PublicKeyParameters(peerPublic, 0), it, 0)
            }
        }

        companion object {
            fun generate() = AgreementKey(randomBytes(32))
        }
    }

    /**
     * 3.6.0: verification always runs on BouncyCastle. ed25519-dalek's `verify` and BouncyCastle
     * differ on edge cases (small-order / non-canonical public keys and R points), and verify is
     * not on a hot path, so the reference implementation that every existing signature was checked
     * with stays the only judge. Signing and key derivation are deterministic (RFC 8032) and
     * byte-identical on both paths, so they keep the native fast path.
     */
    fun verify(ed25519Public: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        return runCatching {
            Ed25519Signer().run {
                init(false, Ed25519PublicKeyParameters(ed25519Public, 0))
                update(message, 0, message.size)
                verifySignature(signature)
            }
        }.getOrDefault(false)
    }

    // --- signed requests ---

    fun canonicalRequest(method: String, pathAndQuery: String, timestamp: String, nonce: String, body: ByteArray): String =
        listOf("SF1", method.uppercase(), pathAndQuery, timestamp, nonce, sha256(body).toHex()).joinToString("\n")

    // --- envelope ---

    data class Header(val familyId: String, val sender: String, val id: String, val ts: Long) {
        fun aad(): ByteArray = "SF1|$familyId|$sender|$id|$ts".toByteArray(Charsets.UTF_8)
    }

    data class Envelope(
        val v: Int = 1,
        val id: String,
        val familyId: String,
        val sender: String,
        val ts: Long,
        val nonce: String,
        val ct: String
    ) {
        val header: Header get() = Header(familyId, sender, id, ts)
    }

    fun seal(key: ByteArray, header: Header, plaintext: ByteArray, nonce: ByteArray = randomBytes(12)): Envelope {
        require(key.size == 32 && nonce.size == 12) { "bad key or nonce length" }
        val ct = aead(true, key, nonce, header.aad(), plaintext)
        return Envelope(1, header.id, header.familyId, header.sender, header.ts, b64u(nonce), b64u(ct))
    }

    /** Throws if the tag does not verify (tampered ciphertext or header, wrong key). */
    fun open(key: ByteArray, envelope: Envelope): ByteArray =
        aead(false, key, unb64u(envelope.nonce), envelope.header.aad(), unb64u(envelope.ct))

    /** ChaCha20-Poly1305 (IETF); ciphertext with the 16-byte tag appended. Throws on a bad tag. */
    internal fun aead(encrypt: Boolean, key: ByteArray, nonce: ByteArray, aad: ByteArray, input: ByteArray): ByteArray {
        if (SafeFrameNative.enabled) {
            val res = if (encrypt) {
                SafeFrameNative.nativeAeadSeal(key, nonce, aad, input)
            } else {
                SafeFrameNative.nativeAeadOpen(key, nonce, aad, input)
            }
            // 3.6.0: null (bad tag, bad lengths or an internal error) falls through to the
            // BouncyCastle path, which throws exactly the exception it always threw
            // (InvalidCipherTextException on a bad tag) or succeeds if the native side failed.
            if (res != null) return res
        }
        val cipher = ChaCha20Poly1305()
        cipher.init(encrypt, AEADParameters(KeyParameter(key), 128, nonce, aad))
        val out = ByteArray(cipher.getOutputSize(input.size))
        val n = cipher.processBytes(input, 0, input.size, out, 0)
        val total = n + cipher.doFinal(out, n)
        return if (total == out.size) out else out.copyOf(total)
    }

    // --- pairing ---

    fun hkdf(ikm: ByteArray, salt: ByteArray, info: String, length: Int): ByteArray {
        if (SafeFrameNative.enabled) {
            SafeFrameNative.nativeHkdfSha256(ikm, salt, info.toByteArray(Charsets.UTF_8), length)?.let { return it }
        }
        val gen = HKDFBytesGenerator(SHA256Digest())
        gen.init(HKDFParameters(ikm, salt, info.toByteArray(Charsets.UTF_8)))
        return ByteArray(length).also { gen.generateBytes(it, 0, length) }
    }

    fun pairKey(shared: ByteArray, sid: String): ByteArray =
        hkdf(shared, sid.toByteArray(Charsets.UTF_8), "safeframe/pair/v1", 32)

    /** 24 SAS bits → four 6-bit indices into [SAS_EMOJI]. */
    fun sasIndices(shared: ByteArray, sid: String): List<Int> {
        val b = hkdf(shared, sid.toByteArray(Charsets.UTF_8), "safeframe/sas/v1", 3)
        val bits = (b[0].toInt() and 0xff shl 16) or (b[1].toInt() and 0xff shl 8) or (b[2].toInt() and 0xff)
        return listOf(18, 12, 6, 0).map { (bits shr it) and 0x3f }
    }

    val SAS_EMOJI = listOf(
        "🐶", "🐱", "🐭", "🐹", "🐰", "🦊", "🐻", "🐼", "🐨", "🐯", "🦁", "🐮", "🐷", "🐸", "🐵", "🐔",
        "🐧", "🐦", "🐤", "🦆", "🦉", "🐴", "🦄", "🐝", "🐛", "🦋", "🐌", "🐞", "🐢", "🐍", "🐙", "🦀",
        "🐬", "🐳", "🐟", "🦈", "🐊", "🦒", "🐘", "🦔", "🌵", "🌲", "🌴", "🍀", "🍁", "🍄", "🌻", "🌙",
        "⭐", "🔥", "🌈", "⛄", "🍎", "🍋", "🍉", "🍇", "🍓", "🥕", "🌽", "🍩", "🎈", "🎁", "⚽", "🚀"
    )

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    private fun ByteArray.isAllZero(): Boolean {
        var acc = 0
        for (b in this) acc = acc or b.toInt()
        return acc == 0
    }
}

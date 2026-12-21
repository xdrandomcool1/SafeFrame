package com.childsafety.engine.core.crypto

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * The parent recovery code (the "forgot PIN" emergency unlock on the child's phone): generation,
 * normalization, hashing and verification. Pure JVM logic, mirrored by tests in
 * core/tests/RecoveryCodeCryptoTest.kt. The Android vault ([ParentPinAndLockManager]) stores the
 * produced record in SharedPreferences; nothing here touches Android APIs or the wire.
 *
 * Storage format (the string kept under `vault_recovery_hash`):
 * - `v2$<base64>` — PBKDF2-HMAC-SHA256 over the normalized code, 100 000 iterations, random
 *   32-byte salt (salt and iteration count live beside the hash in the vault). Every NEW code
 *   uses this format; 12 characters (32^12 ≈ 1.2×10^18) so offline brute-force is infeasible
 *   even before the key stretching.
 * - `v1$<hex>` or bare `<hex>` — the legacy plain SHA-256 of the dashed 8-character code
 *   (32^8 ≈ 1.1×10^12, no salt, no stretching). Still accepted at verification so existing
 *   users are not locked out; transparently upgraded to v2 on the next successful unlock.
 *
 * The recovery code never leaves the phone that generated it (unlike the PIN record, which
 * syncs as `pin_update`); it is not part of any wire message.
 */
object RecoveryCodeCrypto {

    /** New code length: 12 characters in 3 groups of 4 (`XXXX-XXXX-XXXX`). */
    const val CODE_LENGTH = 12
    /** Legacy code length, still accepted at verification. */
    const val LEGACY_CODE_LENGTH = 8
    const val GROUP_SIZE = 4

    /** PBKDF2 parameters, identical to the PIN vault's (PBKDF2_ITERATIONS there). */
    const val PBKDF2_ITERATIONS = 100_000
    const val PBKDF2_KEY_LENGTH_BITS = 256
    const val SALT_BYTES = 32

    /** Stored-hash format labels. */
    const val V2_PREFIX = "v2$"
    const val V1_PREFIX = "v1$"

    /** Unambiguous alphabet: no O/0, I/1 (the same convention as the pairing and migration codes). */
    const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

    private val random = SecureRandom()
    private val b64 = Base64.getEncoder().withoutPadding()
    private val b64Decoder = Base64.getDecoder()

    /** A fresh random code for display: `XXXX-XXXX-XXXX`. Shown once, never stored in plaintext. */
    fun generate(): String {
        val groups = (0 until CODE_LENGTH / GROUP_SIZE).map {
            (0 until GROUP_SIZE).map { ALPHABET[random.nextInt(ALPHABET.length)] }.joinToString("")
        }
        return groups.joinToString("-")
    }

    /**
     * Canonical form for hashing: uppercase, dashes/spaces/anything non-alphanumeric stripped.
     * Accepts both the new 12-character and the legacy 8-character length so old codes keep
     * working; null when the shape or alphabet is wrong. Users may type the code with or
     * without the dashes — both normalize to the same string.
     */
    fun normalize(input: String): String? {
        val stripped = input.uppercase().filter { it.isLetterOrDigit() }
        if (stripped.length != CODE_LENGTH && stripped.length != LEGACY_CODE_LENGTH) return null
        if (!stripped.all { it in ALPHABET }) return null
        return stripped
    }

    /** Whether [input] is a complete, typeable code (for enabling a UI confirm button). */
    fun isComplete(input: String): Boolean = normalize(input) != null

    /** PBKDF2-HMAC-SHA256 over the normalized code. Returns the raw 32-byte derived key. */
    fun pbkdf2Hash(normalizedCode: String, salt: ByteArray, iterations: Int): ByteArray {
        require(salt.size >= 16) { "salt too short" }
        require(iterations in 10_000..2_000_000) { "iterations out of range" }
        val spec = PBEKeySpec(normalizedCode.toCharArray(), salt, iterations, PBKDF2_KEY_LENGTH_BITS)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    /** A complete fresh v2 record for a plaintext code: stored hash, salt and iterations. */
    data class SealedV2(val storedHash: String, val saltB64: String, val iterations: Int)

    /**
     * Seals a plaintext recovery code as a v2 record (PBKDF2, fresh random salt). The caller
     * stores all three fields; the plaintext is shown once and never persisted.
     */
    fun seal(plaintextCode: String, iterations: Int = PBKDF2_ITERATIONS): SealedV2 {
        val normalized = normalize(plaintextCode)
            ?: throw IllegalArgumentException("bad recovery code shape")
        val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
        val hash = pbkdf2Hash(normalized, salt, iterations)
        return SealedV2(
            storedHash = V2_PREFIX + b64.encodeToString(hash),
            saltB64 = b64.encodeToString(salt),
            iterations = iterations
        )
    }

    /** The result of checking a typed code against a stored record. */
    sealed class VerifyResult {
        /** Match. [upgrade] is a fresh v2 record to store when the match was against a legacy v1 hash. */
        data class Match(val upgrade: SealedV2?) : VerifyResult()
        object Mismatch : VerifyResult()
        /** The stored record is malformed (fail closed). */
        object MalformedStore : VerifyResult()
    }

    /**
     * Verifies a typed code against the stored hash string.
     *
     * [storedHash] is the raw `vault_recovery_hash` value (`v2$…`, `v1$…` or bare hex).
     * [saltB64] and [iterations] are the v2 parameters stored beside it (null for v1 records).
     *
     * On a legacy v1 match, returns [VerifyResult.Match] carrying a replacement [SealedV2] so
     * the caller can transparently re-store the hash as PBKDF2 — the plaintext is available
     * right here, the only moment an upgrade is possible without asking the user again.
     */
    fun verify(
        typedCode: String,
        storedHash: String,
        saltB64: String?,
        iterations: Int
    ): VerifyResult {
        val normalized = normalize(typedCode) ?: return VerifyResult.Mismatch
        return when {
            storedHash.startsWith(V2_PREFIX) -> verifyV2(normalized, storedHash, saltB64, iterations)
            else -> verifyV1Legacy(typedCode, normalized, storedHash)
        }
    }

    private fun verifyV2(normalized: String, storedHash: String, saltB64: String?, iterations: Int): VerifyResult {
        val salt = saltB64?.let { runCatching { b64Decoder.decode(it) }.getOrNull() }
            ?: return VerifyResult.MalformedStore
        val expected = runCatching {
            b64Decoder.decode(storedHash.substring(V2_PREFIX.length))
        }.getOrNull() ?: return VerifyResult.MalformedStore
        if (expected.size != PBKDF2_KEY_LENGTH_BITS / 8) return VerifyResult.MalformedStore
        val candidate = runCatching { pbkdf2Hash(normalized, salt, iterations) }.getOrNull()
            ?: return VerifyResult.MalformedStore
        return if (MessageDigest.isEqual(expected, candidate)) VerifyResult.Match(null) else VerifyResult.Mismatch
    }

    /**
     * Legacy plain-SHA-256 verification. The original code hashed the dashed display form
     * (`ABCD-EFGH`), so both the as-typed form and the re-dashed canonical form are tried —
     * users who typed their 8-character code without the dash must not be locked out.
     */
    private fun verifyV1Legacy(typedCode: String, normalized: String, storedHash: String): VerifyResult {
        val expectedHex = if (storedHash.startsWith(V1_PREFIX)) storedHash.substring(V1_PREFIX.length) else storedHash
        if (!expectedHex.matches(Regex("[0-9a-fA-F]{64}"))) return VerifyResult.MalformedStore

        val candidates = buildList {
            add(typedCode.trim().uppercase()) // as typed (the original hash included the dash)
            if (normalized.length == LEGACY_CODE_LENGTH) {
                add(normalized.chunked(GROUP_SIZE).joinToString("-")) // re-dashed XXXX-XXXX
            }
            add(normalized) // bare, in case a path hashed without the dash
        }.distinct()

        val expectedBytes = expectedHex.lowercase().toByteArray()
        val match = candidates.any { candidate ->
            val digest = MessageDigest.getInstance("SHA-256").digest(candidate.toByteArray(Charsets.UTF_8))
            val hex = digest.joinToString("") { "%02x".format(it) }
            MessageDigest.isEqual(expectedBytes, hex.toByteArray())
        }
        if (!match) return VerifyResult.Mismatch

        // Upgrade: re-seal the normalized code as v2 PBKDF2 with a fresh salt.
        return VerifyResult.Match(seal(normalized))
    }
}

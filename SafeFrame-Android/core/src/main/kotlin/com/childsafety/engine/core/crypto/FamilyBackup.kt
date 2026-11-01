package com.childsafety.engine.core.crypto

import com.childsafety.engine.core.sync.FamilySecrets
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.PKCS5S2ParametersGenerator
import org.bouncycastle.crypto.params.KeyParameter
import org.json.JSONObject

/**
 * The parent's code-locked family backup for "Visszaállítás Google-fiókból"
 * (docs/PAIRING_PROTOCOL.md, vectors in docs/test-vectors/backup.json; mirrored in SafeFrameKit).
 *
 * - The restore code: 12 Crockford base32 characters (60 bits), shown as XXXX-XXXX-XXXX, known
 *   only to the parent.
 * - Key: PBKDF2-HMAC-SHA256(code, 16-byte salt, 600 000 rounds) → ChaCha20-Poly1305 over
 *   {"familyId","key"} with AAD "safeframe-backup-v1|<familyId>".
 * - Proof: HKDF(familyKey, info "safeframe/restore-proof/v1"). The relay keeps SHA-256(proof) and
 *   only re-admits a phone that opened the backup.
 */
object FamilyBackup {
    const val ITERATIONS = 600_000
    private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
    private const val CODE_LENGTH = 12

    class WrongCode : Exception("wrong restore code")

    fun newCode(): String {
        val bytes = WireCrypto.randomBytes(CODE_LENGTH)
        return String(CharArray(CODE_LENGTH) { ALPHABET[(bytes[it].toInt() and 0xff) % 32] })
    }

    fun display(code: String): String = code.chunked(4).joinToString("-")

    /** Accepts what a person types: lower case, spaces, dashes, O for 0, I/L for 1. */
    fun normalize(input: String): String? {
        val s = input.uppercase().filterNot { it == '-' || it.isWhitespace() }
            .replace('O', '0').replace('I', '1').replace('L', '1')
        return s.takeIf { it.length == CODE_LENGTH && it.all { c -> c in ALPHABET } }
    }

    fun seal(
        code: String,
        family: FamilySecrets,
        iterations: Int = ITERATIONS,
        salt: ByteArray = WireCrypto.randomBytes(16),
        nonce: ByteArray = WireCrypto.randomBytes(12)
    ): String {
        val normalized = requireNotNull(normalize(code)) { "invalid code" }
        val key = derive(normalized, salt, iterations)
        val plain = JSONObject().put("familyId", family.familyId).put("key", WireCrypto.b64u(family.familyKey)).toString()
        val ct = WireCrypto.aead(true, key, nonce, aad(family.familyId), plain.toByteArray(Charsets.UTF_8))
        val blob = JSONObject().put("v", 1).put("iter", iterations).put("salt", WireCrypto.b64u(salt))
            .put("nonce", WireCrypto.b64u(nonce)).put("ct", WireCrypto.b64u(ct)).toString()
        return WireCrypto.b64u(blob.toByteArray(Charsets.UTF_8))
    }

    /** Throws [WrongCode] when the code does not open the backup. */
    fun open(code: String, familyId: String, blob: String): FamilySecrets {
        val normalized = normalize(code) ?: throw WrongCode()
        val o = JSONObject(String(WireCrypto.unb64u(blob), Charsets.UTF_8))
        require(o.optInt("v") == 1) { "unknown backup version" }
        val key = derive(normalized, WireCrypto.unb64u(o.getString("salt")), o.getInt("iter"))
        val plain = try {
            WireCrypto.aead(false, key, WireCrypto.unb64u(o.getString("nonce")), aad(familyId), WireCrypto.unb64u(o.getString("ct")))
        } catch (e: Exception) {
            throw WrongCode()
        }
        val p = JSONObject(String(plain, Charsets.UTF_8))
        require(p.getString("familyId") == familyId) { "family mismatch" }
        return FamilySecrets(familyId, WireCrypto.unb64u(p.getString("key")))
    }

    fun proof(familyKey: ByteArray): ByteArray = WireCrypto.hkdf(familyKey, ByteArray(0), "safeframe/restore-proof/v1", 32)

    fun verifier(familyKey: ByteArray): String = WireCrypto.b64u(WireCrypto.sha256(proof(familyKey)))

    internal fun derive(normalizedCode: String, salt: ByteArray, iterations: Int): ByteArray {
        require(iterations in 1000..5_000_000) { "bad iteration count" }
        val gen = PKCS5S2ParametersGenerator(SHA256Digest())
        gen.init(normalizedCode.toByteArray(Charsets.UTF_8), salt, iterations)
        return (gen.generateDerivedParameters(256) as KeyParameter).key
    }

    private fun aad(familyId: String) = "safeframe-backup-v1|$familyId".toByteArray(Charsets.UTF_8)
}

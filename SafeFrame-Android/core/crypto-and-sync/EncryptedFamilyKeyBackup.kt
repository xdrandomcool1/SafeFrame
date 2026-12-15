package com.childsafety.engine.core.crypto

import com.childsafety.engine.core.sync.FamilySecrets
import com.childsafety.engine.nativebridge.SafeFrameNative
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
 * - 2.18.0, several children: one backup per family, all under one code. The parent's phone keeps
 *   the derived key and its salt ([SealingKey], in its secure store), so a new child's family is
 *   backed up without asking for the code; [openAll] derives once per salt.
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

    /** The code-derived key with its salt and rounds; the blob carries the salt, never the key. */
    class SealingKey(val key: ByteArray, val salt: ByteArray, val iterations: Int) {
        fun toJson(): JSONObject = JSONObject().put("k", WireCrypto.b64u(key)).put("s", WireCrypto.b64u(salt)).put("i", iterations)

        companion object {
            fun fromJson(o: JSONObject) = SealingKey(WireCrypto.unb64u(o.getString("k")), WireCrypto.unb64u(o.getString("s")), o.getInt("i"))
        }
    }

    /** ~1 s of PBKDF2 at [ITERATIONS]: call off the main thread. */
    fun sealingKey(code: String, iterations: Int = ITERATIONS, salt: ByteArray = WireCrypto.randomBytes(16)): SealingKey {
        val normalized = requireNotNull(normalize(code)) { "invalid code" }
        return SealingKey(derive(normalized, salt, iterations), salt, iterations)
    }

    fun seal(
        code: String,
        family: FamilySecrets,
        iterations: Int = ITERATIONS,
        salt: ByteArray = WireCrypto.randomBytes(16),
        nonce: ByteArray = WireCrypto.randomBytes(12)
    ): String = seal(sealingKey(code, iterations, salt), family, nonce)

    /** 2.18.0: seals with a key derived earlier (same salt, fresh nonce): no PBKDF2, no code needed. */
    fun seal(key: SealingKey, family: FamilySecrets, nonce: ByteArray = WireCrypto.randomBytes(12)): String {
        val plain = JSONObject().put("familyId", family.familyId).put("key", WireCrypto.b64u(family.familyKey)).toString()
        val ct = WireCrypto.aead(true, key.key, nonce, aad(family.familyId), plain.toByteArray(Charsets.UTF_8))
        val blob = JSONObject().put("v", 1).put("iter", key.iterations).put("salt", WireCrypto.b64u(key.salt))
            .put("nonce", WireCrypto.b64u(nonce)).put("ct", WireCrypto.b64u(ct)).toString()
        return WireCrypto.b64u(blob.toByteArray(Charsets.UTF_8))
    }

    /** A backup that opened with the code, and the derived key that opened it. */
    class Opened(val secrets: FamilySecrets, val key: SealingKey)

    /**
     * 2.18.0: opens every backup ([familyId] to blob) the code opens, deriving once per salt. Blobs
     * sealed under another code are skipped; throws [WrongCode] when none opens.
     */
    fun openAll(code: String, blobs: Map<String, String>): List<Opened> {
        val normalized = normalize(code) ?: throw WrongCode()
        val keys = HashMap<String, SealingKey>()
        val out = blobs.mapNotNull { (familyId, blob) ->
            runCatching {
                val o = JSONObject(String(WireCrypto.unb64u(blob), Charsets.UTF_8))
                require(o.optInt("v") == 1) { "unknown backup version" }
                val salt = o.getString("salt")
                val iter = o.getInt("iter")
                val key = keys.getOrPut("$salt|$iter") { SealingKey(derive(normalized, WireCrypto.unb64u(salt), iter), WireCrypto.unb64u(salt), iter) }
                Opened(openWith(key.key, familyId, o), key)
            }.getOrNull()
        }
        if (out.isEmpty()) throw WrongCode()
        return out
    }

    /** Throws [WrongCode] when the code does not open the backup. */
    fun open(code: String, familyId: String, blob: String): FamilySecrets {
        val normalized = normalize(code) ?: throw WrongCode()
        val o = JSONObject(String(WireCrypto.unb64u(blob), Charsets.UTF_8))
        require(o.optInt("v") == 1) { "unknown backup version" }
        val key = derive(normalized, WireCrypto.unb64u(o.getString("salt")), o.getInt("iter"))
        return openWith(key, familyId, o)
    }

    private fun openWith(key: ByteArray, familyId: String, o: JSONObject): FamilySecrets {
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
        val pw = normalizedCode.toByteArray(Charsets.UTF_8)
        if (SafeFrameNative.enabled) {
            SafeFrameNative.nativePbkdf2HmacSha256(pw, salt, iterations, 32)?.let { return it }
        }
        val gen = PKCS5S2ParametersGenerator(SHA256Digest())
        gen.init(pw, salt, iterations)
        return (gen.generateDerivedParameters(256) as KeyParameter).key
    }

    private fun aad(familyId: String) = "safeframe-backup-v1|$familyId".toByteArray(Charsets.UTF_8)
}

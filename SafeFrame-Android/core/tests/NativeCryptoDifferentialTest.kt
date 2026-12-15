package com.childsafety.engine

import com.childsafety.engine.core.crypto.FamilyBackup
import com.childsafety.engine.core.crypto.WireCrypto
import com.childsafety.engine.nativebridge.SafeFrameNative
import org.bouncycastle.crypto.InvalidCipherTextException
import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.generators.PKCS5S2ParametersGenerator
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Before
import org.junit.Test
import java.security.MessageDigest
import kotlin.random.Random

/**
 * 3.6.0: the native (Rust) crypto against BouncyCastle 1.78.1, the reference every stored backup
 * and every E2E message so far was made with. Known answers come from docs/test-vectors (the
 * other tests in this module run them through whichever path is active); here each primitive is
 * compared byte for byte on fixed-seed random inputs and on Wycheproof-style edge cases.
 *
 * Skipped when the host library is missing; CI builds it and passes -PrequireNative=true, which
 * turns a missing library into a failure.
 */
class NativeCryptoDifferentialTest {

    private val rng = Random(0x5AFE)

    @Before
    fun requireNative() {
        if (System.getProperty("safeframe.requireNative") == "true") {
            assertTrue("safeframe_native host library must be loaded", SafeFrameNative.isAvailable)
        }
        Assume.assumeTrue("host safeframe_native library not built", SafeFrameNative.isAvailable)
    }

    @After
    fun restore() {
        SafeFrameNative.bypassForBenchmark = false
    }

    private fun bytes(n: Int) = ByteArray(n).also { rng.nextBytes(it) }

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    // --- reference (BouncyCastle) ---

    private fun bcEdPublic(seed: ByteArray) = Ed25519PrivateKeyParameters(seed, 0).generatePublicKey().encoded

    private fun bcEdSign(seed: ByteArray, msg: ByteArray) = Ed25519Signer().run {
        init(true, Ed25519PrivateKeyParameters(seed, 0)); update(msg, 0, msg.size); generateSignature()
    }

    private fun bcEdVerify(pk: ByteArray, msg: ByteArray, sig: ByteArray) = runCatching {
        Ed25519Signer().run { init(false, Ed25519PublicKeyParameters(pk, 0)); update(msg, 0, msg.size); verifySignature(sig) }
    }.getOrDefault(false)

    private fun bcX25519Public(k: ByteArray) = X25519PrivateKeyParameters(k, 0).generatePublicKey().encoded

    private fun bcX25519(k: ByteArray, peer: ByteArray): ByteArray? = runCatching {
        val a = X25519Agreement(); a.init(X25519PrivateKeyParameters(k, 0))
        ByteArray(a.agreementSize).also { a.calculateAgreement(X25519PublicKeyParameters(peer, 0), it, 0) }
    }.getOrNull()

    private fun bcAead(encrypt: Boolean, key: ByteArray, nonce: ByteArray, aad: ByteArray, input: ByteArray): ByteArray? = try {
        val c = ChaCha20Poly1305(); c.init(encrypt, AEADParameters(KeyParameter(key), 128, nonce, aad))
        val out = ByteArray(c.getOutputSize(input.size))
        val n = c.processBytes(input, 0, input.size, out, 0)
        val total = n + c.doFinal(out, n)
        if (total == out.size) out else out.copyOf(total)
    } catch (_: InvalidCipherTextException) {
        null
    }

    private fun bcHkdf(ikm: ByteArray, salt: ByteArray, info: ByteArray, len: Int) =
        HKDFBytesGenerator(SHA256Digest()).run { init(HKDFParameters(ikm, salt, info)); ByteArray(len).also { generateBytes(it, 0, len) } }

    private fun bcPbkdf2(pw: ByteArray, salt: ByteArray, iters: Int) =
        PKCS5S2ParametersGenerator(SHA256Digest()).run { init(pw, salt, iters); (generateDerivedParameters(256) as KeyParameter).key }

    // --- tests ---

    @Test
    fun sha256MatchesJdk() {
        for (len in listOf(0, 1, 55, 56, 63, 64, 65, 1000, 70_000)) {
            val d = bytes(len)
            assertArrayEquals("len=$len", MessageDigest.getInstance("SHA-256").digest(d), SafeFrameNative.nativeSha256(d))
        }
    }

    @Test
    fun ed25519PublicAndSignatureAreByteIdentical() {
        // RFC 8032 test 1 (empty message).
        val seed1 = hex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60")
        assertArrayEquals(hex("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a"), SafeFrameNative.nativeEd25519Public(seed1))
        assertArrayEquals(bcEdSign(seed1, ByteArray(0)), SafeFrameNative.nativeEd25519Sign(seed1, ByteArray(0)))
        repeat(300) { i ->
            val seed = bytes(32)
            val msg = bytes(rng.nextInt(0, 600))
            assertArrayEquals("pub #$i", bcEdPublic(seed), SafeFrameNative.nativeEd25519Public(seed))
            val sig = SafeFrameNative.nativeEd25519Sign(seed, msg)
            assertArrayEquals("sig #$i", bcEdSign(seed, msg), sig)
            assertTrue(bcEdVerify(bcEdPublic(seed), msg, sig!!))
        }
        // Wrong sizes: the native side answers null, the caller then uses BouncyCastle.
        assertNull(SafeFrameNative.nativeEd25519Public(ByteArray(31)))
        assertNull(SafeFrameNative.nativeEd25519Sign(ByteArray(33), ByteArray(1)))
    }

    @Test
    fun ed25519VerifyAgreesOnOrdinaryCases() {
        repeat(200) { i ->
            val seed = bytes(32); val msg = bytes(rng.nextInt(1, 300))
            val pk = bcEdPublic(seed); val sig = bcEdSign(seed, msg)
            assertEquals("valid #$i", bcEdVerify(pk, msg, sig), SafeFrameNative.nativeEd25519Verify(pk, msg, sig))
            val bad = sig.copyOf().also { it[rng.nextInt(64)] = (it[rng.nextInt(64)].toInt() xor (1 shl rng.nextInt(8))).toByte() }
            assertEquals("tampered #$i", bcEdVerify(pk, msg, bad), SafeFrameNative.nativeEd25519Verify(pk, msg, bad))
        }
        // S >= L (non-canonical scalar) must be rejected by both.
        val seed = bytes(32); val msg = bytes(16)
        val sig = bcEdSign(seed, msg)
        val l = hex("edd3f55c1a631258d69cf7a2def9de1400000000000000000000000000000010")
        val forged = sig.copyOf()
        var carry = 0
        for (k in 0 until 32) {
            val v = (sig[32 + k].toInt() and 0xff) + (l[k].toInt() and 0xff) + carry
            forged[32 + k] = v.toByte(); carry = v shr 8
        }
        assertFalse(bcEdVerify(bcEdPublic(seed), msg, forged))
        assertFalse(SafeFrameNative.nativeEd25519Verify(bcEdPublic(seed), msg, forged))
        // WireCrypto.verify is BouncyCastle in 3.6.0 whatever the native side says.
        assertTrue(WireCrypto.verify(bcEdPublic(seed), msg, sig))
        assertFalse(WireCrypto.verify(bcEdPublic(seed), msg, forged))
    }

    @Test
    fun x25519MatchesAndRejectsSmallOrderPeers() {
        // RFC 7748 section 6.1.
        val alice = hex("77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a")
        val bobPub = hex("de9edb7d7b7dc1b4d35b61c2ece435373f8343c85b78674dadfc7e146f882b4f")
        assertArrayEquals(hex("8520f0098930a754748b7ddcb43ef75a0dbf3a0d26381af4eba4a98eaa9b4e6a"), SafeFrameNative.nativeX25519Public(alice))
        assertArrayEquals(hex("4a5d9d5ba4ce2de1728e3bf480350f25e07e21c947d19e3376f09b3c1e161742"), SafeFrameNative.nativeX25519Shared(alice, bobPub))
        repeat(300) { i ->
            val a = bytes(32); val b = bytes(32)
            assertArrayEquals("pub #$i", bcX25519Public(a), SafeFrameNative.nativeX25519Public(a))
            assertArrayEquals("shared #$i", bcX25519(a, bcX25519Public(b)), SafeFrameNative.nativeX25519Shared(a, bcX25519Public(b)))
            // Random 32-byte peers (high bit set too): RFC 7748 masks it, BouncyCastle as well.
            val peer = bytes(32)
            val ref = bcX25519(a, peer)
            if (ref != null) assertArrayEquals("random peer #$i", ref, SafeFrameNative.nativeX25519Shared(a, peer))
        }
        // Wycheproof-style low-order points: BouncyCastle throws; WireCrypto must throw too (it
        // never hands out the all-zero secret the raw native call may produce).
        val lowOrder = listOf(
            "0000000000000000000000000000000000000000000000000000000000000000",
            "0100000000000000000000000000000000000000000000000000000000000000",
            "e0eb7a7c3b41b8ae1656e3faf19fc46ada098deb9c32b1fd866205165f49b800",
            "5f9c95bc3fa50ac74e9d8a9ae4b18cbbf8f3ad7f99d4f2a1f8f0b2d9ff0c0057",
            "ecffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f",
            "edffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f",
            "eeffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f"
        )
        for (p in lowOrder) {
            val peer = hex(p)
            val k = bytes(32)
            val ref = bcX25519(k, peer)
            val native = SafeFrameNative.nativeX25519Shared(k, peer)
            if (ref == null) {
                assertTrue("native must not yield a usable secret for $p", native == null || native.all { it == 0.toByte() })
                assertThrows(IllegalStateException::class.java) { WireCrypto.AgreementKey(k).sharedSecret(peer) }
            } else {
                assertArrayEquals(p, ref, native)
            }
        }
    }

    @Test
    fun aeadSealOpenAndTamperMatch() {
        repeat(300) { i ->
            val key = bytes(32); val nonce = bytes(12); val aad = bytes(rng.nextInt(0, 80)); val pt = bytes(rng.nextInt(0, 2000))
            val ct = SafeFrameNative.nativeAeadSeal(key, nonce, aad, pt)
            assertArrayEquals("seal #$i", bcAead(true, key, nonce, aad, pt), ct)
            assertArrayEquals("open #$i", pt, SafeFrameNative.nativeAeadOpen(key, nonce, aad, ct!!))
            val bad = ct.copyOf().also { it[rng.nextInt(it.size)] = (it[0].toInt() xor 0x40).toByte() }
            assertEquals("tamper #$i", bcAead(false, key, nonce, aad, bad) == null, SafeFrameNative.nativeAeadOpen(key, nonce, aad, bad) == null)
        }
        // Too short for a tag / wrong lengths: native null.
        assertNull(SafeFrameNative.nativeAeadOpen(bytes(32), bytes(12), ByteArray(0), bytes(15)))
        assertNull(SafeFrameNative.nativeAeadSeal(bytes(31), bytes(12), ByteArray(0), bytes(5)))
        // WireCrypto keeps BouncyCastle's exception type on a bad tag (3.6.0).
        val key = bytes(32); val nonce = bytes(12)
        val ct = WireCrypto.aead(true, key, nonce, ByteArray(0), bytes(40))
        ct[3] = (ct[3].toInt() xor 1).toByte()
        assertThrows(InvalidCipherTextException::class.java) { WireCrypto.aead(false, key, nonce, ByteArray(0), ct) }
    }

    @Test
    fun hkdfAndPbkdf2Match() {
        repeat(200) { i ->
            val ikm = bytes(rng.nextInt(1, 64))
            val salt = if (i % 4 == 0) ByteArray(0) else bytes(rng.nextInt(1, 64))
            val info = bytes(rng.nextInt(0, 40))
            val len = listOf(1, 3, 32, 33, 64, 255)[i % 6]
            assertArrayEquals("hkdf #$i", bcHkdf(ikm, salt, info, len), SafeFrameNative.nativeHkdfSha256(ikm, salt, info, len))
        }
        repeat(20) { i ->
            val pw = FamilyBackup.newCode().toByteArray(Charsets.UTF_8)
            val salt = bytes(16)
            val iters = 1000 + rng.nextInt(5000)
            assertArrayEquals("pbkdf2 #$i", bcPbkdf2(pw, salt, iters), SafeFrameNative.nativePbkdf2HmacSha256(pw, salt, iters, 32))
        }
    }

    /** The public API end to end on both paths: a backup sealed natively opens on BouncyCastle and back. */
    @Test
    fun backupAndEnvelopeCrossOpen() {
        val header = WireCrypto.Header("fam", "dev", "id-1", 1_761_900_000_000L)
        val key = bytes(32)
        val msg = "árvíztűrő tükörfúrógép".toByteArray(Charsets.UTF_8)
        SafeFrameNative.bypassForBenchmark = false
        val nativeEnv = WireCrypto.seal(key, header, msg)
        SafeFrameNative.bypassForBenchmark = true
        assertArrayEquals(msg, WireCrypto.open(key, nativeEnv))
        val bcEnv = WireCrypto.seal(key, header, msg)
        SafeFrameNative.bypassForBenchmark = false
        assertArrayEquals(msg, WireCrypto.open(key, bcEnv))

        val salt = bytes(16)
        SafeFrameNative.bypassForBenchmark = true
        val kBc = FamilyBackup.sealingKey("K7QM2XRA9DPV", 10_000, salt).key
        SafeFrameNative.bypassForBenchmark = false
        val kRs = FamilyBackup.sealingKey("K7QM2XRA9DPV", 10_000, salt).key
        assertArrayEquals(kBc, kRs)
    }
}

package com.childsafety.engine.core.crypto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import java.util.Base64

/**
 * Recovery code crypto invariants (the "forgot PIN" emergency unlock on the child's phone).
 * Pure JVM — no Android, no relay. Covers: format, normalization tolerance, PBKDF2 v2 round-trip,
 * legacy SHA-256 v1 acceptance + transparent upgrade, and fail-closed malformed stores.
 */
class RecoveryCodeCryptoTest {

    // --- generation & format ---

    @Test fun generatedCodeIsTwelveCharsInThreeGroups() {
        repeat(50) {
            val code = RecoveryCodeCrypto.generate()
            assertEquals("XXXX-XXXX-XXXX shape", 14, code.length)
            val parts = code.split("-")
            assertEquals(3, parts.size)
            parts.forEach { assertEquals(4, it.length) }
            assertTrue(code.replace("-", "").all { it in RecoveryCodeCrypto.ALPHABET })
        }
    }

    @Test fun generatedCodesAreUnique() {
        val codes = (1..200).map { RecoveryCodeCrypto.generate() }.toSet()
        assertEquals(200, codes.size)
    }

    @Test fun alphabetExcludesAmbiguousCharacters() {
        assertFalse(RecoveryCodeCrypto.ALPHABET.contains('O'))
        assertFalse(RecoveryCodeCrypto.ALPHABET.contains('0'))
        assertFalse(RecoveryCodeCrypto.ALPHABET.contains('I'))
        assertFalse(RecoveryCodeCrypto.ALPHABET.contains('1'))
        assertEquals(32, RecoveryCodeCrypto.ALPHABET.length)
    }

    // --- normalization ---

    @Test fun normalizeAcceptsDashedAndBareForms() {
        val code = RecoveryCodeCrypto.generate()
        val bare = code.replace("-", "")
        assertEquals(bare, RecoveryCodeCrypto.normalize(code))
        assertEquals(bare, RecoveryCodeCrypto.normalize(bare))
        assertEquals(bare, RecoveryCodeCrypto.normalize(bare.lowercase()))
        assertEquals(bare, RecoveryCodeCrypto.normalize("  $code  "))
        assertEquals(bare, RecoveryCodeCrypto.normalize(bare.chunked(4).joinToString(" ")))
    }

    @Test fun normalizeAcceptsLegacyEightCharCodes() {
        assertEquals("ABCDEFGH", RecoveryCodeCrypto.normalize("ABCD-EFGH"))
        assertEquals("ABCDEFGH", RecoveryCodeCrypto.normalize("abcdefgh"))
        assertEquals("ABCDEFGH", RecoveryCodeCrypto.normalize("ABCDEFGH"))
    }

    @Test fun normalizeRejectsWrongLengthAndAlphabet() {
        assertNull(RecoveryCodeCrypto.normalize("ABCD-EFG"))          // 7 chars
        assertNull(RecoveryCodeCrypto.normalize("ABCD-EFGHI"))         // 9 chars
        assertNull(RecoveryCodeCrypto.normalize("ABCD-EFGH-JKLMN"))   // 13 chars
        assertNull(RecoveryCodeCrypto.normalize(""))                   // empty
        assertNull(RecoveryCodeCrypto.normalize("ABCD-EF0H"))         // '0' not in alphabet
        assertNull(RecoveryCodeCrypto.normalize("ABCD-EFOH"))         // 'O' not in alphabet
        assertNull(RecoveryCodeCrypto.normalize("ABCD-EF1H"))         // '1' not in alphabet
        assertNull(RecoveryCodeCrypto.normalize("ABCD-EFIH"))         // 'I' not in alphabet
    }

    @Test fun isCompleteMatchesNormalize() {
        val code = RecoveryCodeCrypto.generate()
        assertTrue(RecoveryCodeCrypto.isComplete(code))
        assertTrue(RecoveryCodeCrypto.isComplete(code.replace("-", "")))
        assertTrue(RecoveryCodeCrypto.isComplete("ABCD-EFGH")) // legacy still typeable
        assertFalse(RecoveryCodeCrypto.isComplete("ABCD-EF"))
        assertFalse(RecoveryCodeCrypto.isComplete(""))
    }

    // --- v2 (PBKDF2) round-trip ---

    @Test fun sealProducesV2PrefixedRecord() {
        val sealed = RecoveryCodeCrypto.seal(RecoveryCodeCrypto.generate())
        assertTrue(sealed.storedHash.startsWith(RecoveryCodeCrypto.V2_PREFIX))
        assertEquals(RecoveryCodeCrypto.PBKDF2_ITERATIONS, sealed.iterations)
        // salt is 32 bytes, base64-encoded without padding
        val saltBytes = Base64.getDecoder().decode(sealed.saltB64)
        assertEquals(RecoveryCodeCrypto.SALT_BYTES, saltBytes.size)
    }

    @Test fun v2RoundTripDashedAndBare() {
        val code = RecoveryCodeCrypto.generate()
        val sealed = RecoveryCodeCrypto.seal(code)
        val bare = code.replace("-", "")

        val dashed = RecoveryCodeCrypto.verify(code, sealed.storedHash, sealed.saltB64, sealed.iterations)
        val bareResult = RecoveryCodeCrypto.verify(bare, sealed.storedHash, sealed.saltB64, sealed.iterations)
        val lower = RecoveryCodeCrypto.verify(bare.lowercase(), sealed.storedHash, sealed.saltB64, sealed.iterations)

        assertTrue(dashed is RecoveryCodeCrypto.VerifyResult.Match)
        assertTrue(bareResult is RecoveryCodeCrypto.VerifyResult.Match)
        assertTrue(lower is RecoveryCodeCrypto.VerifyResult.Match)
        // v2 match carries no upgrade (already PBKDF2)
        assertNull((dashed as RecoveryCodeCrypto.VerifyResult.Match).upgrade)
    }

    @Test fun v2WrongCodeFails() {
        val code = RecoveryCodeCrypto.generate()
        val sealed = RecoveryCodeCrypto.seal(code)
        val wrong = RecoveryCodeCrypto.generate()
        while (wrong == code) continue
        val result = RecoveryCodeCrypto.verify(wrong, sealed.storedHash, sealed.saltB64, sealed.iterations)
        assertTrue(result is RecoveryCodeCrypto.VerifyResult.Mismatch)
    }

    @Test fun v2DifferentSaltsProduceDifferentHashes() {
        val code = RecoveryCodeCrypto.generate()
        val a = RecoveryCodeCrypto.seal(code)
        val b = RecoveryCodeCrypto.seal(code)
        assertNotEquals(a.storedHash, b.storedHash)
        assertNotEquals(a.saltB64, b.saltB64)
        // both still verify the same code
        assertTrue(RecoveryCodeCrypto.verify(code, a.storedHash, a.saltB64, a.iterations) is RecoveryCodeCrypto.VerifyResult.Match)
        assertTrue(RecoveryCodeCrypto.verify(code, b.storedHash, b.saltB64, b.iterations) is RecoveryCodeCrypto.VerifyResult.Match)
    }

    @Test fun v2MissingSaltIsMalformed() {
        val sealed = RecoveryCodeCrypto.seal(RecoveryCodeCrypto.generate())
        val result = RecoveryCodeCrypto.verify("ABCD-EFGH-JKLM", sealed.storedHash, null, sealed.iterations)
        assertTrue(result is RecoveryCodeCrypto.VerifyResult.MalformedStore)
    }

    @Test fun v2GarbageHashIsMalformed() {
        val result = RecoveryCodeCrypto.verify("ABCD-EFGH-JKLM", "v2$!!!notbase64!!!", "AAAA", 100_000)
        assertTrue(result is RecoveryCodeCrypto.VerifyResult.MalformedStore)
    }

    // --- v1 legacy (plain SHA-256) acceptance + upgrade ---

    /** Reproduces the ORIGINAL pre-fix hash: plain SHA-256 hex of the dashed 8-char code. */
    private fun legacySha256Hex(dashedCode: String): String =
        MessageDigest.getInstance("SHA-256").digest(dashedCode.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    @Test fun legacyCodeVerifiesWhenTypedWithDash() {
        val legacyCode = "ABCD-EFGH"
        val storedHex = legacySha256Hex(legacyCode)
        val result = RecoveryCodeCrypto.verify(legacyCode, storedHex, null, 0)
        assertTrue(result is RecoveryCodeCrypto.VerifyResult.Match)
    }

    @Test fun legacyCodeVerifiesWhenTypedWithoutDash() {
        val legacyCode = "ABCD-EFGH"
        val storedHex = legacySha256Hex(legacyCode) // original hash included the dash
        val result = RecoveryCodeCrypto.verify("ABCDEFGH", storedHex, null, 0)
        assertTrue("bare typing must match the dashed legacy hash", result is RecoveryCodeCrypto.VerifyResult.Match)
    }

    @Test fun legacyCodeVerifiesWhenTypedLowercase() {
        val storedHex = legacySha256Hex("ABCD-EFGH")
        val result = RecoveryCodeCrypto.verify("abcd-efgh", storedHex, null, 0)
        assertTrue(result is RecoveryCodeCrypto.VerifyResult.Match)
    }

    @Test fun legacyV1PrefixedHashAlsoVerifies() {
        val storedHex = RecoveryCodeCrypto.V1_PREFIX + legacySha256Hex("ABCD-EFGH")
        val result = RecoveryCodeCrypto.verify("ABCD-EFGH", storedHex, null, 0)
        assertTrue(result is RecoveryCodeCrypto.VerifyResult.Match)
    }

    @Test fun legacyMatchCarriesV2Upgrade() {
        val storedHex = legacySha256Hex("ABCD-EFGH")
        val result = RecoveryCodeCrypto.verify("ABCD-EFGH", storedHex, null, 0) as RecoveryCodeCrypto.VerifyResult.Match
        val upgrade = result.upgrade
        assertNotNull("legacy match must offer a v2 upgrade", upgrade)
        upgrade!!
        assertTrue(upgrade.storedHash.startsWith(RecoveryCodeCrypto.V2_PREFIX))
        assertEquals(RecoveryCodeCrypto.PBKDF2_ITERATIONS, upgrade.iterations)
        // the upgraded record verifies the same code (dashed, bare, lowercase)
        assertTrue(RecoveryCodeCrypto.verify("ABCD-EFGH", upgrade.storedHash, upgrade.saltB64, upgrade.iterations) is RecoveryCodeCrypto.VerifyResult.Match)
        assertTrue(RecoveryCodeCrypto.verify("ABCDEFGH", upgrade.storedHash, upgrade.saltB64, upgrade.iterations) is RecoveryCodeCrypto.VerifyResult.Match)
        assertTrue(RecoveryCodeCrypto.verify("abcdefgh", upgrade.storedHash, upgrade.saltB64, upgrade.iterations) is RecoveryCodeCrypto.VerifyResult.Match)
        // and rejects a wrong code
        assertTrue(RecoveryCodeCrypto.verify("ABCD-EFGJ", upgrade.storedHash, upgrade.saltB64, upgrade.iterations) is RecoveryCodeCrypto.VerifyResult.Mismatch)
    }

    @Test fun legacyWrongCodeFails() {
        val storedHex = legacySha256Hex("ABCD-EFGH")
        val result = RecoveryCodeCrypto.verify("ABCD-EFGJ", storedHex, null, 0)
        assertTrue(result is RecoveryCodeCrypto.VerifyResult.Mismatch)
    }

    @Test fun legacyMalformedHexIsMalformedStore() {
        assertTrue(RecoveryCodeCrypto.verify("ABCD-EFGH", "nothex", null, 0) is RecoveryCodeCrypto.VerifyResult.MalformedStore)
        assertTrue(RecoveryCodeCrypto.verify("ABCD-EFGH", "abcd", null, 0) is RecoveryCodeCrypto.VerifyResult.MalformedStore)
        assertTrue(RecoveryCodeCrypto.verify("ABCD-EFGH", "", null, 0) is RecoveryCodeCrypto.VerifyResult.MalformedStore)
    }

    // --- fail-closed on bad input ---

    @Test fun wrongShapeTypedCodeIsMismatchNotCrash() {
        val sealed = RecoveryCodeCrypto.seal(RecoveryCodeCrypto.generate())
        assertTrue(RecoveryCodeCrypto.verify("", sealed.storedHash, sealed.saltB64, sealed.iterations) is RecoveryCodeCrypto.VerifyResult.Mismatch)
        assertTrue(RecoveryCodeCrypto.verify("AB", sealed.storedHash, sealed.saltB64, sealed.iterations) is RecoveryCodeCrypto.VerifyResult.Mismatch)
        assertTrue(RecoveryCodeCrypto.verify("!!!!", sealed.storedHash, sealed.saltB64, sealed.iterations) is RecoveryCodeCrypto.VerifyResult.Mismatch)
    }

    @Test fun pbkdf2HashRejectsWeakParameters() {
        val salt = ByteArray(32)
        try {
            RecoveryCodeCrypto.pbkdf2Hash("ABCDEFGH", ByteArray(8), 100_000)
            throw AssertionError("short salt must be rejected")
        } catch (_: IllegalArgumentException) { }
        try {
            RecoveryCodeCrypto.pbkdf2Hash("ABCDEFGH", salt, 5_000)
            throw AssertionError("too-few iterations must be rejected")
        } catch (_: IllegalArgumentException) { }
        try {
            RecoveryCodeCrypto.pbkdf2Hash("ABCDEFGH", salt, 3_000_000)
            throw AssertionError("too-many iterations must be rejected")
        } catch (_: IllegalArgumentException) { }
    }

    @Test fun sealRejectsBadShape() {
        try {
            RecoveryCodeCrypto.seal("TOOSHORT")
            throw AssertionError("bad shape must be rejected")
        } catch (_: IllegalArgumentException) { }
    }

    // --- entropy sanity ---

    @Test fun newCodeSpaceIsLarge() {
        // 32^12 ≈ 1.15e18 — vs the legacy 32^8 ≈ 1.1e12 (a million times more).
        val newSpace = Math.pow(32.0, RecoveryCodeCrypto.CODE_LENGTH.toDouble())
        val legacySpace = Math.pow(32.0, RecoveryCodeCrypto.LEGACY_CODE_LENGTH.toDouble())
        assertTrue(newSpace > 1e18)
        assertTrue(newSpace / legacySpace > 1e6)
    }
}

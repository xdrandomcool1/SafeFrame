package com.childsafety.engine

import com.childsafety.engine.core.crypto.WireCrypto.unb64u
import com.childsafety.engine.core.sync.MigrationAttemptGuard
import com.childsafety.engine.core.sync.MigrationError
import com.childsafety.engine.core.sync.MigrationQr
import com.childsafety.engine.core.sync.MigrationQrResult
import com.childsafety.engine.core.sync.MigrationRecoveryCode
import com.childsafety.engine.core.sync.MigrationScope
import com.childsafety.engine.core.sync.MigrationTicket
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** docs/test-vectors/migration4.json: SafeFrameParentKit checks the same vectors. */
class DeviceMigrationTest {

    private val v: JSONObject by lazy {
        val file = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "docs/test-vectors/migration4.json") }
            .first { it.exists() }
        JSONObject(file.readText(Charsets.UTF_8))
    }

    private fun JSONObject.stringOrNull(key: String): String? =
        if (has(key) && !isNull(key)) getString(key) else null

    private fun parseCase(c: JSONObject): MigrationQrResult {
        val scope = c.optJSONObject("expectedScope")?.let {
            MigrationScope.of(it.getString("familyId"), it.getString("childId"))
        }
        if (c.has("expectedScope")) assertNotNull("scope ids in the vector must be well-formed", scope)
        return MigrationQr.parse(c.getString("uri"), c.getLong("nowMs"), scope)
    }

    @Test
    fun validQrParsesToTheExpectedTicket() {
        val q = v.getJSONObject("qr")
        val result = MigrationQr.parse(q.getString("validUri"), q.getLong("nowMs"))
        assertTrue("valid URI must parse", result is MigrationQrResult.Valid)
        val t = (result as MigrationQrResult.Valid).ticket
        val e = q.getJSONObject("validExpected")
        assertEquals(e.getInt("version"), t.version)
        assertEquals(e.getString("familyId"), t.familyId)
        assertEquals(e.getString("childId"), t.childId)
        assertEquals(e.getLong("expiresAtMs"), t.expiresAtMs)
        assertEquals(e.getString("ticketId"), t.ticketId)
        assertEquals(false, t.isExpired(q.getLong("nowMs")))
        assertEquals(true, t.isExpired(t.expiresAtMs))
        // Round-trip: what we build parses back to the same ticket.
        val again = MigrationQr.parse(t.toUri(), q.getLong("nowMs"))
        assertEquals(t, (again as MigrationQrResult.Valid).ticket)
    }

    @Test
    fun qrCasesProduceTheExpectedErrors() {
        val cases = v.getJSONObject("qr").getJSONArray("cases")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val result = parseCase(c)
            val expected = c.stringOrNull("expectError")
            if (expected == null) {
                assertTrue("case '${c.getString("name")}' must be valid, got $result", result is MigrationQrResult.Valid)
            } else {
                assertTrue("case '${c.getString("name")}' must be invalid", result is MigrationQrResult.Invalid)
                assertEquals("case '${c.getString("name")}'", expected, (result as MigrationQrResult.Invalid).error.name)
            }
        }
    }

    @Test
    fun generatedTicketsAreValidAndScoped() {
        val now = 1_800_000_000_000L
        val tid = MigrationQr.newTicketId()
        assertEquals(22, tid.length)
        assertEquals(16, unb64u(tid).size)
        val ticket = MigrationTicket(1, "f_anna", "AAAAAAAAAAAAAAAAAAAAAA", now + 60_000, tid)
        val scope = MigrationScope.of("f_anna", "AAAAAAAAAAAAAAAAAAAAAA")
        assertNotNull(scope)
        assertTrue(scope!!.matches(ticket))
        assertTrue(MigrationQr.parse(ticket.toUri(), now, scope) is MigrationQrResult.Valid)
        // A ticket for another child in the same family is refused.
        val other = MigrationScope.of("f_anna", "BBBBBBBBBBBBBBBBBBBBBB")!!
        val refused = MigrationQr.parse(ticket.toUri(), now, other)
        assertEquals(MigrationError.SCOPE_MISMATCH, (refused as MigrationQrResult.Invalid).error)
        // Malformed scope ids are not a scope at all.
        assertNull(MigrationScope.of("anna", "AAAAAAAAAAAAAAAAAAAAAA"))
        assertNull(MigrationScope.of("f_anna", "short"))
    }

    @Test
    fun recoveryCodeMatchesTheVectors() {
        val rc = v.getJSONObject("recoveryCode")
        assertEquals(rc.getInt("codeLength"), MigrationRecoveryCode.CODE_LENGTH)
        val codes = rc.getJSONArray("codes")
        for (i in 0 until codes.length()) {
            val c = codes.getJSONObject(i)
            val fromBytes = MigrationRecoveryCode.fromBytes(unb64u(c.getString("bytesB64u")))
            assertEquals(c.getString("normalized"), fromBytes)
            assertEquals(c.getString("display"), MigrationRecoveryCode.display(fromBytes))
            assertEquals(c.getString("normalized"), MigrationRecoveryCode.normalize(c.getString("asTyped")))
            assertNull(MigrationRecoveryCode.validate(c.getString("asTyped")))
        }
        val invalid = rc.getJSONArray("invalidInputs")
        for (i in 0 until invalid.length()) {
            val input = invalid.getString(i)
            assertNull("input '$input' must not normalize", MigrationRecoveryCode.normalize(input))
            assertEquals(MigrationError.BAD_CODE_FORMAT, MigrationRecoveryCode.validate(input))
        }
    }

    @Test
    fun newRecoveryCodesSurviveNormalisation() {
        repeat(20) {
            val code = MigrationRecoveryCode.newCode()
            assertEquals(MigrationRecoveryCode.CODE_LENGTH, code.length)
            assertEquals(code, MigrationRecoveryCode.normalize(code))
            assertEquals(code, MigrationRecoveryCode.normalize(MigrationRecoveryCode.display(code).lowercase()))
        }
        // Never confusable with the 12-character Google-restore code (FamilyBackup): too short here.
        assertNull(MigrationRecoveryCode.normalize("K7QM2XRA9DPV"))
    }

    @Test
    fun attemptGuardMatchesTheVectors() {
        val g = v.getJSONObject("attemptGuard")
        assertEquals(g.getLong("codeTtlMs"), MigrationAttemptGuard.CODE_TTL_MS)
        assertEquals(g.getInt("maxAttempts"), MigrationAttemptGuard.MAX_ATTEMPTS)
        assertEquals(g.getLong("failureDelayMs"), MigrationAttemptGuard.FAILURE_DELAY_MS)

        val checks = g.getJSONArray("checkCases")
        for (i in 0 until checks.length()) {
            val c = checks.getJSONObject(i)
            val s = c.getJSONObject("state")
            val state = MigrationAttemptGuard.State(s.getLong("startedAtMs"), s.getInt("failures"), s.getLong("lockedUntilMs"))
            val expected = c.stringOrNull("expectError")
            val actual = MigrationAttemptGuard.check(state, c.getLong("nowMs"))
            assertEquals("case '${c.getString("name")}'", expected, actual?.name)
        }

        val p = g.getJSONObject("progression")
        var state = MigrationAttemptGuard.State.fresh(p.getLong("startNowMs"))
        val steps = p.getJSONArray("steps")
        for (i in 0 until steps.length()) {
            val step = steps.getJSONObject(i)
            when (step.getString("action")) {
                "recordFailure" -> {
                    state = MigrationAttemptGuard.recordFailure(state, step.getLong("nowMs"))
                    val e = step.getJSONObject("expectState")
                    assertEquals(e.getInt("failures"), state.failures)
                    assertEquals(e.getLong("lockedUntilMs"), state.lockedUntilMs)
                }
                "check" -> {
                    assertEquals("step $i", step.stringOrNull("expectError"), MigrationAttemptGuard.check(state, step.getLong("nowMs"))?.name)
                }
                else -> throw IllegalStateException("unknown action")
            }
        }
    }

    @Test
    fun errorCodesAreStableAndUnique() {
        val codes = v.getJSONObject("migrationErrorCodes")
        val seen = HashSet<Int>()
        for (error in MigrationError.entries) {
            assertEquals("code of ${error.name}", codes.getInt(error.name), error.code)
            assertTrue("duplicate diagnostic code ${error.code}", seen.add(error.code))
        }
        assertEquals(codes.length(), MigrationError.entries.size)
    }
}

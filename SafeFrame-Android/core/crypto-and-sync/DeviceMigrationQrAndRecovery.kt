package com.childsafety.engine.core.sync

import com.childsafety.engine.core.crypto.WireCrypto
import com.childsafety.engine.core.crypto.WireCrypto.b64u
import com.childsafety.engine.core.crypto.WireCrypto.unb64u
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * 4.0 foundation: guided new-phone migration / recovery — pure, deterministic validation logic
 * only (docs/PLATFORM_4_MIGRATION.md, vectors in docs/test-vectors/migration4.json, mirrored in
 * SafeFrameParentKit `Sync/DeviceMigrationQrAndRecovery.swift`).
 *
 * What this file deliberately is NOT: no key transfer, no relay calls, no UI, no new crypto
 * protocol. The migration QR carries public identifiers only — never a private key, family key,
 * PIN secret or recovery code — and the recovery code here is format + normalization + attempt
 * limiting only; how a code authorizes a key transfer reuses the existing pairing/backup crypto
 * (docs/PAIRING_PROTOCOL.md) in a later change.
 */

/** Why a migration step stopped. [code] is the stable numeric diagnostic: logs carry the code, never the QR, ids or free text. */
enum class MigrationError(val code: Int) {
    /** Not a `safeframe://migrate` URI, or a query pair without `=`. */
    MALFORMED_QR(1001),
    /** `v` is missing, not a number, or not [MigrationQr.VERSION]. */
    UNSUPPORTED_VERSION(1002),
    /** A required query parameter (`v`, `fid`, `cid`, `exp`, `tid`) is absent. */
    MISSING_FIELD(1003),
    /** A parameter is present but has the wrong shape (family id, child id, expiry, ticket id). */
    BAD_FIELD_FORMAT(1004),
    /** A secret-shaped parameter (`k`, `p`, `key`, `pin`, `secret`, `token`, …) is in the QR: never allowed. */
    SECRET_FIELD_PRESENT(1005),
    /** The ticket's `exp` is not in the future. */
    EXPIRED(1006),
    /** The ticket does not belong to the expected family/child scope. */
    SCOPE_MISMATCH(1007),
    /** The typed recovery code did not normalize to [MigrationRecoveryCode.CODE_LENGTH] alphabet characters. */
    BAD_CODE_FORMAT(1008),
    /** The recovery-code entry window ([MigrationAttemptGuard.CODE_TTL_MS]) has passed. */
    CODE_EXPIRED(1009),
    /** A wrong attempt was just recorded; further attempts wait out [MigrationAttemptGuard.FAILURE_DELAY_MS]. */
    LOCKED(1010),
    /** [MigrationAttemptGuard.MAX_ATTEMPTS] wrong attempts: the code is burned for its window. */
    TOO_MANY_ATTEMPTS(1011),
    /** The ticket's `exp` is unreasonably far in the future (over [MigrationQr.MAX_TICKET_TTL_MS] away). */
    EXPIRY_TOO_FAR(1012)
}

/** The result of [MigrationQr.parse]: a validated ticket, or the single clear reason it was refused. */
sealed class MigrationQrResult {
    data class Valid(val ticket: MigrationTicket) : MigrationQrResult()
    data class Invalid(val error: MigrationError) : MigrationQrResult()
}

/**
 * The validated contents of a migration QR: `safeframe://migrate?v=1&fid=…&cid=…&exp=…&tid=…`.
 * Public scoping identifiers and an expiry only — [familyId] and [childId] name WHO the migration
 * is for, [ticketId] is a random public nonce that lets the flow tell two tickets apart. No key
 * material of any kind travels in the QR (see [MigrationError.SECRET_FIELD_PRESENT]).
 */
data class MigrationTicket(
    val version: Int,
    val familyId: String,
    val childId: String,
    val expiresAtMs: Long,
    val ticketId: String
) {
    fun isExpired(nowMs: Long): Boolean = expiresAtMs <= nowMs

    fun toUri(): String =
        "safeframe://migrate?v=$version&fid=${enc(familyId)}&cid=${enc(childId)}&exp=$expiresAtMs&tid=${enc(ticketId)}"

    private companion object {
        fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    }
}

/** Explicit family/child scoping: a ticket is only ever used inside the scope it was issued for. */
data class MigrationScope(val familyId: String, val childId: String) {
    fun matches(ticket: MigrationTicket): Boolean = ticket.familyId == familyId && ticket.childId == childId

    companion object {
        /** Null when either id has the wrong shape (same rules as the QR fields). */
        fun of(familyId: String, childId: String): MigrationScope? =
            if (MigrationQr.FAMILY_ID.matches(familyId) && MigrationQr.CHILD_ID.matches(childId)) {
                MigrationScope(familyId, childId)
            } else {
                null
            }
    }
}

object MigrationQr {
    const val VERSION = 1
    /** A ticket's `exp` may be at most this far ahead of the scanning phone's clock. */
    const val MAX_TICKET_TTL_MS = 24 * 3_600_000L
    const val TICKET_ID_BYTES = 16

    /** Family ids look like `f_anna` (2.18.0 several-children storage). */
    val FAMILY_ID = Regex("f_[A-Za-z0-9_-]{1,32}")
    /** A child is scoped by its device id: 22 base64url characters, the shape [WireCrypto.deviceId] produces. */
    val CHILD_ID = Regex("[A-Za-z0-9_-]{22}")
    private val TICKET_ID = Regex("[A-Za-z0-9_-]{22}")
    private val EXP = Regex("[0-9]{1,19}")

    /**
     * Parameter names that must never appear in a migration QR. The pairing QR legitimately
     * carries `k`/`p` (docs/PAIRING_PROTOCOL.md §3a); the migrate QR must not carry anything like
     * them, so their presence is refused outright instead of silently ignored.
     */
    private val SECRET_NAMES = setOf(
        "k", "key", "sk", "pk", "ck", "p", "pin", "pinkey", "secret", "token", "pw", "password",
        "familykey", "ikm", "seed"
    )

    /** A fresh random public ticket id (16 bytes, base64url, no padding). */
    fun newTicketId(): String = b64u(WireCrypto.randomBytes(TICKET_ID_BYTES))

    /**
     * Validates a scanned URI. Unknown extra query parameters are tolerated (additive senders),
     * except the secret-shaped ones. [expectedScope], when given, binds the ticket to one
     * family/child: a ticket for any other scope is [MigrationError.SCOPE_MISMATCH].
     */
    fun parse(uri: String, nowMs: Long, expectedScope: MigrationScope? = null): MigrationQrResult {
        val params = try {
            queryParams(uri)
        } catch (e: IllegalArgumentException) {
            return MigrationQrResult.Invalid(MigrationError.MALFORMED_QR)
        } ?: return MigrationQrResult.Invalid(MigrationError.MALFORMED_QR)

        // Secrets first: a QR that carries key material is refused for that reason alone.
        if (params.keys.any { it.lowercase() in SECRET_NAMES }) {
            return MigrationQrResult.Invalid(MigrationError.SECRET_FIELD_PRESENT)
        }

        val v = params["v"] ?: return MigrationQrResult.Invalid(MigrationError.MISSING_FIELD)
        val version = v.toIntOrNull() ?: return MigrationQrResult.Invalid(MigrationError.UNSUPPORTED_VERSION)
        if (version != VERSION) return MigrationQrResult.Invalid(MigrationError.UNSUPPORTED_VERSION)

        val fid = params["fid"] ?: return MigrationQrResult.Invalid(MigrationError.MISSING_FIELD)
        val cid = params["cid"] ?: return MigrationQrResult.Invalid(MigrationError.MISSING_FIELD)
        val expText = params["exp"] ?: return MigrationQrResult.Invalid(MigrationError.MISSING_FIELD)
        val tid = params["tid"] ?: return MigrationQrResult.Invalid(MigrationError.MISSING_FIELD)

        if (!FAMILY_ID.matches(fid) || !CHILD_ID.matches(cid) || !TICKET_ID.matches(tid) || !EXP.matches(expText)) {
            return MigrationQrResult.Invalid(MigrationError.BAD_FIELD_FORMAT)
        }
        val ticketIdBytes = runCatching { unb64u(tid) }.getOrNull()
        if (ticketIdBytes == null || ticketIdBytes.size != TICKET_ID_BYTES) {
            return MigrationQrResult.Invalid(MigrationError.BAD_FIELD_FORMAT)
        }
        val exp = expText.toLongOrNull() ?: return MigrationQrResult.Invalid(MigrationError.BAD_FIELD_FORMAT)
        if (exp <= nowMs) return MigrationQrResult.Invalid(MigrationError.EXPIRED)
        if (exp > nowMs + MAX_TICKET_TTL_MS) return MigrationQrResult.Invalid(MigrationError.EXPIRY_TOO_FAR)

        val ticket = MigrationTicket(version, fid, cid, exp, tid)
        if (expectedScope != null && !expectedScope.matches(ticket)) {
            return MigrationQrResult.Invalid(MigrationError.SCOPE_MISMATCH)
        }
        return MigrationQrResult.Valid(ticket)
    }

    /** The query parameters of a `safeframe://migrate` URI; null/throw when it is not one. */
    private fun queryParams(uri: String): Map<String, String>? {
        // URI.create throws IllegalArgumentException (not the checked URISyntaxException), so a
        // syntactically invalid URI is refused as MALFORMED_QR like every other structural problem.
        val u = URI.create(uri.trim())
        if (u.scheme != "safeframe" || u.host != "migrate") return null
        val raw = u.rawQuery ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (pair in raw.split('&')) {
            if (pair.isEmpty()) continue
            val parts = pair.split('=', limit = 2)
            if (parts.size != 2) throw IllegalArgumentException("query pair without =")
            out[parts[0]] = URLDecoder.decode(parts[1], "UTF-8")
        }
        return out
    }
}

/**
 * The migration recovery code: 16 Crockford base32 characters (80 bits), shown as
 * `XXXX-XXXX-XXXX-XXXX`. Deliberately a different length from the 12-character Google-restore
 * code ([FamilyBackup]) so the two are never typed into each other's flow; the alphabet and the
 * typing tolerance are the same family convention (lower case, spaces, dashes, O for 0, I/L for 1).
 *
 * Format and normalization only: what the code authorizes is defined with the relay flow later,
 * reusing the existing crypto — no new derivation here.
 */
object MigrationRecoveryCode {
    const val CODE_LENGTH = 16
    private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"

    /** A fresh random code. 256 is a multiple of 32, so the byte-to-character map is uniform. */
    fun newCode(): String = fromBytes(WireCrypto.randomBytes(CODE_LENGTH))

    /** Deterministic mapping for vectors and tests; exactly [CODE_LENGTH] bytes. */
    fun fromBytes(bytes: ByteArray): String {
        require(bytes.size == CODE_LENGTH) { "need exactly $CODE_LENGTH bytes" }
        return String(CharArray(CODE_LENGTH) { ALPHABET[(bytes[it].toInt() and 0xff) % 32] })
    }

    fun display(code: String): String = code.chunked(4).joinToString("-")

    /** Accepts what a person types: lower case, spaces, dashes, O for 0, I/L for 1. Null when invalid. */
    fun normalize(input: String): String? {
        val s = input.uppercase().filterNot { it == '-' || it.isWhitespace() }
            .replace('O', '0').replace('I', '1').replace('L', '1')
        return s.takeIf { it.length == CODE_LENGTH && it.all { c -> c in ALPHABET } }
    }

    /** The single clear error for a typed code, for screens that prefer an error over a null. */
    fun validate(input: String): MigrationError? =
        if (normalize(input) == null) MigrationError.BAD_CODE_FORMAT else null
}

/**
 * Expiry and attempt limits for typing the recovery code on the new phone — pure state in, state
 * out, no clocks or threads inside. Policy (docs/PLATFORM_4_MIGRATION.md):
 *
 * - the code is enterable for [CODE_TTL_MS] from issue, then [MigrationError.CODE_EXPIRED];
 * - each wrong attempt starts a [FAILURE_DELAY_MS] lockout ([MigrationError.LOCKED]) so online
 *   guessing is slowed even before the code is burned;
 * - [MAX_ATTEMPTS] wrong attempts burn the code for the rest of its window
 *   ([MigrationError.TOO_MANY_ATTEMPTS]); a new code starts a fresh [State].
 */
object MigrationAttemptGuard {
    const val CODE_TTL_MS = 30 * 60_000L
    const val MAX_ATTEMPTS = 5
    const val FAILURE_DELAY_MS = 30_000L

    data class State(val startedAtMs: Long, val failures: Int = 0, val lockedUntilMs: Long = 0) {
        companion object {
            fun fresh(nowMs: Long) = State(startedAtMs = nowMs)
        }
    }

    /** Null when an attempt may proceed now, else the single clear reason it may not. */
    fun check(state: State, nowMs: Long): MigrationError? {
        if (nowMs - state.startedAtMs >= CODE_TTL_MS) return MigrationError.CODE_EXPIRED
        if (nowMs < state.lockedUntilMs) return MigrationError.LOCKED
        if (state.failures >= MAX_ATTEMPTS) return MigrationError.TOO_MANY_ATTEMPTS
        return null
    }

    /** Records one wrong attempt: the failure count grows and a fresh lockout starts. */
    fun recordFailure(state: State, nowMs: Long): State =
        state.copy(failures = state.failures + 1, lockedUntilMs = nowMs + FAILURE_DELAY_MS)
}

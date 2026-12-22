package com.childsafety.engine.core.sync

import com.childsafety.engine.core.crypto.WireCrypto
import com.childsafety.engine.family.DispatcherRules
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder

/**
 * Dispatcher invite (4.1.0, relay 1.20.0, docs/PAIRING_PROTOCOL.md §11a). DEMO ONLY: the
 * "dispatcher" is a simulated service, never a real emergency service.
 *
 * A parent invites the dispatcher explicitly, per child (= per family), by scanning the
 * dashboard's QR code / opening its `safeframe://dispatcher?...` link, and can remove it any time.
 * Mirrors SafeFrameParentKit `DispatcherInviteProtocol.swift`; vectors in
 * docs/test-vectors/dispatcher-invite.json.
 */
data class DispatcherInvite(
    /** Decoded `u`: the dashboard's base URL (https, or local http in debug builds). */
    val baseUrl: String,
    /** `d`: the dispatcher's relay device id. */
    val dispatcherDeviceId: String,
    /** `k`: the dispatcher's x25519 public key (base64url, 32 bytes). */
    val dispatcherX25519: String,
    /** `i`: invite id (base64url, 16…64 bytes). */
    val inviteId: String,
    /** `s`: invite secret (base64url, 16…64 bytes). */
    val inviteSecret: String,
    /** `e`: expiry, epoch millis. */
    val expiresAt: Long
) {
    fun isExpired(now: Long): Boolean = now >= expiresAt

    sealed class ParseError {
        object NotDispatcherLink : ParseError()
        data class BadField(val name: String) : ParseError()
        object InsecureBaseUrl : ParseError()
        object Expired : ParseError()
    }

    sealed class Parsed {
        data class Ok(val invite: DispatcherInvite) : Parsed()
        data class Failed(val error: ParseError) : Parsed()
    }

    companion object {
        /** Hosts allowed over plain http in debug builds (§11a step 1). */
        val DEBUG_HTTP_HOSTS = setOf("localhost", "127.0.0.1", "10.0.2.2")

        private val B64U = Regex("^[A-Za-z0-9_-]+$")

        /** Is this string a dispatcher link (valid or not)? */
        fun looksLikeInvite(uri: String): Boolean {
            val u = runCatching { URI(uri.trim()) }.getOrNull() ?: return false
            return u.scheme.equals("safeframe", true) && u.host.equals("dispatcher", true)
        }

        private fun decodeB64u(s: String): ByteArray? = runCatching { WireCrypto.unb64u(s) }.getOrNull()

        /** Parses and validates the link. [allowLocalHttp] is true only in debug builds. */
        fun parse(uri: String, now: Long, allowLocalHttp: Boolean): Parsed {
            val fail = { e: ParseError -> Parsed.Failed(e) }
            val u = runCatching { URI(uri.trim()) }.getOrNull()
            if (u == null || !u.scheme.equals("safeframe", true) || !u.host.equals("dispatcher", true)) {
                return fail(ParseError.NotDispatcherLink)
            }
            val query = HashMap<String, String>()
            (u.rawQuery ?: "").split('&').forEach { part ->
                val eq = part.indexOf('=')
                if (eq > 0) {
                    val k = URLDecoder.decode(part.substring(0, eq), "UTF-8")
                    val v = URLDecoder.decode(part.substring(eq + 1), "UTF-8").trim()
                    if (v.isNotEmpty() && k !in query) query[k] = v
                }
            }
            val uText = query["u"]?.let { decodeB64u(it) }?.toString(Charsets.UTF_8) ?: return fail(ParseError.BadField("u"))
            val base = runCatching { URI(uText) }.getOrNull()
            val scheme = base?.scheme?.lowercase()
            val host = base?.host?.lowercase()
            if (base == null || scheme == null || host.isNullOrEmpty()) return fail(ParseError.BadField("u"))
            val secure = scheme == "https" || (scheme == "http" && allowLocalHttp && host in DEBUG_HTTP_HOSTS)
            if (!secure) return fail(ParseError.InsecureBaseUrl)
            val d = query["d"]?.takeIf { it.length <= 64 && B64U.matches(it) } ?: return fail(ParseError.BadField("d"))
            val k = query["k"]?.takeIf { decodeB64u(it)?.size == 32 } ?: return fail(ParseError.BadField("k"))
            val i = query["i"]?.takeIf { B64U.matches(it) && (decodeB64u(it)?.size ?: 0) in 16..64 }
                ?: return fail(ParseError.BadField("i"))
            val s = query["s"]?.takeIf { B64U.matches(it) && (decodeB64u(it)?.size ?: 0) in 16..64 }
                ?: return fail(ParseError.BadField("s"))
            val e = query["e"]?.toLongOrNull()?.takeIf { it > 0 } ?: return fail(ParseError.BadField("e"))
            if (now >= e) return fail(ParseError.Expired)
            return Parsed.Ok(DispatcherInvite(uText, d, k, i, s, e))
        }
    }
}

/** Pure crypto and body building for the join (§11a steps 3, 4, 6). */
object DispatcherJoin {
    const val HKDF_INFO = "safeframe/dispatcher/v1"
    /** The §4 envelope `familyId` of the wrapped key. */
    const val WRAP_FAMILY_ID = "dispatcher"
    const val MAX_CHILD_NAME_CHARS = 40
    const val DEFAULT_CHILD_NAME = "A gyerek"

    /** `HKDF-SHA256(X25519(own, k), salt = UTF-8(inviteId), info = "safeframe/dispatcher/v1", 32)`. */
    fun dispatcherKey(own: WireCrypto.AgreementKey, dispatcherX25519: String, inviteId: String): ByteArray {
        val peer = WireCrypto.unb64u(dispatcherX25519)
        require(peer.size == 32) { "bad dispatcher key" }
        return dispatcherKey(own.sharedSecret(peer), inviteId)
    }

    fun dispatcherKey(shared: ByteArray, inviteId: String): ByteArray =
        WireCrypto.hkdf(shared, inviteId.toByteArray(Charsets.UTF_8), HKDF_INFO, 32)

    /** The family key wrapped as a §4 envelope (`familyId = "dispatcher"`, `id = inviteId`). */
    fun wrapFamilyKey(
        dispatcherKey: ByteArray, familyKey: ByteArray, inviteId: String, sender: String, now: Long,
        nonce: ByteArray = WireCrypto.randomBytes(12)
    ): WireCrypto.Envelope = WireCrypto.seal(
        dispatcherKey, WireCrypto.Header(WRAP_FAMILY_ID, sender, inviteId, now), familyKey, nonce
    )

    /** The child name the dispatcher sees: one line, ≤ 40 characters, "A gyerek" when blank. */
    fun cleanChildName(raw: String?): String = DispatcherRules.cleanText(raw, MAX_CHILD_NAME_CHARS) ?: DEFAULT_CHILD_NAME

    /** The plain-JSON body of `POST <u>/api/dispatcher/bridge/join`. */
    fun joinBody(
        invite: DispatcherInvite, familyId: String, parentDeviceId: String, parentX25519: String,
        childName: String?, wrapped: WireCrypto.Envelope
    ): JSONObject = JSONObject()
        .put("inviteId", invite.inviteId)
        .put("inviteSecret", invite.inviteSecret)
        .put("familyId", familyId)
        .put("parentDeviceId", parentDeviceId)
        .put("parentX25519", parentX25519)
        .put("childName", cleanChildName(childName))
        .put("wrappedFamilyKey", wrapped.toJson())
}

/** What can go wrong when inviting (the UI turns each into a sentence). */
sealed class DispatcherInviteError(message: String) : Exception(message) {
    object Expired : DispatcherInviteError("expired")
    /** `409 dispatcher_exists`: the family already has a dispatcher; remove it first. */
    object DispatcherExists : DispatcherInviteError("dispatcher_exists")
    class Relay(val code: String) : DispatcherInviteError(code)
    /** The dashboard refused the join (code); the dispatcher member was removed again. */
    class Join(val code: String) : DispatcherInviteError(code)
}

/**
 * §11a steps 3–6 with the rollback: add the dispatcher member on the relay, then join on the
 * dashboard; a failed join removes the member again. Blocking: call off the main thread.
 * Returns the dispatcher's display name.
 */
object DispatcherInviteFlow {
    fun run(
        invite: DispatcherInvite, familyId: String, familyKey: ByteArray, childName: String?,
        identity: DeviceIdentity, api: RelayApi, transport: HttpTransport, now: Long = System.currentTimeMillis(),
        nonce: ByteArray = WireCrypto.randomBytes(12)
    ): String {
        if (invite.isExpired(now)) throw DispatcherInviteError.Expired
        val me = identity
        val key = DispatcherJoin.dispatcherKey(me.agreement, invite.dispatcherX25519, invite.inviteId)
        val wrapped = DispatcherJoin.wrapFamilyKey(key, familyKey, invite.inviteId, me.deviceId, now, nonce)
        val body = DispatcherJoin.joinBody(invite, familyId, me.deviceId, me.x25519Public, childName, wrapped)
        try {
            api.addDispatcher(familyId, invite.dispatcherDeviceId)
        } catch (e: RelayException) {
            if (e.status == 409 && e.code == "dispatcher_exists") throw DispatcherInviteError.DispatcherExists
            throw DispatcherInviteError.Relay(e.code.ifBlank { "http_${e.status}" })
        }
        try {
            val url = invite.baseUrl.trimEnd('/') + "/api/dispatcher/bridge/join"
            val res = transport.execute("POST", url, emptyMap(), body.toString().toByteArray(Charsets.UTF_8))
            val json = runCatching { res.json() }.getOrNull() ?: JSONObject()
            if (!res.ok || json.optBoolean("ok", true) == false) {
                throw DispatcherInviteError.Join(json.optString("error").ifBlank { "http_${res.status}" })
            }
            return DispatcherRules.cleanSenderName(json.optString("dispatcherName").ifBlank { null }) ?: "Diszpécser"
        } catch (e: Exception) {
            runCatching { api.removeDispatcher(familyId) }
            if (e is DispatcherInviteError) throw e
            throw DispatcherInviteError.Join("network")
        }
    }
}

package com.childsafety.engine.core.sync

import com.childsafety.engine.core.crypto.WireCrypto
import com.childsafety.engine.family.ChildLocation
import org.json.JSONObject

/** The dispatcher this app was built for: its device id and public key never come from the network. */
data class DispatcherTarget(val deviceId: String, val x25519Public: String)

/** A case whose messages this phone can open. */
class DispatcherCaseKey(val incidentId: String, val key: ByteArray)

/**
 * Crypto and bodies of dispatcher cases (docs/PAIRING_PROTOCOL.md §12). Pure; the relay and
 * SafeFrameParentKit use the same vectors, docs/test-vectors/dispatcher-cases.json. DEMO ONLY.
 */
object DispatcherCaseWire {
    const val OPEN = "case_open"
    const val LOCATION = "case_location"
    const val END = "case_end"
    const val CHAT = "case_chat"
    const val STATUS = "case_status"
    const val WITNESS = "case_witness"

    /**
     * The only types a case key may open on a phone. Everything else sealed with one is dropped, so
     * the dispatcher can never send, say, an answer to a time request.
     */
    val INCOMING = setOf(CHAT, STATUS, WITNESS)

    /** The §4 envelope `familyId` of a wrapped case key. */
    const val WRAP_FAMILY_ID = "dispatcher-case"
    const val HKDF_INFO = "safeframe/dispatcher-case/v1"

    fun newKey(): ByteArray = WireCrypto.randomBytes(32)

    /** The 32 raw bytes of a base64url key, or null. */
    fun decodeKey(text: String?): ByteArray? =
        text?.takeIf { it.length == 43 }?.let { runCatching { WireCrypto.unb64u(it) }.getOrNull() }?.takeIf { it.size == 32 }

    fun wrapKey(own: WireCrypto.AgreementKey, dispatcherX25519: String, incidentId: String): ByteArray =
        WireCrypto.hkdf(own.sharedSecret(WireCrypto.unb64u(dispatcherX25519)), incidentId.toByteArray(Charsets.UTF_8), HKDF_INFO, 32)

    /** The case key wrapped for the dispatcher (`familyId = "dispatcher-case"`, `id` = the incident). */
    fun wrapCaseKey(
        own: WireCrypto.AgreementKey, ownDeviceId: String, target: DispatcherTarget, incidentId: String,
        caseKey: ByteArray, now: Long, nonce: ByteArray = WireCrypto.randomBytes(12)
    ): WireCrypto.Envelope = WireCrypto.seal(
        wrapKey(own, target.x25519Public, incidentId), WireCrypto.Header(WRAP_FAMILY_ID, ownDeviceId, incidentId, now), caseKey, nonce
    )

    /** `POST /families/:id/dispatcher/cases` without the `opening`, which the outbox adds. */
    fun openRequest(target: DispatcherTarget, incidentId: String, wrappedKey: WireCrypto.Envelope): JSONObject =
        JSONObject().put("caseId", incidentId).put("dispatcher", target.deviceId).put("wrappedKey", wrappedKey.toJson())

    // --- bodies ---

    fun openBody(incidentId: String, createdAt: Long, childName: String?, fix: ChildLocation?): JSONObject =
        JSONObject().put("incidentId", incidentId).put("createdAt", createdAt).apply {
            childName?.let { put("childName", it) }
            if (fix != null) put("lat", fix.latitude).put("lon", fix.longitude).put("accuracy", fix.accuracy).put("locAt", fix.atMillis)
        }

    fun locationBody(incidentId: String, fix: ChildLocation): JSONObject =
        JSONObject().put("incidentId", incidentId).put("lat", fix.latitude).put("lon", fix.longitude)
            .put("accuracy", fix.accuracy).put("at", fix.atMillis)

    fun endBody(incidentId: String, at: Long): JSONObject = JSONObject().put("incidentId", incidentId).put("at", at)

    fun chatBody(id: String, incidentId: String, senderName: String, message: String, atMillis: Long): JSONObject =
        JSONObject().put("id", id).put("incidentId", incidentId).put("senderName", senderName).put("message", message).put("atMillis", atMillis)
}

package com.childsafety.engine.core.sync

import com.childsafety.engine.core.crypto.WireCrypto
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** The device's long-lived keys. Persisted by the app in Keystore-wrapped storage. */
class DeviceIdentity(val signing: WireCrypto.SigningKey, val agreement: WireCrypto.AgreementKey) {
    val deviceId: String = WireCrypto.deviceId(signing.publicKey)
    val ed25519Public: String get() = WireCrypto.b64u(signing.publicKey)
    val x25519Public: String get() = WireCrypto.b64u(agreement.publicKey)

    companion object {
        fun generate() = DeviceIdentity(WireCrypto.SigningKey.generate(), WireCrypto.AgreementKey.generate())
    }
}

data class HttpResponse(val status: Int, val body: String) {
    val ok: Boolean get() = status in 200..299
    fun json(): JSONObject = if (body.isBlank()) JSONObject() else JSONObject(body)
}

/** Blocking HTTP; callers run on a background thread (WorkManager / sync dispatcher). */
fun interface HttpTransport {
    @Throws(IOException::class)
    fun execute(method: String, url: String, headers: Map<String, String>, body: ByteArray?): HttpResponse
}

class OkHttpTransport(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()
) : HttpTransport {
    private val json = "application/json".toMediaType()

    override fun execute(method: String, url: String, headers: Map<String, String>, body: ByteArray?): HttpResponse {
        val requestBody = body?.toRequestBody(json) ?: if (method == "POST" || method == "PUT") ByteArray(0).toRequestBody(null) else null
        val request = Request.Builder().url(url).method(method, requestBody).apply {
            headers.forEach { (k, v) -> header(k, v) }
        }.build()
        client.newCall(request).execute().use { return HttpResponse(it.code, it.body?.string().orEmpty()) }
    }
}

/**
 * A refused relay call. [attemptsLeft] and [retryAfterSeconds] come with the family PIN check at
 * pairing (relay 1.11.0, docs/PAIRING_PROTOCOL.md §3a): -1 when the answer did not carry them.
 */
class RelayException(
    val status: Int,
    val code: String,
    val attemptsLeft: Int = -1,
    val retryAfterSeconds: Long = -1L
) : IOException("relay $status $code") {
    companion object {
        fun from(res: HttpResponse): RelayException {
            val o = runCatching { res.json() }.getOrNull()
            return RelayException(
                res.status, o?.optString("error").orEmpty(),
                o?.optInt("attemptsLeft", -1) ?: -1, o?.optLong("retryAfter", -1L) ?: -1L
            )
        }
    }
}

/**
 * Ed25519-signed calls to the relay (docs/PAIRING_PROTOCOL.md §2). The server never sees
 * plaintext: every family payload passed here is already an encrypted envelope.
 */
class RelayApi(
    baseUrl: String,
    private val identity: DeviceIdentity,
    private val transport: HttpTransport = OkHttpTransport(),
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val base = baseUrl.trimEnd('/')

    /**
     * Server time minus this phone's clock, learnt from a "stale" answer. A phone whose clock is
     * off (or was changed on purpose) would otherwise fail every signed call.
     */
    @Volatile
    var clockOffsetMs: Long = 0L
        private set

    fun call(method: String, path: String, body: JSONObject? = null): JSONObject {
        val bytes = body?.toString()?.toByteArray(Charsets.UTF_8)
        val res = send(method, path, bytes)
        if (res.status == 401) {
            val err = runCatching { res.json() }.getOrNull()
            val serverTime = err?.optLong("serverTime", 0L) ?: 0L
            if (err?.optString("error") == "stale" && serverTime > 0L) {
                clockOffsetMs = serverTime - clock()
                // A fresh nonce and timestamp: the rejected request never used its nonce.
                val retry = send(method, path, bytes)
                if (!retry.ok) throw RelayException.from(retry)
                return retry.json()
            }
        }
        if (!res.ok) throw RelayException.from(res)
        // A 2xx with a non-JSON body (proxy/CDN interstitial) must become a RelayException:
        // raw JSONException is not an IOException and would escape every catch in SyncEngine.
        return try {
            res.json()
        } catch (e: JSONException) {
            throw RelayException(res.status, "parse")
        }
    }

    private fun send(method: String, path: String, bytes: ByteArray?): HttpResponse {
        val ts = (clock() + clockOffsetMs).toString()
        val nonce = WireCrypto.b64u(WireCrypto.randomBytes(16))
        val canonical = WireCrypto.canonicalRequest(method, path, ts, nonce, bytes ?: ByteArray(0))
        val headers = mapOf(
            "x-sf-device" to identity.deviceId,
            "x-sf-timestamp" to ts,
            "x-sf-nonce" to nonce,
            "x-sf-signature" to WireCrypto.b64u(identity.signing.sign(canonical.toByteArray(Charsets.UTF_8)))
        )
        return transport.execute(method, base + path, headers, bytes)
    }

    // --- devices ---
    fun register(platform: String = "android", pushToken: String? = null): JSONObject = call(
        "POST", "/devices",
        JSONObject().put("ed25519Public", identity.ed25519Public).put("x25519Public", identity.x25519Public)
            .put("platform", platform).apply { if (pushToken != null) put("pushToken", pushToken) }
    )

    fun setPushToken(token: String?) =
        call("PUT", "/devices/${identity.deviceId}/push-token", JSONObject().put("pushToken", token ?: JSONObject.NULL))

    /** "Minden adat törlése": erases this device and its memberships on the server. */
    fun eraseDevice() = call("DELETE", "/devices/${identity.deviceId}")

    // --- pairing ---
    /** [pin] = the family PIN check (relay 1.11.0); null only in tests of the 2.14.x flow. */
    fun createPairing(pin: JSONObject? = null) =
        call("POST", "/pairing", pin?.let { JSONObject().put("pin", it) })
    /** 1.11.0: checks the code and returns the child's PBKDF2 salt/rounds and the attempts left. */
    fun pinParams(sid: String, code: String) = call("POST", "/pairing/$sid/pin-params", JSONObject().put("code", code))
    /** [newFamily] (relay 1.14.0): the child gets its own family, never a sibling's. */
    fun claimPairing(
        sid: String, code: String, wrappedFamilyKey: String?, pinProof: String? = null, pinConfirm: String? = null,
        newFamily: Boolean = false
    ) = call(
        "POST", "/pairing/$sid/claim",
        JSONObject().put("code", code).apply {
            if (wrappedFamilyKey != null) put("wrappedFamilyKey", wrappedFamilyKey)
            if (pinProof != null) put("pinProof", pinProof)
            if (pinConfirm != null) put("pinConfirm", pinConfirm)
            if (newFamily) put("newFamily", true)
        }
    )
    fun pairingState(sid: String) = call("GET", "/pairing/$sid")
    fun confirmPairing(sid: String, wrappedFamilyKey: String?) = call(
        "POST", "/pairing/$sid/confirm",
        JSONObject().apply { if (wrappedFamilyKey != null) put("wrappedFamilyKey", wrappedFamilyKey) }
    )

    // --- families ---
    fun family(familyId: String) = call("GET", "/families/$familyId")
    fun removeMember(familyId: String, deviceId: String) = call("DELETE", "/families/$familyId/members/$deviceId")
    // §12 (relay 1.23.0): dispatcher cases.
    /** A PARENT lets this child's SOS reach the dispatcher, or stops it. */
    fun setDispatcherSharing(familyId: String, on: Boolean) =
        call("PUT", "/families/$familyId/dispatcher/sharing", JSONObject().put("enabled", on))
    fun openDispatcherCase(familyId: String, request: JSONObject) = call("POST", "/families/$familyId/dispatcher/cases", request)
    fun postDispatcherCaseMessage(caseId: String, envelope: WireCrypto.Envelope) =
        call("POST", "/families/${envelope.familyId}/dispatcher/cases/$caseId/messages", envelope.toJson())
    /** §11a: a PARENT removes a dispatcher that an app before 4.3.0 invited. */
    fun removeDispatcher(familyId: String) = call("DELETE", "/families/$familyId/dispatcher")
    fun postEnvelope(envelope: WireCrypto.Envelope) = call("POST", "/families/${envelope.familyId}/messages", envelope.toJson())
    fun fetch(familyId: String, since: Long, limit: Int = 100) = call("GET", "/families/$familyId/messages?since=$since&limit=$limit")
    fun ack(familyId: String, cursor: Long) = call("POST", "/families/$familyId/messages/ack", JSONObject().put("cursor", cursor))

    // --- parent account (optional Google sign-in, code-locked backup) ---
    /** Links this device to the Google account; returns {accountId, backups: [{familyId, updatedAt}]}. */
    fun signInWithGoogle(idToken: String) = call("POST", "/accounts/google", JSONObject().put("idToken", idToken))
    fun backups() = call("GET", "/accounts/backups")
    fun putBackup(familyId: String, blob: String, verifier: String) =
        call("PUT", "/accounts/backups/$familyId", JSONObject().put("blob", blob).put("verifier", verifier))
    /** [addFamily] (relay 1.14.0): this phone may already be in other families (one per child). */
    fun restore(familyId: String, proof: String, addFamily: Boolean = false) = call(
        "POST", "/accounts/restore",
        JSONObject().put("familyId", familyId).put("proof", proof).apply { if (addFamily) put("addFamily", true) }
    )
    /** 1.14.0: the parent removed this child on its phone. */
    fun deleteBackup(familyId: String) = call("DELETE", "/accounts/backups/$familyId")
    fun deleteAccount() = call("DELETE", "/accounts/me")
}

fun WireCrypto.Envelope.toJson(): JSONObject = JSONObject()
    .put("v", v).put("id", id).put("familyId", familyId).put("sender", sender)
    .put("ts", ts).put("nonce", nonce).put("ct", ct)

fun envelopeFromJson(o: JSONObject) = WireCrypto.Envelope(
    v = o.getInt("v"), id = o.getString("id"), familyId = o.getString("familyId"),
    sender = o.getString("sender"), ts = o.getLong("ts"), nonce = o.getString("nonce"), ct = o.getString("ct")
)

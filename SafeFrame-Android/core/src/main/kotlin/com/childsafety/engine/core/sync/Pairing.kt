package com.childsafety.engine.core.sync

import com.childsafety.engine.core.crypto.WireCrypto
import com.childsafety.engine.core.crypto.WireCrypto.b64u
import com.childsafety.engine.core.crypto.WireCrypto.unb64u
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

/** Contents of the child's QR code: `safeframe://pair?sid=…&k=…&c=…`. */
data class PairingInvite(val sid: String, val childX25519: String, val code: String) {
    fun toUri(): String = "safeframe://pair?sid=${enc(sid)}&k=${enc(childX25519)}&c=${enc(code)}"

    companion object {
        fun parse(uri: String): PairingInvite? = runCatching {
            val u = URI(uri)
            if (u.scheme != "safeframe" || u.host != "pair") return null
            val q = u.rawQuery.split('&').associate {
                val (k, v) = it.split('=', limit = 2)
                k to URLDecoder.decode(v, "UTF-8")
            }
            val code = q.getValue("c")
            if (!code.matches(Regex("\\d{6}"))) return null
            PairingInvite(q.getValue("sid"), q.getValue("k"), code)
        }.getOrNull()

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    }
}

/** What both screens show: four emoji the parent compares before entering the PIN. */
class PairingSecrets(val pairKey: ByteArray, val sasEmoji: List<String>)

object Pairing {

    fun secrets(own: WireCrypto.AgreementKey, peerX25519: String, sid: String): PairingSecrets {
        val shared = own.sharedSecret(unb64u(peerX25519))
        return PairingSecrets(
            WireCrypto.pairKey(shared, sid),
            WireCrypto.sasIndices(shared, sid).map { WireCrypto.SAS_EMOJI[it] }
        )
    }

    /** Family key wrapped as an envelope under the pair key (docs/PAIRING_PROTOCOL.md §4). */
    fun wrap(pairKey: ByteArray, familyKey: ByteArray, sid: String, sender: String, now: Long): String =
        b64u(WireCrypto.seal(pairKey, WireCrypto.Header("pairing", sender, sid, now), familyKey).toJson().toString().toByteArray())

    fun unwrap(pairKey: ByteArray, wrapped: String): ByteArray =
        WireCrypto.open(pairKey, envelopeFromJson(JSONObject(String(unb64u(wrapped)))))
}

/**
 * Child side. [start] → show QR; [poll] until the parent claimed; show emoji; after the parent
 * confirms the match and enters the PIN on this phone, [confirm].
 */
class ChildPairing(private val api: RelayApi, private val identity: DeviceIdentity, private val existing: FamilySecrets?) {
    lateinit var invite: PairingInvite
        private set
    private var secrets: PairingSecrets? = null
    private var parentDeviceId: String? = null

    fun start(): PairingInvite {
        val r = api.createPairing()
        invite = PairingInvite(r.getString("sid"), identity.x25519Public, r.getString("code"))
        return invite
    }

    /** Returns the emoji once a parent has claimed the session, else null. */
    fun poll(): List<String>? {
        val s = api.pairingState(invite.sid)
        if (s.getString("status") != "claimed") return null
        val parent = s.getJSONObject("parent")
        parentDeviceId = parent.getString("deviceId")
        return Pairing.secrets(identity.agreement, parent.getString("x25519Public"), invite.sid).also { secrets = it }.sasEmoji
    }

    /** Call only after the emoji matched and the parent PIN was entered here. */
    fun confirm(now: Long = System.currentTimeMillis()): FamilySecrets {
        val sec = checkNotNull(secrets) { "poll() first" }
        val state = api.pairingState(invite.sid)
        val fromParent = state.optString("wrappedKeyFromParent").takeIf { it.isNotEmpty() && it != "null" }
        return if (fromParent != null) {
            val r = api.confirmPairing(invite.sid, null)
            FamilySecrets(r.getString("familyId"), Pairing.unwrap(sec.pairKey, fromParent))
        } else {
            val family = checkNotNull(existing) { "parent expects this child to supply the family key" }
            api.confirmPairing(invite.sid, Pairing.wrap(sec.pairKey, family.familyKey, invite.sid, identity.deviceId, now))
            family
        }
    }
}

/** Parent side: scan → [claim] (shows emoji) → wait for the child to confirm → [finish]. */
class ParentPairing(private val api: RelayApi, private val identity: DeviceIdentity, private val existing: FamilySecrets?) {
    private var secrets: PairingSecrets? = null
    private var invite: PairingInvite? = null
    private var familyKey: ByteArray? = null
    private var familyId: String? = null

    fun claim(invite: PairingInvite, now: Long = System.currentTimeMillis()): List<String> {
        val sec = Pairing.secrets(identity.agreement, invite.childX25519, invite.sid)
        val key = existing?.familyKey ?: WireCrypto.randomBytes(32)
        // The child supplies the key only if it already has a family and we do not; the server
        // then answers child_supplies_key (the code was accepted, the session stays open).
        val r = try {
            api.claimPairing(invite.sid, invite.code, Pairing.wrap(sec.pairKey, key, invite.sid, identity.deviceId, now))
        } catch (e: RelayException) {
            if (e.code != "child_supplies_key") throw e
            api.claimPairing(invite.sid, invite.code, null)
        }
        // The server returns the child's key; it must be the one in the QR (MITM check).
        check(r.getJSONObject("child").getString("x25519Public") == invite.childX25519) { "QR key mismatch" }
        this.invite = invite
        secrets = sec
        familyId = r.getString("familyId")
        familyKey = if (r.optBoolean("childSuppliesKey")) null else key
        return sec.sasEmoji
    }

    /** Returns the family once the child confirmed, else null. */
    fun finish(): FamilySecrets? {
        val inv = checkNotNull(invite)
        val s = api.pairingState(inv.sid)
        if (s.getString("status") != "confirmed") return null
        val key = familyKey ?: Pairing.unwrap(checkNotNull(secrets).pairKey, s.getString("wrappedKeyFromChild"))
        return FamilySecrets(checkNotNull(familyId), key)
    }
}

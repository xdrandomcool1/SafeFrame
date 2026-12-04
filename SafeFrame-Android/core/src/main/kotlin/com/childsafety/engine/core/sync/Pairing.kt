package com.childsafety.engine.core.sync

import com.childsafety.engine.core.crypto.WireCrypto
import com.childsafety.engine.core.crypto.WireCrypto.b64u
import com.childsafety.engine.core.crypto.WireCrypto.unb64u
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Contents of the child's QR code: `safeframe://pair?sid=…&k=…&c=…&p=…`. [pinKey] (`p`, 16 random
 * bytes, 2.15.0+) is the secret the family PIN proof is keyed with; it is only ever in the QR code
 * and on the two phones, never on the relay (docs/PAIRING_PROTOCOL.md §3a). A 2.14.x child's QR has
 * no `p`.
 */
data class PairingInvite(val sid: String, val childX25519: String, val code: String, val pinKey: String? = null) {
    fun toUri(): String = "safeframe://pair?sid=${enc(sid)}&k=${enc(childX25519)}&c=${enc(code)}" +
        (pinKey?.let { "&p=${enc(it)}" } ?: "")

    companion object {
        fun parse(uri: String): PairingInvite? = runCatching {
            val u = URI(uri.trim())
            if (u.scheme != "safeframe" || u.host != "pair") return null
            val q = u.rawQuery.split('&').associate {
                val (k, v) = it.split('=', limit = 2)
                k to URLDecoder.decode(v, "UTF-8")
            }
            val code = q.getValue("c")
            if (!code.matches(Regex("\\d{6}"))) return null
            if (unb64u(q.getValue("k")).size != 32) return null
            // A present but malformed `p` is a broken code, not an old one.
            val p = q["p"]
            if (p != null && (!p.matches(Regex("[A-Za-z0-9_-]{22}")) || unb64u(p).size != PinProof.KEY_BYTES)) return null
            PairingInvite(q.getValue("sid"), q.getValue("k"), code, p)
        }.getOrNull()

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    }
}

/** The family PIN's PBKDF2 record as the child's phone keeps it (never the PIN itself). */
class PinRecordData(val salt: ByteArray, val hash: ByteArray, val iterations: Int)

/**
 * The family PIN proof at pairing (docs/PAIRING_PROTOCOL.md §3a, vectors in
 * docs/test-vectors/pin.json). Standard primitives only: PBKDF2-HMAC-SHA256 and HMAC-SHA256.
 *
 * - `hash` = PBKDF2(PIN, salt, rounds) — the record every family phone already keeps.
 * - `verifier` = HMAC(pinKey, "safeframe/pin-verifier/v1|" + b64u(hash)) — the relay stores it and
 *   compares the parent's proof with it. Without `pinKey` (only in the QR code) it is not a
 *   brute-forceable PIN hash.
 * - `confirm` = HMAC(pinKey, "safeframe/pin-confirm/v1|sid|parentX25519|" + b64u(hash)) — the
 *   child checks it itself, so a relay that skipped its check (or an old relay) cannot pass.
 */
object PinProof {
    const val KEY_BYTES = 16

    fun hash(pin: String, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, iterations, 256)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    fun verifier(pinKey: ByteArray, hash: ByteArray): ByteArray = hmac(pinKey, "safeframe/pin-verifier/v1|${b64u(hash)}")

    fun confirm(pinKey: ByteArray, sid: String, parentX25519: String, hash: ByteArray): ByteArray =
        hmac(pinKey, "safeframe/pin-confirm/v1|$sid|$parentX25519|${b64u(hash)}")

    fun same(a: ByteArray, b: ByteArray): Boolean = MessageDigest.isEqual(a, b)

    private fun hmac(key: ByteArray, message: String): ByteArray =
        Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(message.toByteArray(Charsets.UTF_8)) }
}

/**
 * Why a 2.15.0 pairing stopped for a reason the user has to act on (as opposed to a relay error,
 * which stays a [RelayException]). The screens turn each into a Hungarian sentence.
 */
class PairingProblem(val reason: Reason) : Exception(reason.name) {
    enum class Reason {
        /** The relay does not know the PIN check (older than 1.11.0): never pair without it. */
        RELAY_TOO_OLD,
        /** The child's QR code has no PIN secret: the child's phone runs 2.14.x. */
        CHILD_APP_TOO_OLD,
        /** The parent's PIN proof is missing or wrong on the child's own check. */
        PIN_NOT_VERIFIED,
        /** The relay returned a different child key than the QR code holds (MITM check). */
        QR_KEY_MISMATCH,
        /** 2.18.0: a second child, but the relay (older than 1.14.0) would put it into the sibling's family. */
        RELAY_TOO_OLD_FOR_CHILDREN
    }
}

/**
 * What the parent needs before the PIN pad: the child's PBKDF2 parameters and the attempts left.
 * [separateFamilies]: the relay (1.14.0+) gives every child its own family.
 */
class PinChallenge(
    val salt: ByteArray, val iterations: Int, val attemptsLeft: Int, val childHasFamily: Boolean,
    val separateFamilies: Boolean = false
)

/** What both screens show: four emoji the parent compares. */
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
 * Child side. [start] → show QR; [poll] until a parent claimed with the right family PIN (checked
 * by the relay and again here); show emoji; after the parent taps "Egyezik" on this phone,
 * [confirm]. [pin] is this phone's PIN record, snapshotted when the session starts.
 */
class ChildPairing(
    private val api: RelayApi,
    private val identity: DeviceIdentity,
    private val existing: FamilySecrets?,
    private val pin: PinRecordData
) {
    lateinit var invite: PairingInvite
        private set
    private var secrets: PairingSecrets? = null
    private var pinKey: ByteArray? = null

    fun start(): PairingInvite {
        val key = WireCrypto.randomBytes(PinProof.KEY_BYTES)
        val r = api.createPairing(
            JSONObject().put("salt", b64u(pin.salt)).put("iter", pin.iterations).put("verifier", b64u(PinProof.verifier(key, pin.hash)))
        )
        // An older relay ignores the PIN check and would let any parent claim: no QR code then.
        if (!r.optBoolean("pinCheck", false)) throw PairingProblem(PairingProblem.Reason.RELAY_TOO_OLD)
        pinKey = key
        invite = PairingInvite(r.getString("sid"), identity.x25519Public, r.getString("code"), b64u(key))
        return invite
    }

    /**
     * Returns the emoji once a parent has claimed the session with the family PIN, else null.
     * Throws [PairingProblem] (PIN_NOT_VERIFIED) when the claim carries no valid proof.
     */
    fun poll(): List<String>? {
        val s = api.pairingState(invite.sid)
        if (s.getString("status") != "claimed") return null
        val parent = s.getJSONObject("parent")
        val parentX = parent.getString("x25519Public")
        val given = s.optString("pinConfirm").takeIf { it.isNotEmpty() && it != "null" }
        val expected = PinProof.confirm(checkNotNull(pinKey), invite.sid, parentX, pin.hash)
        if (!s.optBoolean("pinCheck", false) || given == null || !PinProof.same(expected, runCatching { unb64u(given) }.getOrDefault(ByteArray(0)))) {
            throw PairingProblem(PairingProblem.Reason.PIN_NOT_VERIFIED)
        }
        return Pairing.secrets(identity.agreement, parentX, invite.sid).also { secrets = it }.sasEmoji
    }

    /** Call only after the emoji matched. */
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

/**
 * Parent side: scan → [prepare] (checks the code, fetches the child's PBKDF2 parameters) → the
 * parent types the family PIN → [claim] (shows emoji) → wait for the child to confirm → [finish].
 *
 * [newFamily] (2.18.0, docs/PAIRING_PROTOCOL.md §3 "Several children"): every child gets its own
 * family and key; [existing] then only says whether this phone already has a child. A phone that
 * does refuses a relay that cannot keep the families apart.
 */
class ParentPairing(
    private val api: RelayApi,
    private val identity: DeviceIdentity,
    private val existing: FamilySecrets?,
    private val newFamily: Boolean = false
) {
    private var secrets: PairingSecrets? = null
    private var invite: PairingInvite? = null
    private var challenge: PinChallenge? = null
    private var familyKey: ByteArray? = null
    private var familyId: String? = null

    /** Throws [PairingProblem] for an old child app or an old relay, [RelayException] otherwise. */
    fun prepare(invite: PairingInvite): PinChallenge {
        if (invite.pinKey == null) throw PairingProblem(PairingProblem.Reason.CHILD_APP_TOO_OLD)
        val r = try {
            api.pinParams(invite.sid, invite.code)
        } catch (e: RelayException) {
            throw when {
                // Before 1.11.0 the route does not exist (the generic not_found, not pairing_not_found).
                e.status == 404 && e.code == "not_found" -> PairingProblem(PairingProblem.Reason.RELAY_TOO_OLD)
                e.code == "child_app_too_old" -> PairingProblem(PairingProblem.Reason.CHILD_APP_TOO_OLD)
                else -> e
            }
        }
        val ch = PinChallenge(
            unb64u(r.getString("salt")), r.getInt("iter"), r.optInt("attemptsLeft", -1), r.optBoolean("childHasFamily"),
            r.optBoolean("separateFamilies")
        )
        // An older relay would put this child into the sibling's family (shared key): never.
        if (newFamily && existing != null && !ch.separateFamilies) throw PairingProblem(PairingProblem.Reason.RELAY_TOO_OLD_FOR_CHILDREN)
        return ch.also { this.invite = invite; challenge = it }
    }

    /**
     * Proves [pin] and claims the session. Slow (PBKDF2): call off the main thread. A wrong PIN is
     * a [RelayException] `wrong_pin` with [RelayException.attemptsLeft], or `pin_locked`.
     */
    fun claim(invite: PairingInvite, pin: String, now: Long = System.currentTimeMillis()): List<String> {
        val ch = challenge?.takeIf { this.invite == invite } ?: prepare(invite)
        val pinKey = unb64u(checkNotNull(invite.pinKey))
        val hash = PinProof.hash(pin, ch.salt, ch.iterations)
        val proof = b64u(PinProof.verifier(pinKey, hash))
        val confirm = b64u(PinProof.confirm(pinKey, invite.sid, identity.x25519Public, hash))
        val sec = Pairing.secrets(identity.agreement, invite.childX25519, invite.sid)
        // newFamily: a fresh key for this child's own family, unless the child already has one.
        val key = (if (newFamily) null else existing?.familyKey) ?: WireCrypto.randomBytes(32)
        // The child supplies the key if it already has a family and we join it.
        val childSupplies = ch.childHasFamily && (newFamily || existing == null)
        val r = try {
            api.claimPairing(
                invite.sid, invite.code, if (childSupplies) null else Pairing.wrap(sec.pairKey, key, invite.sid, identity.deviceId, now),
                proof, confirm, newFamily
            )
        } catch (e: RelayException) {
            if (e.code != "child_supplies_key") throw e
            api.claimPairing(invite.sid, invite.code, null, proof, confirm, newFamily)
        }
        // An older relay drops the proof without a word: never treat that as a checked PIN.
        if (!r.optBoolean("pinVerified", false)) throw PairingProblem(PairingProblem.Reason.RELAY_TOO_OLD)
        // The server returns the child's key; it must be the one in the QR (MITM check).
        if (r.getJSONObject("child").getString("x25519Public") != invite.childX25519) throw PairingProblem(PairingProblem.Reason.QR_KEY_MISMATCH)
        // Defence in depth: a new child must never land in the family this phone already has.
        if (newFamily && !ch.childHasFamily && existing != null && r.getString("familyId") == existing.familyId) {
            throw PairingProblem(PairingProblem.Reason.RELAY_TOO_OLD_FOR_CHILDREN)
        }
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

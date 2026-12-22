package com.childsafety.engine.core.sync

import com.childsafety.engine.core.crypto.WireCrypto
import com.childsafety.engine.family.DispatcherInfo
import com.childsafety.engine.family.DispatcherRules
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.math.min
import kotlin.random.Random

/** Plaintext inside an envelope: `{"type":…,"body":…,"sentAt":…}` (docs/ARCHITECTURE.md). */
data class WireMessage(val type: String, val body: JSONObject, val sentAt: Long) {
    fun encode(): ByteArray =
        JSONObject().put("type", type).put("body", body).put("sentAt", sentAt).toString().toByteArray(Charsets.UTF_8)

    companion object {
        const val TIME_REQUEST = "time_request"
        const val TIME_ANSWER = "time_answer"
        /** 3.7.0, child to parent: "Szünetet kérek" — request to turn screen protection off. */
        const val PAUSE_REQUEST = "pause_request"
        /** 3.7.0, parent to child: approval or denial of a protection pause request. */
        const val PAUSE_ANSWER = "pause_answer"
        const val SIGNAL = "signal"
        const val LIMITS_UPDATE = "limits_update"
        const val AGREEMENT_UPDATE = "agreement_update"
        const val QUICK_ACTION = "quick_action"
        const val HEARTBEAT = "heartbeat"
        const val LOCATION = "location"
        /** The parent PIN's PBKDF2 record (never the PIN): every family phone uses the same PIN. */
        const val PIN_UPDATE = "pin_update"
        /** Parent to child: AI screen protection on/off, which apps, how often. */
        const val PROTECTION_UPDATE = "protection_update"
        /** Child to parent: the launcher apps (package + name) for the protection app picker. */
        const val APP_LIST = "app_list"
        /** Parent to child: send the app list again now. */
        const val APP_LIST_REQUEST = "app_list_request"
        /** 2.17.0, parent to child: the child phone's settings (family/RemoteControl.kt). */
        const val CHILD_SETTINGS = "child_settings"
        /** 2.17.0, parent to family: which remote features this parent app understands. */
        const val PARENT_HELLO = "parent_hello"
        /** 3.7.6, child to parent: "Megérkeztem" / "Elindultam" (family/CheckInsAndAnswerNotes.kt). */
        const val CHECKIN = "checkin"
        /** 4.0, child to family: a new shared SOS incident (family/SosIncidentModels.kt). */
        const val SOS_INCIDENT = "sos_incident"
        /** 4.0, parent to family: SEEN / CAN_GO / CANNOT_GO / GOING on an incident. */
        const val SOS_RESPONSE = "sos_response"
        /** 4.0, parent to family: claim / explicit handoff of the primary responder role. */
        const val SOS_PRIMARY = "sos_primary"
        /** 4.0, child to family: accept a pending primary claim (the only way to resolve competing claims). */
        const val SOS_PRIMARY_ACCEPT = "sos_primary_accept"
        /** 4.0, parent to child: one position for an active incident, opt-in, expiring. */
        const val SOS_LOCATION = "sos_location"
        /** 4.0, both directions: incident-scoped chat (quick replies; free text capability-gated). */
        const val SOS_CHAT = "sos_chat"
        /** 4.0, child to family: the incident is over; stops location/chat acceptance. */
        const val SOS_RESOLVE = "sos_resolve"
        /** 4.1.0 dispatcher demo, both directions: dispatcher ↔ family chat on an incident. */
        const val DISPATCHER_CHAT = "dispatcher_chat"
        /** 4.1.0 dispatcher demo, dispatcher → family: status update on an incident. */
        const val DISPATCHER_STATUS = "dispatcher_status"
        /** 4.1.0 dispatcher demo, dispatcher → family: a witness report arrived nearby. */
        const val WITNESS_REPORT_ALERT = "witness_report_alert"
        /**
         * 4.1.0 dispatcher demo (§11b), child → family + dispatcher: a quiet "show me on the
         * dispatcher's map" request (`active: true`) or its end (`active: false`). Not an SOS.
         */
        const val DISPATCHER_REQUEST = "dispatcher_request"

        fun decode(bytes: ByteArray): WireMessage {
            val o = JSONObject(String(bytes, Charsets.UTF_8))
            return WireMessage(o.getString("type"), o.optJSONObject("body") ?: JSONObject(), o.optLong("sentAt"))
        }
    }
}

/**
 * A message decrypted from a known family member. [senderRole] is the member's role from the
 * relay's family member rows ("PARENT" / "CHILD"); null when the row did not carry one (older
 * relay). Handlers use it to enforce sender-role rules: new SOS 2.0 types fail closed on a null
 * role, legacy types keep working for compatibility.
 */
data class Incoming(
    val id: String, val sender: String, val message: WireMessage, val senderRole: String? = null,
    /**
     * 4.3.0 (§12): set when the message was sealed with the key of this dispatcher case instead of
     * the family key. Then [senderRole] is "DISPATCHER" only for the dispatcher this app was built for.
     */
    val caseId: String? = null
)

class FamilySecrets(val familyId: String, val familyKey: ByteArray)

/** One queued envelope; it is already encrypted, so retries resend identical bytes and id. */
data class OutboxItem(
    val envelope: WireCrypto.Envelope, val attempts: Int = 0, val nextAttemptAt: Long = 0,
    /** 4.3.0: goes to the dispatcher's case instead of the family's mailbox. */
    val case: CaseRoute? = null
)

/** [openRequest] = this envelope opens the case (the request around it); null = a later message of it. */
data class CaseRoute(val caseId: String, val openRequest: String? = null)

interface OutboxStore {
    fun load(): List<OutboxItem>
    fun save(items: List<OutboxItem>)
}

/**
 * 4.0.8: a message the relay permanently rejected (4xx, not access-loss, not SOS-critical, not
 * 413). It is kept instead of dropped so the UI can warn "N üzenet nem kézbesíthető" and the
 * user can retry later (e.g. after a relay fix). The envelope stays encrypted; [type] is the
 * decrypted wire type for display only.
 */
data class DeadLetterItem(val envelope: WireCrypto.Envelope, val type: String, val reason: String, val deadAt: Long)

/** Method names differ from [OutboxStore] so one class can implement both (JVM erasure). */
interface DeadLetterStore {
    fun loadDeadLetters(): List<DeadLetterItem>
    fun saveDeadLetters(items: List<DeadLetterItem>)
}

/** Default for existing [SyncEngine] constructions that do not pass a dead letter store. */
object NoOpDeadLetterStore : DeadLetterStore {
    override fun loadDeadLetters(): List<DeadLetterItem> = emptyList()
    override fun saveDeadLetters(items: List<DeadLetterItem>) {}
}

/** UI-facing summary of undeliverable messages. */
data class DeadLetterSummary(val count: Int, val types: Map<String, Int>)

/** Sync state that must survive restarts: pull cursor and recently seen message ids. */
interface SyncStateStore {
    fun cursor(): Long
    fun setCursor(cursor: Long)
    fun seenIds(): Set<String>
    fun setSeenIds(ids: Set<String>)
}

/** JSON file persistence (app-private dir on Android). Writes go through a temp file + rename. */
class FileSyncStore(private val dir: File) : OutboxStore, SyncStateStore, DeadLetterStore {
    private val outboxFile = File(dir, "outbox.json")
    private val stateFile = File(dir, "sync_state.json")
    private val deadLetterFile = File(dir, "dead_letter.json")

    @Synchronized
    override fun load(): List<OutboxItem> {
        val a = read(outboxFile)?.optJSONArray("items") ?: return emptyList()
        // A damaged row (truncated file, bad JSON) is dropped: it cannot be delivered anyway,
        // and throwing here would wedge send/flush forever.
        return (0 until a.length()).mapNotNull { i ->
            runCatching {
                val it = a.getJSONObject(i)
                OutboxItem(
                    envelopeFromJson(it.getJSONObject("envelope")), it.optInt("attempts"), it.optLong("nextAttemptAt"),
                    it.optString("caseId").ifBlank { null }?.let { id -> CaseRoute(id, it.optString("caseOpen").ifBlank { null }) }
                )
            }.getOrNull()
        }
    }

    @Synchronized
    override fun save(items: List<OutboxItem>) {
        val a = JSONArray()
        items.forEach {
            a.put(JSONObject().put("envelope", it.envelope.toJson()).put("attempts", it.attempts).put("nextAttemptAt", it.nextAttemptAt).apply {
                it.case?.let { c -> put("caseId", c.caseId); c.openRequest?.let { r -> put("caseOpen", r) } }
            })
        }
        write(outboxFile, JSONObject().put("items", a))
    }

    @Synchronized
    override fun cursor(): Long = read(stateFile)?.optLong("cursor") ?: 0L

    @Synchronized
    override fun setCursor(cursor: Long) = write(stateFile, (read(stateFile) ?: JSONObject()).put("cursor", cursor))

    @Synchronized
    override fun seenIds(): Set<String> {
        val a = read(stateFile)?.optJSONArray("seen") ?: return emptySet()
        return (0 until a.length()).map(a::getString).toSet()
    }

    @Synchronized
    override fun setSeenIds(ids: Set<String>) =
        write(stateFile, (read(stateFile) ?: JSONObject()).put("seen", JSONArray(ids.toList())))

    @Synchronized
    override fun loadDeadLetters(): List<DeadLetterItem> {
        val a = read(deadLetterFile)?.optJSONArray("items") ?: return emptyList()
        return (0 until a.length()).mapNotNull { i ->
            runCatching {
                val it = a.getJSONObject(i)
                DeadLetterItem(
                    envelopeFromJson(it.getJSONObject("envelope")),
                    it.optString("type", "unknown"),
                    it.optString("reason", ""),
                    it.optLong("deadAt")
                )
            }.getOrNull()
        }
    }

    @Synchronized
    override fun saveDeadLetters(items: List<DeadLetterItem>) {
        val a = JSONArray()
        items.forEach {
            a.put(JSONObject()
                .put("envelope", it.envelope.toJson())
                .put("type", it.type)
                .put("reason", it.reason)
                .put("deadAt", it.deadAt))
        }
        write(deadLetterFile, JSONObject().put("items", a))
    }

    private fun read(f: File): JSONObject? =
        if (f.exists()) runCatching { JSONObject(f.readText()) }.getOrNull() else null

    private fun write(f: File, o: JSONObject) {
        dir.mkdirs()
        val tmp = File(dir, f.name + ".tmp")
        tmp.writeText(o.toString())
        if (!tmp.renameTo(f)) {
            f.delete()
            tmp.renameTo(f)
        }
    }
}

/**
 * Offline-first sync for one family. `send` encrypts and queues; `flush` delivers with
 * exponential backoff; `pull` fetches, decrypts, dedups by message id and acks.
 */
class SyncEngine(
    private val api: RelayApi,
    private val identity: DeviceIdentity,
    private val secrets: () -> FamilySecrets?,
    private val outbox: OutboxStore,
    private val state: SyncStateStore,
    private val deadLetter: DeadLetterStore = NoOpDeadLetterStore,
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: Random = Random.Default,
    /** 4.3.0 (§12): the dispatcher this app was built for ("" = none) and the cases it can open. */
    private val dispatcherDeviceId: String = "",
    private val caseKeys: () -> List<DispatcherCaseKey> = { emptyList() },
    /** The relay refused a case message for good: (case, error code, the case itself was refused). */
    private val onCaseRefused: (String, String, Boolean) -> Unit = { _, _, _ -> }
) {
    /** Encrypts and queues; returns the message id, or null when the device is not paired. */
    @Synchronized
    fun send(type: String, body: JSONObject): String? {
        val s = secrets() ?: return null
        val now = clock()
        val header = WireCrypto.Header(s.familyId, identity.deviceId, UUID.randomUUID().toString(), now)
        val envelope = WireCrypto.seal(s.familyKey, header, WireMessage(type, body, now).encode())
        outbox.save(outbox.load() + OutboxItem(envelope))
        return header.id
    }

    /**
     * 4.3.0 (§12): queues a message for a dispatcher case, sealed with the case key. With
     * [openRequest] it opens the case. The queue is sent in order, so what was queued before (the
     * SOS to the parents) always leaves first.
     */
    @Synchronized
    fun sendCase(caseId: String, caseKey: ByteArray, type: String, body: JSONObject, openRequest: JSONObject? = null): String? {
        val s = secrets() ?: return null
        val now = clock()
        val header = WireCrypto.Header(s.familyId, identity.deviceId, UUID.randomUUID().toString(), now)
        val envelope = WireCrypto.seal(caseKey, header, WireMessage(type, body, now).encode())
        outbox.save(outbox.load() + OutboxItem(envelope, case = CaseRoute(caseId, openRequest?.toString())))
        return header.id
    }

    private fun post(item: OutboxItem) {
        val route = item.case
        when {
            route == null -> api.postEnvelope(item.envelope) // 201, or 200 {duplicate} after a lost reply
            route.openRequest != null ->
                api.openDispatcherCase(item.envelope.familyId, JSONObject(route.openRequest).put("opening", item.envelope.toJson()))
            else -> api.postDispatcherCaseMessage(route.caseId, item.envelope)
        }
    }

    /**
     * 4.0.7: the relay answered `unknown_device` (401: this phone's identity is gone there, e.g.
     * after "Minden adat törlése" on another install) or `not_member` (403: the parent removed this
     * phone from the family). Neither heals by retrying, so the engine stops calling the relay for
     * this family until [accessBlockedUntil] (1 min, doubling to 6 h) instead of every 5–15 s
     * (66 such calls in one hour on 2026-12-20). The code is kept for the UI; null = no problem.
     */
    @Volatile var accessLost: String? = null
        private set
    @Volatile var accessBlockedUntil: Long = 0L
        private set
    private var accessStrikes = 0

    /** True while [accessLost] holds this family back. */
    fun accessBlocked(now: Long = clock()): Boolean = accessLost != null && now < accessBlockedUntil

    private fun noteAccess(e: RelayException) {
        if (!isAccessLoss(e)) return
        accessStrikes = (accessStrikes + 1).coerceAtMost(30)
        accessLost = e.code
        accessBlockedUntil = clock() + accessBackoffMs(accessStrikes)
    }

    private fun accessOk() {
        accessStrikes = 0
        accessLost = null
        accessBlockedUntil = 0L
    }

    /** Returns how many envelopes are still queued. */
    @Synchronized
    fun flush(): Int {
        val now = clock()
        if (accessBlocked(now)) return outbox.load().size
        val remaining = mutableListOf<OutboxItem>()
        val deadLetters = mutableListOf<DeadLetterItem>()
        val refusedCases = mutableSetOf<String>()
        val refusals = mutableListOf<Triple<String, String, Boolean>>()
        for (item in outbox.load()) {
            val route = item.case
            if (route != null && route.caseId in refusedCases) continue
            // A message of a case the relay does not know yet waits for its opening.
            if (route != null && route.openRequest == null && remaining.any { it.case?.caseId == route.caseId && it.case.openRequest != null }) {
                remaining += item
                continue
            }
            // 4.0.7: once the relay said this phone is gone, keep the rest for a re-added phone.
            if (item.nextAttemptAt > now || accessBlocked(now)) {
                remaining += item
                continue
            }
            val done = try {
                post(item)
                // 4.0.8: a successful send proves the relay knows this phone again.
                accessOk()
                true
            } catch (e: RelayException) {
                if (isAccessLoss(e)) {
                    noteAccess(e)
                    remaining += item
                    continue
                }
                if (route != null && e.status in 400..499 && e.status != 401 && e.status != 429) {
                    // Final for the dispatcher only; the SOS to the parents went out on its own.
                    val opening = route.openRequest != null
                    if (opening) refusedCases += route.caseId
                    refusals += Triple(route.caseId, e.code, opening)
                    true
                } else if (e.status in 400..499 && e.status != 401 && e.status != 429) {
                    // 4.0.8: a permanent 4xx used to drop the item silently — an SOS could
                    // vanish forever. Now: SOS-critical types and 413 (too_large, the relay
                    // limit may be raised) stay in the outbox and retry with backoff; other
                    // types move to the dead letter store so the UI can surface them.
                    val msg = decryptMessage(item.envelope)
                    when {
                        msg != null && isSosCritical(msg) -> false // never drop SOS, keep retrying
                        e.status == 413 -> false                    // too_large: retry, relay config may change
                        msg == null -> false                        // cannot verify type: keep, do not drop blindly
                        else -> {
                            deadLetters += DeadLetterItem(
                                item.envelope, msg.type,
                                "http_${e.status}" + (if (e.code.isNotBlank()) " ${e.code}" else ""),
                                now
                            )
                            true // removed from outbox, persisted to dead letter below
                        }
                    }
                } else {
                    false // 5xx, 429, network: retry with backoff
                }
            } catch (e: IOException) {
                false
            }
            if (!done) remaining += item.copy(attempts = item.attempts + 1, nextAttemptAt = now + backoffMs(item.attempts + 1))
        }
        outbox.save(remaining)
        if (deadLetters.isNotEmpty()) {
            val combined = deadLetter.loadDeadLetters() + deadLetters
            // Cap the dead letter store so a misbehaving relay cannot grow it without bound.
            deadLetter.saveDeadLetters(combined.takeLast(MAX_DEAD_LETTERS))
        }
        refusals.forEach { (caseId, code, opening) -> onCaseRefused(caseId, code, opening) }
        return remaining.size
    }

    /** Decrypts a queued envelope to inspect its wire type (error path only, never the hot path). */
    private fun decryptMessage(envelope: WireCrypto.Envelope): WireMessage? {
        val s = secrets() ?: return null
        return runCatching { WireMessage.decode(WireCrypto.open(s.familyKey, envelope)) }.getOrNull()
    }

    /**
     * 4.0.8: message types that must never be dropped on a 4xx — an SOS that never reaches the
     * parent is the worst failure this app can have. Includes the legacy `signal` with
     * category SOS and every SOS 2.0 type.
     */
    private fun isSosCritical(msg: WireMessage): Boolean {
        if (msg.type in SOS_CRITICAL_TYPES) return true
        return msg.type == WireMessage.SIGNAL && msg.body.optString("category") == "SOS"
    }

    /** UI-facing: how many messages are undeliverable and of which types. */
    @Synchronized
    fun deadLetterSummary(): DeadLetterSummary {
        val items = deadLetter.loadDeadLetters()
        return DeadLetterSummary(items.size, items.groupBy { it.type }.mapValues { it.value.size })
    }

    /** Moves every dead letter back to the outbox for a fresh delivery attempt. Returns the count. */
    @Synchronized
    fun retryDeadLetters(): Int {
        val items = deadLetter.loadDeadLetters()
        if (items.isEmpty()) return 0
        val now = clock()
        outbox.save(outbox.load() + items.map { OutboxItem(it.envelope, 0, now) })
        deadLetter.saveDeadLetters(emptyList())
        return items.size
    }

    /** Discards the dead letter list (e.g. the user acknowledged the warning). */
    @Synchronized
    fun clearDeadLetters() {
        deadLetter.saveDeadLetters(emptyList())
    }

    /** 1 s, 2 s, 4 s … capped at 5 min, plus up to 25 % jitter. */
    fun backoffMs(attempts: Int): Long {
        val base = min(MAX_BACKOFF_MS, 1000L shl (attempts - 1).coerceIn(0, 20))
        return base + random.nextLong(base / 4 + 1)
    }

    /**
     * 2.18.0: how many child devices the family had at the last [pull] (-1 = not known yet). More
     * than one means two children share a family key (paired before 2.18.0): the parent app says so.
     */
    @Volatile var childMembers: Int = -1
        private set

    /**
     * 4.1.0 dispatcher demo: the device id of the family's DISPATCHER member at the last [pull]
     * (null = none, or not known yet). The child shows "Megjelenés a diszpécsernél" only then.
     */
    @Volatile var dispatcherMemberId: String? = null
        private set

    /** 4.3.0 (§12): what the relay said about the dispatcher at the last [pull]; null = older relay. */
    @Volatile var dispatcherInfo: DispatcherInfo? = null
        private set

    /** Opens an envelope with the family key (members only) or the key of one of this family's cases. */
    private fun openIncoming(env: WireCrypto.Envelope, familyKey: ByteArray, isMember: Boolean): Pair<ByteArray, String?>? {
        if (isMember) runCatching { WireCrypto.open(familyKey, env) }.getOrNull()?.let { return it to null }
        for (c in caseKeys()) runCatching { WireCrypto.open(c.key, env) }.getOrNull()?.let { return it to c.incidentId }
        return null
    }

    /** Pulls everything since the stored cursor; [handle] runs once per new message. */
    @Synchronized
    fun pull(handle: (Incoming) -> Unit): Int {
        val s = secrets() ?: return 0
        if (accessBlocked()) throw RelayException(if (accessLost == "not_member") 403 else 401, accessLost ?: "")
        val family = try {
            api.family(s.familyId)
        } catch (e: RelayException) {
            noteAccess(e)
            throw e
        }
        accessOk()
        val membersJson = family.getJSONArray("members")
        val members = (0 until membersJson.length()).map { membersJson.getJSONObject(it).getString("deviceId") }.toSet()
        // 4.0: deviceId → role, so handlers can enforce sender-role rules (SOS 2.0 fails closed
        // on a null role; legacy types keep working for compatibility with older relays).
        val roles = HashMap<String, String>(membersJson.length())
        for (i in 0 until membersJson.length()) {
            val m = membersJson.getJSONObject(i)
            val role = m.optString("role").ifBlank { null }
            if (role != null) roles[m.getString("deviceId")] = role
        }
        childMembers = roles.values.count { it == "CHILD" }
        dispatcherMemberId = roles.entries.firstOrNull { it.value == "DISPATCHER" }?.key
        dispatcherInfo = family.optJSONObject("dispatcher")?.let {
            DispatcherInfo(it.optBoolean("available"), it.optBoolean("sharing"), it.optString("deviceId").ifBlank { null })
        }
        var cursor = state.cursor()
        val seen = LinkedHashSet(state.seenIds())
        var delivered = 0
        while (true) {
            val messages = api.fetch(s.familyId, cursor, PAGE).getJSONArray("messages")
            var advanced = false
            for (i in 0 until messages.length()) {
                // One malformed row (bad cursor or envelope) must not wedge the family cursor:
                // skip the row, keep the good ones — the same policy as an undecryptable envelope.
                runCatching {
                    val row = messages.getJSONObject(i)
                    cursor = maxOf(cursor, row.getLong("cursor"))
                    advanced = true
                    val env = envelopeFromJson(row.getJSONObject("envelope"))
                    val isMember = env.sender in members
                    val isDispatcher = dispatcherDeviceId.isNotEmpty() && env.sender == dispatcherDeviceId
                    if (env.id in seen || !(isMember || isDispatcher) || env.familyId != s.familyId) return@runCatching
                    val (plain, caseId) = openIncoming(env, s.familyKey, isMember) ?: return@runCatching
                    val message = runCatching { WireMessage.decode(plain) }.getOrNull() ?: return@runCatching
                    // A case key opens case messages about that very case and nothing else.
                    if (caseId != null && (message.type !in DispatcherCaseWire.INCOMING || message.body.optString("incidentId") != caseId)) return@runCatching
                    seen += env.id
                    val role = if (caseId != null && isDispatcher) DispatcherRules.ROLE_DISPATCHER else roles[env.sender]
                    handle(Incoming(env.id, env.sender, message, role, caseId))
                    delivered++
                }
            }
            if (messages.length() < PAGE) break
            if (!advanced) break // a full page with no usable cursor: stop, not loop forever
        }
        state.setSeenIds(seen.toList().takeLast(MAX_SEEN).toSet())
        state.setCursor(cursor)
        // 4.0.7: ack only a cursor the relay has not heard yet. Acking the same cursor after every
        // empty poll was a third of all sync calls (7 146 of ~21 600 in two days).
        if (cursor > 0 && cursor > ackedCursor) {
            api.ack(s.familyId, cursor)
            ackedCursor = cursor
        }
        return delivered
    }

    /** The last cursor the relay confirmed; -1 = none this process (the first round acks once). */
    @Volatile private var ackedCursor = -1L

    companion object {
        const val MAX_BACKOFF_MS = 5 * 60_000L
        /** 4.0.7: the longest pause after `unknown_device` / `not_member`. */
        const val MAX_ACCESS_BACKOFF_MS = 6 * 3600_000L
        /** 4.0.8: cap on persisted dead letters so a broken relay cannot grow the file forever. */
        const val MAX_DEAD_LETTERS = 100

        /** 4.0.8: SOS 2.0 wire types that are never dropped on a 4xx, no matter the status. */
        val SOS_CRITICAL_TYPES = setOf(
            WireMessage.SOS_INCIDENT,
            WireMessage.SOS_RESPONSE,
            WireMessage.SOS_PRIMARY,
            WireMessage.SOS_PRIMARY_ACCEPT,
            WireMessage.SOS_LOCATION,
            WireMessage.SOS_CHAT,
            WireMessage.SOS_RESOLVE
        )

        /** 4.0.7: answers that mean this phone is no longer on the relay or in the family. */
        fun isAccessLoss(e: RelayException): Boolean =
            (e.status == 401 && e.code == "unknown_device") || (e.status == 403 && e.code == "not_member")

        /** 1 min, 2 min, 4 min … capped at 6 h. */
        fun accessBackoffMs(strikes: Int): Long =
            min(MAX_ACCESS_BACKOFF_MS, 60_000L shl (strikes - 1).coerceIn(0, 20))
        private const val PAGE = 100
        private const val MAX_SEEN = 2000
    }
}

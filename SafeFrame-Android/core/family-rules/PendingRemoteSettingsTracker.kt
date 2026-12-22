package com.childsafety.engine.family

/**
 * 2.17.0: the parent's phone manages everything the child's "parent mode" used to (docs/changelogs/android/v2.17.0.md).
 *
 * Pure Kotlin (no Android imports), mirrored by SafeFrameParentKit `RemoteControl.swift`; shared
 * vectors in docs/test-vectors/remote-control.json.
 *
 * Three pieces travel inside the existing end-to-end encrypted envelopes, so the relay sees
 * nothing new:
 * - `child_settings` (parent → child): the child phone's settings that used to be switched in the
 *   child's parent mode ([ChildSettings]). Newest revision wins, like `protection_update`.
 * - `parent_hello` (parent → family): which remote features this parent app understands
 *   ([Caps]). A child that never heard one keeps the moved settings in its PIN area, so a family
 *   with only an older parent app loses nothing.
 * - heartbeat additions (child → parent): `caps`, `applied` revisions and the values the child's
 *   phone really runs (`limitsNow`, `protectionNow`, `settingsNow`, `device`). Numbers, switches
 *   and package names only — never content, never what is typed or seen.
 *
 * Every field is optional both ways: an older app ignores unknown types and keys, and a missing
 * key means "not reported", never "off".
 */
data class ChildSettings(
    /** The keyboard's nudge before sending a risky message. */
    val keyboardNudges: Boolean = true,
    /** Short vibrations on taps and answers on the child's phone. */
    val haptics: Boolean = true,
    /** Debug: the black plates show category and confidence (this child phone only). */
    val plateDebug: Boolean = false,
    /** Debug: detection numbers to the relay for threshold tuning (GEMINI.md §10). */
    val detectionLog: Boolean = false,
    /** The parent's edit time; the child keeps the newest one only. */
    val revision: Long = 0L
) {
    /** Same values, ignoring when they were set. */
    fun sameValues(o: ChildSettings): Boolean =
        keyboardNudges == o.keyboardNudges && haptics == o.haptics && plateDebug == o.plateDebug && detectionLog == o.detectionLog
}

/** Feature names a peer announces; unknown names are ignored. */
object Caps {
    /** Understands `child_settings`. */
    const val CHILD_SETTINGS = "child_settings"
    /** Limits carry `allowedApps` (always-allowed apps chosen from the child's own app list). */
    const val ALLOWED_APPS = "allowed_apps"
    /** Child: the heartbeat reports `applied` revisions and the running values. */
    const val APPLIED_REPORT = "applied_report"

    /** 3.7.6: understands `checkin` (a parent shows and announces check-ins; the child's widget offers them). */
    const val CHECKIN = "checkin"
    /** 3.7.6: understands the optional `note` on `time_answer` / `pause_answer`. */
    const val ANSWER_NOTE = "answerNote"
    /** 4.0: understands the SOS 2.0 shared-incident wire types (`sos_incident` … `sos_resolve`). */
    const val SOS2 = "sos2"
    /** 4.0: accepts free-text SOS chat; announced by default since 4.0.6 (quick replies always work). */
    const val SOS2_FREE_TEXT = "sos2_free_text"

    /** 4.3.0, child only: its SOS can open a dispatcher case (docs/PAIRING_PROTOCOL.md §12). */
    const val DISPATCHER_CASE = "dispatcher_case"

    /** What this build announces, in both roles. */
    val ALL: Set<String> = setOf(CHILD_SETTINGS, ALLOWED_APPS, APPLIED_REPORT, CHECKIN, ANSWER_NOTE, SOS2, SOS2_FREE_TEXT)

    /** What a child's phone announces in its heartbeat. */
    val CHILD: Set<String> = ALL + DISPATCHER_CASE

    /** 3.7.6: features a parent app adds; once any parent announced one, the child keeps it. */
    val PARENT_FEATURES: Set<String> = setOf(CHECKIN, ANSWER_NOTE, SOS2)

    /** A parent app that manages the moved settings: the child can drop its local fallback. */
    fun parentManagesChild(caps: Set<String>): Boolean = CHILD_SETTINGS in caps && ALLOWED_APPS in caps

    /** 3.7.6, child phone: a parent app shows check-ins, so the check-in widget offers its buttons. */
    fun parentTakesCheckIns(caps: Set<String>): Boolean = CHECKIN in caps

    /**
     * Child phone: the caps to keep after a `parent_hello` announcing [heard]. One managing parent
     * is enough (an older second parent never brings the local fallback back), and a feature one
     * parent announced ([PARENT_FEATURES]) is kept when an older second parent says hello later.
     */
    fun mergeParentHello(current: Set<String>, heard: Set<String>): Set<String> {
        val base = if (parentManagesChild(current) && !parentManagesChild(heard)) current else heard
        return base + current.intersect(PARENT_FEATURES)
    }
}

/** Revisions the child's phone has applied, from its heartbeat. 0 = nothing applied yet. */
data class AppliedRevisions(val limits: Long = 0L, val protection: Long = 0L, val settings: Long = 0L)

/**
 * How the child's phone is set up, from its heartbeat: what only the person holding that phone can
 * change (Android permissions and system dialogs). Null = not reported (older app).
 */
data class ChildDeviceStatus(
    val overlay: Boolean? = null,
    val notifications: Boolean? = null,
    val keyboardEnabled: Boolean? = null,
    /** "always", "foreground" or "off". */
    val location: String? = null,
    val uninstallProtection: Boolean? = null,
    val batteryUnrestricted: Boolean? = null,
    /** "running", "consent" (the VPN consent is missing), "off". */
    val dns: String? = null,
    /** Debug detection log: sending fails. */
    val detectionLogFailing: Boolean? = null,
    /** Debug detection log: last successful upload, rounded down to 15 minutes. */
    val detectionLogSentAt: Long? = null
) {
    /** Things the parent should ask to be fixed on the child's phone. */
    fun needsAttention(protectionWanted: Boolean, dnsWanted: Boolean): List<String> = buildList {
        if (overlay == false) add("overlay")
        if (notifications == false) add("notifications")
        if (keyboardEnabled == false) add("keyboard")
        if (uninstallProtection == false) add("uninstall")
        if (batteryUnrestricted == false && protectionWanted) add("battery")
        if (dnsWanted && dns == "consent") add("dns")
    }
}

/** What the parent's screen says about one remote setting. */
enum class ApplyState {
    /** The child's phone reported this revision or a newer one. */
    APPLIED,
    /** Sent, the child's phone has not confirmed it yet (offline, asleep, or not synced). */
    PENDING,
    /** The child's app does not report revisions (older than 2.17.0): sent, cannot be confirmed. */
    UNCONFIRMED,
    /** The child's app is too old to apply this at all. */
    UNSUPPORTED;

    companion object {
        /**
         * [sent]: this parent phone's last revision (0 = it never sent one). [applied]: the child's
         * reported revision, null when the child does not report ([childReports] false).
         * [childUnderstands]: false only for a message type the child's app ignores entirely.
         */
        fun of(sent: Long, applied: Long?, childReports: Boolean, childUnderstands: Boolean = true): ApplyState = when {
            !childUnderstands -> UNSUPPORTED
            sent <= 0L -> APPLIED
            !childReports || applied == null -> UNCONFIRMED
            applied >= sent -> APPLIED
            else -> PENDING
        }
    }
}

/** This parent phone's last sent revisions, so "pending" can be told from "applied". */
data class SentRevisions(val limits: Long = 0L, val protection: Long = 0L, val settings: Long = 0L)

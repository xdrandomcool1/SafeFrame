package com.childsafety.engine.ui.pairing

/** What the pairing screen does with a newly tapped/scanned global invite. */
internal enum class PendingInviteDecision { KEEP, CLEAR, ACCEPT }

/** Keeps a second invite while another prepare/claim is in flight; never erases it unseen. */
internal fun pendingInviteDecision(
    scanning: Boolean,
    currentSid: String?,
    rejectedSids: Set<String>,
    incomingSid: String
): PendingInviteDecision {
    if (!scanning) return PendingInviteDecision.KEEP
    if (currentSid != null) {
        return if (currentSid == incomingSid) PendingInviteDecision.CLEAR else PendingInviteDecision.KEEP
    }
    return if (incomingSid in rejectedSids) PendingInviteDecision.CLEAR else PendingInviteDecision.ACCEPT
}

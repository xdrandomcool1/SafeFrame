package com.childsafety.engine

import com.childsafety.engine.ui.pairing.PendingInviteDecision
import com.childsafety.engine.ui.pairing.pendingInviteDecision
import org.junit.Assert.assertEquals
import org.junit.Test

/** Regression: a second invite is never erased while Google or another prepare is pending. */
class PendingInviteLogicTest {

    @Test fun inviteDecisionsPreservePendingWork() {
        assertEquals(PendingInviteDecision.KEEP,
            pendingInviteDecision(scanning = false, currentSid = null, rejectedSids = emptySet(), incomingSid = "B"))
        assertEquals(PendingInviteDecision.KEEP,
            pendingInviteDecision(scanning = true, currentSid = "A", rejectedSids = emptySet(), incomingSid = "B"))
        assertEquals(PendingInviteDecision.CLEAR,
            pendingInviteDecision(scanning = true, currentSid = "A", rejectedSids = emptySet(), incomingSid = "A"))
        assertEquals(PendingInviteDecision.CLEAR,
            pendingInviteDecision(scanning = true, currentSid = null, rejectedSids = setOf("B"), incomingSid = "B"))
        assertEquals(PendingInviteDecision.ACCEPT,
            pendingInviteDecision(scanning = true, currentSid = null, rejectedSids = setOf("A"), incomingSid = "B"))
    }
}

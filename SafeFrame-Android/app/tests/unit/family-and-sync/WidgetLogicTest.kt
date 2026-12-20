package com.childsafety.engine

import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.LimitPolicy
import com.childsafety.engine.family.RequestKind
import com.childsafety.engine.family.RequestReason
import com.childsafety.engine.family.RequestStatus
import com.childsafety.engine.family.SafetySignal
import com.childsafety.engine.family.ScreenProtection
import com.childsafety.engine.family.Severity
import com.childsafety.engine.family.SignalCategory
import com.childsafety.engine.family.TimeRequest
import com.childsafety.engine.widget.ParentWidgetChildSnapshot
import com.childsafety.engine.widget.ParentWidgetFeedBuilder
import com.childsafety.engine.widget.SosWidgetPhase
import com.childsafety.engine.widget.SosWidgetStateMachine
import com.childsafety.engine.widget.SosWidgetTimestamps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class WidgetLogicTest {

    @Before
    fun reset() = FamilyStore.wipe()

    // --- Child SOS widget: 2 taps to red "Biztos?" confirmation, 3rd confirms + 60s cooldown ---

    @Test
    fun sosFirstTapDoesNothingVisuallyAndDoesNotSend() {
        val t0 = 1_766_000_000_000L
        val r1 = SosWidgetStateMachine.onTap(SosWidgetTimestamps(), t0)
        assertEquals(SosWidgetPhase.PRE_ARMED, r1.phase)
        assertFalse("1st tap must never send SOS", r1.shouldSendSos)
        assertFalse("1st tap must not visibly change widget", r1.shouldRedraw)
        assertEquals(t0 + SosWidgetStateMachine.PRE_ARM_WINDOW_MS, r1.next.preArmedUntil)
    }

    @Test
    fun sosFirstTapExpiresBackToIdleIfUntouched() {
        val t0 = 1_766_000_000_000L
        val r1 = SosWidgetStateMachine.onTap(SosWidgetTimestamps(), t0)
        val afterExpiry = t0 + SosWidgetStateMachine.PRE_ARM_WINDOW_MS + 1L
        val resolved = SosWidgetStateMachine.resolve(r1.next, afterExpiry)
        assertEquals(SosWidgetPhase.IDLE, resolved.phase)

        // A later tap after expiry is tap 1 again — still silent, still no red prompt.
        val r2 = SosWidgetStateMachine.onTap(r1.next, afterExpiry)
        assertEquals(SosWidgetPhase.PRE_ARMED, r2.phase)
        assertFalse(r2.shouldRedraw)
        assertFalse(r2.shouldSendSos)
    }

    @Test
    fun sosSecondTapWithinWindowShowsRedConfirmationWithoutSending() {
        val t0 = 1_766_000_000_000L
        val r1 = SosWidgetStateMachine.onTap(SosWidgetTimestamps(), t0)
        val r2 = SosWidgetStateMachine.onTap(r1.next, t0 + 1_200L)
        assertEquals(SosWidgetPhase.CONFIRMING, r2.phase)
        assertTrue("2nd tap turns widget red asking 'Biztos?'", r2.shouldRedraw)
        assertFalse("2nd tap asks confirmation first; does not send yet", r2.shouldSendSos)
        assertEquals(0L, r2.next.preArmedUntil)
        assertEquals(t0 + 1_200L + SosWidgetStateMachine.CONFIRM_WINDOW_MS, r2.next.confirmUntil)
    }

    @Test
    fun sosCancelFromConfirmingReturnsToIdleWithoutSending() {
        val t0 = 1_766_000_000_000L
        val r1 = SosWidgetStateMachine.onTap(SosWidgetTimestamps(), t0)
        val r2 = SosWidgetStateMachine.onTap(r1.next, t0 + 1_000L)
        val cancelled = SosWidgetStateMachine.onCancel(r2.next, t0 + 2_000L)
        assertEquals(SosWidgetPhase.IDLE, SosWidgetStateMachine.resolve(cancelled, t0 + 2_000L).phase)
    }

    @Test
    fun sosConfirmSendsOnceAndEnforcesCooldownAgainstPilingUp() {
        val t0 = 1_766_000_000_000L
        val r1 = SosWidgetStateMachine.onTap(SosWidgetTimestamps(), t0)
        val r2 = SosWidgetStateMachine.onTap(r1.next, t0 + 800L)
        val r3 = SosWidgetStateMachine.onTap(r2.next, t0 + 1_600L)

        assertEquals(SosWidgetPhase.COOLDOWN, r3.phase)
        assertTrue("confirm tap must send SOS once", r3.shouldSendSos)
        assertTrue(r3.shouldRedraw)
        assertEquals(5, SosWidgetStateMachine.cooldownSecondsLeft(r3.remainingMs))

        // Rapid repeated taps during cooldown must NEVER send another SOS or arm.
        var ts = r3.next
        for (offset in listOf(100L, 500L, 2_000L, 4_000L, 4_900L)) {
            val spam = SosWidgetStateMachine.onTap(ts, t0 + 1_600L + offset)
            assertEquals(SosWidgetPhase.COOLDOWN, spam.phase)
            assertFalse("cooldown must block SOS pile-up at +${offset}ms", spam.shouldSendSos)
            ts = spam.next
        }

        // Cancel during cooldown cannot bypass cooldown either.
        val afterCancel = SosWidgetStateMachine.onCancel(ts, t0 + 4_000L)
        assertEquals(SosWidgetPhase.COOLDOWN, SosWidgetStateMachine.resolve(afterCancel, t0 + 4_000L).phase)

        // Once the 5 s cooldown finishes (60 s until 3.7.7), the widget returns cleanly to IDLE and requires 2 taps again.
        val afterCooldown = t0 + 1_600L + SosWidgetStateMachine.COOLDOWN_MS + 1L
        assertEquals(SosWidgetPhase.IDLE, SosWidgetStateMachine.resolve(ts, afterCooldown).phase)
        val fresh1 = SosWidgetStateMachine.onTap(ts, afterCooldown)
        assertEquals(SosWidgetPhase.PRE_ARMED, fresh1.phase)
        assertFalse(fresh1.shouldSendSos)
        assertFalse(fresh1.shouldRedraw)
    }

    // --- Child time-request widget: stays pending until parent actually interacts ---

    @Test
    fun childTimeRequestRemainsOpenUntilParentInteractsAndBlocksDuplicates() {
        val t0 = 1_766_000_000_000L
        FamilyStore.update { it.copy(onboarded = true, role = DeviceRole.CHILD) }

        FamilyStore.requestMoreTime(60, null, now = t0)
        val created = FamilyStore.state.value.requests.single()
        assertEquals(60, created.minutes)
        assertEquals(RequestStatus.PENDING, created.status)

        // Remains waiting across minutes of refreshes without parent interaction.
        assertTrue(created.isOpen(t0 + 1_000L))
        assertTrue(created.isOpen(t0 + 60_000L))
        assertTrue(created.isOpen(t0 + 30 * 60_000L))

        // Duplicate tap while waiting does not create a second request or reset the open one.
        FamilyStore.requestMoreTime(30, null, now = t0 + 5_000L)
        assertEquals(1, FamilyStore.state.value.requests.size)
        assertEquals(60, FamilyStore.state.value.requests.single().minutes)
        assertEquals(RequestStatus.PENDING, FamilyStore.state.value.requests.single().status)

        // Once parent approves, request leaves waiting state and bonus minutes apply immediately.
        FamilyStore.answerRequest(created.id, approve = true, grantedMinutes = 60, now = t0 + 45_000L)
        val after = FamilyStore.state.value
        assertFalse(after.requests.single().isOpen(t0 + 45_000L))
        assertEquals(RequestStatus.APPROVED, after.requests.single().status)
        assertEquals(60, LimitPolicy.bonusToday(after, t0 + 45_000L))
    }

    @Test
    fun newTimeRequestStillCreatedEvenWhenHistoryIsAt50Cap() {
        val t0 = 1_766_000_000_000L
        val old = (1..50).map { i ->
            TimeRequest(id = i.toLong(), minutes = 15, requestedAt = t0 - i * 60_000L, status = RequestStatus.APPROVED, grantedMinutes = 15)
        }
        FamilyStore.update { it.copy(onboarded = true, role = DeviceRole.CHILD, requests = old) }
        val beforeId = FamilyStore.state.value.requests.first().id

        FamilyStore.requestMoreTime(60, null, now = t0)
        val newest = FamilyStore.state.value.requests.first()
        assertTrue("new request must have a new id even when list stays capped at 50", newest.id != beforeId)
        assertEquals(50, FamilyStore.state.value.requests.size)
        assertEquals(RequestStatus.PENDING, newest.status)
        assertEquals(60, newest.minutes)
    }

    // --- Parent widget feed: ALL open requests (time + pause across all children), protection issues, & alerts ---

    @Test
    fun parentWidgetFeedIncludesAllTimeAndPauseRequestsProtectionIssuesAndAlertsAcrossChildren() {
        val now = 1_766_000_000_000L
        val childAState = FamilyState(
            onboarded = true,
            role = DeviceRole.PARENT,
            childName = "Bence",
            protection = ScreenProtection(enabled = false, revision = 10L),
            requests = listOf(
                TimeRequest(id = 101L, minutes = 60, requestedAt = now - 30_000L, reason = RequestReason.HOMEWORK, kind = RequestKind.MORE_TIME),
                TimeRequest(id = 102L, minutes = 0, requestedAt = now - 10_000L, kind = RequestKind.PROTECTION_PAUSE),
                TimeRequest(id = 103L, minutes = 15, requestedAt = now - 90_000L, status = RequestStatus.APPROVED, grantedMinutes = 15)
            ),
            signals = listOf(
                SafetySignal(SignalCategory.SOS, Severity.HIGH, now - 5_000L),
                SafetySignal(SignalCategory.BULLYING, Severity.MEDIUM, now - 120_000L)
            ),
            signalsSeenAt = now - 60_000L
        )
        val childBState = FamilyState(
            onboarded = true,
            role = DeviceRole.PARENT,
            childName = "Anna",
            protection = ScreenProtection(enabled = true, revision = 20L),
            childProtectionRunning = false,
            requests = listOf(
                TimeRequest(id = 201L, minutes = 30, requestedAt = now - 20_000L, kind = RequestKind.MORE_TIME)
            ),
            signals = listOf(
                SafetySignal(SignalCategory.SCREEN_PROTECTION_OFF, Severity.MEDIUM, now - 15_000L)
            ),
            signalsSeenAt = 0L
        )

        val feed = ParentWidgetFeedBuilder.build(
            children = listOf(
                ParentWidgetChildSnapshot("fam-a", "primary", "Bence", childAState, 40),
                ParentWidgetChildSnapshot("fam-b", "fam-b", "Anna", childBState, 20)
            ),
            now = now,
            sosAlarmPlaying = true,
            defaultChildName = "Gyerek"
        )

        assertTrue(feed.multiChild)
        assertTrue(feed.sosAlarmPlaying)
        // All 3 open requests (Bence pause + Anna +30 + Bence +60), newest first, answered request excluded.
        assertEquals(3, feed.totalOpenRequests)
        assertEquals(listOf(102L, 201L, 101L), feed.openRequests.map { it.request.id })
        assertTrue(feed.openRequests[0].request.isProtectionPause)
        assertEquals("fam-a", feed.openRequests[0].familyId)
        assertEquals("fam-b", feed.openRequests[1].familyId)

        // Both protection issues surfaced (Bence off, Anna stopped).
        assertEquals(2, feed.protectionIssues.size)
        assertTrue(feed.protectionIssues.first { it.familyId == "fam-a" }.isOff)
        assertFalse(feed.protectionIssues.first { it.familyId == "fam-b" }.isOff)

        // All 3 alerts surfaced newest first, with 2 unread (SOS + SCREEN_PROTECTION_OFF).
        assertEquals(3, feed.alerts.size)
        assertEquals(2, feed.totalUnreadAlerts)
        assertEquals(SignalCategory.SOS, feed.alerts[0].signal.category)
        assertTrue(feed.alerts[0].isUnread)
        assertEquals(SignalCategory.SCREEN_PROTECTION_OFF, feed.alerts[1].signal.category)
        assertTrue(feed.alerts[1].isUnread)
        assertEquals(SignalCategory.BULLYING, feed.alerts[2].signal.category)
        assertFalse(feed.alerts[2].isUnread)
    }

    @Test
    fun parentWidgetFeedReportsEmptyWhenEverythingIsHealthyAndClear() {
        val now = 1_766_000_000_000L
        val healthy = FamilyState(
            onboarded = true,
            role = DeviceRole.PARENT,
            childName = "Bence",
            protection = ScreenProtection(enabled = true, revision = 10L),
            childProtectionRunning = true
        )
        val feed = ParentWidgetFeedBuilder.build(
            children = listOf(ParentWidgetChildSnapshot("fam-a", "primary", "Bence", healthy, 15)),
            now = now,
            sosAlarmPlaying = false,
            defaultChildName = "Gyerek"
        )
        assertTrue(feed.isEmpty)
        assertFalse(feed.multiChild)
        assertEquals(0, feed.totalOpenRequests)
        assertEquals(0, feed.totalUnreadAlerts)
    }
}

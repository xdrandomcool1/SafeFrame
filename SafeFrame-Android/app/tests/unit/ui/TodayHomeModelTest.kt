package com.childsafety.engine.ui.parent

import com.childsafety.engine.family.SafetySignal
import com.childsafety.engine.family.Severity
import com.childsafety.engine.family.SignalCategory
import com.childsafety.engine.family.SosIncident
import com.childsafety.engine.family.SosIncidentState
import com.childsafety.engine.family.SosIncidentStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 4.0.0: the simplified parent "Ma" shows attention first and a 3-signal preview. */
class TodayHomeModelTest {

    @Test fun attentionOrderPutsSosThenRequestsThenWarnings() {
        val order = TodayHomeModel.attentionOrder(
            hasActiveSos = true,
            hasOpenRequests = true,
            protectionOff = true,
            protectionStopped = false,
            online = false,
            hasChildWarnings = true
        )
        assertEquals(
            listOf(
                TodayHomeModel.Attention.SOS,
                TodayHomeModel.Attention.REQUESTS,
                TodayHomeModel.Attention.PROTECTION_OFF,
                TodayHomeModel.Attention.OFFLINE,
                TodayHomeModel.Attention.CHILD_WARNINGS
            ),
            order
        )
    }

    @Test fun absentItemsAreNotListed() {
        assertTrue(TodayHomeModel.attentionOrder(
            hasActiveSos = false, hasOpenRequests = false, protectionOff = false,
            protectionStopped = false, online = true, hasChildWarnings = false
        ).isEmpty())
        val onlyOffline = TodayHomeModel.attentionOrder(
            hasActiveSos = false, hasOpenRequests = false, protectionOff = false,
            protectionStopped = false, online = false, hasChildWarnings = false
        )
        assertEquals(listOf(TodayHomeModel.Attention.OFFLINE), onlyOffline)
        val stopped = TodayHomeModel.attentionOrder(
            hasActiveSos = false, hasOpenRequests = false, protectionOff = false,
            protectionStopped = true, online = true, hasChildWarnings = false
        )
        assertEquals(listOf(TodayHomeModel.Attention.PROTECTION_STOPPED), stopped)
    }

    @Test fun signalsPreviewTakesAtMostThreeNewest() {
        val signals = (1..6).map { SafetySignal(SignalCategory.BULLYING, Severity.LOW, it.toLong()) }
        val preview = TodayHomeModel.signalsPreview(signals)
        assertEquals(3, preview.size)
        assertEquals(signals.take(3), preview)
        assertEquals(TodayHomeModel.SIGNALS_PREVIEW_COUNT, 3)
    }

    @Test fun signalsPreviewHandlesEmptyAndShortLists() {
        assertTrue(TodayHomeModel.signalsPreview(emptyList()).isEmpty())
        val two = listOf(
            SafetySignal(SignalCategory.GROOMING, Severity.HIGH, 2L),
            SafetySignal(SignalCategory.BULLYING, Severity.LOW, 1L)
        )
        assertEquals(two, TodayHomeModel.signalsPreview(two))
    }

    // --- 4.0.2: the legacy SOS banner never duplicates an SOS 2.0 incident card ---

    private fun incident(createdAt: Long, active: Boolean = true) = SosIncidentState(
        SosIncident(
            id = "a1b2c3d4-e5f6-7890-abcd-ef1234567890",
            createdBy = "child-device-0001",
            createdAt = createdAt,
            status = if (active) SosIncidentStatus.ACTIVE else SosIncidentStatus.RESOLVED,
            resolvedAt = if (active) null else createdAt + 1000L
        )
    )

    @Test fun legacyBannerShowsWhenNoIncidentCoversTheSignal() {
        val sos = SafetySignal(SignalCategory.SOS, Severity.HIGH, 1_000_000L)
        assertTrue(TodayHomeModel.legacySosBannerNeeded(sos, emptyList()))
        // An incident far outside the dual-send window does not cover the signal.
        assertTrue(TodayHomeModel.legacySosBannerNeeded(sos, listOf(incident(1_000_000L + 10 * 60_000L))))
        // 4.0.3: a closed incident covers its signal, so the closed SOS leaves "Ma".
        assertFalse(TodayHomeModel.legacySosBannerNeeded(sos, listOf(incident(1_000_000L, active = false))))
        // No active SOS signal → no banner at all.
        assertFalse(TodayHomeModel.legacySosBannerNeeded(null, emptyList()))
    }

    @Test fun legacyBannerIsSuppressedWhenAnIncidentCoversTheSameSos() {
        val sosAt = 1_000_000L
        val sos = SafetySignal(SignalCategory.SOS, Severity.HIGH, sosAt)
        // Dual-send uses the same timestamp for signal + sos_incident.
        assertFalse(TodayHomeModel.legacySosBannerNeeded(sos, listOf(incident(sosAt))))
        // Within the window (clock skew / relay delay) it is still covered.
        assertFalse(TodayHomeModel.legacySosBannerNeeded(sos, listOf(incident(sosAt + 4 * 60_000L))))
        assertFalse(TodayHomeModel.legacySosBannerNeeded(sos, listOf(incident(sosAt - 4 * 60_000L))))
        // Just outside the window the banner returns (a genuinely separate, older SOS).
        assertTrue(TodayHomeModel.legacySosBannerNeeded(sos, listOf(incident(sosAt + 6 * 60_000L))))
    }
}

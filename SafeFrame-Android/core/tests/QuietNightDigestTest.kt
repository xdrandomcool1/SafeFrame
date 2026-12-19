package com.childsafety.engine

import com.childsafety.engine.family.DaySummary
import com.childsafety.engine.family.DigestClock
import com.childsafety.engine.family.EveningDigest
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.HeldItem
import com.childsafety.engine.family.HeldKind
import com.childsafety.engine.family.HeldQueue
import com.childsafety.engine.family.NotifyPrefs
import com.childsafety.engine.family.QuietHold
import com.childsafety.engine.family.SafetySignal
import com.childsafety.engine.family.Severity
import com.childsafety.engine.family.SignalCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class QuietNightDigestTest {

    private val budapest = TimeZone.getTimeZone("Europe/Budapest")
    private val quiet = NotifyPrefs(quietHours = true)

    private fun at(day: Int, hour: Int, minute: Int = 0, month: Int = Calendar.DECEMBER, zone: TimeZone = budapest): Long =
        Calendar.getInstance(zone).apply {
            clear(); set(2026, month, day, hour, minute, 0)
        }.timeInMillis

    private fun held(child: String, kind: HeldKind = HeldKind.SIGNAL, at: Long = 1L) =
        HeldItem(kind, if (kind == HeldKind.SIGNAL) SignalCategory.BULLYING else null, child, at)

    // --- What is held -------------------------------------------------------------------------

    @Test fun nonUrgentSignalInsideTheWindowIsHeld() {
        assertTrue(QuietHold.holdsSignal(quiet, SignalCategory.BULLYING, Severity.MEDIUM, 23 * 60))
        assertTrue(QuietHold.holdsSignal(quiet, SignalCategory.LIMIT_REACHED, Severity.LOW, 3 * 60))
        assertTrue(QuietHold.holdsSignal(quiet, SignalCategory.GROOMING, Severity.LOW, 6 * 60 + 59))
    }

    @Test fun sosAndHighAndProtectionOffAreNeverHeld() {
        for (minute in listOf(22 * 60, 23 * 60 + 30, 2 * 60, 6 * 60 + 59)) {
            for (sev in Severity.values()) {
                assertFalse("SOS $sev", QuietHold.holdsSignal(quiet, SignalCategory.SOS, sev, minute))
                assertFalse("protection off $sev", QuietHold.holdsSignal(quiet, SignalCategory.PROTECTION_OFF, sev, minute))
                assertFalse("screen protection off $sev", QuietHold.holdsSignal(quiet, SignalCategory.SCREEN_PROTECTION_OFF, sev, minute))
            }
            for (cat in SignalCategory.values()) {
                assertFalse("HIGH $cat", QuietHold.holdsSignal(quiet, cat, Severity.HIGH, minute))
            }
        }
        // And HIGH still rings under the existing rule.
        assertTrue(quiet.rings(Severity.HIGH, 23 * 60))
    }

    @Test fun nothingIsHeldOutsideTheWindowOrWithoutQuietHours() {
        assertFalse(QuietHold.holdsSignal(quiet, SignalCategory.BULLYING, Severity.MEDIUM, 7 * 60))
        assertFalse(QuietHold.holdsSignal(quiet, SignalCategory.BULLYING, Severity.MEDIUM, 21 * 60 + 59))
        assertFalse(QuietHold.holdsSignal(NotifyPrefs(), SignalCategory.BULLYING, Severity.MEDIUM, 23 * 60))
    }

    @Test fun onlyHighIsNotAHold() {
        val both = NotifyPrefs(quietHours = true, onlyHigh = true)
        assertFalse(QuietHold.holdsSignal(both, SignalCategory.BULLYING, Severity.LOW, 23 * 60))
    }

    // --- Queue --------------------------------------------------------------------------------

    @Test fun queueIsCappedAndCountsWhatFellOff() {
        var q = HeldQueue()
        repeat(QuietHold.CAP + 5) { q = QuietHold.add(q, held("Bence", at = it.toLong())) }
        q = QuietHold.add(q, held("Lili", HeldKind.REQUEST, at = 999L))
        assertEquals(QuietHold.CAP, q.items.size)
        assertEquals(6, q.droppedSignals)
        assertEquals(999L, q.items.last().atMillis)
        val s = QuietHold.summarize(q)!!
        assertEquals(QuietHold.CAP + 5, s.signals)
        assertEquals(1, s.requests)
    }

    @Test fun summaryListsEachChildOnceInOrder() {
        var q = HeldQueue()
        for (n in listOf("Bence", "Lili", "Bence", " ", "Lili")) q = QuietHold.add(q, held(n))
        q = QuietHold.add(q, held("Bence", HeldKind.REQUEST))
        val s = QuietHold.summarize(q)!!
        assertEquals(5, s.signals)
        assertEquals(1, s.requests)
        assertEquals(listOf("Bence", "Lili"), s.children)
        assertNull(QuietHold.summarize(HeldQueue()))
    }

    @Test fun encodeDecodeRoundTripsAndSurvivesDamage() {
        var q = HeldQueue(droppedSignals = 2)
        q = QuietHold.add(q, HeldItem(HeldKind.SIGNAL, SignalCategory.GROOMING, "Anna|Bori", 1_766_000_000_000L))
        q = QuietHold.add(q, HeldItem(HeldKind.REQUEST, null, "Lili", 1_766_000_100_000L))
        assertEquals(q, QuietHold.decode(QuietHold.encode(q)))
        val damaged = QuietHold.encode(q) + "\nNOPE|x|y|z\nSIGNAL|BULLYING|notanumber|Bence\nSIGNAL|FUTURE_CAT|5|Bence"
        val back = QuietHold.decode(damaged)
        assertEquals(3, back.items.size) // unknown category is kept as null, broken lines skipped
        assertNull(back.items.last().category)
        assertTrue(QuietHold.decode(null).isEmpty)
        assertTrue(QuietHold.decode("garbage").isEmpty)
    }

    @Test fun checkInsWaitOnlyInQuietHoursAndAreCounted() {
        assertTrue(QuietHold.holdsCheckIn(quiet, 23 * 60))
        assertFalse(QuietHold.holdsCheckIn(quiet, 7 * 60))
        assertFalse(QuietHold.holdsCheckIn(NotifyPrefs(), 23 * 60))
        assertFalse(QuietHold.holdsCheckIn(NotifyPrefs(quietHours = true, onlyHigh = true), 23 * 60))
        var q = HeldQueue()
        repeat(QuietHold.CAP + 2) { q = QuietHold.add(q, held("Bence", HeldKind.CHECKIN, at = it.toLong())) }
        assertEquals(q, QuietHold.decode(QuietHold.encode(q)))
        val s = QuietHold.summarize(q)!!
        assertEquals(QuietHold.CAP + 2, s.checkIns)
        assertEquals(0, s.signals)
        assertEquals(2, QuietHold.decode("v1|2|0").droppedSignals) // the header without the check-in count
    }

    @Test fun flushesWhenTheWindowEndsOrQuietHoursAreSwitchedOff() {
        val q = QuietHold.add(HeldQueue(), held("Bence"))
        assertFalse(QuietHold.shouldFlush(true, 23 * 60, q))
        assertFalse(QuietHold.shouldFlush(true, 6 * 60 + 59, q))
        assertTrue(QuietHold.shouldFlush(true, 7 * 60, q))
        assertTrue(QuietHold.shouldFlush(false, 23 * 60, q))
        assertFalse(QuietHold.shouldFlush(false, 12 * 60, HeldQueue()))
    }

    // --- Clock --------------------------------------------------------------------------------

    @Test fun nextQuietEndIsTheComingSevenOClock() {
        assertEquals(at(5, 7), QuietHold.nextQuietEnd(at(4, 23), budapest))
        assertEquals(at(5, 7), QuietHold.nextQuietEnd(at(5, 3), budapest))
        assertEquals(at(6, 7), QuietHold.nextQuietEnd(at(5, 7), budapest)) // strictly after
    }

    @Test fun nextAtIsDstSafe() {
        // Europe/Budapest leaves summer time on 25 October 2026 (03:00 -> 02:00).
        val before = at(24, 21, month = Calendar.OCTOBER)
        val next = DigestClock.nextAt(7 * 60, before, budapest)
        assertEquals(at(25, 7, month = Calendar.OCTOBER), next)
        val c = Calendar.getInstance(budapest).apply { timeInMillis = next }
        assertEquals(7, c.get(Calendar.HOUR_OF_DAY))
    }

    // --- Evening digest -----------------------------------------------------------------------

    @Test fun eveningDigestIsDueOnceAfterEight() {
        assertFalse(EveningDigest.due(at(4, 19, 59), 0L, budapest))
        assertTrue(EveningDigest.due(at(4, 20), 0L, budapest))
        assertFalse(EveningDigest.due(at(4, 21), at(4, 20, 1), budapest))
        assertTrue(EveningDigest.due(at(5, 20, 5), at(4, 20, 1), budapest))
        assertEquals(at(5, 20), EveningDigest.nextRun(at(4, 20), budapest))
        assertEquals(at(4, 20), EveningDigest.nextRun(at(4, 9), budapest))
    }

    @Test fun eveningLineLeavesUnknownUsageOutNeverZero() {
        val midnight = DaySummary.startOfDay(System.currentTimeMillis())
        val now = midnight + 12 * 3_600_000L
        val state = FamilyState(
            signals = listOf(
                SafetySignal(category = SignalCategory.BULLYING, severity = Severity.MEDIUM, atMillis = now - 1_000L),
                SafetySignal(category = SignalCategory.BULLYING, severity = Severity.LOW, atMillis = midnight - 60_000L)
            )
        )
        val day = DaySummary.of(state, 100, null, now)
        val fresh = EveningDigest.line("Bence", day, 100, now - 5_000L, now)
        assertEquals(100, fresh.usedMinutes)
        assertEquals(1, fresh.signals) // yesterday's signal is not today's
        assertEquals(0, fresh.requests)
        assertFalse(fresh.nothingHappened)

        assertNull(EveningDigest.line("Bence", day, 100, midnight - 1L, now).usedMinutes) // saved yesterday
        assertNull(EveningDigest.line("Bence", day, null, now, now).usedMinutes)
        assertNull(EveningDigest.line("Bence", day, 0, 0L, now).usedMinutes) // never saved: unknown, not 0
        assertEquals(0, EveningDigest.usedIfFresh(0, now - 1_000L, now)) // a real zero today stays zero
    }
}

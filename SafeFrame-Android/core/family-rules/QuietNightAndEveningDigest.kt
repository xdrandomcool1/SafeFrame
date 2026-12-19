package com.childsafety.engine.family

import java.util.Calendar
import java.util.TimeZone

/**
 * 3.7.6: quiet hours with a morning summary, and the evening digest. Pure rules only; the app
 * stores the queue, schedules the two moments and writes the notification text.
 *
 * Quiet hours ([NotifyPrefs.QUIET], 22:00–07:00) used to post every non-urgent signal as a silent
 * notification. Now such a signal is *held*: it still lands in the list right away, but instead of a
 * notification only a privacy-light record is kept (kind, category, the child's name, the time: no
 * content), and at 07:00 one summary notification says what came in overnight.
 *
 * Never held, whatever the settings: SOS, a HIGH severity signal, the two protection-off signals
 * ([NEVER_HELD]) and time / pause requests (they stay urgent: the child is waiting for the answer).
 * A check-in ("Megérkeztem") waits like a non-urgent signal ([QuietHold.holdsCheckIn]). "Csak magas kockázat" is not a hold either: those signals are not
 * notified at all, as before, so they are not summarised in the morning.
 */
enum class HeldKind { SIGNAL, REQUEST, CHECKIN }

/** One held-back notification. Deliberately without text: what, whose, when. */
data class HeldItem(
    val kind: HeldKind,
    val category: SignalCategory?,
    val child: String,
    val atMillis: Long
)

/** The persisted queue, capped at [QuietHold.CAP]; what fell off the front is still counted. */
data class HeldQueue(
    val items: List<HeldItem> = emptyList(),
    val droppedSignals: Int = 0,
    val droppedRequests: Int = 0,
    val droppedCheckIns: Int = 0
) {
    val isEmpty: Boolean
        get() = items.isEmpty() && droppedSignals == 0 && droppedRequests == 0 && droppedCheckIns == 0
}

/** "Éjszaka: 3 jelzés, 1 kérés (Bence, Lili)" in numbers. */
data class NightSummary(val signals: Int, val requests: Int, val children: List<String>, val checkIns: Int = 0)

object QuietHold {
    const val CAP = 50

    /** Categories that are never held back, at any severity. */
    val NEVER_HELD: Set<SignalCategory> = setOf(
        SignalCategory.SOS,
        SignalCategory.PROTECTION_OFF,
        SignalCategory.SCREEN_PROTECTION_OFF
    )

    /**
     * Whether a signal arriving at [minuteOfDay] is held for the morning summary instead of being
     * notified now. Only ever true for a non-urgent signal inside the quiet window.
     */
    fun holdsSignal(prefs: NotifyPrefs, category: SignalCategory, severity: Severity, minuteOfDay: Int): Boolean {
        if (severity == Severity.HIGH) return false
        if (category in NEVER_HELD) return false
        if (prefs.onlyHigh) return false // not notified at all (existing rule), so nothing to summarise
        if (!prefs.quietHours) return false
        return NotifyPrefs.QUIET.contains(minuteOfDay)
    }

    /**
     * Whether a check-in arriving at [minuteOfDay] waits for the morning summary. It is in the list
     * at once either way. With "Csak magas kockázat" it is not notified at all, so not held either.
     */
    fun holdsCheckIn(prefs: NotifyPrefs, minuteOfDay: Int): Boolean =
        prefs.quietHours && !prefs.onlyHigh && NotifyPrefs.QUIET.contains(minuteOfDay)

    /** Appends [item], keeping the newest [CAP] entries and counting what fell off. */
    fun add(queue: HeldQueue, item: HeldItem): HeldQueue {
        val all = queue.items + item
        if (all.size <= CAP) return queue.copy(items = all)
        val drop = all.subList(0, all.size - CAP)
        return HeldQueue(
            items = all.subList(all.size - CAP, all.size).toList(),
            droppedSignals = queue.droppedSignals + drop.count { it.kind == HeldKind.SIGNAL },
            droppedRequests = queue.droppedRequests + drop.count { it.kind == HeldKind.REQUEST },
            droppedCheckIns = queue.droppedCheckIns + drop.count { it.kind == HeldKind.CHECKIN }
        )
    }

    /** Null when nothing was held. Children in the order they first appear, blank names left out. */
    fun summarize(queue: HeldQueue): NightSummary? {
        if (queue.isEmpty) return null
        val names = LinkedHashSet<String>()
        for (i in queue.items) if (i.child.isNotBlank()) names += i.child.trim()
        return NightSummary(
            signals = queue.items.count { it.kind == HeldKind.SIGNAL } + queue.droppedSignals,
            requests = queue.items.count { it.kind == HeldKind.REQUEST } + queue.droppedRequests,
            children = names.toList(),
            checkIns = queue.items.count { it.kind == HeldKind.CHECKIN } + queue.droppedCheckIns
        )
    }

    /**
     * Whether the queue should be summarised now: something is held and quiet hours no longer hold
     * it (the window ended, or the parent switched quiet hours off).
     */
    fun shouldFlush(quietHours: Boolean, minuteOfDay: Int, queue: HeldQueue): Boolean =
        !queue.isEmpty && !(quietHours && NotifyPrefs.QUIET.contains(minuteOfDay))

    /** The next end of the quiet window (07:00 local) strictly after [now]. */
    fun nextQuietEnd(now: Long, zone: TimeZone = TimeZone.getDefault()): Long =
        DigestClock.nextAt(NotifyPrefs.QUIET.endMinute, now, zone)

    // --- Storage format: one line per item, "kind|category|atMillis|child" (child last, may hold '|').

    fun encode(queue: HeldQueue): String = buildString {
        append("v1|").append(queue.droppedSignals).append('|').append(queue.droppedRequests)
            .append('|').append(queue.droppedCheckIns)
        for (i in queue.items) {
            append('\n').append(i.kind.name).append('|').append(i.category?.name ?: "-")
                .append('|').append(i.atMillis).append('|').append(i.child.replace('\n', ' '))
        }
    }

    /** Unknown or damaged lines are skipped; an unreadable header yields an empty queue. */
    fun decode(text: String?): HeldQueue {
        if (text.isNullOrBlank()) return HeldQueue()
        val lines = text.split('\n')
        val head = lines.first().split('|')
        if (head.size !in 3..4 || head[0] != "v1") return HeldQueue()
        val items = ArrayList<HeldItem>()
        for (line in lines.drop(1)) {
            val p = line.split('|', limit = 4)
            if (p.size != 4) continue
            val kind = runCatching { HeldKind.valueOf(p[0]) }.getOrNull() ?: continue
            val category = if (p[1] == "-") null else runCatching { SignalCategory.valueOf(p[1]) }.getOrNull()
            val at = p[2].toLongOrNull() ?: continue
            items += HeldItem(kind, category, p[3], at)
        }
        return HeldQueue(
            items = items.takeLast(CAP),
            droppedSignals = head[1].toIntOrNull()?.coerceAtLeast(0) ?: 0,
            droppedRequests = head[2].toIntOrNull()?.coerceAtLeast(0) ?: 0,
            droppedCheckIns = head.getOrNull(3)?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        )
    }
}

/** One child's line of the evening digest: "Bence ma: 1 ó 40 p, 2 jelzés, 1 kérés". */
data class EveningDigestLine(
    val child: String,
    /** Null when today's usage is not known on this phone (never shown as 0). */
    val usedMinutes: Int?,
    val signals: Int,
    val requests: Int
) {
    val nothingHappened: Boolean get() = signals == 0 && requests == 0
}

object EveningDigest {
    /** 20:00 local. */
    const val MINUTE_OF_DAY = 20 * 60

    /**
     * [usedMinutes] is what this phone last heard; it counts only when it was saved today
     * ([savedAt] after local midnight). Otherwise the time is left out of the line.
     */
    fun line(child: String, day: DaySummary, usedMinutes: Int?, savedAt: Long?, now: Long): EveningDigestLine =
        EveningDigestLine(
            child = child,
            usedMinutes = usedIfFresh(usedMinutes, savedAt, now),
            signals = day.signals,
            requests = day.requests
        )

    fun usedIfFresh(usedMinutes: Int?, savedAt: Long?, now: Long): Int? {
        if (usedMinutes == null || savedAt == null || savedAt <= 0L) return null
        if (savedAt < DaySummary.startOfDay(now) || savedAt > now + 60_000L) return null
        return usedMinutes.coerceAtLeast(0)
    }

    /** Whether the evening digest is due at [now]: after 20:00 and not yet posted today. */
    fun due(now: Long, lastPostedAt: Long, zone: TimeZone = TimeZone.getDefault()): Boolean {
        val c = Calendar.getInstance(zone).apply { timeInMillis = now }
        val minute = c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)
        if (minute < MINUTE_OF_DAY) return false
        return lastPostedAt < DigestClock.startOfDay(now, zone)
    }

    fun nextRun(now: Long, zone: TimeZone = TimeZone.getDefault()): Long = DigestClock.nextAt(MINUTE_OF_DAY, now, zone)
}

object DigestClock {
    /** The next local [minuteOfDay] strictly after [now] (DST-safe: built from the calendar). */
    fun nextAt(minuteOfDay: Int, now: Long, zone: TimeZone = TimeZone.getDefault()): Long {
        val c = Calendar.getInstance(zone).apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, minuteOfDay / 60)
            set(Calendar.MINUTE, minuteOfDay % 60)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (c.timeInMillis <= now) c.add(Calendar.DAY_OF_MONTH, 1)
        return c.timeInMillis
    }

    fun startOfDay(now: Long, zone: TimeZone = TimeZone.getDefault()): Long = Calendar.getInstance(zone).apply {
        timeInMillis = now
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis
}

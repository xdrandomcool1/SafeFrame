package com.childsafety.engine.family

import java.text.BreakIterator

/**
 * 3.7.6 (iOS parent 1.7.2): the parent's short note on an answer ("Holnap több lesz").
 *
 * Travels as the optional `note` key of `time_answer` and `pause_answer` (docs/PAIRING_PROTOCOL.md
 * §9). Mirrored by SafeFrameParentKit `AnswerNote` (CheckInsAndAnswerNotes.swift); shared vectors
 * in docs/test-vectors/remote-control.json ("answerNote"). An older child app ignores the key.
 */
object AnswerNote {
    /** At most this many user-perceived characters (grapheme clusters). */
    const val MAX_CHARS = 80

    private val SPACES = Regex("\\s+")

    /**
     * Control characters and line breaks become spaces, runs of spaces one space, trimmed, then cut
     * to [MAX_CHARS] characters on a character boundary (never inside an emoji or an accent).
     * Blank → null, so an empty note is never sent or shown.
     */
    fun clean(raw: String?): String? {
        if (raw == null) return null
        val flat = buildString(raw.length) { raw.forEach { append(if (it.isISOControl()) ' ' else it) } }
        val collapsed = SPACES.replace(flat, " ").trim()
        if (collapsed.isEmpty()) return null
        return cut(collapsed, MAX_CHARS).trimEnd().ifEmpty { null }
    }

    /** User-perceived characters in [s], counted the way [cut] counts them. */
    fun length(s: String): Int {
        val it = BreakIterator.getCharacterInstance()
        it.setText(s)
        var n = 0
        while (it.next() != BreakIterator.DONE) n++
        return n
    }

    /** The first [max] characters of [s], cut between grapheme clusters. */
    fun cut(s: String, max: Int): String {
        if (max <= 0) return ""
        val it = BreakIterator.getCharacterInstance()
        it.setText(s)
        var count = 0
        var end = 0
        while (true) {
            val next = it.next()
            if (next == BreakIterator.DONE) break
            count++
            if (count > max) break
            end = next
        }
        return s.substring(0, end)
    }
}

/** 3.7.6: what the child tells the parent with one tap on the check-in widget. */
enum class CheckInKind { ARRIVED, DEPARTED }

/**
 * 3.7.6: one check-in ("Megérkeztem" / "Elindultam"). Wire type `checkin`, child → parent:
 * `{"id", "kind", "atMillis", "place"?}`. [place] is a known place's name; the child's phone does
 * not know the parent's saved places (they never leave the parent's phone), so a child sends none
 * and the parent fills it from the places it already sees the child inside ([CheckIns.resolvePlace]).
 * Kind and time only: no position, no free text.
 */
data class CheckIn(
    val id: Long,
    val kind: CheckInKind,
    val atMillis: Long,
    val place: String? = null
)

/** 3.7.6: pure rules for check-ins, shared by both roles (mirrored in SafeFrameParentKit `CheckIns`). */
object CheckIns {
    /** The parent keeps this many, newest first; the child keeps its own sent ones the same way. */
    const val MAX_KEPT = 20
    /** The child sends at most one check-in per minute (the widget's "Elküldve" moment lasts as long). */
    const val MIN_INTERVAL_MS = 60_000L
    const val MAX_PLACE_CHARS = 40
    /** A check-in stamped further ahead than this (a wrong clock) is stored at the receive time. */
    const val FUTURE_TOLERANCE_MS = 5 * 60_000L

    /**
     * Child phone: may a new check-in go out now? [lastSentAt] is the newest one this phone sent
     * (null / 0 = none). A clock that went back (now before the last one) never blocks for good.
     */
    fun canSend(lastSentAt: Long?, now: Long): Boolean =
        lastSentAt == null || lastSentAt <= 0L || now < lastSentAt || now - lastSentAt >= MIN_INTERVAL_MS

    /** How long until [canSend] turns true; 0 when it already is. */
    fun waitMs(lastSentAt: Long?, now: Long): Long =
        if (canSend(lastSentAt, now)) 0L else MIN_INTERVAL_MS - (now - lastSentAt!!)

    /** A new id, unique among [existing] (milliseconds, bumped on a collision). */
    fun newId(existing: List<CheckIn>, now: Long): Long {
        var id = now.coerceAtLeast(1L)
        val taken = existing.mapTo(HashSet(existing.size)) { it.id }
        while (id in taken) id++
        return id
    }

    /**
     * Parent phone: a decoded body, or null when it cannot be used (no id, unknown kind — e.g. a
     * kind a newer child app added — or no time). The place is cleaned like a place name.
     */
    fun fromWire(id: Long, kind: String?, atMillis: Long, place: String?, now: Long): CheckIn? {
        if (id <= 0L || atMillis <= 0L) return null
        val k = CheckInKind.entries.firstOrNull { it.name == kind } ?: return null
        val at = if (atMillis > now + FUTURE_TOLERANCE_MS) now else atMillis
        return CheckIn(id, k, at, cleanPlace(place))
    }

    /** Trimmed, single spaces, no control characters, at most [MAX_PLACE_CHARS]; blank → null. */
    fun cleanPlace(raw: String?): String? {
        if (raw == null) return null
        val flat = buildString(raw.length) { raw.forEach { append(if (it.isISOControl()) ' ' else it) } }
        return AnswerNote.cut(Regex("\\s+").replace(flat, " ").trim(), MAX_PLACE_CHARS).trimEnd().ifEmpty { null }
    }

    /**
     * Adds [c] newest first and keeps [MAX_KEPT]. Null when a check-in with the same id is already
     * there: a retried or twice-delivered envelope never notifies twice.
     */
    fun record(existing: List<CheckIn>, c: CheckIn): List<CheckIn>? {
        if (existing.any { it.id == c.id }) return null
        return (existing + c).sortedByDescending { it.atMillis }.take(MAX_KEPT)
    }

    /**
     * Parent phone: the place to show. The child's own name wins; otherwise the first saved place
     * the parent currently sees the child inside (for "Elindultam" that is the place being left,
     * as long as no newer position moved the child out yet). Null when neither is known.
     */
    fun resolvePlace(c: CheckIn, places: List<Place>, insidePlaces: Set<String>): String? =
        c.place ?: places.firstOrNull { it.id in insidePlaces }?.name

    /** Check-ins of the last [windowMs], newest first (the widgets' "recent" list). */
    fun recent(all: List<CheckIn>, now: Long, windowMs: Long): List<CheckIn> =
        all.filter { now - it.atMillis in 0..windowMs }.sortedByDescending { it.atMillis }
}

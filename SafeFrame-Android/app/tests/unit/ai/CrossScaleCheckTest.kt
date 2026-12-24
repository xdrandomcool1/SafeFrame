package com.childsafety.engine.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 4.3.5: a small square's hit needs the big square; whatever is uncertain keeps the mask. */
class CrossScaleCheckTest {

    /** The picture never moves, unless [moved]. */
    private class Changes(var moved: Boolean = false) : TileChangeSource {
        override fun changedSince(lane: Int, l: Float, t: Float, r: Float, b: Float) = moved
        override fun markAnalysed(lane: Int) = Unit
        override fun invalidateLanes() = Unit
    }

    private val c = CrossScaleCheck()
    private val changes = Changes()
    private var now = 10_000L

    /** Big square 0 looks at the top 45 % of the screen and finds [boxes] (score, l, t, r, b). */
    private fun look(slot: Long, plates: FloatArray? = null, vararg boxes: FloatArray) {
        c.begin(0, slot, 0f, 0f, 1f, 0.45f, plates)
        for (b in boxes) c.add(0, OTHER, b[0], b[1], b[2], b[3], b[4])
    }

    private fun lookEverywhere(slot: Long) {
        look(slot)
        c.begin(1, slot, 0f, 0.27f, 1f, 0.73f, null)
        c.begin(2, slot, 0f, 0.55f, 1f, 1f, null)
    }

    private fun ask(slot: Long = 1, plates: FloatArray? = null, l: Float = 0.2f, t: Float = 0.1f, r: Float = 0.5f, b: Float = 0.25f) =
        c.verdict(PART, l, t, r, b, slot, now, changes, plates)

    @Test
    fun nothingSeenByTheBigSquareRefutesTheHit() {
        lookEverywhere(1)
        assertEquals(CrossScaleCheck.REFUTED, ask())
    }

    @Test
    fun anyClassAtALowScoreSupportsIt() {
        lookEverywhere(1)
        look(1, null, floatArrayOf(0.25f, 0.22f, 0.1f, 0.5f, 0.26f))
        assertEquals(CrossScaleCheck.SUPPORTED, ask())
    }

    @Test
    fun aScoreUnderTheSupportLimitDoesNot() {
        lookEverywhere(1)
        look(1, null, floatArrayOf(0.24f, 0.2f, 0.1f, 0.5f, 0.25f))
        assertEquals(CrossScaleCheck.REFUTED, ask())
    }

    @Test
    fun theSameBodyPartCountsAtAnEvenLowerScore() {
        lookEverywhere(1)
        c.add(0, OTHER, 0.10f, 0.2f, 0.1f, 0.5f, 0.25f)
        assertEquals(CrossScaleCheck.REFUTED, ask())
        c.add(0, PART, 0.09f, 0.2f, 0.1f, 0.5f, 0.25f)
        assertEquals(CrossScaleCheck.REFUTED, ask())
        c.add(0, PART, 0.10f, 0.2f, 0.1f, 0.5f, 0.25f)
        assertEquals(CrossScaleCheck.SUPPORTED, ask())
    }

    @Test
    fun aBigSquareWithTooManyBoxesRefutesNothing() {
        lookEverywhere(1)
        repeat(CrossScaleCheck.PER_SQUARE) { c.add(0, OTHER, 0.3f, 0.8f, 0.3f, 0.9f, 0.4f) }
        assertEquals(CrossScaleCheck.REFUTED, ask())
        c.add(0, OTHER, 0.3f, 0.8f, 0.3f, 0.9f, 0.4f)
        assertEquals(CrossScaleCheck.NO_VIEW, ask())
    }

    @Test
    fun aBodyCutOffByTheSmallSquareMatchesTheWholeOne() {
        lookEverywhere(1)
        // IoU is only 0.19, but the small box lies inside the big one.
        look(1, null, floatArrayOf(0.6f, 0.1f, 0.02f, 0.9f, 0.32f))
        assertEquals(CrossScaleCheck.SUPPORTED, ask())
    }

    @Test
    fun withoutAnyLookTheBigSquareIsAsked() {
        assertEquals(CrossScaleCheck.STALE, ask())
    }

    @Test
    fun aLookAtAnOlderPictureDoesNotRefute() {
        lookEverywhere(1)
        changes.moved = true
        assertEquals(CrossScaleCheck.STALE, ask(slot = 2))
        // The same slot is the same frame, whatever moved before it.
        assertEquals(CrossScaleCheck.REFUTED, ask(slot = 1))
    }

    @Test
    fun withoutAChangeSourceOnlyTheSameFrameRefutes() {
        lookEverywhere(1)
        assertEquals(CrossScaleCheck.STALE, c.verdict(PART, 0.2f, 0.1f, 0.5f, 0.25f, 2, now, null, null))
        assertEquals(CrossScaleCheck.REFUTED, c.verdict(PART, 0.2f, 0.1f, 0.5f, 0.25f, 1, now, null, null))
    }

    @Test
    fun ourOwnPlateNeverRefutes() {
        val plate = floatArrayOf(0.4f, 0.1f, 0.8f, 0.3f)
        // On the screen now, or when the big square looked.
        lookEverywhere(1)
        assertEquals(CrossScaleCheck.NO_VIEW, ask(plates = plate))
        look(1, plate)
        assertEquals(CrossScaleCheck.NO_VIEW, ask())
        // A plate elsewhere is no reason to doubt the look.
        look(1, floatArrayOf(0.6f, 0.3f, 0.9f, 0.4f))
        assertEquals(CrossScaleCheck.REFUTED, ask())
    }

    @Test
    fun aBoxNoBigSquareHoldsKeepsTheMask() {
        c.begin(0, 1, 0f, 0f, 1f, 0.2f, null)
        c.begin(1, 1, 0f, 0.2f, 1f, 0.4f, null)
        c.begin(2, 1, 0f, 0.6f, 1f, 1f, null)
        assertEquals(CrossScaleCheck.NO_VIEW, ask(t = 0.1f, b = 0.3f))
    }

    @Test
    fun aPlaceSeenAtBothScalesIsRememberedForAMoment() {
        lookEverywhere(1)
        c.remember(0.2f, 0.1f, 0.5f, 0.25f, now)
        now += CrossScaleCheck.REMEMBER_MS
        assertEquals(CrossScaleCheck.SUPPORTED, ask())
        now += 1
        assertEquals(CrossScaleCheck.REFUTED, ask())
    }

    @Test
    fun anotherSceneForgetsEverything() {
        lookEverywhere(1)
        c.remember(0.2f, 0.1f, 0.5f, 0.25f, now)
        c.clear()
        assertEquals(CrossScaleCheck.STALE, ask())
    }

    @Test
    fun explicitCoveredAndStrongHitsAreNeverChecked() {
        for (cls in intArrayOf(4, 6, 14, 0, 15, 16, 17)) assertFalse("class $cls", CrossScaleCheck.applies(cls, 0.5f))
        for (cls in intArrayOf(2, 3, 5, 13)) {
            assertTrue("class $cls", CrossScaleCheck.applies(cls, 0.79f))
            assertFalse("class $cls", CrossScaleCheck.applies(cls, CrossScaleCheck.STRONG_SCORE))
        }
    }

    @Test
    fun theBestSquareIsTheOneThatShowsMostOfTheBox() {
        val bounds = floatArrayOf(0f, 0f, 1f, 0.45f, 0f, 0.27f, 1f, 0.73f, 0f, 0.55f, 1f, 1f)
        assertEquals(0, c.bestSquare(0.2f, 0.1f, 0.5f, 0.3f, bounds))
        assertEquals(1, c.bestSquare(0.2f, 0.4f, 0.5f, 0.6f, bounds))
        assertEquals(2, c.bestSquare(0.2f, 0.8f, 0.5f, 0.9f, bounds))
    }

    private companion object {
        const val PART = 4
        const val OTHER = 7
    }
}

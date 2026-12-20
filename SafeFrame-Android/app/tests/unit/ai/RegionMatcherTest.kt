package com.childsafety.engine

import android.graphics.Rect
import com.childsafety.engine.overlay.RegionMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import kotlin.random.Random

class RegionMatcherTest {
    private data class Candidate(val bounds: Rect)

    private fun rect(random: Random): Rect {
        val left = random.nextInt(-100, 500)
        val top = random.nextInt(-100, 700)
        return Rect().apply {
            this.left = left
            this.top = top
            right = left + random.nextInt(-30, 250)
            bottom = top + random.nextInt(-30, 350)
        }
    }

    /** The pre-optimization predicate, kept independent from the production implementation. */
    private fun referenceMatches(a: Rect, b: Rect, maxDistancePx: Int): Boolean {
        if (RegionMatcher.iou(a, b) > RegionMatcher.IOU_THRESHOLD) return true
        if (maxDistancePx <= 0) return false
        val aw = (a.right - a.left).coerceAtLeast(0)
        val ah = (a.bottom - a.top).coerceAtLeast(0)
        val bw = (b.right - b.left).coerceAtLeast(0)
        val bh = (b.bottom - b.top).coerceAtLeast(0)
        if (aw > 0 && ah > 0 && bw > 0 && bh > 0) {
            if (maxOf(aw, bw) > minOf(aw, bw) * 2.0) return false
            if (maxOf(ah, bh) > minOf(ah, bh) * 2.0) return false
        }
        val minSpan = minOf(maxOf(aw, ah), maxOf(bw, bh))
        val limit = if (minSpan > 0) {
            minOf(maxDistancePx.toDouble(), minSpan * 0.65)
        } else {
            maxDistancePx.toDouble()
        }
        return RegionMatcher.centerDistance(a, b) < limit
    }

    @Test
    fun randomizedMatchesAreIdenticalToTheOriginalPredicate() {
        val random = Random(20261220)
        val distances = intArrayOf(0, 1, 20, 86, 300)
        repeat(2_000) { iteration ->
            val a = rect(random)
            val b = rect(random)
            val maxDistance = distances[iteration % distances.size]
            assertEquals(
                "match iteration=$iteration max=$maxDistance",
                referenceMatches(a, b, maxDistance),
                RegionMatcher.matches(a, b, maxDistance)
            )
        }
    }

    @Test
    fun bestMatchKeepsCandidateOrderAndReturnsTheSameDistance() {
        val random = Random(103)
        repeat(100) {
            val target = rect(random)
            val candidates = List(12) { Candidate(rect(random)) }
            val out = DoubleArray(1) { -1.0 }
            val actual = RegionMatcher.bestMatch(
                target = target,
                candidates = candidates,
                bounds = { it.bounds },
                maxDistancePx = 86,
                skip = { it === candidates[0] || it === candidates[5] },
                distanceOut = out
            )

            var expected: Candidate? = null
            var bestDistance = Double.MAX_VALUE
            for (candidate in candidates) {
                if (candidate === candidates[0] || candidate === candidates[5]) continue
                if (!referenceMatches(target, candidate.bounds, 86)) continue
                val distance = RegionMatcher.centerDistance(target, candidate.bounds)
                if (distance < bestDistance) {
                    bestDistance = distance
                    expected = candidate
                }
            }
            assertSame(expected, actual)
            if (expected != null) {
                assertEquals(RegionMatcher.centerDistance(target, expected.bounds), out[0], 0.0)
            } else {
                assertEquals(-1.0, out[0], 0.0)
            }
        }
    }

    @Test
    fun strictDistanceBoundaryAndNoMatchScratchArePreserved() {
        val a = Rect().apply { left = 0; top = 0; right = 0; bottom = 0 }
        val b = Rect().apply { left = 5; top = 0; right = 5; bottom = 0 }
        val candidates = listOf(Candidate(b))
        val out = DoubleArray(1) { 123.0 }

        assertNull(RegionMatcher.bestMatch(a, candidates, { it.bounds }, 5, distanceOut = out))
        assertEquals(123.0, out[0], 0.0)
        val match = RegionMatcher.bestMatch(a, candidates, { it.bounds }, 6, distanceOut = out)
        assertSame(candidates[0], match)
        assertEquals(5.0, out[0], 0.0)

        // An IoU hit needs no centre-distance radius, including a zero maximum distance.
        val solid = Rect().apply { left = 0; top = 0; right = 100; bottom = 100 }
        val solidCandidate = Candidate(solid)
        assertSame(
            solidCandidate,
            RegionMatcher.bestMatch(solid, listOf(solidCandidate), { it.bounds }, 0, distanceOut = out)
        )
        assertEquals(0.0, out[0], 0.0)
    }
}

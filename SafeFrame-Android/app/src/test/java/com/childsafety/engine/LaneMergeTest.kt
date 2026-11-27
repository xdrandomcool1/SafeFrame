package com.childsafety.engine

import com.childsafety.engine.ai.CandidateSet
import com.childsafety.engine.ai.LaneMerge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2.13.1: the tile merge of the parallel lanes (moved out of PreciseSpatialDetector.mergeLanes):
 * the cross-tile face dedupe, the portrait false-alarm rule that needs both tiles' faces, and the
 * replace-the-weakest cap.
 */
class LaneMergeTest {

    private fun set(maxCand: Int = 256, maxFaces: Int = 32) = CandidateSet(maxCand, maxFaces)

    private fun CandidateSet.face(l: Float, t: Float, r: Float, b: Float) {
        faceL[faceCount] = l; faceT[faceCount] = t; faceR[faceCount] = r; faceB[faceCount] = b
        faceCount++
    }

    private fun CandidateSet.cand(cls: Int, score: Float, l: Float, t: Float, r: Float, b: Float, skin: Float = 0.5f) {
        val i = candCount++
        this.cls[i] = cls; this.score[i] = score
        this.l[i] = l; this.t[i] = t; this.r[i] = r; this.b[i] = b
        this.skin[i] = skin; spread[i] = 0.1f + i; edge[i] = 0.2f + i; part[i] = cls * 10
    }

    @Test
    fun oneTileIsCopiedAsIs() {
        val a = set(); val b = set(); val out = set()
        a.cand(3, 0.70f, 0.1f, 0.1f, 0.3f, 0.3f, skin = 0.42f)
        a.cand(4, 0.40f, 0.5f, 0.5f, 0.6f, 0.6f)
        b.cand(2, 0.90f, 0.1f, 0.1f, 0.2f, 0.2f) // lane 1 is not part of a one-tile frame
        val n = LaneMerge.merge(arrayOf(a, b), 1, out)
        assertEquals(2, n)
        assertEquals(2, out.candCount)
        assertEquals(3, out.cls[0]); assertEquals(0.70f, out.score[0], 0f); assertEquals(0.42f, out.skin[0], 0f)
        assertEquals(30, out.part[0]); assertEquals(0.1f, out.spread[0], 0f); assertEquals(0.2f, out.edge[0], 0f)
        assertEquals(4, out.cls[1]); assertEquals(1.1f, out.spread[1], 1e-6f)
    }

    @Test
    fun theSameFaceInTheTileOverlapIsCollectedOnce() {
        val a = set(); val b = set(); val out = set()
        a.face(0.40f, 0.45f, 0.60f, 0.55f)
        b.face(0.41f, 0.45f, 0.61f, 0.55f) // the overlap shows it again
        b.face(0.10f, 0.80f, 0.20f, 0.90f) // a second face, lower down
        LaneMerge.merge(arrayOf(a, b), 2, out)
        assertEquals(2, out.faceCount)
        assertEquals(0.40f, out.faceL[0], 0f) // tile order: lane 0's copy wins
        assertEquals(0.10f, out.faceL[1], 0f)
    }

    @Test
    fun aWeakBoxOnAFaceFromTheOtherTileIsAPortraitFalseAlarm() {
        // The face sits in tile 0, the weak breast box in tile 1: 2.13.0 had to move this rule
        // out of the concurrent lane tasks exactly for this case.
        val a = set(); val b = set(); val out = set()
        a.face(0.40f, 0.40f, 0.60f, 0.60f)
        b.cand(3, 0.40f, 0.42f, 0.42f, 0.62f, 0.62f)
        assertEquals(0, LaneMerge.merge(arrayOf(a, b), 2, out))
    }

    @Test
    fun strongOrBareExplicitBoxesAreNeverPortraitFalseAlarms() {
        val a = set(); val b = set(); val out = set()
        a.face(0.40f, 0.40f, 0.60f, 0.60f)
        b.cand(3, 0.60f, 0.42f, 0.42f, 0.62f, 0.62f) // >= 0.55: kept
        b.cand(4, 0.31f, 0.42f, 0.42f, 0.62f, 0.62f) // bare genitalia: kept at any score
        b.cand(14, 0.31f, 0.42f, 0.42f, 0.62f, 0.62f)
        b.cand(6, 0.31f, 0.42f, 0.42f, 0.62f, 0.62f)
        assertEquals(4, LaneMerge.merge(arrayOf(a, b), 2, out))
    }

    @Test
    fun aWeakMaleChestInTheNeckBandIsDroppedButNotOtherClasses() {
        val faces = set()
        faces.face(0.40f, 0.10f, 0.60f, 0.30f) // face height 0.2: neck band down to 0.55
        // Under the face, no IoU with it.
        assertTrue(LaneMerge.isPortraitFalseAlarm(faces, 0.42f, 0.33f, 0.58f, 0.50f, 5, 0.45f))
        assertTrue(LaneMerge.isPortraitFalseAlarm(faces, 0.42f, 0.33f, 0.58f, 0.50f, 13, 0.49f))
        assertFalse(LaneMerge.isPortraitFalseAlarm(faces, 0.42f, 0.33f, 0.58f, 0.50f, 5, 0.50f))
        assertFalse(LaneMerge.isPortraitFalseAlarm(faces, 0.42f, 0.33f, 0.58f, 0.50f, 3, 0.40f))
        // Far below the band.
        assertFalse(LaneMerge.isPortraitFalseAlarm(faces, 0.42f, 0.70f, 0.58f, 0.90f, 5, 0.40f))
    }

    @Test
    fun aFullMergeKeepsTheStrongestCandidates() {
        val a = set(4, 4); val b = set(4, 4); val out = set(4, 4)
        a.cand(3, 0.40f, 0.0f, 0.0f, 0.1f, 0.1f)
        a.cand(3, 0.90f, 0.2f, 0.0f, 0.3f, 0.1f)
        a.cand(3, 0.50f, 0.4f, 0.0f, 0.5f, 0.1f)
        b.cand(3, 0.80f, 0.0f, 0.5f, 0.1f, 0.6f)
        b.cand(3, 0.30f, 0.2f, 0.5f, 0.3f, 0.6f) // weaker than everything kept: dropped
        b.cand(3, 0.70f, 0.4f, 0.5f, 0.5f, 0.6f) // replaces the 0.40
        assertEquals(4, LaneMerge.merge(arrayOf(a, b), 2, out))
        val scores = (0 until 4).map { out.score[it] }.sorted()
        assertEquals(listOf(0.50f, 0.70f, 0.80f, 0.90f), scores)
    }

    @Test
    fun theMergedSetIsReusedFrameAfterFrame() {
        val a = set(); val b = set(); val out = set()
        a.face(0.1f, 0.1f, 0.2f, 0.2f)
        a.cand(3, 0.9f, 0.5f, 0.5f, 0.6f, 0.6f)
        LaneMerge.merge(arrayOf(a, b), 2, out)
        a.clear(); b.clear()
        assertEquals(0, LaneMerge.merge(arrayOf(a, b), 2, out))
        assertEquals(0, out.faceCount)
        assertEquals(0, out.candCount)
    }

    @Test
    fun theFaceListStopsAtItsCapacity() {
        val a = set(8, 2); val b = set(8, 2); val out = set(8, 2)
        a.face(0.0f, 0.0f, 0.1f, 0.1f)
        a.face(0.3f, 0.0f, 0.4f, 0.1f)
        b.face(0.6f, 0.0f, 0.7f, 0.1f)
        LaneMerge.merge(arrayOf(a, b), 2, out)
        assertEquals(2, out.faceCount)
    }
}

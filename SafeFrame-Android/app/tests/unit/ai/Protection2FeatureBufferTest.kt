package com.childsafety.engine

import com.childsafety.engine.ai.MaskRules
import com.childsafety.engine.ai.Protection2DecisionLayer
import com.childsafety.engine.ai.Protection2FeatureBuffer
import com.childsafety.engine.ai.Protection2Recheck
import com.childsafety.engine.config.Protection2Tuning
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Protection 2.0: structured decision-feature buffer.
 *
 * Proves the preallocated buffer records every numeric feature correctly, never allocates on
 * record, respects capacity, and that the flag bits compose as expected.
 */
class Protection2FeatureBufferTest {

    @Test
    fun recordWritesAllFields() {
        val buf = Protection2FeatureBuffer(4)
        val slot = buf.record(
            cls = 3, score = 0.85f, area = 0.05f, skin = 0.92f, aspect = 1.5f,
            spread = 8f, edge = 0.1f, threshold = 0.45f, required = 0.45f,
            legacyDecision = MaskRules.MASK, finalDecision = MaskRules.P2_RECHECK_PENDING,
            flags = Protection2FeatureBuffer.FLAG_RECHECK
        )
        assertEquals(0, slot)
        assertEquals(1, buf.count)
        assertEquals(3, buf.cls[0])
        assertEquals(0.85f, buf.score[0], 0f)
        assertEquals(0.05f, buf.area[0], 0f)
        assertEquals(0.92f, buf.skin[0], 0f)
        assertEquals(1.5f, buf.aspect[0], 0f)
        assertEquals(8f, buf.spread[0], 0f)
        assertEquals(0.1f, buf.edge[0], 0f)
        assertEquals(0.45f, buf.threshold[0], 0f)
        assertEquals(0.45f, buf.required[0], 0f)
        assertEquals(0.85f - 0.45f, buf.margin[0], 1e-6f)
        assertEquals(MaskRules.MASK, buf.legacyDecision[0])
        assertEquals(MaskRules.P2_RECHECK_PENDING, buf.finalDecision[0])
        assertEquals(Protection2FeatureBuffer.FLAG_RECHECK, buf.flags[0])
    }

    @Test
    fun marginIsScoreMinusRequired() {
        val buf = Protection2FeatureBuffer(2)
        buf.record(3, 0.50f, 0.05f, 1f, 1f, -1f, -1f, 0.45f, 0.45f, 0, 0, 0)
        assertEquals(0.05f, buf.margin[0], 1e-6f)
        buf.record(3, 0.40f, 0.05f, 1f, 1f, -1f, -1f, 0.45f, 0.45f, 0, 0, 0)
        assertEquals(-0.05f, buf.margin[1], 1e-6f)
    }

    @Test
    fun capacityIsRespected() {
        val buf = Protection2FeatureBuffer(2)
        assertEquals(0, buf.record(3, 0.5f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0, 0, 0))
        assertEquals(1, buf.record(3, 0.5f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0, 0, 0))
        assertEquals(-1, buf.record(3, 0.5f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0, 0, 0)) // full
        assertEquals(2, buf.count)
    }

    @Test
    fun clearResetsCount() {
        val buf = Protection2FeatureBuffer(4)
        buf.record(3, 0.5f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0, 0, 0)
        buf.record(3, 0.5f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0, 0, 0)
        assertEquals(2, buf.count)
        buf.clear()
        assertEquals(0, buf.count)
        // Can record again after clear.
        assertEquals(0, buf.record(3, 0.5f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0, 0, 0))
    }

    @Test
    fun anyFlaggedDetectsFeatureUsage() {
        val buf = Protection2FeatureBuffer(4)
        assertFalse(buf.anyFlagged())
        buf.record(3, 0.5f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0, 0, 0) // no flags
        assertFalse(buf.anyFlagged())
        buf.record(3, 0.5f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0, 0, Protection2FeatureBuffer.FLAG_RECHECK)
        assertTrue(buf.anyFlagged())
    }

    @Test
    fun countFlaggedCountsCorrectly() {
        val buf = Protection2FeatureBuffer(8)
        buf.record(3, 0.5f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0, 0, Protection2FeatureBuffer.FLAG_RECHECK)
        buf.record(3, 0.5f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0, 0, 0)
        buf.record(3, 0.5f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0, 0,
            Protection2FeatureBuffer.FLAG_RECHECK or Protection2FeatureBuffer.FLAG_CONTEXT)
        buf.record(3, 0.5f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0, 0, Protection2FeatureBuffer.FLAG_CONTEXT)
        assertEquals(2, buf.countFlagged(Protection2FeatureBuffer.FLAG_RECHECK))
        assertEquals(2, buf.countFlagged(Protection2FeatureBuffer.FLAG_CONTEXT))
        assertEquals(0, buf.countFlagged(Protection2FeatureBuffer.FLAG_MULTIVIEW))
    }

    @Test
    fun flagBitsAreDistinct() {
        assertEquals(1, Protection2FeatureBuffer.FLAG_RECHECK)
        assertEquals(2, Protection2FeatureBuffer.FLAG_MULTIVIEW)
        assertEquals(4, Protection2FeatureBuffer.FLAG_CONTEXT)
        // They compose without collision.
        val all = Protection2FeatureBuffer.FLAG_RECHECK or
            Protection2FeatureBuffer.FLAG_MULTIVIEW or
            Protection2FeatureBuffer.FLAG_CONTEXT
        assertEquals(7, all)
    }

    @Test
    fun layerRecordsFeaturesWhenOn() {
        val layer = Protection2DecisionLayer()
        val buf = Protection2FeatureBuffer(4)
        buf.clear()
        layer.apply(
            Protection2Tuning.RECHECK_ONLY,
            MaskRules.MASK, 3, 0.46f, 0.05f, 1f, 1f, -1f, -1f,
            0.45f, 0.45f, Protection2Recheck.STATE_NONE, 0, buf, layer.reusableResult
        )
        assertEquals(1, buf.count)
        assertEquals(MaskRules.MASK, buf.legacyDecision[0])
        assertEquals(MaskRules.P2_RECHECK_PENDING, buf.finalDecision[0])
        assertEquals(Protection2FeatureBuffer.FLAG_RECHECK, buf.flags[0])
    }

    @Test
    fun layerRecordsNothingWhenOff() {
        val layer = Protection2DecisionLayer()
        val buf = Protection2FeatureBuffer(4)
        buf.clear()
        layer.apply(
            Protection2Tuning.DEFAULT,
            MaskRules.MASK, 3, 0.46f, 0.05f, 1f, 1f, -1f, -1f,
            0.45f, 0.45f, Protection2Recheck.STATE_NONE, 0, buf, layer.reusableResult
        )
        assertEquals(0, buf.count)
    }

    @Test
    fun layerWithNullBufferDoesNotCrash() {
        val layer = Protection2DecisionLayer()
        val r = layer.apply(
            Protection2Tuning.RECHECK_ONLY,
            MaskRules.MASK, 3, 0.46f, 0.05f, 1f, 1f, -1f, -1f,
            0.45f, 0.45f, Protection2Recheck.STATE_NONE, 0, null, layer.reusableResult
        )
        assertEquals(MaskRules.P2_RECHECK_PENDING, r.decision)
    }
}

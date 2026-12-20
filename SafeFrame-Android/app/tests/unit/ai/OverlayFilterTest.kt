package com.childsafety.engine

import android.graphics.Rect
import com.childsafety.engine.overlay.DebounceFilter
import com.childsafety.engine.policy.MaskAction
import com.childsafety.engine.policy.ResolvedMaskRegion
import com.childsafety.engine.policy.SafetyCategory
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayFilterTest {
    private fun region() = ResolvedMaskRegion(
        category = SafetyCategory.NUDITY,
        action = MaskAction.MASK_SOLID_SHIELD,
        screenBounds = Rect().apply { left = 10; top = 20; right = 110; bottom = 220 },
        confidence = 0.9f
    )

    @Test
    fun cleanEmptyFramesShareOneEmptyResult() {
        val filter = DebounceFilter()
        val first = filter.filter(emptyList(), currentTimeMs = 0L)
        val second = filter.filter(emptyList(), currentTimeMs = 1L)
        assertTrue(first.isEmpty())
        assertSame(first, second)
    }

    @Test
    fun expiredEntriesAlsoReturnTheSharedEmptyResult() {
        val filter = DebounceFilter(persistenceMs = 10L)
        val clean = filter.filter(emptyList(), currentTimeMs = 0L)
        assertTrue(filter.filter(listOf(region()), currentTimeMs = 0L).isNotEmpty())
        val expired = filter.filter(emptyList(), currentTimeMs = 11L)
        assertTrue(expired.isEmpty())
        assertSame(clean, expired)
    }
}

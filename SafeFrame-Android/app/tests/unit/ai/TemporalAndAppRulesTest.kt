package com.childsafety.engine

import com.childsafety.engine.ai.AppRules
import com.childsafety.engine.ai.DetectionTuning
import com.childsafety.engine.ai.TemporalConfirm
import com.childsafety.engine.config.RemoteConfig
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TemporalAndAppRulesTest {

    private val margin = TemporalConfirm.DEFAULT_MARGIN

    @Test
    fun weakDetectionWaitsForASecondFrame() {
        val t = TemporalConfirm()
        t.begin(0)
        // Breast exposed (3), threshold 0.32, score 0.40 < 0.32 + 0.15: weak.
        assertTrue(t.mustWait(3, 0.40f, 0.32f, margin, 0.1f, 0.1f, 0.3f, 0.3f))
        t.add(3, 0.1f, 0.1f, 0.3f, 0.3f)
        t.end()
        t.begin(200)
        // Same place, next frame: confirmed.
        assertFalse(t.mustWait(3, 0.41f, 0.32f, margin, 0.11f, 0.1f, 0.31f, 0.3f))
    }

    @Test
    fun strongAndExplicitDetectionsAreMaskedAtOnce() {
        val t = TemporalConfirm()
        t.begin(0)
        assertFalse(t.mustWait(3, 0.50f, 0.32f, margin, 0.1f, 0.1f, 0.3f, 0.3f))
        assertFalse(t.mustWait(4, 0.85f, 0.80f, margin, 0.1f, 0.1f, 0.3f, 0.3f))
    }

    @Test
    fun coveredAndExposedOfTheSamePartConfirmEachOther() {
        val t = TemporalConfirm()
        t.begin(0)
        t.add(16, 0.1f, 0.1f, 0.3f, 0.3f)
        t.end()
        t.begin(200)
        assertFalse(t.mustWait(3, 0.40f, 0.32f, margin, 0.1f, 0.1f, 0.3f, 0.3f))
        // Another body part in the same place does not.
        assertTrue(t.mustWait(2, 0.40f, 0.32f, margin, 0.1f, 0.1f, 0.3f, 0.3f))
    }

    @Test
    fun anotherPlaceOrALongGapDoesNotConfirm() {
        val t = TemporalConfirm()
        t.begin(0)
        t.add(3, 0.1f, 0.1f, 0.3f, 0.3f)
        t.end()
        t.begin(200)
        assertTrue(t.mustWait(3, 0.40f, 0.32f, margin, 0.6f, 0.6f, 0.8f, 0.8f))
        t.end()

        val u = TemporalConfirm()
        u.begin(0)
        u.add(3, 0.1f, 0.1f, 0.3f, 0.3f)
        u.end()
        u.begin(TemporalConfirm.MAX_GAP_MS + 1)
        assertTrue(u.mustWait(3, 0.40f, 0.32f, margin, 0.1f, 0.1f, 0.3f, 0.3f))
    }

    @Test
    fun slowestScanFrequencyStillConfirms() {
        // "Ritka": one frame every 2 s.
        val t = TemporalConfirm()
        t.begin(0)
        t.add(3, 0.1f, 0.1f, 0.3f, 0.3f)
        t.end()
        t.begin(2_000)
        assertFalse(t.mustWait(3, 0.40f, 0.32f, margin, 0.1f, 0.1f, 0.3f, 0.3f))
    }

    @Test
    fun marginZeroTurnsTheCheckOff() {
        val t = TemporalConfirm()
        t.begin(0)
        assertFalse(t.mustWait(3, 0.33f, 0.32f, 0f, 0.1f, 0.1f, 0.3f, 0.3f))
    }

    @Test
    fun failedFrameForgetsThePreviousOne() {
        val t = TemporalConfirm()
        t.begin(0)
        t.add(3, 0.1f, 0.1f, 0.3f, 0.3f)
        t.end()
        t.reset()
        t.begin(200)
        assertTrue(t.mustWait(3, 0.40f, 0.32f, margin, 0.1f, 0.1f, 0.3f, 0.3f))
    }

    @Test
    fun appRulesOnlyRaiseAndNeverTouchBareGenitalia() {
        val raw = FloatArray(AppRules.NUM_CLASSES).also { it[16] = 0.25f; it[17] = 0.9f; it[4] = 0.3f; it[3] = -0.2f }
        val clamped = AppRules.clamp(mapOf("com.zhiliaoapp.musically" to raw))
        val b = clamped.getValue("com.zhiliaoapp.musically")
        assertEquals(0.25f, b[16], 0f)
        assertEquals(DetectionTuning.MAX_APP_BOOST, b[17], 0f)
        assertEquals(0f, b[4], 0f)
        assertEquals(0f, b[3], 0f)
        // Threshold with boost, capped at 0.90.
        assertEquals(0.63f, AppRules.threshold(0.38f, 0.25f), 1e-6f)
        assertEquals(0.90f, AppRules.threshold(0.75f, 0.30f), 1e-6f)
        assertEquals(0.38f, AppRules.threshold(0.38f, 0f), 0f)
    }

    @Test
    fun remoteConfigReadsAppsAndMargin() {
        val t = RemoteConfig.parse(
            JSONObject("""{"confirmMargin":0.1,"apps":{"com.zhiliaoapp.musically":{"16":0.25,"4":0.3,"x":1,"99":0.2}}}""")
        )
        assertEquals(0.1f, t.confirmMargin, 0f)
        assertEquals(0.25f, t.boost("com.zhiliaoapp.musically", 16), 0f)
        assertEquals(0f, t.boost("com.zhiliaoapp.musically", 4), 0f)
        assertEquals(0f, t.boost("com.instagram.android", 16), 0f)
        // Hostile margin is clamped.
        assertEquals(DetectionTuning.MAX_CONFIRM_MARGIN, RemoteConfig.parse(JSONObject("""{"confirmMargin":5}""")).confirmMargin, 0f)
    }
}

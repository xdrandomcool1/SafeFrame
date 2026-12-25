package com.childsafety.engine

import com.childsafety.engine.ai.DetectionTuning
import com.childsafety.engine.config.RemoteConfig
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteConfigTest {

    @Test
    fun emptyConfigIsTheDefaults() {
        assertEquals(DetectionTuning.DEFAULT, RemoteConfig.parse(JSONObject("{}")))
    }

    @Test
    fun valuesInsideTheLimitsAreTaken() {
        val t = RemoteConfig.parse(
            JSONObject("""{"smallBoxBoost":0.1,"smallBoxArea":0.008,"tinyBoxArea":0.002,"tinyBoxMinScore":0.7,"minSkin":0.15,"minSkinTorso":0.25,"tiles":1}""")
        )
        assertEquals(DetectionTuning(0.1f, 0.008f, 0.002f, 0.7f, 0.15f, 0.25f, 1), t)
    }

    @Test
    fun aHostileConfigIsClamped() {
        val t = RemoteConfig.parse(
            JSONObject("""{"smallBoxBoost":1,"smallBoxArea":1,"tinyBoxArea":1,"tinyBoxMinScore":1,"minSkin":1,"minSkinTorso":1,"tiles":0}""")
        )
        assertEquals(0.30f, t.smallBoxBoost, 0f)
        assertEquals(0.02f, t.smallBoxArea, 0f)
        assertEquals(0.006f, t.tinyBoxArea, 0f)
        assertEquals(0.80f, t.tinyBoxMinScore, 0f)
        assertEquals(0.70f, t.minSkin, 0f)
        assertEquals(0.70f, t.minSkinTorso, 0f)
        assertEquals(2, t.tiles)
    }

    @Test
    fun nonNumbersKeepTheDefaults() {
        val t = RemoteConfig.parse(JSONObject("""{"minSkin":"off","tinyBoxMinScore":null,"tiles":"two","classThreshold":0.99}"""))
        assertEquals(DetectionTuning.DEFAULT, t)
    }

    @Test
    fun onlyHttpsRelayUrlsAreTalkedTo() {
        // 4.0.8: cleartext http config fetches are refused; the built-in defaults stay.
        assertTrue(RemoteConfig.isSecureBaseUrl("https://safeframe-api.csg.technology"))
        assertTrue(RemoteConfig.isSecureBaseUrl("  https://relay.example.com/"))
        assertFalse(RemoteConfig.isSecureBaseUrl("http://safeframe-api.csg.technology"))
        assertFalse(RemoteConfig.isSecureBaseUrl("http://192.168.1.10:8080"))
        assertFalse(RemoteConfig.isSecureBaseUrl(""))
        assertFalse(RemoteConfig.isSecureBaseUrl("ftp://relay.example.com"))
    }

    @Test
    fun hostileMaxAreaIsClampedToTheQuarterScreenFloor() {
        // 4.0.8: maxArea may not go below 0.25 (was 0.10 — large detections unmaskable).
        val t = RemoteConfig.parse(JSONObject("""{"maxArea":0.05}"""))
        assertEquals(0.25f, t.maxArea, 0f)
    }

    @Test
    fun scaleCheckAndSkinFirstAreOnUnlessSwitchedOff() {
        val d = RemoteConfig.parse(JSONObject("{}"))
        assertTrue(d.scaleCheckOn && d.skinFirstOn)
        val off = RemoteConfig.parse(JSONObject("""{"scaleCheck":0,"skinFirst":0}"""))
        assertFalse(off.scaleCheckOn || off.skinFirstOn)
        // Anything else is not a switch position: the default stays.
        val odd = RemoteConfig.parse(JSONObject("""{"scaleCheck":7,"skinFirst":"no"}"""))
        assertTrue(odd.scaleCheckOn && odd.skinFirstOn)
    }
}

package com.childsafety.engine

import com.childsafety.engine.family.ChildApp
import com.childsafety.engine.sync.FamilyActions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 4.0.7: the child's app list must fit the relay's envelope. Before, a long list was refused
 * (413 too_large on 2026-12-20) and the parent's protection picker never got it.
 */
class AppListBudgetTest {

    private fun apps(n: Int, labelLen: Int) =
        (0 until n).map { ChildApp("com.example.vendor.application%03d".format(it), "Alkalmazás ".repeat(10).take(labelLen)) }

    private fun bytes(a: org.json.JSONArray) = a.toString().toByteArray(Charsets.UTF_8).size

    @Test
    fun aNormalListIsSentWhole() {
        val list = apps(120, 20)
        val a = FamilyActions.appListJson(list)
        assertEquals(120, a.length())
        assertEquals("Alkalmazás Alkalmazás".take(20), a.getJSONObject(0).getString("l"))
    }

    @Test
    fun fourHundredAppsWithLongNamesFitByShorterNames() {
        val list = apps(400, 60)
        val a = FamilyActions.appListJson(list)
        assertEquals(400, a.length())
        assertTrue(bytes(a) <= FamilyActions.MAX_APP_LIST_BYTES)
        assertTrue(a.getJSONObject(0).getString("l").length < 60)
    }

    @Test
    fun aTinyBudgetDropsAppsFromTheEndButNeverOverflows() {
        val list = apps(400, 60)
        val a = FamilyActions.appListJson(list, maxBytes = 4 * 1024)
        assertTrue(a.length() in 1 until 400)
        assertTrue(bytes(a) <= 4 * 1024)
        assertEquals(list[0].packageName, a.getJSONObject(0).getString("p"))
    }

    @Test
    fun theBudgetLeavesRoomForEncryptionUnderTheRelayCap() {
        // base64 (4/3) of the encrypted body plus ~300 bytes of envelope header < relay 1.19.1's 60 KiB.
        val envelope = (FamilyActions.MAX_APP_LIST_BYTES + 200) * 4 / 3 + 300
        assertTrue(envelope < 60 * 1024)
    }
}

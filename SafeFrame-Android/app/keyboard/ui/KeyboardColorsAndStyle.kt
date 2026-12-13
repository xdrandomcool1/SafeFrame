package com.childsafety.engine.keyboard.ui

import android.content.Context
import android.content.res.Configuration
import com.childsafety.engine.keyboard.KeyboardPrefs

/**
 * Light and dark keyboard colours (Gboard-like: flat keys on a tinted base, function keys a step
 * darker, the action key in the app's terracotta accent). Follows the system unless the prefs say otherwise.
 */
class KeyboardTheme(
    val background: Int,
    val key: Int,
    val keyPressed: Int,
    val function: Int,
    val functionPressed: Int,
    val action: Int,
    val actionPressed: Int,
    val onAction: Int,
    val label: Int,
    val hint: Int,
    val strip: Int,
    val stripText: Int,
    val stripStrong: Int,
    val divider: Int,
    val popup: Int,
    val popupSelected: Int,
    val onPopupSelected: Int,
    val trail: Int,
    val nudge: Int,
    val nudgeText: Int,
    val dark: Boolean
) {
    companion object {
        // 2.16: the site's palette. Light = sand paper keys with green ink; dark = the forest
        // night. The action key is the terracotta button (#A8543A, off-white label, 4.9:1).
        private const val TERRA = 0xFFA8543A.toInt()
        private const val TERRA_PRESSED = 0xFF8C432D.toInt()
        private const val ON_TERRA = 0xFFFFFAF3.toInt()
        private const val TERRA_TRAIL = 0xFFC96F4F.toInt()

        val LIGHT = KeyboardTheme(
            background = 0xFFEDE6D8.toInt(), key = 0xFFFBF8F1.toInt(), keyPressed = 0xFFE2D8C6.toInt(),
            function = 0xFFDBD0BC.toInt(), functionPressed = 0xFFCBBDA5.toInt(),
            action = TERRA, actionPressed = TERRA_PRESSED, onAction = ON_TERRA,
            label = 0xFF2E3A2F.toInt(), hint = 0xFF5C6A55.toInt(),
            strip = 0xFFEDE6D8.toInt(), stripText = 0xFF4A574A.toInt(), stripStrong = 0xFF1F2A22.toInt(), divider = 0xFFD3C8B5.toInt(),
            popup = 0xFFFBF8F1.toInt(), popupSelected = TERRA, onPopupSelected = ON_TERRA, trail = TERRA_TRAIL,
            nudge = 0xFFF8F6EE.toInt(), nudgeText = 0xFF2E3A2F.toInt(), dark = false
        )
        val DARK = KeyboardTheme(
            background = 0xFF0E1310.toInt(), key = 0xFF243028.toInt(), keyPressed = 0xFF34423A.toInt(),
            function = 0xFF18211B.toInt(), functionPressed = 0xFF2B372F.toInt(),
            action = TERRA, actionPressed = TERRA_PRESSED, onAction = ON_TERRA,
            label = 0xFFF1EDE3.toInt(), hint = 0xFF9C9B92.toInt(),
            strip = 0xFF0E1310.toInt(), stripText = 0xFFBDBAB0.toInt(), stripStrong = 0xFFF1EDE3.toInt(), divider = 0xFF2B372F.toInt(),
            popup = 0xFF2B372F.toInt(), popupSelected = TERRA, onPopupSelected = ON_TERRA, trail = TERRA_TRAIL,
            nudge = 0xFF18211B.toInt(), nudgeText = 0xFFF1EDE3.toInt(), dark = true
        )
        fun resolve(context: Context, prefs: KeyboardPrefs): KeyboardTheme = when (prefs.theme) {
            KeyboardPrefs.Theme.LIGHT -> LIGHT
            KeyboardPrefs.Theme.DARK -> DARK
            KeyboardPrefs.Theme.SYSTEM ->
                if ((context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES) DARK else LIGHT
        }
    }
}

package com.childsafety.engine.keyboard.ui

import android.content.Context
import android.content.res.Configuration
import com.childsafety.engine.keyboard.KeyboardPrefs

/**
 * Light and dark keyboard colours (Gboard-like: flat keys on a tinted base, function keys a step
 * darker, the action key in the app's coral accent). Follows the system unless the prefs say otherwise.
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
        private const val CORAL = 0xFFFF8A5C.toInt()
        private const val CORAL_DARK = 0xFFE5703F.toInt()
        private const val ON_CORAL = 0xFF2A1006.toInt()

        val LIGHT = KeyboardTheme(
            background = 0xFFE9ECF1.toInt(), key = 0xFFFFFFFF.toInt(), keyPressed = 0xFFD4D9E1.toInt(),
            function = 0xFFCBD1DA.toInt(), functionPressed = 0xFFB3BAC5.toInt(),
            action = CORAL, actionPressed = CORAL_DARK, onAction = ON_CORAL,
            label = 0xFF1C1F24.toInt(), hint = 0xFF6B7280.toInt(),
            strip = 0xFFE9ECF1.toInt(), stripText = 0xFF3C4250.toInt(), stripStrong = 0xFF111317.toInt(), divider = 0xFFC3C9D2.toInt(),
            popup = 0xFFFFFFFF.toInt(), popupSelected = CORAL, onPopupSelected = ON_CORAL, trail = CORAL,
            nudge = 0xFFFFF8F2.toInt(), nudgeText = 0xFF21140C.toInt(), dark = false
        )
        val DARK = KeyboardTheme(
            background = 0xFF14161B.toInt(), key = 0xFF33363E.toInt(), keyPressed = 0xFF4A4E58.toInt(),
            function = 0xFF24272E.toInt(), functionPressed = 0xFF3A3E47.toInt(),
            action = CORAL, actionPressed = CORAL_DARK, onAction = ON_CORAL,
            label = 0xFFEEF0F5.toInt(), hint = 0xFF9AA2B3.toInt(),
            strip = 0xFF14161B.toInt(), stripText = 0xFFC5CCE0.toInt(), stripStrong = 0xFFFFFFFF.toInt(), divider = 0xFF3A3E47.toInt(),
            popup = 0xFF3F434C.toInt(), popupSelected = CORAL, onPopupSelected = ON_CORAL, trail = CORAL,
            nudge = 0xFF0D1530.toInt(), nudgeText = 0xFFEEF0F5.toInt(), dark = true
        )

        fun resolve(context: Context, prefs: KeyboardPrefs): KeyboardTheme = when (prefs.theme) {
            KeyboardPrefs.Theme.LIGHT -> LIGHT
            KeyboardPrefs.Theme.DARK -> DARK
            KeyboardPrefs.Theme.SYSTEM ->
                if ((context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES) DARK else LIGHT
        }
    }
}

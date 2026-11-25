package com.childsafety.engine.ui

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView

/**
 * One vocabulary of short, quiet haptics used across the app (the counterpart of iOS
 * sensoryFeedback). View haptics follow the system "touch feedback" setting; the richer success
 * pattern goes through the vibrator and is skipped when touch feedback is off.
 */
class Haptics internal constructor(private val view: View) {

    /** A key, a step of a picker, a tab: the lightest tick. */
    fun tick() = perform(HapticFeedbackConstants.CLOCK_TICK)

    /** A button that does something (send, save, select). */
    fun tap() = perform(HapticFeedbackConstants.VIRTUAL_KEY)

    /** Something was accepted: PIN saved, request approved, toggle on. */
    fun confirm() = perform(if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY)

    /** Something was refused: wrong PIN, request declined, pairing failed. */
    fun reject() = perform(if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.LONG_PRESS)

    /** A milestone: phones paired, setup finished, time granted. Two soft rising clicks. */
    fun success() {
        if (!enabled() || !touchFeedbackOn(view.context)) return
        val vibrator = vibrator(view.context) ?: return confirm()
        val effect = if (Build.VERSION.SDK_INT >= 30 &&
            vibrator.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_CLICK, VibrationEffect.Composition.PRIMITIVE_QUICK_RISE)
        ) {
            VibrationEffect.startComposition()
                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.6f)
                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_QUICK_RISE, 0.8f, 60)
                .compose()
        } else {
            VibrationEffect.createPredefined(VibrationEffect.EFFECT_DOUBLE_CLICK)
        }
        runCatching { vibrator.vibrate(effect) }
    }

    private fun perform(constant: Int) {
        if (enabled()) view.performHapticFeedback(constant)
    }

    /** 2.7.0: the in-app switch (Beállítások → Rezgés), on top of the system setting. */
    private fun enabled(): Boolean = com.childsafety.engine.family.FamilyStore.state.value.haptics

    companion object {
        fun touchFeedbackOn(context: Context): Boolean = runCatching {
            android.provider.Settings.System.getInt(context.contentResolver, android.provider.Settings.System.HAPTIC_FEEDBACK_ENABLED, 1) != 0
        }.getOrDefault(true)

        fun vibrator(context: Context): Vibrator? = if (Build.VERSION.SDK_INT >= 31) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Vibrator::class.java)
        }?.takeIf { it.hasVibrator() }
    }
}

@Composable
fun rememberHaptics(): Haptics {
    val view = LocalView.current
    return remember(view) { Haptics(view) }
}

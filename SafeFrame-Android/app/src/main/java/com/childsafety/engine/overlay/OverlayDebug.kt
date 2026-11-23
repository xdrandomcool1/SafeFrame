package com.childsafety.engine.overlay

import android.content.Context

/**
 * Debug switch for the screen protection (Beállítások → Védelem, parent view on the child's
 * phone): each black plate shows the category and how sure the model was, e.g. "NUDITY 97%".
 * Stored on this phone only; the plate still covers the content in full.
 */
object OverlayDebug {
    private const val PREFS = "sf_overlay_debug"
    private const val KEY_CONFIDENCE = "show_confidence"

    @Volatile
    private var cached: Boolean? = null

    fun showConfidence(context: Context): Boolean =
        cached ?: context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_CONFIDENCE, false).also { cached = it }

    fun setShowConfidence(context: Context, on: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_CONFIDENCE, on).apply()
        cached = on
    }
}

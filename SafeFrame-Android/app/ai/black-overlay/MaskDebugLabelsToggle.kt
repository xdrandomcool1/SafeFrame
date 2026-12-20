package com.childsafety.engine.overlay

import android.content.Context
import java.util.WeakHashMap

/**
 * Debug switch for the screen protection (Beállítások → Védelem, parent view on the child's
 * phone): each black plate shows the category and how sure the model was, e.g. "NUDITY 97%".
 * Stored on this phone only; the plate still covers the content in full.
 *
 * The setting can be changed by a background sync as well as the main-thread settings UI. [lock]
 * makes cached value + revision + view snapshot atomic with MaskPlateView.setRegion(); after a
 * change, registered views get a main-thread refresh even if no new frame arrives. Registration is
 * weak and detached views unregister, so this adds no per-frame work or persistent view leak.
 */
object OverlayDebug {
    private const val PREFS = "sf_overlay_debug"
    private const val KEY_CONFIDENCE = "show_confidence"

    internal val lock = Any()
    private val registeredViews = WeakHashMap<MaskPlateView, Boolean>()

    @Volatile
    private var cached: Boolean? = null

    @Volatile
    private var revisionValue = 0L

    /** Changes whenever the effective debug setting changes, so identical plates can refresh it. */
    val revision: Long get() = revisionValue

    fun showConfidence(context: Context): Boolean {
        cached?.let { return it }
        return synchronized(lock) {
            cached ?: context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_CONFIDENCE, false).also { cached = it }
        }
    }

    fun setShowConfidence(context: Context, on: Boolean) {
        var changed = false
        var targets: List<MaskPlateView> = emptyList()
        synchronized(lock) {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_CONFIDENCE, on).apply()
            changed = cached != on
            cached = on
            if (changed) {
                revisionValue++
                targets = registeredViews.keys.toList()
            }
        }
        // Post outside the lock: a fast main looper must never wait on the settings writer.
        if (changed) {
            for (view in targets) {
                try {
                    view.post { view.refreshDebugLabel() }
                } catch (_: Throwable) {
                }
            }
        }
    }

    internal fun register(view: MaskPlateView) = synchronized(lock) {
        registeredViews[view] = true
    }

    internal fun unregister(view: MaskPlateView) = synchronized(lock) {
        registeredViews.remove(view)
    }
}

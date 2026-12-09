package com.childsafety.engine.capture

import android.graphics.Bitmap

/**
 * Bitmap pool to eliminate repetitive heap allocation and GC pauses during high FPS frame capture.
 */
class FrameBufferPool(
    width: Int,
    height: Int,
    private val maxPoolSize: Int = 3
) {
    private var width: Int = width
    private var height: Int = height
    private val pool = ArrayDeque<Bitmap>(maxPoolSize)

    @Synchronized
    fun acquire(): Bitmap {
        return if (pool.isNotEmpty()) {
            pool.removeFirst()
        } else {
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        }
    }

    /**
     * Updates target bitmap dimensions on `onCapturedContentResize`. Any queued bitmaps of the
     * previous size are recycled immediately; an in-flight bitmap on the analysis lane remains
     * valid until returned to [release], where the dimension check recycles it cleanly.
     */
    @Synchronized
    fun resize(newWidth: Int, newHeight: Int) {
        if (newWidth <= 0 || newHeight <= 0) return
        if (newWidth == width && newHeight == height) return
        width = newWidth
        height = newHeight
        for (bitmap in pool) {
            safeRecycle(bitmap)
        }
        pool.clear()
    }

    @Synchronized
    fun release(bitmap: Bitmap) {
        if (bitmap.width == width && bitmap.height == height && pool.size < maxPoolSize && !bitmap.isRecycled) {
            pool.addLast(bitmap)
        } else {
            safeRecycle(bitmap)
        }
    }

    @Synchronized
    fun clear() {
        for (bitmap in pool) {
            safeRecycle(bitmap)
        }
        pool.clear()
    }

    private fun safeRecycle(bitmap: Bitmap) {
        try {
            if (!bitmap.isRecycled) bitmap.recycle()
        } catch (_: Throwable) {
        }
    }
}

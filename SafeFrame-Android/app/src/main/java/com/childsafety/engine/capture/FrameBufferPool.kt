package com.childsafety.engine.capture

import android.graphics.Bitmap

/**
 * Bitmap pool to eliminate repetitive heap allocation and GC pauses during high FPS frame capture.
 */
class FrameBufferPool(
    private val width: Int,
    private val height: Int,
    private val maxPoolSize: Int = 3
) {
    private val pool = ArrayDeque<Bitmap>(maxPoolSize)

    @Synchronized
    fun acquire(): Bitmap {
        return if (pool.isNotEmpty()) {
            pool.removeFirst()
        } else {
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        }
    }

    @Synchronized
    fun release(bitmap: Bitmap) {
        if (bitmap.width == width && bitmap.height == height && pool.size < maxPoolSize && !bitmap.isRecycled) {
            pool.addLast(bitmap)
        } else {
            bitmap.recycle()
        }
    }

    @Synchronized
    fun clear() {
        for (bitmap in pool) {
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
        pool.clear()
    }
}

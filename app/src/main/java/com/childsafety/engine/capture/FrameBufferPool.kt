package com.childsafety.engine.capture

import android.graphics.Bitmap

/**
 * Bitmap pool to eliminate repetitive heap allocation and GC pauses during high FPS frame capture.
 * Thread-safe implementation with lifecycle-aware recycling.
 */
class FrameBufferPool(
    val width: Int,
    val height: Int,
    val maxPoolSize: Int = 3,
    private val bitmapFactory: ((Int, Int) -> Bitmap)? = null
) {
    private val pool = ArrayDeque<Bitmap>(maxPoolSize)

    @Volatile
    var isReleased: Boolean = false
        private set

    @Synchronized
    fun acquire(): Bitmap {
        if (!isReleased && pool.isNotEmpty()) {
            val bmp = pool.removeFirst()
            if (!bmp.isRecycled) {
                return bmp
            }
        }
        return createNewBitmap()
    }

    @Synchronized
    fun release(bitmap: Bitmap) {
        val matchesDim = (bitmap.width == width && bitmap.height == height) ||
                (bitmap.width == 0 && bitmap.height == 0)

        if (!isReleased && !bitmap.isRecycled && matchesDim && pool.size < maxPoolSize) {
            pool.addLast(bitmap)
        } else {
            if (!bitmap.isRecycled) {
                try {
                    bitmap.recycle()
                } catch (ignored: Exception) {
                    // Ignore exceptions on recycle
                }
            }
        }
    }

    @Synchronized
    fun clear() {
        isReleased = true
        for (bitmap in pool) {
            if (!bitmap.isRecycled) {
                try {
                    bitmap.recycle()
                } catch (ignored: Exception) {
                    // Ignore recycle exceptions during teardown
                }
            }
        }
        pool.clear()
    }

    @Synchronized
    fun size(): Int = pool.size

    private fun createNewBitmap(): Bitmap {
        return bitmapFactory?.invoke(width, height)
            ?: Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    }
}

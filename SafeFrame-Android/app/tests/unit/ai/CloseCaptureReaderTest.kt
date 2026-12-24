package com.childsafety.engine

import com.childsafety.engine.capture.closeBehindCaptureWork
import org.junit.Assert.assertEquals
import org.junit.Test

/** Stopping the capture must not close the ImageReader under a frame that is being copied. */
class CloseCaptureReaderTest {

    @Test
    fun readerClosesOnlyAfterTheWorkAlreadyOnTheCaptureThread() {
        val captureThread = ArrayDeque<Runnable>()
        val order = ArrayList<String>()
        captureThread.add(Runnable { order.add("copy the frame") })
        closeBehindCaptureWork({ captureThread.add(it) }) { order.add("close the reader") }
        assertEquals(emptyList<String>(), order)
        while (captureThread.isNotEmpty()) captureThread.removeFirst().run()
        assertEquals(listOf("copy the frame", "close the reader"), order)
    }

    @Test
    fun readerClosesAtOnceWhenTheCaptureThreadIsGone() {
        var closed = 0
        closeBehindCaptureWork({ false }) { closed++ }
        assertEquals(1, closed)
    }
}

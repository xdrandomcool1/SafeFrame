package com.childsafety.engine.capture

/**
 * Closes the ImageReader behind whatever the capture thread is doing. A callback still running
 * there may be copying an image's pixels, and reading a plane buffer after close() is undefined
 * (a native crash). [post] queues on that thread; when it cannot (the thread is gone, so nothing
 * is running there) the reader is closed at once.
 */
internal fun closeBehindCaptureWork(post: (Runnable) -> Boolean, close: () -> Unit) {
    val task = Runnable { runCatching { close() } }
    if (!post(task)) task.run()
}

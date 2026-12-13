package com.childsafety.engine.ui

/**
 * Debug builds only (`--ez sf_demo true`, MainActivity): sample family state for screenshots and
 * demos, shown as if the phones were paired. Never set in release builds.
 */
object DemoMode {
    @Volatile
    var active: Boolean = false
}

package com.childsafety.engine.keyboard.logic

/**
 * The keyboard's clipboard panel: the last [capacity] copied texts, **in memory only** (never
 * written to disk, gone when the keyboard process ends). The service only adds a clip while a field
 * that allows it is open (not a password field, not IME_FLAG_NO_PERSONALIZED_LEARNING) and the
 * system did not mark the clip sensitive.
 */
class ClipHistory(private val capacity: Int = 10, private val maxChars: Int = 2000) {
    private val items = ArrayDeque<String>()

    val all: List<String> get() = items.toList()
    val isEmpty: Boolean get() = items.isEmpty()

    fun add(text: CharSequence?) {
        val t = text?.toString()?.take(maxChars) ?: return
        if (t.isBlank()) return
        items.remove(t)
        items.addFirst(t)
        while (items.size > capacity) items.removeLast()
    }

    fun remove(text: String) { items.remove(text) }
    fun clear() = items.clear()
}

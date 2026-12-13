package com.childsafety.engine.keyboard.model

/**
 * The keyboard as data (2.15.0). Pure Kotlin, no Android imports: layouts, geometry, shift, text
 * rules, suggestions and glide decoding are unit-tested on the JVM (the Keyboard*Test classes).
 */
object KeyCode {
    const val SHIFT = -1
    const val SYMBOLS = -2
    const val SYMBOLS_2 = -3
    const val ENTER = -4
    const val DELETE = -5
    const val LETTERS = -6
    const val EMOJI = -7
    const val GLOBE = -8
    const val SETTINGS = -9
    const val TEXT = -10 // commits Key.text (".com", "Ft")
    const val SPACE = ' '.code
}

enum class KeyKind { CHAR, FUNCTION, SPACE, ACTION }

/** Our own vector glyphs (keyboard/ui/KeyIcons.kt); never emoji characters as key icons. */
enum class KeyIcon { SHIFT, SHIFT_ON, SHIFT_LOCKED, DELETE, ENTER, SEARCH, SEND, GO, NEXT, PREVIOUS, DONE, GLOBE, EMOJI, SPACE }

/**
 * One key. [code] is the character for CHAR keys (a lower-case letter on letter keys; the shifted
 * label is precomputed by the view) or a [KeyCode] constant. [popup] holds the long-press choices,
 * [hint] the small character shown in the corner (a top-row digit, a symbol). [width] is in key
 * units (a letter key is 1).
 */
class Key(
    val code: Int,
    val label: String,
    val text: String? = null,
    val popup: List<String> = emptyList(),
    val hint: String? = null,
    val width: Float = 1f,
    val kind: KeyKind = KeyKind.CHAR,
    val icon: KeyIcon? = null
) {
    val isLetter: Boolean get() = kind == KeyKind.CHAR && code > 0 && Character.isLetter(code)

    /** What a tap types: the key's text, else its character. */
    fun output(shifted: Boolean): String = text ?: when {
        code <= 0 -> ""
        shifted && isLetter -> String(Character.toChars(code)).uppercase()
        else -> String(Character.toChars(code))
    }

    override fun toString(): String = "Key($label)"
}

/** A row; [leftPad] / [rightPad] (key units) leave Gboard's half-key stagger, hit areas cover it. */
class KeyRow(val keys: List<Key>, val leftPad: Float = 0f, val rightPad: Float = 0f) {
    val units: Float get() = leftPad + rightPad + keys.sumOf { it.width.toDouble() }.toFloat()
}

enum class LayoutKind { LETTERS, SYMBOLS, SYMBOLS_2, NUMBER, PHONE }

class KeyboardLayout(val kind: LayoutKind, val rows: List<KeyRow>, val language: String) {
    val units: Float = rows.maxOf { it.units }
    val keys: List<Key> = rows.flatMap { it.keys }
}

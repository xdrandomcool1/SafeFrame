package com.childsafety.engine.keyboard.model

/** Which field the keyboard serves: changes the bottom row and the default page. */
enum class FieldKind { TEXT, EMAIL, URL, NUMBER, DECIMAL, SIGNED, PHONE, PASSWORD }

/** The options that change the layout (KeyboardPrefs). */
data class LayoutOptions(
    val language: String = "hu",
    val numberRow: Boolean = false,
    /** Gboard-like "dedicated accent keys": a row with every Hungarian accented letter. */
    val accentRow: Boolean = false,
    /** Ignored since 3.7.10: SafeFrame keyboard never offers a switch-keyboard globe button. */
    val globe: Boolean = false,
    val field: FieldKind = FieldKind.TEXT
)

/**
 * Gboard-proportioned layouts: 10 units wide, the home row staggered by half a key, shift and
 * delete 1.5 units, the bottom row ?123 1.5 / comma 1 / emoji-or-globe 1 / space 4 / period 1 /
 * enter 1.5. Hungarian QWERTZ (z next to t, y bottom-left); English QWERTY.
 */
object Layouts {

    /** Long-press choices. Hungarian letters first, then the rest of Latin-1/Latin Extended-A. */
    val ACCENTS: Map<Char, List<String>> = mapOf(
        'a' to listOf("á", "à", "â", "ä", "ã", "å", "æ"),
        'e' to listOf("é", "è", "ê", "ë", "ę", "ě"),
        'i' to listOf("í", "ì", "î", "ï"),
        'o' to listOf("ó", "ö", "ő", "ò", "ô", "õ", "ø", "œ"),
        'u' to listOf("ú", "ü", "ű", "ù", "û"),
        'c' to listOf("ç", "č", "ć"),
        's' to listOf("š", "ś", "ß"),
        'z' to listOf("ž", "ź", "ż"),
        'n' to listOf("ñ", "ń"),
        'y' to listOf("ý", "ÿ"),
        'r' to listOf("ř"),
        'l' to listOf("ł"),
        'd' to listOf("ď"),
        't' to listOf("ť")
    )

    /** Small corner symbols on the home and bottom letter rows (Gboard's long-press symbols). */
    private val SYMBOL_HINTS: Map<Char, String> = mapOf(
        'a' to "@", 's' to "#", 'd' to "€", 'f' to "_", 'g' to "&", 'h' to "-", 'j' to "+", 'k' to "(", 'l' to ")",
        'y' to "*", 'z' to "*", 'x' to "\"", 'c' to "'", 'v' to ":", 'b' to ";", 'n' to "!", 'm' to "?"
    )

    const val HU_ACCENT_ROW = "öüóőúéáűí"

    private fun letter(c: Char, digit: String? = null): Key {
        val hint = digit ?: SYMBOL_HINTS[c]
        val accents = ACCENTS[c].orEmpty()
        // The top row's digit comes first (Gboard: long-press a top-row key for its digit).
        val popup = buildList { if (hint != null) add(hint); addAll(accents) }
        return Key(c.code, c.toString(), popup = popup, hint = hint)
    }

    private fun charKey(s: String, popup: List<String> = emptyList(), width: Float = 1f): Key =
        Key(s.codePointAt(0), s, text = if (s.codePointCount(0, s.length) > 1) s else null, popup = popup, width = width)

    private fun fn(code: Int, label: String, width: Float, icon: KeyIcon? = null) = Key(code, label, width = width, kind = KeyKind.FUNCTION, icon = icon)

    fun shift() = fn(KeyCode.SHIFT, "shift", 1.5f, KeyIcon.SHIFT)
    fun delete() = fn(KeyCode.DELETE, "delete", 1.5f, KeyIcon.DELETE)
    fun enter(width: Float = 1.5f) = Key(KeyCode.ENTER, "enter", width = width, kind = KeyKind.ACTION, icon = KeyIcon.ENTER)
    fun space(width: Float) = Key(KeyCode.SPACE, " ", width = width, kind = KeyKind.SPACE, icon = KeyIcon.SPACE)

    private val PERIOD_POPUP = listOf(".", ",", "?", "!", "'", "\"", ";", ":", "-", "/", "@", "&", "(", ")", "#", "%")
    private val URL_POPUP = listOf(".hu", ".com", ".org", ".net", ".eu", "/", ":", "-", "_")

    fun build(kind: LayoutKind, o: LayoutOptions): KeyboardLayout = when (kind) {
        LayoutKind.LETTERS -> letters(o)
        LayoutKind.SYMBOLS -> symbols(o)
        LayoutKind.SYMBOLS_2 -> symbols2(o)
        LayoutKind.NUMBER -> number(o)
        LayoutKind.PHONE -> phone(o)
    }

    /** The page a field opens on. */
    fun initialKind(field: FieldKind): LayoutKind = when (field) {
        FieldKind.NUMBER, FieldKind.DECIMAL, FieldKind.SIGNED -> LayoutKind.NUMBER
        FieldKind.PHONE -> LayoutKind.PHONE
        else -> LayoutKind.LETTERS
    }

    fun letters(o: LayoutOptions): KeyboardLayout {
        val hu = o.language != "en"
        val top = if (hu) "qwertzuiop" else "qwertyuiop"
        val home = "asdfghjkl"
        val bottom = if (hu) "yxcvbnm" else "zxcvbnm"
        val rows = mutableListOf<KeyRow>()
        if (o.numberRow) rows += KeyRow("1234567890".map { charKey(it.toString()) })
        if (o.accentRow && hu) rows += KeyRow(HU_ACCENT_ROW.map { letterAccent(it) }, leftPad = 0.5f, rightPad = 0.5f)
        rows += KeyRow(top.mapIndexed { i, c -> letter(c, if (o.numberRow) null else ((i + 1) % 10).toString()) })
        rows += KeyRow(home.map { letter(it) }, leftPad = 0.5f, rightPad = 0.5f)
        rows += KeyRow(listOf(shift()) + bottom.map { letter(it) } + delete())
        rows += bottomRow(o, LayoutKind.LETTERS)
        return KeyboardLayout(LayoutKind.LETTERS, rows, o.language)
    }

    private fun letterAccent(c: Char) = Key(c.code, c.toString())

    private fun bottomRow(o: LayoutOptions, page: LayoutKind): KeyRow {
        val toggle = if (page == LayoutKind.LETTERS) fn(KeyCode.SYMBOLS, "?123", 1.5f) else fn(KeyCode.LETTERS, "ABC", 1.5f)
        val second = when {
            o.field == FieldKind.EMAIL -> charKey("@")
            o.field == FieldKind.URL -> charKey("/")
            else -> charKey(",", listOf(",", ";", ":", "…"))
        }
        // 3.7.10: never render a globe / next-keyboard switcher key (prevents switching back to Gboard).
        val third = fn(KeyCode.EMOJI, "emoji", 1f, KeyIcon.EMOJI)
        val period = if (o.field == FieldKind.URL || o.field == FieldKind.EMAIL) charKey(".", URL_POPUP) else charKey(".", PERIOD_POPUP)
        return KeyRow(listOf(toggle, second, third, space(4f), period, enter()))
    }

    fun symbols(o: LayoutOptions): KeyboardLayout {
        val cur = if (o.language == "en") "$" else "€"
        val rows = listOf(
            KeyRow("1234567890".map { charKey(it.toString(), fractions(it)) }),
            KeyRow(listOf("@", "#", cur, "_", "&", "-", "+", "(", ")", "/").map { charKey(it, symbolPopup(it)) }),
            KeyRow(listOf(fn(KeyCode.SYMBOLS_2, "=\\<", 1.5f)) + listOf("*", "\"", "'", ":", ";", "!", "?").map { charKey(it, symbolPopup(it)) } + delete()),
            bottomRow(o, LayoutKind.SYMBOLS)
        )
        return KeyboardLayout(LayoutKind.SYMBOLS, rows, o.language)
    }

    fun symbols2(o: LayoutOptions): KeyboardLayout {
        val rows = listOf(
            KeyRow(listOf("~", "`", "|", "•", "√", "π", "÷", "×", "§", "Δ").map { charKey(it) }),
            KeyRow(listOf("£", "¥", "$", "¢", "^", "°", "=", "{", "}", "\\").map { charKey(it) }),
            KeyRow(listOf(fn(KeyCode.SYMBOLS, "?123", 1.5f)) + listOf("%", "©", "®", "™", "✓", "[", "]").map { charKey(it) } + delete()),
            KeyRow(listOf(fn(KeyCode.LETTERS, "ABC", 1.5f), charKey("<", listOf("<", "‹", "«", "≤")), fn(KeyCode.EMOJI, "emoji", 1f, KeyIcon.EMOJI), space(4f), charKey(">", listOf(">", "›", "»", "≥")), enter()))
        )
        return KeyboardLayout(LayoutKind.SYMBOLS_2, rows, o.language)
    }

    /** Numeric fields: a phone-style pad (Gboard number pad). */
    fun number(o: LayoutOptions): KeyboardLayout {
        val minus = if (o.field == FieldKind.SIGNED || o.field == FieldKind.DECIMAL || o.field == FieldKind.NUMBER) charKey("-") else charKey("-")
        val rows = listOf(
            KeyRow(listOf(charKey("1", width = 2f), charKey("2", width = 2f), charKey("3", width = 2f), minus.withWidth(1.5f))),
            KeyRow(listOf(charKey("4", width = 2f), charKey("5", width = 2f), charKey("6", width = 2f), space(1.5f))),
            KeyRow(listOf(charKey("7", width = 2f), charKey("8", width = 2f), charKey("9", width = 2f), delete())),
            KeyRow(listOf(charKey(",", width = 2f), charKey("0", width = 2f), charKey(".", width = 2f), enter(1.5f)))
        )
        return KeyboardLayout(LayoutKind.NUMBER, rows, o.language)
    }

    fun phone(o: LayoutOptions): KeyboardLayout {
        val rows = listOf(
            KeyRow(listOf(charKey("1", width = 2f), charKey("2", width = 2f), charKey("3", width = 2f), charKey("*", width = 1.5f))),
            KeyRow(listOf(charKey("4", width = 2f), charKey("5", width = 2f), charKey("6", width = 2f), charKey("#", width = 1.5f))),
            KeyRow(listOf(charKey("7", width = 2f), charKey("8", width = 2f), charKey("9", width = 2f), delete())),
            KeyRow(listOf(charKey("+", listOf("+", "(", ")", "/", "N", ","), width = 2f), charKey("0", width = 2f), space(2f), enter(1.5f)))
        )
        return KeyboardLayout(LayoutKind.PHONE, rows, o.language)
    }

    private fun Key.withWidth(w: Float) = Key(code, label, text, popup, hint, w, kind, icon)

    private fun fractions(c: Char): List<String> = when (c) {
        '1' -> listOf("1", "¹", "½", "⅓", "¼")
        '2' -> listOf("2", "²", "⅔")
        '3' -> listOf("3", "³", "¾")
        '0' -> listOf("0", "ⁿ", "∅")
        else -> emptyList()
    }

    private fun symbolPopup(s: String): List<String> = when (s) {
        "€" -> listOf("€", "Ft", "$", "£", "¥", "¢")
        "$" -> listOf("$", "€", "Ft", "£", "¥", "¢")
        "-" -> listOf("-", "–", "—", "·")
        "&" -> listOf("&", "§")
        "(" -> listOf("(", "<", "{", "[")
        ")" -> listOf(")", ">", "}", "]")
        "\"" -> listOf("\"", "„", "”", "“", "«", "»")
        "'" -> listOf("'", "’", "‘", "‚", "‹", "›")
        "!" -> listOf("!", "¡")
        "?" -> listOf("?", "¿")
        "*" -> listOf("*", "†", "‡", "★")
        "%" -> listOf("%", "‰")
        else -> emptyList()
    }
}

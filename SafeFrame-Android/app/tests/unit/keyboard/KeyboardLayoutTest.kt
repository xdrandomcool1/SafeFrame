package com.childsafety.engine

import com.childsafety.engine.keyboard.logic.ClipHistory
import com.childsafety.engine.keyboard.logic.ShiftState
import com.childsafety.engine.keyboard.logic.TextRules
import com.childsafety.engine.keyboard.model.FieldKind
import com.childsafety.engine.keyboard.model.KeyCode
import com.childsafety.engine.keyboard.model.KeyGeometry
import com.childsafety.engine.keyboard.model.KeyKind
import com.childsafety.engine.keyboard.model.LayoutKind
import com.childsafety.engine.keyboard.model.LayoutOptions
import com.childsafety.engine.keyboard.model.Layouts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.15.0 keyboard: layouts, hit areas, shift, typing rules, clipboard history. */
class KeyboardLayoutTest {

    private fun row(o: LayoutOptions, r: Int) = Layouts.letters(o).rows[r].keys.joinToString("") { if (it.kind == KeyKind.CHAR) it.label else "|" }

    @Test
    fun hungarianQwertzWithGboardProportions() {
        val l = Layouts.letters(LayoutOptions())
        assertEquals("qwertzuiop", row(LayoutOptions(), 0))
        assertEquals("asdfghjkl", row(LayoutOptions(), 1))
        assertEquals("|yxcvbnm|", row(LayoutOptions(), 2))
        assertEquals(4, l.rows.size)
        // Every row is 10 units wide; the home row is staggered by half a key on each side.
        l.rows.forEach { assertEquals(10f, it.units, 0.001f) }
        assertEquals(0.5f, l.rows[1].leftPad, 0f)
        // Shift and delete are 1.5 keys; the bottom row ?123 1.5, comma, emoji, space 4, period, enter 1.5.
        assertEquals(1.5f, l.rows[2].keys.first().width, 0f)
        val bottom = l.rows[3].keys
        assertEquals(listOf(KeyCode.SYMBOLS, ','.code, KeyCode.EMOJI, KeyCode.SPACE, '.'.code, KeyCode.ENTER), bottom.map { it.code })
        assertEquals(4f, bottom[3].width, 0f)
        // English is QWERTY.
        assertEquals("qwertyuiop", row(LayoutOptions(language = "en"), 0))
    }

    @Test
    fun everyHungarianAccentIsOneLongPressAwayAndDigitsAreHinted() {
        val keys = Layouts.letters(LayoutOptions()).keys.associateBy { it.label }
        for (accent in "áéíóöőúüű") {
            val base = com.childsafety.engine.keyboard.suggest.Fold.char(accent).toString()
            assertTrue("$accent on $base", accent.toString() in keys.getValue(base).popup)
        }
        assertEquals("1", keys.getValue("q").hint)
        assertEquals("0", keys.getValue("p").hint)
        assertEquals("1", keys.getValue("q").popup.first())
        // Optional number row: digits get their own keys, the hints go.
        val withRow = Layouts.letters(LayoutOptions(numberRow = true))
        assertEquals("1234567890", withRow.rows[0].keys.joinToString("") { it.label })
        assertEquals(null, withRow.rows[1].keys[0].hint)
        // Dedicated accent keys (Gboard-like option): all nine in one row.
        val accents = Layouts.letters(LayoutOptions(accentRow = true)).rows[0].keys.joinToString("") { it.label }
        assertEquals(Layouts.HU_ACCENT_ROW, accents)
    }

    @Test
    fun fieldsPickTheirPagesAndBottomRows() {
        assertEquals(LayoutKind.NUMBER, Layouts.initialKind(FieldKind.NUMBER))
        assertEquals(LayoutKind.PHONE, Layouts.initialKind(FieldKind.PHONE))
        assertEquals(LayoutKind.LETTERS, Layouts.initialKind(FieldKind.EMAIL))
        assertEquals("@", Layouts.letters(LayoutOptions(field = FieldKind.EMAIL)).rows[3].keys[1].label)
        assertEquals("/", Layouts.letters(LayoutOptions(field = FieldKind.URL)).rows[3].keys[1].label)
        assertTrue(".hu" in Layouts.letters(LayoutOptions(field = FieldKind.URL)).rows[3].keys[4].popup)
        // 3.7.10: even if globe = true is passed, SafeFrame keyboard never shows an IME-switcher globe key.
        assertEquals(KeyCode.EMOJI, Layouts.letters(LayoutOptions(globe = true)).rows[3].keys[2].code)
        for (kind in LayoutKind.entries) {
            val layout = Layouts.build(kind, LayoutOptions(globe = true))
            assertFalse("No GLOBE key in $kind", layout.keys.any { it.code == KeyCode.GLOBE })
        }
        val sym = Layouts.symbols(LayoutOptions())
        assertEquals("1234567890", sym.rows[0].keys.joinToString("") { it.label })
        assertEquals(KeyCode.SYMBOLS_2, sym.rows[2].keys[0].code)
        assertEquals(KeyCode.SYMBOLS, Layouts.symbols2(LayoutOptions()).rows[2].keys[0].code)
        assertEquals("123-456789,0.", Layouts.number(LayoutOptions()).keys.filter { it.kind == KeyKind.CHAR }.joinToString("") { it.label })
    }

    @Test
    fun hitAreasHaveNoGapsAndClampToTheNearestKey() {
        val l = Layouts.letters(LayoutOptions())
        val g = KeyGeometry(l, 1000f, 400f, 6f, 9f)
        val names = l.keys.map { it.label }
        fun at(x: Float, y: Float) = names[g.keyAt(x, y)]
        assertEquals("q", at(1f, 50f))
        assertEquals("p", at(999f, 50f))
        // The stagger on the home row belongs to a and l (no dead area at the edges).
        assertEquals("a", at(2f, 150f))
        assertEquals("l", at(998f, 150f))
        // Between two keys (in the visual gap) a touch still lands on one of them.
        val wRight = g.hit[g.indexOfChar('w') * 4 + 2]
        assertTrue(at(wRight - 0.5f, 50f) == "w" && at(wRight + 0.5f, 50f) == "e")
        // Outside the keyboard: the nearest row and key.
        assertEquals("q", at(-20f, -30f))
        assertEquals(" ", at(500f, 900f))
        // The hit rectangles of a row tile it exactly.
        for (r in l.rows.indices) {
            val y = r * 100f + 50f
            var x = 0f
            while (x < 1000f) { assertTrue(g.keyAt(x, y) >= 0); x += 3.7f }
        }
    }

    @Test
    fun shiftOneShotCapsLockAndAutoCap() {
        val s = ShiftState()
        s.tap(1000); assertEquals(ShiftState.Mode.ONE_SHOT, s.mode)
        s.afterChar(); assertEquals(ShiftState.Mode.OFF, s.mode)
        s.tap(2000); s.tap(2200); assertEquals(ShiftState.Mode.LOCKED, s.mode)
        s.afterChar(); assertEquals(ShiftState.Mode.LOCKED, s.mode)
        s.applyAuto(false); assertEquals(ShiftState.Mode.LOCKED, s.mode)
        s.tap(5000); assertEquals(ShiftState.Mode.OFF, s.mode)
        s.applyAuto(true); assertEquals(ShiftState.Mode.ONE_SHOT, s.mode); assertTrue(s.automatic)
        s.applyAuto(false); assertEquals(ShiftState.Mode.OFF, s.mode)
        // A tap on an automatic capital turns it off; a quick second tap locks.
        s.applyAuto(true); s.tap(9000); assertEquals(ShiftState.Mode.OFF, s.mode)
        s.tap(9100); assertEquals(ShiftState.Mode.LOCKED, s.mode)
    }

    @Test
    fun typingRules() {
        assertTrue(TextRules.sentenceStart(""))
        assertTrue(TextRules.sentenceStart("Szia. "))
        assertTrue(TextRules.sentenceStart("Mi van? "))
        assertTrue(TextRules.sentenceStart("Kész.” "))
        assertTrue(TextRules.sentenceStart("sor\n"))
        assertFalse(TextRules.sentenceStart("szia "))
        assertFalse(TextRules.sentenceStart("szia"))
        assertTrue(TextRules.doubleSpacePeriod("szia ", lastSpaceAt = 1000, now = 1500))
        assertFalse(TextRules.doubleSpacePeriod("szia ", lastSpaceAt = 1000, now = 5000))
        assertFalse(TextRules.doubleSpacePeriod("szia. ", lastSpaceAt = 1000, now = 1200))
        assertEquals("hol", TextRules.currentWord("szia hol"))
        assertEquals("", TextRules.currentWord("szia "))
        assertEquals("nem-e", TextRules.currentWord("na nem-e"))
    }

    @Test
    fun wordDeleteAndGraphemes() {
        assertEquals(3, TextRules.charsForWords("szia hol", 1))
        assertEquals(4, TextRules.charsForWords("szia hol ", 1))
        assertEquals(8, TextRules.charsForWords("szia hol", 2))
        assertEquals(1, TextRules.charsForWords("szia!", 1))
        assertEquals(1, TextRules.lastGraphemeLength("abc"))
        assertEquals(2, TextRules.lastGraphemeLength("a😀"))
        assertEquals("👍🏽".length, TextRules.lastGraphemeLength("ok 👍🏽"))
        assertEquals("👨‍👩‍👧".length, TextRules.lastGraphemeLength("x👨‍👩‍👧"))
        assertEquals("Kérek", TextRules.matchCase("Kerek", "kérek"))
        assertEquals("KÉREK", TextRules.matchCase("KEREK", "kérek"))
        assertEquals("kérek", TextRules.matchCase("kerek", "kérek"))
    }

    @Test
    fun clipboardHistoryIsBoundedAndDeduplicated() {
        val h = ClipHistory(capacity = 3)
        h.add("egy"); h.add("kettő"); h.add("három"); h.add("egy"); h.add("négy")
        assertEquals(listOf("négy", "egy", "három"), h.all)
        h.add("   "); h.add(null)
        assertEquals(3, h.all.size)
        h.clear()
        assertTrue(h.isEmpty)
    }

    @Test
    fun defaultInputMethodMatchesOnlySafeFramePackage() {
        val pkg = "com.childsafety.engine"
        assertTrue(MainActivity.isDefaultInputMethod("$pkg/.keyboard.SafeFrameKeyboardService", pkg))
        assertTrue(MainActivity.isDefaultInputMethod("$pkg/$pkg.keyboard.SafeFrameKeyboardService", pkg))
        assertFalse(MainActivity.isDefaultInputMethod("com.google.android.inputmethod.latin/com.android.inputmethod.latin.LatinIME", pkg))
        assertFalse(MainActivity.isDefaultInputMethod("$pkg.other/.Ime", pkg))
        assertFalse(MainActivity.isDefaultInputMethod("", pkg))
        assertFalse(MainActivity.isDefaultInputMethod(null, pkg))
    }
}

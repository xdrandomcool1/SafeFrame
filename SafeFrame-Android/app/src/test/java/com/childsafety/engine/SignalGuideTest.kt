package com.childsafety.engine

import com.childsafety.engine.family.SignalCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 3.0.0: every signal category has a parent guide (what it means, two or three steps, one
 * sentence to start with) in Hungarian and English, and the guide never claims to know the
 * message or the picture (no placeholders: it is built from the category alone).
 */
class SignalGuideTest {

    private fun find(relative: String): File = generateSequence(File("").absoluteFile) { it.parentFile }.take(6)
        .flatMap { sequenceOf(File(it, relative), File(it, "app/$relative")) }
        .first { it.exists() }

    private class Res(val strings: Map<String, String>, val arrays: Map<String, List<String>>)

    private fun load(dir: String): Res {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(find("src/main/res/$dir/strings_v300.xml"))
        val strings = HashMap<String, String>()
        val arrays = HashMap<String, List<String>>()
        val s = doc.getElementsByTagName("string")
        for (i in 0 until s.length) (s.item(i) as Element).let { strings[it.getAttribute("name")] = it.textContent.trim() }
        val a = doc.getElementsByTagName("string-array")
        for (i in 0 until a.length) (a.item(i) as Element).let { e ->
            val items = e.getElementsByTagName("item")
            arrays[e.getAttribute("name")] = (0 until items.length).map { items.item(it).textContent.trim() }
        }
        return Res(strings, arrays)
    }

    /** category -> key prefix, read from SignalGuide.kt itself so code and resources cannot drift. */
    private fun mapping(): Map<String, String> {
        val src = find("src/main/java/com/childsafety/engine/ui/parent/SignalGuide.kt").readText()
        val re = Regex("""SignalCategory\.(\w+) -> SignalGuide\(R\.string\.guide_(\w+)_what, R\.array\.guide_(\w+)_steps, R\.string\.guide_(\w+)_ask\)""")
        return re.findAll(src).associate { m ->
            val (cat, a, b, c) = m.destructured
            assertTrue("$cat uses one prefix", a == b && b == c)
            cat to a
        }
    }

    @Test
    fun everyCategoryHasAGuideInBothLanguages() {
        val map = mapping()
        assertEquals(SignalCategory.entries.map { it.name }.toSet(), map.keys)
        for (dir in listOf("values", "values-en")) {
            val res = load(dir)
            for ((cat, p) in map) {
                assertTrue("$dir $cat what", res.strings["guide_${p}_what"].orEmpty().isNotBlank())
                assertTrue("$dir $cat ask", res.strings["guide_${p}_ask"].orEmpty().isNotBlank())
                val steps = res.arrays["guide_${p}_steps"].orEmpty()
                assertTrue("$dir $cat has 2-3 steps, got ${steps.size}", steps.size in 2..3)
                assertTrue("$dir $cat steps not blank", steps.all { it.isNotBlank() })
            }
        }
    }

    @Test
    fun theGuideNeverPretendsToKnowTheContent() {
        for (dir in listOf("values", "values-en")) {
            val res = load(dir)
            val all = res.strings.filterKeys { it.startsWith("guide_") }.values + res.arrays.values.flatten()
            all.forEach { assertFalse("$dir placeholder in: $it", it.contains('%')) }
        }
    }

    @Test
    fun bothLanguagesHaveTheSameKeys() {
        val hu = load("values")
        val en = load("values-en")
        assertEquals(hu.strings.keys, en.strings.keys)
        assertEquals(hu.arrays.keys, en.arrays.keys)
        hu.arrays.forEach { (k, v) -> assertEquals(k, v.size, en.arrays.getValue(k).size) }
    }
}

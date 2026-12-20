package com.childsafety.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 4.0 SOS 2.0 child surface: the Hungarian and English string sets stay in sync, every
 * `R.string.sos2_child_*` the Compose code references exists in both, no key is dead, and the
 * format-argument placeholders match across languages (a missing %1$s would crash at runtime).
 */
class Sos2ChildStringsTest {

    private fun find(relative: String): File = generateSequence(File("").absoluteFile) { it.parentFile }.take(6)
        .flatMap { sequenceOf(File(it, relative), File(it, "app/$relative")) }
        .first { it.exists() }

    private fun load(dir: String): Map<String, String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(find("android-resources/res/$dir/strings_sos2_child.xml"))
        val strings = HashMap<String, String>()
        val s = doc.getElementsByTagName("string")
        for (i in 0 until s.length) (s.item(i) as Element).let { strings[it.getAttribute("name")] = it.textContent.trim() }
        return strings
    }

    /** Every sos2_child_* string key the child SOS 2.0 sources reference. */
    private fun referencedKeys(): Set<String> {
        val re = Regex("""R\.string\.(sos2_child_\w+)""")
        return listOf(
            "screens/child/Sos2ChildIncidentCard.kt",
            "screens/child/Sos2ChildFormat.kt",
            "screens/child/ChildHomeAndStatusScreens.kt"
        ).flatMap { path -> re.findAll(find(path).readText()).map { it.groupValues[1] } }.toSet()
    }

    private fun placeholders(value: String): Int = Regex("""%\d+\$""").findAll(value).count()

    @Test fun bothLanguagesHaveTheSameKeys() {
        val hu = load("values")
        val en = load("values-en")
        assertEquals("HU/EN key sets differ", hu.keys, en.keys)
        assertTrue("no strings at all", hu.isNotEmpty())
    }

    @Test fun noBlankStrings() {
        for (dir in listOf("values", "values-en")) {
            load(dir).forEach { (k, v) -> assertTrue("$dir/$k is blank", v.isNotBlank()) }
        }
    }

    @Test fun everyReferencedKeyExistsInBothLanguages() {
        val referenced = referencedKeys()
        assertTrue("the card references no sos2_child_* keys — scan broken?", referenced.isNotEmpty())
        for (dir in listOf("values", "values-en")) {
            val keys = load(dir).keys
            referenced.forEach { k -> assertTrue("$dir is missing $k", k in keys) }
        }
    }

    @Test fun noDeadKeys() {
        val referenced = referencedKeys()
        for (dir in listOf("values", "values-en")) {
            load(dir).keys.forEach { k -> assertTrue("$dir has dead key $k", k in referenced) }
        }
    }

    @Test fun placeholdersMatchAcrossLanguages() {
        val hu = load("values")
        val en = load("values-en")
        hu.forEach { (k, v) ->
            assertEquals("placeholder count differs for $k", placeholders(v), placeholders(en[k].orEmpty()))
        }
    }

    @Test fun quickReplyLabelsExistForEveryProtocolWireName() {
        // The card localises all five protocol quick replies, not only the child-sendable two.
        val keys = load("values").keys
        listOf("on_my_way", "calling_you", "stay_calm", "help_coming", "ok_seen").forEach {
            assertTrue("missing quick-reply label $it", "sos2_child_qr_$it" in keys)
        }
    }

    @Test fun acceptClaimStringsExistInBothLanguages() {
        // The explicit primary-claim acceptance flow (button, a11y, confirmation, honest failure).
        val keys = listOf(
            "sos2_child_accept_claim",
            "sos2_child_accept_a11y",
            "sos2_child_accept_confirm_title",
            "sos2_child_accept_confirm_body",
            "sos2_child_accept_confirm_yes",
            "sos2_child_accept_confirm_no",
            "sos2_child_accept_failed"
        )
        for (dir in listOf("values", "values-en")) {
            val res = load(dir)
            keys.forEach { assertTrue("$dir is missing $it", it in res) }
        }
    }
}

package com.childsafety.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 4.0 (SOS 2.0): HU/EN parity test for the wear module's SOS 2.0 string resources.
 *
 * The wear module has no test source set of its own, so this JVM test reads the two
 * strings.xml files directly from the repository and asserts that every SOS2 key exists in
 * both the Hungarian (values/) and English (values-en/) resources with matching format-arg
 * counts. Run from the repository root or the SafeFrame-Android directory.
 *
 * Named Sos2Watch* per the widget/wear task ownership rules.
 */
class Sos2WatchStringsParityTest {

    private fun findWearStrings(localeDir: String): File? {
        val candidates = listOf(
            File("SafeFrame-Android/wear/android-resources/res/$localeDir/strings.xml"),
            File("wear/android-resources/res/$localeDir/strings.xml"),
            File("../wear/android-resources/res/$localeDir/strings.xml")
        )
        return candidates.firstOrNull { it.exists() }
    }

    private fun parseStringKeys(file: File): Map<String, String> {
        val text = file.readText()
        val result = LinkedHashMap<String, String>()
        val regex = Regex("""<string name="([^"]+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
        for (match in regex.findAll(text)) {
            result[match.groupValues[1]] = match.groupValues[2]
        }
        return result
    }

    /** Counts format args like %1$s, %2$d in a string resource value. */
    private fun formatArgCount(value: String): Int =
        Regex("""%\d+[${'$'}sd]""").findAll(value).count()

    @Test fun wearSos2StringsExistInBothLocales() {
        val huFile = findWearStrings("values")
        val enFile = findWearStrings("values-en")
        assertTrue("HU wear strings.xml not found — run from repo root", huFile != null)
        assertTrue("EN wear strings.xml not — run from repo root", enFile != null)

        val hu = parseStringKeys(huFile!!)
        val en = parseStringKeys(enFile!!)

        val huSos2 = hu.keys.filter { it.startsWith("sos_") }.toSet()
        val enSos2 = en.keys.filter { it.startsWith("sos_") }.toSet()

        assertTrue("HU must have SOS2 wear strings", huSos2.isNotEmpty())
        assertEquals(
            "HU/EN SOS2 wear string keys must match. " +
                "Missing in EN: ${huSos2 - enSos2}, missing in HU: ${enSos2 - huSos2}",
            huSos2, enSos2
        )
    }

    @Test fun wearSos2FormatArgsMatchAcrossLocales() {
        val huFile = findWearStrings("values") ?: return
        val enFile = findWearStrings("values-en") ?: return

        val hu = parseStringKeys(huFile)
        val en = parseStringKeys(enFile)

        for (key in hu.keys.filter { it.startsWith("sos_") }) {
            val enValue = en[key] ?: continue // covered by the key-parity test
            assertEquals(
                "Format-arg count mismatch for '$key': HU='${hu[key]}' EN='$enValue'",
                formatArgCount(hu[key]!!), formatArgCount(enValue)
            )
        }
    }

    @Test fun wearSos2RequiredKeysPresent() {
        val huFile = findWearStrings("values") ?: return
        val hu = parseStringKeys(huFile)

        val required = listOf(
            "sos_active_title",
            "sos_active_child",
            "sos_no_response",
            "sos_parent_generic",
            "sos_response_summary",
            "sos_response_label_seen",
            "sos_response_label_can_go",
            "sos_response_label_cannot_go",
            "sos_response_label_going",
            "sos_response_seen",
            "sos_response_can_go",
            "sos_response_cannot_go",
            "sos_response_going",
            "sos_claim_accepted",
            "sos_claim_pending",
            "sos_claim_competing",
            "sos_competing_claims"
        )
        for (key in required) {
            assertTrue("Missing required HU wear string: $key", key in hu)
        }
    }
}

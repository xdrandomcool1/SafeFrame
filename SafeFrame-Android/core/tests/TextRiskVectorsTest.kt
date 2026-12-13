package com.childsafety.engine

import com.childsafety.engine.text.LexiconTextRiskClassifier
import com.childsafety.engine.text.RiskCategory
import com.childsafety.engine.text.RiskLevel
import com.childsafety.engine.text.TextNormalizer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Runs docs/test-vectors/text-risk.json, the same file the Swift suite loads. */
class TextRiskVectorsTest {

    private val classifier = LexiconTextRiskClassifier()

    private val vectors: JSONObject by lazy {
        // Gradle runs unit tests with the module dir (SafeFrame-Android/app) as working dir.
        val file = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "docs/test-vectors/text-risk.json") }
            .first { it.exists() }
        JSONObject(file.readText(Charsets.UTF_8))
    }

    @Test
    fun normalizeVectors() {
        val cases = vectors.getJSONArray("normalize")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            assertEquals(c.getString("expected"), TextNormalizer.normalize(c.getString("input")))
        }
    }

    @Test
    fun riskVectors() {
        val cases = vectors.getJSONArray("risk")
        assertTrue(cases.length() > 0)
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val text = c.getString("text")
            val result = classifier.classify(text)
            assertEquals("category for \"$text\"", RiskCategory.valueOf(c.getString("category")), result.category)
            assertTrue("level for \"$text\" was ${result.level}", result.level >= RiskLevel.valueOf(c.getString("atLeast")))
        }
    }

    @Test
    fun noNudgeVectors() {
        val cases = vectors.getJSONArray("noNudge")
        for (i in 0 until cases.length()) {
            val text = cases.getString(i)
            assertFalse("\"$text\" should not nudge", classifier.classify(text).shouldNudge)
        }
    }
}

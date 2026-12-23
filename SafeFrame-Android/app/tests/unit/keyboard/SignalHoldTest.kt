package com.childsafety.engine

import com.childsafety.engine.keyboard.logic.SignalHold
import com.childsafety.engine.text.LexiconTextRiskClassifier
import com.childsafety.engine.text.RiskAssessment
import com.childsafety.engine.text.RiskCategory
import com.childsafety.engine.text.RiskLevel
import com.childsafety.engine.text.TextNormalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A parent signal waits for the end of the sentence, and only a harmless ending drops it. */
class SignalHoldTest {

    private val classifier = LexiconTextRiskClassifier()
    private val hold = SignalHold(settleMs = 3_000, maxMs = 15_000)
    private var previous = RiskAssessment.NONE

    private fun type(text: String, now: Long = 0): SignalHold.Signal? {
        val result = classifier.classify(text)
        val starts = previous.category != result.category || previous.level < result.level
        previous = result
        return hold.assess(TextNormalizer.normalize(text), result, text.hashCode(), starts, now)
    }

    @Test
    fun aHarmlessEndingDropsTheSignal() {
        for (sentence in listOf(
            "Kinyírlak Fortnite-ban, készülj", "Fogd be az ablakot", "Ne mondd el senkinek a film végét",
            "Az öngyilkos merénylőről tanultunk"
        )) {
            var seen = false
            val words = sentence.split(' ')
            for (n in 1..words.size) {
                assertNull(sentence, type(words.take(n).joinToString(" ")))
                seen = seen || hold.waiting
            }
            assertTrue("the half sentence is risky: $sentence", seen)
            assertNull(sentence, hold.release())
        }
    }

    @Test
    fun aThreatIsSignalledWhenTheTypingStops() {
        assertNull(type("kinyírlak"))
        assertNull(type("kinyírlak holnap"))
        val signal = hold.release()
        assertEquals(RiskCategory.BULLYING, signal?.category)
        assertEquals(RiskLevel.HIGH, signal?.level)
        assertEquals("kinyírlak holnap".hashCode(), signal?.textHash)
        assertFalse(hold.waiting)
        assertNull(hold.release())
    }

    @Test
    fun deletingOrSendingTheWordsStillSignals() {
        for (after in listOf("", "szia", "kin")) {
            type("kinyírlak")
            assertNotNull("then \"$after\"", type(after))
            assertFalse(hold.waiting)
        }
    }

    @Test
    fun anotherKindOfRiskReleasesTheFirst() {
        type("kinyírlak")
        assertEquals(RiskCategory.BULLYING, type("meg akarok halni")?.category)
        assertEquals(RiskCategory.SELF_HARM, hold.release()?.category)
    }

    @Test
    fun correctingALetterDoesNotSignalTwice() {
        type("kinyírlak te")
        assertNull(type("kinyírlak t"))
        assertNull(type("kinyírlak"))
        assertNotNull(hold.release())
        assertNull(hold.release())
    }

    @Test
    fun theSameRiskIsNotHeldAgainWithoutANewEpisode() {
        type("kinyírlak")
        assertNotNull(hold.release())
        assertNull(type("kinyírlak holnap"))
        assertFalse(hold.waiting)
    }

    @Test
    fun steadyTypingCannotPutItOffForever() {
        type("kinyírlak", now = 1_000)
        assertEquals(3_000, hold.delay(1_000))
        type("kinyírlak holnap", now = 14_000)
        assertEquals(2_000, hold.delay(14_000))
        assertEquals(0, hold.delay(20_000))
    }
}

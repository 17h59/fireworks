package app.fwchat.domain

import app.fwchat.ui.common.formatTokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextEstimatorTest {
    private var seq = 0L

    private fun msg(
        role: Role, content: String, prompt: Int? = null, completion: Int? = null, reasoning: Int? = null, images: Int = 0,
    ): Message {
        val t = ++seq
        return Message(
            "m$t", "c", null, role, content, null, null, t, t, null, MessageStatus.COMPLETE, null, null, false,
            prompt, completion, reasoning, images = List(images) { "i$it" },
        )
    }

    private fun user(chars: Int, images: Int = 0) = msg(Role.USER, "x".repeat(chars), images = images)

    @Test
    fun measureIsPromptPlusCompletionOfTheLastAnswer() {
        val u = ContextEstimator.usage(null, listOf(user(4000), msg(Role.ASSISTANT, "y".repeat(400), 1000, 600, 500)))
        assertEquals(1600, u.measured)
        // La reflexion (500) ne repart pas: 1000 lus + ~100 de reponse.
        assertTrue("${u.next}", u.next in 1080..1130)
        assertEquals(4.0, u.charsPerToken, 0.1)
    }

    @Test
    fun withoutMeasureEverythingIsEstimated() {
        val u = ContextEstimator.usage("s".repeat(330), listOf(user(3300, images = 2)))
        assertNull(u.measured)
        assertEquals(100 + 5 + 1000 + 5 + 2 * TOKENS_PER_IMAGE, u.next)
        assertEquals(100 + 5 + 1000 + 5, ContextEstimator.usage("s".repeat(330), listOf(user(3300, 2)), countImages = false).next)
    }

    @Test
    fun messagesAfterTheMeasureAreAdded() {
        val path = listOf(user(4000), msg(Role.ASSISTANT, "y".repeat(400), 1000, 100), user(4000))
        val u = ContextEstimator.usage(null, path)
        assertNull(u.measured)
        assertTrue("${u.next}", u.next in 2080..2150)
    }

    @Test
    fun anEditMakesTheOldMeasureUseless() {
        val a = msg(Role.ASSISTANT, "y".repeat(400), 1000, 100)
        val edited = user(4000).copy(content = "z", edited = true, updatedAt = 99)
        val u = ContextEstimator.usage(null, listOf(edited, a))
        assertTrue("${u.next}", u.next < 600)
    }

    @Test
    fun imagesDoNotSpoilTheCalibration() {
        val u = ContextEstimator.usage(null, listOf(user(100, images = 3), msg(Role.ASSISTANT, "ok", 6400, 5)))
        assertEquals(ContextEstimator.DEFAULT_CHARS_PER_TOKEN, u.charsPerToken, 0.0)
        assertTrue(u.next in 6400..6410)
    }

    @Test
    fun tokensAreShortened() {
        assertEquals(listOf("940", "12,4k", "12k", "128k", "1,3M"), listOf(940, 12431, 12000, 128_000, 1_250_000).map(::formatTokens))
    }
}

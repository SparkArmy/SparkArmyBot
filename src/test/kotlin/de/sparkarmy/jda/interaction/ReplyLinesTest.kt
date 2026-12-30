package de.sparkarmy.jda.interaction

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Added: long lists are split into messages Discord accepts. */
class ReplyLinesTest {

    @Test
    fun `no line is lost and no message is too long`() {
        assertEquals(listOf("a\nb"), splitLines(listOf("a", "b")))

        // As long as 50 entries of the moderation log.
        val lines = List(50) { "$it".padEnd(80, 'x') }
        val messages = splitLines(lines)
        assertTrue(messages.all { it.length <= 2000 })
        assertEquals(lines, messages.flatMap { it.split("\n") })
    }

    @Test
    fun `endless lists and lines are cut`() {
        val messages = splitLines(List(1000) { "y".repeat(3000) })
        assertEquals(MAX_LIST_MESSAGES, messages.size)
        assertTrue(messages.all { it.length <= 2000 })
        assertTrue(messages.last().endsWith("\n…"))
    }
}

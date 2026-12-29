package de.sparkarmy.service.punishment

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** Added: durations typed by moderators. */
class DurationParserTest {

    @Test
    fun `units can be combined`() {
        assertEquals(30, DurationParser.parseMinutes("30m"))
        assertEquals(36 * 60, DurationParser.parseMinutes("1d 12h"))
        assertEquals(14 * 24 * 60, DurationParser.parseMinutes(" 2W "))
    }

    @Test
    fun `anything else is rejected`() {
        listOf("", "0m", "10", "-5m", "5x", "1d foo", "9999999w", "99999999999999999999m")
            .forEach { assertNull(DurationParser.parseMinutes(it), it) }
    }
}

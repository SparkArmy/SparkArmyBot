package de.sparkarmy.service.ticket

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/** Added. */
class SupportHoursTest {

    /** January 4, 2027 is a Monday. */
    private fun time(day: Int, hour: Int, minute: Int = 0, month: Int = 1) =
        ZonedDateTime.of(2027, month, day, hour, minute, 0, 0, ZoneId.of("Europe/Berlin"))

    @Test
    fun `knows when the team is there`() {
        val hours = SupportHours.parse("Mo-Fr 9:00-17:30\n\nSa: 10 - 14 Uhr")!!
        assertFalse(hours.isOpen(time(4, 8, 59)))
        assertTrue(hours.isOpen(time(4, 9)))
        assertTrue(hours.isOpen(time(8, 17, 29)))
        assertFalse(hours.isOpen(time(8, 17, 30)))
        assertTrue(hours.isOpen(time(9, 13, 59)))
        assertFalse(hours.isOpen(time(10, 12)))
        assertEquals(time(9, 10), hours.nextOpening(time(8, 18)))
        // Over the end of the week.
        assertEquals(time(11, 9), hours.nextOpening(time(9, 14)))
    }

    @Test
    fun `spans can go past midnight and the end of the week`() {
        val hours = SupportHours.parse("Sa-So 20-2")!!
        assertTrue(hours.isOpen(time(10, 1)))
        assertTrue(hours.isOpen(time(4, 1, 59)))
        assertFalse(hours.isOpen(time(4, 2)))
        assertFalse(hours.isOpen(time(9, 1)))
        assertTrue(SupportHours.parse("Fri-Mon 0-24")!!.isOpen(time(4, 12)))
        // Only this span: the next one is a week later.
        assertEquals(time(11, 9), SupportHours.parse("Mo 9-10")!!.nextOpening(time(4, 9)))
    }

    @Test
    fun `keeps the local time when summer time starts`() {
        assertEquals(time(29, 9, month = 3), SupportHours.parse("Mo 9-17")!!.nextOpening(time(27, 12, month = 3)))
    }

    @Test
    fun `refuses what it cannot read`() {
        for (text in listOf("", "Mo", "Xy 9-17", "Mo 9-25", "Mo 9:60-17", "Mo 24-3", "Mo-Fr 9-17\nimmer")) {
            assertNull(SupportHours.parse(text), text)
        }
        assertNotNull(SupportHours.parse("monday 9-17"))
    }
}

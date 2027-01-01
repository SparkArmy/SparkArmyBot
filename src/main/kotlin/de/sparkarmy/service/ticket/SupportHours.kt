package de.sparkarmy.service.ticket

import java.time.ZonedDateTime

/** Added: when the team answers tickets, repeated every week. */
class SupportHours private constructor(private val spans: List<Span>) {

    /** In minutes, [start] since Monday 0:00. */
    private data class Span(val start: Int, val length: Int)

    fun isOpen(time: ZonedDateTime): Boolean = spans.any { (minuteOfWeek(time) - it.start).mod(WEEK) < it.length }

    /** When the next span after [time] starts, in local time, so changes to summer time do not matter. */
    fun nextOpening(time: ZonedDateTime): ZonedDateTime {
        val now = minuteOfWeek(time)
        val minutes = spans.minOf { (it.start - now - 1).mod(WEEK) + 1 }
        return time.toLocalDateTime().withSecond(0).withNano(0).plusMinutes(minutes.toLong()).atZone(time.zone)
    }

    companion object {
        private const val DAY = 24 * 60
        private const val WEEK = 7 * DAY

        private val DAYS = listOf(
            setOf("mo", "mon", "montag", "monday"),
            setOf("di", "tu", "tue", "dienstag", "tuesday"),
            setOf("mi", "we", "wed", "mittwoch", "wednesday"),
            setOf("do", "th", "thu", "donnerstag", "thursday"),
            setOf("fr", "fri", "freitag", "friday"),
            setOf("sa", "sat", "samstag", "saturday"),
            setOf("so", "su", "sun", "sonntag", "sunday")
        )

        private val LINE = Regex(
            "([a-z]+)(?:\\s*[-–]\\s*([a-z]+))?\\s*:?\\s*(\\d{1,2})(?::(\\d{2}))?\\s*[-–]\\s*(\\d{1,2})(?::(\\d{2}))?(?:\\s*uhr)?"
        )

        private fun minuteOfWeek(time: ZonedDateTime) =
            (time.dayOfWeek.value - 1) * DAY + time.hour * 60 + time.minute

        /**
         * Reads one entry per line, like "Mo-Fr 9:00-17:00" or "Sa 10-14". An end before the start is
         * on the next day. Returns null if a line cannot be read or there is none.
         */
        fun parse(text: String): SupportHours? {
            val lines = text.lines().map { it.trim().lowercase() }.filter { it.isNotEmpty() }
            if (lines.isEmpty()) return null
            return SupportHours(lines.flatMap { parseLine(it) ?: return null })
        }

        private fun parseLine(line: String): List<Span>? {
            val (from, to, startHour, startMinute, endHour, endMinute) = LINE.matchEntire(line)?.destructured ?: return null
            val first = day(from) ?: return null
            val last = if (to.isEmpty()) first else day(to) ?: return null
            val start = minute(startHour, startMinute)?.takeIf { it < DAY } ?: return null
            val end = minute(endHour, endMinute) ?: return null
            val length = if (end > start) end - start else end - start + DAY
            // "Fr-Mo" goes past the end of the week.
            return List((last - first).mod(7) + 1) { Span((first + it) % 7 * DAY + start, length) }
        }

        private fun day(name: String): Int? = DAYS.indexOfFirst { name in it }.takeIf { it >= 0 }

        private fun minute(hour: String, minute: String): Int? {
            val minutes = minute.ifEmpty { "0" }.toInt()
            return (hour.toInt() * 60 + minutes).takeIf { minutes < 60 && it <= DAY }
        }
    }
}

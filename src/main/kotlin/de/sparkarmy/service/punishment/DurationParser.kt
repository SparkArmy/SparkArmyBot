package de.sparkarmy.service.punishment

/** Added: parses durations typed by moderators, e.g. `30m`, `12h`, `7d`, `2w` or `1d 12h`. */
object DurationParser {

    /** Ten years; more than that is what a permanent punishment is for. */
    const val MAX_MINUTES = 10L * 365 * 24 * 60

    private val PART = Regex("(\\d{1,7})\\s*([mhdw])")
    private val WHOLE = Regex("(\\s*\\d{1,7}\\s*[mhdw]\\s*)+")

    /** Returns the minutes, or null if [text] is no valid duration between 1 and [MAX_MINUTES]. */
    fun parseMinutes(text: String): Long? {
        val input = text.lowercase()
        if (!WHOLE.matches(input)) return null
        return PART.findAll(input).sumOf { part ->
            part.groupValues[1].toLong() * when (part.groupValues[2]) {
                "m" -> 1L
                "h" -> 60L
                "d" -> 24L * 60
                else -> 7L * 24 * 60
            }
        }.takeIf { it in 1..MAX_MINUTES }
    }
}

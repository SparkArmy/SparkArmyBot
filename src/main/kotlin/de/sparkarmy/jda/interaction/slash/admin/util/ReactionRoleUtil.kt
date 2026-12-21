package de.sparkarmy.jda.interaction.slash.admin.util

internal fun String?.parseMessageId(): Long? {
    val input = this ?: return null
    val id = input.toLongOrNull()
    if (id != null) return id

    val pattern = """discord(?:app)?\.com/channels/(\d+)/(\d+)/(\d+)""".toRegex()
    val match = pattern.find(input)
    if (match != null) {
        return match.groupValues[3].toLongOrNull()
    }

    return null
}

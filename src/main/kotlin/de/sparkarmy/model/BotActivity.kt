package de.sparkarmy.model

// The position is stored in the database, so new entries may only be added at the end.
@Suppress("unused")
// Added: displayName for the choices of `/bot-status`.
// Changed: English like all commands, the German names are in Commands_de.json.
enum class BotActivity(val offset: Int, val displayName: String) {
    UNKNOWN(0, "Unknown"),
    PLAYING(1, "Playing"),
    STREAMING(2, "Streaming"),
    LISTENING(3, "Listening to"),
    WATCHING(4, "Watching"),
    CUSTOM(5, "Custom text"),
    COMPETING(6, "Competing in"),
}
